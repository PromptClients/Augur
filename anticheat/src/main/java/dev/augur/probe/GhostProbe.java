package dev.augur.probe;

import dev.augur.config.CheckConfig;
import java.security.SecureRandom;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * The sending half of the ghost probe (0.14.0): a randomized experiment on aim assists and kill
 * auras that target what the player cannot see.
 *
 * <p>Every few seconds the server shows this client alone an <em>invisible</em> player in front of
 * it, within reach, at one of two mirror-image spots left and right of where it looks
 * ({@code side-angle-min}..{@code side-angle-max} degrees off its yaw, {@code distance-min}..
 * {@code distance-max} blocks away). Both spots are checked first (free of blocks, standing on
 * something, in plain view from the eye, and far in bearing from every other entity near the
 * player); a cryptographic coin then picks one.</p>
 *
 * <p>Vanilla 1.21.1 draws nothing of an invisible player that wears and holds nothing: not its
 * model ({@code LivingEntityRenderer} skips an entity invisible to the viewer), not its name tag, not
 * its shadow, not its debug hitbox; it makes no sound and is not listed in the tab list. The
 * spawn and the invisibility flag arrive in one bundle, so no frame shows it. A human therefore has
 * no information about the coin, however long the round lasts: the probe needs no reaction-time
 * bound, unlike the decoy behind the player. Aim assists and auras that pick targets from the
 * entities the client knows, without an invisibility filter (the defaults of most open-source
 * clients' auras and assists), turn toward it, slowly or at once.</p>
 *
 * <p>The response is measured with a stopping rule that treats both spots alike. Each spot has a
 * zone: its bearing from the player plus or minus its box's angular half width and
 * {@code zone-margin-degrees}. The round ends when the yaw (between two movement packets, the arc
 * the camera swept) first enters either zone, giving the response {@code +1} or {@code -1} for that
 * zone's side; when the client attacks the ghost (the ghost's side); when the player comes within
 * {@code near-distance} of either spot; or {@code window-moves} movement packets after the client
 * answered the first per-tick ping sent after the spawn, with the response the net yaw change since
 * the spawn as a fraction of the side angle (clipped to [-1, 1], nothing under
 * {@code min-turn-degrees}). The yaw never comes near the ghost before the round ends, so a human
 * cannot meet it by chance either (no attack indicator, no blocked click). For a legitimate client
 * the camera's path does not depend on the coin, so the response does not either, and
 * {@code coin * response} has mean zero: {@code ProbeGhost} bets on it.</p>
 *
 * <p>The ghost is a player (an unlisted tab entry) with a fresh random UUID and name and an entity
 * id from the server's own counter, despawned when the round ends. Attacks on it are cancelled
 * before the server or the other checks see them. Rounds start and end on the player's netty
 * thread; every method is synchronized.</p>
 */
public final class GhostProbe {
    /** A finished round, handed to {@code ProbeGhost}. */
    public static final class Round {
        /** The coin: +1 (spot at yaw + angle) or -1. */
        public int side;
        /** The response in [-1, 1] (+1: toward the + spot), 0 for none. */
        public double response;
        /** "zone", "attack", "window", "near" or "both". */
        public String kind;
        public double angle;
        public double distance;
        public int moves;
        public double pingMillis;
    }

    /** The ghost as sent. */
    public static final class Spec {
        public int entityId;
        public UUID uuid;
        public String name;
        public double x;
        public double y;
        public double z;
        public float yaw;
        public int latency;
    }

    public interface Sender {
        void spawn(Spec ghost);

        void remove(Spec ghost);
    }

    /** Whether a candidate spot is usable (free of blocks, on a floor, visible from the eye). */
    public interface SpotTest {
        boolean ok(double x, double y, double z);
    }

    /** Whether a bearing (degrees, Minecraft yaw) is far from every other entity near the player. */
    public interface BearingTest {
        boolean clear(double bearing);
    }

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
    private final double angleMin;
    private final double angleMax;
    private final double distMin;
    private final double distMax;
    private final double zoneMargin;
    private final double minTurn;
    private final double nearDistance;
    private final int pongTimeoutTicks;
    private final SplittableRandom random;
    private final IntSupplier entityIds;

    private int phase = IDLE;
    private final Spec spec = new Spec();
    private final Round round = new Round();
    private Sender sender;
    private int side;
    private double theta;
    private double dist;
    /** The two spots: index 0 is the + side (yaw + theta), 1 the - side. */
    private final double[] spotX = new double[2];
    private final double[] spotZ = new double[2];
    private double spotY;
    private float beginYaw;
    private float lastYaw;
    private long spawnSeq;
    private long startTick;
    private long startNanos;
    private long pongNanos;
    private int moves;
    private long nextRoundTick = Long.MIN_VALUE;
    private boolean scheduleNext = true;
    private final int[] recentIds = new int[8];
    private int recentCount;
    private boolean attacked;

    private long rounds;
    private long aborted;

    public GhostProbe(CheckConfig config, IntSupplier entityIds) {
        this.enabled = config.enabled();
        this.always = "always".equalsIgnoreCase(config.getString("mode", "always"));
        this.spacingMin = Math.max(20, config.getInt("spacing-min-ticks", 60));
        this.spacingMax = Math.max(spacingMin, config.getInt("spacing-max-ticks", 120));
        this.suspectSpacingMin = Math.max(10, config.getInt("suspect-spacing-min-ticks", 30));
        this.suspectSpacingMax = Math.max(suspectSpacingMin, config.getInt("suspect-spacing-max-ticks", 60));
        this.windowMoves = Math.max(2, Math.min(60, config.getInt("window-moves", 16)));
        this.angleMin = Math.max(20.0, config.getDouble("side-angle-min", 35.0));
        this.angleMax = Math.max(angleMin, Math.min(80.0, config.getDouble("side-angle-max", 55.0)));
        this.distMin = Math.max(1.8, config.getDouble("distance-min", 2.2));
        this.distMax = Math.max(distMin, Math.min(4.0, config.getDouble("distance-max", 3.2)));
        this.zoneMargin = Math.max(2.0, config.getDouble("zone-margin-degrees", 8.0));
        this.minTurn = Math.max(0.0, config.getDouble("min-turn-degrees", 1.0));
        this.nearDistance = Math.max(0.8, config.getDouble("near-distance", 1.4));
        this.pongTimeoutTicks = Math.max(20, config.getInt("pong-timeout-ticks", 100));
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

    public synchronized boolean idle() {
        return phase == IDLE;
    }

    /**
     * Netty thread, at a movement packet ({@code tick} counts them). Starts a round when one is due
     * and both mirror spots pass the tests; returns whether it started. Nothing before the coin
     * looks at it.
     */
    public synchronized boolean maybeStart(long tick, boolean eligible, boolean suspect, double px, double py, double pz,
                                           float yaw, SpotTest spots, BearingTest bearings, LongSupplier sentSeq,
                                           Sender out) {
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
        double th = angleMin + random.nextDouble() * (angleMax - angleMin);
        double d = distMin + random.nextDouble() * (distMax - distMin);
        double[] plus = spot(px, pz, yaw + th, d);
        double[] minus = spot(px, pz, yaw - th, d);
        if (!spots.ok(plus[0], py, plus[1]) || !spots.ok(minus[0], py, minus[1])
                || !bearings.clear(yaw + th) || !bearings.clear(yaw - th)) {
            nextRoundTick = tick + 10;
            return false;
        }
        theta = th;
        dist = d;
        spotX[0] = plus[0];
        spotZ[0] = plus[1];
        spotX[1] = minus[0];
        spotZ[1] = minus[1];
        spotY = py;
        side = random.nextBoolean() ? 1 : -1;
        int i = side == 1 ? 0 : 1;
        spec.entityId = entityIds.getAsInt();
        spec.uuid = randomUuid();
        spec.name = NameGen.name(random);
        spec.x = spotX[i];
        spec.y = spotY;
        spec.z = spotZ[i];
        spec.yaw = (float) DecoyProbe.wrap(random.nextDouble() * 360.0);
        spec.latency = 18 + random.nextInt(90);
        remember(spec.entityId);
        sender = out;
        phase = SENT;
        beginYaw = yaw;
        lastYaw = yaw;
        startTick = tick;
        startNanos = System.nanoTime();
        pongNanos = startNanos;
        moves = 0;
        attacked = false;
        rounds++;
        out.spawn(spec);
        spawnSeq = sentSeq.getAsLong();
        return true;
    }

    /** Minecraft's look direction for a yaw is (-sin, cos). */
    private static double[] spot(double px, double pz, double yawDeg, double d) {
        double r = Math.toRadians(yawDeg);
        return new double[] {px - Math.sin(r) * d, pz + Math.cos(r) * d};
    }

    /** Netty thread: a ping answer. The first answer to a ping sent after the spawn starts the window. */
    public synchronized void onPong(long acked, long now) {
        if (phase == SENT && acked >= spawnSeq + 1) {
            phase = WINDOW;
            pongNanos = now;
            moves = 0;
        }
    }

    /**
     * Netty thread: a movement packet (position and the tick's yaw). Returns the finished round, or
     * null. Zones are recomputed from the player's current position each packet.
     */
    public synchronized Round onMove(double px, double pz, float yaw) {
        if (phase == IDLE) {
            return null;
        }
        if (attacked) {
            return finishLocked("attack", side);
        }
        double prev = lastYaw;
        double sweep = DecoyProbe.wrap(yaw - prev);
        lastYaw = yaw;
        int reached = 0;
        boolean near = false;
        for (int k = 0; k < 2; k++) {
            double dx = spotX[k] - px;
            double dz = spotZ[k] - pz;
            double d = Math.sqrt(dx * dx + dz * dz);
            if (d < nearDistance) {
                near = true;
                continue;
            }
            double bearing = Math.toDegrees(Math.atan2(-dx, dz));
            // Half width of a 0.6-wide box seen from d (its corners), plus the margin.
            double radius = Math.toDegrees(Math.atan2(0.43, d)) + zoneMargin;
            if (arcEnters(prev, sweep, bearing, radius)) {
                reached |= (k == 0) ? 1 : 2;
            }
        }
        if (reached == 3) {
            return finishLocked("both", 0.0);
        }
        if (reached != 0) {
            return finishLocked("zone", reached == 1 ? 1.0 : -1.0);
        }
        if (near) {
            return finishLocked("near", netResponse(yaw));
        }
        if (phase == WINDOW && ++moves >= windowMoves) {
            return finishLocked("window", netResponse(yaw));
        }
        return null;
    }

    private double netResponse(float yaw) {
        double d = DecoyProbe.wrap(yaw - beginYaw);
        if (Math.abs(d) < minTurn) {
            return 0.0;
        }
        return Math.max(-1.0, Math.min(1.0, d / theta));
    }

    /** Whether the arc from {@code from} sweeping {@code sweep} degrees comes within {@code radius} of {@code target}. */
    public static boolean arcEnters(double from, double sweep, double target, double radius) {
        double rel = DecoyProbe.wrap(target - from);
        if (Math.abs(rel) <= radius) {
            return true;
        }
        if (sweep >= 0.0) {
            // Sweeping toward +: the zone's near edge lies at rel - radius.
            return rel > 0.0 && rel - radius <= sweep;
        }
        return rel < 0.0 && rel + radius >= sweep;
    }

    public synchronized boolean isGhost(int entityId) {
        for (int i = 0; i < recentCount; i++) {
            if (recentIds[i] == entityId) {
                return true;
            }
        }
        return false;
    }

    /** Netty thread: an attack or interaction on a ghost; the round ends at the next movement packet. */
    public synchronized void onGhostHit(int entityId) {
        if (phase != IDLE && entityId == spec.entityId) {
            attacked = true;
        }
    }

    /** Where the current ghost stands, if one may exist on the client (pushes): {x, y, z} or null. */
    public synchronized double[] ghostPosition() {
        if (phase == IDLE) {
            return null;
        }
        return new double[] {spec.x, spec.y, spec.z};
    }

    private void remember(int entityId) {
        if (recentCount < recentIds.length) {
            recentIds[recentCount++] = entityId;
        } else {
            System.arraycopy(recentIds, 1, recentIds, 0, recentIds.length - 1);
            recentIds[recentIds.length - 1] = entityId;
        }
    }

    private Round finishLocked(String kind, double response) {
        phase = IDLE;
        scheduleNext = true;
        if (sender != null) {
            sender.remove(spec);
        }
        round.side = side;
        round.response = response;
        round.kind = kind;
        round.angle = theta;
        round.distance = dist;
        round.moves = moves;
        round.pingMillis = (pongNanos - startNanos) / 1.0E6;
        return round;
    }

    /** Teleport, respawn, world change: drop the round without an observation. */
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
}
