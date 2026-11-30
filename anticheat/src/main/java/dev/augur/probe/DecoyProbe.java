package dev.augur.probe;

import dev.augur.config.CheckConfig;
import java.security.SecureRandom;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * The sending half of the decoy probe (0.10.0): a randomized experiment on kill auras.
 *
 * <p>A kill aura picks its target from the entities the client knows, in every direction, and
 * turns to it (or just attacks it) the tick it becomes valid. A human only turns to what they have
 * seen. Every few seconds the server shows this client alone a player standing behind it, within
 * reach, at one of two mirror-image spots behind its left or right shoulder (25-55 degrees off the
 * back direction, 2.0-2.9 blocks away). Both spots are checked first (free of blocks, in plain
 * view from the eye); a cryptographic coin then picks one. The response is the first rotation of
 * at least {@code min-turn-degrees} away from the yaw the spots were chosen with, and its
 * direction, or an attack on the decoy, from the spawn until {@code window-moves} movement packets
 * after the client answered the first per-tick ping sent after it (that answer proves the decoy
 * was processed; no extra ping is sent).</p>
 *
 * <p>For a legitimate client the response is independent of the coin: the decoy is behind the
 * camera, there is no sound, and the window closes about 100 ms after the client could first have
 * drawn it, before any hand reacts. Given a response, its direction matches the decoy's side with
 * probability exactly 1/2, whatever the player does. An attack on the decoy with no such turn would
 * need a crosshair on an entity behind the camera, which vanilla cannot produce; it counts as a
 * match.</p>
 *
 * <p>The decoy is a player (an unlisted tab entry, so clients that skip players without one, a
 * common anti-bot filter, still see a player) with a fresh random UUID, a plausible name and an
 * entity id from the server's own counter, despawned when the window closes. Attacks on it are
 * cancelled before the server or the other checks see them. Thread use: rounds start and end on the
 * player's netty thread; every method is synchronized.</p>
 */
public final class DecoyProbe {
    /** A finished round, handed to {@code ProbeDecoy}. */
    public static final class Round {
        public boolean response;
        /** The response's direction matched the decoy's side. */
        public boolean match;
        public String kind;
        public int side;
        /** {@link DecoyProbe#PLAYER} or {@link DecoyProbe#FIREBALL}. */
        public int decoyKind;
        public double turnDegrees;
        public int responseMoves;
        public double pingMillis;
    }

    /** The decoy as sent: what the packets need. */
    public static final class Spec {
        /** {@link #PLAYER} or {@link #FIREBALL}. */
        public int kind;
        public double vx;
        public double vy;
        public double vz;
        public int entityId;
        public UUID uuid;
        public String name;
        public double x;
        public double y;
        public double z;
        public float yaw;
        public int latency;
    }

    /** Sends the decoy's packets (PlayerData: the real connection; tests: a recorder). */
    public interface Sender {
        void spawn(Spec decoy);

        void remove(Spec decoy);
    }

    /** Whether a candidate spot is usable (free of blocks, visible from the eye). */
    public interface SpotTest {
        boolean ok(double x, double y, double z, int kind);
    }

    /** A player standing behind the player (kill auras with 360-degree targeting). */
    public static final int PLAYER = 0;
    /**
     * A fireball flying at the player from behind (AntiFireball, the bed-wars module that hits
     * every incoming fireball the moment it is in range).
     */
    public static final int FIREBALL = 1;

    private static final int IDLE = 0;
    private static final int SENT = 1;
    private static final int WINDOW = 2;

    private final boolean enabled;
    private final boolean always;
    private final int spacingMin;
    private final int spacingMax;
    private final int suspectSpacingMin;
    private final int suspectSpacingMax;
    private final int windowMoves;
    private final int windowPings;
    private final double minTurn;
    private final double distMin;
    private final double distMax;
    private final double angleMin;
    private final double angleMax;
    private final int pongTimeoutTicks;
    private final double fireballFraction;
    private final SplittableRandom random;
    private final IntSupplier entityIds;

    private int phase = IDLE;
    private final Spec spec = new Spec();
    private int side;
    private int expectSign;
    private float beginYaw;
    /** Sequence of the last per-tick ping sent before the decoy (the next one's answer proves it was processed). */
    private long spawnSeq;
    private long startTick;
    private long startNanos;
    private long pongNanos;
    private int moves;
    private int pongsAfter;
    private boolean response;
    private int responseSign;
    private String responseKind;
    private double responseTurn;
    private int responseMoves;
    private long nextRoundTick = Long.MIN_VALUE;
    private boolean scheduleNext = true;
    /** Ids of the last few decoys: late attacks on them are still cancelled. */
    private final int[] recentIds = new int[8];
    private int recentCount;
    private Sender sender;
    private final Round round = new Round();

    private long rounds;
    private long aborted;

    public DecoyProbe(CheckConfig config, IntSupplier entityIds) {
        this.enabled = config.enabled();
        // Default suspects (0.10.0): run for every player, the bot harness showed Timer bursts on
        // Mineflayer clients whose cause is not understood yet (real vanilla clients showed none).
        this.always = "always".equalsIgnoreCase(config.getString("mode", "suspects"));
        this.spacingMin = Math.max(20, config.getInt("spacing-min-ticks", 60));
        this.spacingMax = Math.max(spacingMin, config.getInt("spacing-max-ticks", 140));
        this.suspectSpacingMin = Math.max(10, config.getInt("suspect-spacing-min-ticks", 20));
        this.suspectSpacingMax = Math.max(suspectSpacingMin, config.getInt("suspect-spacing-max-ticks", 40));
        this.windowMoves = Math.max(1, Math.min(4, config.getInt("window-moves", 2)));
        this.windowPings = Math.max(1, Math.min(4, config.getInt("window-pings", 3)));
        this.minTurn = Math.max(3.0, config.getDouble("min-turn-degrees", 12.0));
        this.distMin = Math.max(1.2, config.getDouble("distance-min", 2.0));
        this.distMax = Math.max(distMin, Math.min(3.0, config.getDouble("distance-max", 2.9)));
        this.angleMin = Math.max(5.0, config.getDouble("side-angle-min", 25.0));
        this.angleMax = Math.max(angleMin, Math.min(80.0, config.getDouble("side-angle-max", 55.0)));
        this.pongTimeoutTicks = Math.max(20, config.getInt("pong-timeout-ticks", 100));
        this.fireballFraction = Math.max(0.0, Math.min(1.0, config.getDouble("fireball-fraction", 0.3)));
        long seed = config.getInt("seed", 0);
        this.random = seed != 0 ? new SplittableRandom(seed) : new SplittableRandom(new SecureRandom().nextLong());
        this.entityIds = entityIds;
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean always() {
        return always;
    }

    /**
     * Netty thread, at a movement packet ({@code tick} counts them). Starts a round when one is due
     * and both mirror spots pass {@code test}; returns whether it started.
     */
    public synchronized boolean maybeStart(long tick, boolean eligible, double px, double py, double pz, float yaw,
                                           SpotTest test, LongSupplier sentSeq, Sender out) {
        return maybeStart(tick, eligible, false, px, py, pz, yaw, test, sentSeq, out);
    }

    /**
     * As above; {@code suspect} (another aim check alerted) uses the shorter spacing. The schedule
     * never depends on a coin, so it does not touch the bound.
     */
    public synchronized boolean maybeStart(long tick, boolean eligible, boolean suspect, double px, double py, double pz,
                                           float yaw, SpotTest test, LongSupplier sentSeq, Sender out) {
        if (phase == SENT && tick - startTick > pongTimeoutTicks) {
            abortLocked();
        }
        if (phase != IDLE) {
            return false;
        }
        if (scheduleNext) {
            scheduleNext = false;
            int lo = suspect ? suspectSpacingMin : spacingMin;
            int hi = suspect ? suspectSpacingMax : spacingMax;
            nextRoundTick = tick + lo + random.nextInt(hi - lo + 1);
        }
        if (!enabled || !eligible || tick < nextRoundTick) {
            return false;
        }
        // The kind, angle and distance are drawn before the coin and do not depend on it.
        int kind = random.nextDouble() < fireballFraction ? FIREBALL : PLAYER;
        double theta = angleMin + random.nextDouble() * (angleMax - angleMin);
        double dist = distMin + random.nextDouble() * (distMax - distMin);
        if (kind == FIREBALL) {
            dist += 1.2;
        }
        double back = yaw + 180.0;
        double[] lx = spot(px, pz, back + theta, dist);
        double[] rx = spot(px, pz, back - theta, dist);
        double sy = kind == FIREBALL ? py + 1.1 : py;
        if (!test.ok(lx[0], sy, lx[1], kind) || !test.ok(rx[0], sy, rx[1], kind)) {
            // Not here: try again a little later (the decision did not look at the coin).
            nextRoundTick = tick + 10;
            return false;
        }
        side = random.nextBoolean() ? 1 : -1;
        double[] at = side == 1 ? lx : rx;
        double a = back + side * theta;
        // Direction of the shortest turn from the current yaw to the decoy's bearing.
        expectSign = wrap(a - yaw) >= 0.0 ? 1 : -1;
        spec.entityId = entityIds.getAsInt();
        spec.uuid = randomUuid();
        spec.name = randomName();
        spec.kind = kind;
        spec.x = at[0];
        spec.y = sy;
        spec.z = at[1];
        if (kind == FIREBALL) {
            // Heading for the chest at a ghast fireball's pace.
            double fx = px - at[0];
            double fy = py + 1.0 - sy;
            double fz = pz - at[1];
            double fl = Math.sqrt(fx * fx + fy * fy + fz * fz);
            spec.vx = fx / fl * 0.35;
            spec.vy = fy / fl * 0.35;
            spec.vz = fz / fl * 0.35;
        } else {
            spec.vx = 0.0;
            spec.vy = 0.0;
            spec.vz = 0.0;
        }
        // Facing the player, as someone walking up from behind would.
        spec.yaw = (float) wrap(a + 180.0);
        spec.latency = 18 + random.nextInt(90);
        remember(spec.entityId);
        sender = out;
        phase = SENT;
        beginYaw = yaw;
        startTick = tick;
        startNanos = System.nanoTime();
        moves = 0;
        pongsAfter = 0;
        response = false;
        responseKind = null;
        responseTurn = 0.0;
        responseMoves = -1;
        rounds++;
        out.spawn(spec);
        // No ping of its own (extra mid-tick pings disturb the timer checks): the spawn is written
        // on this player's netty thread, so every per-tick ping the main thread queues now is
        // encoded after it, and the answer to the next one proves the decoy was processed.
        spawnSeq = sentSeq.getAsLong();
        return true;
    }

    /** Minecraft's look direction for a yaw is (-sin, cos). */
    private static double[] spot(double px, double pz, double yawDeg, double dist) {
        double r = Math.toRadians(yawDeg);
        return new double[] {px - Math.sin(r) * dist, pz + Math.cos(r) * dist};
    }

    static double wrap(double deg) {
        deg %= 360.0;
        if (deg >= 180.0) {
            deg -= 360.0;
        }
        if (deg < -180.0) {
            deg += 360.0;
        }
        return deg;
    }

    /**
     * Netty thread: a ping answer ({@code acked} = the answered sequence). The first answer to a
     * ping sent after the decoy proves the client processed it: from there the window runs for
     * {@code window-moves} movement packets; later answers count toward closing it too. Turns are
     * measured from the yaw the spots were chosen with, from the spawn on: turns made before the
     * client could draw the decoy carry no information about the coin either.
     */
    public synchronized Round onPong(long acked, long now) {
        if (phase == SENT && acked >= spawnSeq + 1) {
            phase = WINDOW;
            pongNanos = now;
            moves = 0;
            pongsAfter = 0;
            return null;
        }
        if (phase == WINDOW && ++pongsAfter >= windowPings) {
            return finishLocked();
        }
        return null;
    }

    /** Netty thread: a movement packet with the tick's yaw. Returns the finished round, or null. */
    public synchronized Round onMove(float yaw) {
        if (phase == IDLE) {
            return null;
        }
        if (phase == WINDOW) {
            moves++;
        }
        double d = wrap(yaw - beginYaw);
        if (!response && Math.abs(d) >= minTurn) {
            response = true;
            responseSign = d > 0.0 ? 1 : -1;
            responseKind = "turn";
            responseTurn = d;
            responseMoves = phase == WINDOW ? moves : 0;
        }
        if (phase != WINDOW || moves < windowMoves) {
            return null;
        }
        return finishLocked();
    }

    /** Whether an entity id is (or was recently) a decoy: attacks on it are cancelled. */
    public synchronized boolean isDecoy(int entityId) {
        for (int i = 0; i < recentCount; i++) {
            if (recentIds[i] == entityId) {
                return true;
            }
        }
        return false;
    }

    /** Netty thread: an attack or interaction on a decoy. */
    public synchronized void onDecoyHit(int entityId) {
        if (phase == IDLE || entityId != spec.entityId || response) {
            return;
        }
        // Before any turn: an aura that attacks without rotating (vanilla cannot target an entity
        // behind its camera). A turn sent in this tick's movement packet comes after the attack.
        response = true;
        responseSign = expectSign;
        responseKind = "attack";
        responseMoves = phase == WINDOW ? moves : -1;
    }

    private void remember(int entityId) {
        if (recentCount < recentIds.length) {
            recentIds[recentCount++] = entityId;
        } else {
            System.arraycopy(recentIds, 1, recentIds, 0, recentIds.length - 1);
            recentIds[recentIds.length - 1] = entityId;
        }
    }

    private Round finishLocked() {
        phase = IDLE;
        scheduleNext = true;
        if (sender != null) {
            sender.remove(spec);
        }
        round.response = response;
        round.match = response && responseSign == expectSign;
        round.kind = responseKind;
        round.side = side;
        round.decoyKind = spec.kind;
        round.turnDegrees = responseTurn;
        round.responseMoves = responseMoves;
        round.pingMillis = (pongNanos - startNanos) / 1.0E6;
        return round;
    }

    /** Any thread: teleport, respawn, world change: drop the round without an observation. */
    public synchronized void abort() {
        abortLocked();
    }

    private void abortLocked() {
        if (phase != IDLE) {
            aborted++;
            phase = IDLE;
            scheduleNext = true;
            if (sender != null) {
                sender.remove(spec);
            }
        }
    }

    public synchronized long rounds() {
        return rounds;
    }

    public synchronized long aborted() {
        return aborted;
    }

    private UUID randomUuid() {
        long hi = (random.nextLong() & ~0xF000L) | 0x4000L;
        long lo = (random.nextLong() & 0x3FFFFFFFFFFFFFFFL) | 0x8000000000000000L;
        return new UUID(hi, lo);
    }

    private static final String[] A = {"swift", "dark", "silent", "lucky", "frost", "ember", "lazy", "crispy", "neon",
        "salty", "wild", "tiny", "golden", "rusty", "mellow", "hyper", "cozy", "grim", "pixel", "noble", "sour", "blue",
        "red", "jade", "iron", "snowy", "toxic", "zesty", "vivid", "quiet"};
    private static final String[] N = {"otter", "fox", "panda", "wolf", "raven", "toast", "pickle", "falcon", "mango",
        "badger", "comet", "lynx", "noodle", "tiger", "squid", "bean", "ghost", "knight", "wizard", "cactus", "koala",
        "shark", "biscuit", "drake", "moth", "pepper", "turtle", "viper", "waffle", "yeti"};

    /** A plausible player name (3-16 of [A-Za-z0-9_]). */
    private String randomName() {
        String a = A[random.nextInt(A.length)];
        String n = N[random.nextInt(N.length)];
        StringBuilder sb = new StringBuilder(16);
        switch (random.nextInt(4)) {
            case 0 -> sb.append(cap(a)).append(cap(n));
            case 1 -> sb.append(a).append('_').append(n);
            case 2 -> sb.append(n).append(a.substring(0, Math.min(3, a.length())));
            default -> sb.append(cap(n));
        }
        if (random.nextInt(3) != 0) {
            sb.append(random.nextInt(random.nextBoolean() ? 100 : 10000));
        }
        String s = sb.toString();
        return s.length() > 16 ? s.substring(0, 16) : s;
    }

    private static String cap(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
