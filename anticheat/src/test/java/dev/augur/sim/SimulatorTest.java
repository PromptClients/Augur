package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import org.junit.jupiter.api.Test;

/** Pins the simulator to well-known vanilla movement values. */
class SimulatorTest {
    private final BlockTable table = TestWorlds.table();
    private final Simulator sim = new Simulator();
    private final CollisionSpace cs = new CollisionSpace();

    private SimState standingAt(double x, double y, double z) {
        SimState s = new SimState();
        s.x = x;
        s.y = y;
        s.z = z;
        s.vy = -0.0784000015258789;
        s.onGround = true;
        return s;
    }

    private void tick(ClientWorld w, SimState s, TickInput in) {
        tick(w, s, in, PhysicsParams.DEFAULT);
    }

    private void tick(ClientWorld w, SimState s, TickInput in, PhysicsParams p) {
        cs.gather(w, table, false, s.x - 2, s.y - 2, s.z - 2, s.x + 2, s.y + 4, s.z + 2,
                s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 2, s.z + 1);
        sim.tick(s, in, p, cs, Simulator.HEIGHT_STANDING);
    }

    @Test
    void standingJumpFollowsVanillaArc() {
        ClientWorld w = TestWorlds.flat(1, TestWorlds.STONE);
        SimState s = standingAt(0.5, 64.0, 0.5);
        TickInput in = new TickInput();
        in.jump = true;
        double[] expected = {0.41999998688697815, 0.33319999363422365, 0.24813599859094576,
            0.16477328182606651, 0.08307781780646721, 0.0030162615090425808, -0.07544406518948656};
        for (int i = 0; i < expected.length; i++) {
            tick(w, s, in);
            in.jump = false;
            assertEquals(expected[i], s.my, 1.0E-12, "tick " + i);
            if (i == 5) {
                assertEquals(64.0 + 1.2522033402537, s.y, 1.0E-9, "apex");
            }
        }
        for (int i = 0; i < 20; i++) {
            tick(w, s, in);
        }
        assertEquals(64.0, s.y, 1.0E-12);
        assertTrue(s.onGround);
    }

    @Test
    void walkingAndSprintingReachVanillaSpeeds() {
        ClientWorld w = TestWorlds.flat(2, TestWorlds.STONE);
        SimState s = standingAt(0.5, 64.0, -20.5);
        TickInput in = new TickInput();
        in.forward = 1;
        for (int i = 0; i < 40; i++) {
            tick(w, s, in);
        }
        assertEquals(0.21585, s.mz, 1.0E-4, "walk");
        assertEquals(0.0, s.mx, 1.0E-12);

        SimState r = standingAt(0.5, 64.0, -20.5);
        in.sprint = true;
        in.sprintModifier = true;
        for (int i = 0; i < 40; i++) {
            tick(w, r, in);
        }
        assertEquals(0.2806, r.mz, 1.0E-4, "sprint");
    }

    @Test
    void walksUpSlabButNotFullBlock() {
        ClientWorld w = TestWorlds.flat(1, TestWorlds.STONE);
        for (int x = -2; x <= 2; x++) {
            TestWorlds.place(w, x, 64, 3, TestWorlds.SLAB);
            TestWorlds.place(w, x, 64, 4, TestWorlds.SLAB);
        }
        SimState s = standingAt(0.5, 64.0, 0.5);
        TickInput in = new TickInput();
        in.forward = 1;
        boolean stepped = false;
        for (int i = 0; i < 30; i++) {
            tick(w, s, in);
            stepped |= s.y == 64.5;
        }
        assertTrue(stepped, "should step onto the slab");

        ClientWorld wall = TestWorlds.flat(1, TestWorlds.STONE);
        for (int x = -2; x <= 2; x++) {
            TestWorlds.place(wall, x, 64, 3, TestWorlds.STONE);
            TestWorlds.place(wall, x, 65, 3, TestWorlds.STONE);
        }
        SimState t = standingAt(0.5, 64.0, 0.5);
        for (int i = 0; i < 30; i++) {
            tick(wall, t, in);
        }
        assertEquals(64.0, t.y, 1.0E-12);
        assertEquals(3.0 - Simulator.HALF_WIDTH, t.z, 1.0E-9);
        assertTrue(t.horizontalCollision);
    }

    @Test
    void iceIsSlipperyAndSoulSandIsSlow() {
        ClientWorld ice = TestWorlds.flat(2, TestWorlds.ICE);
        SimState s = standingAt(0.5, 64.0, -20.5);
        TickInput in = new TickInput();
        in.forward = 1;
        for (int i = 0; i < 150; i++) {
            tick(ice, s, in);
        }
        // Terminal walking speed on ice: 0.1*0.98*(0.216/0.98^3) / (1 - 0.98*0.91) = 0.2079
        assertEquals(0.2079, s.mz, 1.0E-3, "ice speed");

        ClientWorld soul = TestWorlds.flat(2, TestWorlds.SOUL_SAND);
        SimState q = standingAt(0.5, 63.875, -20.5);
        for (int i = 0; i < 40; i++) {
            tick(soul, q, in);
        }
        // Speed factor scales carried velocity: 0.098 / (1 - 0.4 * 0.546) = 0.1254
        assertEquals(0.1254, q.mz, 1.0E-3, "soul sand speed");
    }

    @Test
    void slimeBouncesUnlessSneaking() {
        ClientWorld w = TestWorlds.flat(1, TestWorlds.SLIME);
        SimState s = standingAt(0.5, 70.0, 0.5);
        s.onGround = false;
        s.vy = 0.0;
        TickInput in = new TickInput();
        boolean bounced = false;
        for (int i = 0; i < 40 && !bounced; i++) {
            tick(w, s, in);
            bounced = s.bounced;
        }
        assertTrue(bounced);
        assertTrue(s.vy > 0.3, "bounce velocity " + s.vy);

        SimState q = standingAt(0.5, 70.0, 0.5);
        q.onGround = false;
        q.vy = 0.0;
        in.shiftDown = true;
        for (int i = 0; i < 40; i++) {
            tick(w, q, in);
            assertFalse(q.bounced);
        }
        assertEquals(64.0, q.y, 1.0E-12);
    }

    @Test
    void sneakingBacksOffEdges() {
        ClientWorld w = TestWorlds.flat(1, TestWorlds.AIR);
        TestWorlds.place(w, 0, 63, 0, TestWorlds.STONE);
        SimState s = standingAt(0.5, 64.0, 0.5);
        TickInput in = new TickInput();
        in.forward = 1;
        in.shiftDown = true;
        in.sneakSlow = true;
        for (int i = 0; i < 60; i++) {
            tick(w, s, in);
        }
        assertEquals(64.0, s.y, 1.0E-12, "must not fall off");
        assertTrue(s.z > 1.2 && s.z <= 1.3 + 1.0E-9, "stopped at edge " + s.z);
    }
}
