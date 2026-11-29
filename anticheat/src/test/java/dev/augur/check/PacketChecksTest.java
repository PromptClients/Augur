package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.alert.AlertSink;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerData;
import dev.augur.data.TransactionTracker;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Deterministic protocol checks driven by synthetic packet streams. */
class PacketChecksTest {

    static final class Sink implements AlertSink {
        final List<String> violations = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            violations.add(check.name() + "/" + check.type());
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
        }

        @Override
        public boolean telemetryEnabled() {
            return false;
        }

        long count(String key) {
            return violations.stream().filter(v -> v.equals(key)).count();
        }
    }

    private long nanos = 1_000_000_000L;
    private int pingId;
    private double z;

    private PlayerData player(Sink sink) {
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, AugurConfig.defaults(), sink);
        d.setTestEntityId(1);
        return d;
    }

    /** Server sends a ping, client answers it, client ticks (moving forward 0.2 blocks). */
    private void tick(PlayerData d, float yaw, float pitch) {
        tick(d, yaw, pitch, () -> { });
    }

    /** Like {@link #tick}, with {@code actions} sent inside the client tick (vanilla order). */
    private void tick(PlayerData d, float yaw, float pitch, Runnable actions) {
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + 1);
        actions.run();
        nanos += 50_000_000L;
        z += 0.2;
        d.handleFlying(true, 0.5, 64.0, z, true, yaw, pitch, true, nanos);
    }

    @Test
    void invalidPitchAndDuplicateRotationFlag() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        tick(d, 0F, 10F);
        tick(d, 1F, 95F);
        assertEquals(1, sink.count("BadPackets/Pitch"));
        tick(d, 2F, 10F);
        tick(d, 2F, 10F);
        assertTrue(sink.count("BadPackets/DuplicateRotation") >= 1);
    }

    @Test
    void duplicateSprintSlotAndSelfHitFlag() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        tick(d, 0F, 0F);
        d.handleSprint(true);
        d.handleSprint(true);
        assertEquals(1, sink.count("BadPackets/DuplicateAction"));
        d.handleHeldSlot(3);
        d.handleHeldSlot(3);
        assertEquals(1, sink.count("BadPackets/Slot"));
        // A server-forced slot change is echoed back once: allowed.
        d.onServerHeldSlot(5);
        d.handleHeldSlot(5);
        assertEquals(1, sink.count("BadPackets/Slot"));
        d.handleAttack(1, nanos);
        assertEquals(1, sink.count("BadPackets/SelfHit"));
    }

    @Test
    void unknownPongFlagsTransaction() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        tick(d, 0F, 0F);
        d.handlePong(TransactionTracker.TAG | 0x7777, nanos);
        assertEquals(1, sink.count("BadPackets/Transaction"));
    }

    @Test
    void attackWithoutSwingAndPostOrderFlag() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.entities.spawnPlayer(7, 0.5, 64.0, 3.0);
        for (int i = 0; i < 3; i++) {
            tick(d, 0F, 0F);
        }
        tick(d, 0F, 0F, () -> d.handleAttack(7, nanos));
        assertEquals(1, sink.count("NoSwing/Attack"));
        assertEquals(0, sink.count("PacketOrder/Post"));
        tick(d, 0F, 0F, () -> {
            d.handleAttack(7, nanos);
            d.handleSwing(nanos);
        });
        assertEquals(1, sink.count("NoSwing/Attack"));

        // movement packet, then an attack + swing, then the next pong: sent after the tick ended.
        d.handleAttack(7, nanos);
        d.handleSwing(nanos);
        tick(d, 0F, 0F);
        tick(d, 0F, 0F);
        assertEquals(1, sink.count("PacketOrder/Post"));
    }

    @Test
    void attackingTwoEntitiesInOneTickFlagsMultiAura() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.entities.spawnPlayer(7, 0.5, 64.0, 3.0);
        d.entities.spawnPlayer(8, 1.5, 64.0, 3.0);
        tick(d, 0F, 0F);
        tick(d, 0F, 1F);
        tick(d, 0F, 2F, () -> {
            d.handleAttack(7, nanos);
            d.handleSwing(nanos);
            d.handleAttack(8, nanos);
            d.handleSwing(nanos);
        });
        assertEquals(1, sink.count("MultiAura/Targets"), sink.violations.toString());
    }

    @Test
    void rotatingWithInventoryOpenFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        tick(d, 0F, 0F);
        d.handleClick(0, 20, 0, 0, false, 1, nanos);
        tick(d, 0F, 0F);
        tick(d, 0F, 0F);
        tick(d, 5F, 0F);   // rotating two ticks after the click: impossible with a screen open
        assertEquals(1, sink.count("Inventory/Rotate"));
        d.handleCloseWindow(0);
        tick(d, 10F, 0F);
        assertEquals(1, sink.count("Inventory/Rotate"));
    }

    @Test
    void instantTotemRefillFlagsAutoTotem() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        tick(d, 0F, 0F);
        // pop sent after the ping of the next tick, client refills before its next movement packet;
        // a pattern is needed (4 of the last 6 reactions fast)
        for (int pop = 0; pop < 4; pop++) {
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            d.onTotemPop();
            d.handlePong(id, nanos + 1);
            d.handleClick(0, 45, 40, 2, true, 2, nanos + 2);
            assertEquals(pop < 3 ? 0 : 1, sink.count("AutoTotem/Reaction"));
            for (int i = 0; i < 5; i++) {
                tick(d, 0F, 0F);
            }
        }

        // a human: several ticks later
        Sink human = new Sink();
        PlayerData h = player(human);
        tick(h, 0F, 0F);
        int id2 = TransactionTracker.TAG | (++pingId);
        h.onTransactionSent(id2, nanos);
        h.onTotemPop();
        h.handlePong(id2, nanos + 1);
        for (int i = 0; i < 5; i++) {
            tick(h, 0F, 0F);
        }
        h.handleClick(0, 45, 40, 2, true, 2, nanos);
        assertEquals(0, human.count("AutoTotem/Reaction"));
    }

    @Test
    void useItemRotationMustMatchTickRotation() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        tick(d, 30F, 10F);
        d.handleUseItem(true, 1, 30F, 10F);
        tick(d, 30F, 10F);
        assertEquals(0, sink.count("UseRotation/Mismatch"));
        d.handleUseItem(true, 2, 30F, 90F);   // spoofed use rotation, camera unchanged
        tick(d, 30F, 10F);
        assertEquals(1, sink.count("UseRotation/Mismatch"));
    }

    @Test
    void swapRoundTripAroundAttackFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.entities.spawnPlayer(7, 0.5, 64.0, 3.0);
        tick(d, 0F, 0F);
        d.handleHeldSlot(0);
        tick(d, 0F, 0F);
        for (int i = 0; i < 10; i++) {
            d.handleHeldSlot(4);       // mace
            d.handleAttack(7, nanos);
            d.handleSwing(nanos);
            tick(d, 0F, 0F);
            d.handleHeldSlot(0);       // back to the sword next tick
            tick(d, 0F, 0F);
            tick(d, 0F, 0F);
        }
        // Rate test (0.9.0): flags once 7 of the last 10 swap-ins went straight back.
        assertEquals(4, sink.count("AttributeSwap/RoundTrip"));
    }

    @Test
    void occasionalFastRoundTripsOfAHumanSwapperPass() {
        // Recorded players swap back within a tick after ~13% of same-tick swap-ins: two of every
        // ten here, the rest three to six ticks later.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.entities.spawnPlayer(7, 0.5, 64.0, 3.0);
        tick(d, 0F, 0F);
        d.handleHeldSlot(0);
        tick(d, 0F, 0F);
        for (int i = 0; i < 60; i++) {
            d.handleHeldSlot(4);
            d.handleAttack(7, nanos);
            d.handleSwing(nanos);
            tick(d, 0F, 0F);
            int wait = i % 5 == 0 ? 0 : 2 + i % 4;
            for (int w = 0; w < wait; w++) {
                tick(d, 0F, 0F);
            }
            d.handleHeldSlot(0);
            tick(d, 0F, 0F);
            tick(d, 0F, 0F);
        }
        assertEquals(0, sink.count("AttributeSwap/RoundTrip"));
    }

    @Test
    void transactionClockedTimerCatchesSmallSpeedups() {
        Random rnd = new Random(7);
        // honest client with heavy upstream jitter and lag bursts
        Sink honest = new Sink();
        PlayerData h = player(honest);
        runClock(h, 1.0, rnd, 1600);
        assertEquals(0, honest.count("Timer/Clock"));
        // 1.05x timer
        Sink cheat = new Sink();
        PlayerData c = player(cheat);
        runClock(c, 1.05, rnd, 1600);
        assertTrue(cheat.count("Timer/Clock") >= 1, "timer flags " + cheat.count("Timer/Clock"));
    }

    /**
     * Server pings every 50 ms; the client processes each after a jittery downstream delay and ticks
     * at {@code speed} x 20 TPS. The inbound stream interleaves pongs and movement packets in client
     * time order; arrival times include a large random upstream delay (irrelevant to the check).
     */
    private void runClock(PlayerData d, double speed, Random rnd, int pings) {
        double clientTickInterval = 50.0 / speed;
        double nextClientTick = 0.0;
        int nextPing = 0;
        double[] pingProcessAt = new double[pings];
        for (int i = 0; i < pings; i++) {
            pingProcessAt[i] = i * 50.0 + 40.0 + rnd.nextGaussian() * 6.0;
        }
        long base = nanos;
        double zz = 0.0;
        while (nextPing < pings) {
            if (pingProcessAt[nextPing] <= nextClientTick) {
                int id = TransactionTracker.TAG | (++pingId);
                d.onTransactionSent(id, base + (long) (nextPing * 50.0 * 1.0E6));
                d.handlePong(id, base + (long) ((pingProcessAt[nextPing] + 80) * 1.0E6));
                nextPing++;
            } else {
                zz += 0.2;
                d.handleFlying(true, 0.5, 64.0, zz, true, 0F, 0F, true, base + (long) ((nextClientTick + 80) * 1.0E6));
                nextClientTick += clientTickInterval;
            }
        }
    }

    @Test
    void placingAgainstAFaceTheEyeCannotSeeFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        dev.augur.world.BlockTable.Builder b = dev.augur.world.BlockTable.builder(2, "test");
        b.air(0);
        b.solid(1, 0.6F);
        dev.augur.world.BlockTable previous = dev.augur.world.BlockTable.get();
        dev.augur.world.BlockTable.install(b.build());
        try {
            dev.augur.sim.TestSupport.loadFloor(d.world, 1);
            tick(d, 0F, 80F);
            tick(d, 0F, 81F);
            // Block at y=63 below the player's feet (64); clicking its bottom face (0) from above.
            d.handlePlace(0, 63, (int) Math.floor(z), 0, 0.5F, 0.0F, 0.5F, true, false, 1, nanos);
            assertEquals(1, sink.count("Place/Face"));
            // Clicking the top face is fine.
            d.handlePlace(0, 63, (int) Math.floor(z), 1, 0.5F, 1.0F, 0.5F, true, false, 2, nanos);
            assertEquals(1, sink.count("Place/Face"));
        } finally {
            dev.augur.world.BlockTable.install(previous);
        }
    }
}
