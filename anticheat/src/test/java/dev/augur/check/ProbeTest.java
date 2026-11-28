package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import dev.augur.alert.AlertSink;
import dev.augur.check.impl.movement.Drift;
import dev.augur.check.impl.movement.MoveFix;
import dev.augur.config.AugurConfig;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.data.TrackedEntity;
import dev.augur.data.TransactionTracker;
import dev.augur.probe.AimProbe;
import dev.augur.probe.OreProbe;
import dev.augur.sim.PredictionResult;
import dev.augur.sim.TestSupport;
import dev.augur.util.BettingMartingale;
import dev.augur.util.MathUtil;
import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The randomized probes (Probe/Aim, Probe/Ore), their sequential tests, and the two checks on the
 * engine's output (Simulation/Drift, Input/MoveFix).
 */
class ProbeTest {

    static final class Sink implements AlertSink {
        final List<String> violations = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            violations.add(check.name() + "/" + check.type());
        }

        String lastAim;

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
            if (source.equals("Probe/Aim")) {
                lastAim = detailsJson;
            }
        }

        @Override
        public boolean telemetryEnabled() {
            return true;
        }

        long count(String key) {
            return violations.stream().filter(v -> v.equals(key)).count();
        }
    }

    private BlockTable previous;

    /** Defaults with seeded probes, so every run draws the same coins. */
    static AugurConfig seeded(long seed) {
        int sd = (int) (seed * 7919 + 13);
        return new AugurConfig(false, false, "augur.alerts", "alerts.jsonl", false, "telemetry.jsonl", Map.of(
                "probe-aim", new CheckConfig("probe-aim", Map.of("seed", sd, "mode", "always")),
                "probe-ore", new CheckConfig("probe-ore", Map.of("seed", sd + 1))));
    }

    @BeforeEach
    void saveTable() {
        previous = BlockTable.get();
    }

    @AfterEach
    void restoreTable() {
        BlockTable.install(previous);
    }

    // =========================================================================================
    // Betting martingale
    // =========================================================================================

    @Test
    void martingaleControlsFalsePositivesWithoutCalibration() {
        Random rnd = new Random(7);
        double threshold = BettingMartingale.threshold(1.0E-3);
        int crossed = 0;
        int sessions = 3000;
        for (int s = 0; s < sessions; s++) {
            BettingMartingale m = new BettingMartingale(0.5, 8, 0.1);
            // Arbitrary, heavy-tailed, serially dependent magnitudes; only the sign is a fair coin.
            double mag = 0.5;
            for (int i = 0; i < 1500; i++) {
                mag = Math.min(1.0, Math.abs(0.8 * mag + 0.3 * rnd.nextGaussian()));
                double x = (rnd.nextBoolean() ? 1 : -1) * mag;
                if (m.observe(x) >= threshold) {
                    crossed++;
                    break;
                }
            }
        }
        assertTrue(crossed <= 6, "null crossings " + crossed + " of " + sessions + " (bound 3)");
        BettingMartingale alt = new BettingMartingale(0.5, 8, 0.1);
        int n = 0;
        while (alt.logWealth() < BettingMartingale.threshold(1.0E-6) && n < 2000) {
            alt.observe(0.25 + 0.5 * rnd.nextGaussian());
            n++;
        }
        assertTrue(n < 600, "a 0.25 mean response took " + n + " observations");
    }

    // =========================================================================================
    // Probe/Aim
    // =========================================================================================

    @Test
    void aimProbeShiftsOnTheClientGridAndTowardTheCoin() {
        AimProbe p = new AimProbe(new CheckConfig("probe-aim", Map.of("seed", 11)));
        TrackedEntity e = new TrackedEntity(2, true, 0.6, 1.8, 0.5, 64.0, 3.5);
        double before = MathUtil.yawTowards(e.x() - 0.5, e.z() - 0.5);
        int[] d = p.onEntityMove(e, true, 0.5, 0.5, 1L, 0L, 0, 0);
        assertTrue(d != null, "first update applies an offset");
        AimProbe.Event ev = p.peek();
        e.relativeMove(d[0] / 4096.0, 0.0, d[1] / 4096.0);
        assertEquals(p.offsetX(2), e.x() - 0.5, 1.0E-12);
        assertEquals(p.offsetZ(2), e.z() - 3.5, 1.0E-12);
        double after = MathUtil.yawTowards(e.x() - 0.5, e.z() - 0.5);
        double shift = MathUtil.wrapDegrees(after - before);
        assertEquals(ev.sign * ev.deltaDegrees, shift, 0.05, "the coin's sign is the bearing's direction");
        // No longer probing: the offset returns to zero on the next packet.
        int[] back = p.onEntityMove(e, false, 0.5, 0.5, 2L, 0L, 0, 0);
        e.relativeMove(back[0] / 4096.0, 0.0, back[1] / 4096.0);
        assertEquals(0.5, e.x(), 1.0E-12);
        assertEquals(3.5, e.z(), 1.0E-12);
    }

    /** Which aim model the simulated client uses. */
    enum Aim { AIMBOT, ASSIST, HUMAN, RANDOM }

    /** Runs a duel through the probe's full packet path; returns the number of Probe/Aim alerts. */
    private long duel(Aim aim, int ticks, int oneWay, long seed) {
        Sink sink = new Sink();
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, seeded(seed), sink);
        d.setTestEntityId(1);
        TestSupport.loadFloor(d.world, 1);
        BlockTable.install(TestSupport.table());
        Random rnd = new Random(seed);
        long nanos = 1_000_000_000L;
        double ex = 0.5;
        double ez = 0.5;
        d.handleFlying(true, ex, 64.0, ez, true, 0F, 0F, true, nanos);
        double angle = 0.0;
        double angSpeed = 0.06;
        double radius = 3.0;
        double txTrue = ex + radius * Math.sin(angle);
        double tzTrue = ez + radius * Math.cos(angle);
        TrackedEntity target = d.entities.spawnPlayer(2, txTrue, 64.0, tzTrue);

        // Network: server->client and client->server queues of (deliverTick, message).
        ArrayDeque<Object[]> toClient = new ArrayDeque<>();
        ArrayDeque<Object[]> toServer = new ArrayDeque<>();
        // Client state: rendered target (vanilla 3-step lerp), yaw, history.
        double rx = target.x();
        double rz = target.z();
        double lx = rx;
        double lz = rz;
        int steps = 0;
        float yaw = (float) MathUtil.yawTowards(rx - ex, rz - ez);
        ArrayDeque<double[]> seen = new ArrayDeque<>();
        int pingId = 0;

        for (int t = 0; t < ticks; t++) {
            nanos += 50_000_000L;
            // (a) client messages that arrive now: pongs, attacks, then the movement packet.
            while (!toServer.isEmpty() && (int) toServer.peek()[0] <= t) {
                Object[] m = toServer.poll();
                String kind = (String) m[1];
                if (kind.equals("pong")) {
                    d.handlePong((int) m[2], nanos);
                } else if (kind.equals("attack")) {
                    d.handleAttack(2, nanos);
                } else {
                    d.handleFlying(false, ex, 64.0, ez, true, (float) m[2], 0F, true, nanos);
                }
            }
            // (b) server tick: the opponent moves (strafing around us), then the tick's ping.
            if (rnd.nextDouble() < 0.05) {
                angSpeed = -angSpeed;
            }
            angle += angSpeed + 0.01 * rnd.nextGaussian();
            double nx = ex + radius * Math.sin(angle);
            double nz = ez + radius * Math.cos(angle);
            int ux = (int) Math.round(nx * 4096.0) - (int) Math.round(txTrue * 4096.0);
            int uz = (int) Math.round(nz * 4096.0) - (int) Math.round(tzTrue * 4096.0);
            txTrue = nx;
            tzTrue = nz;
            long seq = d.transactions.sentSeq();
            int[] off = d.aimProbe.onEntityMove(target, d.aimProbing(2), d.x(), d.z(), seq, nanos, ux, uz);
            double sx = ux / 4096.0 + (off == null ? 0.0 : off[0] / 4096.0);
            double sz = uz / 4096.0 + (off == null ? 0.0 : off[1] / 4096.0);
            target.relativeMove(sx, 0.0, sz);
            toClient.add(new Object[] {t + oneWay, "move", target.x(), target.z()});
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            toClient.add(new Object[] {t + oneWay, "ping", id});
            // (c) client tick: process packets, step the lerp, aim, attack now and then, send.
            while (!toClient.isEmpty() && (int) toClient.peek()[0] <= t) {
                Object[] m = toClient.poll();
                if (m[1].equals("move")) {
                    lx = (double) m[2];
                    lz = (double) m[3];
                    steps = 3;
                } else {
                    toServer.add(new Object[] {t + oneWay, "pong", m[2]});
                }
            }
            if (steps > 0) {
                rx += (lx - rx) / steps;
                rz += (lz - rz) / steps;
                steps--;
            }
            seen.add(new double[] {rx, rz});
            if (seen.size() > 10) {
                seen.poll();
            }
            double bearing = MathUtil.yawTowards(rx - ex, rz - ez);
            switch (aim) {
                case AIMBOT -> yaw = (float) (bearing + 0.3 * rnd.nextGaussian());
                case ASSIST -> yaw += (float) (0.5 * MathUtil.wrapDegrees(bearing - yaw) + 0.4 * rnd.nextGaussian());
                case HUMAN -> {
                    double[] old = seen.peek();
                    double late = MathUtil.yawTowards(old[0] - ex, old[1] - ez);
                    yaw += (float) (0.45 * MathUtil.wrapDegrees(late - yaw) + 1.0 * rnd.nextGaussian());
                }
                case RANDOM -> yaw += (float) (3.0 * rnd.nextGaussian());
                default -> { }
            }
            if (t % 8 == 0) {
                toServer.add(new Object[] {t + oneWay, "attack"});
            }
            toServer.add(new Object[] {t + oneWay, "flying", yaw});
        }
        System.out.println("duel " + aim + " oneWay=" + oneWay + " updates=" + d.aimProbe.updates() + " modified=" + d.aimProbe.modified()
                + " pending=" + d.aimProbe.pending() + " probing=" + d.aimProbing(2) + " combat=" + d.combatTargetId() + " alerts=" + sink.count("Probe/Aim") + " tel=" + sink.lastAim);
        return sink.count("Probe/Aim");
    }

    @Test
    void aimProbeCatchesWorldStateAimAtAnyLatency() {
        for (int oneWay = 1; oneWay <= 3; oneWay++) {
            assertTrue(duel(Aim.AIMBOT, 4000, oneWay, 100 + oneWay) >= 1, "aimbot at one-way " + oneWay + " ticks");
        }
    }

    @Test
    void aimProbeCatchesSmoothedAim() {
        // Closes half the error to the rendered target per tick (rotation smoothing). A 15% per tick
        // mouse-level assist barely moves inside the probe window and is left to Aim/Reaction.
        assertTrue(duel(Aim.ASSIST, 20000, 2, 5) >= 1, "50%-per-tick smoothed aim");
    }

    @Test
    void aimProbeNeverFlagsDelayedOrRandomAim() {
        for (int oneWay = 1; oneWay <= 3; oneWay++) {
            assertEquals(0, duel(Aim.HUMAN, 30000, oneWay, 200 + oneWay), "delayed aim, one-way " + oneWay);
            assertEquals(0, duel(Aim.RANDOM, 30000, oneWay, 300 + oneWay), "random aim, one-way " + oneWay);
        }
    }

    // =========================================================================================
    // Simulation/Drift
    // =========================================================================================

    private static PredictionResult walkTick(double along, double side, double up, boolean air) {
        PredictionResult r = new PredictionResult();
        r.predicted = true;
        r.threshold = 0.003;
        r.velocityUsed = -1;
        r.actualX = 0.0;
        r.actualZ = 0.28;
        r.offsetX = side;
        r.offsetZ = along;
        r.offsetY = up;
        r.offset = Math.sqrt(along * along + side * side + up * up);
        r.reportedOnGround = !air;
        r.predictedOnGround = !air;
        return r;
    }

    @Test
    void driftCatchesToleranceRidingButNotNoise() {
        Sink sink = new Sink();
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, AugurConfig.defaults(), sink);
        Drift drift = new Drift(d, CheckConfig.defaults("drift"));
        FlyingContext c = new FlyingContext();
        Random rnd = new Random(3);
        for (int t = 0; t < 20000; t++) {
            c.tick = t;
            // Prismarine-like noise: 1e-5, no direction; a rare 2e-3 tick either way.
            double n = rnd.nextDouble() < 0.01 ? 0.002 * (rnd.nextBoolean() ? 1 : -1) : 1.0E-5 * rnd.nextGaussian();
            drift.onPrediction(walkTick(n, 1.0E-5 * rnd.nextGaussian(), 0.0, false), c);
        }
        assertEquals(0, sink.count("Simulation/Drift"), "legit noise");
        for (int t = 20000; t < 20040; t++) {
            c.tick = t;
            drift.onPrediction(walkTick(0.0025, 0.0, 0.0, false), c);
        }
        assertTrue(sink.count("Simulation/Drift") >= 1, "0.0025 b/t forward rider within 2 s");
        long before = sink.count("Simulation/Drift");
        for (int t = 20040; t < 20100; t++) {
            c.tick = t;
            drift.onPrediction(walkTick(0.0, 0.0, 0.002, true), c);
        }
        assertTrue(sink.count("Simulation/Drift") > before, "0.002 b/t upward glide");
    }

    // =========================================================================================
    // Input/MoveFix
    // =========================================================================================

    private static final int[][] SECTORS = {{1, 0}, {1, -1}, {0, -1}, {-1, -1}, {-1, 0}, {-1, 1}, {0, 1}, {1, 1}};

    /** Key combination whose direction relative to {@code yaw} is closest to world direction {@code psi}. */
    private static int[] corrected(double psi, double yaw) {
        double rel = MathUtil.wrapDegrees(psi - yaw);
        int best = 0;
        double bestErr = 1e9;
        for (int i = 0; i < SECTORS.length; i++) {
            double a = Math.toDegrees(Math.atan2(-SECTORS[i][1], SECTORS[i][0]));
            double err = Math.abs(MathUtil.wrapDegrees(a - rel));
            if (err < bestErr) {
                bestErr = err;
                best = i;
            }
        }
        return SECTORS[best];
    }

    private long moveFixRun(boolean moveFix, int ticks, long seed) {
        Sink sink = new Sink();
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, AugurConfig.defaults(), sink);
        d.setTestAlwaysInCombat(true);
        MoveFix check = new MoveFix(d, CheckConfig.defaults("movefix"));
        FlyingContext c = new FlyingContext();
        Random rnd = new Random(seed);
        double yaw = 0.0;
        double psi = 40.0;
        int[] keys = {1, 0};
        for (int t = 0; t < ticks; t++) {
            c.tick = t;
            PredictionResult r = new PredictionResult();
            r.predicted = true;
            r.threshold = 0.003;
            r.velocityUsed = -1;
            r.predictedOnGround = true;
            if (moveFix) {
                // The aura's yaw follows a target with jitter; the player steers slowly.
                yaw += 2.0 * Math.sin(t * 0.05) + 2.5 * rnd.nextGaussian();
                psi += 0.5 * rnd.nextGaussian();
                keys = corrected(psi, yaw);
            } else {
                // A human: smooth and fast turns, keys changed now and then (more often while turning
                // fast, as recorded players do), not tied to the turn of the same tick.
                double turn = rnd.nextDouble() < 0.05 ? 25.0 * rnd.nextGaussian() : 3.0 * rnd.nextGaussian();
                yaw += turn;
                if (rnd.nextDouble() < (Math.abs(turn) > 15 ? 0.15 : 0.03)) {
                    keys = SECTORS[rnd.nextInt(SECTORS.length)];
                }
            }
            r.input.forward = keys[0];
            r.input.strafe = keys[1];
            r.input.yaw = (float) yaw;
            check.onPrediction(r, c);
        }
        return sink.count("Input/MoveFix");
    }

    @Test
    void moveFixCatchesReChosenKeysNotHumanKeys() {
        assertTrue(moveFixRun(true, 3000, 1) >= 1, "movement correction under a jittering aura yaw");
        for (long seed = 1; seed <= 5; seed++) {
            assertEquals(0, moveFixRun(false, 40000, seed), "human keys, seed " + seed);
        }
    }

    // =========================================================================================
    // Probe/Ore
    // =========================================================================================

    static final int AIR = 0;
    static final int DEEPSLATE = 1;
    static final int DEEP_DIAMOND = 2;
    static final int DIAMOND = 3;
    static final int DEBRIS = 4;

    static final class Section implements BaseChunk {
        final int[] ids = new int[4096];

        @Override
        public int getBlockId(int x, int y, int z) {
            return ids[(y << 8) | (z << 4) | x];
        }

        @Override
        public void set(int x, int y, int z, int id) {
            ids[(y << 8) | (z << 4) | x] = id;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }
    }

    private static BlockTable oreTable() {
        BlockTable.Builder b = BlockTable.builder(5, "test");
        b.air(AIR);
        for (int id = 1; id <= 4; id++) {
            b.solid(id, 0.6F);
            b.opaque(id);
        }
        b.host(DEEPSLATE, BlockTable.HOST_DEEPSLATE);
        b.decoys(DIAMOND, DEEP_DIAMOND, DEBRIS);
        return b.build();
    }

    /** Rock from y -64 to 15 in chunks [-3, 3]^2. */
    private static void loadRock(ClientWorld w) {
        w.setDimension(-64, 384);
        for (int cx = -3; cx <= 3; cx++) {
            for (int cz = -3; cz <= 3; cz++) {
                Section[] sections = new Section[24];
                for (int i = 0; i < sections.length; i++) {
                    sections[i] = new Section();
                    if (i < 5) {
                        java.util.Arrays.fill(sections[i].ids, DEEPSLATE);
                    }
                }
                w.loadColumn(cx, cz, sections);
            }
        }
    }

    /** Mines for {@code digs} blocks; returns the number of Probe/Ore alerts and fills stats. */
    private long mine(boolean xray, int digs, long seed, int[] stats) {
        BlockTable table = oreTable();
        BlockTable.install(table);
        Sink sink = new Sink();
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, seeded(seed), sink);
        loadRock(d.world);
        Random rnd = new Random(seed);
        int px = 0;
        int py = -30;
        int pz = 0;
        int dir = 0;
        int[][] dirs = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};
        long tick = 0;
        int seq = 0;
        int[] goal = null;
        long nanosMine = 1_000_000_000L;
        for (int i = 0; i < digs; i++) {
            tick += 3;
            if (i % 10 == 0) {
                d.oreProbe.refresh(d.world, table, tick, px + 0.5, py, pz + 0.5, true, d.blockSender);
            }
            int nx;
            int nz;
            int ny = py;
            if (xray) {
                if (goal == null || d.world.id(goal[0], goal[1], goal[2]) != DEEP_DIAMOND) {
                    goal = nearestOre(d.world, px, py, pz);
                }
                if (goal == null) {
                    // Nothing in sight: explore like a strip miner until an ore shows up.
                    if (rnd.nextDouble() < 0.05) {
                        dir = rnd.nextInt(4);
                    }
                    if (Math.abs(px + dirs[dir][0]) > 40 || Math.abs(pz + dirs[dir][1]) > 40) {
                        dir = (dir + 2) % 4;
                    }
                    int[] dd = dirs[dir];
                    nx = px + dd[0];
                    nz = pz + dd[1];
                } else {
                    int ddx = Integer.signum(goal[0] - px);
                    int ddz = Integer.signum(goal[2] - pz);
                    int ddy = Integer.signum(goal[1] - py);
                    if (Math.abs(goal[0] - px) >= Math.abs(goal[2] - pz) && ddx != 0) {
                        nx = px + ddx;
                        nz = pz;
                    } else if (ddz != 0) {
                        nx = px;
                        nz = pz + ddz;
                    } else {
                        nx = px;
                        nz = pz;
                        ny = py + ddy;
                    }
                }
            } else {
                // Strip mining with an occasional turn, keeping to the rock.
                if (rnd.nextDouble() < 0.05) {
                    dir = rnd.nextInt(4);
                }
                if (Math.abs(px + dirs[dir][0]) > 40 || Math.abs(pz + dirs[dir][1]) > 40) {
                    dir = (dir + 2) % 4;
                }
                nx = px + dirs[dir][0];
                nz = pz + dirs[dir][1];
            }
            nanosMine += 150_000_000L;
            d.handleFlying(true, px + 0.5, py, pz + 0.5, true, 0F, 0F, true, nanosMine);
            for (int h = 0; h < 2; h++) {
                int by = ny + h;
                if (d.world.id(nx, by, nz) == AIR) {
                    continue;
                }
                d.handleDig(Actions.DIG_START, nx, by, nz, 1, ++seq);
                // The server confirms the break; the outbound handler would do the same.
                d.world.setBlock(nx, by, nz, AIR, d.transactions.sentSeq());
                d.oreProbe.onServerBlockChange(nx, by, nz, AIR, table, d.deferredBlockSender);
            }
            px = nx;
            py = ny;
            pz = nz;
        }
        System.out.println("mine xray=" + xray + " placedSent=" + d.oreProbe.sentTotal() + " placedShadow=" + d.oreProbe.shadowTotal()
                + " live=" + d.oreProbe.size() + " reachedSent=" + d.oreProbe.reachedSent() + " reachedShadow=" + d.oreProbe.reachedShadow()
                + " exposedByOthers=" + d.oreProbe.exposedByOthers() + " pos=" + px + "," + py + "," + pz);
        stats[0] = d.oreProbe.reachedSent();
        stats[1] = d.oreProbe.reachedShadow();
        // Every sent decoy the client received is on a hidden position and an ore id.
        for (int[] b : d.testSentBlocks) {
            assertTrue(b[3] == DEEP_DIAMOND || b[3] == DEEPSLATE, "decoy or revert id " + b[3]);
        }
        return sink.count("Probe/Ore");
    }

    private static int[] nearestOre(ClientWorld w, int px, int py, int pz) {
        int[] best = null;
        int bestD = Integer.MAX_VALUE;
        for (int x = px - 24; x <= px + 24; x++) {
            for (int y = Math.max(-63, py - 16); y <= Math.min(14, py + 16); y++) {
                for (int z = pz - 24; z <= pz + 24; z++) {
                    if (w.id(x, y, z) == DEEP_DIAMOND) {
                        int dd = Math.abs(x - px) + Math.abs(y - py) + Math.abs(z - pz);
                        if (dd < bestD) {
                            bestD = dd;
                            best = new int[] {x, y, z};
                        }
                    }
                }
            }
        }
        return best;
    }

    @Test
    void oreProbeLegitMinerIsNeverFlagged() {
        int[] totals = new int[2];
        for (long seed = 1; seed <= 4; seed++) {
            int[] stats = new int[2];
            assertEquals(0, mine(false, 4000, seed, stats), "strip miner, seed " + seed);
            totals[0] += stats[0];
            totals[1] += stats[1];
        }
        // A strip miner reaches sent decoys at the base rate (q = 0.1), however it mines.
        int reached = totals[0] + totals[1];
        assertTrue(reached >= 20, "strip mining reaches decoys head-on: " + reached);
        assertTrue(totals[0] / (double) reached < 0.25, "sent fraction " + totals[0] + "/" + reached);
    }

    @Test
    void oreProbeCatchesXray() {
        int[] stats = new int[2];
        assertTrue(mine(true, 12000, 9, stats) >= 1, "x-ray miner (reached " + stats[0] + " sent, " + stats[1] + " shadow)");
    }
}
