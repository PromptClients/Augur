package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import java.util.Random;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * 0.11.0: scaffolding, powder snow and bubble columns are simulated instead of exempted. Up to
 * 0.10.0 every tick within ~0.7 blocks of one was skipped. A scripted client that applies the
 * vanilla rules (entity-dependent collision, the powder-snow multiplier and climb, bubble-column
 * pushes) must be predicted on every tick; the matching cheats must not be.
 */
class ContextBlockTest {
    private static final double THRESHOLD = 0.003;
    static final int AIR = 0;
    static final int STONE = 1;
    static final int SCAFFOLD = 2;
    static final int SCAFFOLD_BOTTOM = 3;
    static final int POWDER = 4;
    static final int BUBBLE_UP = 5;
    static final int BUBBLE_DOWN = 6;
    static final int WATER = 7;

    static BlockTable table() {
        BlockTable.Builder b = BlockTable.builder(8, "context-test");
        b.air(AIR);
        b.solid(STONE, 0.6F);
        b.set(SCAFFOLD, BlockTable.SCAFFOLDING | BlockTable.CLIMBABLE, 0.6F, 1.0F, 1.0F, null, new double[] {0, 0, 0, 1, 1, 1});
        b.context(SCAFFOLD, BlockTable.CTX_SCAFFOLDING);
        b.set(SCAFFOLD_BOTTOM, BlockTable.SCAFFOLDING | BlockTable.CLIMBABLE, 0.6F, 1.0F, 1.0F, null, new double[] {0, 0, 0, 1, 1, 1});
        b.context(SCAFFOLD_BOTTOM, BlockTable.CTX_SCAFFOLDING_BOTTOM);
        b.set(POWDER, BlockTable.POWDER_SNOW, 0.6F, 1.0F, 1.0F, null, new double[] {0, 0, 0, 1, 1, 1});
        b.context(POWDER, BlockTable.CTX_POWDER_SNOW);
        int water = BlockTable.WATER | BlockTable.FLUID | BlockTable.REPLACEABLE;
        b.set(BUBBLE_UP, water | BlockTable.BUBBLE_COLUMN, 0.6F, 1.0F, 1.0F, null, null);
        b.set(BUBBLE_DOWN, water | BlockTable.BUBBLE_COLUMN | BlockTable.BUBBLE_DOWN, 0.6F, 1.0F, 1.0F, null, null);
        b.set(WATER, water, 0.6F, 1.0F, 1.0F, null, null);
        return b.build();
    }

    /** A client applying the vanilla rules itself, reported to an engine every tick. */
    static final class Client {
        final BlockTable table;
        final ClientWorld world;
        final SimState s = new SimState();
        final Simulator sim = new Simulator();
        final CollisionSpace cs = new CollisionSpace();
        final TickInput in = new TickInput();
        final PredictionEngine engine = new PredictionEngine(THRESHOLD);
        final PredictionContext ctx = new PredictionContext();
        boolean boots;
        boolean shiftPrev;
        boolean sprintPrev;
        int predicted;
        int exempt;
        int flagged;
        double worst;
        String firstExempt;
        /** Applied after the vanilla tick: the cheat. */
        Consumer<SimState> cheat;
        /** 0.12.0: solid entity boxes (boats) both the client and the engine collide with. */
        double[] solids = new double[0];
        int solidCount;
        /** Pass the solid boxes to the engine (false: the engine does not know them, as before 0.12.0). */
        boolean engineSeesSolids = true;
        /** Solid boxes the engine gets as unsettled (a moving boat). */
        boolean solidsUnsettled;
        /** 0.13.0: the client's physics parameters (its own scale attribute among them). */
        PhysicsParams params = PhysicsParams.DEFAULT;
        /** A second params version the engine also gets (a change in flight), or null. */
        PhysicsParams pendingParams;
        /** 0.15.0: the client moves by the 1.21.2+ rules. */
        boolean clientModern;
        /** 0.15.0: the engine is told the client is 1.21.2+. */
        boolean engineModern;

        /** The player's own scale attribute, on the client and as the engine learns it. */
        void scale(double v) {
            params = params.withAttribute("scale", v);
            sim.setScale(v);
            ctx.versions[0] = params;
        }

        Client(BlockTable table, ClientWorld world, double x, double y, double z) {
            this.table = table;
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

        void tick() {
            cs.gather(world, table, false, s.x - 3, s.y - 3, s.z - 3, s.x + 3, s.y + 5, s.z + 3,
                    s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 3, s.z + 1);
            cs.addEntityBoxes(solids, solidCount);
            double hw = sim.halfWidth();
            in.sneakSlow = shiftPrev;
            in.powderWalk = boots;
            double h = in.sneakSlow ? sim.heightCrouching() : sim.heightStanding();
            int stuck = cs.stuckAt(s.x - hw, s.y, s.z - hw, s.x + hw, s.y + h, s.z + hw,
                    clientModern ? (double) 1.0E-5F : 1.0E-7);
            in.stuckX = stuck == CollisionSpace.STUCK_POWDER ? (double) 0.9F : 0.0;
            in.stuckY = stuck == CollisionSpace.STUCK_POWDER ? 1.5 : 0.0;
            in.stuckZ = in.stuckX;
            in.sprintModifier = in.sprint;
            sim.setModern(clientModern);
            sim.tick(s, in, params, cs, h);
            if (cheat != null) {
                cheat.accept(s);
            }
            PredictionResult r = send();
            if (r.exemptReason != null && !"grace".equals(r.exemptReason)) {
                exempt++;
                if (firstExempt == null) {
                    firstExempt = r.exemptReason;
                }
            }
            if (r.predicted) {
                predicted++;
                worst = Math.max(worst, r.offset);
                if (r.offset > THRESHOLD) {
                    flagged++;
                }
            }
        }

        PredictionResult send() {
            ctx.resetTick();
            ctx.modern = engineModern;
            if (engineSeesSolids) {
                for (int i = 0; i < solidCount; i++) {
                    int o = i * 6;
                    ctx.addSolid(solids[o], solids[o + 1], solids[o + 2], solids[o + 3], solids[o + 4], solids[o + 5],
                            !solidsUnsettled);
                }
            }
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
            ctx.shiftDown = in.shiftDown;
            ctx.shiftPrevious = shiftPrev;
            shiftPrev = in.shiftDown;
            ctx.powderWalk = boots;
            ctx.modifiers[0] = in.sprint;
            ctx.modifierCount = 1;
            ctx.versions[0] = params;
            ctx.versionCount = 1;
            if (pendingParams != null) {
                ctx.versions[1] = pendingParams;
                ctx.versionCount = 2;
            }
            return engine.process(ctx);
        }

        /** Faces a point and walks toward it. */
        void walkTo(double x, double z) {
            in.yaw = (float) Math.toDegrees(Math.atan2(-(x - s.x), z - s.z));
            in.forward = Math.hypot(x - s.x, z - s.z) > 0.2 ? 1 : 0;
            in.strafe = 0;
        }
    }

    private static ClientWorld scaffoldWorld() {
        ClientWorld w = TestWorlds.flat(2, STONE);
        // A supported tower and a three-long bridge at its top hanging over air (vanilla gives the
        // bridge DISTANCE 1..3 and BOTTOM=true: sneaking on it drops onto its bottom slab).
        for (int y = 64; y <= 69; y++) {
            TestWorlds.place(w, 2, y, 0, SCAFFOLD);
        }
        for (int x = 3; x <= 5; x++) {
            TestWorlds.place(w, x, 69, 0, SCAFFOLD_BOTTOM);
        }
        // A low hanging bottom scaffold the wanderer jumps up into.
        TestWorlds.place(w, -3, 66, 2, SCAFFOLD);
        TestWorlds.place(w, -4, 66, 2, SCAFFOLD_BOTTOM);
        TestWorlds.place(w, -3, 65, 2, SCAFFOLD);
        TestWorlds.place(w, -3, 64, 2, SCAFFOLD);
        return w;
    }

    /** Climbs the tower (jump held), walks the platform, then sneaks down; wanders otherwise. */
    private static void scaffoldScript(Client c, Random rnd, int i) {
        int phase = (i / 120) % 4;
        c.in.jump = false;
        c.in.shiftDown = false;
        c.in.sprint = false;
        if (phase == 0) {
            c.walkTo(2.5, 0.5);
            c.in.jump = Math.abs(c.s.x - 2.5) < 0.5;
        } else if (phase == 1) {
            c.walkTo(5.5, 0.5);
            c.in.jump = c.s.y < 69.5 && Math.abs(c.s.x - 2.5) < 0.4;
        } else if (phase == 2) {
            // Sneak on the bridge (drop onto its bottom slab), then back to the tower and down it.
            if (i % 120 < 30) {
                c.in.forward = 0;
                c.in.shiftDown = true;
            } else {
                c.walkTo(2.5, 0.5);
                c.in.jump = c.s.y < 69.0 && c.s.x > 2.9;
                c.in.shiftDown = Math.abs(c.s.x - 2.5) < 0.3;
            }
        } else {
            c.walkTo(-3.8 + rnd.nextDouble(), 2.5);
            c.in.jump = rnd.nextInt(6) == 0;
            c.in.shiftDown = rnd.nextInt(5) == 0;
        }
    }

    @Test
    void scaffoldingIsSimulated() {
        BlockTable t = table();
        Random rnd = new Random(3);
        Client c = new Client(t, scaffoldWorld(), 0.5, 64.0, 0.5);
        double maxY = 0.0;
        for (int i = 0; i < 960; i++) {
            scaffoldScript(c, rnd, i);
            c.tick();
            maxY = Math.max(maxY, c.s.y);
        }
        assertTrue(maxY > 69.5, "climbed to the platform: " + maxY);
        assertTrue(c.exempt == 0, "exempt ticks " + c.exempt + " (" + c.firstExempt + ")");
        assertTrue(c.predicted > 940, "predicted " + c.predicted);
        assertTrue(c.worst < 1.0E-9, "worst " + c.worst);

        // FastClimb: 50% more upward movement while climbing.
        Client cheat = new Client(t, scaffoldWorld(), 0.5, 64.0, 0.5);
        double[] lastY = {cheat.s.y};
        cheat.cheat = st -> {
            if (st.climbing && st.y > lastY[0]) {
                st.y += (st.y - lastY[0]) * 0.5;
            }
            lastY[0] = st.y;
        };
        for (int i = 0; i < 480; i++) {
            scaffoldScript(cheat, rnd, i);
            cheat.tick();
        }
        assertTrue(cheat.flagged > 20, "fast climb flagged " + cheat.flagged);
    }

    static ClientWorld bubbleWorld(int column) {
        ClientWorld w = TestWorlds.flat(2, STONE);
        // A 1x1 water column, y 64..71, walled in stone with a 3-high doorway, open at the top.
        for (int y = 64; y <= 71; y++) {
            TestWorlds.place(w, 0, y, 0, column);
            for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                if (!(y <= 66 && d[0] == 1)) {
                    TestWorlds.place(w, d[0], y, d[1], STONE);
                }
            }
        }
        return w;
    }

    @Test
    void bubbleColumnsAreSimulated() {
        BlockTable t = table();
        for (int column : new int[] {BUBBLE_UP, BUBBLE_DOWN}) {
            Random rnd = new Random(column);
            Client c = new Client(t, bubbleWorld(column), 2.5, 64.0, 0.5);
            int bubbleTicks = 0;
            for (int i = 0; i < 600; i++) {
                // Walk into the column from the side opening; wander out again now and then.
                if ((i / 100) % 2 == 0) {
                    c.walkTo(0.5, 0.5);
                } else {
                    c.walkTo(3.5, 0.5 + rnd.nextDouble());
                }
                c.in.jump = rnd.nextInt(4) == 0;
                c.in.shiftDown = column == BUBBLE_DOWN && rnd.nextInt(3) == 0;
                c.tick();
                if (c.s.bubble) {
                    bubbleTicks++;
                }
                if (c.s.y > 74 || c.s.y < 60) {
                    break;
                }
            }
            assertTrue(bubbleTicks > 20, "bubble ticks " + bubbleTicks);
            assertTrue(c.exempt == 0, "exempt ticks " + c.exempt + " (" + c.firstExempt + ")");
            assertTrue(c.worst < 1.0E-9, "worst " + c.worst + " column " + column);
        }
        // A client that resists an up column (anti-bubble / velocity-style) is flagged.
        Client cheat = new Client(t, bubbleWorld(BUBBLE_UP), 2.5, 64.0, 0.5);
        double[] prev = {cheat.s.y};
        cheat.cheat = st -> {
            if (st.bubble && st.y > prev[0]) {
                st.y = prev[0] + (st.y - prev[0]) * 0.3;
            }
            prev[0] = st.y;
        };
        for (int i = 0; i < 200; i++) {
            cheat.walkTo(0.5, 0.5);
            cheat.tick();
        }
        assertTrue(cheat.flagged > 5, "anti-bubble flagged " + cheat.flagged);
    }

    /**
     * A sprint-swimmer teleported into an up column while swimming and sneaking (a real client:
     * its 0.6-high swimming box overlaps two bubble cells, the standing box three; both give the
     * same first move after the teleport, so the pose must stay open until it shows).
     */
    @Test
    void swimmerTeleportedIntoABubbleColumn() {
        BlockTable t = table();
        ClientWorld w = TestWorlds.flat(2, STONE);
        for (int y = 64; y <= 75; y++) {
            TestWorlds.place(w, 0, y, 0, BUBBLE_UP);
            for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                TestWorlds.place(w, d[0], y, d[1], STONE);
            }
        }
        for (int run = 0; run < 2; run++) {
            Client c = new Client(t, w, 0.5, 64.0, 0.5);
            Random rnd = new Random(40 + run);
            boolean swimming = true;
            double worst = 0.0;
            for (int i = 0; i < 160; i++) {
                if (i % 40 == 0) {
                    // Server teleport into the column (absolute: velocity zeroed, flags kept).
                    c.s.x = 0.5;
                    c.s.y = 68.0 + rnd.nextInt(3);
                    c.s.z = 0.5;
                    c.s.vx = c.s.vy = c.s.vz = 0.0;
                    c.ctx.resetTick();
                    c.ctx.teleport = true;
                    c.ctx.x = c.s.x;
                    c.ctx.y = c.s.y;
                    c.ctx.z = c.s.z;
                    c.ctx.positionChanged = true;
                    c.ctx.versionCount = 1;
                    c.ctx.modifierCount = 1;
                    c.engine.process(c.ctx);
                    continue;
                }
                c.in.sprint = true;
                c.in.forward = 1;
                c.in.strafe = rnd.nextInt(3) - 1;
                c.in.shiftDown = run == 0 || rnd.nextBoolean();
                c.in.pitch = (float) (rnd.nextGaussian() * 10.0);
                c.in.yaw += (float) (rnd.nextGaussian() * 5.0);
                c.cs.gather(w, t, false, c.s.x - 3, c.s.y - 3, c.s.z - 3, c.s.x + 3, c.s.y + 5, c.s.z + 3,
                        c.s.x - 1, c.s.y - 1, c.s.z - 1, c.s.x + 1, c.s.y + 3, c.s.z + 1);
                c.in.swimPose = swimming;
                c.in.sprintBase = true;
                c.in.sprintModifier = true;
                c.in.sneakSlow = c.shiftPrev;
                double h = swimming ? Simulator.HEIGHT_GLIDING : Simulator.HEIGHT_STANDING;
                c.s.swimming = swimming;
                c.sim.tick(c.s, c.in, PhysicsParams.DEFAULT, c.cs, h);
                swimming = c.s.swimming;
                PredictionResult r = c.send();
                if (r.predicted) {
                    worst = Math.max(worst, r.offset);
                }
            }
            assertTrue(worst < 1.0E-9, "run " + run + " worst " + worst);
        }
    }

    /**
     * A real client teleported out of the powder snow pit moved 0.9x and stopped dead on its first
     * tick: the multiplier the last tick in the snow set is consumed by the next move, wherever it is.
     */
    @Test
    void stuckMultiplierCarriesOverATeleport() {
        BlockTable t = table();
        Client c = new Client(t, powderWorld(), 0.5, 64.0, -1.5);
        c.boots = false;
        // Walk into the pit and sink in.
        for (int i = 0; i < 80; i++) {
            c.walkTo(0.5, 4.5);
            c.tick();
        }
        assertTrue(c.s.y < 63.9, "in the snow: " + c.s.y);
        // The stuck multiplier the client holds for its next move, from its box in the snow.
        double hw = Simulator.HALF_WIDTH;
        c.cs.gather(c.world, t, false, c.s.x - 3, c.s.y - 3, c.s.z - 3, c.s.x + 3, c.s.y + 5, c.s.z + 3,
                c.s.x - 1, c.s.y - 1, c.s.z - 1, c.s.x + 1, c.s.y + 3, c.s.z + 1);
        int carried = c.cs.stuckAt(c.s.x - hw, c.s.y, c.s.z - hw, c.s.x + hw, c.s.y + 1.8, c.s.z + hw, 1.0E-7);
        assertTrue(carried == CollisionSpace.STUCK_POWDER, "stuck mode " + carried + " at y " + c.s.y);
        // Server teleport onto open ground, answered by the client.
        c.s.x = 6.5;
        c.s.y = 64.0;
        c.s.z = -1.5;
        c.s.vx = c.s.vy = c.s.vz = 0.0;
        c.ctx.resetTick();
        c.ctx.teleport = true;
        c.ctx.x = c.s.x;
        c.ctx.y = c.s.y;
        c.ctx.z = c.s.z;
        c.ctx.positionChanged = true;
        c.ctx.versionCount = 1;
        c.ctx.modifierCount = 1;
        c.engine.process(c.ctx);
        double worst = 0.0;
        for (int i = 0; i < 20; i++) {
            c.walkTo(9.5, -1.5);
            c.cs.gather(c.world, t, false, c.s.x - 3, c.s.y - 3, c.s.z - 3, c.s.x + 3, c.s.y + 5, c.s.z + 3,
                    c.s.x - 1, c.s.y - 1, c.s.z - 1, c.s.x + 1, c.s.y + 3, c.s.z + 1);
            c.in.sneakSlow = c.shiftPrev;
            c.in.powderWalk = false;
            // First move: the multiplier from before the teleport; then the ground's own (none).
            c.in.stuckX = i == 0 ? (double) 0.9F : 0.0;
            c.in.stuckY = i == 0 ? 1.5 : 0.0;
            c.in.stuckZ = c.in.stuckX;
            c.in.sprintModifier = c.in.sprint;
            c.sim.tick(c.s, c.in, PhysicsParams.DEFAULT, c.cs, Simulator.HEIGHT_STANDING);
            PredictionResult r = c.send();
            if (r.predicted || "grace".equals(r.exemptReason)) {
                worst = Math.max(worst, r.offset);
            }
        }
        assertTrue(worst < 1.0E-9, "worst " + worst);
    }

    static ClientWorld powderWorld() {
        ClientWorld w = TestWorlds.flat(2, STONE);
        // A 5x5 pit of powder snow two deep in front of the spawn (floor at 63 -> snow 64..65 in a
        // dug pit: the floor below the pit is lowered by placing air at 63).
        for (int x = -2; x <= 2; x++) {
            for (int z = 2; z <= 6; z++) {
                TestWorlds.place(w, x, 63, z, POWDER);
                TestWorlds.place(w, x, 62, z, POWDER);
                TestWorlds.place(w, x, 61, z, STONE);
            }
        }
        return w;
    }

    @Test
    void powderSnowIsSimulated() {
        BlockTable t = table();
        for (boolean boots : new boolean[] {true, false}) {
            Random rnd = new Random(boots ? 1 : 2);
            Client c = new Client(t, powderWorld(), 0.5, 64.0, -1.5);
            c.boots = boots;
            int inSnow = 0;
            for (int i = 0; i < 700; i++) {
                if ((i / 140) % 2 == 0) {
                    c.walkTo(rnd.nextDouble() * 3 - 1.5, 4.5);
                } else {
                    c.walkTo(rnd.nextDouble() * 3 - 1.5, -1.5);
                }
                c.in.jump = rnd.nextInt(5) == 0;
                c.in.shiftDown = rnd.nextInt(8) == 0;
                c.tick();
                if (c.s.y < 64.0 - 1.0E-6) {
                    inSnow++;
                }
            }
            if (!boots) {
                assertTrue(inSnow > 30, "sank into the snow " + inSnow);
            }
            assertTrue(c.exempt == 0, "exempt ticks " + c.exempt + " (" + c.firstExempt + ")");
            assertTrue(c.worst < 1.0E-9, "worst " + c.worst + " boots " + boots);
        }
        // Walking on powder snow without leather boots (a "powder snow walker" / Jesus variant).
        Client cheat = new Client(t, powderWorld(), 0.5, 64.0, -1.5);
        cheat.boots = false;
        cheat.in.powderWalk = true;
        cheat.cheat = st -> {
            if (st.y < 64.0 && st.z > 1.7 && st.z < 7.3) {
                st.y = 64.0;
                st.onGround = true;
            }
        };
        for (int i = 0; i < 300; i++) {
            cheat.walkTo(0.5, (i / 60) % 2 == 0 ? 5.5 : -1.5);
            cheat.tick();
        }
        assertTrue(cheat.flagged > 10, "snow walker flagged " + cheat.flagged);
    }
}
