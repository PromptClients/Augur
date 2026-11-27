package dev.augur.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.util.AABB;
import org.junit.jupiter.api.Test;

class TransactionAndTrackingTest {

    @Test
    void acknowledgementsAdvanceInOrder() {
        TransactionTracker tx = new TransactionTracker();
        int a = tx.nextId();
        int b = tx.nextId();
        int c = tx.nextId();
        assertTrue(TransactionTracker.isOurs(a));
        tx.onSent(a, 0L);
        tx.onSent(b, 50_000_000L);
        tx.onSent(c, 100_000_000L);
        assertEquals(3, tx.sentSeq());
        assertEquals(0, tx.ackedSeq());

        assertTrue(tx.onPong(a, 120_000_000L));
        assertEquals(1, tx.ackedSeq());
        assertEquals(120.0, tx.lastRttMillis(), 1.0E-9);
        assertEquals(2, tx.pendingCount());

        // Foreign ping ids are ignored.
        assertFalse(tx.onPong(1234, 130_000_000L));
        assertEquals(1, tx.ackedSeq());

        // Skipping b resynchronises on c and records the anomaly.
        assertTrue(tx.onPong(c, 200_000_000L));
        assertEquals(3, tx.ackedSeq());
        assertEquals(0, tx.pendingCount());
        assertEquals(1, tx.outOfOrderCount());
    }

    @Test
    void relativeMovesDecodeLikeTheClient() {
        // Base off the 1/4096 grid is snapped before the delta is applied.
        double base = 10.00001;
        double decoded = TrackedEntity.decodeRelative(base, 0.25);
        assertEquals((Math.round(base * 4096.0) + 1024) / 4096.0, decoded, 0.0);
        // A zero delta keeps the exact base.
        assertEquals(base, TrackedEntity.decodeRelative(base, 0.0), 0.0);
    }

    @Test
    void candidateBoxBracketsEarlyAndLateViews() {
        TrackedEntity e = new TrackedEntity(7, true, 0.6, 1.8, 0.0, 0.0, 0.0);
        e.onPingSent(1);
        e.advanceView(1, 1);
        // Move after ping 1; ping 2 not yet acknowledged.
        e.relativeMove(3.0, 0.0, 0.0);
        e.onPingSent(2);
        e.advanceView(1, 2);
        // Late view has not started moving; early view assumed the update was applied: 1/3 there.
        assertEquals(0.0, e.viewX(), 1.0E-9);
        assertEquals(1.0, e.earlyViewX(), 1.0E-9);

        AABB box = new AABB();
        assertTrue(e.buildCandidateBox(false, box));
        assertEquals(-0.3, box.minX, 1.0E-9);
        assertEquals(1.3, box.maxX, 1.0E-9);
        // Raw targets add the converged position.
        assertTrue(e.buildCandidateBox(true, box));
        assertEquals(3.3, box.maxX, 1.0E-9);
    }

    @Test
    void earlyViewUsesLivePositionWhenNextPingNotSent() {
        TrackedEntity e = new TrackedEntity(7, true, 0.6, 1.8, 0.0, 0.0, 0.0);
        e.onPingSent(1);
        e.advanceView(1, 1);
        e.relativeMove(1.5, 0.0, 0.0);   // not yet covered by any ping
        e.advanceView(1, 1);
        assertEquals(0.0, e.viewX(), 1.0E-9);
        assertEquals(0.5, e.earlyViewX(), 1.0E-9);
    }

    @Test
    void viewInterpolatesOverThreeTicks() {
        TrackedEntity e = new TrackedEntity(1, true, 0.6, 1.8, 0.0, 0.0, 0.0);
        e.onPingSent(1);
        e.advanceView(1, 1);
        assertEquals(0.0, e.viewX(), 0.0);

        e.relativeMove(3.0, 0.0, 0.0);
        e.onPingSent(2);
        e.advanceView(2, 2);           // applied: 1/3 of the way
        assertEquals(1.0, e.viewX(), 1.0E-9);
        e.advanceView(2, 2);           // 1/2 of the remainder
        assertEquals(2.0, e.viewX(), 1.0E-9);
        e.advanceView(2, 2);
        assertEquals(3.0, e.viewX(), 1.0E-9);
        e.advanceView(2, 2);
        assertEquals(3.0, e.viewX(), 1.0E-9);
    }

    @Test
    void trackerRemovesAndIterates() {
        EntityTracker t = new EntityTracker();
        for (int i = 0; i < 40; i++) {
            t.spawnPlayer(i, i, 0, 0);
        }
        t.remove(5);
        t.remove(39);
        t.remove(0);
        assertEquals(37, t.size());
        assertEquals(null, t.get(5));
        assertEquals(12.0, t.get(12).x(), 0.0);
        t.onPingSent(1);
        t.advanceViews(1, 1);
        assertTrue(t.get(20).hasView());
    }
}
