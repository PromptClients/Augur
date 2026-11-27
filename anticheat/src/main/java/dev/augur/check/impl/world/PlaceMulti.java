package dev.augur.check.impl.world;

import dev.augur.check.SameTickCheck;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.PlayerData;

/**
 * Two different blocks clicked in one client tick (Surround / AutoObsidian, AutoTrap, AutoWeb,
 * BedAura, PistonAura, multi-place scaffolds).
 *
 * <p>Vanilla resolves every use-click of a tick against the same crosshair hit result (picked once
 * before {@code handleKeybinds}), so several placements in one tick, which fast clicking does
 * produce, all name the same block and face. Placing at two different clicked blocks or faces in
 * one tick needs a second view ray the client never had.</p>
 */
public final class PlaceMulti extends SameTickCheck {
    private boolean any;
    private int x;
    private int y;
    private int z;
    private int face;
    private int distinct;

    public PlaceMulti(PlayerData data, CheckConfig config) {
        super(data, "Place", "Multi", config, 2.0, 0.05);
    }

    @Override
    protected void resetSegment() {
        any = false;
        distinct = 0;
    }

    @Override
    public void onPlace(Actions.Place p) {
        if (p.face < 0) {
            return;
        }
        if (!any) {
            any = true;
            x = p.x;
            y = p.y;
            z = p.z;
            face = p.face;
            distinct = 1;
            return;
        }
        if (p.x != x || p.y != y || p.z != z || p.face != face) {
            distinct++;
            candidate(json.begin()
                    .put("first", x + "," + y + "," + z + "/" + face)
                    .put("second", p.x + "," + p.y + "," + p.z + "/" + p.face)
                    .put("distinct", distinct)
                    .end());
        }
    }
}
