package dev.augur.check.impl.world;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.PlayerData;

/**
 * FastBreak / SpeedMine / instant-mine: finishing a block in fewer client ticks than vanilla's
 * break progress allows.
 *
 * <p><b>The client's own clock.</b> While the attack key is held on a block, the vanilla client
 * calls {@code continueDestroyBlock} and swings (one ARM_ANIMATION packet) in every tick, and
 * adds that tick's progress before deciding to send STOP_DESTROY_BLOCK. Counting swings between
 * START and STOP in stream order therefore gives the number of mining ticks independently of
 * network jitter: a click-started dig sends two swings in its first tick (startAttack and
 * continueAttack), a held-key dig one swing in a tick without progress, and both end with exactly
 * {@code n} swings before STOP, where {@code n} is the first tick count whose float-accumulated
 * progress reaches 1. Extra clicks only add swings.</p>
 *
 * <p><b>The progress per tick</b> ({@code BlockState.getDestroyProgress}: tool, efficiency, haste,
 * fatigue, attributes, water, ground) is taken from the server itself when it processes the START
 * (the main thread relays {@code Block.getBreakSpeed}). The ground speed is the fastest a client
 * can mine, so starts the server saw airborne or in water are not judged, nor digs around a change
 * of dig-speed effects or attributes.</p>
 *
 * <p>The vanilla server only refuses breaks below 70% progress, so 30% faster mining passes it;
 * this check sees the difference down to a single tick.</p>
 */
public final class FastBreak extends Check {
    private static final int SLOTS = 4;
    private final long[] pos = new long[SLOTS];
    private final int[] swings = new int[SLOTS];
    private final boolean[] finished = new boolean[SLOTS];
    private final boolean[] active = new boolean[SLOTS];
    private final long[] startTick = new long[SLOTS];
    private final float[] speed = new float[SLOTS];
    private final boolean[] speedKnown = new boolean[SLOTS];
    private final boolean[] reliable = new boolean[SLOTS];
    private int current = -1;
    private int next;

    public FastBreak(PlayerData data, CheckConfig config) {
        super(data, "FastBreak", "Ticks", config, 2.0, 0.02);
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    @Override
    public void onDig(Actions.Dig d) {
        long k = key(d.x, d.y, d.z);
        if (d.action == Actions.DIG_START) {
            int i = next;
            next = (next + 1) % SLOTS;
            pos[i] = k;
            swings[i] = 0;
            finished[i] = false;
            active[i] = true;
            startTick[i] = d.tick;
            speedKnown[i] = false;
            current = i;
        } else if (d.action == Actions.DIG_CANCEL) {
            if (current >= 0 && pos[current] == k) {
                active[current] = false;
                current = -1;
            }
        } else if (d.action == Actions.DIG_FINISH) {
            if (current >= 0 && pos[current] == k && active[current]) {
                finished[current] = true;
                int i = current;
                current = -1;
                if (speedKnown[i]) {
                    judge(i, true);
                }
            }
        }
    }

    @Override
    public void onSwing(long tick, long nanos) {
        if (current >= 0 && active[current] && !finished[current]) {
            swings[current]++;
        }
    }

    @Override
    public void onBreakSpeed(int x, int y, int z, float s, boolean ok) {
        long k = key(x, y, z);
        // The newest matching start (the server processes STARTs in stream order).
        for (int age = 0; age < SLOTS; age++) {
            int i = Math.floorMod(next - 1 - age, SLOTS);
            if (pos[i] == k && active[i] && !speedKnown[i]) {
                speedKnown[i] = true;
                speed[i] = s;
                reliable[i] = ok;
                if (finished[i]) {
                    judge(i, false);
                }
                return;
            }
        }
    }

    /** Ticks vanilla needs: float progress accumulated tick by tick until it reaches 1. */
    public static int ticksNeeded(float perTick) {
        if (!(perTick > 0.0F)) {
            return Integer.MAX_VALUE;
        }
        if (perTick >= 1.0F) {
            return 1;
        }
        float progress = 0.0F;
        int n = 0;
        while (progress < 1.0F && n < 100_000) {
            progress += perTick;
            n++;
        }
        return n;
    }

    /** @param atStop judged while the STOP itself is being handled (it can still be refused) */
    private void judge(int i, boolean atStop) {
        active[i] = false;
        if (!reliable[i] || data.isExempt() || data.clientState.latest().gameMode() != 0
                || data.digSpeedChangedTick() >= startTick[i] - 60L) {
            return;
        }
        int needed = ticksNeeded(speed[i]);
        if (needed <= 1 || needed == Integer.MAX_VALUE) {
            return;  // instant breaks send no STOP; unbreakable blocks are the server's business
        }
        int got = swings[i];
        if (telemetryEnabled()) {
            telemetry(json.begin().put("swings", got).put("needed", needed).put("speed", speed[i], 5).end());
        }
        if (got < needed) {
            double short_ = (needed - got) / (double) needed;
            String details = json.begin()
                    .put("swings", got)
                    .put("needed", needed)
                    .put("speed", speed[i], 5)
                    .put("faster", short_, 3)
                    .end();
            flag(short_ >= 0.1 ? 1.0 : 0.5, details);
            if (atStop && short_ >= data.guard.breakFaster) {
                // Guard "break": the server never sees this STOP; the client's predicted break
                // is undone by acknowledging its sequence.
                data.guard.request(dev.augur.guard.Guard.BREAK, details);
            }
        }
    }

    @Override
    public void onReset() {
        current = -1;
    }
}
