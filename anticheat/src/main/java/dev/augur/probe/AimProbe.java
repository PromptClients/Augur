package dev.augur.probe;

import dev.augur.config.CheckConfig;
import dev.augur.data.TrackedEntity;
import dev.augur.util.MathUtil;
import java.security.SecureRandom;
import java.util.SplittableRandom;

/**
 * The sending half of the aim probe: a randomized experiment on the player's aim.
 *
 * <p>While a player fights another player, the position of that opponent in the packets sent to
 * <em>this</em> player is shifted sideways (perpendicular to the line of sight) by a small angle,
 * {@code +delta} or {@code -delta}. Every few server ticks a fresh fair coin picks the sign again.
 * The opponent's real position, everyone else's view and the server's own logic are untouched;
 * the probed client renders the opponent a fraction of a degree to one side.</p>
 *
 * <p>Whatever reads the client's world to aim (a kill aura, an aimbot, an aim assist) tracks the
 * shifted position as soon as the packet is processed. A hand cannot: the shift is unpredictable,
 * so a human response needs the visuomotor delay (well over 100 ms) after the shift became
 * visible. {@code ProbeAim} measures the rotation in the two ticks right after the client could
 * first have processed each shift and tests whether it follows the coin.</p>
 *
 * <p>Offsets live on the client's 1/4096 position grid, so relative moves stay exact: each
 * modified packet carries the opponent's real delta plus the change of the offset. Augur's own
 * entity reconstruction reads the modified packets, so reach, hitbox and aim checks see exactly
 * what the client sees.</p>
 *
 * <p>Runs on the probed player's netty thread (outbound and inbound share it).</p>
 */
public final class AimProbe {
    /** One coin flip: the offset the client was given from this packet on. */
    public static final class Event {
        /** Last transaction sent before the modified packet. */
        public long seq;
        public long createdNanos;
        public int entityId;
        /** The coin: +1 shifts the opponent's bearing toward larger yaw, -1 toward smaller. */
        public int sign;
        /** The shift's angular size at the time it was sent (degrees). */
        public double deltaDegrees;
        /** The offset actually changed (the previous coin differed or the size changed). */
        public boolean changed;
    }

    private static final int MAX_OFFSETS = 8;
    private static final int QUEUE = 64;

    private final boolean enabled;
    private final double amplitudeDegrees;
    /** Probe every fight ({@code always}) or only players another check alerted on ({@code suspects}). */
    private final boolean always;
    private boolean eventRecorded;
    private final double minOffset;
    private final double maxOffset;
    private final int spacingMin;
    private final int spacingMax;
    private final double minDistance;
    private final double maxDistance;
    private final SplittableRandom random;

    // Current offsets per entity, in 1/4096 block units.
    private final int[] offId = new int[MAX_OFFSETS];
    private final int[] offX = new int[MAX_OFFSETS];
    private final int[] offZ = new int[MAX_OFFSETS];
    private int offCount;

    private long nextUpdateSeq = Long.MIN_VALUE;

    private final Event[] queue = new Event[QUEUE];
    private int head;
    private int size;
    private long updates;
    private long modified;

    public AimProbe(CheckConfig config) {
        this.enabled = config.enabled();
        this.amplitudeDegrees = config.getDouble("amplitude-degrees", 1.2);
        this.always = "always".equalsIgnoreCase(config.getString("mode", "suspects"));
        this.minOffset = config.getDouble("min-offset", 0.03);
        this.maxOffset = config.getDouble("max-offset", 0.15);
        this.spacingMin = Math.max(2, config.getInt("spacing-min-ticks", 4));
        this.spacingMax = Math.max(spacingMin, config.getInt("spacing-max-ticks", 7));
        this.minDistance = config.getDouble("min-distance", 1.2);
        this.maxDistance = config.getDouble("max-distance", 6.0);
        long seed = config.getInt("seed", 0);
        this.random = seed != 0 ? new SplittableRandom(seed) : new SplittableRandom(new SecureRandom().nextLong());
        for (int i = 0; i < QUEUE; i++) {
            queue[i] = new Event();
        }
    }

    public boolean enabled() {
        return enabled;
    }

    /** Probe every fight, not only players another check alerted on. */
    public boolean always() {
        return always;
    }

    /** The last {@link #onEntityMove} call flipped a coin (a probe ping should follow the packet). */
    public boolean eventRecorded() {
        return eventRecorded;
    }

    private int slot(int entityId) {
        for (int i = 0; i < offCount; i++) {
            if (offId[i] == entityId) {
                return i;
            }
        }
        return -1;
    }

    /** Current offset (blocks) the client was given for an entity's x. */
    public double offsetX(int entityId) {
        int s = slot(entityId);
        return s < 0 ? 0.0 : offX[s] / 4096.0;
    }

    public double offsetZ(int entityId) {
        int s = slot(entityId);
        return s < 0 ? 0.0 : offZ[s] / 4096.0;
    }

    /**
     * Decides the offset change for an outbound movement packet of {@code e} to this viewer.
     *
     * @param probing    the viewer is fighting {@code e} and the probe may run
     * @param viewerX    the viewer's last reported position
     * @param viewerZ    the viewer's last reported position
     * @param seq        last transaction sent before this packet
     * @param unitsX     the packet's own x delta in 1/4096 units (relative moves), or
     *                   {@link Integer#MIN_VALUE} for an absolute position
     * @return the offset change {dx, dz} in 1/4096 units to add to the packet, or null for none
     */
    public int[] onEntityMove(TrackedEntity e, boolean probing, double viewerX, double viewerZ, long seq, long now,
                              int unitsX, int unitsZ) {
        return onEntityMove(e, probing, false, viewerX, viewerZ, seq, now, unitsX, unitsZ);
    }

    /**
     * As above; {@code suspect} is informational (whether another check alerted on the viewer).
     */
    public int[] onEntityMove(TrackedEntity e, boolean probing, boolean suspect, double viewerX, double viewerZ,
                              long seq, long now, int unitsX, int unitsZ) {
        eventRecorded = false;
        int s = slot(e.id);
        int curX = s < 0 ? 0 : offX[s];
        int curZ = s < 0 ? 0 : offZ[s];
        int newX = curX;
        int newZ = curZ;
        if (!enabled || !probing) {
            newX = 0;
            newZ = 0;
        } else if (seq >= nextUpdateSeq) {
            double trueX = e.x() - curX / 4096.0;
            double trueZ = e.z() - curZ / 4096.0;
            double dx = trueX - viewerX;
            double dz = trueZ - viewerZ;
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (dist >= minDistance && dist <= maxDistance) {
                nextUpdateSeq = seq + spacingMin + random.nextInt(spacingMax - spacingMin + 1);
                int sign = random.nextBoolean() ? 1 : -1;
                double a = Math.max(minOffset, Math.min(maxOffset, dist * Math.tan(Math.toRadians(amplitudeDegrees))));
                // Moving the target along (-cos b, -sin b) increases its bearing b (vanilla yaw).
                double b = Math.toRadians(MathUtil.yawTowards(dx, dz));
                newX = (int) Math.round(sign * a * -Math.cos(b) * 4096.0);
                newZ = (int) Math.round(sign * a * -Math.sin(b) * 4096.0);
                Event ev = push();
                ev.seq = seq;
                ev.createdNanos = now;
                ev.entityId = e.id;
                ev.sign = sign;
                ev.deltaDegrees = Math.toDegrees(a / dist);
                ev.changed = newX != curX || newZ != curZ;
                updates++;
                eventRecorded = true;
            } else {
                newX = 0;
                newZ = 0;
            }
        }
        if (newX == curX && newZ == curZ) {
            return null;
        }
        if (unitsX != Integer.MIN_VALUE && (Math.abs((long) unitsX + newX - curX) > Short.MAX_VALUE
                || Math.abs((long) unitsZ + newZ - curZ) > Short.MAX_VALUE)) {
            // The change does not fit this relative move: keep the old offset (the coin, already
            // recorded, stays independent of everything the client knows).
            return null;
        }
        store(e.id, s, newX, newZ);
        e.setProbeOffset(newX / 4096.0, newZ / 4096.0);
        modified++;
        return new int[] {newX - curX, newZ - curZ};
    }

    private void store(int entityId, int s, int x, int z) {
        if (x == 0 && z == 0) {
            if (s >= 0) {
                offCount--;
                offId[s] = offId[offCount];
                offX[s] = offX[offCount];
                offZ[s] = offZ[offCount];
            }
            return;
        }
        if (s < 0) {
            if (offCount == MAX_OFFSETS) {
                return;
            }
            s = offCount++;
            offId[s] = entityId;
        }
        offX[s] = x;
        offZ[s] = z;
    }

    /** The entity was (re)spawned or removed for this viewer: its offset is gone. */
    public void forget(int entityId) {
        int s = slot(entityId);
        if (s >= 0) {
            store(entityId, s, 0, 0);
        }
    }

    public void clear() {
        offCount = 0;
        size = 0;
    }

    private Event push() {
        if (size == QUEUE) {
            head = (head + 1) % QUEUE;
            size--;
        }
        Event ev = queue[(head + size) % QUEUE];
        size++;
        return ev;
    }

    /** Oldest unconsumed coin flip, or null. */
    public Event peek() {
        return size == 0 ? null : queue[head];
    }

    public void pop() {
        if (size > 0) {
            head = (head + 1) % QUEUE;
            size--;
        }
    }

    public int pending() {
        return size;
    }

    public long updates() {
        return updates;
    }

    public long modified() {
        return modified;
    }
}
