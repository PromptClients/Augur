package dev.augur.check.impl.combat;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;

/**
 * Hotbar round trips around an attack: switch to slot B in the attack's own tick, hit, and switch
 * back to slot A within a tick. Mace "attribute swap" (smash with the mace's damage while holding a
 * sword), auto shield-breaker (axe swap to disable a shield) and auto-weapon modules do this on
 * every hit.
 *
 * <p>A human can occasionally press a hotbar key and click inside one 50 ms tick, and sometimes
 * swaps back on the next tick too. Recorded players (markov-ai gaming dataset, Lunar Client 1.21.11
 * PvP practice, 0.9.0) swapped in on the click's tick 18% of the time and were back within a tick
 * after 13% of those, so a fast attribute swapper made a one-tick round trip on ~2.3% of their swaps:
 * enough for a fixed per-event threshold to alert in a long mace fight. Since 0.9.0 the check is a
 * rate test: of the last {@code window} swap-ins on an action's tick, {@code min-fast} or more must
 * have gone back within {@code max-back-ticks} (7 of 10 is about 5e-5 for a human). A swap back
 * inside the attack tick itself is impossible for a hand (hotbar keys are applied before attacks)
 * and is ActionOrder's proof.</p>
 *
 * <p>The {@link #macro} variant applies the same test to block placements and item use: AutoAnchor
 * (swap to glowstone, charge, swap back, detonate), obsidian/crystal place macros and auto-pearl.</p>
 */
public final class AttributeSwap extends Check {
    private final int maxBackTicks;
    private final int window;
    private final int minFast;
    private final boolean[] outcomes;
    private int outcomeCount;
    private int outcomeHead;
    private int slotBefore = -1;
    private int slotNow = -1;
    private long slotChangeTick = Long.MIN_VALUE / 2;

    private int swappedFrom = -1;
    private int swappedTo = -1;
    private long attackTick = Long.MIN_VALUE / 2;
    private boolean armed;

    private final boolean interactions;

    public AttributeSwap(PlayerData data, CheckConfig config) {
        this(data, config, "AttributeSwap", "RoundTrip", false);
    }

    private AttributeSwap(PlayerData data, CheckConfig config, String name, String type, boolean interactions) {
        super(data, name, type, config, 3.0, 0.02);
        this.maxBackTicks = config.getInt("max-back-ticks", 1);
        this.window = Math.max(1, config.getInt("window", 10));
        this.minFast = Math.max(1, Math.min(window, config.getInt("min-fast", 7)));
        this.outcomes = new boolean[window];
        this.interactions = interactions;
    }

    /** Hotbar round trips around block placements / item use (AutoAnchor, place macros). */
    public static AttributeSwap macro(PlayerData data, CheckConfig config) {
        return new AttributeSwap(data, config, "HotbarMacro", "Interact", true);
    }

    @Override
    public void onHeldSlot(int slot, int previous, boolean serverEcho) {
        if (serverEcho) {
            slotNow = slot;
            return;
        }
        long tick = data.tick();
        if (armed && slot == swappedFrom && tick - attackTick <= maxBackTicks) {
            armed = false;
            int fast = record(true);
            if (fast >= minFast) {
                flag(1.0, json.begin().put("from", swappedFrom).put("to", swappedTo)
                        .put("backTicks", tick - attackTick)
                        .put("fast", fast).put("of", outcomeCount).end());
            }
        }
        slotBefore = slotNow;
        slotNow = slot;
        slotChangeTick = tick;
    }

    @Override
    public void onAttack(AttackRecord a) {
        if (!interactions) {
            arm();
        }
    }

    @Override
    public void onPlace(Actions.Place p) {
        if (interactions) {
            arm();
        }
    }

    @Override
    public void onUseItem(Actions.Use u) {
        if (interactions) {
            arm();
        }
    }

    private void arm() {
        // The swap-in must be in the same client tick as the action (sent just before it).
        if (!armed && slotChangeTick == data.tick() && slotBefore >= 0 && slotBefore != slotNow) {
            swappedFrom = slotBefore;
            swappedTo = slotNow;
            attackTick = data.tick();
            armed = true;
        }
    }

    /** Adds one swap-in outcome; returns how many of the last {@code window} were fast. */
    private int record(boolean fast) {
        outcomes[outcomeHead] = fast;
        outcomeHead = (outcomeHead + 1) % window;
        if (outcomeCount < window) {
            outcomeCount++;
        }
        int n = 0;
        for (int i = 0; i < outcomeCount; i++) {
            if (outcomes[i]) {
                n++;
            }
        }
        return n;
    }

    @Override
    public void onFlying(FlyingContext c) {
        if (armed && c.tick - attackTick > maxBackTicks) {
            armed = false;
            record(false);
        }
    }
}
