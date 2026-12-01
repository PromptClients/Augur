package dev.augur.data;

/**
 * Pooled per-player records for client actions that checks inspect. Like {@link AttackRecord},
 * most are resolved on the next movement packet, which carries the rotation the client used
 * (the rotation of a tick is fixed before the tick's actions run).
 */
public final class Actions {
    private Actions() {
    }

    /** USE_ITEM_ON (block placement / interaction). */
    public static final class Place {
        public long tick;
        public long nanos;
        public int x;
        public int y;
        public int z;
        /** Face id 0..5 (down, up, north, south, west, east), or -1 for invalid. */
        public int face;
        public float cursorX;
        public float cursorY;
        public float cursorZ;
        public boolean mainHand;
        public boolean insideBlock;
        public int sequence;
        /** Player feet position when the packet arrived (last movement packet). */
        public double px;
        public double py;
        public double pz;
        /** Position one tick earlier (vanilla picks with an interpolated eye position). */
        public double ppx;
        public double ppy;
        public double ppz;
        public boolean sneaking;
        /**
         * A 0.6-high pose (eye 0.4: swimming, crawling, the riptide spin, fall flying) was possible
         * in the last ticks (0.10.0).
         */
        public boolean lowPose;
        /** Rotation of the last movement packet before the placement (the rotation of an idle tick). */
        public float preYaw;
        public float prePitch;
        /** Block id the client saw at the clicked position when the packet arrived. */
        public int clickedId;
        /**
         * Place/Rotation's verdict with {@link #preYaw}/{@link #prePitch} against the world as it was
         * when the packet arrived (null = explained). The tick's movement packet may come much later
         * (an idle player sends none), when the world already holds the placed block.
         */
        public String rayVerdictAtArrival;
        public boolean rayCheckedAtArrival;
    }

    /** PLAYER_DIGGING (start / cancel / finish destroying a block). */
    public static final class Dig {
        public long tick;
        public int action;
        public int x;
        public int y;
        public int z;
        public int face;
        public int sequence;
        public double px;
        public double py;
        public double pz;
        public double ppx;
        public double ppy;
        public double ppz;
        public boolean sneaking;
        /** See {@link Place#lowPose}. */
        public boolean lowPose;
        public int blockId;
        /**
         * For STOP / ABORT: the client had an open dig at this block (a START with no STOP or ABORT
         * since). Vanilla's MultiPlayerGameMode only ever finishes or aborts its own open dig.
         */
        public boolean validSequence;
        /** For STOP / ABORT without a matching dig: another block's dig was open. */
        public boolean otherOpen;
    }

    /** USE_ITEM (right click in air) with the rotation the client used. */
    public static final class Use {
        public long tick;
        public boolean mainHand;
        public int sequence;
        public float yaw;
        public float pitch;
        /** Rotation of the last movement packet before the use. */
        public double preYaw;
        public double prePitch;
        public double preDeltaYaw;
        public double preDeltaPitch;
        public boolean preHadRotation;
        /** A use the vanilla client cannot send: the server still runs its previous use. */
        public boolean whileUsing;
        /** Server ticks left of the active use at the last tick end. */
        public int serverRemaining;
        /** Hand of the use that is (still) active. */
        public boolean activeMainHand;
    }

    /** CLICK_WINDOW. */
    public static final class Click {
        public long tick;
        public long nanos;
        public int windowId;
        public int slot;
        public int button;
        /** PacketEvents WindowClickType ordinal: 0 PICKUP, 1 QUICK_MOVE, 2 SWAP, 3 CLONE, 4 THROW, 5 QUICK_CRAFT, 6 PICKUP_ALL. */
        public int mode;
        /** The click put a totem of undying into the offhand (slot 45 of the player inventory). */
        public boolean totemToOffhand;
        /** Number of slots the client says changed. */
        public int changedSlots;
        /** The click is in the container the server opened last (not the player inventory). */
        public boolean container;
        /** Transaction tag of that container's OPEN_WINDOW (-1 if not a container click). */
        public long containerSeq;
        /** Transactions the client had acknowledged when the click arrived. */
        public long ackedSeq;
        /** Item type key in the clicked container slot before the click (0 = empty / unknown). */
        public int itemType;
        /** First click in this container session. */
        public boolean firstInContainer;
        /** When the container could first have been processed (pong after OPEN_WINDOW), 0 if not yet. */
        public long containerVisibleNanos;
        /** The previous container had the same window id (ids wrap at 100), so the id is ambiguous. */
        public boolean windowIdReused;
        /** Screen layout of the click's window ({@link SlotLayout}): a menu type id, PLAYER_INVENTORY or UNKNOWN. */
        public int menuType = SlotLayout.UNKNOWN;
    }

    public static final int DIG_START = 0;
    public static final int DIG_CANCEL = 1;
    public static final int DIG_FINISH = 2;
    public static final int DIG_DROP_ALL = 3;
    public static final int DIG_DROP = 4;
    public static final int DIG_RELEASE_USE = 5;
    public static final int DIG_SWAP_OFFHAND = 6;
}
