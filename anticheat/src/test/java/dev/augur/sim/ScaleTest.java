package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 0.13.0: the player's own scale attribute is simulated. Up to 0.12.0 every tick of a player whose
 * scale was not 1 was exempt, so on a server that scales players (minigames, size plugins, the
 * {@code /attribute} command) a movement cheat was unchecked for as long as the scale held. Vanilla
 * scales the box width, height and eye height of every pose ({@code LivingEntity.getDimensions},
 * float arithmetic) and nothing else: step height, jump strength and speed are their own attributes.
 */
class ScaleTest {
    static final int AIR = 0;
    static final int STONE = 1;

    static BlockTable table() {
        BlockTable.Builder b = BlockTable.builder(2, "scale-test");
        b.air(AIR);
        b.solid(STONE, 0.6F);
        return b.build();
    }

    /** Walls, a one-block step, a pillar row, and a tunnel one block high (only a small player fits upright). */
    static ClientWorld world() {
        ClientWorld w = TestWorlds.flat(2, STONE);
        for (int z = -6; z <= 6; z++) {
            TestWorlds.place(w, 7, 64, z, STONE);
            TestWorlds.place(w, 7, 65, z, STONE);
            TestWorlds.place(w, -7, 64, z, STONE);
            TestWorlds.place(w, -7, 65, z, STONE);
        }
        for (int x = -6; x <= 6; x++) {
            TestWorlds.place(w, x, 64, 7, STONE);
            TestWorlds.place(w, x, 65, 7, STONE);
        }
        for (int x = -2; x <= 0; x++) {
            TestWorlds.place(w, x, 64, -4, STONE); // a step to jump onto
        }
        for (int z = 1; z <= 5; z += 2) {
            TestWorlds.place(w, 3, 64, z, STONE); // pillars
            TestWorlds.place(w, 3, 65, z, STONE);
        }
        for (int z = -3; z <= 0; z++) {
            TestWorlds.place(w, 5, 65, z, STONE); // tunnel roof at y 65: 1 block of headroom
        }
        return w;
    }

    private static void wander(ContextBlockTest.Client c, Random rnd, int ticks, double[] target) {
        for (int i = 0; i < ticks; i++) {
            if (i % 60 == 0 || Math.hypot(target[0] - c.s.x, target[1] - c.s.z) < 0.5) {
                target[0] = -5.5 + rnd.nextDouble() * 11.0;
                target[1] = -5.5 + rnd.nextDouble() * 11.0;
            }
            c.walkTo(target[0], target[1]);
            c.in.jump = rnd.nextInt(12) == 0;
            c.in.sprint = c.in.forward > 0 && rnd.nextInt(3) > 0 && !c.in.shiftDown;
            if (i % 40 == 0) {
                c.in.shiftDown = rnd.nextInt(5) == 0;
            }
            c.tick();
        }
    }

    @Test
    void scaledPlayersArePredictedEveryTick() {
        for (double scale : new double[] {0.5, 0.75, 1.5, 2.0}) {
            ContextBlockTest.Client c = new ContextBlockTest.Client(table(), world(), 0.5, 64.0, 0.5);
            c.scale(scale);
            wander(c, new Random(Double.hashCode(scale)), 1500, new double[2]);
            // One tick: the client resizes its box only after the first tick's move.
            assertEquals(1, c.exempt, "scale " + scale + " exempt: " + c.firstExempt);
            assertEquals("scale-change", c.firstExempt);
            assertTrue(c.predicted >= 1490, "scale " + scale + " predicted " + c.predicted);
            assertEquals(0, c.flagged, "scale " + scale + " worst " + c.worst);
        }
    }

    /** Control: the world is dimension-sensitive, so a model at the wrong size mispredicts. */
    @Test
    void anEngineAtTheWrongSizeWouldMispredict() {
        for (double scale : new double[] {0.5, 2.0}) {
            ContextBlockTest.Client c = new ContextBlockTest.Client(table(), world(), 0.5, 64.0, 0.5);
            c.sim.setScale(scale); // the client is scaled, the engine is told nothing
            wander(c, new Random(Double.hashCode(scale)), 1500, new double[2]);
            assertTrue(c.flagged + c.exempt > 10, "scale " + scale + ": flagged " + c.flagged + " exempt " + c.exempt);
        }
    }

    @Test
    void aSmallPlayerWalksUprightThroughALowTunnel() {
        ContextBlockTest.Client c = new ContextBlockTest.Client(table(), world(), 3.5, 64.0, -1.5);
        c.scale(0.5);
        for (int i = 0; i < 80; i++) {
            c.walkTo(6.5, -1.5); // through the tunnel under the roof at x 5
            c.tick();
        }
        assertTrue(c.s.x > 5.7, "x " + c.s.x);
        assertEquals(0, c.flagged, "worst " + c.worst);
        assertEquals(1, c.exempt, String.valueOf(c.firstExempt)); // the resize tick
    }

    @Test
    void movementCheatsWhileScaledAreFlagged() {
        for (double scale : new double[] {0.5, 2.0}) {
            ContextBlockTest.Client c = new ContextBlockTest.Client(table(), world(), 0.5, 64.0, 0.5);
            c.scale(scale);
            c.cheat = st -> {
                st.x += st.vx * 0.25; // a 25% speed module
                st.z += st.vz * 0.25;
            };
            wander(c, new Random(5), 300, new double[2]);
            assertTrue(c.flagged > 20, "scale " + scale + " flagged " + c.flagged);
        }
    }

    @Test
    void aScaleChangeInFlightIsExemptAndThenPredicted() {
        ContextBlockTest.Client c = new ContextBlockTest.Client(table(), world(), 0.5, 64.0, 0.5);
        double[] target = new double[2];
        wander(c, new Random(9), 40, target);
        // The server sends scale 2: until the client answers, either size is possible.
        PhysicsParams big = c.params.withAttribute("scale", 2.0);
        c.pendingParams = big;
        c.exempt = 0;
        wander(c, new Random(10), 3, target);
        assertEquals(3, c.exempt);
        // Acknowledged: the client is big now, and so is the engine's model.
        c.pendingParams = null;
        c.scale(2.0);
        c.exempt = 0;
        c.flagged = 0;
        c.firstExempt = null;
        wander(c, new Random(11), 400, target);
        // The first confirmed tick may still move with the old box (refreshDimensions runs after
        // the move), then every tick is predicted.
        assertEquals(1, c.exempt, String.valueOf(c.firstExempt));
        assertEquals("scale-change", c.firstExempt);
        assertEquals(0, c.flagged, "worst " + c.worst);
    }
}
