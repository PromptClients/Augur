package dev.augur.check.impl.inventory;

import dev.augur.check.Check;
import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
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
