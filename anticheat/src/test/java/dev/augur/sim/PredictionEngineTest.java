package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Runs a "client" (the simulator with random legal inputs) and feeds its packets to the engine.
 * Legit movement must be explained to floating-point precision; each cheat must not be.
 */
class PredictionEngineTest {
    private static final double THRESHOLD = 0.003;
    private final BlockTable table = TestWorlds.table();

    /** A scripted client: inputs per tick, physics by the same simulator. */
    private final class Client {
        final SimState s = new SimState();
        final Simulator sim = new Simulator();
        final CollisionSpace cs = new CollisionSpace();
        final ClientWorld world;
        final TickInput in = new TickInput();
        final PredictionEngine engine = new PredictionEngine(THRESHOLD);
        final PredictionContext ctx = new PredictionContext();
        boolean sprinting;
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
            send(true);
        }

        /** Simulates one client tick with the current input and sends the packet. */
        PredictionResult tick() {
            step();
            return send(false);
        }

        /** Simulates one client tick without sending (cheats then tamper with the result). */
        void step() {
            cs.gather(world, table, false, s.x - 3, s.y - 3, s.z - 3, s.x + 3, s.y + 5, s.z + 3,
                    s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 2, s.z + 1);
            in.sprintModifier = in.sprint;
            sim.tick(s, in, PhysicsParams.DEFAULT, cs, in.sneakSlow ? Simulator.HEIGHT_CROUCHING : Simulator.HEIGHT_STANDING);
        }

        PredictionResult send(boolean first) {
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
            ctx.shiftDown = in.shiftDown;
            ctx.shiftPrevious = in.sneakSlow;
            ctx.modifiers[0] = in.sprint;
            ctx.modifierCount = 1;
            ctx.versionCount = 1;
            return engine.process(ctx);
        }
    }

    private ClientWorld course() {
        ClientWorld w = TestWorlds.flat(2, TestWorlds.STONE);
        for (int x = -8; x <= 8; x++) {
            TestWorlds.place(w, x, 64, 6, TestWorlds.SLAB);
            TestWorlds.place(w, x, 64, -9, TestWorlds.STONE);
            TestWorlds.place(w, x, 65, -9, TestWorlds.STONE);
        }
        TestWorlds.place(w, 3, 64, 0, TestWorlds.STONE);
        TestWorlds.place(w, 4, 64, 0, TestWorlds.ICE);
        return w;
    }

    private void randomInput(Random rnd, TickInput in, boolean onGround) {
        if (rnd.nextInt(8) == 0) {
            in.forward = rnd.nextInt(3) - 1;
            in.strafe = rnd.nextInt(3) - 1;
        }
        in.sprint = in.forward == 1 && rnd.nextInt(3) > 0;
        in.jump = onGround && rnd.nextInt(10) == 0;
        in.yaw += (float) (rnd.nextGaussian() * 8.0);
    }

    @Test
    void legitMovementIsExplainedExactly() {
        Random rnd = new Random(42);
        Client c = new Client(course(), 0.5, 64.0, 0.5);
        double worst = 0.0;
        int predicted = 0;
        for (int i = 0; i < 2000; i++) {
            randomInput(rnd, c.in, c.s.onGround);
            PredictionResult r = c.tick();
            if (r.predicted) {
                predicted++;
                worst = Math.max(worst, r.offset);
                assertEquals(r.reportedOnGround, r.predictedOnGround, "ground at tick " + i);
            }
            // keep the client inside the course
            if (Math.abs(c.s.x) > 12 || Math.abs(c.s.z) > 12) {
                c.in.yaw += 180.0F;
            }
        }
        assertTrue(predicted > 1900, "predicted ticks " + predicted);
        assertTrue(worst < 1.0E-9, "worst legit offset " + worst);
    }

    @Test
    void speedIsNotExplained() {
        Client c = new Client(TestWorlds.flat(4, TestWorlds.STONE), 0.5, 64.0, 0.5);
        c.in.forward = 1;
        c.in.sprint = true;
        int violations = 0;
        for (int i = 0; i < 60; i++) {
            c.step();
            // speed hack: 5% more horizontal movement than physics allows
            c.s.x += c.s.mx * 0.05;
            c.s.z += c.s.mz * 0.05;
            PredictionResult r = c.send(false);
            if (r.predicted && r.offset > THRESHOLD) {
                violations++;
            }
        }
        assertTrue(violations > 20, "violations " + violations);
    }

    @Test
    void hoverFlyAndGroundSpoofAreCaught() {
        Client c = new Client(TestWorlds.flat(2, TestWorlds.STONE), 0.5, 70.0, 0.5);
        c.s.onGround = false;
        c.s.vy = 0.0;
        c.send(false);
        int fly = 0;
        for (int i = 0; i < 20; i++) {
            // fly: hold altitude, client reports the same Y every tick
            c.ctx.resetTick();
            PredictionResult r = c.send(false);
            if (r.predicted && r.offset > THRESHOLD) {
                fly++;
            }
        }
        assertTrue(fly > 15, "fly violations " + fly);

        Client g = new Client(TestWorlds.flat(2, TestWorlds.STONE), 0.5, 70.0, 0.5);
        g.s.onGround = false;
        g.s.vy = 0.0;
        g.send(false);
        int spoofed = 0;
        for (int i = 0; i < 12; i++) {
            g.step();
            g.s.onGround = true; // NoFall: claims ground while falling
            PredictionResult r = g.send(false);
            if (r.predicted && r.offset <= THRESHOLD && r.reportedOnGround && !r.predictedOnGround) {
                spoofed++;
            }
        }
        assertTrue(spoofed >= 5, "ground spoofs " + spoofed);
    }

    @Test
    void keepSprintIsNamed() {
        Client c = new Client(TestWorlds.flat(4, TestWorlds.STONE), 0.5, 64.0, 0.5);
        c.in.forward = 1;
        c.in.sprint = true;
        for (int i = 0; i < 20; i++) {
            c.tick();
        }
        // The client attacks a player with a charged sprint hit but does not slow down.
        c.cs.gather(c.world, table, false, c.s.x - 3, c.s.y - 3, c.s.z - 3, c.s.x + 3, c.s.y + 5, c.s.z + 3,
                c.s.x - 1, c.s.y - 1, c.s.z - 1, c.s.x + 1, c.s.y + 2, c.s.z + 1);
        c.sim.tick(c.s, c.in, PhysicsParams.DEFAULT, c.cs, Simulator.HEIGHT_STANDING);
        c.ctx.resetTick();
        c.ctx.x = c.s.x;
        c.ctx.y = c.s.y;
        c.ctx.z = c.s.z;
        c.ctx.positionChanged = true;
        c.ctx.onGround = true;
        c.ctx.yaw = c.in.yaw;
        c.ctx.sprinting = true;
        c.ctx.modifiers[0] = true;
        c.ctx.modifierCount = 1;
        c.ctx.versionCount = 1;
        c.ctx.shiftDown = false;
        c.ctx.shiftPrevious = false;
        c.ctx.attackSlowdownMin = 1;
        c.ctx.attackSlowdownMax = 1;
        PredictionResult r = c.engine.process(c.ctx);
        assertTrue(r.predicted);
        assertTrue(r.offset > THRESHOLD, "offset " + r.offset);
        assertEquals(PredictionResult.Relaxation.KEEP_SPRINT, r.relaxation);
    }

    @Test
    void omniSprintIsNamed() {
        Client c = new Client(TestWorlds.flat(4, TestWorlds.STONE), 0.5, 64.0, 0.5);
        c.in.forward = 0;
        c.in.strafe = 1;
        c.in.sprint = true; // sprinting sideways: impossible in vanilla
        PredictionResult last = null;
        int named = 0;
        for (int i = 0; i < 30; i++) {
            last = c.tick();
            if (last.predicted && last.relaxation == PredictionResult.Relaxation.OMNI_SPRINT) {
                named++;
            }
        }
        assertTrue(named >= 26, "omni-sprint named " + named);
    }
}
