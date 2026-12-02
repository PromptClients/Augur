package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 0.15.0: 1.21.2+ clients join the 1.21.1 server through ViaVersion and move by slightly different
 * rules (read from the decompiled 1.21.4 client, see {@link Simulator#setModern}). A scripted client
 * applying the newer rules must be predicted exactly when the engine knows its version, and the
 * differences must be real: judged by the 1.21.1 rules the same client shows offsets (that is what
 * real 1.21.4 clients did in the environment arena before this round).
 */
class ModernClientTest {

    private static ContextBlockTest.Client client(BlockTable t, ClientWorld w, double x, double y, double z,
                                                  boolean engineModern) {
        ContextBlockTest.Client c = new ContextBlockTest.Client(t, w, x, y, z);
        c.clientModern = true;
        c.engineModern = engineModern;
        return c;
    }

    @Test
    void bubbleColumnsActAfterTheTick() {
        BlockTable t = ContextBlockTest.table();
        for (int column : new int[] {ContextBlockTest.BUBBLE_UP, ContextBlockTest.BUBBLE_DOWN}) {
            int[] flagged = new int[2];
            for (int engine = 0; engine < 2; engine++) {
                Random rnd = new Random(column);
                ContextBlockTest.Client c = client(t, ContextBlockTest.bubbleWorld(column), 2.5, 64.0, 0.5, engine == 1);
                int bubbleTicks = 0;
                for (int i = 0; i < 600; i++) {
                    if ((i / 100) % 2 == 0) {
                        c.walkTo(0.5, 0.5);
                    } else {
                        c.walkTo(3.5, 0.5 + rnd.nextDouble());
                    }
                    c.in.jump = rnd.nextInt(4) == 0;
                    c.in.shiftDown = column == ContextBlockTest.BUBBLE_DOWN && rnd.nextInt(3) == 0;
                    c.tick();
                    if (c.s.bubble) {
                        bubbleTicks++;
                    }
                    if (c.s.y > 74 || c.s.y < 60) {
                        break;
                    }
                }
                assertTrue(bubbleTicks >= 10, "bubble ticks " + bubbleTicks);
                assertEquals(0, c.exempt, "exempt " + c.firstExempt);
                if (engine == 1) {
                    assertTrue(c.worst < 1.0E-9, "worst " + c.worst + " column " + column);
                }
                flagged[engine] = c.flagged;
            }
            assertTrue(flagged[0] > 0, "the 1.21.1 rules should not explain a 1.21.2+ client in a column " + column);
        }
    }

    @Test
    void powderSnowHasNoFallingShapeForNewerClients() {
        BlockTable t = ContextBlockTest.table();
        int[] flagged = new int[2];
        for (int engine = 0; engine < 2; engine++) {
            // Dropped from 8 blocks onto the powder snow pit: a 1.21.1 client lands on the falling
            // shape (fall distance over 2.5), a 1.21.2+ client has no fall distance and sinks in.
            ContextBlockTest.Client c = client(t, ContextBlockTest.powderWorld(), 0.5, 72.0, 4.5, engine == 1);
            c.s.onGround = false;
            c.s.vy = 0.0;
            c.engine.reset();
            c.send();
            double lowest = 99;
            for (int i = 0; i < 80; i++) {
                c.in.forward = 0;
                c.tick();
                lowest = Math.min(lowest, c.s.y);
            }
            assertTrue(lowest < 64.0, "sank into the snow: " + lowest);
            if (engine == 1) {
                assertTrue(c.worst < 1.0E-9, "worst " + c.worst);
            }
            flagged[engine] = c.flagged;
        }
        assertTrue(flagged[0] > 0, "the 1.21.1 rules expect a landing on the falling shape");
    }

    @Test
    void slimeSlowdownUsesTheVelocityAfterGravity() {
        BlockTable t = TestWorlds.table();
        int[] flagged = new int[2];
        for (int engine = 0; engine < 2; engine++) {
            Random rnd = new Random(7);
            ContextBlockTest.Client c = client(t, TestWorlds.flat(2, TestWorlds.SLIME), 0.5, 64.0, 0.5, engine == 1);
            for (int i = 0; i < 400; i++) {
                c.walkTo(rnd.nextDouble() * 12 - 6, rnd.nextDouble() * 12 - 6);
                c.in.sprint = (i / 40) % 2 == 0;
                c.in.jump = rnd.nextInt(10) == 0;
                c.tick();
            }
            if (engine == 1) {
                assertTrue(c.worst < 1.0E-9, "worst " + c.worst);
            }
            flagged[engine] = c.flagged;
        }
        assertTrue(flagged[0] > 0, "1.21.2+ slime walking is faster than 1.21.1's");
    }

    @Test
    void honeySlidesMatchOnBothVersions() {
        // HoneyBlock undoes and redoes the tick's gravity and drag itself, so the newer order gives
        // the same slide (to rounding): both engines explain a 1.21.2+ client.
        BlockTable t = TestWorlds.table();
        for (int engine = 0; engine < 2; engine++) {
            ClientWorld w = TestWorlds.flat(2, TestWorlds.STONE);
            for (int y = 64; y <= 75; y++) {
                TestWorlds.place(w, 1, y, 0, TestWorlds.HONEY);
            }
            ContextBlockTest.Client c = client(t, w, 0.6625, 74.0, 0.5, engine == 1);
            c.s.onGround = false;
            c.s.vy = 0.0;
            c.engine.reset();
            c.send();
            c.in.forward = 1;
            c.in.yaw = -90.0F;
            int slides = 0;
            for (int i = 0; i < 40 && c.s.y > 64.5; i++) {
                c.tick();
                if (c.s.honeySlide) {
                    slides++;
                }
            }
            assertTrue(slides >= 5, "slides " + slides);
            assertTrue(c.worst < 1.0E-9, "worst " + c.worst + " engine " + engine);
        }
    }

    @Test
    void pathCellKeysRoundTrip() {
        int[][] cells = {{0, 0, 0}, {-1, -64, -1}, {29_999_999, 319, -29_999_999}, {-30_000_000, 2047, 30_000_000}};
        for (int[] c : cells) {
            long k = Simulator.cellKey(c[0], c[1], c[2]);
            assertEquals(c[0], Simulator.cellX(k));
            assertEquals(c[1], Simulator.cellY(k));
            assertEquals(c[2], Simulator.cellZ(k));
        }
        // Box.raycast: a segment entering the unit cell through its west face at a quarter of the way.
        assertEquals(0.25, Simulator.entry(1, 0, 0, 2, 1, 1, 0.5, 0.5, 0.5, 2.0, 0.0, 0.0), 1.0E-12);
        // A segment that starts inside the cell enters nothing.
        assertTrue(Double.isNaN(Simulator.entry(0, 0, 0, 1, 1, 1, 0.5, 0.5, 0.5, 2.0, 0.0, 0.0)));
    }

    @Test
    void jumpKeepsALargerUpwardSpeed() {
        BlockTable t = TestWorlds.table();
        ClientWorld w = TestWorlds.flat(1, TestWorlds.STONE);
        CollisionSpace cs = new CollisionSpace();
        double[] vy = new double[2];
        for (int v = 0; v < 2; v++) {
            Simulator sim = new Simulator();
            sim.setModern(v == 1);
            SimState s = new SimState();
            s.x = 0.5;
            s.y = 64.0;
            s.z = 0.5;
            s.onGround = true;
            s.vy = 0.6; // a launch (an explosion's knockback) on a grounded tick
            TickInput in = new TickInput();
            in.jump = true;
            cs.gather(w, t, false, -3, 61, -3, 4, 70, 4, -1, 63, -1, 2, 66, 2);
            sim.tick(s, in, PhysicsParams.DEFAULT, cs, Simulator.HEIGHT_STANDING);
            vy[v] = s.my;
        }
        assertEquals((double) 0.42F, vy[0], 1.0E-9, "1.21.1: the jump replaces the vertical speed");
        assertEquals(0.6, vy[1], 1.0E-9, "1.21.2+: max(jump, vy)");
    }
}
