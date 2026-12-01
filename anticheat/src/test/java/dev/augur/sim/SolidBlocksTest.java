package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 0.12.0: three places the engine did not look. Trapdoor ladders (an open trapdoor above a ladder
 * facing the same way is climbable) were exempt whenever a trapdoor and a climbable block were near
 * the player; every shulker box was exempt, open or shut; boats were not modelled at all, so a
 * player standing on a parked boat could not be explained. A scripted client applying the vanilla
 * rules must now be predicted on every tick, and the matching cheats must be flagged.
 */
class SolidBlocksTest {
    static final int AIR = 0;
    static final int STONE = 1;
    static final int LADDER_N = 2;
    static final int TRAPDOOR_OPEN_N = 3;
    static final int TRAPDOOR_OPEN_E = 4;
    static final int SHULKER = 5;
    /** Direction.NORTH / EAST ordinals. */
    static final int NORTH = 2;
    static final int EAST = 5;

    static BlockTable table() {
        BlockTable.Builder b = BlockTable.builder(6, "solid-test");
        b.air(AIR);
        b.solid(STONE, 0.6F);
        double[] northPlate = {0, 0, 0.8125, 1, 1, 1};
        b.set(LADDER_N, BlockTable.CLIMBABLE, 0.6F, 1.0F, 1.0F, northPlate.clone(), northPlate.clone());
        b.ladder(LADDER_N, NORTH);
        b.set(TRAPDOOR_OPEN_N, BlockTable.TRAPDOOR, 0.6F, 1.0F, 1.0F, northPlate.clone(), northPlate.clone());
        b.openTrapdoor(TRAPDOOR_OPEN_N, NORTH);
        double[] westPlate = {0, 0, 0, 0.1875, 1, 1};
        b.set(TRAPDOOR_OPEN_E, BlockTable.TRAPDOOR, 0.6F, 1.0F, 1.0F, westPlate.clone(), westPlate.clone());
        b.openTrapdoor(TRAPDOOR_OPEN_E, EAST);
        b.set(SHULKER, 0, 0.6F, 1.0F, 1.0F, new double[] {0, 0, 0, 1, 1, 1}, new double[] {0, 0, 0, 1, 1, 1});
        b.shulkerBox(SHULKER, 1);
        return b.build();
    }

    private static ClientWorld ladderWorld(int top) {
        ClientWorld w = TestWorlds.flat(2, STONE);
        // A wall at z = 1 with a ladder on its north face, y 64..68, and a trapdoor above it.
        for (int y = 64; y <= 72; y++) {
            TestWorlds.place(w, 0, y, 1, STONE);
        }
        for (int y = 64; y <= 68; y++) {
            TestWorlds.place(w, 0, y, 0, LADDER_N);
        }
        TestWorlds.place(w, 0, 69, 0, top);
        return w;
    }

    private static void climbScript(ContextBlockTest.Client c, Random rnd, int i) {
        int phase = (i / 80) % 3;
        c.in.sprint = false;
        c.in.shiftDown = false;
        if (phase == 0 || phase == 1) {
            // Into the ladder (horizontal collision climbs), jump held now and then.
            c.walkTo(0.5, 1.2);
            c.in.jump = rnd.nextInt(3) != 0;
            c.in.shiftDown = phase == 1 && rnd.nextInt(4) == 0;
        } else {
            c.walkTo(0.5, -2.0 - rnd.nextDouble());
            c.in.jump = false;
        }
    }

    @Test
    void trapdoorLaddersAreSimulated() {
        BlockTable t = table();
        Random rnd = new Random(7);
        ContextBlockTest.Client c = new ContextBlockTest.Client(t, ladderWorld(TRAPDOOR_OPEN_N), 0.5, 64.0, -1.5);
        double maxY = 0.0;
        int trapdoorTicks = 0;
        for (int i = 0; i < 720; i++) {
            climbScript(c, rnd, i);
            c.tick();
            maxY = Math.max(maxY, c.s.y);
            if (Math.floor(c.s.y) == 69 && c.s.climbableAfter) {
                trapdoorTicks++;
            }
        }
        assertTrue(maxY > 69.4, "climbed into the trapdoor cell: " + maxY);
        assertTrue(trapdoorTicks > 10, "ticks climbing the trapdoor " + trapdoorTicks);
        assertEquals(0, c.exempt, "exempt ticks (" + c.firstExempt + ")");
        assertTrue(c.worst < 1.0E-9, "worst " + c.worst);

        // A trapdoor facing another way is not climbable: the vanilla client falls off the top of
        // the ladder, and so must the engine's model.
        // (It can still stand on the top of the ladder's plate and jump from there.)
        ContextBlockTest.Client other = new ContextBlockTest.Client(t, ladderWorld(TRAPDOOR_OPEN_E), 0.5, 64.0, -1.5);
        int otherTrapdoorClimb = 0;
        for (int i = 0; i < 480; i++) {
            climbScript(other, rnd, i);
            other.tick();
            if (Math.floor(other.s.y) == 69 && other.s.climbableAfter) {
                otherTrapdoorClimb++;
            }
        }
        assertEquals(0, otherTrapdoorClimb, "climbing a trapdoor facing away from the ladder");
        assertEquals(0, other.exempt, "exempt ticks (" + other.firstExempt + ")");
        assertTrue(other.worst < 1.0E-9, "worst " + other.worst);

        // FastClimb on the trapdoor ladder (exempt up to 0.11.0).
        ContextBlockTest.Client cheat = new ContextBlockTest.Client(t, ladderWorld(TRAPDOOR_OPEN_N), 0.5, 64.0, -1.5);
        double[] lastY = {cheat.s.y};
        cheat.cheat = st -> {
            if (st.climbing && st.y > lastY[0]) {
                st.y += (st.y - lastY[0]) * 0.5;
            }
            lastY[0] = st.y;
        };
        for (int i = 0; i < 480; i++) {
            climbScript(cheat, rnd, i);
            cheat.tick();
        }
        assertTrue(cheat.flagged > 20, "fast climb flagged " + cheat.flagged);
    }

    private static ClientWorld shulkerWorld() {
        ClientWorld w = TestWorlds.flat(2, STONE);
        // A shulker box step and a two-high shulker wall.
        TestWorlds.place(w, 3, 64, 0, SHULKER);
        TestWorlds.place(w, 0, 64, 3, SHULKER);
        TestWorlds.place(w, 0, 65, 3, SHULKER);
        return w;
    }

    private static void wander(ContextBlockTest.Client c, Random rnd, int i) {
        if (i % 25 == 0) {
            double[][] goals = {{3.5, 0.5}, {0.5, 3.5}, {-1.5, -1.5}, {4.5, 2.5}};
            double[] g = goals[rnd.nextInt(goals.length)];
            c.walkTo(g[0], g[1]);
        }
        c.in.jump = rnd.nextInt(5) == 0;
        c.in.sprint = false;
        c.in.shiftDown = (i / 50) % 4 == 3;
    }

    @Test
    void closedShulkerBoxesAreSolidAndOpeningOnesExempt() {
        BlockTable t = table();
        Random rnd = new Random(11);
        ClientWorld w = shulkerWorld();
        ContextBlockTest.Client c = new ContextBlockTest.Client(t, w, 1.5, 64.0, 1.5);
        for (int i = 0; i < 600; i++) {
            wander(c, rnd, i);
            c.tick();
        }
        assertEquals(0, c.exempt, "exempt ticks near closed shulker boxes (" + c.firstExempt + ")");
        assertTrue(c.predicted > 590, "predicted " + c.predicted);
        assertTrue(c.worst < 1.0E-9, "worst " + c.worst);

        // A lid opens: ticks near it are left out until the close settled on the client.
        w.shulkerEvent(3, 64, 0, true, 0L);
        ContextBlockTest.Client near = new ContextBlockTest.Client(t, w, 2.5, 64.0, 0.5);
        near.tick();
        assertEquals("shulker-lid", near.firstExempt);
        w.shulkerEvent(3, 64, 0, false, 5L);
        w.tickShulkerLids(5L);
        assertTrue(w.shulkerLidMoving(3, 64, 0), "close not processed yet");
        for (int i = 0; i < 14; i++) {
            w.tickShulkerLids(6L);
        }
        assertTrue(!w.shulkerLidMoving(3, 64, 0), "lid settled");

        // Speed beside a closed shulker box (every such tick was exempt up to 0.11.0).
        ContextBlockTest.Client cheat = new ContextBlockTest.Client(t, w, 1.5, 64.0, 1.5);
        cheat.cheat = st -> {
            st.x += Math.signum(st.vx) * 0.08;
            st.z += Math.signum(st.vz) * 0.08;
        };
        for (int i = 0; i < 200; i++) {
            wander(cheat, rnd, i);
            cheat.tick();
        }
        assertTrue(cheat.flagged > 50, "speed beside shulker boxes flagged " + cheat.flagged);
    }

    /** A parked oak boat (1.375 x 0.5625) at (3, 64, 0.5): its box, as the server sends it. */
    private static double[] boat() {
        double hw = 1.375F / 2.0;
        return new double[] {3.0 - hw, 64.0, 0.5 - hw, 3.0 + hw, 64.0 + 0.5625F, 0.5 + hw};
    }

    private static void boatScript(ContextBlockTest.Client c, Random rnd, int i) {
        // Walk onto the boat (a 0.5625 step), stand, jump on it, walk off, repeat.
        int phase = (i / 40) % 4;
        c.in.sprint = false;
        c.in.shiftDown = false;
        if (phase == 0 || phase == 1) {
            c.walkTo(3.0, 0.5);
        } else if (phase == 2) {
            c.in.forward = 0;
            c.in.jump = rnd.nextInt(4) == 0;
            return;
        } else {
            c.walkTo(-1.0, 0.5 + rnd.nextDouble());
        }
        c.in.jump = rnd.nextInt(10) == 0;
    }

    @Test
    void parkedBoatsAreSolid() {
        BlockTable t = table();
        Random rnd = new Random(21);
        ContextBlockTest.Client c = new ContextBlockTest.Client(t, TestWorlds.flat(2, STONE), 0.0, 64.0, 0.5);
        c.solids = boat();
        c.solidCount = 1;
        double maxY = 0.0;
        for (int i = 0; i < 640; i++) {
            boatScript(c, rnd, i);
            c.tick();
            if (c.s.onGround) {
                maxY = Math.max(maxY, c.s.y);
            }
        }
        assertTrue(maxY > 64.5, "stood on the boat: " + maxY);
        assertEquals(0, c.exempt, "exempt ticks (" + c.firstExempt + ")");
        assertTrue(c.worst < 1.0E-9, "worst " + c.worst);

        // The same client against an engine that does not know the boat (up to 0.11.0): flagged.
        ContextBlockTest.Client blind = new ContextBlockTest.Client(t, TestWorlds.flat(2, STONE), 0.0, 64.0, 0.5);
        blind.solids = boat();
        blind.solidCount = 1;
        blind.engineSeesSolids = false;
        Random rnd2 = new Random(21);
        for (int i = 0; i < 640; i++) {
            boatScript(blind, rnd2, i);
            blind.tick();
        }
        assertTrue(blind.flagged > 0, "a boat the engine cannot see is a false positive: " + blind.flagged);

        // A moving boat within reach of the move: left out, not guessed.
        ContextBlockTest.Client moving = new ContextBlockTest.Client(t, TestWorlds.flat(2, STONE), 2.0, 64.0, 0.5);
        moving.solids = boat();
        moving.solidCount = 1;
        moving.solidsUnsettled = true;
        moving.walkTo(3.0, 0.5);
        moving.tick();
        assertEquals("solid-entity", moving.firstExempt);

        // Air-walking off the boat's edge is flagged.
        ContextBlockTest.Client cheat = new ContextBlockTest.Client(t, TestWorlds.flat(2, STONE), 0.0, 64.0, 0.5);
        cheat.solids = boat();
        cheat.solidCount = 1;
        cheat.cheat = st -> {
            if (!st.onGround && st.vy < 0.0 && st.y > 64.0) {
                st.y += -st.vy * 0.9;
                st.vy = 0.0;
            }
        };
        for (int i = 0; i < 320; i++) {
            boatScript(cheat, rnd, i);
            cheat.tick();
        }
        assertTrue(cheat.flagged > 10, "glide near the boat flagged " + cheat.flagged);
    }
}
