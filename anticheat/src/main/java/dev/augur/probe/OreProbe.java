package dev.augur.probe;

import dev.augur.config.CheckConfig;
import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.security.SecureRandom;
import java.util.SplittableRandom;

/**
 * Placebo-controlled decoy ores, the sending half of the X-ray probe.
 *
 * <p>Around each player Augur keeps a set of <em>decoys</em>: random rock blocks at ore depth whose
 * six neighbours are all opaque, so no face of them can be on any screen. Each decoy is decided by
 * a biased coin when it is created: with probability {@code q} it is <em>sent</em> (the client gets
 * a block change turning it into a diamond or ancient debris ore), otherwise it is a
 * <em>shadow</em> that exists only here. A sent decoy looks exactly like the rock around it to
 * anyone who sees only visible faces, so for a legitimate player sent and shadow decoys are
 * indistinguishable.</p>
 *
 * <p>When the player starts digging the decoy or a block next to one of its faces, it is about to be exposed: a sent
 * one is turned back into its real block right then, so a legitimate miner never finds a fake ore.
 * The decoy counts as <em>reached</em>.
 * Whatever a legitimate player's mining strategy, each reached decoy is then sent with
 * probability exactly {@code q}. A player who digs toward ores it sees through
 * rock reaches sent decoys far more often. {@code ProbeOre} tests that.</p>
 *
 * <p>Decoys are maintained every few ticks for the chunks around the player, from Augur's replica of
 * the player's world, so chunks loaded long ago and blocks the server filled in later count too.
 * Runs on the player's netty thread.</p>
 */
public final class OreProbe {
    /** One decoy. */
    public static final class Decoy {
        public int x;
        public int y;
        public int z;
        public boolean sent;
        public int originalId;
        public int decoyId;
        public long createdTick;
    }

    private static final int[] FACE_X = {0, -1, 1, 0, 0, 0, 0};
    private static final int[] FACE_Y = {0, 0, 0, -1, 1, 0, 0};
    private static final int[] FACE_Z = {0, 0, 0, 0, 0, -1, 1};

    /** Sends a block change to this player's client. */
    public interface BlockSender {
        void send(int x, int y, int z, int id);
    }

    private final boolean enabled;
    private final double sentProbability;
    private final int perChunk;
    private final int radiusChunks;
    private final int refreshTicks;
    private final int triesPerChunk;
    private final int overworldMinY;
    private final int overworldMaxY;
    private final int netherMinY;
    private final int netherMaxY;
    private final double minPlayerDistance;
    private final SplittableRandom random;

    private final Long2ObjectOpenHashMap<Decoy> decoys = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<LongArrayList> byChunk = new Long2ObjectOpenHashMap<>();
    /** Per column: placement tries and how many of them were hidden rock. */
    private final Long2ObjectOpenHashMap<int[]> rockStats = new Long2ObjectOpenHashMap<>();
    private long lastRefreshTick = Long.MIN_VALUE / 2;
    private long sentTotal;
    private long shadowTotal;
    private long exposedByOthers;
    private long passed;

    /** Labels of decoys reached since the last poll (true = sent). */
    private final boolean[] reached = new boolean[64];
    private int reachedCount;
    private int reachedSent;
    private int reachedShadow;

    public OreProbe(CheckConfig config) {
        this.enabled = config.enabled();
        this.sentProbability = Math.max(0.01, Math.min(0.5, config.getDouble("sent-fraction", 0.1)));
        this.perChunk = Math.max(1, config.getInt("decoys-per-chunk", 20));
        this.radiusChunks = Math.max(0, config.getInt("radius-chunks", 2));
        this.refreshTicks = Math.max(1, config.getInt("refresh-ticks", 40));
        this.triesPerChunk = Math.max(1, config.getInt("tries-per-chunk", 24));
        this.overworldMinY = config.getInt("overworld-min-y", -64);
        this.overworldMaxY = config.getInt("overworld-max-y", 16);
        this.netherMinY = config.getInt("nether-min-y", 8);
        this.netherMaxY = config.getInt("nether-max-y", 32);
        this.minPlayerDistance = config.getDouble("min-player-distance", 3.0);
        long seed = config.getInt("seed", 0);
        this.random = seed != 0 ? new SplittableRandom(seed) : new SplittableRandom(new SecureRandom().nextLong());
    }

    public boolean enabled() {
        return enabled;
    }

    public double sentProbability() {
        return sentProbability;
    }

    public int size() {
        return decoys.size();
    }

    public long sentTotal() {
        return sentTotal;
    }

    public long shadowTotal() {
        return shadowTotal;
    }

    public int reachedSent() {
        return reachedSent;
    }

    public int reachedShadow() {
        return reachedShadow;
    }

    public long exposedByOthers() {
        return exposedByOthers;
    }

    public Decoy get(int x, int y, int z) {
        return decoys.get(ClientWorld.blockKey(x, y, z));
    }

    /** Tops up decoys around the player (call between packets: it may send block changes). */
    public void refresh(ClientWorld world, BlockTable table, long tick, double px, double py, double pz,
                        boolean survival, BlockSender sender) {
        if (!enabled || !survival || tick - lastRefreshTick < refreshTicks) {
            return;
        }
        lastRefreshTick = tick;
        boolean nether = world.ultraWarm();
        int minY = Math.max(world.minY() + 1, nether ? netherMinY : overworldMinY);
        int maxY = Math.min(world.maxY() - 2, nether ? netherMaxY : overworldMaxY);
        if (maxY < minY) {
            return;
        }
        int pcx = (int) Math.floor(px) >> 4;
        int pcz = (int) Math.floor(pz) >> 4;
        for (int cx = pcx - radiusChunks; cx <= pcx + radiusChunks; cx++) {
            for (int cz = pcz - radiusChunks; cz <= pcz + radiusChunks; cz++) {
                if (!world.isLoaded(cx << 4, cz << 4)) {
                    continue;
                }
                long ck = ClientWorld.chunkKey(cx, cz);
                LongArrayList list = byChunk.get(ck);
                int have = list == null ? 0 : list.size();
                // Density follows the hidden rock the column actually has: decoys-per-chunk is
                // meant for a column of solid rock at ore depth, and a column with little rock
                // (a mesa, a built block of stone) gets proportionally fewer, so decoys stay as
                // sparse among the rock as in natural terrain.
                int[] stat = rockStats.computeIfAbsent(ck, k -> new int[2]);
                double fraction = (stat[1] + 1.0) / (stat[0] + 2.0);
                int cap = Math.max(1, (int) Math.round(perChunk * Math.min(1.0, fraction / ROCK_REFERENCE)));
                for (int t = 0; t < triesPerChunk && have < cap; t++) {
                    int x = (cx << 4) + 1 + random.nextInt(14);
                    int z = (cz << 4) + 1 + random.nextInt(14);
                    int y = minY + random.nextInt(maxY - minY + 1);
                    stat[0]++;
                    int r = place(world, table, tick, x, y, z, px, py, pz, sender);
                    if (r != PLACE_NOT_ROCK) {
                        stat[1]++;
                    }
                    if (r == PLACE_OK) {
                        have++;
                    }
                }
            }
        }
    }

    private static final int PLACE_OK = 0;
    private static final int PLACE_NOT_ROCK = 1;
    private static final int PLACE_ROCK_SKIPPED = 2;
    /** Hidden-rock fraction of a column of natural terrain at ore depth (decoys-per-chunk applies to it). */
    private static final double ROCK_REFERENCE = 0.8;

    private int place(ClientWorld world, BlockTable table, long tick, int x, int y, int z,
                      double px, double py, double pz, BlockSender sender) {
        int id = world.serverId(x, y, z);
        if (id == ClientWorld.UNLOADED || id != world.id(x, y, z) || id != world.idLate(x, y, z)) {
            return PLACE_NOT_ROCK;
        }
        byte host = table.host(id);
        int decoyId = table.decoyFor(host);
        if (host == BlockTable.HOST_NONE || decoyId < 0) {
            return PLACE_NOT_ROCK;
        }
        if (!hidden(world, table, x, y, z)) {
            return PLACE_NOT_ROCK;
        }
        double dx = x + 0.5 - px;
        double dy = y + 0.5 - py;
        double dz = z + 0.5 - pz;
        if (dx * dx + dy * dy + dz * dz < minPlayerDistance * minPlayerDistance) {
            return PLACE_ROCK_SKIPPED;
        }
        long key = ClientWorld.blockKey(x, y, z);
        if (decoys.containsKey(key) || nearDecoy(x, y, z)) {
            return PLACE_ROCK_SKIPPED;
        }
        Decoy d = new Decoy();
        d.x = x;
        d.y = y;
        d.z = z;
        d.sent = random.nextDouble() < sentProbability;
        d.originalId = id;
        d.decoyId = decoyId;
        d.createdTick = tick;
        decoys.put(key, d);
        byChunk.computeIfAbsent(ClientWorld.chunkKey(x >> 4, z >> 4), k -> new LongArrayList()).add(key);
        if (d.sent) {
            sentTotal++;
            sender.send(x, y, z, decoyId);
        } else {
            shadowTotal++;
        }
        return PLACE_OK;
    }

    /** All six neighbours are opaque full cubes in every state the client may show. */
    private static boolean hidden(ClientWorld world, BlockTable table, int x, int y, int z) {
        return opaque(world, table, x - 1, y, z) && opaque(world, table, x + 1, y, z)
                && opaque(world, table, x, y - 1, z) && opaque(world, table, x, y + 1, z)
                && opaque(world, table, x, y, z - 1) && opaque(world, table, x, y, z + 1);
    }

    private static boolean opaque(ClientWorld world, BlockTable table, int x, int y, int z) {
        int a = world.id(x, y, z);
        int b = world.idLate(x, y, z);
        return a != ClientWorld.UNLOADED && (table.flags(a) & BlockTable.OPAQUE) != 0
                && (table.flags(b) & BlockTable.OPAQUE) != 0;
    }

    private boolean nearDecoy(int x, int y, int z) {
        for (int ix = -1; ix <= 1; ix++) {
            for (int iy = -1; iy <= 1; iy++) {
                for (int iz = -1; iz <= 1; iz++) {
                    if ((ix | iy | iz) != 0 && decoys.containsKey(ClientWorld.blockKey(x + ix, y + iy, z + iz))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * The player started digging a block. Every decoy it would expose (the block itself or a face
     * neighbour) is turned back (sent ones into their real block) before the dig completes, and
     * counts as <em>reached</em>. Which decoys get reached depends on where the player digs, never
     * on whether they were sent, so for a player who cannot see decoys each one is sent with
     * probability exactly {@code q}. (The eye position is kept for diagnostics.)
     */
    public void onDigStart(int bx, int by, int bz, double eyeX, double eyeY, double eyeZ, boolean count,
                           BlockSender sender) {
        if (!enabled || decoys.isEmpty()) {
            return;
        }
        // The dug block and its six face neighbours: digging any of those exposes a face of the
        // decoy (an edge or corner neighbour does not).
        for (int n = 0; n < 7; n++) {
            int ix = FACE_X[n];
            int iy = FACE_Y[n];
            int iz = FACE_Z[n];
            {
                {
                    long key = ClientWorld.blockKey(bx + ix, by + iy, bz + iz);
                    Decoy d = decoys.get(key);
                    if (d == null) {
                        continue;
                    }
                    remove(key, d);
                    if (d.sent) {
                        sender.send(d.x, d.y, d.z, d.originalId);
                    }
                    if (!count) {
                        // Creative or spectator: turned back, but such a player is not tested.
                        continue;
                    }
                    if (d.sent) {
                        reachedSent++;
                    } else {
                        reachedShadow++;
                    }
                    if (reachedCount < reached.length) {
                        reached[reachedCount++] = d.sent;
                    }
                }
            }
        }
    }

    public long passed() {
        return passed;
    }

    /** Labels of the decoys reached since the last call (true = sent), oldest first. */
    public int pollReached(boolean[] out) {
        int n = Math.min(out.length, reachedCount);
        System.arraycopy(reached, 0, out, 0, n);
        reachedCount = 0;
        return n;
    }

    /**
     * A server block change passed through the encoder. A change at a decoy replaces it (our own
     * decoy packet is recognised and ignored); a change that opens a neighbour of a sent decoy
     * would expose it, so it is turned back at once and dropped without counting.
     */
    public void onServerBlockChange(int x, int y, int z, int id, BlockTable table, BlockSender sender) {
        if (decoys.isEmpty()) {
            return;
        }
        long key = ClientWorld.blockKey(x, y, z);
        Decoy at = decoys.get(key);
        if (at != null) {
            if (at.sent && id == at.decoyId) {
                return;
            }
            remove(key, at);
            return;
        }
        if ((table.flags(id) & BlockTable.OPAQUE) != 0) {
            return;
        }
        expose(x - 1, y, z, sender);
        expose(x + 1, y, z, sender);
        expose(x, y - 1, z, sender);
        expose(x, y + 1, z, sender);
        expose(x, y, z - 1, sender);
        expose(x, y, z + 1, sender);
    }

    private void expose(int x, int y, int z, BlockSender sender) {
        long key = ClientWorld.blockKey(x, y, z);
        Decoy d = decoys.get(key);
        if (d == null) {
            return;
        }
        remove(key, d);
        exposedByOthers++;
        if (d.sent) {
            sender.send(d.x, d.y, d.z, d.originalId);
        }
    }

    /** The client forgot a chunk column: its decoys are gone with it. */
    public void onUnloadColumn(int cx, int cz) {
        rockStats.remove(ClientWorld.chunkKey(cx, cz));
        LongArrayList list = byChunk.remove(ClientWorld.chunkKey(cx, cz));
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                decoys.remove(list.getLong(i));
            }
        }
    }

    /** A (re)sent chunk column replaces every decoy in it. */
    public void onLoadColumn(int cx, int cz) {
        onUnloadColumn(cx, cz);
    }

    public void clear() {
        decoys.clear();
        byChunk.clear();
        rockStats.clear();
        reachedCount = 0;
    }

    private void remove(long key, Decoy d) {
        decoys.remove(key);
        LongArrayList list = byChunk.get(ClientWorld.chunkKey(d.x >> 4, d.z >> 4));
        if (list != null) {
            list.rem(key);
        }
    }
}
