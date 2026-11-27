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
 * <p>A human can occasionally press a hotbar key and click inside one 50 ms tick, but swapping in
 * on the attack tick <em>and</em> back on the very next tick, repeatedly, is automation. Servers that
 * allow manual attribute swapping can raise {@code alert-vl}.</p>
 *
 * <p>The {@link #macro} variant applies the same test to block placements and item use: AutoAnchor
 * (swap to glowstone, charge, swap back, detonate), obsidian/crystal place macros and auto-pearl.</p>
 */
public final class AttributeSwap extends Check {
    private final int maxBackTicks;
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
            flag(1.0, json.begin().put("from", swappedFrom).put("to", swappedTo)
                    .put("backTicks", tick - attackTick).end());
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

    @Override
    public void onFlying(FlyingContext c) {
        if (armed && c.tick - attackTick > maxBackTicks) {
            armed = false;
        }
    }
}
