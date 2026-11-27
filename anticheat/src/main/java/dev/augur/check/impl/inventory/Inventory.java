package dev.augur.check.impl.inventory;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PacketKind;
import dev.augur.data.PlayerData;
import dev.augur.sim.PredictionResult;

/**
 * Inventory automation.
 *
 * <p>A window click proves an inventory screen is open at that moment, and the client sends
 * CLOSE_WINDOW when it closes it (also for its own inventory, id 0). While a screen is open,
 * vanilla releases every key binding and the mouse (no camera rotation), and does not process
 * attack/use keys. So between a click and the next close, the client cannot rotate, press movement
 * keys, attack, place or use items. Inventory-move, auto-armor, inventory-cleaner and most
 * auto-totem implementations break exactly this.</p>
 */
public final class Inventory {
    private Inventory() {
    }

    /** Shared open/closed tracking. */
    abstract static class Base extends Check {
        protected boolean open;
        /** Client tick counter value when the first click of this screen session arrived. */
        protected long openedAtTick;

        Base(PlayerData data, String name, String type, CheckConfig config, double alertVl) {
            super(data, name, type, config, alertVl, 0.05);
        }

        @Override
        public void onClick(Actions.Click c) {
            if (!open) {
                open = true;
                openedAtTick = c.tick;
            }
        }

        @Override
        public void onCloseWindow(int windowId) {
            open = false;
        }

        @Override
        public void onReset() {
            open = false;
        }

        /** True for movement packets strictly after the tick that contained the first click. */
        protected boolean openFor(FlyingContext c) {
            return open && c.tick > openedAtTick + 1 && !data.isExempt();
        }
    }

    /** Rotating the camera while a screen is open. */
    public static final class Rotate extends Base {
        public Rotate(PlayerData data, CheckConfig config) {
            super(data, "Inventory", "Rotate", config, 3.0);
        }

        @Override
        public void onFlying(FlyingContext c) {
            if (openFor(c) && c.rotationChanged && !c.teleport && (c.deltaYaw != 0.0 || c.deltaPitch != 0.0)) {
                flag(1.0, json.begin().put("dyaw", c.deltaYaw, 3).put("dpitch", c.deltaPitch, 3).end());
            }
        }
    }

    /** Movement keys pressed while a screen is open (InventoryMove), proven by the prediction engine. */
    public static final class Move extends Base {
        private int streak;

        public Move(PlayerData data, CheckConfig config) {
            super(data, "Inventory", "Move", config, 3.0);
        }

        @Override
        public void onPrediction(PredictionResult r, FlyingContext c) {
            if (!openFor(c) || !r.predicted || r.offset > r.threshold || Double.isNaN(r.noInputOffset)) {
                streak = 0;
                return;
            }
            // Movement fits some input, but no hypothesis without movement keys fits.
            if (r.input.hasMovementInput() && r.noInputOffset > r.threshold * 2.0 + 1.0E-3) {
                if (++streak >= 2) {
                    flag(1.0, json.begin().put("input", r.input.toString()).put("noInputOffset", r.noInputOffset, 4).end());
                }
            } else {
                streak = 0;
            }
        }
    }

    /**
     * A screen open for less than one client tick while the player keeps walking: a window click
     * whose preceding tick had movement keys pressed (the engine's best hypothesis), followed by
     * CLOSE_WINDOW for that window before the next tick. Opening a screen releases every key, and a
     * human cannot open it, move the cursor to a slot, click and close it again inside 50 ms.
     * "Close-swap" InventoryMove modes (close after every click so an anticheat sees the
     * inventory as closed while moving) and silent auto-armor produce exactly this.
     */
    public static final class Instant extends Check {
        private boolean inputLastTick;
        private int pendingWindow = Integer.MIN_VALUE;

        public Instant(PlayerData data, CheckConfig config) {
            super(data, "Inventory", "Instant", config, 3.0, 0.05);
        }

        @Override
        public void onPrediction(PredictionResult r, FlyingContext c) {
            inputLastTick = r.predicted && r.offset <= r.threshold && r.input.hasMovementInput()
                    && !r.horizontalCollision && c.validDelta && Math.hypot(c.dx, c.dz) >= 0.05
                    && (Double.isNaN(r.noInputOffset) || r.noInputOffset > r.threshold * 2.0 + 1.0E-3);
        }

        @Override
        public void onPacketOrder(int kind) {
            if (kind == PacketKind.FLYING || kind == PacketKind.TELEPORT_FLYING) {
                pendingWindow = Integer.MIN_VALUE;
            }
        }

        @Override
        public void onClick(Actions.Click c) {
            if (inputLastTick && !data.isExempt()) {
                pendingWindow = c.windowId;
            }
        }

        @Override
        public void onCloseWindow(int windowId) {
            if (pendingWindow != Integer.MIN_VALUE && windowId == pendingWindow) {
                pendingWindow = Integer.MIN_VALUE;
                flag(1.0, json.begin().put("window", windowId).end());
            }
        }

        @Override
        public void onReset() {
            inputLastTick = false;
            pendingWindow = Integer.MIN_VALUE;
        }
    }

    /** Attacking, placing, using or mining while a screen is open. */
    public static final class Action extends Base {
        public Action(PlayerData data, CheckConfig config) {
            super(data, "Inventory", "Action", config, 2.0);
        }

        private boolean openNow() {
            return open && data.tick() > openedAtTick && !data.isExempt();
        }

        @Override
        public void onAttack(AttackRecord a) {
            if (openNow()) {
                flag(1.0, json.begin().put("action", "attack").end());
            }
        }

        @Override
        public void onPlace(Actions.Place p) {
            if (openNow()) {
                flag(1.0, json.begin().put("action", "place").end());
            }
        }

        @Override
        public void onUseItem(Actions.Use u) {
            if (openNow()) {
                flag(1.0, json.begin().put("action", "use").end());
            }
        }

        @Override
        public void onDig(Actions.Dig d) {
            if (openNow() && d.action == Actions.DIG_START) {
                flag(1.0, json.begin().put("action", "dig").end());
            }
        }
    }

    /**
     * AutoTotem: how fast a totem reaches the offhand after the client could first have seen a
     * totem pop.
     *
     * <p>The pop (EntityStatus 35) is tagged with the transaction sent before it; the client cannot
     * have processed it before answering that ping. The number of client ticks between that answer
     * and the refill click (or offhand swap) is therefore an <em>upper bound</em> on the client's
     * reaction time. A human needs ~150-250 ms (3-5 ticks) even with the inventory already open and a
     * totem hovered; automation refills in 0-1 ticks.</p>
     */
    public static final class AutoTotem extends Check {
        private final int maxTicks;
        private long popSeq = -1;
        private boolean popVisible;
        private long visibleTick;
        private long visibleNanos;

        public AutoTotem(PlayerData data, CheckConfig config) {
            super(data, "AutoTotem", "Reaction", config, 2.0, 0.002);
            this.maxTicks = config.getInt("max-ticks", 2);
        }

        @Override
        public void onTotemPop(long seq) {
            popSeq = seq;
            popVisible = false;
        }

        @Override
        public void onPong(boolean known, boolean inOrder) {
            if (popSeq >= 0 && !popVisible && data.transactions.ackedSeq() >= popSeq) {
                popVisible = true;
                visibleTick = data.tick();
                visibleNanos = System.nanoTime();
            }
        }

        @Override
        public void onClick(Actions.Click c) {
            if (popVisible && c.totemToOffhand) {
                judge(c.tick, c.nanos, "click");
            }
        }

        @Override
        public void onDig(Actions.Dig d) {
            if (popVisible && d.action == Actions.DIG_SWAP_OFFHAND) {
                judge(d.tick, System.nanoTime(), "swap");
            }
        }

        @Override
        public void onFlying(FlyingContext c) {
            if (popVisible && c.tick - visibleTick > 100) {
                popSeq = -1;
                popVisible = false;
            }
        }

        private void judge(long tick, long nanos, String how) {
            long ticks = tick - visibleTick;
            double ms = (nanos - visibleNanos) / 1.0E6;
            if (telemetryEnabled()) {
                telemetry(json.begin().put("ticks", ticks).put("ms", ms, 1).put("how", how).end());
            }
            if (ticks <= maxTicks) {
                flag(how.equals("click") ? 1.0 : 0.5, json.begin().put("ticks", ticks).put("ms", ms, 1).put("how", how).end());
            }
            popSeq = -1;
            popVisible = false;
        }
    }

    /**
     * Clicking in a container the client cannot have opened yet: the click names the new window id
     * before the client answered the transaction ping that precedes OPEN_WINDOW. Stealers that
     * guess the next window id, or act on the server's packet before the client processes it, do
     * this; a vanilla client can only click in a screen it has opened.
     */
    public static final class Unseen extends Check {
        public Unseen(PlayerData data, CheckConfig config) {
            super(data, "Inventory", "Unseen", config, 2.0, 0.02);
        }

        @Override
        public void onClick(Actions.Click c) {
            if (c.container && c.containerSeq >= 0 && c.ackedSeq < c.containerSeq && !c.windowIdReused) {
                flag(1.0, json.begin().put("window", c.windowId).put("acked", c.ackedSeq)
                        .put("openSeq", c.containerSeq).end());
            }
        }
    }

    /**
     * ChestStealer reaction: time from the earliest moment a container could have been on screen
     * (the answer to the ping before OPEN_WINDOW) to its first click. Measured between two
     * client-to-server packets, so downstream latency cancels out. Humans need to see the screen and
     * move the mouse (well over 100 ms); stealers click within a frame. One fast opening can be a lag
     * burst, so the check wants 3 of the last 5 container sessions under the limit.
     */
    public static final class StealReaction extends Check {
        private final double maxMillis;
        private final boolean[] fast = new boolean[5];
        private int count;
        private int next;

        public StealReaction(PlayerData data, CheckConfig config) {
            super(data, "ChestStealer", "Reaction", config, 2.0, 0.01);
            this.maxMillis = config.getDouble("reaction-millis", 75.0);
        }

        @Override
        public void onClick(Actions.Click c) {
            if (!c.container || !c.firstInContainer || c.containerVisibleNanos == 0L) {
                return;
            }
            double ms = (c.nanos - c.containerVisibleNanos) / 1.0E6;
            fast[next] = ms < maxMillis;
            next = (next + 1) % fast.length;
            count = Math.min(count + 1, fast.length);
            int n = 0;
            for (int i = 0; i < count; i++) {
                if (fast[i]) {
                    n++;
                }
            }
            if (telemetryEnabled()) {
                telemetry(json.begin().put("ms", ms, 1).put("fast", n).put("of", count).end());
            }
            if (fast[(next + fast.length - 1) % fast.length] && n >= 3) {
                flag(1.0, json.begin().put("ms", ms, 1).put("fast", n).put("of", count).end());
            }
        }
    }

    /**
     * ChestStealer / InventoryManager bursts: many quick-moves of <em>different</em> item types in
     * one frame, with nothing between them on the stream (no transaction answer, all within 5 ms).
     * Vanilla's only multi-slot burst, shift + double-click, quick-moves slots holding the same item
     * as the one just moved. Moving different items needs the mouse to travel between slots; even
     * Mouse Tweaks' shift-drag sweeps take a frame per slot, so six slots of three item types inside
     * 5 ms is a frame-level dump, not a hand.
     */
    public static final class StealBurst extends Check {
        private static final long BURST_NANOS = 5_000_000L;
        private long burstStart;
        private final int minClicks;
        private long lastNanos;
        private boolean pongSince = true;
        private int clicks;
        private final int[] types = new int[8];
        private int distinct;
        private boolean flagged;

        public StealBurst(PlayerData data, CheckConfig config) {
            super(data, "ChestStealer", "Burst", config, 2.0, 0.02);
            this.minClicks = config.getInt("burst-clicks", 6);
        }

        @Override
        public void onPong(boolean known, boolean inOrder) {
            pongSince = true;
        }

        @Override
        public void onClick(Actions.Click c) {
            if (c.mode != 1) {
                return;
            }
            boolean continues = !pongSince && c.nanos - burstStart < BURST_NANOS;
            pongSince = false;
            lastNanos = c.nanos;
            if (!continues) {
                burstStart = c.nanos;
                clicks = 0;
                distinct = 0;
                flagged = false;
            }
            clicks++;
            if (c.itemType != 0) {
                boolean seen = false;
                for (int i = 0; i < distinct; i++) {
                    if (types[i] == c.itemType) {
                        seen = true;
                        break;
                    }
                }
                if (!seen && distinct < types.length) {
                    types[distinct++] = c.itemType;
                }
            }
            if (!flagged && clicks >= minClicks && distinct >= 3 && !data.isExempt()) {
                flagged = true;
                flag(1.0, json.begin().put("clicks", clicks).put("itemTypes", distinct)
                        .put("container", c.container).end());
            }
        }
    }

    /**
     * Click pacing inside inventories: auto-armor / stealers / cleaners quick-move a different slot
     * on every single client tick. Humans move the mouse between slots. Same-tick bursts are
     * ignored: vanilla shift + double-click quick-moves every matching slot in one frame.
     */
    public static final class ClickSpeed extends Check {
        private final int minRun;
        private long lastTick = Long.MIN_VALUE;
        private int lastSlot = Integer.MIN_VALUE;
        private int run;

        public ClickSpeed(PlayerData data, CheckConfig config) {
            super(data, "Inventory", "ClickSpeed", config, 4.0, 0.05);
            this.minRun = config.getInt("min-run", 8);
        }

        @Override
        public void onClick(Actions.Click c) {
            if (c.tick == lastTick) {
                return;
            }
            boolean consecutive = c.tick - lastTick == 1 && c.slot != lastSlot && c.mode == 1;
            run = consecutive ? run + 1 : 0;
            lastTick = c.tick;
            lastSlot = c.slot;
            if (run >= minRun) {
                flag(1.0, json.begin().put("run", run).put("mode", c.mode).end());
                run = 0;
            }
        }
    }
}
