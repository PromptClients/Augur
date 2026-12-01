package dev.augur.world;

import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * The world as one player's client sees it, rebuilt from the chunk and block-change packets the
 * server sent to that player.
 *
 * <p><b>Latency.</b> A server block change is not visible to the client until it processes the
 * packet. Every change is therefore recorded with the transaction sequence of the last ping sent
 * before it; until the client has acknowledged the ping <em>after</em> it, both the old and the
 * new state are possible. {@link #id} returns the newest state and {@link #idLate} the oldest
 * possible one, so the prediction engine can evaluate both when a pending change is nearby.</p>
 *
 * <p><b>Client prediction.</b> Since 1.19 the client applies its own block placements and breaks
 * immediately and the server confirms later. Positions the player just placed against or broke are
 * held as predictions (solid / air) until they expire.</p>
 *
 * <p>Owned by the player's netty thread; chunk sections are PacketEvents' palette-compressed
 * {@link BaseChunk}s, which are only read, never written (changes live in per-column overlays).</p>
 */
public final class ClientWorld {
    /** Returned for positions in chunks the client has not received. */
    public static final int UNLOADED = -1;

    private static final int MAX_PENDING = 512;
    private static final int MAX_PREDICTED = 32;

    private final Long2ObjectOpenHashMap<Column> columns = new Long2ObjectOpenHashMap<>();
    /** One-entry cache in front of {@link #columns}: collision gathering reads neighbouring blocks. */
    private long cachedKey = Long.MIN_VALUE;
    private Column cachedColumn;

    private Column column(int cx, int cz) {
        long key = chunkKey(cx, cz);
        if (key != cachedKey) {
            cachedColumn = columns.get(key);
            cachedKey = key;
        }
        return cachedColumn;
    }

    private void invalidateColumnCache() {
        cachedKey = Long.MIN_VALUE;
        cachedColumn = null;
    }
    private int minY = -64;
    private int height = 384;

    // Pending server changes (FIFO, sequence-ordered).
    private final long[] pendingPos = new long[MAX_PENDING];
    private final int[] pendingOld = new int[MAX_PENDING];
    private final long[] pendingSeq = new long[MAX_PENDING];
    private int pendingHead;
    private int pendingCount;

    // Client-side predictions.
    private final long[] predictedPos = new long[MAX_PREDICTED];
    private final int[] predictedId = new int[MAX_PREDICTED];
    private final long[] predictedUntil = new long[MAX_PREDICTED];
    private final int[] predictedSequence = new int[MAX_PREDICTED];
    private int predictedCount;

    private long revision;

    // 0.12.0: shulker box lids the client may be animating, from the block events it was sent.
    // Value: {open (1/0), seq of the last ping sent before the event, client ticks since the
    // client processed a close (-1 until then)}.
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<long[]> shulkerLids =
            new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    /** Client ticks a lid moves after its close event (0.1 per tick from 1.0) plus margin. */
    static final int LID_SETTLE_TICKS = 12;

    static final class Column {
        final BaseChunk[] sections;
        Int2IntOpenHashMap overlay;

        Column(BaseChunk[] sections) {
            this.sections = sections;
        }
    }

    public static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    public static long blockKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    public void setDimension(int minY, int height) {
        if (minY != this.minY || height != this.height) {
            this.minY = minY;
            this.height = height;
            clear();
        }
    }

    public int minY() {
        return minY;
    }

    private volatile boolean ultraWarm;

    /** Nether-like dimension: lava pushes entities 0.007 per tick instead of 0.0023333. */
    public void setUltraWarm(boolean ultraWarm) {
        this.ultraWarm = ultraWarm;
    }

    public boolean ultraWarm() {
        return ultraWarm;
    }

    private volatile boolean bedWorks = true;
    private volatile boolean anchorWorks;

    /** The dimension type's {@code bed_works} and {@code respawn_anchor_works} (0.13.0). */
    public void setSpawnBlocks(boolean bedWorks, boolean anchorWorks) {
        this.bedWorks = bedWorks;
        this.anchorWorks = anchorWorks;
    }

    /** Beds explode when used here (the Nether and the End in vanilla). */
    public boolean bedExplodes() {
        return !bedWorks;
    }

    /** Charged respawn anchors explode when used here (everywhere but the Nether in vanilla). */
    public boolean anchorExplodes() {
        return !anchorWorks;
    }

    public int maxY() {
        return minY + height;
    }

    public void clear() {
        columns.clear();
        invalidateColumnCache();
        pendingCount = 0;
        predictedCount = 0;
        shulkerLids.clear();
        revision++;
    }

    // ---------------------------------------------------------------------------------------
    // Shulker box lids (0.12.0)
    // ---------------------------------------------------------------------------------------

    /**
     * A shulker box block event passed through the encoder ({@code ShulkerBoxBlockEntity.triggerEvent}
     * type 1: the number of players viewing it). Opening grows the box by up to half a block toward
     * its facing and pushes entities; closing shrinks it back over ten client ticks.
     */
    public void shulkerEvent(int x, int y, int z, boolean open, long seq) {
        shulkerLids.put(blockKey(x, y, z), new long[] {open ? 1L : 0L, seq, -1L});
        revision++;
    }

    /** Once per client tick: closes the client has processed settle after {@link #LID_SETTLE_TICKS}. */
    public void tickShulkerLids(long ackedSeq) {
        if (shulkerLids.isEmpty()) {
            return;
        }
        var it = shulkerLids.long2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            long[] r = it.next().getValue();
            if (r[0] != 0L || ackedSeq < r[1] + 1) {
                continue;
            }
            if (++r[2] > LID_SETTLE_TICKS) {
                it.remove();
                revision++;
            }
        }
    }

    /** The client may be showing this shulker box open or with its lid moving (its shape is not the cube). */
    public boolean shulkerLidMoving(int x, int y, int z) {
        return !shulkerLids.isEmpty() && shulkerLids.containsKey(blockKey(x, y, z));
    }

    public int shulkerLidCount() {
        return shulkerLids.size();
    }

    public void loadColumn(int cx, int cz, BaseChunk[] sections) {
        columns.put(chunkKey(cx, cz), new Column(sections));
        invalidateColumnCache();
        revision++;
    }

    public void unloadColumn(int cx, int cz) {
        columns.remove(chunkKey(cx, cz));
        invalidateColumnCache();
        revision++;
    }

    public boolean isLoaded(int blockX, int blockZ) {
        return columns.containsKey(chunkKey(blockX >> 4, blockZ >> 4));
    }

    public int columnCount() {
        return columns.size();
    }

    /** Changes whenever chunks load/unload or blocks change; lets callers cache derived data. */
    public long revision() {
        return revision;
    }

    // ---------------------------------------------------------------------------------------
    // Server block changes
    // ---------------------------------------------------------------------------------------

    /** A server block change passed through the encoder; {@code seq} is the last ping sent before it. */
    public void setBlock(int x, int y, int z, int id, long seq) {
        Column c = column(x >> 4, z >> 4);
        if (c == null || y < minY || y >= minY + height) {
            return;
        }
        int old = read(c, x, y, z);
        if (old == id) {
            return;
        }
        if (!shulkerLids.isEmpty()) {
            shulkerLids.remove(blockKey(x, y, z));
        }
        if (c.overlay == null) {
            c.overlay = new Int2IntOpenHashMap();
        }
        c.overlay.put(localIndex(x, y, z), id);
        if (pendingCount == MAX_PENDING) {
            pendingHead = (pendingHead + 1) % MAX_PENDING;
            pendingCount--;
        }
        int slot = (pendingHead + pendingCount) % MAX_PENDING;
        pendingPos[slot] = blockKey(x, y, z);
        pendingOld[slot] = old;
        pendingSeq[slot] = seq;
        pendingCount++;
        revision++;
    }

    /** Drops pending changes the client has definitely applied (the ping after them was answered). */
    public void acknowledge(long ackedSeq) {
        acknowledgePending(ackedSeq);
    }

    private void addPending(long key, int old, long seq) {
        if (pendingCount == MAX_PENDING) {
            pendingHead = (pendingHead + 1) % MAX_PENDING;
            pendingCount--;
        }
        int slot = (pendingHead + pendingCount) % MAX_PENDING;
        pendingPos[slot] = key;
        pendingOld[slot] = old;
        pendingSeq[slot] = seq;
        pendingCount++;
        revision++;
    }

    private void acknowledgePending(long ackedSeq) {
        while (pendingCount > 0 && pendingSeq[pendingHead] + 1 <= ackedSeq) {
            pendingHead = (pendingHead + 1) % MAX_PENDING;
            pendingCount--;
        }
    }

    public int pendingCount() {
        return pendingCount;
    }

    // ---------------------------------------------------------------------------------------
    // Client predictions
    // ---------------------------------------------------------------------------------------

    /** The client is predicted to show {@code id} at this position until {@code untilTick}. */
    public void predict(int x, int y, int z, int id, long untilTick) {
        predict(x, y, z, id, untilTick, Integer.MAX_VALUE);
    }

    /**
     * Like {@link #predict(int, int, int, int, long)}, for the action with block-prediction
     * {@code sequence}: the client keeps the prediction until the server acknowledges that sequence.
     */
    public void predict(int x, int y, int z, int id, long untilTick, int sequence) {
        long key = blockKey(x, y, z);
        for (int i = 0; i < predictedCount; i++) {
            if (predictedPos[i] == key) {
                predictedId[i] = id;
                predictedUntil[i] = untilTick;
                predictedSequence[i] = sequence;
                return;
            }
        }
        if (predictedCount == MAX_PREDICTED) {
            // Drop the one closest to expiry.
            int victim = 0;
            for (int i = 1; i < predictedCount; i++) {
                if (predictedUntil[i] < predictedUntil[victim]) {
                    victim = i;
                }
            }
            removePrediction(victim);
        }
        predictedPos[predictedCount] = key;
        predictedId[predictedCount] = id;
        predictedUntil[predictedCount] = untilTick;
        predictedSequence[predictedCount] = sequence;
        predictedCount++;
        revision++;
    }

    /**
     * ClientboundBlockChangedAckPacket passed through the encoder: once the client processes it, it
     * drops its predictions up to {@code sequence} and shows the server's state. Until then both are
     * possible, so the prediction becomes a pending change (old = predicted, new = server).
     */
    public void acknowledgePredictions(int sequence, long seq) {
        for (int i = predictedCount - 1; i >= 0; i--) {
            if (predictedSequence[i] <= sequence) {
                addPending(predictedPos[i], predictedId[i], seq);
                removePrediction(i);
            }
        }
    }

    public void expirePredictions(long tick) {
        for (int i = predictedCount - 1; i >= 0; i--) {
            if (predictedUntil[i] < tick) {
                removePrediction(i);
            }
        }
    }

    private void removePrediction(int i) {
        int last = --predictedCount;
        predictedPos[i] = predictedPos[last];
        predictedId[i] = predictedId[last];
        predictedUntil[i] = predictedUntil[last];
        predictedSequence[i] = predictedSequence[last];
        revision++;
    }

    public int predictedCount() {
        return predictedCount;
    }

    // ---------------------------------------------------------------------------------------
    // Reads
    // ---------------------------------------------------------------------------------------

    /** Newest state the client may be showing (predictions applied), or {@link #UNLOADED}. */
    public int id(int x, int y, int z) {
        if (predictedCount > 0) {
            long key = blockKey(x, y, z);
            for (int i = 0; i < predictedCount; i++) {
                if (predictedPos[i] == key) {
                    return predictedId[i];
                }
            }
        }
        return serverId(x, y, z);
    }

    /** Oldest state the client may still be showing (pending server changes undone, no predictions). */
    public int idLate(int x, int y, int z) {
        if (pendingCount > 0) {
            long key = blockKey(x, y, z);
            for (int i = 0; i < pendingCount; i++) {
                int slot = (pendingHead + i) % MAX_PENDING;
                if (pendingPos[slot] == key) {
                    return pendingOld[slot];
                }
            }
        }
        return serverId(x, y, z);
    }

    /** Newest state the server sent (no predictions). */
    public int serverId(int x, int y, int z) {
        if (y < minY || y >= minY + height) {
            return 0;
        }
        Column c = column(x >> 4, z >> 4);
        if (c == null) {
            return UNLOADED;
        }
        return read(c, x, y, z);
    }

    /** True if any pending change or prediction lies inside the block range (inclusive). */
    public boolean uncertainIn(int minX, int minYb, int minZ, int maxX, int maxYb, int maxZ) {
        for (int i = 0; i < pendingCount; i++) {
            long key = pendingPos[(pendingHead + i) % MAX_PENDING];
            if (inRange(key, minX, minYb, minZ, maxX, maxYb, maxZ)) {
                return true;
            }
        }
        for (int i = 0; i < predictedCount; i++) {
            if (inRange(predictedPos[i], minX, minYb, minZ, maxX, maxYb, maxZ)) {
                return true;
            }
        }
        return false;
    }

    private static boolean inRange(long key, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        int x = (int) (key >> 38);
        int z = (int) (key << 26 >> 38);
        int y = (int) (key << 52 >> 52);
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ && y >= minY && y <= maxY;
    }

    private int read(Column c, int x, int y, int z) {
        if (c.overlay != null) {
            int v = c.overlay.getOrDefault(localIndex(x, y, z), Integer.MIN_VALUE);
            if (v != Integer.MIN_VALUE) {
                return v;
            }
        }
        int section = (y - minY) >> 4;
        if (section < 0 || section >= c.sections.length) {
            return 0;
        }
        BaseChunk s = c.sections[section];
        if (s == null) {
            return 0;
        }
        return s.getBlockId(x & 15, y & 15, z & 15);
    }

    private int localIndex(int x, int y, int z) {
        return ((y - minY) << 8) | ((z & 15) << 4) | (x & 15);
    }
}
