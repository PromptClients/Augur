package dev.augur.check.impl.packet;

import dev.augur.check.SameTickCheck;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.AttackRecord;
import dev.augur.data.PlayerData;

/**
 * Action orders the vanilla client tick cannot produce (0.9.0).
 *
 * <p>Inside one client tick ({@code MinecraftClient.tick}, 1.21.1) the packets come from a fixed
 * sequence: {@code interactionManager.tick()} syncs the held slot; {@code handleInputEvents}
 * applies the hotbar keys (no packet), sends the offhand swap and drops, then either releases the
 * item in use or runs every attack click, then every use click, then pick-block (which may change
 * the selected slot), then the held use key (only if no use click ran: {@code doItemUse} sets a
 * 4-tick cooldown), then block breaking; sprint, sneak and the movement packet follow. The held
 * slot is only sent by {@code syncSelectedSlot}, which the attack, use and dig-progress calls
 * make right before their own packet. The crosshair target is picked once per tick, so all
 * attack and use clicks of a tick aim at one entity or one block.</p>
 *
 * <p>So within one tick:</p>
 * <ul>
 *   <li><b>use-then-attack</b>: no attack after a use, placement or entity interaction;</li>
 *   <li><b>abort-then-attack</b>: no attack after a dig abort (aborts come from switching blocks
 *       in the attack loop or from the block-breaking step after it);</li>
 *   <li><b>attack-slot-attack</b>: no slot change between two attacks (instant stun slam: axe
 *       hit, swap, mace hit; instant breach swap combos);</li>
 *   <li><b>use-slot-use</b>: no slot change between two uses (instant pearl catch: pearl, swap,
 *       wind charge);</li>
 *   <li><b>attack-then-slot</b>: a slot change after an attack must lead into the held use key
 *       (pick-block); swapping back on its own (swap in, hit, swap back) is a client sending
 *       packets itself. <b>use-then-slot</b>: likewise after a use the only slot sync left is the
 *       dig-progress call;</li>
 *   <li><b>action-then-swap</b>, <b>action-then-drop</b>: offhand swaps and drops come before
 *       every attack, use, dig and release;</li>
 *   <li><b>entity-and-block</b>: an entity action (attack, interaction) and a block action
 *       (placement, dig start or finish) never share a tick: crystal auras that break and place in
 *       one tick, aura-plus-scaffold, surround while fighting;</li>
 *   <li><b>release-and-use</b>, <b>attack-then-release</b>: a release (the using branch) and a
 *       use or attack click (the other branch) never share a tick: NoSlow modes that release and
 *       re-use to reset item use, AutoBlock modes that hit and then lower the shield (the other
 *       order is AutoBlock/Release).</li>
 * </ul>
 *
 * <p>Human speed does not matter: hotbar keys are applied before any attack in the same tick, so
 * no hand can produce these orders. A segment is only judged when it provably holds a single
 * tick ({@link SameTickCheck}). Clients behind a protocol translator are skipped.</p>
 */
public final class ActionOrder extends SameTickCheck {
    private boolean attack;
    private boolean use;
    private boolean release;
    private boolean dig;
    private boolean abort;
    private boolean entityAction;
    private boolean blockAction;
    private boolean slotAfterAttack;
    private boolean slotAfterAttackOpen;
    private boolean slotAfterUse;
    private boolean slotAfterUseOpen;

    public ActionOrder(PlayerData data, CheckConfig config) {
        super(data, "ActionOrder", "Tick", config, 2.0, 0.05);
    }

    @Override
    protected void resetSegment() {
        attack = false;
        use = false;
        release = false;
        dig = false;
        abort = false;
        entityAction = false;
        blockAction = false;
        slotAfterAttack = false;
        slotAfterAttackOpen = false;
        slotAfterUse = false;
        slotAfterUseOpen = false;
    }

    private void report(String order) {
        if (data.nativeProtocol()) {
            candidate(json.begin().put("order", order).end());
        }
    }

    private void entityAction() {
        entityAction = true;
        if (blockAction) {
            report("entity-and-block");
        }
    }

    private void blockAction() {
        blockAction = true;
        if (entityAction) {
            report("entity-and-block");
        }
    }

    @Override
    public void onAttack(AttackRecord a) {
        if (use) {
            report("use-then-attack");
        } else if (abort) {
            report("abort-then-attack");
        } else if (slotAfterAttack) {
            report("attack-slot-attack");
        }
        attack = true;
        entityAction();
    }

    @Override
    public void onInteract(int entityId) {
        onUse();
        entityAction();
    }

    @Override
    public void onPlace(Actions.Place p) {
        onUse();
        blockAction();
    }

    @Override
    public void onUseItem(Actions.Use u) {
        onUse();
    }

    private void onUse() {
        if (slotAfterUse) {
            report("use-slot-use");
        }
        if (release) {
            report("release-and-use");
        }
        // The held use key after pick-block is the one legal action behind a post-attack slot.
        slotAfterAttackOpen = false;
        use = true;
    }

    @Override
    public void onDig(Actions.Dig d) {
        switch (d.action) {
            case Actions.DIG_START, Actions.DIG_FINISH -> {
                dig = true;
                slotAfterUseOpen = false;
                blockAction();
            }
            case Actions.DIG_CANCEL -> {
                dig = true;
                abort = true;
            }
            case Actions.DIG_RELEASE_USE -> {
                if (use) {
                    report("release-and-use");
                } else if (attack) {
                    // The release runs in the using branch, the attack clicks in the other one;
                    // release-then-attack is AutoBlock/Release.
                    report("attack-then-release");
                }
                release = true;
            }
            case Actions.DIG_SWAP_OFFHAND -> {
                if (attack || use || dig || release) {
                    report("action-then-swap");
                }
            }
            case Actions.DIG_DROP, Actions.DIG_DROP_ALL -> {
                if (attack || use || dig || release) {
                    report("action-then-drop");
                }
            }
            default -> {
            }
        }
    }

    @Override
    public void onSwing(long tick, long nanos) {
        // Block breaking (attack key held on a block) syncs the slot and swings.
        slotAfterUseOpen = false;
    }

    @Override
    public void onHeldSlot(int slot, int previous, boolean serverEcho) {
        if (serverEcho || slot == previous) {
            return;
        }
        if (attack) {
            slotAfterAttack = true;
            slotAfterAttackOpen = true;
        }
        if (use) {
            slotAfterUse = true;
            slotAfterUseOpen = true;
        }
    }

    @Override
    protected void closeSegment() {
        if (slotAfterAttackOpen) {
            report("attack-then-slot");
        } else if (slotAfterUseOpen) {
            report("use-then-slot");
        }
    }
}
