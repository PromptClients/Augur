package dev.augur.check;

import dev.augur.config.CheckConfig;
import dev.augur.data.Actions;
import dev.augur.data.AttackRecord;
import dev.augur.data.FlyingContext;
import dev.augur.data.PlayerData;
import dev.augur.sim.PredictionResult;
import dev.augur.util.Json;

/**
 * Base class for every check. A check instance belongs to exactly one player and is only ever
 * invoked from that player's netty thread, so implementations may keep plain mutable state.
 *
 * <p>Violation level (VL) decays linearly over time ({@code decay-per-second}); a flag adds a
 * weight and becomes an <em>alert</em> once VL reaches {@code alert-vl}.</p>
 */
public abstract class Check {
    protected final PlayerData data;
    protected final CheckConfig config;
    protected final Json json = new Json();

    private final String name;
    private final String type;
    private final boolean enabled;
    private final double alertVl;
    private final double decayPerSecond;
    private final double maxVl;
    private final double punishVl;
    private boolean punished;

    private double vl;
    private long vlNanos;
    private int flags;

    protected Check(PlayerData data, String name, String type, CheckConfig config,
                    double defaultAlertVl, double defaultDecayPerSecond) {
        this.data = data;
        this.name = name;
        this.type = type;
        this.config = config;
        this.enabled = config.enabled();
        this.alertVl = config.alertVl(defaultAlertVl);
        this.decayPerSecond = config.decayPerSecond(defaultDecayPerSecond);
        this.maxVl = config.getDouble("max-vl", 100.0);
        this.punishVl = config.getDouble("punish-vl", 0.0);
    }

    // ---- hooks (all optional) ----

    /** Every movement packet, after player state has been updated. */
    public void onFlying(FlyingContext ctx) {
    }

    /** Immediately when an attack packet arrives. */
    public void onAttack(AttackRecord attack) {
    }

    /** On the first movement packet after an attack, which carries the post-attack rotation. */
    public void onAttackResolved(AttackRecord attack, FlyingContext ctx) {
    }

    /** Arm swing (click). {@code tick} counts client movement packets. */
    public void onSwing(long tick, long nanos) {
    }

    /** Velocity for this player passed through the encoder; {@code tagSeq} is the last ping sent before it. */
    public void onVelocitySent(double vx, double vy, double vz, long tagSeq) {
    }

    /** Something outside the check's model moved the player (explosion, teleport, respawn). */
    public void onReset() {
    }

    /** Movement prediction for this movement packet (runs before {@link #onFlying}). */
    public void onPrediction(PredictionResult result, FlyingContext ctx) {
    }

    /** USE_ITEM_ON arrived. */
    public void onPlace(Actions.Place place) {
    }

    /** USE_ITEM_ON resolved on the next movement packet (which carries the rotation used). */
    public void onPlaceResolved(Actions.Place place, FlyingContext ctx) {
    }

    /** PLAYER_DIGGING arrived. */
    public void onDig(Actions.Dig dig) {
    }

    /** PLAYER_DIGGING (start/finish) resolved on the next movement packet. */
    public void onDigResolved(Actions.Dig dig, FlyingContext ctx) {
    }

    /** USE_ITEM arrived. */
    public void onUseItem(Actions.Use use) {
    }

    /** USE_ITEM resolved on the next movement packet. */
    public void onUseResolved(Actions.Use use, FlyingContext ctx) {
    }

    /**
     * HELD_ITEM_CHANGE from the client.
     *
     * @param previous   the slot the client sent last (-1 if none yet)
     * @param serverEcho the server forced a slot change the client is now echoing back
     */
    public void onHeldSlot(int slot, int previous, boolean serverEcho) {
    }

    /** CLICK_WINDOW from the client. */
    public void onClick(Actions.Click click) {
    }

    /** CLOSE_WINDOW from the client. */
    public void onCloseWindow(int windowId) {
    }

    /** ENTITY_ACTION from the client; {@code duplicate} if it repeats the current sprint/sneak state. */
    public void onEntityAction(int action, boolean duplicate) {
    }

    /**
     * START_FALL_FLYING from the client. {@code elytraPossible}: the client could know of a usable
     * elytra in its chest slot; {@code grounded}: its last movement packet reported onGround;
     * {@code repeat}: it also sent one in this or the previous tick.
     */
    public void onStartFallFlying(boolean elytraPossible, boolean grounded, boolean repeat) {
    }

    /** PLAYER_ABILITIES from the client. */
    public void onAbilities(boolean flying) {
    }

    /** PONG for one of our transactions; {@code known} false if we never sent that id. */
    public void onPong(boolean known, boolean inOrder) {
    }

    /** TELEPORT_CONFIRM; {@code expected} false if no teleport was pending. */
    public void onTeleportConfirm(boolean expected) {
    }

    /**
     * The client answered a ping sent after a server teleport it has not confirmed yet, so it
     * processed the teleport without confirming it ({@code pending} teleports are unconfirmed).
     */
    public void onTeleportSkipped(int pending) {
    }

    /** A decoy-probe round finished (see {@link dev.augur.probe.DecoyProbe}). */
    public void onDecoyProbeRound(dev.augur.probe.DecoyProbe.Round round) {
    }

    /** A ghost-probe round finished (see {@link dev.augur.probe.GhostProbe}). */
    public void onGhostProbeRound(dev.augur.probe.GhostProbe.Round round) {
    }

    /** A totem-probe round finished (see {@link dev.augur.probe.TotemProbe}). */
    public void onTotemProbeRound(dev.augur.probe.TotemProbe.Round round) {
    }

    /** The server popped one of this player's totems (EntityStatus 35), tagged with transaction sequence. */
    public void onTotemPop(long seq) {
    }

    /** Non-attack entity interaction (INTERACT / INTERACT_AT). */
    public void onInteract(int entityId) {
    }

    /** Any inbound packet of interest, in stream order, for packet-order analysis. */
    public void onPacketOrder(int kind) {
    }

    /**
     * KEEP_ALIVE reply. {@code precedingPingSeq} is the last transaction sent before that keepalive
     * (-1 if the id is unknown): the client has received every ping up to it.
     */
    public void onKeepAlive(long precedingPingSeq) {
    }

    /** VEHICLE_MOVE from the client (it controls a vehicle of entity type {@code vehicleType}, or null). */
    public void onVehicleMove(double x, double y, double z, String vehicleType) {
    }

    /** The server moved the player's vehicle (correction / teleport). */
    public void onVehicleTeleport() {
    }

    /** START_RIDING_JUMP with the client's jump-bar power (0-100). */
    public void onRidingJump(int power) {
    }

    /** The server sent a velocity for the player's vehicle (knockback on the mount). */
    public void onVehicleVelocity() {
    }

    /** Inbound PLAY packets counted over the last ~second. */
    public void onInboundRate(int packets, long elapsedNanos) {
    }

    /** Server truth (main thread, relayed): an attack was processed while this player blocked with a shield. */
    public void onBlockingAttack(int targetId, int usedTicks) {
    }

    /**
     * Server truth (main thread, relayed): a fish bit this player's hook. {@code seq} is the last
     * transaction sent before the bite reached the client.
     */
    public void onFishBite(long seq) {
    }

    /** Server truth (main thread, relayed): break progress per tick for a START_DESTROY at x/y/z. */
    public void onBreakSpeed(int x, int y, int z, float speed, boolean reliable) {
    }

    // ---- violation handling ----

    protected final void flag(double weight, String detailsJson) {
        long now = System.nanoTime();
        vl = Math.min(maxVl, decayed(now) + weight);
        vlNanos = now;
        flags++;
        data.sink().violation(data, this, vl, vl >= alertVl, detailsJson);
        if (punishVl > 0.0 && vl >= punishVl && !punished) {
            punished = true;
            data.requestPunish(name + "/" + type);
        } else if (punished && vl < punishVl * 0.5) {
            punished = false;
        }
    }

    /** Lowers VL immediately (e.g. after strong evidence of legitimate behaviour). */
    protected final void reward(double amount) {
        long now = System.nanoTime();
        vl = Math.max(0.0, decayed(now) - amount);
        vlNanos = now;
    }

    private double decayed(long now) {
        if (vlNanos == 0L || vl <= 0.0) {
            return Math.max(0.0, vl);
        }
        double seconds = (now - vlNanos) / 1.0E9;
        return Math.max(0.0, vl - decayPerSecond * seconds);
    }

    protected final boolean telemetryEnabled() {
        return data.sink().telemetryEnabled();
    }

    protected final void telemetry(String detailsJson) {
        data.sink().telemetry(data, name + "/" + type, detailsJson);
    }

    /** Current VL including decay. Safe to call from any thread (read-only, may be slightly stale). */
    public final double vl() {
        return decayed(System.nanoTime());
    }

    public final int flagCount() {
        return flags;
    }

    public final String name() {
        return name;
    }

    public final String type() {
        return type;
    }

    public final boolean enabled() {
        return enabled;
    }

    public final double alertVl() {
        return alertVl;
    }
}
