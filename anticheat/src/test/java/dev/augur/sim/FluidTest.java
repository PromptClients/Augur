package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Water and lava (0.5.0): vanilla 1.21.1 fluid physics in the simulator and the engine.
 *
 * <p>The speeds below are the ones real 1.21.1 clients showed in the harness (results/real-clients
 * swim runs): holding jump in still water settles at exactly 0.135 blocks per tick of velocity,
 * sinking without input at 0.025. The engine tests let the vanilla-exact simulator stand in for a
 * client that swims with random keys, pitch, sprint (swimming) and sneak (sinking) through still
 * and flowing water, and check that every tick is explained to floating point.</p>
 */
class FluidTest {
    private static final double THRESHOLD = 0.003;
    static final int AIR = 0;
    static final int STONE = 1;
    static final int WATER = 2;
    /** Flowing water with amount 7 down to 1 (LiquidBlock level 1..7): ids 3..9. */
    static final int FLOW = 3;
    static final int FALLING = 10;
    static final int LAVA = 11;

    static BlockTable table() {
        BlockTable.Builder b = BlockTable.builder(12, "fluid-test");
        b.air(AIR);
        b.set(STONE, BlockTable.BLOCKS_MOTION | BlockTable.SOLID_NORTH | BlockTable.SOLID_EAST | BlockTable.SOLID_SOUTH
                | BlockTable.SOLID_WEST, 0.6F, 1.0F, 1.0F, new double[] {0, 0, 0, 1, 1, 1}, new double[] {0, 0, 0, 1, 1, 1});
        b.set(WATER, BlockTable.WATER | BlockTable.FLUID | BlockTable.REPLACEABLE, 0.6F, 1.0F, 1.0F, null, null);
        for (int amount = 7; amount >= 1; amount--) {
            int id = FLOW + (7 - amount);
            b.set(id, BlockTable.WATER | BlockTable.FLUID | BlockTable.REPLACEABLE, 0.6F, 1.0F, 1.0F, null, null);
            b.fluidHeight(id, amount / 9.0F);
        }
        b.set(FALLING, BlockTable.WATER | BlockTable.FLUID | BlockTable.FLUID_FALLING | BlockTable.REPLACEABLE, 0.6F, 1.0F,
                1.0F, null, null);
        b.set(LAVA, BlockTable.LAVA | BlockTable.FLUID | BlockTable.REPLACEABLE, 0.6F, 1.0F, 1.0F, null, null);
        return b.build();
    }

    private final BlockTable table = table();

    /** Stone floor at 63, a 9x9 pool of still water from 64 to 72 with a stone rim, a flowing stream east of it. */
    private ClientWorld pool() {
        ClientWorld w = TestWorlds.flat(2, STONE);
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                boolean rim = Math.abs(x) == 5 || Math.abs(z) == 5;
                for (int y = 64; y <= 72; y++) {
                    TestWorlds.place(w, x, y, z, rim ? STONE : WATER);
                }
            }
        }
        // A stream on the floor east of the pool: a source, then levels 1..7 flowing east.
        for (int z = -2; z <= 2; z++) {
            TestWorlds.place(w, 6, 64, z, WATER);
            for (int i = 1; i <= 7; i++) {
                TestWorlds.place(w, 6 + i, 64, z, FLOW + (i - 1));
            }
        }
        return w;
    }

    /** A vanilla-exact swimmer: the simulator with the client's own hidden fluid state. */
    private final class Swimmer {
        final SimState s = new SimState();
        final Simulator sim = new Simulator();
        final CollisionSpace cs = new CollisionSpace();
        final ClientWorld world;
        final TickInput in = new TickInput();
        final PredictionEngine engine = new PredictionEngine(THRESHOLD);
        final PredictionContext ctx = new PredictionContext();
        boolean sprintPrev;
        boolean shift;
        boolean shiftPrev;
        double speedCheat = 1.0;

        Swimmer(ClientWorld world, double x, double y, double z) {
            this.world = world;
            s.x = x;
            s.y = y;
            s.z = z;
            ctx.world = world;
            ctx.table = table;
            ctx.versions[0] = PhysicsParams.DEFAULT;
            ctx.versionCount = 1;
            send();
        }

        void step() {
            cs.gather(world, table, false, s.x - 3, s.y - 3, s.z - 3, s.x + 3, s.y + 5, s.z + 3,
                    s.x - 1.5, s.y - 1, s.z - 1.5, s.x + 1.5, s.y + 3, s.z + 1.5);
            in.swimPose = s.swimming;
            in.sprintBase = sprintPrev;
            in.shiftDown = shift;
            // Vanilla's sneaking pose test uses this tick's swimming flag (the simulator applies it).
            in.sneakSlow = shiftPrev;
            in.sprintModifier = sprintPrev;
            double h = s.swimming ? Simulator.HEIGHT_GLIDING : (shiftPrev ? Simulator.HEIGHT_CROUCHING : Simulator.HEIGHT_STANDING);
            double x0 = s.x;
            double z0 = s.z;
            sim.tick(s, in, PhysicsParams.DEFAULT, cs, h);
            if (speedCheat != 1.0 && s.inFluid) {
                s.x = x0 + (s.x - x0) * speedCheat;
                s.z = z0 + (s.z - z0) * speedCheat;
            }
        }

        PredictionResult send() {
            ctx.resetTick();
            ctx.x = s.x;
            ctx.y = s.y;
            ctx.z = s.z;
            ctx.positionChanged = true;
            ctx.onGround = s.onGround;
            ctx.yaw = in.yaw;
            ctx.pitch = in.pitch;
            ctx.sprinting = in.sprint;
            ctx.sprintUncertain = in.sprint != sprintPrev;
            sprintPrev = in.sprint;
            ctx.shiftDown = shift;
            ctx.shiftPrevious = shiftPrev;
            ctx.shiftUncertain = shift != shiftPrev;
            shiftPrev = shift;
            ctx.modifiers[0] = in.sprint;
            ctx.modifiers[1] = !in.sprint;
            ctx.modifierCount = 2;
            ctx.versionCount = 1;
            return engine.process(ctx);
        }

        PredictionResult tick() {
            step();
            return send();
        }
    }

    @Test
    void stillWaterSpeedsMatchRealClients() {
        // No input: sinks towards 0.8 v - 0.005, i.e. 0.025 per tick.
        Swimmer c = new Swimmer(pool(), 0.5, 70.0, 0.5);
        for (int i = 0; i < 60; i++) {
            c.step();
        }
        assertEquals(-0.025, c.s.vy, 1.0E-4, "sinking speed");
        // Holding jump: (v + 0.04) * 0.8 - 0.005 settles at 0.135 (real clients: 0.135074).
        c = new Swimmer(pool(), 0.5, 64.2, 0.5);
        c.in.jump = true;
        for (int i = 0; i < 30; i++) {
            c.step();
        }
        assertEquals(0.135, c.s.vy, 1.0E-3, "swim-up speed");
        assertTrue(c.s.inFluid);
    }

    @Test
    void vanillaSwimmerIsPredicted() {
        Random rnd = new Random(11);
        int predicted = 0;
        int swimming = 0;
        double worst = 0.0;
        for (int run = 0; run < 6; run++) {
            Swimmer c = new Swimmer(pool(), -1.5 + run, 66.0 + run % 3, 0.5 - run * 0.4);
            for (int t = 0; t < 120; t++) {
                if (t % 10 == 0) {
                    c.in.forward = rnd.nextInt(3) - 1;
                    c.in.strafe = rnd.nextInt(3) - 1;
                    c.in.jump = rnd.nextDouble() < 0.4;
                    c.shift = !c.in.jump && rnd.nextDouble() < 0.25;
                    c.in.sprint = c.in.forward == 1 && rnd.nextDouble() < 0.6;
                    c.in.pitch = (float) (-60.0 + rnd.nextDouble() * 120.0);
                    c.in.yaw = (float) (rnd.nextDouble() * 360.0 - 180.0);
                }
                PredictionResult r = c.tick();
                if (r.predicted && r.offset > 1.0E-6 && System.getProperty("augur.debugFluid") != null) {
                    System.out.printf("run %d t %d off %.5f o=(%.5f,%.5f,%.5f) input=%s best=%s swimNow=%b clientSwim=%b inFluid=%b pose=%b sprintBase=%b sprint=%b shift=%b ground=%b alt=%s%n",
                            run, t, r.offset, r.offsetX, r.offsetY, r.offsetZ, c.in, r.input, r.swimming, c.s.swimming,
                            c.s.inFluid, c.in.swimPose, c.in.sprintBase, c.in.sprint, c.shift, c.s.onGround, r.startAlternative);
                }
                if (r.predicted) {
                    predicted++;
                    worst = Math.max(worst, r.offset);
                    if (r.swimming) {
                        swimming++;
                    }
                }
            }
        }
        assertTrue(predicted >= 600, "predicted " + predicted);
        assertTrue(swimming > 20, "swimming ticks " + swimming);
        assertTrue(worst < 1.0E-9, "worst " + worst);
    }

    @Test
    void streamFlowIsPredicted() {
        // Standing and walking in the stream: the flow pushes east (+x), scaled by the shallow depth.
        Swimmer c = new Swimmer(pool(), 7.5, 64.0, 0.5);
        c.s.onGround = true;
        double worst = 0.0;
        int predicted = 0;
        for (int t = 0; t < 60; t++) {
            c.in.forward = t < 30 ? 0 : 1;
            c.in.yaw = 90.0F;
            PredictionResult r = c.tick();
            if (r.predicted) {
                predicted++;
                worst = Math.max(worst, r.offset);
            }
        }
        assertTrue(predicted >= 40, "predicted " + predicted);
        assertTrue(worst < 1.0E-9, "worst " + worst);
        assertTrue(c.s.x > 8.0, "pushed downstream: x=" + c.s.x);
    }

    @Test
    void waterSpeedIsCaught() {
        Swimmer c = new Swimmer(pool(), 0.5, 66.0, -3.5);
        c.speedCheat = 1.3;
        int flagged = 0;
        for (int t = 0; t < 80; t++) {
            c.in.forward = 1;
            c.in.sprint = t % 40 < 30;
            c.in.yaw = 0.0F;
            c.in.pitch = 10.0F;
            if (c.s.z > 3.5) {
                c.in.yaw = 180.0F;
            }
            PredictionResult r = c.tick();
            if (r.predicted && r.offset > THRESHOLD) {
                flagged++;
            }
        }
        assertTrue(flagged >= 20, "water speed ticks flagged " + flagged);
    }
}
