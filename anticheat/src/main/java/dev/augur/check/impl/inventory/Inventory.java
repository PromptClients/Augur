package dev.augur.check.impl.inventory;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PacketKind;
import dev.augur.data.PlayerData;
import dev.augur.data.SlotLayout;
import dev.augur.sim.PredictionResult;
import dev.augur.util.BettingMartingale;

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
     *
     * <p>Since 0.8.0 it also times a switch of the held hotbar slot to a slot holding a totem after
     * the pop (AutoDoubleHand: keep a second totem in the main hand the moment the offhand one is
     * used). That is a single key press, so it is allowed one tick less ({@code slot-max-ticks}).</p>
     *
     * <p>A single fast reaction proves nothing: a hand whose refill was already under way, or
     * that swaps totems out of habit, is fast right after some pop by coincidence. Since 0.8.0 a
     * fast reaction only counts when {@code needed} (4) of the last {@code window} (6) judged
     * reactions of its kind (offhand refills, hotbar switches) were fast.</p>
     */
    public static final class AutoTotem extends Check {
        private final int maxTicks;
        private final int slotMaxTicks;
        private long popSeq = -1;
        private boolean popVisible;
        private long visibleTick;
        private long visibleNanos;
        private boolean slotJudged;
        private boolean refillJudged;
        /**
         * Fast (true) or not, for the last {@code window} judged reactions, separately for offhand
         * refills [0] and hotbar switches [1] (an AutoDoubleHand user may still refill by hand).
         */
        private final boolean[][] recent;
        private final int[] recentNext = new int[2];
        private final int[] recentCount = new int[2];
        private final int needed;
        /**
         * Pings the client may have answered between the pop and a fast reaction. Client ticks are
         * counted by movement packets, and a vanilla client that stands still (an open inventory)
         * sends none for up to 20 ticks, so a slow refill could look like one tick. The client
         * answers a ping every server tick whatever it does, so both counts must be small.
         */
        private final int maxPings;

        public AutoTotem(PlayerData data, CheckConfig config) {
            super(data, "AutoTotem", "Reaction", config, 1.0, 0.002);
            this.maxTicks = config.getInt("max-ticks", 2);
            this.slotMaxTicks = config.getInt("slot-max-ticks", 1);
            this.maxPings = config.getInt("max-pings", 3);
            int window = Math.max(2, config.getInt("window", 6));
            this.recent = new boolean[2][window];
            this.needed = Math.max(1, Math.min(window, config.getInt("needed", 4)));
        }

        /**
         * Records one judged reaction; true if it is fast and at least {@code needed} of the last
         * {@code window} reactions were. An automation is fast every time; a hand that happens to
         * act just after a pop (a refill already on its way, a habit of swapping totems) is fast
         * by coincidence, a few percent of the time at most.
         */
        private boolean pattern(int kind, boolean fast) {
            boolean[] r = recent[kind];
            r[recentNext[kind]] = fast;
            recentNext[kind] = (recentNext[kind] + 1) % r.length;
            if (recentCount[kind] < r.length) {
                recentCount[kind]++;
            }
            int n = 0;
            for (int i = 0; i < recentCount[kind]; i++) {
                if (r[i]) {
                    n++;
                }
            }
            return fast && n >= needed;
        }

        @Override
        public void onTotemPop(long seq) {
            popSeq = seq;
            popVisible = false;
            slotJudged = false;
            refillJudged = false;
        }

        @Override
        public void onHeldSlot(int slot, int previous, boolean serverEcho) {
            if (!popVisible || slotJudged || serverEcho || slot == previous || !data.hotbarTotem(slot)) {
                return;
            }
            slotJudged = true;
            long ticks = data.tick() - visibleTick;
            double ms = (System.nanoTime() - visibleNanos) / 1.0E6;
            if (telemetryEnabled()) {
                telemetry(json.begin().put("ticks", ticks).put("pings", data.transactions.ackedSeq() - popSeq)
                        .put("ms", ms, 1).put("how", "slot").end());
            }
            long pings = data.transactions.ackedSeq() - popSeq;
            if (pattern(1, ticks <= slotMaxTicks && pings <= maxPings)) {
                flag(1.0, json.begin().put("ticks", ticks).put("pings", pings).put("ms", ms, 1).put("how", "slot").end());
            }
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
            if (popVisible && !refillJudged && c.totemToOffhand) {
                judge(c.tick, c.nanos, "click");
            }
        }

        @Override
        public void onDig(Actions.Dig d) {
            if (popVisible && !refillJudged && d.action == Actions.DIG_SWAP_OFFHAND) {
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
            long pings = data.transactions.ackedSeq() - popSeq;
            double ms = (nanos - visibleNanos) / 1.0E6;
            if (telemetryEnabled()) {
                telemetry(json.begin().put("ticks", ticks).put("pings", pings).put("ms", ms, 1).put("how", how).end());
            }
            if (pattern(0, ticks <= maxTicks && pings <= maxPings)) {
                flag(1.0, json.begin().put("ticks", ticks).put("pings", pings).put("ms", ms, 1).put("how", how).end());
            }
            refillJudged = true;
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
     * Inventory/Fitts (0.13.0): clicks whose pace ignores how far apart the slots are.
     *
     * <p>A hand needs longer to reach a slot further away: Fitts's law, T = a + b log2(D/W + 1), with
     * D the cursor's travel and W the 16-pixel slot. Over 10,750 click pairs of real players (VPT
     * recordings, 1,110 episodes) the slope is 150 ms per bit: an adjacent slot takes a median 400 ms,
     * a slot across the screen 750 ms. A stealer, cleaner or auto-armour that waits a fixed or random
     * delay between clicks (the "humanised" modes of public clients: 2-4 ticks, 100 ms plus a random
     * part) clicks a far slot exactly as fast as a near one.</p>
     *
     * <p>Each click is placed on its screen ({@link SlotLayout}: player inventory, chests, shulker boxes,
     * crafting table, furnaces, hopper, dispenser, brewing stand). For two consecutive moves between
     * different slots (each 20-1000 ms; a longer gap is a pause and starts over) whose difficulty
     * differs by at least {@code min-bits}, y = sign(dID) * dT / (scale * |dID|), clipped to [-1, 1],
     * is near +1 for a hand and near 0 for a delay that ignores distance. The test bets that its mean is
     * below {@code null-mean}: real players' means were 0.41 overall and 0.21 or more for every player
     * with 50 or more moves (the lowest: a noisy hand, 93 ms per bit), so the null is that a hand's
     * mean is at least 0.15. The bets follow {@link BettingMartingale} (adaptive: they shrink while
     * the evidence is against them), and an alert needs the wealth to reach 1/alpha; typical stealers
     * need about 110 judged moves (270 clicks, a dozen loot chests). Same-frame bursts
     * (shift + double-click, drags) are not moves and are left to ChestStealer/Burst.</p>
     */
    public static final class Fitts extends Check {
        private static final double SLOT = 16.0;
        private final double nullMean;
        private final double scaleMs;
        private final double minBits;
        private final double minGapMs;
        private final double maxGapMs;
        private final double threshold;
        private final BettingMartingale test;
        private int window = Integer.MIN_VALUE;
        private int lastPos = -1;
        private long lastNanos;
        private boolean havePrevMove;
        private double prevBits;
        private double prevMs;
        private int moves;

        public Fitts(PlayerData data, CheckConfig config) {
            super(data, "Inventory", "Fitts", config, 1.0, 0.0);
            this.nullMean = config.getDouble("null-mean", 0.15);
            this.scaleMs = config.getDouble("ms-per-bit", 150.0);
            this.minBits = config.getDouble("min-bits", 0.75);
            this.minGapMs = config.getDouble("min-gap-ms", 20.0);
            this.maxGapMs = config.getDouble("max-gap-ms", 1000.0);
            this.threshold = BettingMartingale.threshold(config.getDouble("alpha", 1.0E-4));
            this.test = new BettingMartingale(config.getDouble("max-bet", 0.7), 5, 0.3);
        }

        @Override
        public void onClick(Actions.Click c) {
            int pos = SlotLayout.position(c.menuType, c.slot);
            if (c.windowId != window || pos < 0) {
                // Another screen, an unknown screen or a click outside the window: start a new chain.
                window = c.windowId;
                lastPos = pos;
                lastNanos = c.nanos;
                havePrevMove = false;
                return;
            }
            if (pos == lastPos) {
                // Same slot again (pick up and put back, a double click): the next move starts now.
                lastNanos = c.nanos;
                return;
            }
            double ms = (c.nanos - lastNanos) / 1.0E6;
            double bits = Math.log(SlotLayout.distance(pos, lastPos) / SLOT + 1.0) / Math.log(2.0);
            lastPos = pos;
            lastNanos = c.nanos;
            if (ms < minGapMs) {
                // Same frame (a double click, a drag), or clicks a network stall delivered together:
                // not a movement of the hand, and the next move is not comparable to the last one.
                havePrevMove = false;
                return;
            }
            if (ms > maxGapMs) {
                havePrevMove = false; // a pause (reading, deciding) is not a movement time
                return;
            }
            if (havePrevMove && Math.abs(bits - prevBits) >= minBits) {
                double dBits = bits - prevBits;
                double y = Math.signum(dBits) * (ms - prevMs) / (scaleMs * Math.abs(dBits));
                y = Math.max(-1.0, Math.min(1.0, y));
                double logK = test.observe(nullMean - y);
                moves++;
                if (telemetryEnabled()) {
                    telemetry(json.begin().put("y", y, 3).put("ms", ms, 1).put("bits", bits, 2)
                            .put("logK", logK, 2).put("n", test.count()).end());
                }
                if (logK >= threshold && !data.isExempt()) {
                    flag(1.0, json.begin().put("logK", logK, 2).put("n", test.count())
                            .put("meanY", nullMean - test.mean(), 3).put("window", c.windowId).end());
                    test.reset();
                }
            }
            havePrevMove = true;
            prevBits = bits;
            prevMs = ms;
        }

        @Override
        public void onCloseWindow(int windowId) {
            window = Integer.MIN_VALUE;
            havePrevMove = false;
        }

        /** Moves judged so far (tests). */
        public int moves() {
            return moves;
        }

        public double logWealth() {
            return test.logWealth();
        }
    }

    /**
     * Click pacing inside inventories: auto-armor / stealers / cleaners quick-move a different slot
     * on every single client tick. Humans move the mouse between slots. Same-tick bursts are
     * ignored: vanilla shift + double-click quick-moves every matching slot in one frame.
     *
     * <p>0.13.0: the ticks must also be consecutive in time (at most {@code max-gap-ms} apart). Augur
     * counts client ticks by movement packets, and a 1.21.1 client standing still with a screen open
     * sends one only every 20 ticks, so a hand clicking about once a second could land every click
     * just after a new "tick" (a legit looter in round 14 did).</p>
     */
    public static final class ClickSpeed extends Check {
        private final int minRun;
        private final long maxGapNanos;
        private long lastTick = Long.MIN_VALUE;
        private long lastNanos;
        private int lastSlot = Integer.MIN_VALUE;
        private int run;

        public ClickSpeed(PlayerData data, CheckConfig config) {
            super(data, "Inventory", "ClickSpeed", config, 4.0, 0.05);
            this.minRun = config.getInt("min-run", 8);
            this.maxGapNanos = (long) (config.getDouble("max-gap-ms", 80.0) * 1.0E6);
        }

        @Override
        public void onClick(Actions.Click c) {
            if (c.tick == lastTick) {
                return;
            }
            boolean consecutive = c.tick - lastTick == 1 && c.nanos - lastNanos <= maxGapNanos
                    && c.slot != lastSlot && c.mode == 1;
            lastNanos = c.nanos;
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
