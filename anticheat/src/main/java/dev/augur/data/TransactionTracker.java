package dev.augur.data;

import dev.augur.data.ring.LongRing;

/**
 * Transaction (Play PING / PONG) bookkeeping for one player.
 *
 * <p>The server sends a ping at the end of every tick. Because the connection is an ordered
 * stream, when the client answers ping {@code N} it has processed every packet that was sent
 * before ping {@code N}. Each ping gets a local, monotonically increasing <em>sequence</em>
 * number at the moment it passes through the encoder; everything else (entity positions,
 * velocity) is tagged with the sequence of the last ping sent before it.</p>
 *
 * <p>Only the netty thread of this player touches the sequence state. The main thread only
 * allocates ids through {@link #nextId()}.</p>
 */
public final class TransactionTracker {
    /** Our ping ids carry this tag in the high bits so foreign pings are ignored. */
    public static final int TAG = 0x41000000;
    public static final int TAG_MASK = 0xFF000000;

    private static final int CAPACITY = 1024;

    // Main-thread state.
    private int idCounter;
    /**
     * When the main thread created each ping (indexed by id). The encoder runs on the netty thread
     * that also reads this player's packets, so when that thread falls behind it stamps pings and
     * reads answers equally late and the encoder-to-answer RTT hides the backlog. The creation
     * time is on the server's real timeline.
     */
    private final long[] createdAt = new long[CAPACITY];
    /** Pings sent by the aim probe right behind a shifted packet (indexed by id). */
    private final boolean[] probePing = new boolean[CAPACITY];

    // Netty-thread state: FIFO of in-flight pings.
    private final int[] pendingIds = new int[CAPACITY];
    private final long[] pendingSeq = new long[CAPACITY];
    private final long[] pendingSentAt = new long[CAPACITY];
    private final long[] pendingCreatedAt = new long[CAPACITY];
    private final boolean[] pendingProbe = new boolean[CAPACITY];
    private boolean lastAckProbe;
    private int pendingHead;
    private volatile int pendingSize;

    private long sentSeq;
    private long ackedSeq;
    private long lastAckNanos;
    private long lastAckSentNanos;
    private long lastAckCreatedNanos;
    private int lastAckId;
    private long lastRttNanos;
    private int outOfOrder;

    private final LongRing rtt = new LongRing(TickHistory.CAPACITY);
    private final long[] scratch = new long[TickHistory.CAPACITY];

    public static boolean isOurs(int id) {
        return (id & TAG_MASK) == TAG;
    }

    /** Allocate the next id, or return 0 when too many pings are unanswered (main or netty thread). */
    public int nextId() {
        return nextId(false);
    }

    /** Allocate an id for a ping the aim probe sends right behind a shifted packet. */
    public int nextProbeId() {
        return nextId(true);
    }

    private synchronized int nextId(boolean probe) {
        if (pendingSize >= CAPACITY - 8) {
            return 0;
        }
        idCounter = (idCounter + 1) & 0x00FFFFFF;
        int id = TAG | idCounter;
        probePing[id & (CAPACITY - 1)] = probe;
        markCreated(id, System.nanoTime());
        return id;
    }

    /** Records when a ping was created (main thread; also used by tests). */
    public void markCreated(int id, long nanos) {
        createdAt[id & (CAPACITY - 1)] = nanos;
    }

    /** Netty thread: our ping passed through the encoder. */
    public void onSent(int id, long nowNanos) {
        if (pendingSize >= CAPACITY) {
            return;
        }
        int slot = (pendingHead + pendingSize) % CAPACITY;
        pendingIds[slot] = id;
        pendingSeq[slot] = ++sentSeq;
        pendingSentAt[slot] = nowNanos;
        long created = createdAt[id & (CAPACITY - 1)];
        pendingCreatedAt[slot] = created > 0L && created <= nowNanos ? created : nowNanos;
        pendingProbe[slot] = probePing[id & (CAPACITY - 1)];
        pendingSize = pendingSize + 1;
    }

    /**
     * Netty thread: the client answered a ping.
     *
     * @return true if the pong was one of ours (callers should then advance ack-dependent state)
     */
    public boolean onPong(int id, long nowNanos) {
        if (!isOurs(id)) {
            return false;
        }
        // The stream is ordered: the pong must match the oldest in-flight ping. Anything else
        // means the client skipped or reordered a response; resynchronise on the matching id.
        int size = pendingSize;
        for (int i = 0; i < size; i++) {
            int slot = (pendingHead + i) % CAPACITY;
            if (pendingIds[slot] == id) {
                if (i != 0) {
                    outOfOrder++;
                }
                ackedSeq = pendingSeq[slot];
                lastAckSentNanos = pendingSentAt[slot];
                lastAckCreatedNanos = pendingCreatedAt[slot];
                lastAckId = id;
                lastAckProbe = pendingProbe[slot];
                lastRttNanos = nowNanos - pendingSentAt[slot];
                rtt.push(lastRttNanos);
                lastAckNanos = nowNanos;
                pendingHead = (slot + 1) % CAPACITY;
                pendingSize = size - i - 1;
                return true;
            }
        }
        outOfOrder++;
        return false;
    }

    /** Sequence of the most recent ping sent (netty thread). */
    public long sentSeq() {
        return sentSeq;
    }

    /** Sequence of the most recent ping the client acknowledged (netty thread). */
    public long ackedSeq() {
        return ackedSeq;
    }

    public long lastAckNanos() {
        return lastAckNanos;
    }

    /** When the most recently acknowledged ping passed through the encoder (server clock). */
    public long lastAckSentNanos() {
        return lastAckSentNanos;
    }

    public int lastAckId() {
        return lastAckId;
    }

    /** The most recent answer was to an aim-probe ping (not one of the per-tick pings). */
    public boolean lastAckProbe() {
        return lastAckProbe;
    }

    /** When the main thread created the most recently acknowledged ping (server clock). */
    public long lastAckCreatedNanos() {
        return lastAckCreatedNanos;
    }

    /** Sequence numbers sent and not yet answered (oldest first) are older than this many nanos. */
    public long oldestPendingAgeNanos(long now) {
        return pendingSize == 0 ? 0L : now - pendingSentAt[pendingHead];
    }

    public int pendingCount() {
        return pendingSize;
    }

    public int outOfOrderCount() {
        return outOfOrder;
    }

    public double lastRttMillis() {
        return lastRttNanos / 1.0E6;
    }

    /** Median transaction round-trip over the last 100 acknowledgements, in milliseconds. */
    public double medianRttMillis() {
        return rtt.median(scratch) / 1.0E6;
    }

    public LongRing rttHistory() {
        return rtt;
    }
}
