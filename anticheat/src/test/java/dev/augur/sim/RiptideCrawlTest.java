package dev.augur.sim;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.augur.util.Mth;
import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import org.junit.jupiter.api.Test;

/**
 * Riptide and crawling (0.10.0): both used to be exempt (every riptide tick, every tick where even a
 * crouch does not fit). A scripted client applying vanilla's rules must be explained; trident fly
 * (a boost the client was not allowed, speed on top of a boost) and movement cheats in a forced crawl
 * (GSit's /crawl puts a client-side barrier over the head) must not.
 */
class RiptideCrawlTest {
    private static final double THRESHOLD = 0.003;
    private final BlockTable table = TestWorlds.table();

    private final class Client {
        final SimState s = new SimState();
        final Simulator sim = new Simulator();
        final CollisionSpace cs = new CollisionSpace();
        final ClientWorld world;
        final TickInput in = new TickInput();
        final PredictionEngine engine = new PredictionEngine(THRESHOLD);
        final PredictionContext ctx = new PredictionContext();
        float pitch;
        boolean sprintPrev;

        Client(ClientWorld world, double x, double y, double z) {
            this.world = world;
            s.x = x;
            s.y = y;
            s.z = z;
            s.vy = -0.0784000015258789;
            s.onGround = true;
            ctx.world = world;
            ctx.table = table;
            ctx.versions[0] = PhysicsParams.DEFAULT;
            ctx.versionCount = 1;
            send(0.0F, false, false);
        }

        void gather() {
            cs.gather(world, table, false, s.x - 6, s.y - 6, s.z - 6, s.x + 6, s.y + 8, s.z + 6,
                    s.x - 4, s.y - 4, s.z - 4, s.x + 4, s.y + 6, s.z + 4);
        }

        boolean crouchFits() {
            double hw = Simulator.HALF_WIDTH;
            return cs.noCollision(s.x - hw + 1e-7, s.y + 1e-7, s.z - hw + 1e-7,
                    s.x + hw - 1e-7, s.y + Simulator.HEIGHT_CROUCHING - 1e-7, s.z + hw - 1e-7);
        }

        /** One vanilla tick; a riptide release (strength > 0) happens in handleKeybinds first. */
        void step(float riptide, double extraX) {
            gather();
            boolean crawl = !crouchFits();
            in.swimPose = crawl;
            in.sneakSlow = false;
            in.pitch = pitch;
            in.sprintModifier = in.sprint;
            double h = crawl ? Simulator.HEIGHT_GLIDING : Simulator.HEIGHT_STANDING;
            if (riptide > 0.0F) {
                float yaw = in.yaw * Mth.DEG_TO_RAD;
                float p = pitch * Mth.DEG_TO_RAD;
                float j = -Mth.sin(yaw) * Mth.cos(p);
                float k = -Mth.sin(p);
                float l = Mth.cos(yaw) * Mth.cos(p);
                float m = (float) Math.sqrt(j * j + k * k + l * l);
                s.vx += j * (riptide / m);
                s.vy += k * (riptide / m);
                s.vz += l * (riptide / m);
                if (s.onGround) {
                    sim.riptideLift(s, in, PhysicsParams.DEFAULT, cs, h, false);
                }
            }
            s.vx += extraX;
            sim.tick(s, in, PhysicsParams.DEFAULT, cs, h);
        }

        PredictionResult tick() {
            return tick(0.0F, false, false, 0.0);
        }

        PredictionResult tick(float riptide, boolean contextRelease, boolean rain, double extraX) {
            step(riptide, extraX);
            return send(contextRelease ? 3.0F : 0.0F, rain, false);
        }

        PredictionResult send(float releaseStrength, boolean rain, boolean spin) {
            ctx.resetTick();
            ctx.x = s.x;
            ctx.y = s.y;
            ctx.z = s.z;
            ctx.positionChanged = true;
            ctx.onGround = s.onGround;
            ctx.yaw = in.yaw;
            ctx.pitch = pitch;
            ctx.sprinting = in.sprint;
            ctx.sprintUncertain = in.sprint != sprintPrev;
            sprintPrev = in.sprint;
            ctx.modifiers[0] = in.sprint;
            ctx.modifierCount = 1;
            ctx.versionCount = 1;
            ctx.riptideStrength = releaseStrength;
            ctx.riptideRain = rain;
            ctx.spinBoxPossible = spin;
            return engine.process(ctx);
        }
    }

    private static boolean flagged(PredictionResult r) {
        return r.predicted && r.offset > THRESHOLD;
    }

    @Test
    void riptideInRainIsExplainedFromTheGroundAndInTheAir() {
        for (float pitch : new float[] {-60.0F, -20.0F, 0.0F, 35.0F}) {
            Client c = new Client(TestWorlds.flat(2, TestWorlds.STONE), 0.5, 64.0, 0.5);
            c.in.yaw = 37.0F;
            c.pitch = pitch;
            for (int i = 0; i < 5; i++) {
                assertFalse(flagged(c.tick()));
            }
            PredictionResult r = c.tick(3.0F, true, true, 0.0);
            assertTrue(r.predicted, "riptide tick predicted (not exempt), pitch " + pitch);
            assertFalse(flagged(r), "vanilla riptide from the ground, pitch " + pitch + ": " + r.offset);
            assertTrue(r.riptideUsed);
            for (int i = 0; i < 30; i++) {
                PredictionResult t = c.tick();
                assertFalse(flagged(t), "flight after the boost, tick " + i + ": " + t.offset);
            }
            // A second boost in mid-air (riptide in rain can be chained).
            c.pitch = -45.0F;
            for (int i = 0; i < 2; i++) {
                assertFalse(flagged(c.tick()));
            }
            PredictionResult air = c.tick(2.25F, false, true, 0.0);
            assertTrue(flagged(air), "a boost of another strength than the trident's must not fit");
        }
    }

    @Test
    void riptideWithoutWaterOrRainIsNotExplained() {
        Client c = new Client(TestWorlds.flat(2, TestWorlds.STONE), 0.5, 64.0, 0.5);
        c.in.yaw = 10.0F;
        c.pitch = -30.0F;
        for (int i = 0; i < 5; i++) {
            c.tick();
        }
        PredictionResult r = c.tick(3.0F, true, false, 0.0);
        assertTrue(flagged(r), "trident fly out of water and rain");
    }

    @Test
    void speedOnTopOfARiptideBoostIsNotExplained() {
        Client c = new Client(TestWorlds.flat(2, TestWorlds.STONE), 0.5, 64.0, 0.5);
        c.in.yaw = 80.0F;
        c.pitch = -25.0F;
        for (int i = 0; i < 5; i++) {
            c.tick();
        }
        PredictionResult r = c.tick(3.0F, true, true, 0.25);
        assertTrue(flagged(r), "boost plus extra speed");
        Client d = new Client(TestWorlds.flat(2, TestWorlds.STONE), 0.5, 64.0, 0.5);
        d.in.yaw = 80.0F;
        d.pitch = -25.0F;
        for (int i = 0; i < 5; i++) {
            d.tick();
        }
        assertFalse(flagged(d.tick(3.0F, true, true, 0.0)));
        int flags = 0;
        for (int i = 0; i < 12; i++) {
            if (flagged(d.tick(0.0F, false, false, i % 2 == 0 ? 0.05 : 0.0))) {
                flags++;
            }
        }
        assertTrue(flags >= 5, "speed during the spin attack: " + flags);
    }

    private static ClientWorld lowCeiling() {
        ClientWorld w = TestWorlds.flat(2, TestWorlds.STONE);
        // A one-block gap (y 64..65) over a field: only the 0.6-high swimming pose fits.
        for (int x = -12; x <= 12; x++) {
            for (int z = -12; z <= 12; z++) {
                TestWorlds.place(w, x, 65, z, TestWorlds.STONE);
            }
        }
        return w;
    }

    /**
     * 0.11.0: a real client wading under a carpet over shallow water, shift held. A pose forced to
     * swimming by the ceiling is not crouching, so shift does not slow it; in water nothing does
     * (the crawl slowdown is out of water only); shift still sinks it.
     */
    @Test
    void crawlingInShallowWaterWithShiftHeldIsNotSlowedBySneaking() {
        ClientWorld w = lowCeiling();
        for (int x = -12; x <= 12; x++) {
            for (int z = -12; z <= 12; z++) {
                TestWorlds.place(w, x, 64, z, TestWorlds.WATER);
            }
        }
        Client c = new Client(w, 0.5, 64.0, 0.5);
        c.in.forward = 1;
        c.in.yaw = 35.0F;
        c.in.shiftDown = true;
        for (int i = 0; i < 3; i++) {
            c.step(0.0F, 0.0);
        }
        int flagged = 0;
        for (int i = 0; i < 60; i++) {
            if (i == 20) {
                c.in.strafe = -1;
            }
            c.step(0.0F, 0.0);
            c.ctx.resetTick();
            PredictionResult r = sendShift(c);
            if (flagged(r)) {
                flagged++;
            }
        }
        assertTrue(flagged == 0, "flagged " + flagged);
    }

    private static PredictionResult sendShift(Client c) {
        PredictionContext ctx = c.ctx;
        ctx.resetTick();
        ctx.x = c.s.x;
        ctx.y = c.s.y;
        ctx.z = c.s.z;
        ctx.positionChanged = true;
        ctx.onGround = c.s.onGround;
        ctx.yaw = c.in.yaw;
        ctx.pitch = c.pitch;
        ctx.sprinting = false;
        ctx.shiftDown = true;
        ctx.shiftPrevious = true;
        ctx.modifiers[0] = false;
        ctx.modifierCount = 1;
        ctx.versionCount = 1;
        return c.engine.process(ctx);
    }

    @Test
    void crawlingUnderAOneBlockCeilingIsSimulated() {
        Client c = new Client(lowCeiling(), 0.5, 64.0, 0.5);
        c.in.forward = 1;
        c.in.yaw = 20.0F;
        boolean sawCrawl = false;
        for (int i = 0; i < 3; i++) {
            c.tick();
        }
        for (int i = 0; i < 60; i++) {
            if (i == 25) {
                c.in.strafe = 1;
            }
            if (i == 40) {
                c.in.forward = -1;
            }
            PredictionResult r = c.tick();
            assertNull(r.exemptReason, "crawl ticks are not exempt (tick " + i + ")");
            assertFalse(flagged(r), "vanilla crawl tick " + i + ": " + r.offset);
            sawCrawl |= r.crawl;
        }
        assertTrue(sawCrawl);
    }

    @Test
    void movementCheatsInAForcedCrawlAreCaught() {
        // GSit-style crawl in the open: a barrier block over the head forces the pose. Walking at
        // full speed (no crawl slowdown) and flying up into it used to be exempt every tick.
        Client c = new Client(lowCeiling(), 0.5, 64.0, 0.5);
        c.in.forward = 1;
        c.in.yaw = -50.0F;
        for (int i = 0; i < 3; i++) {
            c.tick();
        }
        int flags = 0;
        StringBuilder log = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            c.gather();
            // Cheat: the client ignores the crawl slowdown (walks at full speed) with the 0.6 box.
            c.in.swimPose = false;
            c.in.sneakSlow = false;
            c.in.sprintModifier = false;
            c.sim.tick(c.s, c.in, PhysicsParams.DEFAULT, c.cs, Simulator.HEIGHT_GLIDING);
            PredictionResult r = c.send(0.0F, false, false);
            log.append(String.format(" [%d %.4f %s %s %s]", i, r.offset, r.exemptReason, r.input, r.relaxation));
            if (flagged(r)) {
                flags++;
            }
        }
        assertTrue(flags >= 15, "full-speed movement in a forced crawl: " + flags + " of 20 flagged" + log);
    }
}
