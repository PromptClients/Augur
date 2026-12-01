package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Environments the engine simulates rather than exempting: cobwebs and berry bushes (the stuck
 * multiplier), the exact fluid contact boundary, forced crouching under low ceilings and honey wall
 * slides. A scripted vanilla-rules client must be explained exactly; the matching cheats must not.
 */
class EnvironmentTest {
    private static final double THRESHOLD = 0.003;
    private final BlockTable table = TestWorlds.table();

    /** Client that applies the vanilla environment rules itself (stuck from its own box, forced crouch). */
    private final class Client {
        final SimState s = new SimState();
        final Simulator sim = new Simulator();
        final CollisionSpace cs = new CollisionSpace();
        final ClientWorld world;
        final TickInput in = new TickInput();
        final PredictionEngine engine = new PredictionEngine(THRESHOLD);
        final PredictionContext ctx = new PredictionContext();
        boolean ignoreStuck;
        boolean shift;
        boolean shiftPrev;
        boolean sprintPrev;

        Client(ClientWorld world, double x, double y, double z) {
            this.world = world;
            s.x = x;
            s.y = y;
            s.z = z;
            s.vy = -0.0784000015258789;
            s.onGround = true;
            ctx.world = world;
            ctx.table = table;
            ctx.versions[0] = PhysicsParams.DEFAULT;
            ctx.versionCount = 1;
            send();
        }

        void gather() {
            cs.gather(world, table, false, s.x - 3, s.y - 3, s.z - 3, s.x + 3, s.y + 5, s.z + 3,
                    s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 3, s.z + 1);
        }

        /** One vanilla tick: pose and stuck multiplier from the start box, then physics. */
        void step() {
            gather();
            double hw = Simulator.HALF_WIDTH;
            boolean standFits = cs.noCollision(s.x - hw + 1e-7, s.y + 1e-7, s.z - hw + 1e-7,
                    s.x + hw - 1e-7, s.y + Simulator.HEIGHT_STANDING - 1e-7, s.z + hw - 1e-7);
            in.sneakSlow = shiftPrev || !standFits;
            in.shiftDown = shift;
            double h = in.sneakSlow ? Simulator.HEIGHT_CROUCHING : Simulator.HEIGHT_STANDING;
            int stuck = ignoreStuck ? CollisionSpace.STUCK_NONE
                    : cs.stuckAt(s.x - hw, s.y, s.z - hw, s.x + hw, s.y + h, s.z + hw, 1.0E-7);
            in.stuckX = stuck == CollisionSpace.STUCK_WEB ? 0.25 : (stuck == CollisionSpace.STUCK_BERRY ? (double) 0.8F : 0.0);
            in.stuckY = stuck == CollisionSpace.STUCK_WEB ? (double) 0.05F : (stuck == CollisionSpace.STUCK_BERRY ? 0.75 : 0.0);
            in.stuckZ = in.stuckX;
            in.sprintModifier = in.sprint;
            sim.tick(s, in, PhysicsParams.DEFAULT, cs, h);
        }

        PredictionResult tick() {
            step();
            return send();
        }

        PredictionResult send() {
            ctx.resetTick();
            ctx.x = s.x;
            ctx.y = s.y;
            ctx.z = s.z;
            ctx.positionChanged = true;
            ctx.onGround = s.onGround;
            ctx.yaw = in.yaw;
            ctx.sprinting = in.sprint;
            ctx.sprintUncertain = in.sprint != sprintPrev;
            sprintPrev = in.sprint;
            ctx.shiftDown = shift;
            ctx.shiftPrevious = shiftPrev;
            shiftPrev = shift;
            ctx.modifiers[0] = in.sprint;
            ctx.modifierCount = 1;
            ctx.versionCount = 1;
            return engine.process(ctx);
        }
    }

    private ClientWorld webField() {
        ClientWorld w = TestWorlds.flat(2, TestWorlds.STONE);
        Random rnd = new Random(7);
        for (int x = -6; x <= 6; x++) {
            for (int z = -6; z <= 6; z++) {
                int r = rnd.nextInt(6);
                if (r == 0) {
                    TestWorlds.place(w, x, 64, z, TestWorlds.COBWEB);
                } else if (r == 1) {
                    TestWorlds.place(w, x, 65, z, TestWorlds.COBWEB);
                } else if (r == 2) {
                    TestWorlds.place(w, x, 64, z, TestWorlds.BERRY);
                }
            }
        }
        return w;
    }

    @Test
    void cobwebsAndBerryBushesAreSimulatedExactly() {
        Random rnd = new Random(11);
        Client c = new Client(webField(), 0.5, 64.0, 0.5);
        double worst = 0.0;
        int predicted = 0;
        int stuckTicks = 0;
        for (int i = 0; i < 1500; i++) {
            if (rnd.nextInt(6) == 0) {
                c.in.forward = rnd.nextInt(3) - 1;
                c.in.strafe = rnd.nextInt(3) - 1;
            }
            c.in.sprint = c.in.forward == 1 && rnd.nextBoolean();
            c.in.jump = c.s.onGround && rnd.nextInt(8) == 0;
            c.in.yaw += (float) (rnd.nextGaussian() * 10.0);
            PredictionResult r = c.tick();
            if (r.predicted) {
                predicted++;
                worst = Math.max(worst, r.offset);
                if (r.stuck) {
                    stuckTicks++;
                }
                assertEquals(PredictionResult.Relaxation.NONE, r.relaxation, "tick " + i);
            }
            if (Math.abs(c.s.x) > 6 || Math.abs(c.s.z) > 6) {
                c.in.yaw += 180.0F;
            }
        }
        assertTrue(predicted > 1400, "predicted " + predicted);
        assertTrue(stuckTicks > 100, "stuck ticks " + stuckTicks);
        assertTrue(worst < 1.0E-9, "worst offset " + worst);
    }

    @Test
    void noWebIsNamed() {
        ClientWorld w = TestWorlds.flat(2, TestWorlds.STONE);
        for (int z = -2; z <= 12; z++) {
            TestWorlds.place(w, 0, 64, z, TestWorlds.COBWEB);
        }
        Client c = new Client(w, 0.5, 64.0, 0.5);
        c.ignoreStuck = true;
        c.in.forward = 1;
        int named = 0;
        for (int i = 0; i < 30; i++) {
            PredictionResult r = c.tick();
            if (r.predicted && r.relaxation == PredictionResult.Relaxation.NO_WEB) {
                named++;
            }
        }
        assertTrue(named >= 20, "NoWeb named " + named);
    }

    /** Stone floor at 63 with a 5x5 water pool replacing it (stone below at 62). */
    private ClientWorld pool() {
        ClientWorld w = TestWorlds.flat(2, TestWorlds.STONE);
        for (int x = 2; x <= 6; x++) {
            for (int z = -2; z <= 2; z++) {
                TestWorlds.place(w, x, 63, z, TestWorlds.WATER);
                TestWorlds.place(w, x, 62, z, TestWorlds.STONE);
            }
        }
        return w;
    }

    @Test
    void walkingAlongWaterIsSimulated() {
        // Walk along the pool edge on stone (box never overlaps a water cell): fully predicted.
        Client c = new Client(pool(), 0.5, 64.0, -1.5);
        c.in.forward = 1;
        c.in.yaw = 0.0F;  // +Z
        int predicted = 0;
        double worst = 0.0;
        for (int i = 0; i < 25; i++) {
            PredictionResult r = c.tick();
            if (r.predicted) {
                predicted++;
                worst = Math.max(worst, r.offset);
            }
        }
        assertTrue(predicted >= 20, "predicted " + predicted);
        assertTrue(worst < 1.0E-9, "worst " + worst);
    }

    @Test
    void walkingOnWaterIsCaughtAsJesus() {
        Client c = new Client(pool(), 1.5, 64.0, 0.5);
        c.in.forward = 1;
        c.in.yaw = -90.0F;  // +X, over the pool
        int jesus = 0;
        for (int i = 0; i < 30; i++) {
            c.step();
            if (c.s.x > 2.31) {
                // Solid-water Jesus: never sinks below the top of the water cell.
                c.s.y = 64.0;
                c.s.vy = -0.0784000015258789;
                c.s.onGround = true;
            }
            PredictionResult r = c.send();
            if (r.predicted && r.offset > THRESHOLD && r.overFluid) {
                jesus++;
            }
            if (c.s.x > 6.0) {
                break;
            }
        }
        assertTrue(jesus >= 5, "jesus ticks " + jesus);
    }

    @Test
    void forcedCrouchUnderLowCeilingIsExplained() {
        // Top slabs at y=65 leave 1.5 blocks of headroom: vanilla forces the crouch pose (and its
        // slowdown) without the shift key.
        ClientWorld w = TestWorlds.flat(2, TestWorlds.STONE);
        for (int x = -3; x <= 3; x++) {
            for (int z = 0; z <= 10; z++) {
                TestWorlds.place(w, x, 65, z, TestWorlds.TOP_SLAB);
            }
        }
        Client c = new Client(w, 0.5, 64.0, 2.5);
        c.in.forward = 1;
        double worst = 0.0;
        int predicted = 0;
        for (int i = 0; i < 30; i++) {
            PredictionResult r = c.tick();
            if (r.predicted) {
                predicted++;
                worst = Math.max(worst, r.offset);
            }
        }
        assertTrue(predicted >= 25, "predicted " + predicted);
        assertTrue(worst < 1.0E-9, "worst " + worst);
    }

    @Test
    void honeyWallSlideIsExplained() {
        ClientWorld w = TestWorlds.flat(2, TestWorlds.STONE);
        for (int y = 64; y <= 75; y++) {
            TestWorlds.place(w, 1, y, 0, TestWorlds.HONEY);
        }
        // Falling against the honey wall's west side, pressing into it.
        Client c = new Client(w, 0.6625, 74.0, 0.5);
        c.s.onGround = false;
        c.s.vy = 0.0;
        c.engine.reset();
        c.send();
        c.in.strafe = 0;
        c.in.forward = 1;
        c.in.yaw = -90.0F;  // +X, into the wall
        double worst = 0.0;
        int slides = 0;
        for (int i = 0; i < 40 && c.s.y > 64.5; i++) {
            PredictionResult r = c.tick();
            if (c.s.honeySlide) {
                slides++;
            }
            if (r.predicted) {
                worst = Math.max(worst, r.offset);
            }
        }
        assertTrue(slides >= 5, "slides " + slides);
        assertTrue(worst < 1.0E-9, "worst " + worst);
    }
    /** Elytra client: glides with the vanilla fall-flying physics; optional rocket boosts. */
    private final class Glider {
        final SimState s = new SimState();
        final Simulator sim = new Simulator();
        final CollisionSpace cs = new CollisionSpace();
        final ClientWorld world = TestWorlds.flat(3, TestWorlds.STONE);
        final TickInput in = new TickInput();
        final PredictionEngine engine = new PredictionEngine(THRESHOLD);
        final PredictionContext ctx = new PredictionContext();
        float pitch;
        float prevYaw;
        float prevPitch;
        boolean first = true;

        Glider() {
            s.x = 0.5;
            s.y = 240.0;
            s.z = 0.5;
            s.vz = 0.6;
            ctx.world = world;
            ctx.table = table;
            ctx.versions[0] = PhysicsParams.DEFAULT;
            ctx.versionCount = 1;
            ctx.modifiers[0] = false;
            ctx.modifierCount = 1;
            // Initialise the engine with a matching state: anchor, then let it learn the velocity.
            send(0);
        }

        PredictionResult tick(int boosts) {
            cs.gather(world, table, false, s.x - 4, s.y - 4, s.z - 4, s.x + 4, s.y + 4, s.z + 4,
                    s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 1, s.z + 1);
            sim.glideTick(s, in, PhysicsParams.DEFAULT, cs, Simulator.HEIGHT_GLIDING, pitch, boosts, prevYaw, prevPitch);
            return send(boosts);
        }

        PredictionResult send(int boostsMax) {
            ctx.resetTick();
            ctx.x = s.x;
            ctx.y = s.y;
            ctx.z = s.z;
            ctx.positionChanged = true;
            ctx.onGround = s.onGround;
            ctx.yaw = in.yaw;
            ctx.pitch = pitch;
            ctx.prevYaw = prevYaw;
            ctx.prevPitch = prevPitch;
            ctx.glideMode = PredictionContext.GLIDE_CERTAIN;
            ctx.glideBoxPossible = !first;
            ctx.normalBoxPossible = first;
            ctx.boostsMax = boostsMax;
            ctx.modifierCount = 1;
            ctx.versionCount = 1;
            first = false;
            prevYaw = in.yaw;
            prevPitch = pitch;
            return engine.process(ctx);
        }
    }

    @Test
    void elytraGlidingIsSimulatedExactly() {
        Random rnd = new Random(5);
        Glider g = new Glider();
        double worst = 0.0;
        int predicted = 0;
        int boosted = 0;
        for (int i = 0; i < 300 && g.s.y > 70.0; i++) {
            g.pitch = (float) Math.max(-35, Math.min(35, g.pitch + rnd.nextGaussian() * 5.0));
            g.in.yaw += (float) (7.0 + rnd.nextGaussian() * 3.0);  // circle inside the loaded chunks
            int boosts = (i % 40) < 12 ? 1 : 0;  // a rocket burning for 12 ticks every 2 s
            boosted += boosts;
            PredictionResult r = g.tick(boosts);
            if (r.predicted) {
                predicted++;
                worst = Math.max(worst, r.offset);
                assertTrue(r.glideUsed, "glide hypothesis at tick " + i);
            }
        }
        assertTrue(predicted > 100, "predicted " + predicted);
        assertTrue(boosted > 20, "boosted " + boosted);
        assertTrue(worst < 1.0E-9, "worst offset " + worst);
    }

    @Test
    void elytraFlyAndRocketlessBoostAreCaught() {
        // ElytraFly: hold altitude and speed with no rocket.
        Glider fly = new Glider();
        int flagged = 0;
        for (int i = 0; i < 40; i++) {
            fly.tick(0);
            fly.s.y += 0.06;  // keeps climbing slightly instead of sinking
            fly.s.vy = 0.0;
            PredictionResult r = fly.send(0);
            if (r.predicted && r.offset > THRESHOLD) {
                flagged++;
            }
        }
        assertTrue(flagged >= 30, "elytra fly flags " + flagged);

        // ElytraBoost: a rocket's acceleration while no rocket exists.
        Glider boost = new Glider();
        int boostFlags = 0;
        for (int i = 0; i < 40; i++) {
            boost.pitch = -10.0F;
            boost.cs.gather(boost.world, table, false, boost.s.x - 4, boost.s.y - 4, boost.s.z - 4,
                    boost.s.x + 4, boost.s.y + 4, boost.s.z + 4,
                    boost.s.x - 1, boost.s.y - 1, boost.s.z - 1, boost.s.x + 1, boost.s.y + 1, boost.s.z + 1);
            boost.sim.glideTick(boost.s, boost.in, PhysicsParams.DEFAULT, boost.cs, Simulator.HEIGHT_GLIDING,
                    boost.pitch, 1, boost.prevYaw, boost.prevPitch);
            PredictionResult r = boost.send(0);  // no rocket on the server
            if (r.predicted && r.offset > THRESHOLD) {
                boostFlags++;
            }
        }
        assertTrue(boostFlags >= 30, "elytra boost flags " + boostFlags);
    }

    /**
     * A public bypass report (2026-11-29): an anticheat that allows a box of velocities while a rocket is attached
     * (instead of the rocket's own update, v += look*0.1 + (look*1.5 - v)*0.5) lets a client hover,
     * saturate both horizontal axes on a diagonal, or pump vertical speed into horizontal speed.
     * Augur applies the rocket update exactly (0..boostsMax rockets), so each trick is an offset.
     */
    @Test
    void fireworkUncertaintyBoxTricksAreCaught() {
        // Warm up: a real boosted glide at yaw -45 (diagonal), then each trick with the rocket still
        // attached. The test world is small: ticks outside its loaded chunks are not predicted, so the
        // checks count predicted ticks and require a flag on every one of them.
        java.util.function.Supplier<Glider> boosted = () -> {
            Glider g = new Glider();
            g.in.yaw = -45.0F;
            for (int i = 0; i < 20; i++) {
                g.tick(1);
            }
            return g;
        };
        // Hover / instant stop: no movement at all while a rocket burns.
        Glider hover = boosted.get();
        int[] hoverCount = new int[2];
        for (int i = 0; i < 40; i++) {
            hover.s.vx = hover.s.vy = hover.s.vz = 0.0;
            count(hover.send(1), hoverCount);
        }
        assertTrue(hoverCount[0] >= 15 && hoverCount[1] == hoverCount[0], "hover " + java.util.Arrays.toString(hoverCount));

        // Diagonal saturation: 1.68 on both horizontal axes (2.38 b/t; vanilla settles at 1.7 b/t), level.
        // The client's best excuse is "the rocket did not boost me", which still costs it the glide drag
        // (about 0.028 per tick, nine times the threshold).
        Glider diagonal = boosted.get();
        int[] diagonalCount = new int[2];
        for (int i = 0; i < 40; i++) {
            diagonal.s.x += 1.68;
            diagonal.s.z += 1.68;
            diagonal.s.vx = 1.68;
            diagonal.s.vy = 0.0;
            diagonal.s.vz = 1.68;
            count(diagonal.send(1), diagonalCount);
        }
        assertTrue(diagonalCount[0] >= 15 && diagonalCount[1] == diagonalCount[0],
                "diagonal " + java.util.Arrays.toString(diagonalCount));

        // Wave pump: keep the horizontal momentum and take +1.7 vertical on a climb tick.
        Glider pump = boosted.get();
        int[] pumpCount = new int[2];
        for (int i = 0; i < 40; i++) {
            double keep = Math.max(Math.hypot(pump.s.vx, pump.s.vz), 1.6);
            pump.pitch = (i % 2 == 0) ? -74.0F : 0.0F;
            pump.s.vx = keep * 0.7071;
            pump.s.vz = keep * 0.7071;
            pump.s.vy = (i % 2 == 0) ? 1.7 : -0.2;
            pump.s.x += pump.s.vx;
            pump.s.y += pump.s.vy;
            pump.s.z += pump.s.vz;
            count(pump.send(1), pumpCount);
        }
        assertTrue(pumpCount[0] >= 15 && pumpCount[1] >= pumpCount[0] - 1, "pump " + java.util.Arrays.toString(pumpCount));
    }

    /** counts[0]: predicted ticks, counts[1]: predicted ticks over the threshold. */
    private static void count(PredictionResult r, int[] counts) {
        if (r.predicted) {
            counts[0]++;
            if (r.offset > THRESHOLD) {
                counts[1]++;
            }
        }
    }
}
