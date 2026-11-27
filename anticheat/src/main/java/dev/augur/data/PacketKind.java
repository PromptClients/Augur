package dev.augur.data;

/** Inbound packet kinds reported to {@code Check.onPacketOrder}, in stream order. */
public final class PacketKind {
    public static final int FLYING = 0;
    public static final int PONG = 1;
    public static final int ATTACK = 2;
    public static final int SWING = 3;
    public static final int PLACE = 4;
    public static final int DIG = 5;
    public static final int USE = 6;
    public static final int SLOT = 7;
    public static final int SPRINT = 8;
    public static final int SNEAK = 9;
    public static final int CLICK = 10;
    public static final int CLOSE = 11;
    public static final int ABILITIES = 12;
    public static final int INTERACT = 13;
    public static final int TELEPORT_CONFIRM = 14;
    /** A movement packet that answers a server teleport (not a client tick). */
    public static final int TELEPORT_FLYING = 15;

    private static final String[] NAMES = {"flying", "pong", "attack", "swing", "place", "dig", "use", "slot",
        "sprint", "sneak", "click", "close", "abilities", "interact", "teleport-confirm", "teleport-flying"};

    private PacketKind() {
    }

    public static String name(int kind) {
        return kind >= 0 && kind < NAMES.length ? NAMES[kind] : "unknown";
    }

    /** Actions the vanilla client only sends from inside a client tick, before that tick's movement packet. */
    public static boolean tickBound(int kind) {
        return kind == ATTACK || kind == SWING || kind == PLACE || kind == DIG || kind == USE || kind == SLOT
                || kind == SPRINT || kind == SNEAK || kind == INTERACT;
    }
}
