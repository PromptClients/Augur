package dev.augur.data;

import dev.augur.util.AABB;

/**
 * One entity as seen by one observing player, reconstructed from the packets the server sent to
 * that player.
 *
 * <p>Positions are decoded exactly like the vanilla client ({@code VecDeltaCodec}: relative moves
 * are applied on a 1/4096 grid). Every time a transaction ping is sent and the position changed
 * since the previous ping, a snapshot {@code (seq, x, y, z)} is stored. "Position as of ping N"
 * is the newest snapshot with {@code seq <= N}: once the client acknowledges ping N it has
 * applied at least that position.</p>
 *
 * <p>Vanilla clients do not render (or ray-trace against) the raw position: every update restarts a
 * 3-step interpolation ({@code LivingEntity.lerpTo}). We simulate that interpolation once per
 * observer client tick under two bounding assumptions about when in-flight updates were
 * processed:</p>
 * <ul>
 *   <li><b>late</b>: an update is applied only once it is acknowledged (ping N sent after it was
 *       answered);</li>
 *   <li><b>early</b>: an update is applied as soon as it could have been (the ping before it was
 *       answered).</li>
 * </ul>
 * <p>The client's real view lies between the two.</p>
 */
public final class TrackedEntity {
    public static final int SNAPSHOTS = 64;
    /** Vanilla {@code LivingEntity} interpolation steps for move/teleport packets. */
    public static final int LERP_STEPS = 3;

    public final int id;
    public final boolean player;
    /**
     * 0.14.0: pushes the local player when their boxes overlap (players and living mobs, see
     * {@link dev.augur.world.EntitySizes#pushesPlayers}).
     */
    public final boolean pusher;
    /** Entity type key without namespace ("player", "end_crystal", ...). */
    public final String type;
    /** Hitbox at scale 1 (the type's dimensions). */
    public final double baseWidth;
    public final double baseHeight;
    /**
     * Hitbox the client may be using: the type's dimensions times the entity's {@code scale}
     * attribute (0.12.0; while a scale change is in flight, the larger of the old and new one).
     */
    public double width;
    public double height;
    private double scale = 1.0;
    private double pendingScale = 1.0;
    private long scaleSeq = -1L;
    private int scaleAckedTicks;

    /**
     * 0.12.0: consecutive observer ticks in which both views stood still on the newest position the
     * server sent (no update in flight, interpolation finished). A boat interpolates over ten client
     * ticks, so a boat still for more than that is exactly where the server put it.
     */
    private int stillTicks;
    /** Shulker peek (0-100) the server sent last, and the seq it was sent after (-1: from spawn). */
    private int peek;
    private long peekSeq = -1L;
    /** Observer ticks since the client processed the last peek change. */
    private int peekSettled = Integer.MAX_VALUE / 2;

    // Latest position the server sent (decoded like the client) and its version.
    private double x;
    private double y;
    private double z;
    private long version;
    private boolean dirty = true;

    private final long[] snapSeq = new long[SNAPSHOTS];
    private final long[] snapVersion = new long[SNAPSHOTS];
    private final double[] snapX = new double[SNAPSHOTS];
    private final double[] snapY = new double[SNAPSHOTS];
    private final double[] snapZ = new double[SNAPSHOTS];
    private int snapHead;
    private int snapSize;

    private final View late = new View();
    private final View early = new View();

    // Aim probe offset contained in x/z (blocks) and its interpolated share of each view. Views are
    // linear in their targets, so (view - offset view) is exactly what the client would render
    // without the probe.
    private double probeX;
    private double probeZ;
    private final double[] snapProbeX = new double[SNAPSHOTS];
    private final double[] snapProbeZ = new double[SNAPSHOTS];
    private final View lateProbe = new View();
    private final View earlyProbe = new View();

    // Raw targets resolved on the last view advance.
    private double lateTargetX;
    private double lateTargetY;
    private double lateTargetZ;
    private double earlyTargetX;
    private double earlyTargetY;
    private double earlyTargetZ;

    int listIndex = -1;

    /**
     * Observer client tick until which this entity's motion is dominated by knockback the server
     * just applied. Knockback from the observer's own hit pushes the target along the observer's
     * aim, so that motion is not independent of the observer's rotation.
     */
    public long knockbackUntilTick = Long.MIN_VALUE;

    /** Transaction sequence of the last ping sent before this entity's spawn packet. */
    public long spawnSeq;

    /** Interpolated client view under one timing assumption. */
    static final class View {
        boolean initialised;
        long targetVersion = Long.MIN_VALUE;
        double x;
        double y;
        double z;
        double tx;
        double ty;
        double tz;
        int steps;

        void advance(long version, double px, double py, double pz) {
            if (!initialised) {
                x = tx = px;
                y = ty = py;
                z = tz = pz;
                targetVersion = version;
                steps = 0;
                initialised = true;
                return;
            }
            if (version != targetVersion) {
                tx = px;
                ty = py;
                tz = pz;
                targetVersion = version;
                steps = LERP_STEPS;
            }
            if (steps > 0) {
                x += (tx - x) / steps;
                y += (ty - y) / steps;
                z += (tz - z) / steps;
                steps--;
            }
        }
    }

    public TrackedEntity(int id, boolean player, double width, double height, double x, double y, double z) {
        this(id, player ? "player" : "unknown", player, width, height, x, y, z);
    }

    public TrackedEntity(int id, String type, boolean player, double width, double height, double x, double y, double z) {
        this.id = id;
        this.type = type;
        this.player = player;
        this.pusher = player || dev.augur.world.EntitySizes.pushesPlayers(type);
        this.baseWidth = width;
        this.baseHeight = height;
        this.width = width;
        this.height = height;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    /** Absolute position update (spawn / teleport / position sync). */
    public void setPosition(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.version++;
        this.dirty = true;
    }

    /** Relative move, given the PacketEvents-decoded delta in blocks. */
    public void relativeMove(double deltaX, double deltaY, double deltaZ) {
        this.x = decodeRelative(this.x, deltaX);
        this.y = decodeRelative(this.y, deltaY);
        this.z = decodeRelative(this.z, deltaZ);
        this.version++;
        this.dirty = true;
    }

    /** Mirrors {@code VecDeltaCodec.decode}: base is snapped to the 1/4096 grid before adding. */
    static double decodeRelative(double base, double delta) {
        long raw = Math.round(delta * 4096.0);
        if (raw == 0L) {
            return base;
        }
        return (Math.round(base * 4096.0) + raw) / 4096.0;
    }

    /** Called when a transaction ping with sequence {@code seq} is sent to the observer. */
    public void onPingSent(long seq) {
        if (!dirty && snapSize > 0) {
            return;
        }
        snapSeq[snapHead] = seq;
        snapVersion[snapHead] = version;
        snapX[snapHead] = x;
        snapY[snapHead] = y;
        snapZ[snapHead] = z;
        snapProbeX[snapHead] = probeX;
        snapProbeZ[snapHead] = probeZ;
        snapHead = (snapHead + 1) % SNAPSHOTS;
        if (snapSize < SNAPSHOTS) {
            snapSize++;
        }
        dirty = false;
    }

    private int snapIndex(int age) {
        return (snapHead - 1 - age + SNAPSHOTS) % SNAPSHOTS;
    }

    /** Snapshot index of the newest snapshot with {@code seq <= target}; the oldest if none. -1 if empty. */
    private int indexAtOrBefore(long target) {
        for (int age = 0; age < snapSize; age++) {
            int i = snapIndex(age);
            if (snapSeq[i] <= target) {
                return i;
            }
        }
        return snapSize > 0 ? snapIndex(snapSize - 1) : -1;
    }

    /**
     * Advances both simulated client views by one observer client tick.
     *
     * @param ackedSeq newest ping the observer acknowledged
     * @param sentSeq  newest ping sent to the observer
     */
    public void advanceView(long ackedSeq, long sentSeq) {
        int li = indexAtOrBefore(ackedSeq);
        long lateVersion;
        if (li >= 0) {
            lateTargetX = snapX[li];
            lateTargetY = snapY[li];
            lateTargetZ = snapZ[li];
            lateVersion = snapVersion[li];
            lateProbe.advance(lateVersion, snapProbeX[li], 0.0, snapProbeZ[li]);
        } else {
            lateTargetX = x;
            lateTargetY = y;
            lateTargetZ = z;
            lateVersion = version;
            lateProbe.advance(lateVersion, probeX, 0.0, probeZ);
        }
        late.advance(lateVersion, lateTargetX, lateTargetY, lateTargetZ);

        long earlyVersion;
        if (ackedSeq + 1 > sentSeq || li < 0) {
            earlyTargetX = x;
            earlyTargetY = y;
            earlyTargetZ = z;
            earlyVersion = version;
            earlyProbe.advance(earlyVersion, probeX, 0.0, probeZ);
        } else {
            int ei = indexAtOrBefore(ackedSeq + 1);
            earlyTargetX = snapX[ei];
            earlyTargetY = snapY[ei];
            earlyTargetZ = snapZ[ei];
            earlyVersion = snapVersion[ei];
            earlyProbe.advance(earlyVersion, snapProbeX[ei], 0.0, snapProbeZ[ei]);
        }
        early.advance(earlyVersion, earlyTargetX, earlyTargetY, earlyTargetZ);
        // Converged on the newest position (a re-sync to the same position is no movement).
        boolean still = near(late.x, x) && near(late.y, y) && near(late.z, z) && near(early.x, x) && near(early.y, y)
                && near(early.z, z) && near(lateTargetX, x) && near(lateTargetY, y) && near(lateTargetZ, z);
        stillTicks = still ? Math.min(stillTicks + 1, 1 << 20) : 0;
        // 0.13.0: the client resizes an entity one tick after the attribute packet (LivingEntity.tick
        // refreshes dirty attributes after aiStep), so the larger box stays one tick past the answer.
        if (scaleSeq >= 0L && ackedSeq >= scaleSeq + 1 && ++scaleAckedTicks >= 2) {
            scale = pendingScale;
            scaleSeq = -1L;
            scaleAckedTicks = 0;
            width = baseWidth * scale;
            height = baseHeight * scale;
        }
        if (peekSeq >= 0L && ackedSeq >= peekSeq + 1) {
            peekSettled = 0;
            peekSeq = -1L;
        } else if (peekSeq < 0L && peekSettled < Integer.MAX_VALUE / 2) {
            peekSettled++;
        }
    }

    private static boolean near(double a, double b) {
        return Math.abs(a - b) < 1.0E-7;
    }

    /** 0.12.0: the entity's {@code scale} attribute changed (sent after ping {@code seq}). */
    public void setScale(double newScale, long seq) {
        if (!(newScale > 0.0) || Double.isInfinite(newScale)) {
            return;
        }
        pendingScale = newScale;
        scaleSeq = seq;
        scaleAckedTicks = 0;
        double m = Math.max(scale, newScale);
        width = baseWidth * m;
        height = baseHeight * m;
    }

    /** 0.12.0: a shulker's peek amount (entity data, 0-100) was sent after ping {@code seq}. */
    public void setPeek(int value, long seq) {
        if (value != peek) {
            peek = value;
            peekSeq = seq;
        }
    }

    /** Both views have stood still on the newest server position for at least {@code ticks} ticks. */
    public boolean settled(int ticks) {
        return stillTicks >= ticks;
    }

    /**
     * A shulker with its shell shut ({@code peek == 0}) for long enough that the client's peek
     * animation (0.05 per tick) has finished: its collision box is the unit cube.
     */
    public boolean shulkerClosed(int ticks) {
        return peek == 0 && peekSeq < 0L && peekSettled >= ticks;
    }

    /**
     * Union of every hitbox the observer's client could have been ray-tracing against right now:
     * the late and early interpolated views, plus the raw targets they are converging on (covers
     * clients whose interpolation ran ahead of the simulation, e.g. after idle ticks).
     *
     * @return false if nothing is known about the entity yet
     */
    public boolean buildCandidateBox(boolean includeRawTargets, AABB out) {
        out.clear();
        if (!late.initialised) {
            out.unionEntity(x, y, z, width, height);
            return true;
        }
        out.unionEntity(late.x, late.y, late.z, width, height);
        out.unionEntity(early.x, early.y, early.z, width, height);
        if (includeRawTargets) {
            out.unionEntity(lateTargetX, lateTargetY, lateTargetZ, width, height);
            out.unionEntity(earlyTargetX, earlyTargetY, earlyTargetZ, width, height);
        }
        if (lateProbe.x != 0.0 || lateProbe.z != 0.0 || earlyProbe.x != 0.0 || earlyProbe.z != 0.0
                || probeX != 0.0 || probeZ != 0.0) {
            // While the aim probe shifts this entity, also accept where it would be without the
            // shift: a probe must never make a legitimate hit look long.
            out.unionEntity(trueLateX(), late.y, trueLateZ(), width, height);
            out.unionEntity(trueEarlyX(), early.y, trueEarlyZ(), width, height);
            // And a margin of one shift sideways: grazing view rays are sensitive to sideways
            // errors, and a probe must never turn a legitimate hit into a long one.
            double m = Math.max(Math.max(Math.abs(probeX), Math.abs(probeZ)),
                    Math.max(Math.max(Math.abs(lateProbe.x), Math.abs(lateProbe.z)),
                            Math.max(Math.abs(earlyProbe.x), Math.abs(earlyProbe.z))));
            out.minX -= m;
            out.minZ -= m;
            out.maxX += m;
            out.maxZ += m;
        }
        return true;
    }

    /**
     * Hitbox at a raw snapshot older than what the client has acknowledged: {@code olderBy}
     * snapshots before the newest one with {@code seq <= ackedSeq}. Used to recognise backtrack
     * (the client shows entities older than it admits to having processed).
     *
     * @return false if there is no such snapshot
     */
    public boolean olderBox(long ackedSeq, int olderBy, AABB out) {
        int age = -1;
        for (int a = 0; a < snapSize; a++) {
            if (snapSeq[snapIndex(a)] <= ackedSeq) {
                age = a;
                break;
            }
        }
        if (age < 0 || age + olderBy >= snapSize) {
            return false;
        }
        int i = snapIndex(age + olderBy);
        out.setEntity(snapX[i], snapY[i], snapZ[i], width, height);
        return true;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    public boolean hasView() {
        return late.initialised;
    }

    /** Late (acknowledged-only) interpolated view. */
    public double viewX() {
        return late.x;
    }

    public double viewY() {
        return late.y;
    }

    public double viewZ() {
        return late.z;
    }

    /** Early (as-soon-as-possible) interpolated view. */
    public double earlyViewX() {
        return early.x;
    }

    public double earlyViewY() {
        return early.y;
    }

    public double earlyViewZ() {
        return early.z;
    }

    /** The aim probe offset now contained in the raw position (blocks), set with each modified packet. */
    public void setProbeOffset(double ox, double oz) {
        probeX = ox;
        probeZ = oz;
    }

    public double probeOffsetX() {
        return probeX;
    }

    public double probeOffsetZ() {
        return probeZ;
    }

    /** Late view without the aim probe's offset. */
    public double trueLateX() {
        return late.x - lateProbe.x;
    }

    public double trueLateZ() {
        return late.z - lateProbe.z;
    }

    /** Early view without the aim probe's offset. */
    public double trueEarlyX() {
        return early.x - earlyProbe.x;
    }

    public double trueEarlyZ() {
        return early.z - earlyProbe.z;
    }

    /** Midpoint of the late and early views without the aim probe's offset. */
    public double trueViewX() {
        return 0.5 * ((late.x - lateProbe.x) + (early.x - earlyProbe.x));
    }

    public double trueViewZ() {
        return 0.5 * ((late.z - lateProbe.z) + (early.z - earlyProbe.z));
    }

    public int snapshotCount() {
        return snapSize;
    }
}
