package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import org.junit.jupiter.api.Test;

/**
 * 0.13.0: anchor and bed optimizers (HCsCR, and by its own account the others) remove the player's
 * collision with a respawn anchor or bed the player detonates, on the click, before the server's
 * explosion arrives. A player walking into that space within the round trip is somewhere the server
 * still has a block. Augur now predicts air there until the server has answered the click.
 */
class AnchorClipTest {
    static final int AIR = 0;
    static final int STONE = 1;
    static final int ANCHOR_1 = 2;

    static BlockTable table() {
        BlockTable.Builder b = BlockTable.builder(3, "anchor-test");
        b.air(AIR);
        b.solid(STONE, 0.6F);
        b.solid(ANCHOR_1, 0.6F);
        b.anchor(ANCHOR_1, 1);
        return b.build();
    }

    /** The client clips through the anchor at (1, 64, 0); the engine's world may or may not know. */
    private static ContextBlockTest.Client walkIn(boolean predicted) {
        BlockTable t = table();
        ClientWorld clientWorld = TestWorlds.flat(1, STONE); // the optimizer already removed the anchor
        ClientWorld engineWorld = TestWorlds.flat(1, STONE);
        TestWorlds.place(engineWorld, 1, 64, 0, ANCHOR_1);
        if (predicted) {
            engineWorld.predict(1, 64, 0, AIR, Long.MAX_VALUE, 7);
        }
        ContextBlockTest.Client c = new ContextBlockTest.Client(t, clientWorld, -0.5, 64.0, 0.5);
        c.ctx.world = engineWorld;
        for (int i = 0; i < 12; i++) {
            c.walkTo(3.5, 0.5);
            c.tick();
        }
        assertTrue(c.s.x > 1.0, "the client walked into the anchor's cell: x " + c.s.x);
        return c;
    }

    @Test
    void walkingIntoADetonatedAnchorBeforeTheServerAnswersIsExplained() {
        ContextBlockTest.Client c = walkIn(true);
        assertEquals(0, c.flagged, "worst " + c.worst);
    }

    @Test
    void withoutThePredictionItWouldBeFlagged() {
        ContextBlockTest.Client c = walkIn(false);
        assertTrue(c.flagged + c.exempt > 0, "flagged " + c.flagged + " exempt " + c.exempt);
    }
}
