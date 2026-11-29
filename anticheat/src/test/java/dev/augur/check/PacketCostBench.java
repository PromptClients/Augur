package dev.augur.check;

import dev.augur.alert.AlertSink;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerData;
import dev.augur.data.TransactionTracker;
import dev.augur.sim.CollisionSpace;
import dev.augur.sim.PhysicsParams;
import dev.augur.sim.SimState;
import dev.augur.sim.Simulator;
import dev.augur.sim.TestSupport;
import dev.augur.sim.TickInput;
import dev.augur.world.BlockTable;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Per-packet processing cost (0.9.0 optimisation pass). Only runs with {@code -Daugur.bench=true}:
 * a walking, fighting client (pong, attack + swing, movement every tick) through the full check
 * set, timed per handler after a warm-up.
 */
class PacketCostBench {
    @Test
    void costPerPacketType() {
        Assumptions.assumeTrue(Boolean.getBoolean("augur.bench"));
        BlockTable previous = BlockTable.get();
        BlockTable.Builder b = BlockTable.builder(2, "test");
        b.air(0);
        b.solid(1, 0.6F);
        BlockTable.install(b.build());
        try {
            run();
        } finally {
            BlockTable.install(previous);
        }
    }

    private void run() {
        PlayerData d = new PlayerData(UUID.randomUUID(), "bench", null, AugurConfig.defaults(), AlertSink.NOOP);
        d.setTestEntityId(1);
        TestSupport.loadFloor(d.world, 1);
        SimState s = new SimState();
        TickInput in = new TickInput();
        Simulator sim = new Simulator();
        CollisionSpace cs = new CollisionSpace();
        s.x = 0.5;
        s.y = 64.0;
        s.z = 0.5;
        s.vy = -0.0784000015258789;
        s.onGround = true;
        in.forward = 1;
        long nanos = 1_000_000_000L;
        d.handleFlying(true, s.x, s.y, s.z, true, 0F, 0F, true, nanos);
        d.onEntitySpawn(7, "player");
        d.entities.spawnPlayer(7, 0.5, 64.0, 2.5);
        int ping = 0;
        long[] t = new long[4];
        long[] n = new long[4];
        int ticks = 200_000;
        for (int i = 0; i < ticks; i++) {
            boolean measure = i >= 20_000;
            int id = TransactionTracker.TAG | (++ping);
            d.onTransactionSent(id, nanos);
            long a = System.nanoTime();
            d.handlePong(id, nanos + 1);
            long bb = System.nanoTime();
            if (i % 3 == 0) {
                d.handleAttack(7, nanos);
            }
            long c = System.nanoTime();
            d.handleSwing(nanos);
            long e = System.nanoTime();
            nanos += 50_000_000L;
            cs.gather(d.world, BlockTable.get(), false, s.x - 3, s.y - 3, s.z - 3, s.x + 3, s.y + 5, s.z + 3,
                    s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 2, s.z + 1);
            in.yaw = s.z > 20.0 ? 180.0F : s.z < -20.0 ? 0.0F : in.yaw;
            sim.tick(s, in, PhysicsParams.DEFAULT, cs, Simulator.HEIGHT_STANDING);
            d.entities.get(7).setPosition(0.5, 64.0, s.z + (in.yaw == 0.0F ? 2.5 : -2.5));
            long f = System.nanoTime();
            d.handleFlying(true, s.x, s.y, s.z, true, in.yaw, 0F, s.onGround, nanos);
            long g = System.nanoTime();
            if (measure) {
                t[0] += bb - a;
                n[0]++;
                if (i % 3 == 0) {
                    t[1] += c - bb;
                    n[1]++;
                }
                t[2] += e - c;
                n[2]++;
                t[3] += g - f;
                n[3]++;
            }
        }
        String[] names = {"pong", "attack", "swing", "flying"};
        StringBuilder out = new StringBuilder("per-packet cost:");
        for (int k = 0; k < 4; k++) {
            out.append(String.format(Locale.ROOT, " %s %.2f us;", names[k], t[k] / 1000.0 / Math.max(1, n[k])));
        }
        System.out.println(out);
    }
}
