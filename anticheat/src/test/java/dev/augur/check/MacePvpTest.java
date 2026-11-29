package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.alert.AlertSink;
import dev.augur.config.AugurConfig;
import dev.augur.data.Actions;
import dev.augur.data.PlayerData;
import dev.augur.data.TransactionTracker;
import dev.augur.guard.Guard;
import dev.augur.sim.CollisionSpace;
import dev.augur.sim.PhysicsParams;
import dev.augur.sim.SimState;
import dev.augur.sim.Simulator;
import dev.augur.sim.TestSupport;
import dev.augur.sim.TickInput;
import dev.augur.world.BlockTable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Round 9 (0.9.0): mace PvP automation and the guards. ActionOrder rules come from the decompiled
 * 1.21.1 {@code MinecraftClient.handleInputEvents}; every cheat order is paired with the vanilla
 * order it imitates.
 */
class MacePvpTest {

    static final class Sink implements AlertSink {
        final List<String> violations = new ArrayList<>();
        final List<String> details = new ArrayList<>();
        final List<String> guards = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            violations.add(check.name() + "/" + check.type());
            details.add(check.name() + "/" + check.type() + " " + detailsJson);
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
        }

        @Override
        public boolean telemetryEnabled() {
            return false;
        }

        @Override
        public void guard(PlayerData data, String guard, String detailsJson) {
            guards.add(guard);
        }

        long count(String key) {
            return violations.stream().filter(v -> v.equals(key)).count();
        }

        List<String> orders() {
            List<String> out = new ArrayList<>();
            for (String d : details) {
                if (d.startsWith("ActionOrder/Tick")) {
                    int i = d.indexOf("\"order\":\"");
                    out.add(d.substring(i + 9, d.indexOf('"', i + 9)));
                }
            }
            return out;
        }
    }

    private static final int TARGET = 7;
    private BlockTable previous;
    private long nanos = 1_000_000_000L;
    private int pingId;

    private final SimState s = new SimState();
    private final TickInput in = new TickInput();
    private final Simulator sim = new Simulator();
    private final CollisionSpace cs = new CollisionSpace();

    @BeforeEach
    void installTable() {
        previous = BlockTable.get();
        BlockTable.Builder b = BlockTable.builder(2, "test");
        b.air(0);
        b.solid(1, 0.6F);
        BlockTable.install(b.build());
    }

    @AfterEach
    void restoreTable() {
        BlockTable.install(previous);
    }

    private PlayerData player(Sink sink) {
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, AugurConfig.defaults(), sink);
        d.setTestEntityId(1);
        TestSupport.loadFloor(d.world, 1);
        s.x = 0.5;
        s.y = 64.0;
        s.z = 0.5;
        s.vx = 0.0;
        s.vy = -0.0784000015258789;
        s.vz = 0.0;
        s.onGround = true;
        in.forward = 1;
        in.yaw = 0.0F;
        d.handleFlying(true, s.x, s.y, s.z, true, 0F, 0F, true, nanos);
        return d;
    }

    /** Ping answer, the tick's actions, then one vanilla physics tick and its movement packet. */
    private void tick(PlayerData d, Runnable actions) {
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + 1);
        actions.run();
        nanos += 50_000_000L;
        cs.gather(d.world, BlockTable.get(), false, s.x - 3, s.y - 3, s.z - 3, s.x + 3, s.y + 5, s.z + 3,
                s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 2, s.z + 1);
        if (s.z > 20.0) {
            in.yaw = 180.0F;
        } else if (s.z < -20.0) {
            in.yaw = 0.0F;
        }
        sim.tick(s, in, PhysicsParams.DEFAULT, cs, Simulator.HEIGHT_STANDING);
        d.handleFlying(true, s.x, s.y, s.z, true, in.yaw, 0F, s.onGround, nanos);
    }

    private void walk(PlayerData d, int ticks) {
        for (int i = 0; i < ticks; i++) {
            tick(d, () -> { });
        }
    }

    /** A walking player (so ActionOrder can prove single ticks) with an opponent well to the side. */
    private PlayerData fighter(Sink sink) {
        PlayerData d = player(sink);
        walk(d, 10);
        d.onEntitySpawn(TARGET, "player");
        d.entities.spawnPlayer(TARGET, 4.5, 64.0, s.z + 2.0);
        walk(d, 3);
        return d;
    }

    /** A player standing still next to an opponent 2 blocks ahead (guards). */
    private PlayerData stillFighter(Sink sink) {
        PlayerData d = player(sink);
        in.forward = 0;
        walk(d, 10);
        d.onEntitySpawn(TARGET, "player");
        d.entities.spawnPlayer(TARGET, 0.5, 64.0, s.z + 2.0);
        walk(d, 4);
        return d;
    }

    private void attack(PlayerData d) {
        d.handleAttack(TARGET, nanos);
        d.handleSwing(nanos);
    }

    private void repeat(PlayerData d, int times, Runnable actions) {
        for (int i = 0; i < times; i++) {
            tick(d, actions);
            walk(d, 2);
        }
    }

    // ---- ActionOrder: cheat orders -----------------------------------------------------------

    @Test
    void instantStunSlamFlags() {
        Sink sink = new Sink();
        PlayerData d = fighter(sink);
        // BetterMaceSwap / stun-slam mods: axe hit, swap to the mace, mace hit, in one tick.
        repeat(d, 3, () -> {
            d.handleHeldSlot(1);
            attack(d);
            d.handleHeldSlot(2);
            attack(d);
        });
        assertTrue(sink.count("ActionOrder/Tick") >= 3, sink.details.toString());
        assertTrue(sink.orders().contains("attack-slot-attack"), sink.orders().toString());
    }

    @Test
    void silentSwapBackFlags() {
        Sink sink = new Sink();
        PlayerData d = fighter(sink);
        // Breach swap with the swap back in the same tick (swap, hit, swap back).
        repeat(d, 3, () -> {
            d.handleHeldSlot(3);
            attack(d);
            d.handleHeldSlot(0);
        });
        assertTrue(sink.orders().contains("attack-then-slot"), sink.orders().toString());
        assertTrue(sink.count("ActionOrder/Tick") >= 3);
    }

    @Test
    void instantPearlCatchFlags() {
        Sink sink = new Sink();
        PlayerData d = fighter(sink);
        // Pearl, swap to the wind charge, wind charge, in one tick.
        repeat(d, 3, () -> {
            d.handleHeldSlot(5);
            d.handleUseItem(true, 1, 0F, -90F);
            d.handleSwing(nanos);
            d.handleHeldSlot(6);
            d.handleUseItem(true, 2, 0F, -90F);
            d.handleSwing(nanos);
        });
        assertTrue(sink.orders().contains("use-slot-use"), sink.orders().toString());
    }

    @Test
    void breakAndPlaceInOneTickFlags() {
        Sink sink = new Sink();
        PlayerData d = fighter(sink);
        // Crystal aura: break the crystal and place the next one in the same tick.
        repeat(d, 3, () -> {
            attack(d);
            d.handlePlace(6, 63, 1, 1, 0.5F, 1.0F, 0.5F, true, false, 3, nanos);
            d.handleSwing(nanos);
        });
        assertTrue(sink.orders().contains("entity-and-block"), sink.orders().toString());
        // Placing first and breaking after is the other impossible order.
        Sink sink2 = new Sink();
        PlayerData e = fighter(sink2);
        repeat(e, 3, () -> {
            e.handlePlace(6, 63, 1, 1, 0.5F, 1.0F, 0.5F, true, false, 3, nanos);
            e.handleSwing(nanos);
            attack(e);
        });
        assertTrue(sink2.orders().contains("use-then-attack"), sink2.orders().toString());
    }

    @Test
    void lateOffhandSwapAndReleaseOrdersFlag() {
        Sink sink = new Sink();
        PlayerData d = fighter(sink);
        repeat(d, 2, () -> {
            attack(d);
            d.handleDig(Actions.DIG_SWAP_OFFHAND, 0, 0, 0, 0, 0);
        });
        assertTrue(sink.orders().contains("action-then-swap"), sink.orders().toString());
        Sink sink2 = new Sink();
        PlayerData e = fighter(sink2);
        repeat(e, 2, () -> {
            e.handleDig(Actions.DIG_RELEASE_USE, 0, 0, 0, 0, 0);
            e.handleUseItem(false, 4, 0F, 0F);
        });
        assertTrue(sink2.orders().contains("release-and-use"), sink2.orders().toString());
    }

    // ---- ActionOrder: vanilla orders ---------------------------------------------------------

    @Test
    void vanillaTickOrdersPass() {
        Sink sink = new Sink();
        PlayerData d = fighter(sink);
        // Hotbar key + click in one tick (manual attribute swap): slot first, then the hit.
        repeat(d, 2, () -> {
            d.handleHeldSlot(3);
            attack(d);
        });
        // Scroll synced by interactionManager.tick, then a hotbar key: two slots, then the hit.
        repeat(d, 2, () -> {
            d.handleHeldSlot(1);
            d.handleHeldSlot(2);
            attack(d);
        });
        // Offhand swap and drop come first, then the attack and the use click.
        repeat(d, 2, () -> {
            d.handleHeldSlot(4);
            d.handleDig(Actions.DIG_SWAP_OFFHAND, 0, 0, 0, 0, 0);
            d.handleDig(Actions.DIG_DROP, 0, 0, 0, 0, 0);
            d.handleSwing(nanos);
            attack(d);
            d.handleUseItem(true, 5, 0F, 0F);
        });
        // Attack, pick-block changes the slot, then the held use key (no use click this tick).
        repeat(d, 2, () -> {
            attack(d);
            d.handleHeldSlot(6);
            d.handleUseItem(true, 6, 0F, 0F);
        });
        // Two use clicks in one tick, main hand and offhand, no slot in between.
        repeat(d, 2, () -> {
            d.handleUseItem(true, 7, 0F, 0F);
            d.handleUseItem(false, 8, 0F, 0F);
        });
        // attackBlock does not sync the slot; the dig-progress call that follows does, then swings.
        repeat(d, 2, () -> {
            d.handleDig(Actions.DIG_START, 0, 63, 3, 1, 9);
            d.handleSwing(nanos);
            d.handleHeldSlot(7);
            d.handleSwing(nanos);
        });
        // Attack then abort (cancelBlockBreaking after an entity hit).
        repeat(d, 2, () -> {
            attack(d);
            d.handleDig(Actions.DIG_CANCEL, 0, 63, 3, 0, 0);
        });
        assertEquals(0, sink.count("ActionOrder/Tick"), sink.details.toString());
    }

    @Test
    void segmentsThatMayHoldTwoTicksAreNotJudged() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.onEntitySpawn(TARGET, "player");
        d.entities.spawnPlayer(TARGET, 0.5, 64.0, 2.5);
        in.forward = 0;
        // Standing still: vanilla sends no movement packet for an idle tick, so a placement and an
        // attack between two packets may belong to two ticks.
        for (int i = 0; i < 20; i++) {
            tick(d, () -> { });
        }
        for (int i = 0; i < 4; i++) {
            tick(d, () -> {
                d.handlePlace(0, 63, 2, 1, 0.5F, 1.0F, 0.5F, true, false, 3, nanos);
                d.handleSwing(nanos);
                attack(d);
            });
        }
        assertEquals(0, sink.count("ActionOrder/Tick"), sink.details.toString());
    }

    // ---- Guards ------------------------------------------------------------------------------

    @Test
    void guardRefusesAttacksOnUnknownEntities() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        d.onJoinGame();
        walk(d, 6);
        d.guard.clear();
        d.handleAttack(500, nanos);   // ID prediction: never sent to this client
        assertEquals(Guard.ENTITY, d.guard.take());
        d.handleSwing(nanos);
        assertEquals(-1, d.guard.take());
    }

    @Test
    void guardRefusesHitsNoRayCouldMake() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        in.forward = 0;
        walk(d, 10);
        d.onEntitySpawn(TARGET, "player");
        d.entities.spawnPlayer(TARGET, 0.5, 64.0, s.z + 4.6);
        walk(d, 4);
        d.guard.clear();
        d.handleAttack(TARGET, nanos);
        assertEquals(Guard.REACH, d.guard.take());
        // In reach (2.5 blocks): no verdict.
        d.entities.get(TARGET).setPosition(0.5, 64.0, s.z + 2.5);
        walk(d, 4);
        d.handleAttack(TARGET, nanos);
        assertEquals(-1, d.guard.take());
    }

    @Test
    void guardRefusesSmashesFromSpoofedFallHeight() {
        Sink sink = new Sink();
        PlayerData d = stillFighter(sink);
        d.guard.clear();
        // Wurst MaceDMG: four unchanged positions, sqrt(500) up, back down, then the hit.
        for (int i = 0; i < 4; i++) {
            nanos += 1_000_000L;
            d.handleFlying(true, s.x, s.y, s.z, false, 0F, 0F, false, nanos);
        }
        d.handleFlying(true, s.x, s.y + Math.sqrt(500), s.z, false, 0F, 0F, false, nanos);
        d.handleFlying(true, s.x, s.y, s.z, false, 0F, 0F, false, nanos);
        d.handleAttack(TARGET, nanos);
        assertEquals(Guard.MOVE, d.guard.take());
        assertTrue(sink.count("Simulation/Offset") >= 1);
    }

    @Test
    void smallDesyncBeforeAHitIsNotRefusedButASmashSpoofIs() {
        Sink sink = new Sink();
        PlayerData d = stillFighter(sink);
        // A 0.4-block unexplained move (the largest legit one in the 0.9.0 gate), then a hit.
        nanos += 50_000_000L;
        d.handleFlying(true, s.x + 0.4, s.y, s.z, false, 0F, 0F, true, nanos);
        d.guard.clear();
        d.handleAttack(TARGET, nanos);
        assertEquals(-1, d.guard.take(), sink.details.toString());
        walk(d, 6);
        // Meteor Criticals' smash option: 1.501 up and back right before the hit.
        nanos += 1_000_000L;
        d.handleFlying(true, s.x, s.y + 1.501, s.z, false, 0F, 0F, false, nanos);
        d.handleFlying(true, s.x, s.y, s.z, false, 0F, 0F, false, nanos);
        d.handleAttack(TARGET, nanos);
        assertEquals(Guard.MOVE, d.guard.take());
    }

    @Test
    void legitHitsGetNoVerdict() {
        Sink sink = new Sink();
        PlayerData d = stillFighter(sink);
        d.guard.clear();
        for (int i = 0; i < 20; i++) {
            tick(d, () -> {
                attack(d);
                assertEquals(-1, d.guard.take());
            });
        }
        assertEquals(0, sink.guards.size());
    }

    @Test
    void punchingAWindChargeIsNotReach() {
        // Real vanilla client, round 9: the client moves wind charges itself (dead reckoning), so
        // the one it punched was 3.26 blocks from Augur's interpolated view of it.
        Sink sink = new Sink();
        PlayerData d = player(sink);
        in.forward = 0;
        walk(d, 10);
        d.onEntitySpawn(40, "wind_charge");
        d.entities.spawn(40, "wind_charge", false, 0.3125, 0.3125, 0.5, 65.0, s.z + 3.6);
        walk(d, 4);
        d.guard.clear();
        for (int i = 0; i < 4; i++) {
            tick(d, () -> {
                d.handleAttack(40, nanos);
                d.handleSwing(nanos);
                assertEquals(-1, d.guard.take());
            });
            walk(d, 3);
        }
        assertEquals(0, sink.count("Reach/A"), sink.details.toString());
        assertEquals(0, sink.count("Hitbox/Aim"), sink.details.toString());
    }

    @Test
    void guardRefusesInteractionsBeyondReach() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        in.forward = 0;
        walk(d, 10);
        d.onEntitySpawn(TARGET, "player");
        d.entities.spawnPlayer(TARGET, 0.5, 64.0, s.z + 5.5);
        walk(d, 4);
        d.guard.clear();
        d.handleInteract(TARGET);
        assertEquals(Guard.REACH, d.guard.take());
        d.entities.get(TARGET).setPosition(0.5, 64.0, s.z + 2.0);
        walk(d, 4);
        d.handleInteract(TARGET);
        assertEquals(-1, d.guard.take());
    }

    @Test
    void clickCapCountsAttacksPerSecond() {
        Guard g = new Guard(dev.augur.config.CheckConfig.defaults("guard"));
        long t = 0L;
        int over = 0;
        for (int i = 0; i < 60; i++) {
            t += 20_000_000L;   // 50 attacks per second
            if (g.overClickCap(t)) {
                over++;
            }
        }
        assertTrue(over >= 25, "over " + over);
        Guard h = new Guard(dev.augur.config.CheckConfig.defaults("guard"));
        t = 0L;
        for (int i = 0; i < 200; i++) {
            t += 50_000_000L;   // 20 per second: never refused
            assertTrue(!h.overClickCap(t));
        }
    }

    @Test
    void guardRefusesEarlyBreaksAtTheStop() {
        Sink sink = new Sink();
        PlayerData d = player(sink);
        in.forward = 0;
        walk(d, 6);
        d.guard.clear();
        // Stone-like block needing 10 ticks (0.1 progress per tick), finished after 5 swings.
        tick(d, () -> {
            d.handleDig(Actions.DIG_START, 0, 63, 2, 1, 1);
            d.handleSwing(nanos);
            d.handleSwing(nanos);
        });
        d.postBreakSpeed(0, 63, 2, 0.1F, true);
        for (int i = 0; i < 3; i++) {
            tick(d, () -> d.handleSwing(nanos));
        }
        d.guard.clear();
        d.handleDig(Actions.DIG_FINISH, 0, 63, 2, 1, 2);
        assertEquals(Guard.BREAK, d.guard.take());
        assertTrue(sink.count("FastBreak/Ticks") >= 1, sink.details.toString());
    }
}
