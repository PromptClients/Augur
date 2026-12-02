package dev.augur.check.impl.packet;

import dev.augur.check.SameTickCheck;
import dev.augur.config.CheckConfig;
import dev.augur.data.PacketKind;
import dev.augur.data.PlayerData;

/**
 * SprintReset / W-Tap / SuperKnockback packet modules.
 *
 * <p>Inside a vanilla client tick, every action (slot, attack, swing, use, place, dig) is sent from
 * {@code handleKeybinds}, and the sprint and sneak entity actions only later from
 * {@code LocalPlayer.sendPosition}, once each, right before the movement packet: sprint first, then
 * shift. So within one tick a sprint toggle is never followed by an attack, two sprint toggles never
 * happen, and sneak never precedes sprint. Packet sprint-resets (STOP+START sprinting around the
 * hit to reset the sprint knockback bonus) produce exactly these orders.</p>
 *
 * <p>1.21.2+ clients (0.15.0; through ViaVersion) send the shift key from {@code LocalPlayer.tick}
 * right after the player ticks, before {@code sendPosition}: for them shift comes first and the
 * sprint state second, so the order to flag is sprint then sneak.</p>
 */
public final class SprintOrder extends SameTickCheck {
    private boolean sprintSeen;
    private boolean sneakSeen;

    public SprintOrder(PlayerData data, CheckConfig config) {
        super(data, "SprintReset", "Order", config, 3.0, 0.05);
    }

    @Override
    protected void resetSegment() {
        sprintSeen = false;
        sneakSeen = false;
    }

    @Override
    protected void observe(int kind) {
        boolean modern = data.modernClient();
        if (kind == PacketKind.SPRINT) {
            if (sprintSeen) {
                candidate(json.begin().put("order", "sprint-twice").end());
            } else if (sneakSeen && !modern) {
                candidate(json.begin().put("order", "sneak-then-sprint").end());
            }
            sprintSeen = true;
        } else if (kind == PacketKind.SNEAK) {
            if (sneakSeen) {
                candidate(json.begin().put("order", "sneak-twice").end());
            } else if (sprintSeen && modern) {
                candidate(json.begin().put("order", "sprint-then-sneak").end());
            }
            sneakSeen = true;
        } else if (PacketKind.tickBound(kind) && (sprintSeen || sneakSeen)) {
            candidate(json.begin().put("order", (sprintSeen ? "sprint" : "sneak") + "-then-" + PacketKind.name(kind)).end());
        }
    }
}
