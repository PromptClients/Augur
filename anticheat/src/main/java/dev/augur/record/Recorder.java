package dev.augur.record;

import dev.augur.data.PlayerData;
import dev.augur.data.TrackedEntity;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.zip.GZIPOutputStream;

/**
 * Records real gameplay for offline calibration and regression testing ({@code recorder:} in the
 * config). Off by default. Only players who opted in are recorded: those with the
 * {@code augur.record} permission, or those an admin starts with {@code /augur record}. Player
 * identities are replaced by a salted hash, horizontal coordinates are shifted per recording, and
 * nothing but the movement, click and combat inputs Augur's checks use is written (no chat, no
 * names, no addresses, no world contents).
 *
 * <p>Each recording is one gzip text file under {@code plugins/Augur/<directory>/<date>/}, written
 * in the background once per second. {@code RecordingReplayTest} re-runs recordings through the
 * current checks.</p>
 */
public final class Recorder {
    private final Path dir;
    private final long maxBytes;
    private final boolean everyone;
    private final Logger logger;
    private final String salt;
    private final SecureRandom random = new SecureRandom();
    private final Map<UUID, Journal> journals = new ConcurrentHashMap<>();
    private final Map<Journal, Writer> writers = new ConcurrentHashMap<>();
    private final Map<UUID, String> pendingLabels = new ConcurrentHashMap<>();
    private final ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Augur-recorder");
        t.setDaemon(true);
        return t;
    });
    private volatile long total;
    private volatile boolean full;

    public Recorder(Path dir, long maxBytes, boolean everyone, Logger logger) throws IOException {
        this.dir = dir;
        this.maxBytes = maxBytes;
        this.everyone = everyone;
        this.logger = logger;
        Files.createDirectories(dir);
        Path saltFile = dir.resolve("salt.txt");
        if (Files.exists(saltFile)) {
            salt = Files.readString(saltFile, StandardCharsets.UTF_8).trim();
        } else {
            byte[] b = new byte[16];
            random.nextBytes(b);
            salt = HexFormat.of().formatHex(b);
            Files.writeString(saltFile, salt, StandardCharsets.UTF_8);
        }
        writer.scheduleWithFixedDelay(this::flushAll, 1, 1, TimeUnit.SECONDS);
    }

    public boolean recordsEveryone() {
        return everyone;
    }

    /** Anonymous, stable id of a player on this server (salted SHA-256, 12 hex digits). */
    public String anonymousId(UUID uuid) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt.getBytes(StandardCharsets.UTF_8));
            md.update(uuid.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest()).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean recording(UUID uuid) {
        return journals.containsKey(uuid);
    }

    /**
     * Asks for a player to be recorded (admin command): it starts at the next scan once the player
     * has no teleport pending, with this label (legit, cheat:&lt;name&gt;, ...).
     */
    public void request(UUID uuid, String label) {
        pendingLabels.put(uuid, label == null ? "" : label);
    }

    public boolean requested(UUID uuid) {
        return pendingLabels.containsKey(uuid);
    }

    private final java.util.Set<UUID> starting = ConcurrentHashMap.newKeySet();

    /**
     * Starts recording a player on its own netty event loop (where its packets and tracked
     * entities live, so the snapshot is consistent); returns false when the size cap is reached.
     */
    public boolean start(PlayerData data, String label) {
        if (full) {
            return false;
        }
        if (!starting.add(data.uuid)) {
            return true;
        }
        java.util.concurrent.Executor loop = eventLoop(data);
        Runnable task = () -> {
            try {
                startNow(data, label);
            } finally {
                starting.remove(data.uuid);
            }
        };
        if (loop != null) {
            loop.execute(task);
        } else {
            task.run();
        }
        return true;
    }

    /** The player's netty event loop (an Executor), or null. */
    private static java.util.concurrent.Executor eventLoop(PlayerData data) {
        try {
            Object channel = data.user() != null ? data.user().getChannel() : null;
            if (channel == null) {
                return null;
            }
            Object loop = channel.getClass().getMethod("eventLoop").invoke(channel);
            return loop instanceof java.util.concurrent.Executor e ? e : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private synchronized boolean startNow(PlayerData data, String label) {
        if (full || journals.containsKey(data.uuid)) {
            return !full;
        }
        if (data.teleportPending()) {
            // Start between teleports: a recording must contain both a teleport and its answer.
            return true;
        }
        String l = label != null ? label : pendingLabels.getOrDefault(data.uuid, "");
        pendingLabels.remove(data.uuid);
        String anon = anonymousId(data.uuid);
        LocalDateTime now = LocalDateTime.now();
        Path day = dir.resolve(now.format(DateTimeFormatter.ISO_LOCAL_DATE));
        String name = anon + "-" + now.format(DateTimeFormatter.ofPattern("HHmmss")) + ".augrec.gz";
        double offX = (random.nextInt(200_001) - 100_000);
        double offZ = (random.nextInt(200_001) - 100_000);
        int protocol = -1;
        try {
            if (data.user() != null && data.user().getClientVersion() != null) {
                protocol = data.user().getClientVersion().getProtocolVersion();
            }
        } catch (RuntimeException ignored) {
            // unknown
        }
        String header = "#augur-recording 1 {\"player\":\"" + anon + "\",\"label\":\"" + l.replace("\"", "'")
                + "\",\"protocol\":" + protocol + ",\"selfId\":" + data.selfEntityId()
                + ",\"started\":\"" + now.withNano(0) + "\"}";
        long startNanos = System.nanoTime();
        Journal j = new Journal(day.resolve(name).toString(), header, startNanos, offX, offZ);
        // Snapshot: players this client already sees, and the sprint / sneak state.
        for (int i = 0; i < data.entities.size(); i++) {
            TrackedEntity e = data.entities.at(i);
            if (e.player) {
                j.spawnPlayer(e.id, e.x(), e.y(), e.z(), startNanos);
            }
        }
        if (data.sprinting()) {
            j.action(1, startNanos);
        }
        if (data.sneaking()) {
            j.action(3, startNanos);
        }
        journals.put(data.uuid, j);
        data.journal = j;
        return true;
    }

    public synchronized void stop(PlayerData data) {
        data.journal = null;
        stop(data.uuid);
    }

    /** Ends a player's recording (also after the player left and its data is gone). */
    public synchronized void stop(UUID uuid) {
        pendingLabels.remove(uuid);
        Journal j = journals.remove(uuid);
        if (j == null) {
            return;
        }
        j.close();
        writer.execute(() -> {
            flush(j);
            Writer w = writers.remove(j);
            if (w != null) {
                try {
                    w.close();
                } catch (IOException e) {
                    logger.warning("recorder: " + e);
                }
            }
        });
    }

    private void flushAll() {
        for (Journal j : journals.values()) {
            flush(j);
        }
    }

    private void flush(Journal j) {
        String s = j.drain();
        if (s.isEmpty() && writers.containsKey(j)) {
            return;
        }
        try {
            Writer w = writers.get(j);
            if (w == null) {
                Path p = Path.of(j.path());
                Files.createDirectories(p.getParent());
                OutputStream out = Files.newOutputStream(p, StandardOpenOption.CREATE_NEW);
                w = new OutputStreamWriter(new GZIPOutputStream(out, 1 << 16, true), StandardCharsets.UTF_8);
                w.write(j.header());
                w.write('\n');
                writers.put(j, w);
            }
            w.write(s);
            w.flush();
            total += s.length();
            if (total > maxBytes && !full) {
                full = true;
                logger.warning("recorder: size cap reached (" + (maxBytes >> 20) + " MB of text), recording stopped");
                for (UUID u : journals.keySet()) {
                    stop(u);
                }
            }
        } catch (IOException e) {
            logger.warning("recorder: cannot write " + j.path() + ": " + e);
            j.close();
        }
    }

    public void shutdown() {
        for (UUID u : journals.keySet()) {
            stop(u);
        }
        writer.shutdown();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
