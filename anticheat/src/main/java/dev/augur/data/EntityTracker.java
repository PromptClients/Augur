package dev.augur.data;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

/**
 * Entities visible to one observer. A primitive-keyed map gives boxing-free lookups and a dense
 * array gives iterator-free per-tick traversal.
 */
public final class EntityTracker {
    /** Vanilla player hitbox. */
    public static final double PLAYER_WIDTH = 0.6;
    public static final double PLAYER_HEIGHT = 1.8;

    private final Int2ObjectOpenHashMap<TrackedEntity> byId = new Int2ObjectOpenHashMap<>();
    private TrackedEntity[] list = new TrackedEntity[16];
    private int count;

    public TrackedEntity get(int id) {
        return byId.get(id);
    }

    public TrackedEntity spawnPlayer(int id, double x, double y, double z) {
        return spawn(id, "player", true, PLAYER_WIDTH, PLAYER_HEIGHT, x, y, z);
    }

    public TrackedEntity spawn(int id, String type, boolean player, double width, double height, double x, double y, double z) {
        remove(id);
        TrackedEntity e = new TrackedEntity(id, type, player, width, height, x, y, z);
        byId.put(id, e);
        if (count == list.length) {
            TrackedEntity[] grown = new TrackedEntity[list.length * 2];
            System.arraycopy(list, 0, grown, 0, count);
            list = grown;
        }
        e.listIndex = count;
        list[count++] = e;
        return e;
    }

    public void remove(int id) {
        TrackedEntity e = byId.remove(id);
        if (e == null) {
            return;
        }
        int idx = e.listIndex;
        int last = --count;
        if (idx != last) {
            list[idx] = list[last];
            list[idx].listIndex = idx;
        }
        list[last] = null;
        e.listIndex = -1;
    }

    public void clear() {
        byId.clear();
        for (int i = 0; i < count; i++) {
            list[i].listIndex = -1;
            list[i] = null;
        }
        count = 0;
    }

    public void onPingSent(long seq) {
        for (int i = 0; i < count; i++) {
            list[i].onPingSent(seq);
        }
    }

    public void advanceViews(long ackedSeq, long sentSeq) {
        for (int i = 0; i < count; i++) {
            list[i].advanceView(ackedSeq, sentSeq);
        }
    }

    public int size() {
        return count;
    }

    /**
     * True if any tracked player's view (early or late) is within {@code horizontal} on X and Z and
     * {@code vertical} on Y of the given feet position.
     */
    public boolean anyPlayerNear(double x, double y, double z, double horizontal, double vertical) {
        for (int i = 0; i < count; i++) {
            TrackedEntity e = list[i];
            if (!e.player || !e.hasView()) {
                continue;
            }
            if (near(e.viewX(), e.viewY(), e.viewZ(), x, y, z, horizontal, vertical)
                    || near(e.earlyViewX(), e.earlyViewY(), e.earlyViewZ(), x, y, z, horizontal, vertical)) {
                return true;
            }
        }
        return false;
    }

    private static boolean near(double ax, double ay, double az, double x, double y, double z, double h, double v) {
        return Math.abs(ax - x) < h && Math.abs(az - z) < h && Math.abs(ay - y) < v;
    }

    /** Dense iteration (index < size()). */
    public TrackedEntity at(int index) {
        return list[index];
    }
}
