package dev.augur.probe;

import dev.augur.config.CheckConfig;
import java.security.SecureRandom;
import java.util.SplittableRandom;

/**
 * The sending half of the totem probe: a randomized experiment on offhand automation.
 *
 * <p>AutoTotem modules watch the client's own inventory and move a totem into the offhand as soon
 * as the offhand stops holding one. Every few seconds, while a player holds a totem in the offhand
 * and has another one in the inventory, the server starts a round and flips a coin. On a stimulus
 * (probability {@code stimulus-probability}) it tells only this client that its offhand is empty
 * (a slot update for inventory slot 40, nothing changes on the server); on a placebo it sends
 * nothing. In both cases a transaction ping follows at once. Whether the client then moves a totem
 * into its offhand before the third movement packet after answering that ping, or before it
 * answers three more pings (a client standing still sends no movement packets, but answers the
 * server's ping every tick), is the round's response. Automation answers the stimulus on its next tick; a hand cannot, because the empty
 * offhand is unannounced (no pop, no sound) and the window closes ~100-150 ms after the client
 * could first have shown it. For a human, the response is therefore independent of the coin.</p>
 *
 * <p>After a stimulus round the server re-sends the player's real inventory (main thread). Until
 * then, inventory clicks and hand swaps are cancelled: the server's offhand still holds the totem,
 * so a refill click would only move the other totem to the cursor.</p>
 *
 * <p>Thread use: rounds start on the main thread (inventory state, sends) and are evaluated on the
 * player's netty thread (pongs, clicks, movement); every method is synchronized.</p>
 */
public final class TotemProbe {
    /** A finished round, handed to {@code ProbeTotem}. */
    public static final class Round {
        public boolean stimulus;
        public boolean response;
        public String kind;
        /** Movement packets after the ping's answer when the response arrived (-1: before the answer). */
        public int responseMoves;
        public double pingMillis;
    }

    private static final int IDLE = 0;
    private static final int SENT = 1;
    private static final int WINDOW = 2;

    private final boolean enabled;
    private final boolean always;
    private final double stimulusProbability;
    private final int spacingMin;
    private final int spacingMax;
    private final int windowMoves;
    private final int windowPings;
    private final int pongTimeoutTicks;
    private final SplittableRandom random;

    private int phase = IDLE;
    private boolean coin;
    private int pingId;
    private long startTick;
    private long startNanos;
    private long pongNanos;
    private int movesAfterPong;
    private int pongsAfterPong;
    private boolean response;
    private String responseKind;
    private int responseMoves;
    private volatile boolean stimulusActive;
    private boolean resyncWanted;
    private long nextRoundTick = Long.MIN_VALUE;
    private boolean scheduleNext = true;
    private final Round round = new Round();

    private long rounds;
    private long stimuli;
    private long aborted;

    public TotemProbe(CheckConfig config) {
        this.enabled = config.enabled();
        this.always = "always".equalsIgnoreCase(config.getString("mode", "suspects"));
        this.stimulusProbability = Math.max(0.05, Math.min(0.5, config.getDouble("stimulus-probability", 0.25)));
        this.spacingMin = Math.max(10, config.getInt("spacing-min-ticks", 30));
        this.spacingMax = Math.max(spacingMin, config.getInt("spacing-max-ticks", 60));
        this.windowMoves = Math.max(1, Math.min(4, config.getInt("window-moves", 3)));
        this.windowPings = Math.max(1, Math.min(4, config.getInt("window-pings", 3)));
        this.pongTimeoutTicks = Math.max(20, config.getInt("pong-timeout-ticks", 100));
        long seed = config.getInt("seed", 0);
        this.random = seed != 0 ? new SplittableRandom(seed) : new SplittableRandom(new SecureRandom().nextLong());
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean always() {
        return always;
    }

    public double stimulusProbability() {
        return stimulusProbability;
    }

    /**
     * Main thread, every server tick. Returns {@code 1} to start a stimulus round, {@code 0} to start
     * a placebo round, or {@code -1} for no new round. The caller then calls {@link #begin} with the
     * id of the probe ping it is about to send, and sends (stimulus first, then the ping).
     */
    public synchronized int poll(long serverTick, boolean eligible) {
        if (phase == SENT && serverTick - startTick > pongTimeoutTicks) {
            abortLocked();
        }
        if (phase != IDLE) {
            return -1;
        }
        if (scheduleNext) {
            scheduleNext = false;
            nextRoundTick = serverTick + spacingMin + random.nextInt(spacingMax - spacingMin + 1);
        }
        if (!enabled || !eligible || serverTick < nextRoundTick) {
            return -1;
        }
        return random.nextDouble() < stimulusProbability ? 1 : 0;
    }

    /** Main thread: the round decided by {@link #poll} starts; {@code id} is its ping. */
    public synchronized void begin(boolean stimulus, int id, long serverTick) {
        phase = SENT;
        coin = stimulus;
        pingId = id;
        startTick = serverTick;
        startNanos = System.nanoTime();
        movesAfterPong = 0;
        response = false;
        responseKind = null;
        responseMoves = -1;
        rounds++;
        if (stimulus) {
            stimuli++;
            stimulusActive = true;
        }
    }

    /**
     * Netty thread: a ping answer. The round's own answer opens the window; every later answer
     * counts toward closing it. Returns the finished round, or null.
     */
    public synchronized Round onPong(int id, long now) {
        if (phase == SENT && id == pingId) {
            phase = WINDOW;
            pongNanos = now;
            movesAfterPong = 0;
            pongsAfterPong = 0;
            return null;
        }
        if (phase == WINDOW && ++pongsAfterPong >= windowPings) {
            return finishLocked();
        }
        return null;
    }

    /** Netty thread: the client moved a totem into its offhand (click or hand swap). */
    public synchronized void onResponse(String kind) {
        if ((phase == SENT || phase == WINDOW) && !response) {
            response = true;
            responseKind = kind;
            responseMoves = phase == WINDOW ? movesAfterPong : -1;
        }
    }

    /** Netty thread: a movement packet. Returns the finished round, or null. */
    public synchronized Round onMove() {
        if (phase != WINDOW) {
            return null;
        }
        movesAfterPong++;
        if (movesAfterPong < windowMoves) {
            return null;
        }
        return finishLocked();
    }

    private Round finishLocked() {
        phase = IDLE;
        scheduleNext = true;
        if (coin) {
            resyncWanted = true;
        }
        round.stimulus = coin;
        round.response = response;
        round.kind = responseKind;
        round.responseMoves = responseMoves;
        round.pingMillis = (pongNanos - startNanos) / 1.0E6;
        return round;
    }

    /**
     * Any thread: something outside the experiment happened (a real totem pop, a teleport, a
     * container opening, a respawn). The round is dropped without an observation; these events do
     * not depend on the coin, so dropping keeps the test valid.
     */
    public synchronized void abort() {
        abortLocked();
    }

    private void abortLocked() {
        if (phase != IDLE) {
            aborted++;
            phase = IDLE;
            scheduleNext = true;
            if (coin) {
                resyncWanted = true;
            }
        }
    }

    /** Inventory clicks and hand swaps are cancelled while a stimulus is shown (see class doc). */
    public boolean cancelInventoryActions() {
        return stimulusActive;
    }

    /** Main thread: true once if the client's inventory must be re-sent now. */
    public synchronized boolean takeResync() {
        if (!resyncWanted) {
            return false;
        }
        resyncWanted = false;
        stimulusActive = false;
        return true;
    }

    public synchronized void clear() {
        abortLocked();
    }

    public synchronized long rounds() {
        return rounds;
    }

    public synchronized long stimuli() {
        return stimuli;
    }

    public synchronized long aborted() {
        return aborted;
    }
}
