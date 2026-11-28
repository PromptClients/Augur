package dev.augur.check;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * False positives found by running a real vanilla 1.21.1 client (headless, test-harness
 * real_clients.py) against Augur, reproduced with the vanilla-exact simulator standing in for the
 * client. Each case follows the client trace that exposed it.
 */
class RealClientRegressionTest {

    static final class Sink implements AlertSink {
        final List<String> violations = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            violations.add(check.name() + "/" + check.type() + " " + detailsJson);
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
        }

        @Override
        public boolean telemetryEnabled() {
            return false;
        }
    }

    private BlockTable previous;
    private long nanos = 1_000_000_000L;
    private int pingId;
    private final SimState s = new SimState();
    private final TickInput in = new TickInput();
    private final Simulator sim = new Simulator();
    private final CollisionSpace cs = new CollisionSpace();
    private float yaw;
    private float lastSentYaw = Float.NaN;

    @BeforeEach
    void installTable() {
        previous = BlockTable.get();
        BlockTable.install(TestSupport.table());
    }

    @AfterEach
    void restoreTable() {
        BlockTable.install(previous);
    }

    private PlayerData player(Sink sink, double x, double y, double z) {
        PlayerData d = new PlayerData(UUID.randomUUID(), "t", null, AugurConfig.defaults(), sink);
        d.setTestEntityId(1);
        TestSupport.loadFloor(d.world, TestSupport.STONE);
        s.x = x;
        s.y = y;
        s.z = z;
        s.vx = 0.0;
        s.vy = y == 64.0 ? -0.0784000015258789 : 0.0;
        s.vz = 0.0;
        s.onGround = y == 64.0;
        d.handleFlying(true, s.x, s.y, s.z, true, yaw, 0F, s.onGround, nanos);
        lastSentYaw = yaw;
        return d;
    }

    /** One client tick: vanilla physics, then sendPosition (rotation only when it changed). */
    private void tick(PlayerData d) {
        int id = TransactionTracker.TAG | (++pingId);
        d.onTransactionSent(id, nanos);
        d.handlePong(id, nanos + 1);
        nanos += 50_000_000L;
        cs.gather(d.world, BlockTable.get(), false, s.x - 3, s.y - 3, s.z - 3, s.x + 3, s.y + 5, s.z + 3,
                s.x - 1, s.y - 1, s.z - 1, s.x + 1, s.y + 2, s.z + 1);
        in.yaw = yaw;
        sim.tick(s, in, PhysicsParams.DEFAULT, cs, Simulator.HEIGHT_STANDING);
        boolean look = yaw != lastSentYaw;
        d.handleFlying(true, s.x, s.y, s.z, look, yaw, 0F, s.onGround, nanos);
        if (look) {
            lastSentYaw = yaw;
        }
    }

    @Test
    void teleportWhileSprintingAndTurning() {
        // Trace: the player turned after its last movement packet, the server teleported it
        // (rotation kept), the client answered with its new yaw, then its next packet repeated that
        // yaw (sendPosition compares with the last regular packet). The teleport zeroes velocity but
        // not onGround, so the first tick still accelerates on the ground and then leaves the
        // player airborne for a tick.
        Sink sink = new Sink();
        yaw = -45F;
        PlayerData d = player(sink, 0.5, 64.0, 0.5);
        in.forward = 1;
        in.strafe = -1;
        in.sprint = true;
        in.sprintModifier = true;
        d.handleSprint(true); // sendPosition's sprint command precedes the first sprinting tick
        for (int i = 0; i < 20; i++) {
            yaw += 0.3F;
            tick(d);
        }
        for (int round = 0; round < 4; round++) {
            yaw -= 5.85F; // the mouse moves after the last packet
            d.onServerTeleport();
            d.handleTeleportConfirm();
            s.x = -1.5 - round;
            s.z = 0.5;
            s.vx = 0.0;
            s.vy = 0.0;
            s.vz = 0.0;
            nanos += 5_000_000L;
            d.handleFlying(true, s.x, s.y, s.z, true, yaw, 0F, false, nanos);
            for (int i = 0; i < 30; i++) {
                if (i > 0) {
                    yaw += 0.4F;
                }
                tick(d);
            }
        }
        assertEquals(List.of(), sink.violations);
    }

    @Test
    void relativeTeleportKeepsVelocity() {
        // Trace: Paper sends a console "tp ~ ~ ~" as a fully relative teleport. Vanilla keeps the
        // velocity on relative axes, so the sprinting player keeps its momentum.
        Sink sink = new Sink();
        yaw = 30F;
        PlayerData d = player(sink, 0.5, 64.0, 0.5);
        in.forward = 1;
        in.sprint = true;
        in.sprintModifier = true;
        d.handleSprint(true);
        for (int i = 0; i < 15; i++) {
            tick(d);
        }
        for (int round = 0; round < 3; round++) {
            d.onServerTeleport(true, true, true);
            d.handleTeleportConfirm();
            s.x += 3.0;
            s.z -= 2.0;
            nanos += 5_000_000L;
            d.handleFlying(true, s.x, s.y, s.z, true, yaw, 0F, false, nanos);
            for (int i = 0; i < 20; i++) {
                tick(d);
            }
        }
        assertEquals(List.of(), sink.violations);
    }

    @Test
    void fallingIntoLadderWithJumpHeld() {
        // Trace: airborne, holding forward and jump, the player moved into a ladder cell. Jump made
        // no difference to that tick's movement, but travel then set the 0.2 climb.
        Sink sink = new Sink();
        yaw = -90F; // facing +x
        PlayerData d = player(sink, 0.5, 65.6, 0.4);
        for (int y = 64; y <= 68; y++) {
            TestSupport.place(d.world, 2, y, 0, TestSupport.LADDER);
        }
        in.forward = 1;
        in.jump = true;
        s.vx = 0.25;
        for (int i = 0; i < 40; i++) {
            tick(d);
        }
        assertEquals(List.of(), sink.violations);
    }
}
