package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 0.11.0: blocks with vanilla's random render offset (short grass, flowers, bamboo, pointed
 * dripstone). Up to 0.10.0 they were "dynamic" and the engine exempted every tick within ~0.7
 * blocks of one: a speed or fly module in a meadow went unchecked. The offset is a pure function of
 * the position; the shapes it moves are moved exactly.
 */
class OffsetBlockTest {
    private static final double THRESHOLD = 0.003;
    private static final int AIR = 0;
    private static final int STONE = 1;
    private static final int GRASS = 2;
    private static final int BAMBOO = 3;

    private static BlockTable table() {
        BlockTable.Builder b = BlockTable.builder(4, "offset-test");
        b.air(AIR);
        b.solid(STONE, 0.6F);
        // Short grass: XYZ offset, no collision, the outline stays in place.
        b.set(GRASS, BlockTable.REPLACEABLE, 0.6F, 1.0F, 1.0F, null, new double[] {0.125, 0, 0.125, 0.875, 0.8125, 0.875});
        b.offset(GRASS, BlockTable.OFFSET_XYZ, BlockTable.OFFSET_MOVES_OUTLINE, 0.25F, 0.2F);
        // Bamboo stalk: XZ offset that moves its thin collision box.
        b.set(BAMBOO, 0, 0.6F, 1.0F, 1.0F, new double[] {0.40625, 0, 0.40625, 0.59375, 1, 0.59375},
                new double[] {0.40625, 0, 0.40625, 0.59375, 1, 0.59375});
        b.offset(BAMBOO, BlockTable.OFFSET_XZ, (byte) (BlockTable.OFFSET_MOVES_COLLISION | BlockTable.OFFSET_MOVES_OUTLINE),
                0.25F, 0.2F);
        return b.build();
    }

    @Test
    void offsetFunctionMatchesTheServer() {
        // Values the 1.21.1 server returned for short grass at (1, 0) (BlockStateBase.getOffset).
        assertEquals(0.11666667461395264, BlockTable.offsetX(BlockTable.OFFSET_XYZ, 0.25F, 1, 0), 0.0);
        assertEquals(-0.1333333333333333, BlockTable.offsetY(BlockTable.OFFSET_XYZ, 0.2F, 1, 0), 0.0);
        assertEquals(-0.01666666567325592, BlockTable.offsetZ(BlockTable.OFFSET_XYZ, 0.25F, 1, 0), 0.0);
        assertEquals(0.0, BlockTable.offsetY(BlockTable.OFFSET_XZ, 0.2F, 1, 0), 0.0);
    }

    @Test
    void bambooCollisionMovesWithItsOffset() {
        BlockTable t = table();
        ClientWorld w = TestWorlds.flat(1, STONE);
        int bx = 3;
        int bz = -2;
        TestWorlds.place(w, bx, 64, bz, BAMBOO);
        CollisionSpace cs = new CollisionSpace();
        cs.gather(w, t, false, bx - 1, 64, bz - 1, bx + 2, 66, bz + 2, bx - 1, 64, bz - 1, bx + 2, 66, bz + 2);
        double ox = t.offsetX(BAMBOO, bx, bz);
        double oz = t.offsetZ(BAMBOO, bx, bz);
        assertTrue(Math.abs(ox) + Math.abs(oz) > 0.01, "a non-trivial offset at this position");
        // A box just beside the moved stalk is free; the same box at the unmoved stalk position is not.
        double cx = bx + 0.5 + ox;
        double cz = bz + 0.5 + oz;
        assertTrue(!cs.noCollision(cx - 0.05, 64.1, cz - 0.05, cx + 0.05, 64.5, cz + 0.05));
        double sx = cx + 0.2;
        assertTrue(cs.noCollision(sx - 0.05, 64.1, cz - 0.05, sx + 0.05, 64.5, cz + 0.05));
    }

    @Test
    void movementAmongPlantsIsPredictedNotExempted() {
        BlockTable t = table();
        ClientWorld w = TestWorlds.flat(2, STONE);
        Random rnd = new Random(5);
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
                int r = rnd.nextInt(10);
                TestWorlds.place(w, x, 64, z, r == 0 ? BAMBOO : (r < 7 ? GRASS : AIR));
            }
        }
        for (boolean speed : new boolean[] {false, true}) {
            SimState s = new SimState();
            s.x = 0.5;
            s.y = 64.0;
            s.z = 0.5;
            s.vy = -0.0784000015258789;
            s.onGround = true;
            Simulator sim = new Simulator();
            CollisionSpace cs = new CollisionSpace();
            TickInput in = new TickInput();
            PredictionEngine engine = new PredictionEngine(THRESHOLD);
            PredictionContext ctx = new PredictionContext();
            ctx.world = w;
            ctx.table = t;
            ctx.versions[0] = PhysicsParams.DEFAULT;
            ctx.versionCount = 1;
            int predicted = 0;
            int flagged = 0;
            double worst = 0.0;
            boolean sprintPrev = false;
            for (int i = 0; i < 800; i++) {
                if (i > 0) {
                    if (rnd.nextInt(8) == 0) {
                        in.forward = rnd.nextInt(3) - 1;
                        in.strafe = rnd.nextInt(3) - 1;
                    }
                    in.sprint = in.forward == 1 && rnd.nextBoolean();
                    in.sprintModifier = in.sprint;
                    in.jump = s.onGround && rnd.nextInt(10) == 0;
                    in.yaw += (float) (rnd.nextGaussian() * 8.0);
                    if (Math.abs(s.x) > 6 || Math.abs(s.z) > 6) {
                        // Head back toward the centre (forward is (-sin yaw, cos yaw)).
                        in.yaw = (float) Math.toDegrees(Math.atan2(s.x, -s.z));
                        in.forward = 1;
                        in.strafe = 0;
                    }
                    cs.gather(w, t, false, s.x - 3, s.y - 3, s.z - 3, s.x + 3, s.y + 5, s.z + 3,
                            s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 3, s.z + 1);
                    double x0 = s.x;
                    double z0 = s.z;
                    sim.tick(s, in, PhysicsParams.DEFAULT, cs, Simulator.HEIGHT_STANDING);
                    if (speed) {
                        s.x += (s.x - x0) * 0.06;
                        s.z += (s.z - z0) * 0.06;
                    }
                }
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
                ctx.modifiers[0] = in.sprint;
                ctx.modifierCount = 1;
                ctx.versionCount = 1;
                PredictionResult r = engine.process(ctx);
                if (i > 5 && !speed) {
                    assertNull(r.exemptReason == null || r.exemptReason.equals("grace") ? null : r.exemptReason, "tick " + i);
                }
                if (r.predicted) {
                    predicted++;
                    worst = Math.max(worst, r.offset);
                    if (r.offset > THRESHOLD) {
                        flagged++;
                    }
                }
            }
            if (speed) {
                assertTrue(flagged > 100, "speed flagged " + flagged);
            } else {
                assertTrue(predicted > 750, "predicted " + predicted);
                assertTrue(worst < 1.0E-9, "worst " + worst);
            }
        }
    }
}
