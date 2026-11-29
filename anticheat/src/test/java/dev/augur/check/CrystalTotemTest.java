package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.alert.AlertSink;
import dev.augur.config.AugurConfig;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.PlayerData;
import dev.augur.data.TransactionTracker;
import dev.augur.util.MathUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Crystal and totem automation (0.8.0): crystal hitbox and exact aim, exact cursors, AutoDoubleHand, Probe/Totem. */
class CrystalTotemTest {

    static final class Sink implements AlertSink {
        final List<String> violations = new ArrayList<>();
        final List<String> alerts = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            violations.add(check.name() + "/" + check.type());
            if (alert) {
                alerts.add(check.name() + "/" + check.type());
            }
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

        long alerts(String key) {
            return alerts.stream().filter(v -> v.equals(key)).count();
        }
    }

    private static final double PX = 0.5;
    private static final double PY = 64.0;
    private static final double PZ = 0.5;
    private static final int CRYSTAL = 9;
    private long nanos = 1_000_000_000L;
    private int pingId;

    private PlayerData player(Sink sink) {
        return player(sink, AugurConfig.defaults());
    }

    private PlayerData player(Sink sink, AugurConfig config) {
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, config, sink);
        d.setTestEntityId(1);
        return d;
    }

    /** One client tick standing still: ping and answer, actions, movement packet. */
    private void tick(PlayerData d, float yaw, float pitch, Runnable actions) {
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + 1);
        actions.run();
        nanos += 50_000_000L;
        d.handleFlying(true, PX, PY, PZ, true, yaw, pitch, true, nanos);
    }

    private void tick(PlayerData d, float yaw, float pitch) {
        tick(d, yaw, pitch, () -> { });
    }

    private void spawnCrystal(PlayerData d, double x, double y, double z) {
        d.onEntitySpawn(CRYSTAL, "end_crystal");
        d.entities.spawn(CRYSTAL, "end_crystal", false, 2.0, 2.0, x, y, z);
    }

    private static float[] rotationTo(double tx, double ty, double tz) {
        double dx = tx - PX;
        double dy = ty - (PY + 1.62);
        double dz = tz - PZ;
        float yaw = (float) MathUtil.yawTowards(dx, dz);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        return new float[] {yaw, pitch};
    }

    @Test
    void itemActionsWithBlockFieldsFlag() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        tick(d, 0F, 0F);
        d.handleDig(Actions.DIG_RELEASE_USE, 0, 0, 0, 0, 0);
        d.handleDig(Actions.DIG_SWAP_OFFHAND, 0, 0, 0, 0, 0);
        d.handleDig(Actions.DIG_DROP, 0, 0, 0, 0, 0);
        assertEquals(0, sink.count("BadPackets/Action"));
        d.handleDig(Actions.DIG_RELEASE_USE, 0, 0, 0, 1, 0);     // release marked with face UP
        d.handleDig(Actions.DIG_SWAP_OFFHAND, 0, 0, 0, 0, 7);    // swap with a sequence
        d.handleDig(Actions.DIG_DROP_ALL, 3, 64, 2, 0, 0);       // drop with a block position
        assertEquals(3, sink.count("BadPackets/Action"));
        // block actions carry real positions, faces and sequences
        d.handleDig(Actions.DIG_START, 3, 63, 2, 1, 4);
        assertEquals(3, sink.count("BadPackets/Action"));
    }

    @Test
    void crystalAttackWithoutAimFlagsHitbox() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        for (int i = 0; i < 4; i++) {
            tick(d, 0F, 0F);
        }
        spawnCrystal(d, 1.7, 64.0, 3.2);
        float[] r = rotationTo(1.7, 65.0, 3.2);
        // looking at it: fine
        for (int i = 0; i < 3; i++) {
            float yaw = r[0] + 0.4F;
            tick(d, yaw, r[1], () -> {
                d.handleAttack(CRYSTAL, nanos);
                d.handleSwing(nanos);
            });
            tick(d, yaw, r[1]);
        }
        assertEquals(0, sink.count("Hitbox/Aim"));
        // a crystal aura that does not rotate: the camera looks away
        for (int i = 0; i < 3; i++) {
            tick(d, r[0] + 150F, 0F, () -> {
                d.handleAttack(CRYSTAL, nanos);
                d.handleSwing(nanos);
            });
            tick(d, r[0] + 150F, 0F);
        }
        assertEquals(3, sink.count("Hitbox/Aim"));
    }

    @Test
    void exactAimAtCrystalPointsFlags() {
        Sink aura = new Sink();
        PlayerData d = player(aura);
        for (int i = 0; i < 4; i++) {
            tick(d, 0F, 0F);
        }
        spawnCrystal(d, 1.7, 64.0, 3.2);
        float[] feet = rotationTo(1.7, 64.0, 3.2);     // Meteor: yaw to the crystal, pitch to its feet
        for (int i = 0; i < 3; i++) {
            tick(d, feet[0], feet[1], () -> {
                d.handleAttack(CRYSTAL, nanos);
                d.handleSwing(nanos);
            });
            tick(d, feet[0], feet[1]);
        }
        assertEquals(1, aura.count("AutoCrystal/Exact"));
        assertEquals(1, aura.alerts("AutoCrystal/Exact"));

        // a hand: the crosshair lands somewhere on the box, never exactly on a point
        Sink human = new Sink();
        PlayerData h = player(human);
        for (int i = 0; i < 4; i++) {
            tick(h, 0F, 0F);
        }
        spawnCrystal(h, 1.7, 64.0, 3.2);
        float[] centre = rotationTo(1.7, 65.0, 3.2);
        Random rnd = new Random(3);
        for (int i = 0; i < 40; i++) {
            float yaw = centre[0] + (float) (rnd.nextGaussian() * 4.0);
            float pitch = centre[1] + (float) (rnd.nextGaussian() * 4.0);
            tick(h, yaw, pitch, () -> {
                h.handleAttack(CRYSTAL, nanos);
                h.handleSwing(nanos);
            });
            tick(h, yaw, pitch);
        }
        assertEquals(0, human.count("AutoCrystal/Exact"));
    }

    @Test
    void faceCentreCursorFlagsPlaceExact() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        tick(d, 20F, 50F);
        for (int i = 0; i < 3; i++) {
            d.handlePlace(1, 63, 2, 1, 0.5F, 1.0F, 0.5F, true, false, i + 1, nanos);
            tick(d, 20F, 50F);
        }
        assertEquals(3, sink.count("Place/Exact"));
        assertEquals(1, sink.alerts("Place/Exact"));

        Sink human = new Sink();
        PlayerData h = player(human);
        tick(h, 20F, 50F);
        Random rnd = new Random(5);
        for (int i = 0; i < 200; i++) {
            h.handlePlace(1, 63, 2, 1, rnd.nextFloat(), 1.0F, rnd.nextFloat(), true, false, i + 1, nanos);
            tick(h, 20F, 50F);
        }
        assertEquals(0, human.count("Place/Exact"));

        // looking straight down from exactly above the centre (after a teleport): explained
        Sink down = new Sink();
        PlayerData v = player(down);
        tick(v, 0F, 90F);
        for (int i = 0; i < 4; i++) {
            v.handlePlace(0, 63, 0, 1, 0.5F, 1.0F, 0.5F, true, false, i + 1, nanos);
            tick(v, 0F, 90F);
        }
        assertEquals(0, down.count("Place/Exact"));
    }

    @Test
    void instantHotbarTotemAfterPopFlags() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.setTotemState(1 << 3, false, 1, true);
        tick(d, 0F, 0F);
        d.handleHeldSlot(0);
        tick(d, 0F, 0F);
        for (int pop = 0; pop < 4; pop++) {
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            d.onTotemPop();
            d.handlePong(id, nanos + 1);
            d.handleHeldSlot(3);                   // AutoDoubleHand: the hotbar totem at once
            tick(d, 0F, 0F);
            d.handleHeldSlot(0);                   // back to the weapon
            for (int i = 0; i < 5; i++) {
                tick(d, 0F, 0F);
            }
        }
        assertEquals(1, sink.count("AutoTotem/Reaction"));

        Sink human = new Sink();
        PlayerData h = player(human);
        h.setTotemState(1 << 3, false, 1, true);
        tick(h, 0F, 0F);
        h.handleHeldSlot(0);
        tick(h, 0F, 0F);
        int id2 = TransactionTracker.TAG | (++pingId);
        h.onTransactionSent(id2, nanos);
        h.onTotemPop();
        h.handlePong(id2, nanos + 1);
        for (int i = 0; i < 5; i++) {
            tick(h, 0F, 0F);
        }
        h.handleHeldSlot(3);
        h.handleHeldSlot(5);                       // not a totem slot
        assertEquals(0, human.count("AutoTotem/Reaction"));
    }

    private static AugurConfig totemProbeConfig(int seed) {
        return new AugurConfig(false, false, "augur.alerts", "alerts.jsonl", false, "telemetry.jsonl", Map.of(
                "probe-totem", new CheckConfig("probe-totem", Map.of("seed", seed, "mode", "always",
                        "spacing-min-ticks", 10, "spacing-max-ticks", 14))));
    }

    /**
     * Plays {@code serverTicks} with the totem probe running. {@code responder} decides, per round,
     * whether the client moves a totem into the offhand right after answering the round's ping.
     */
    private int[] playProbe(PlayerData d, int serverTicks, java.util.function.IntPredicate responder) {
        int rounds = 0;
        int stimuli = 0;
        for (int t = 0; t < serverTicks; t++) {
            d.setTotemState(0, true, 2, true);
            boolean resync = d.tickTotemProbe(t, true);
            if (resync) {
                assertFalse(d.totemProbe.cancelInventoryActions());
            }
            int[] round = null;
            if (!d.testTotemRounds.isEmpty()) {
                round = d.testTotemRounds.remove(0);
                rounds++;
                stimuli += round[1];
                d.onTransactionSent(round[0], nanos);
                if (round[1] == 1) {
                    assertTrue(d.totemProbe.cancelInventoryActions());
                }
            }
            final int[] r = round;
            tick(d, 0F, 0F, () -> {
                if (r != null) {
                    d.handlePong(r[0], nanos + 2);
                    if (responder.test(r[1])) {
                        d.handleClick(0, 45, 0, 0, true, 2, nanos + 3);
                    }
                }
            });
        }
        return new int[] {rounds, stimuli};
    }

    @Test
    void autoTotemAnsweringTheFakeEmptyOffhandIsCaught() {
        Sink sink = new Sink();
        PlayerData d = player(sink, totemProbeConfig(12345));
        tick(d, 0F, 0F);
        int[] n = playProbe(d, 3000, coin -> coin == 1);
        assertTrue(n[1] >= 15, "rounds " + n[0] + " stimuli " + n[1] + " aborted " + d.totemProbe.aborted());
        assertTrue(sink.alerts("Probe/Totem") >= 1, "rounds " + n[0] + " stimuli " + n[1]);
    }

    @Test
    void knockedBackAttackerPicksFromTheInterpolatedEye() {
        // A crystal explosion pushes the attacker 1.2 blocks back in one tick; vanilla picks from
        // an eye between the last two tick positions, so a hit 2.8 blocks from the earlier one is
        // legitimate although the latest position is 4 blocks away.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        for (int i = 0; i < 4; i++) {
            tick(d, 0F, 0F);
        }
        d.onEntitySpawn(7, "player");
        d.entities.spawnPlayer(7, 0.5, 64.0, 3.6);
        for (int i = 0; i < 3; i++) {
            tick(d, 0F, 0F);
        }
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + 1);
        nanos += 50_000_000L;
        d.handleFlying(true, PX, PY, PZ - 1.2, true, 0F, 0F, true, nanos);   // knocked back
        int id2 = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id2, nanos);
        d.handlePong(id2, nanos + 1);
        d.handleAttack(7, nanos);
        d.handleSwing(nanos);
        nanos += 50_000_000L;
        d.handleFlying(true, PX, PY, PZ - 1.4, true, 0F, 0F, true, nanos);
        assertEquals(0, sink.count("Reach/A"));
    }

    @Test
    void stillPlayerRefillingSlowlyIsNotFast() {
        // Real vanilla clients, round 8: a player standing still with the inventory open sends no
        // movement packets, so a refill 600-1000 ms after the pop spanned 0-2 movement packets.
        // It answers the server's ping every tick, so the ping count shows the real delay.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        tick(d, 0F, 0F);
        for (int pop = 0; pop < 8; pop++) {
            int id = TransactionTracker.TAG | (++pingId);
            d.onTransactionSent(id, nanos);
            d.onTotemPop();
            d.handlePong(id, nanos + 1);
            for (int i = 0; i < 14; i++) {              // 14 server ticks, no movement packet
                int p = TransactionTracker.TAG | (++pingId);
                d.onTransactionSent(p, nanos);
                d.handlePong(p, nanos + 1);
                nanos += 50_000_000L;
            }
            d.handleClick(0, 45, 40, 2, true, 2, nanos);
            for (int i = 0; i < 5; i++) {
                tick(d, 0F, 0F);
            }
        }
        assertEquals(0, sink.count("AutoTotem/Reaction"));
    }

    @Test
    void slotSwapThenHandSwapCountsAsResponse() {
        // ThunderHack's default AutoTotem: swap the totem into the held hotbar slot (window click),
        // then swap hands (PLAYER_ACTION) in the same tick. The server's totem sample is a tick old.
        Sink sink = new Sink();
        PlayerData d = player(sink, totemProbeConfig(777));
        tick(d, 0F, 0F);
        d.handleHeldSlot(2);
        int[] n = new int[2];
        for (int t = 0; t < 3000; t++) {
            d.setTotemState(0, true, 2, true);          // no totem in the hotbar at the sample
            d.tickTotemProbe(t, true);
            int[] round = d.testTotemRounds.isEmpty() ? null : d.testTotemRounds.remove(0);
            if (round != null) {
                n[0]++;
                n[1] += round[1];
                d.onTransactionSent(round[0], nanos);
            }
            tick(d, 0F, 0F, () -> {
                if (round != null) {
                    d.handlePong(round[0], nanos + 2);
                    if (round[1] == 1) {
                        d.claimMainHandTotem();                   // click: totem -> held slot (36 + 2)
                        d.handleClick(0, 20, 2, 2, false, 2, nanos + 3);
                        d.handleDig(Actions.DIG_SWAP_OFFHAND, 0, 0, 0, 0, 0);
                    }
                }
            });
        }
        assertTrue(sink.alerts("Probe/Totem") >= 1, "rounds " + n[0] + " stimuli " + n[1]);
        assertEquals(0, sink.count("BadPackets/Action"));
    }

    @Test
    void humansRefillingAtRandomAreNeverCaught() {
        for (int seed = 1; seed <= 20; seed++) {
            Sink sink = new Sink();
            PlayerData d = player(sink, totemProbeConfig(seed));
            tick(d, 0F, 0F);
            Random rnd = new Random(seed * 31L);
            // refills in a fifth of all rounds, whatever the coin (a busy hand in a long fight)
            playProbe(d, 3000, coin -> rnd.nextDouble() < 0.2);
            assertEquals(0, sink.count("Probe/Totem"), "seed " + seed);
        }
    }
}
