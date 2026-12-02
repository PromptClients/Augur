package dev.augur.data;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import dev.augur.alert.AlertSink;
import dev.augur.check.Check;
import dev.augur.check.CheckRegistry;
import dev.augur.config.AugurConfig;
import dev.augur.data.ring.LongRing;
import dev.augur.sim.ClientState;
import dev.augur.sim.PredictionContext;
import dev.augur.sim.PredictionEngine;
import dev.augur.sim.PredictionResult;
import dev.augur.util.MathUtil;
import dev.augur.util.SensitivityEstimator;
import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import java.util.UUID;

/**
 * Everything Augur knows about one connected player.
 *
 * <p><b>Threading.</b> All {@code handle*}/{@code on*} packet methods run on the player's netty
 * event loop (PacketEvents delivers both inbound decode and outbound encode there), so this
 * state needs no locking. The main thread only writes the {@code volatile} Bukkit-derived
 * caches in {@link #refreshBukkitState} and calls {@link #sendTransaction}.</p>
 */
public final class PlayerData {
    public final UUID uuid;
    public final String name;
    private final User user;
    private final AlertSink sink;

    public final TransactionTracker transactions = new TransactionTracker();
    public final EntityTracker entities = new EntityTracker();
    public final TickHistory history = new TickHistory();
    public final LongRing clickTicks = new LongRing(TickHistory.CAPACITY);
    public final LongRing clickNanos = new LongRing(TickHistory.CAPACITY);
    public final SensitivityEstimator sensitivity = new SensitivityEstimator(TickHistory.CAPACITY);
    /** The world as this player's client sees it. */
    public final ClientWorld world = new ClientWorld();
    /** Latency-compensated attributes / effects / abilities. */
    public final ClientState clientState = new ClientState();

    private final Check[] checks;
    private final FlyingContext ctx = new FlyingContext();
    private final AttackRecord[] attacks = new AttackRecord[8];
    private int attackCount;
    private final Actions.Place[] places = new Actions.Place[8];
    private int placeCount;
    private final Actions.Dig[] digs = new Actions.Dig[8];
    private int digCount;
    private final Actions.Use[] uses = new Actions.Use[4];
    private int useCount;
    private final Actions.Click click = new Actions.Click();

    // ---- entity visibility: every entity id the server sent, tagged by transaction ----
    public static final int ENTITY_VISIBLE = 0;
    /** Never sent to this client (and we saw the login, so we would have seen it). */
    public static final int ENTITY_UNKNOWN = 1;
    /** Sent, but the client cannot have processed the spawn yet. */
    public static final int ENTITY_NOT_YET = 2;
    /** The client processed its removal a while ago. */
    public static final int ENTITY_REMOVED = 3;
    private final Int2LongOpenHashMap entitySpawnSeq = new Int2LongOpenHashMap();
    private final Int2LongOpenHashMap entityDestroySeq = new Int2LongOpenHashMap();
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<String> entityTypes =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
    private boolean joinObserved;
    private int vehicleId = -1;

    // ---- keepalives (answered on the client's netty thread, pings on its main thread) ----
    private final long[] keepAliveIds = new long[16];
    private final long[] keepAliveSeq = new long[16];
    private int keepAliveNext;

    // ---- open container as the client sees it ----
    private final int[] containerItems = new int[256];
    private int containerSize;
    private long containerOpenSeq = -1;
    private int containerMenuType = SlotLayout.UNKNOWN;
    private long containerVisibleNanos;
    private int previousWindowId = -1;
    private boolean containerClicked;

    // ---- inbound packet rate ----
    private long inboundWindowStart;
    private int inboundCount;
    private long lastInventoryActivityTick = Long.MIN_VALUE / 2;
    /** Mining: swings between START and STOP (and 5 ticks of destroy delay after) are not clicks. */
    private boolean miningActive;
    private long miningUntilTick = Long.MIN_VALUE / 2;
    private boolean swingIsClick;
    private long digSpeedChangedTick = Long.MIN_VALUE / 2;
    /** Main thread: server tick at which a shield cooldown was last active. */
    public int shieldCooldownTick = Integer.MIN_VALUE / 2;
    private volatile double cachedRttMillis;
    private int pongCounter;
    private volatile String kickRequest;
    private volatile String punishRequest;

    private final PredictionEngine engine;
    private final PredictionContext pctx = new PredictionContext();
    private final boolean predictionEnabled;

    // ---- movement state (netty thread) ----
    private long tick;
    private boolean hasPosition;
    private double x;
    private double y;
    private double z;
    private double prevX;
    private double prevY;
    private double prevZ;
    private float yaw;
    private float pitch;
    private double deltaYaw;
    private double deltaPitch;
    private boolean lastPacketHadRotation;
    private boolean lastPacketHadPosition = true;
    private boolean rotationInitialised;
    private boolean onGround;
    private boolean sprinting;
    private boolean sneaking;
    private boolean sneakingPrevTick;
    private long sprintChangedTick = Long.MIN_VALUE / 2;
    private long sneakChangedTick = Long.MIN_VALUE / 2;
    private int pendingServerTeleports;
    private boolean teleportConfirmed;
    /** Relative-axis bits (1 x, 2 y, 4 z) of teleports not yet confirmed, oldest first. */
    private final int[] teleportRelative = new int[16];
    /** Transaction sequence sent before each pending teleport (pings after it have a higher one). */
    private final long[] teleportSeq = new long[16];
    private boolean teleportSkipReported;
    private int teleportHead;
    /** Relative axes of the teleport the client last confirmed. */
    private int confirmedRelative;
    /** The stored rotation came from a teleport answer (see FlyingContext.afterTeleportRotation). */
    private boolean rotationFromTeleport;
    private float regularYaw = Float.NaN;
    private float regularPitch = Float.NaN;
    private int attacksSinceFlying;
    private int swingsSinceFlying;
    private int heldSlot;
    private int lastClientSlot = -1;
    private int serverSlotEcho = -1;
    private long slotChangedTick = Long.MIN_VALUE / 2;
    /**
     * Vanilla compares the main-hand item once per tick ({@code Player.tick}, after the tick's
     * attacks), on the client and on the server alike, and only an item change found there resets
     * the attack strength ticker or swaps the attack attributes. So only the slot held at the end
     * of a tick counts: a switch away and back inside one tick changes nothing.
     */
    private int tickEndSlot = -1;
    private long tickEndSlotChangedTick = Long.MIN_VALUE / 2;
    private long serverSlotChangedTick = Long.MIN_VALUE / 2;
    private int slotPacketsSinceFlying;
    private boolean clientFlying;

    // ---- fall flying (elytra) as the client sees it ----
    /** The client's own fall-flying flag (set by its START packet, replaced by server metadata). */
    private boolean glideLocal;
    /** Server metadata clearing / setting the flag, tagged with the last ping sent before it. */
    private long glideOffTag = -1L;
    private long glideOnTag = -1L;
    /** A START raced a pending clear: either state until this tick. */
    private long glideUncertainUntil = Long.MIN_VALUE / 2;
    private boolean glideStartThisTick;
    private int lastGlideMode;
    private long lastTickAcked;
    // Firework rockets spawned at the player (possible elytra boosts).
    private final int[] rocketIds = new int[8];
    private final long[] rocketSpawnSeq = new long[8];
    private final long[] rocketDestroySeq = new long[8];
    private int rocketCount;

    // ---- combat state ----
    /** Client tick counter value when the attack strength ticker was last reset. */
    private long strengthResetTick = Long.MIN_VALUE / 2;
    private boolean actionThisTick;

    // ---- item use ----
    private boolean useActive;
    private long useStartTick = Long.MIN_VALUE / 2;

    // ---- riptide (0.10.0) ----
    /** Main thread: spin-attack strength of the main-hand / offhand item (0 = not a usable riptide trident). */
    private volatile float riptideMain;
    private volatile float riptideOff;
    /** Main thread: last time the player's feet or head cell was rained on ({@code Level.isRainingAt}). */
    private volatile long rainedOnNanos = Long.MIN_VALUE / 2;
    /** Strength of a riptide release in the current tick, for the movement packet that ends it. */
    private float riptidePending;
    /** Tick of the last riptide boost the engine applied (spin-attack pose and bounce window). */
    private long riptideBoostTick = Long.MIN_VALUE / 2;
    /** Last tick a 0.6-high pose (eye height 0.4) was possible: swimming, crawling, spin, gliding. */
    private long lowPoseTick = Long.MIN_VALUE / 2;

    // ---- inventory ----
    private int openWindowId = -1;
    private boolean inventoryOpenGuess;
    private long lastClickTick = Long.MIN_VALUE / 2;

    // ---- velocity events for the prediction engine ----
    private static final int MAX_VEL = 8;
    private final double[] evX = new double[MAX_VEL];
    private final double[] evY = new double[MAX_VEL];
    private final double[] evZ = new double[MAX_VEL];
    private final int[] evMode = new int[MAX_VEL];
    private final long[] evTag = new long[MAX_VEL];
    private final int[] evSlot = new int[PredictionContext.MAX_VELOCITIES];
    private int evCount;

    /** A gap this long between movement packets means the client ticked without sending one. */
    private static final long IDLE_GAP_NANOS = 85_000_000L;
    /** How long a knocked-back entity's motion is treated as knockback-driven. */
    private static final long KNOCKBACK_TICKS = 8L;
    private long lastFlyingNanos;
    private long lastIdleTick = Long.MIN_VALUE / 2;

    private long lastDisengagedTick = Long.MIN_VALUE / 2;
    private final double engagementDistance;
    private final double engagementAngle;

    private int combatTargetId = -1;
    private long lastAttackTick = Long.MIN_VALUE / 2;

    // ---- Bukkit-derived caches (written on the main thread) ----
    private volatile boolean exempt;
    private volatile boolean exemptMovement;
    private volatile String exemptReason;
    private volatile double movementSpeed = 0.1;
    private volatile boolean serverSprinting;
    private volatile double blockFriction = 0.6;
    private volatile double entityReach = 3.0;
    private volatile double attackSpeed = 4.0;
    private volatile int knockbackLevel;
    private volatile boolean handRaised;
    /** Server truth at the last tick end: ticks left of the active item use, its hand, a usable elytra. */
    private volatile int serverUseRemaining;
    private volatile boolean serverUseMainHand = true;
    private volatile boolean elytraUsable;
    private volatile long elytraUsableNanos = Long.MIN_VALUE / 2;
    /** Last tick end at which an elytra was held (a right-click can only equip a held elytra). */
    private volatile long elytraInHandNanos = Long.MIN_VALUE / 2;
    /** Last SET_SLOT / WINDOW_ITEMS for the player's own inventory (the server changed held items). */
    private long playerInventoryUpdateNanos = Long.MIN_VALUE / 2;
    /** Hand of the use the client started last, and whether it ended (release, main-hand slot change) since. */
    private boolean useHandMain = true;
    private boolean useEnded = true;
    private long useArrivalNanos = Long.MIN_VALUE / 2;
    private long lastUseItemTick = Long.MIN_VALUE / 2;
    private long lastFallFlyingStartTick = Long.MIN_VALUE / 2;
    private volatile int foodLevel = 20;
    private volatile int testEntityId = -1;

    private final dev.augur.util.Json guardJson = new dev.augur.util.Json();

    private dev.augur.util.Json json() {
        return guardJson;
    }

    /** Mitigation verdicts for the packet being handled (netty thread). */
    public final dev.augur.guard.Guard guard;
    /** Tick of the last movement the engine could not explain by at least the guard's offset. */
    private long unexplainedMoveTick = Long.MIN_VALUE / 2;
    private double unexplainedMoveOffset;

    /** Simulation flagged this tick's movement; attacks from it are refused (Guard "move"). */
    public void markUnexplainedMove(double offset) {
        if (offset >= guard.moveOffset) {
            unexplainedMoveTick = tick;
            unexplainedMoveOffset = offset;
        }
    }

    public PlayerData(UUID uuid, String name, User user, AugurConfig config, AlertSink sink) {
        this.uuid = uuid;
        this.name = name;
        this.user = user;
        this.sink = sink;
        for (int i = 0; i < attacks.length; i++) {
            attacks[i] = new AttackRecord();
        }
        for (int i = 0; i < places.length; i++) {
            places[i] = new Actions.Place();
        }
        for (int i = 0; i < digs.length; i++) {
            digs[i] = new Actions.Dig();
        }
        for (int i = 0; i < uses.length; i++) {
            uses[i] = new Actions.Use();
        }
        entitySpawnSeq.defaultReturnValue(-1L);
        entityDestroySeq.defaultReturnValue(-1L);
        java.util.Arrays.fill(keepAliveSeq, -1L);
        this.engagementDistance = config.check("autoclicker").getDouble("engagement-distance", 4.0);
        this.engagementAngle = config.check("autoclicker").getDouble("engagement-angle", 60.0);
        this.predictionEnabled = config.check("simulation").enabled();
        this.engine = new PredictionEngine(config.check("simulation").getDouble("threshold", 0.003));
        this.engine.setPushTolerance(config.check("simulation").getDouble("push-tolerance", 0.01));
        this.mobPushes = config.check("simulation").getBoolean("mob-pushes", true);
        this.fluidPhysics = config.check("simulation").getBoolean("fluid-physics", true);
        this.aimProbe = new dev.augur.probe.AimProbe(config.check("probe-aim"));
        this.aimProbeCombatTicks = config.check("probe-aim").getInt("combat-ticks", 60);
        this.aimProbeSuspectTicks = config.check("probe-aim").getInt("suspect-ticks", 6000);
        this.oreProbe = new dev.augur.probe.OreProbe(config.check("probe-ore"));
        this.totemProbe = new dev.augur.probe.TotemProbe(config.check("probe-totem"));
        this.decoyProbe = new dev.augur.probe.DecoyProbe(config.check("probe-decoy"),
                dev.augur.world.NmsEntityIds::next);
        this.ghostProbe = new dev.augur.probe.GhostProbe(config.check("probe-ghost"),
                dev.augur.world.NmsEntityIds::next);
        this.ghostClearAngle = Math.max(10.0, config.check("probe-ghost").getDouble("clear-angle-degrees", 30.0));
        this.lagSuspectExcessMs = Math.max(100.0, config.check("probe-decoy").getDouble("lag-suspect-excess-ms", 250.0));
        this.lagSuspectTicks = Math.round(Math.max(10.0, config.check("probe-decoy").getDouble("lag-suspect-seconds", 300.0)) * 20.0);
        this.guard = new dev.augur.guard.Guard(config.check("guard"));
        this.totemSuspectNanos = (long) (config.check("probe-totem").getDouble("suspect-seconds", 600.0) * 1.0E9);
        this.checks = CheckRegistry.create(this, config);
    }

    // =====================================================================================
    // Totems: inventory state sampled on the main thread, and the totem probe
    // =====================================================================================

    /** Decoy players behind the player's back (see {@link dev.augur.probe.DecoyProbe}). */
    public final dev.augur.probe.DecoyProbe decoyProbe;
    /** 0.14.0: living mobs are push candidates (config simulation.mob-pushes; false = players only). */
    private final boolean mobPushes;
    /** Invisible ghosts in front of the player (0.14.0, see {@link dev.augur.probe.GhostProbe}). */
    public final dev.augur.probe.GhostProbe ghostProbe;
    private final double ghostClearAngle;
    /** Ghosts "sent" without a client (unit tests). */
    public final java.util.ArrayList<dev.augur.probe.GhostProbe.Spec> testGhosts = new java.util.ArrayList<>();
    /** Decoys "sent" without a client (unit tests). */
    public final java.util.ArrayList<dev.augur.probe.DecoyProbe.Spec> testDecoys = new java.util.ArrayList<>();
    private final dev.augur.sim.CollisionSpace decoySpace = new dev.augur.sim.CollisionSpace();
    private final dev.augur.world.RayCaster decoyRay = new dev.augur.world.RayCaster();

    /** Fake-empty-offhand rounds (see {@link dev.augur.probe.TotemProbe}). */
    public final dev.augur.probe.TotemProbe totemProbe;
    /** Totem-probe rounds started without a client (unit tests): ping id, 1 = stimulus / 0 = placebo. */
    public final java.util.ArrayList<int[]> testTotemRounds = new java.util.ArrayList<>();
    private final long totemSuspectNanos;
    private volatile long totemSuspectUntilNanos = Long.MIN_VALUE / 2;
    private volatile int hotbarTotemMask;
    private volatile boolean offhandTotem;
    private volatile int storageTotems;
    private volatile boolean ownInventoryOnly;

    /** Main thread, every tick: where the player's totems are (server state). */
    public void setTotemState(int hotbarMask, boolean offhand, int storage, boolean ownInventory) {
        this.hotbarTotemMask = hotbarMask;
        this.offhandTotem = offhand;
        this.storageTotems = storage;
        this.ownInventoryOnly = ownInventory;
    }

    private volatile int hotbarBlockMask;
    private volatile boolean offhandBlock;
    private volatile boolean blocksSampled;

    /** Main thread, every tick: which hotbar slots (and the offhand) hold block items. */
    public void setBlockItems(int hotbarMask, boolean offhand) {
        this.hotbarBlockMask = hotbarMask;
        this.offhandBlock = offhand;
        this.blocksSampled = true;
    }

    /**
     * Whether a placement with this hand can put a block into the world on the client. Using an end
     * crystal, a bucket or any other item on a block predicts no block; before the first sample
     * (unit tests) every placement counts.
     */
    private boolean blockInHand(boolean mainHand) {
        if (!blocksSampled) {
            return true;
        }
        return mainHand ? heldSlot >= 0 && heldSlot < 9 && (hotbarBlockMask & (1 << heldSlot)) != 0 : offhandBlock;
    }

    /** The hotbar slot (0-8) held a totem of undying at the last main-thread sample. */
    public boolean hotbarTotem(int slot) {
        return slot >= 0 && slot < 9 && (hotbarTotemMask & (1 << slot)) != 0;
    }

    public boolean mainHandTotem() {
        return hotbarTotem(heldSlot) || tick - claimedMainTotemTick <= 1;
    }

    private long claimedMainTotemTick = Long.MIN_VALUE / 2;

    /** The client's own click put a totem into its held hotbar slot (netty thread). */
    public void claimMainHandTotem() {
        claimedMainTotemTick = tick;
    }

    /**
     * Probe/Totem in its default mode only probes players an automation check has alerted on (or
     * AutoTotem/Reaction has any violation for): inventory, totem, crystal and combat automation
     * usually come together in one client.
     */
    public boolean totemSuspect() {
        return System.nanoTime() < totemSuspectUntilNanos;
    }

    private void refreshTotemSuspect() {
        for (Check check : checks) {
            String n = check.name();
            if (!check.enabled()) {
                continue;
            }
            boolean automation = n.equals("AutoTotem") || n.equals("Inventory") || n.equals("ChestStealer")
                    || n.equals("AutoCrystal") || n.equals("Place") || n.equals("Aim") || n.equals("AutoClicker")
                    || n.equals("TriggerBot") || n.equals("MultiAura") || n.equals("Input") || n.equals("HotbarMacro")
                    || n.equals("AttributeSwap");
            if (automation && (check.vl() >= check.alertVl() || (n.equals("AutoTotem") && check.vl() > 0.0))) {
                totemSuspectUntilNanos = System.nanoTime() + totemSuspectNanos;
                return;
            }
        }
    }

    /**
     * Main thread, every tick: runs the totem probe's rounds. Returns true if the client's inventory
     * must be re-sent now (the caller does it with Bukkit's {@code updateInventory}).
     */
    public boolean tickTotemProbe(long serverTick, boolean survival) {
        if (totemProbe.takeResync()) {
            return true;
        }
        if (!totemProbe.enabled()) {
            return false;
        }
        boolean eligible = (user == null || user.getEncoderState() == ConnectionState.PLAY) && !exempt && survival
                && hasPosition && offhandTotem && storageTotems >= 1 && ownInventoryOnly
                && (totemProbe.always() || totemSuspect());
        int decision = totemProbe.poll(serverTick, eligible);
        if (decision < 0) {
            return false;
        }
        int id = transactions.nextProbeId();
        if (id == 0) {
            return false;
        }
        totemProbe.begin(decision == 1, id, serverTick);
        if (user == null) {
            testTotemRounds.add(new int[] {id, decision});  // unit tests: no client to send to
            return false;
        }
        if (decision == 1) {
            // Inventory slot 40 (the offhand) of the client's own inventory, outside any menu: the
            // container state id is not touched, so later clicks stay in sync.
            user.sendPacket(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot(
                    -2, 0, 40, com.github.retrooper.packetevents.protocol.item.ItemStack.EMPTY));
        }
        user.sendPacket(new WrapperPlayServerPing(id));
        return false;
    }

    // ---- decoy probe (0.10.0) ----

    private final dev.augur.probe.DecoyProbe.Sender decoySender = new dev.augur.probe.DecoyProbe.Sender() {
        @Override
        public void spawn(dev.augur.probe.DecoyProbe.Spec d) {
            if (user == null) {
                testDecoys.add(d);
                return;
            }
            // Silently: Augur's own outgoing listeners must not track the decoy as an entity.
            if (d.kind == dev.augur.probe.DecoyProbe.FIREBALL) {
                user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity(
                        d.entityId, java.util.Optional.of(d.uuid), com.github.retrooper.packetevents.protocol.entity.type.EntityTypes.FIREBALL,
                        new com.github.retrooper.packetevents.util.Vector3d(d.x, d.y, d.z), 0.0F, d.yaw, d.yaw, 0,
                        java.util.Optional.of(new com.github.retrooper.packetevents.util.Vector3d(d.vx, d.vy, d.vz))));
                return;
            }
            var profile = new com.github.retrooper.packetevents.protocol.player.UserProfile(d.uuid, d.name);
            var info = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                    profile, false, d.latency, com.github.retrooper.packetevents.protocol.player.GameMode.SURVIVAL, null, null);
            user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate(
                    java.util.EnumSet.of(
                            com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                            com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_GAME_MODE,
                            com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
                            com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY),
                    info));
            user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity(
                    d.entityId, java.util.Optional.of(d.uuid), com.github.retrooper.packetevents.protocol.entity.type.EntityTypes.PLAYER,
                    new com.github.retrooper.packetevents.util.Vector3d(d.x, d.y, d.z), 0.0F, d.yaw, d.yaw, 0,
                    java.util.Optional.empty()));
        }

        @Override
        public void remove(dev.augur.probe.DecoyProbe.Spec d) {
            if (user == null || user.getEncoderState() != ConnectionState.PLAY) {
                return;
            }
            user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities(d.entityId));
            if (d.kind == dev.augur.probe.DecoyProbe.PLAYER) {
                user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove(d.uuid));
            }
        }
    };

    // ---- ghost probe (0.14.0) ----

    private final dev.augur.probe.GhostProbe.Sender ghostSender = new dev.augur.probe.GhostProbe.Sender() {
        @Override
        public void spawn(dev.augur.probe.GhostProbe.Spec g) {
            if (user == null) {
                testGhosts.add(g);
                return;
            }
            var profile = new com.github.retrooper.packetevents.protocol.player.UserProfile(g.uuid, g.name);
            var info = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                    profile, false, g.latency, com.github.retrooper.packetevents.protocol.player.GameMode.SURVIVAL, null, null);
            // One bundle: the client handles the spawn and the invisibility flag in the same task,
            // so no frame ever draws the ghost. Silently: Augur's own listeners must not track it.
            user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBundle());
            user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate(
                    java.util.EnumSet.of(
                            com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                            com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_GAME_MODE,
                            com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
                            com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY),
                    info));
            user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity(
                    g.entityId, java.util.Optional.of(g.uuid), com.github.retrooper.packetevents.protocol.entity.type.EntityTypes.PLAYER,
                    new com.github.retrooper.packetevents.util.Vector3d(g.x, g.y, g.z), 0.0F, g.yaw, g.yaw, 0,
                    java.util.Optional.empty()));
            user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata(
                    g.entityId, java.util.List.of(new com.github.retrooper.packetevents.protocol.entity.data.EntityData<>(0,
                            com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes.BYTE, (byte) 0x20))));
            user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBundle());
        }

        @Override
        public void remove(dev.augur.probe.GhostProbe.Spec g) {
            if (user == null || user.getEncoderState() != ConnectionState.PLAY) {
                return;
            }
            user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities(g.entityId));
            user.sendPacketSilently(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove(g.uuid));
        }
    };

    /** Probe/Ghost runs for everyone eligible by default (nothing is visible); {@code suspects} mode: aim suspects. */
    private void tickGhostProbe() {
        dev.augur.probe.GhostProbe.Round round = ghostProbe.onMove(x, z, yaw);
        if (round != null) {
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onGhostProbeRound(round);
                }
            }
        }
        int mode = clientState.latest().gameMode();
        boolean suspect = tick < aimSuspectUntil;
        boolean eligible = (user == null || user.getEncoderState() == ConnectionState.PLAY) && !exempt && hasPosition
                && (mode == 0 || mode == 2) && !clientFlying && vehicleId < 0 && openWindowId < 0
                && lastGlideMode == dev.augur.sim.PredictionContext.GLIDE_NONE && decoyProbe.idle()
                && (ghostProbe.always() || suspect);
        ghostProbe.maybeStart(tick, eligible, suspect, x, y, z, yaw,
                (gx, gy, gz) -> decoySpotOk(gx, gy, gz, dev.augur.probe.DecoyProbe.PLAYER), this::ghostBearingClear,
                transactions::sentSeq, ghostSender);
    }

    /** No other entity within 8 blocks stands within {@code clear-angle-degrees} of this bearing (a human may aim there). */
    private boolean ghostBearingClear(double bearing) {
        for (int i = 0; i < entities.size(); i++) {
            TrackedEntity e = entities.at(i);
            if (e.id == selfEntityId() || !e.hasView() || "item".equals(e.type) || "experience_orb".equals(e.type)
                    || dev.augur.world.EntitySizes.clientSimulated(e.type)) {
                continue;
            }
            double dx = e.viewX() - x;
            double dz = e.viewZ() - z;
            if (dx * dx + dz * dz > 64.0) {
                continue;
            }
            double b = Math.toDegrees(Math.atan2(-dx, dz));
            if (Math.abs(dev.augur.probe.DecoyProbe.wrap(b - bearing)) < ghostClearAngle) {
                return false;
            }
        }
        return true;
    }

    /** Probe/Decoy in its default mode probes everyone eligible; in {@code suspects} mode, aim suspects. */
    private void tickDecoyProbe() {
        dev.augur.probe.DecoyProbe.Round round = decoyProbe.onMove(yaw);
        if (round != null) {
            dispatchDecoyRound(round);
        }
        int mode = clientState.latest().gameMode();
        double speed = Math.hypot(x - prevX, z - prevZ);
        boolean lagSuspect = tick < lagSuspectUntil;
        boolean eligible = (user == null || user.getEncoderState() == ConnectionState.PLAY) && !exempt && hasPosition
                && (mode == 0 || mode == 2) && !clientFlying && speed < 0.6 && lastGlideMode == dev.augur.sim.PredictionContext.GLIDE_NONE
                && (decoyProbe.always() || tick < aimSuspectUntil || lagSuspect) && ghostProbe.idle();
        // Lag rounds only with no real player within 6.5 blocks: a fake lag would already hold.
        boolean lagAllowed = !entities.anyPlayerNear(x, y, z, 6.5, 3.0);
        decoyProbe.maybeStart(tick, eligible, tick < aimSuspectUntil || lagSuspect, lagSuspect, lagAllowed, x, y, z, yaw,
                this::decoySpotOk, transactions::sentSeq, decoySender);
    }

    /**
     * A decoy spot: the player box there is free of blocks in both world views, stands within one
     * block of a floor, and a ray from the eye to its chest hits no block.
     */
    private boolean decoySpotOk(double dx, double dy, double dz, int kind) {
        BlockTable table = BlockTable.get();
        if (table.size() <= 1) {
            return false;
        }
        boolean fireball = kind == dev.augur.probe.DecoyProbe.FIREBALL;
        double hw = fireball ? 0.5 : 0.3;
        double top = fireball ? 1.0 : 1.8;
        for (int v = 0; v < 2; v++) {
            decoySpace.gather(world, table, v == 1, dx - 1.5, dy - 2.0, dz - 1.5, dx + 1.5, dy + 3.0, dz + 1.5,
                    dx - 1.0, dy - 1.0, dz - 1.0, dx + 1.0, dy + 2.5, dz + 1.0);
            if (decoySpace.unloaded
                    || !decoySpace.noCollision(dx - hw, dy + 1.0E-4, dz - hw, dx + hw, dy + top, dz + hw)
                    || (!fireball && decoySpace.noCollision(dx - hw, dy - 1.0, dz - hw, dx + hw, dy - 1.0E-4, dz + hw))) {
                return false;
            }
        }
        double ex = x;
        double ey = y + (sneaking ? 1.27 : 1.62) * eyeScale();
        double ez = z;
        double tx = dx - ex;
        double ty = dy + (fireball ? 0.5 : 1.2) - ey;
        double tz = dz - ez;
        double len = Math.sqrt(tx * tx + ty * ty + tz * tz);
        if (len < 1.0E-6) {
            return false;
        }
        for (int v = 0; v < 2; v++) {
            double hit = decoyRay.clip(world, table, v == 1, ex, ey, ez, tx / len, ty / len, tz / len, len);
            if (hit >= 0.0 || decoyRay.hitUnloaded) {
                return false;
            }
        }
        return true;
    }

    private void dispatchDecoyRound(dev.augur.probe.DecoyProbe.Round r) {
        for (Check check : checks) {
            if (check.enabled()) {
                check.onDecoyProbeRound(r);
            }
        }
    }

    private void dispatchTotemRound(dev.augur.probe.TotemProbe.Round r) {
        for (Check check : checks) {
            if (check.enabled()) {
                check.onTotemProbeRound(r);
            }
        }
    }

    // =====================================================================================
    // Probes (randomized experiments, see dev.augur.probe)
    // =====================================================================================

    /** Sideways shifts of the combat opponent in this player's packets. */
    public final dev.augur.probe.AimProbe aimProbe;
    private final int aimProbeCombatTicks;
    private final int aimProbeSuspectTicks;
    /** Hidden decoy ores, a random fraction of them sent to this player's client. */
    public final dev.augur.probe.OreProbe oreProbe;
    /** Block changes Augur sent itself, without a client (unit tests): x, y, z, id. */
    public final java.util.ArrayList<int[]> testSentBlocks = new java.util.ArrayList<>();
    private final it.unimi.dsi.fastutil.ints.IntArrayList deferredBlocks = new it.unimi.dsi.fastutil.ints.IntArrayList();
    /** Sends a block change now (only between packets: it re-enters the outbound handler). */
    public final dev.augur.probe.OreProbe.BlockSender blockSender = this::sendBlockChange;
    /** Queues a block change for the next inbound movement packet (safe inside the outbound handler). */
    public final dev.augur.probe.OreProbe.BlockSender deferredBlockSender = (bx, by, bz, id) -> {
        deferredBlocks.add(bx);
        deferredBlocks.add(by);
        deferredBlocks.add(bz);
        deferredBlocks.add(id);
    };

    /**
     * Sends a transaction ping right behind a shifted packet (netty thread, after that packet was
     * written): its answer proves the shift was processed, so the probe window starts exactly then.
     */
    public void sendProbeTransaction() {
        if (user == null || user.getEncoderState() != ConnectionState.PLAY) {
            return;
        }
        int id = transactions.nextProbeId();
        if (id != 0) {
            user.sendPacket(new WrapperPlayServerPing(id));
        }
    }

    /**
     * Probe/Aim in its default mode only probes players another aim or combat-automation check has
     * alerted on (it confirms with a bound the others do not have): until this tick. Reach, Hitbox
     * and WallHit do not count, since the probe itself changes what they measure.
     */
    private long aimSuspectUntil = Long.MIN_VALUE / 2;
    /** 0.11.0: answers were held back near another player (Probe/Lag rounds); movement ticks. */
    private long lagSuspectUntil = Long.MIN_VALUE / 2;
    private final double lagSuspectExcessMs;
    private final long lagSuspectTicks;
    private long aimSuspectTick = Long.MIN_VALUE / 2;

    public boolean aimSuspect() {
        return tick < aimSuspectUntil;
    }

    private void refreshAimSuspect() {
        if (tick - aimSuspectTick < 20) {
            return;
        }
        aimSuspectTick = tick;
        for (Check check : checks) {
            String n = check.name();
            if (check.enabled() && check.vl() >= check.alertVl() && (n.equals("Aim") || n.equals("AutoClicker")
                    || n.equals("TriggerBot") || n.equals("MultiAura") || n.equals("NoSwing") || n.equals("Input"))) {
                aimSuspectUntil = tick + aimProbeSuspectTicks;
                break;
            }
        }
    }

    /** Whether the aim probe may shift entity {@code id} for this player right now. */
    public boolean aimProbing(int id) {
        return aimProbe.enabled() && id == combatTargetId && ticksSinceAttack() <= aimProbeCombatTicks
                && !exempt && clientState.latest().gameMode() != 3 && (aimProbe.always() || aimSuspect());
    }

    private void sendBlockChange(int bx, int by, int bz, int id) {
        if (user == null) {
            testSentBlocks.add(new int[] {bx, by, bz, id});
            world.setBlock(bx, by, bz, id, transactions.sentSeq());
            return;
        }
        if (user.getEncoderState() != ConnectionState.PLAY) {
            return;
        }
        user.sendPacket(new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange(
                new com.github.retrooper.packetevents.util.Vector3i(bx, by, bz), id));
    }

    private void flushDeferredBlocks() {
        if (deferredBlocks.isEmpty()) {
            return;
        }
        int[] q = deferredBlocks.toIntArray();
        deferredBlocks.clear();
        for (int i = 0; i + 3 < q.length; i += 4) {
            sendBlockChange(q[i], q[i + 1], q[i + 2], q[i + 3]);
        }
    }

    // =====================================================================================
    // Inbound (client -> server)
    // =====================================================================================

    /** Movement packet: PLAYER_FLYING / POSITION / ROTATION / POSITION_AND_ROTATION. */
    public void handleFlying(boolean positionChanged, double px, double py, double pz,
                             boolean rotationChanged, float pYaw, float pPitch, boolean pOnGround, long now) {
        boolean teleport = positionChanged && teleportConfirmed;
        if (!teleport) {
            tick++;
        }
        double confirmedScale = clientState.confirmed().scale();
        if (confirmedScale != lastConfirmedScale) {
            lastConfirmedScale = confirmedScale;
            scaleChangedTick = tick;
        }
        FlyingContext c = ctx;
        boolean hadPosition = hasPosition;

        c.lastX = x;
        c.lastY = y;
        c.lastZ = z;
        if (positionChanged) {
            if (teleport) {
                teleportConfirmed = false;
            }
            if (hasPosition) {
                prevX = x;
                prevY = y;
                prevZ = z;
            } else {
                prevX = px;
                prevY = py;
                prevZ = pz;
            }
            x = px;
            y = py;
            z = pz;
            hasPosition = true;
        }

        c.lastYaw = yaw;
        c.lastPitch = pitch;
        c.rotationDeltaValid = rotationChanged && rotationInitialised && !teleport;
        c.afterTeleportRotation = rotationFromTeleport;
        c.regularYaw = regularYaw;
        c.regularPitch = regularPitch;
        if (rotationChanged) {
            rotationFromTeleport = teleport;
            if (!teleport) {
                regularYaw = pYaw;
                regularPitch = pPitch;
            }
        }
        if (rotationChanged) {
            if (rotationInitialised && !teleport) {
                deltaYaw = (double) pYaw - (double) yaw;
                deltaPitch = (double) pPitch - (double) pitch;
            } else {
                deltaYaw = 0.0;
                deltaPitch = 0.0;
            }
            yaw = pYaw;
            pitch = pPitch;
            rotationInitialised = true;
        } else {
            deltaYaw = 0.0;
            deltaPitch = 0.0;
        }

        c.lastOnGround = onGround;
        onGround = pOnGround;

        long acked = transactions.ackedSeq();
        TrackedEntity target = combatTargetId >= 0 ? entities.get(combatTargetId) : null;
        if (target != null && target.hasView()) {
            c.targetViewKnown = true;
            c.targetViewX = target.viewX();
            c.targetViewY = target.viewY() + target.height * 0.5;
            c.targetViewZ = target.viewZ();
            c.targetEarlyX = target.earlyViewX();
            c.targetEarlyY = target.earlyViewY() + target.height * 0.5;
            c.targetEarlyZ = target.earlyViewZ();
            c.targetTrueX = target.trueLateX();
            c.targetTrueZ = target.trueLateZ();
            c.targetTrueEarlyX = target.trueEarlyX();
            c.targetTrueEarlyZ = target.trueEarlyZ();
        } else {
            c.targetViewKnown = false;
        }
        c.targetId = combatTargetId;
        boolean engaged = false;
        if (c.targetViewKnown) {
            double ex = x;
            double ey = y + 1.62 * eyeScale();
            double ez = z;
            double dx = c.targetViewX - ex;
            double dy = c.targetViewY - ey;
            double dz = c.targetViewZ - ez;
            engaged = Math.sqrt(dx * dx + dy * dy + dz * dz) < engagementDistance
                    && MathUtil.angleTo(yaw, pitch, ex, ey, ez, c.targetViewX, c.targetViewY, c.targetViewZ) < engagementAngle;
        }
        if (!engaged) {
            lastDisengagedTick = tick;
        }
        boolean gap = lastFlyingNanos != 0L && now - lastFlyingNanos > IDLE_GAP_NANOS;
        c.idleGap = lastFlyingNanos != 0L && now - lastFlyingNanos > 70_000_000L;
        if (gap) {
            lastIdleTick = tick;
        }
        lastFlyingNanos = now;
        if (!teleport) {
            entities.advanceViews(acked, transactions.sentSeq());
        }
        world.tickShulkerLids(acked);

        c.tick = tick;
        c.nanos = now;
        c.x = x;
        c.y = y;
        c.z = z;
        c.dx = x - c.lastX;
        c.dy = y - c.lastY;
        c.dz = z - c.lastZ;
        c.yaw = yaw;
        c.pitch = pitch;
        c.deltaYaw = deltaYaw;
        c.deltaPitch = deltaPitch;
        c.positionChanged = positionChanged;
        c.rotationChanged = rotationChanged && !teleport && rotationInitialised;
        c.onGround = onGround;
        c.teleport = teleport;
        c.validDelta = hadPosition && !teleport && positionChanged;
        c.attacksThisTick = attacksSinceFlying;
        c.swingsThisTick = swingsSinceFlying;
        c.ackedSeq = acked;
        c.sentSeq = transactions.sentSeq();

        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(teleport ? PacketKind.TELEPORT_FLYING : PacketKind.FLYING);
            }
        }

        // ---- movement prediction ----
        if (predictionEnabled) {
            PredictionResult r = predict(positionChanged, teleport, gap, now);
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onPrediction(r, c);
                }
            }
        }

        // Attacks and actions are resolved first: they need this packet's (post-action) rotation.
        for (int a = 0; a < attackCount; a++) {
            AttackRecord record = attacks[a];
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onAttackResolved(record, c);
                }
            }
        }
        attackCount = 0;
        for (int i = 0; i < placeCount; i++) {
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onPlaceResolved(places[i], c);
                }
            }
        }
        placeCount = 0;
        for (int i = 0; i < digCount; i++) {
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onDigResolved(digs[i], c);
                }
            }
        }
        digCount = 0;
        for (int i = 0; i < useCount; i++) {
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onUseResolved(uses[i], c);
                }
            }
        }
        useCount = 0;

        for (Check check : checks) {
            if (check.enabled()) {
                check.onFlying(c);
            }
        }

        int flags = (onGround ? TickHistory.FLAG_GROUND : 0)
                | (positionChanged ? TickHistory.FLAG_POSITION : 0)
                | (c.rotationChanged ? TickHistory.FLAG_ROTATION : 0)
                | (teleport ? TickHistory.FLAG_TELEPORT : 0)
                | (attacksSinceFlying > 0 ? TickHistory.FLAG_ATTACK : 0);
        history.push(tick, now, acked, x, y, z, yaw, pitch, (float) deltaYaw, (float) deltaPitch, flags,
                swingsSinceFlying);

        // Tick end for the held item (see tickEndSlot). The item type behind a slot is unknown
        // here, so a changed slot counts as a changed item: the strength ticker restarts as if
        // attacked next tick, which undercounts it (charged stays a lower bound). Slot packets
        // across a possible idle tick may hide a tick end with another slot, so they count too.
        if (heldSlot != tickEndSlot || slotPacketsSinceFlying > 0 && (gap || !positionChanged)) {
            if (tickEndSlot != -1) {
                tickEndSlotChangedTick = tick;
                strengthResetTick = Math.max(strengthResetTick, tick);
            }
            tickEndSlot = heldSlot;
        }
        slotPacketsSinceFlying = 0;
        lastPacketHadRotation = c.rotationChanged;
        lastPacketHadPosition = positionChanged;
        attacksSinceFlying = 0;
        swingsSinceFlying = 0;
        actionThisTick = false;
        sneakingPrevTick = sneaking;
        world.expirePredictions(tick);
        flushDeferredBlocks();
        refreshAimSuspect();
        if (totemProbe.enabled()) {
            if ((tick & 15) == 0) {
                refreshTotemSuspect();
            }
            dev.augur.probe.TotemProbe.Round round = totemProbe.onMove();
            if (round != null) {
                dispatchTotemRound(round);
            }
        }
        if (decoyProbe.enabled()) {
            tickDecoyProbe();
        }
        if (ghostProbe.enabled()) {
            tickGhostProbe();
        }
        if (oreProbe.enabled() && hasPosition) {
            int mode = clientState.latest().gameMode();
            oreProbe.refresh(world, BlockTable.get(), tick, x, y, z, mode == 0 || mode == 2, blockSender);
        }
    }

    private int confirmsTeleports = -1;

    /**
     * Clients from 1.9 on confirm teleports themselves; for older ones behind a protocol translator
     * the translator does, on its own schedule.
     */
    private boolean confirmsTeleports() {
        if (confirmsTeleports < 0) {
            boolean modern = true;
            try {
                if (user != null && user.getClientVersion() != null && user.getClientVersion().getProtocolVersion() > 0) {
                    modern = user.getClientVersion().isNewerThanOrEquals(
                            com.github.retrooper.packetevents.protocol.player.ClientVersion.V_1_9);
                }
            } catch (RuntimeException e) {
                modern = true;
            }
            confirmsTeleports = modern ? 1 : 0;
        }
        return confirmsTeleports == 1;
    }

    /** Simulate water and lava (config), for clients with 1.21 fluid physics. */
    private final boolean fluidPhysics;
    private int nativeFluids = -1;

    /**
     * Older clients behind a protocol translator (ViaVersion) have other fluid physics (no swimming
     * before 1.13, other contact boxes before 1.13, no depth-strider attribute before 1.21), so their
     * fluid ticks stay exempt.
     */
    /** A 1.21 client speaking its own protocol (not behind a protocol translator). */
    public boolean nativeProtocol() {
        return nativeFluidPhysics();
    }

    private boolean nativeFluidPhysics() {
        if (nativeFluids < 0) {
            boolean modern = true;
            try {
                if (user != null && user.getClientVersion() != null && user.getClientVersion().getProtocolVersion() > 0) {
                    modern = user.getClientVersion().isNewerThanOrEquals(
                            com.github.retrooper.packetevents.protocol.player.ClientVersion.V_1_21);
                }
            } catch (RuntimeException e) {
                modern = true;
            }
            nativeFluids = modern ? 1 : 0;
        }
        return nativeFluids == 1;
    }

    private int modernClient = -1;

    /**
     * The client's protocol version when there is no live connection to ask (tests, and replays of
     * recordings, which store it): 768 and up is 1.21.2+.
     */
    public void setClientProtocol(int protocol) {
        if (protocol > 0) {
            modernClient = protocol >= 768 ? 1 : 0;
        }
    }

    /**
     * A 1.21.2+ client (0.15.0), as the protocol translator reports it: newer clients join the
     * 1.21.1 server through ViaVersion, and from 1.21.2 on they move by slightly different rules
     * (Simulator#setModern) and send the shift key before the sprint state in a tick.
     */
    public boolean modernClient() {
        if (modernClient < 0) {
            boolean modern = false;
            try {
                if (user != null && user.getClientVersion() != null && user.getClientVersion().getProtocolVersion() > 0) {
                    modern = user.getClientVersion().isNewerThanOrEquals(
                            com.github.retrooper.packetevents.protocol.player.ClientVersion.V_1_21_2);
                }
            } catch (RuntimeException e) {
                modern = false;
            }
            modernClient = modern ? 1 : 0;
        }
        return modernClient == 1;
    }

    private PredictionResult predict(boolean positionChanged, boolean teleport, boolean gap, long now) {
        PredictionContext p = pctx;
        p.resetTick();
        p.fluidPhysics = fluidPhysics && nativeFluidPhysics();
        p.modern = modernClient();
        p.world = world;
        p.table = BlockTable.get();
        p.tick = tick;
        p.x = x;
        p.y = y;
        p.z = z;
        p.positionChanged = positionChanged;
        p.onGround = onGround;
        p.yaw = yaw;
        p.pitch = pitch;
        p.prevYaw = (float) ctx.lastYaw;
        p.prevPitch = (float) ctx.lastPitch;
        p.teleport = teleport;
        p.teleportRelative = teleport ? confirmedRelative : 0;
        fillGlide(p);
        String reason = exemptReason;
        if (exempt) {
            p.exempt = true;
            p.exemptReason = reason != null ? reason : "bukkit";
        } else if (clientFlying) {
            p.exempt = true;
            p.exemptReason = "flying";
        } else if (BlockTable.get().size() <= 1) {
            p.exempt = true;
            p.exemptReason = "no-block-table";
        }
        fillPowderSnow(p);
        p.sprinting = sprinting;
        p.sprintUncertain = tick - sprintChangedTick <= 1;
        long flagsAcked = transactions.ackedSeq();
        p.selfFlagsUncertain = selfFlagsTag >= 0L && flagsAcked >= selfFlagsTag && flagsAcked <= selfFlagsTag + 1;
        p.shiftDown = sneaking;
        p.shiftPrevious = sneakingPrevTick;
        p.shiftUncertain = tick - sneakChangedTick <= 2;
        p.useItemPossible = useActive || handRaised;
        p.useItemCertain = useActive && handRaised && tick - useStartTick >= 4;
        p.skippedTicksPossible = gap || !lastPacketHadPosition;
        p.pushPossible = fillPushes(p);
        p.pushPossible |= fillSolids(p);
        p.needNoInputOffset = inventoryOpenGuess || openWindowId >= 0;
        p.versionCount = clientState.possibleVersions(p.versions);
        p.modifierCount = clientState.possibleModifiers(p.modifiers);

        // Sprint-hit slowdowns (Player.attack on a RemotePlayer: x0.6 horizontal when sprinting with
        // a charged attack, or with a knockback weapon).
        int playerHits = 0;
        int certainHits = 0;
        int possibleHits = 0;
        boolean sprintHitUsed = false;
        // The item counts as stable when the slot held at every tick end of the last 5 ticks is
        // the same and the server forced no slot change (attack attributes come from the main
        // thread, a few ticks behind). Slot packets in between that return to the slot within the
        // tick are vanilla-neutral: LiquidBounce's KeepSprint disabler sends slot+1 and back
        // before every hit to make anticheats think the ticker was reset.
        boolean stableItem = tick - tickEndSlotChangedTick > 5 && tick - serverSlotChangedTick > 5
                && heldSlot == tickEndSlot;
        double delay = 20.0 / Math.max(0.1, attackSpeed);
        for (int a = 0; a < attackCount; a++) {
            AttackRecord r = attacks[a];
            if (!r.targetIsPlayer || r.self) {
                continue;
            }
            playerHits++;
            if (knockbackLevel > 0) {
                // A knockback weapon slows the attacker on every hit that deals knockback.
                possibleHits++;
                certainHits += stableItem ? 1 : 0;
            } else if (r.sprinting && !sprintHitUsed) {
                // Only the first sprinting hit is a sprint-hit: it clears the sprint flag.
                sprintHitUsed = true;
                possibleHits++;
                boolean charged = (r.strengthTicks + 0.5) / delay > 0.9;
                if (charged && stableItem && !r.slotDiffersFromTickEnd) {
                    certainHits++;
                }
            }
        }
        // Idle ticks make our tick counter undercount the strength ticker (never overcount), so
        // "charged" is a lower bound. Around a sprint toggle the sprint state may be one tick off.
        if (possibleHits == 0 && playerHits > 0 && tick - sprintChangedTick <= 1) {
            possibleHits = 1;
        }
        p.attackSlowdownMax = possibleHits;
        p.attackSlowdownMin = Math.min(certainHits, possibleHits);

        // Velocity events whose window covers this tick.
        long acked = transactions.ackedSeq();
        for (int i = 0; i < evCount && p.velocityCount < PredictionContext.MAX_VELOCITIES; i++) {
            if (acked >= evTag[i]) {
                evSlot[p.velocityCount] = i;
                p.addVelocity(evX[i], evY[i], evZ[i], evMode[i]);
                if (acked >= evTag[i] + 1) {
                    p.velocityMandatory = true;
                }
            }
        }

        // Riptide: a release in this tick, the rain the client may have seen, the spin pose (the
        // server's riptide flag arrives a round trip after the boost) and a spin-attack hit.
        p.riptideStrength = riptidePending;
        riptidePending = 0.0F;
        if (p.riptideStrength > 0.0F) {
            long rainWindow = (long) (transactions.medianRttMillis() * 1.0E6) + 300_000_000L;
            p.riptideRain = System.nanoTime() - rainedOnNanos <= rainWindow;
        }
        long sinceBoost = tick - riptideBoostTick;
        p.spinBoxPossible = spinPosePossible(transactions.ackedSeq());
        p.riptideBouncePossible = sinceBoost >= 1L && sinceBoost <= 21L;

        PredictionResult r = engine.process(p);
        if (r.riptideUsed) {
            riptideBoostTick = tick;
        }
        if (r.swimming || r.crawl || r.fluid || r.glide || p.spinBoxPossible || "crawl".equals(r.exemptReason)
                || "embedded".equals(r.exemptReason) || "fluid".equals(r.exemptReason)) {
            lowPoseTick = tick;
        }
        // Consume velocity events: the one used (and everything older), and any whose window closed.
        int consumeUpTo = -1;
        if (r.velocityUsed >= 0) {
            consumeUpTo = evSlot[r.velocityUsed];
        }
        for (int i = 0; i < evCount; i++) {
            if (acked >= evTag[i] + 1) {
                consumeUpTo = Math.max(consumeUpTo, i);
            }
        }
        if (!r.predicted && r.exemptReason != null && !"no-position".equals(r.exemptReason)) {
            // Not predicted: any velocity that may have been applied is gone.
            for (int i = 0; i < evCount; i++) {
                if (acked >= evTag[i]) {
                    consumeUpTo = Math.max(consumeUpTo, i);
                }
            }
        }
        if (consumeUpTo >= 0) {
            int keep = evCount - consumeUpTo - 1;
            for (int i = 0; i < keep; i++) {
                int from = consumeUpTo + 1 + i;
                evX[i] = evX[from];
                evY[i] = evY[from];
                evZ[i] = evZ[from];
                evMode[i] = evMode[from];
                evTag[i] = evTag[from];
            }
            evCount = keep;
        }
        return r;
    }

    // Interpolated positions of nearby players in the previous tick (for its end-of-tick push).
    private static final int PUSH_TRACK = 32;
    private final int[] pushPrevId = new int[PUSH_TRACK];
    private final double[] pushPrev = new double[PUSH_TRACK * 6];
    private int pushPrevCount;
    private final int[] pushNextId = new int[PUSH_TRACK];
    private final double[] pushNext = new double[PUSH_TRACK * 6];
    private final double[] pushTmp = new double[2];
    /** Push vectors (x, z pairs) from this tick's and the previous tick's candidate positions. */
    private final double[] pushCur = new double[6];
    private final double[] pushPrv = new double[6];

    /**
     * Vanilla {@code Entity.push(Entity)} on the client: every player whose hitbox intersects ours
     * pushes us by {@code 0.05 * d / sqrt(m) * min(1, 1/sqrt(m))} away from its centre (d = our
     * offset from it, m = its larger horizontal component, no push below 0.01), once from our own
     * aiStep at the end of the last tick and once from its aiStep.
     *
     * <p>The client renders the other player somewhere between the late and early interpolation
     * views. When it brushes past, both ends of that segment can be outside the 0.6 overlap while the
     * client's real view, in between, overlaps. Candidates are therefore taken at both ends and at the
     * point of the segment closest to us, for this tick and the previous one.</p>
     * @return whether any player may overlap us
     */
    /** Client ticks a boat must stand still before its box is exact (it interpolates over 10). */
    private static final int BOAT_SETTLE_TICKS = 12;
    /** Client ticks after a shulker's peek reaches 0 (its shell closes by 0.05 per tick). */
    private static final int SHULKER_SETTLE_TICKS = 22;

    /**
     * 0.12.0: solid entities near the player ({@code Entity.canBeCollidedWith}: boats and shulkers;
     * minecarts are not solid to players). A boat or shulker standing still is an exact box for the
     * engine; one that moves or peeks is a union box, and a tick whose move could reach it is left out.
     */
    private boolean fillSolids(PredictionContext p) {
        double ox = ctx.lastX;
        double oy = ctx.lastY;
        double oz = ctx.lastZ;
        boolean pushed = false;
        double sumX = 0.0;
        double sumZ = 0.0;
        int boatPushes = 0;
        for (int i = 0; i < entities.size(); i++) {
            TrackedEntity e = entities.at(i);
            if (e.player) {
                continue;
            }
            boolean boat = "boat".equals(e.type) || "chest_boat".equals(e.type);
            boolean shulker = "shulker".equals(e.type);
            if (!boat && !shulker) {
                continue;
            }
            if (Math.abs(e.x() - ox) > 8.0 || Math.abs(e.z() - oz) > 8.0 || Math.abs(e.y() - oy) > 8.0) {
                continue;
            }
            if (e.id == vehicleId) {
                continue;
            }
            boolean exact = e.hasView() && e.settled(BOAT_SETTLE_TICKS) && (!shulker || e.shulkerClosed(SHULKER_SETTLE_TICKS));
            if (exact) {
                double hw = e.width / 2.0;
                p.addSolid(e.x() - hw, e.y(), e.z() - hw, e.x() + hw, e.y() + e.height, e.z() + hw, true);
                // BoatEntity.tick pushes entities beside it (its box grown 0.2 sideways, 0.01 in from
                // top and bottom) whose feet are not above its bottom: Entity.pushAwayFrom, the same
                // 0.05 push as between players, applied before our next move whatever the tick order.
                double shw = 0.3 * eyeScale();
                if (boat && oy <= e.y() && ox + shw > e.x() - hw - 0.2 && ox - shw < e.x() + hw + 0.2
                        && oz + shw > e.z() - hw - 0.2 && oz - shw < e.z() + hw + 0.2
                        && oy + 1.8 * eyeScale() > e.y() + 0.01 && oy < e.y() + e.height - 0.01 && boatPush(e.x(), e.z(), ox, oz)) {
                    p.addPush(pushTmp[0], pushTmp[1]);
                    sumX += pushTmp[0];
                    sumZ += pushTmp[1];
                    boatPushes++;
                    pushed = true;
                }
            } else {
                solidScratch.clear();
                e.buildCandidateBox(true, solidScratch);
                // A peeking shulker reaches up to one block further toward its attached face's opposite.
                double g = shulker ? 1.0 : 0.0;
                p.addSolid(solidScratch.minX - g, solidScratch.minY - g, solidScratch.minZ - g,
                        solidScratch.maxX + g, solidScratch.maxY + g, solidScratch.maxZ + g, false);
            }
        }
        if (boatPushes >= 2) {
            p.prependPush(sumX, sumZ);
        }
        return pushed;
    }

    /** {@code Entity.pushAwayFrom} on us from a boat at (bx, bz), into pushTmp; false below 0.01. */
    private boolean boatPush(double bx, double bz, double ox, double oz) {
        double dx = ox - bx;
        double dz = oz - bz;
        double m = Math.max(Math.abs(dx), Math.abs(dz));
        if (m < (double) 0.01F) {
            return false;
        }
        m = Math.sqrt(m);
        dx /= m;
        dz /= m;
        double g = Math.min(1.0, 1.0 / m);
        pushTmp[0] = dx * g * (double) 0.05F;
        pushTmp[1] = dz * g * (double) 0.05F;
        return true;
    }

    private final dev.augur.util.AABB solidScratch = new dev.augur.util.AABB();

    private boolean fillPushes(PredictionContext p) {
        // Pushes happen at aiStep time, from where the player stood before this tick's move.
        pushOx = ctx.lastX;
        pushOy = ctx.lastY;
        pushOz = ctx.lastZ;
        // 0.13.0: both boxes at their real size (the player's own scale, the other's tracked box).
        pushSelfHw = 0.3 * eyeScale();
        pushSelfH = 1.8 * eyeScale();
        int next = 0;
        sumBothX = sumBothZ = sumCurX = sumCurZ = sumPrvX = sumPrvZ = 0.0;
        for (int i = 0; i < entities.size(); i++) {
            TrackedEntity e = entities.at(i);
            // 0.14.0: living mobs push us exactly as players do (EntitySizes.pushesPlayers).
            if (!e.pusher || (!e.player && !mobPushes) || !e.hasView() || e.id == selfEntityId()) {
                continue;
            }
            double lx = e.viewX();
            double ly = e.viewY();
            double lz = e.viewZ();
            double ex = e.earlyViewX();
            double ey = e.earlyViewY();
            double ez = e.earlyViewZ();
            if (e.player) {
                pushOtherHw = Math.max(0.3, e.width / 2.0);
                pushOtherH = Math.max(1.8, e.height);
            } else {
                // A mob's box: its type's size times its scale; babies are smaller, so the adult
                // size only adds candidates (slimes: the largest natural size).
                pushOtherHw = dev.augur.world.EntitySizes.pushWidth(e.type, e.width) / 2.0;
                pushOtherH = e.height;
            }
            double reach = 1.4 + pushSelfHw + pushOtherHw;
            if (Math.min(Math.abs(lx - pushOx), Math.abs(ex - pushOx)) > reach || Math.min(Math.abs(lz - pushOz), Math.abs(ez - pushOz)) > reach) {
                continue;
            }
            if (next < PUSH_TRACK) {
                pushNextId[next] = e.id;
                int o = next * 6;
                pushNext[o] = ex;
                pushNext[o + 1] = ey;
                pushNext[o + 2] = ez;
                pushNext[o + 3] = lx;
                pushNext[o + 4] = ly;
                pushNext[o + 5] = lz;
                next++;
            }
            int prev = -1;
            for (int j = 0; j < pushPrevCount; j++) {
                if (pushPrevId[j] == e.id) {
                    prev = j;
                    break;
                }
            }
            // This tick's view (the remote player's aiStep) and the previous tick's (our own aiStep
            // after the last move). Slot 0 is the closest point of the segment, 1 and 2 its ends.
            int cur = segmentPushes(lx, ly, lz, ex, ey, ez, pushCur);
            int prv = 0;
            if (prev >= 0) {
                int o = prev * 6;
                prv = segmentPushes(pushPrev[o + 3], pushPrev[o + 4], pushPrev[o + 5],
                        pushPrev[o], pushPrev[o + 1], pushPrev[o + 2], pushPrv);
            }
            pusherMinX = pusherMaxX = pusherMinZ = pusherMaxZ = 0.0;
            if (!e.player) {
                // 0.14.0: a mob pushes us once per tick, from its own aiStep: with last tick's view
                // if it ticked after us (the usual order: mobs join the client's entity list after
                // the local player), or with this tick's if it ticked before. Players push twice
                // (their aiStep and ours); a mob is never pushed by our own pushEntities.
                for (int a = 0; a < Math.max(cur, prv); a++) {
                    if (a < prv) {
                        candidate(p, pushPrv[2 * a], pushPrv[2 * a + 1]);
                    }
                    if (a < cur) {
                        candidate(p, pushCur[2 * a], pushCur[2 * a + 1]);
                    }
                }
                if (cur > 0 || prv > 0) {
                    double cx = cur > 0 ? pushCur[0] : pushPrv[0];
                    double cz = cur > 0 ? pushCur[1] : pushPrv[1];
                    double px = prv > 0 ? pushPrv[0] : pushCur[0];
                    double pz = prv > 0 ? pushPrv[1] : pushCur[1];
                    sumBothX += px;
                    sumBothZ += pz;
                    sumCurX += cx;
                    sumCurZ += cz;
                    sumPrvX += px;
                    sumPrvZ += pz;
                    p.pushers++;
                    p.crowdMinX += pusherMinX;
                    p.crowdMaxX += pusherMaxX;
                    p.crowdMinZ += pusherMinZ;
                    p.crowdMaxZ += pusherMaxZ;
                }
                continue;
            }
            // Most likely first (both pushes from the closest points), then the rest.
            for (int a = 0; a < Math.max(cur, prv); a++) {
                if (a < cur && a < prv) {
                    candidate(p, pushPrv[2 * a] + pushCur[2 * a], pushPrv[2 * a + 1] + pushCur[2 * a + 1]);
                }
                if (a < cur) {
                    candidate(p, 2.0 * pushCur[2 * a], 2.0 * pushCur[2 * a + 1]);
                    candidate(p, pushCur[2 * a], pushCur[2 * a + 1]);
                }
                if (a < prv) {
                    candidate(p, 2.0 * pushPrv[2 * a], 2.0 * pushPrv[2 * a + 1]);
                    candidate(p, pushPrv[2 * a], pushPrv[2 * a + 1]);
                }
            }
            for (int a = 0; a < prv; a++) {
                for (int b = 0; b < cur; b++) {
                    candidate(p, pushPrv[2 * a] + pushCur[2 * b], pushPrv[2 * a + 1] + pushCur[2 * b + 1]);
                }
            }
            if (cur > 0 || prv > 0) {
                // Each player's most likely share (closest points; both aiSteps), for the sums.
                double cx = cur > 0 ? pushCur[0] : pushPrv[0];
                double cz = cur > 0 ? pushCur[1] : pushPrv[1];
                double px = prv > 0 ? pushPrv[0] : pushCur[0];
                double pz = prv > 0 ? pushPrv[1] : pushCur[1];
                sumBothX += cx + px;
                sumBothZ += cz + pz;
                sumCurX += 2.0 * cx;
                sumCurZ += 2.0 * cz;
                sumPrvX += 2.0 * px;
                sumPrvZ += 2.0 * pz;
                p.pushers++;
                p.crowdMinX += pusherMinX;
                p.crowdMaxX += pusherMaxX;
                p.crowdMinZ += pusherMinZ;
                p.crowdMaxZ += pusherMaxZ;
            }
        }
        double[] ghost = ghostProbe.ghostPosition();
        if (ghost != null) {
            // 0.14.0: an invisible ghost (Probe/Ghost) is a player on the client and pushes like one.
            pushOtherHw = 0.3;
            pushOtherH = 1.8;
            int n = segmentPushes(ghost[0], ghost[1], ghost[2], ghost[0], ghost[1], ghost[2], pushCur);
            pusherMinX = pusherMaxX = pusherMinZ = pusherMaxZ = 0.0;
            for (int a = 0; a < n; a++) {
                candidate(p, pushCur[2 * a], pushCur[2 * a + 1]);
                candidate(p, 2.0 * pushCur[2 * a], 2.0 * pushCur[2 * a + 1]);
            }
            if (n > 0) {
                sumBothX += 2.0 * pushCur[0];
                sumBothZ += 2.0 * pushCur[1];
                sumCurX += 2.0 * pushCur[0];
                sumCurZ += 2.0 * pushCur[1];
                sumPrvX += 2.0 * pushCur[0];
                sumPrvZ += 2.0 * pushCur[1];
                p.pushers++;
                p.crowdMinX += pusherMinX;
                p.crowdMaxX += pusherMaxX;
                p.crowdMinZ += pusherMinZ;
                p.crowdMaxZ += pusherMaxZ;
            }
        }
        if (p.pushers >= 2) {
            // A crowd: the pushes add up. The summed most-likely shares go first.
            p.prependPush(sumPrvX, sumPrvZ);
            p.prependPush(sumCurX, sumCurZ);
            p.prependPush(sumBothX, sumBothZ);
        }
        System.arraycopy(pushNextId, 0, pushPrevId, 0, next);
        System.arraycopy(pushNext, 0, pushPrev, 0, next * 6);
        pushPrevCount = next;
        return p.pushCount > 0 || entities.anyPlayerNear(pushOx, pushOy, pushOz, 0.65, 1.9);
    }

    /**
     * Pushes from a player rendered somewhere on the segment late (a) to early (b): at the segment
     * point closest to us, then at both ends. Writes x/z pairs into {@code out}.
     * @return number of pushes written
     */
    private int segmentPushes(double ax, double ay, double az, double bx, double by, double bz, double[] out) {
        double sx = bx - ax;
        double sz = bz - az;
        double len2 = sx * sx + sz * sz;
        double t = len2 > 1.0E-12 ? ((pushOx - ax) * sx + (pushOz - az) * sz) / len2 : 0.0;
        t = Math.max(0.0, Math.min(1.0, t));
        int n = 0;
        if (pushVector(ax + sx * t, ay + (by - ay) * t, az + sz * t)) {
            out[n++] = pushTmp[0];
            out[n++] = pushTmp[1];
        }
        if (t > 1.0E-6 && pushVector(ax, ay, az)) {
            out[n++] = pushTmp[0];
            out[n++] = pushTmp[1];
        }
        if (t < 1.0 - 1.0E-6 && pushVector(bx, by, bz)) {
            out[n++] = pushTmp[0];
            out[n++] = pushTmp[1];
        }
        return n / 2;
    }

    private double pushOx;
    private double pushOy;
    private double pushOz;
    private double sumBothX;
    private double sumBothZ;
    private double sumCurX;
    private double sumCurZ;
    private double sumPrvX;
    private double sumPrvZ;
    private double pusherMinX;
    private double pusherMaxX;
    private double pusherMinZ;
    private double pusherMaxZ;

    /** One candidate push from the current pusher; also widens that pusher's bounds. */
    private void candidate(PredictionContext p, double x, double z) {
        p.addPush(x, z);
        pusherMinX = Math.min(pusherMinX, x);
        pusherMaxX = Math.max(pusherMaxX, x);
        pusherMinZ = Math.min(pusherMinZ, z);
        pusherMaxZ = Math.max(pusherMaxZ, z);
    }

    private double pushSelfHw = 0.3;
    private double pushSelfH = 1.8;
    private double pushOtherHw = 0.3;
    private double pushOtherH = 1.8;

    /** Push on us from a player standing at (ox, oy, oz), into pushTmp; false if the boxes do not intersect. */
    private boolean pushVector(double ox, double oy, double oz) {
        double dx = ox - pushOx;
        double dz = oz - pushOz;
        // Player boxes: 0.6 x 1.8 at scale 1, standing at most (1/4096 position grid slack).
        double w = pushSelfHw + pushOtherHw + 2.5E-4;
        if (Math.abs(dx) >= w || Math.abs(dz) >= w || oy >= pushOy + pushSelfH || oy + pushOtherH <= pushOy) {
            return false;
        }
        double m = Math.max(Math.abs(dx), Math.abs(dz));
        if (m < (double) 0.01F) {
            return false;
        }
        m = Math.sqrt(m);
        dx /= m;
        dz /= m;
        double g = 1.0 / m;
        if (g > 1.0) {
            g = 1.0;
        }
        dx *= g * (double) 0.05F;
        dz *= g * (double) 0.05F;
        pushTmp[0] = -dx;
        pushTmp[1] = -dz;
        return true;
    }

    public void handleAttack(int targetId, long now) {
        TrackedEntity attacked = entities.get(targetId);
        boolean projectile = attacked != null && dev.augur.world.EntitySizes.clientSimulated(attacked.type);
        if (!projectile) {
            // A deflected wind charge or fireball is not an opponent for the aim checks.
            combatTargetId = targetId;
        }
        lastAttackTick = tick;
        attacksSinceFlying++;
        actionThisTick = true;

        AttackRecord r = attacks[Math.min(attackCount, attacks.length - 1)];
        if (attackCount < attacks.length) {
            attackCount++;
        }
        r.targetId = targetId;
        r.tick = tick;
        r.nanos = now;
        r.ackedSeq = transactions.ackedSeq();
        r.sentSeq = transactions.sentSeq();
        r.x = x;
        r.y = y;
        r.z = z;
        r.px = prevX;
        r.py = prevY;
        r.pz = prevZ;
        r.preYaw = yaw;
        r.prePitch = pitch;
        r.preDeltaYaw = deltaYaw;
        r.preDeltaPitch = deltaPitch;
        r.preHadRotation = lastPacketHadRotation;
        r.prevYaw = yaw - deltaYaw;
        r.prevPitch = pitch - deltaPitch;
        r.sneaking = sneaking;
        r.sprinting = sprinting;
        r.strengthTicks = tick - strengthResetTick;
        r.slotDiffersFromTickEnd = heldSlot != tickEndSlot;
        r.self = targetId == selfEntityId();
        strengthResetTick = tick;
        // Snapshot what the attacker's client could see *now*: vanilla attacks before it
        // interpolates entities for the tick, so the next movement packet is already one step late.
        TrackedEntity target = entities.get(targetId);
        r.targetIsPlayer = target != null && target.player;
        r.targetTracked = target != null;
        r.targetType = target != null ? target.type : null;
        r.targetSpawnSeq = target != null ? target.spawnSeq : 0L;
        // Raw (non-interpolated) positions are only plausible if the client recently ticked
        // without telling us (no movement packet), letting its interpolation run ahead of ours.
        boolean idleRecently = tick - lastIdleTick <= TrackedEntity.LERP_STEPS
                || (lastFlyingNanos != 0L && now - lastFlyingNanos > IDLE_GAP_NANOS);
        r.idleRecently = idleRecently;
        // An entity id the server spawned again (a player who died and respawned keeps the id) is a
        // new incarnation somewhere else. Until the client answers the first ping sent after that
        // spawn, its attack may be aimed at the previous incarnation (players click a dying
        // opponent), whose place is no longer tracked: such attacks are not judged by position
        // (round 11: a vanilla client's hits on a body that had just respawned 28 blocks away).
        boolean spawnUnseen = target != null && transactions.ackedSeq() < target.spawnSeq + 1L;
        r.targetKnown = target != null && !spawnUnseen && !dev.augur.world.EntitySizes.clientSimulated(target.type)
                && target.buildCandidateBox(idleRecently, r.candidateBox);
        if (target != null && !spawnUnseen && target.hasView() && !projectile) {
            r.targetViewX = target.viewX();
            r.targetViewY = target.viewY() + target.height * 0.5;
            r.targetViewZ = target.viewZ();
            r.targetViewKnown = true;
        } else {
            r.targetViewKnown = false;
        }

        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.ATTACK);
                check.onAttack(r);
            }
        }
        if (!r.self && !exempt) {
            // An attack from the position of an unexplained movement (this tick or the one before):
            // fake fall height for mace smashes, packet criticals, fly and speed hits.
            if (tick - unexplainedMoveTick <= 1L) {
                guard.request(dev.augur.guard.Guard.MOVE, json().begin()
                        .put("target", targetId)
                        .put("offset", unexplainedMoveOffset, 4)
                        .put("ticksAgo", tick - unexplainedMoveTick)
                        .end());
            }
            if (guard.enabled(dev.augur.guard.Guard.CLICKS) && guard.overClickCap(now)) {
                guard.request(dev.augur.guard.Guard.CLICKS, json().begin()
                        .put("target", targetId)
                        .put("max", guard.maxAttacksPerSecond)
                        .end());
            }
        }
    }

    private final dev.augur.util.AABB interactBox = new dev.augur.util.AABB();

    public void handleInteract(int targetId) {
        actionThisTick = true;
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.INTERACT);
                check.onInteract(targetId);
            }
        }
        guardInteraction(targetId);
    }

    /**
     * Guard "reach" for entity interactions (0.9.0): a right-click on an entity whose closest
     * possible point is beyond the interaction range plus the margin from every eye position the
     * client could have used (entity auras, auto-mount, trading through walls of distance).
     */
    private void guardInteraction(int targetId) {
        if (exempt || targetId == selfEntityId() || !guard.enabled(dev.augur.guard.Guard.REACH)) {
            return;
        }
        TrackedEntity target = entities.get(targetId);
        if (target == null || dev.augur.world.EntitySizes.clientSimulated(target.type)) {
            return;
        }
        boolean idleRecently = tick - lastIdleTick <= TrackedEntity.LERP_STEPS
                || (lastFlyingNanos != 0L && System.nanoTime() - lastFlyingNanos > IDLE_GAP_NANOS);
        if (!target.buildCandidateBox(idleRecently, interactBox)) {
            return;
        }
        double closest = Double.MAX_VALUE;
        double eyeScale = eyeScale();
        for (double eye0 : new double[] {1.62, 1.27, 0.4}) {
            double eye = eye0 * eyeScale;
            for (int s = 0; s <= 4; s++) {
                double g = s / 4.0;
                closest = Math.min(closest, dev.augur.util.RayTrace.distanceToBox(prevX + (x - prevX) * g,
                        prevY + (y - prevY) * g + eye, prevZ + (z - prevZ) * g, interactBox));
            }
        }
        double limit = Math.max(3.0, entityReach) + guard.reachMargin;
        if (closest > limit) {
            guard.request(dev.augur.guard.Guard.REACH, json().begin()
                    .put("action", "interact")
                    .put("closest", closest, 4)
                    .put("limit", limit, 3)
                    .put("target", target.type == null ? "?" : target.type)
                    .end());
        }
    }

    public void handleSwing(long now) {
        // Mining swings (continueAttack, every tick) and right-click swings are not attack clicks.
        swingIsClick = !miningActive && tick > miningUntilTick && placeCount == 0 && useCount == 0;
        swingsSinceFlying++;
        clickTicks.push(tick);
        clickNanos.push(now);
        if (attacksSinceFlying == 0 && placeCount == 0 && digCount == 0 && !actionThisTick) {
            // A swing without an attack, placement or dig in the same tick is a miss click, which
            // resets the attack strength ticker (startAttack MISS branch).
            strengthResetTick = tick;
        }
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.SWING);
                check.onSwing(tick, now);
            }
        }
    }

    public void handlePong(int id, long now) {
        boolean ours = TransactionTracker.isOurs(id);
        int before = transactions.outOfOrderCount();
        double medianBefore = transactions.medianRttMillis();
        boolean matched = transactions.onPong(id, now);
        if (ours) {
            double rtt = matched ? transactions.lastRttMillis() : Double.NaN;
            if (matched && rtt - medianBefore >= lagSuspectExcessMs && entities.anyPlayerNear(x, y, z, 6.0, 3.0)) {
                // An answer held back with another player close by: fake lag looks like this (and
                // so does a lag spike). Only schedules lag rounds; the evidence is the probe's.
                lagSuspectUntil = tick + lagSuspectTicks;
            }
            ghostProbe.onPong(transactions.ackedSeq(), now);
            dev.augur.probe.DecoyProbe.Round decoyRound = decoyProbe.onPong(transactions.ackedSeq(), now, rtt, medianBefore);
            if (decoyRound != null) {
                dispatchDecoyRound(decoyRound);
            }
            dev.augur.probe.TotemProbe.Round totemRound = totemProbe.onPong(id, now);
            if (totemRound != null) {
                dispatchTotemRound(totemRound);
            }
            long acked = transactions.ackedSeq();
            clientState.acknowledge(acked);
            world.acknowledge(acked);
            if (containerOpenSeq >= 0 && containerVisibleNanos == 0L && acked >= containerOpenSeq) {
                containerVisibleNanos = now;
            }
            resolveGlide(acked);
            if ((pongCounter++ & 15) == 0) {
                cachedRttMillis = transactions.medianRttMillis();
            }
            // Vanilla sends ACCEPT_TELEPORTATION from inside handleMovePlayer, before it can
            // process any later packet, so a ping sent after the teleport cannot be answered first.
            // Cancelling the confirm makes the server ignore every movement packet (others see the
            // player frozen) while the client moves and attacks (a public bypass report).
            if (pendingServerTeleports > 0 && !teleportSkipReported && acked > teleportSeq[teleportHead]
                    && confirmsTeleports()) {
                teleportSkipReported = true;
                for (Check check : checks) {
                    if (check.enabled()) {
                        check.onTeleportSkipped(pendingServerTeleports);
                    }
                }
            }
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onPacketOrder(PacketKind.PONG);
                    check.onPong(matched, transactions.outOfOrderCount() == before);
                }
            }
        }
    }

    public void handleSprint(boolean start) {
        boolean duplicate = sprinting == start;
        sprinting = start;
        sprintChangedTick = tick + 1;
        clientState.onClientSprint(start);
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.SPRINT);
                check.onEntityAction(start ? 3 : 4, duplicate);
            }
        }
    }

    public void handleSneak(boolean start) {
        boolean duplicate = sneaking == start;
        sneaking = start;
        sneakChangedTick = tick + 1;
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.SNEAK);
                check.onEntityAction(start ? 0 : 1, duplicate);
            }
        }
    }

    /**
     * START_FALL_FLYING (elytra): the client set its own flag in this tick's aiStep, before moving,
     * so this tick already glides.
     */
    public void handleStartFallFlying() {
        // LocalPlayer.aiStep sends START_FALL_FLYING only on a jump-key press (not held the tick
        // before), while airborne (the onGround it last reported), with a usable elytra in the
        // chest slot. The elytra may have been equipped by a click or right-click the server has
        // not processed at its last tick end, so recent inventory activity also allows it.
        long now = System.nanoTime();
        long window = rttTicks() + 10L;
        boolean elytraPossible = elytraUsable
                || now - elytraUsableNanos < (long) (transactions.medianRttMillis() * 1.0E6) + 1_500_000_000L
                || tick - lastInventoryActivityTick <= window
                || (tick - lastUseItemTick <= window && now - elytraInHandNanos < (long) (transactions.medianRttMillis() * 1.0E6) + 1_500_000_000L);
        boolean repeat = tick - lastFallFlyingStartTick <= 1L;
        boolean grounded = onGround;
        lastFallFlyingStartTick = tick;
        for (Check check : checks) {
            if (check.enabled()) {
                check.onStartFallFlying(elytraPossible, grounded, repeat);
            }
        }
        if (!elytraPossible) {
            // No elytra the client could know of: no glide physics to explain its movement.
            return;
        }
        if (glideOffTag >= 0L && transactions.ackedSeq() < glideOffTag + 1L) {
            // A pending clear may be processed before or after this start.
            glideUncertainUntil = tick + rttTicks() + 10L;
        } else if (selfGlideOffSeq >= 0L && transactions.ackedSeq() < selfGlideOffSeq + 1L) {
            // 0.15.0: the server sent our flags (glide off) before this start reached it, and the
            // client had not processed them when it set its own flag: processing them clears the
            // client's flag again until the server's answer to this start sets it (real 1.21.4
            // clients: the echo of a sprint restart right before opening the elytra).
            glideOffTag = selfGlideOffSeq;
            glideUncertainUntil = tick + rttTicks() + 10L;
        }
        glideLocal = true;
        glideStartThisTick = true;
    }

    private void resolveGlide(long acked) {
        for (int pass = 0; pass < 2; pass++) {
            boolean offFirst = glideOffTag >= 0L && (glideOnTag < 0L || glideOffTag < glideOnTag);
            if (offFirst && acked >= glideOffTag + 1L) {
                glideLocal = tick < glideUncertainUntil;
                glideOffTag = -1L;
            } else if (!offFirst && glideOnTag >= 0L && acked >= glideOnTag + 1L) {
                glideLocal = true;
                glideOnTag = -1L;
            }
        }
    }

    /** Glide mode, pose and rocket boosts the client may have for this tick. */
    private void fillGlide(PredictionContext p) {
        long acked = transactions.ackedSeq();
        resolveGlide(acked);
        boolean pending = (glideOffTag >= 0L && acked >= glideOffTag) || (glideOnTag >= 0L && acked >= glideOnTag)
                || tick < glideUncertainUntil;
        int mode = pending ? PredictionContext.GLIDE_EITHER
                : (glideLocal ? PredictionContext.GLIDE_CERTAIN : PredictionContext.GLIDE_NONE);
        if (mode != PredictionContext.GLIDE_NONE && ctx.lastOnGround) {
            // Touch-down: vanilla keeps gliding on the ground until the server clears the flag,
            // other clients stop on contact; neither is worth predicting (exempt, re-anchor).
            mode = PredictionContext.GLIDE_EITHER;
            p.exempt = true;
            p.exemptReason = "elytra-landing";
        }
        p.glideMode = mode;
        p.glideBoxPossible = lastGlideMode != PredictionContext.GLIDE_NONE && !glideStartThisTick;
        p.normalBoxPossible = lastGlideMode != PredictionContext.GLIDE_CERTAIN || glideStartThisTick;
        int boosts = 0;
        if (lastGlideMode != PredictionContext.GLIDE_NONE) {
            for (int i = 0; i < rocketCount; i++) {
                boolean visible = lastTickAcked >= rocketSpawnSeq[i];
                boolean gone = rocketDestroySeq[i] >= 0L && lastTickAcked >= rocketDestroySeq[i] + 1L;
                if (visible && !gone) {
                    boosts++;
                }
            }
        }
        p.boostsMax = Math.min(boosts, 3);
        for (int i = rocketCount - 1; i >= 0; i--) {
            if (rocketDestroySeq[i] >= 0L && acked >= rocketDestroySeq[i] + 1L) {
                removeRocket(i);
            }
        }
        lastGlideMode = mode;
        lastTickAcked = acked;
        glideStartThisTick = false;
    }

    /** A firework rocket spawned at this player (attached rockets spawn on the player). */
    public void onRocketSpawn(int id) {
        if (rocketCount == rocketIds.length) {
            removeRocket(0);
        }
        rocketIds[rocketCount] = id;
        rocketSpawnSeq[rocketCount] = transactions.sentSeq();
        rocketDestroySeq[rocketCount] = -1L;
        rocketCount++;
    }

    private void onRocketDestroy(int id) {
        for (int i = 0; i < rocketCount; i++) {
            if (rocketIds[i] == id && rocketDestroySeq[i] < 0L) {
                rocketDestroySeq[i] = transactions.sentSeq();
            }
        }
    }

    private void removeRocket(int i) {
        int last = --rocketCount;
        rocketIds[i] = rocketIds[last];
        rocketSpawnSeq[i] = rocketSpawnSeq[last];
        rocketDestroySeq[i] = rocketDestroySeq[last];
    }

    public void handleTeleportConfirm() {
        boolean expected = pendingServerTeleports > 0;
        confirmedRelative = 0;
        if (pendingServerTeleports > 0) {
            confirmedRelative = teleportRelative[teleportHead];
            teleportHead = (teleportHead + 1) % teleportRelative.length;
            teleportSkipReported = false;
            pendingServerTeleports--;
        }
        teleportConfirmed = true;
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.TELEPORT_CONFIRM);
                check.onTeleportConfirm(expected);
            }
        }
    }

    public void handlePlace(int bx, int by, int bz, int face, float cx, float cy, float cz, boolean mainHand,
                            boolean inside, int sequence, long now) {
        actionThisTick = true;
        Actions.Place p = places[Math.min(placeCount, places.length - 1)];
        if (placeCount < places.length) {
            placeCount++;
        }
        p.tick = tick;
        p.nanos = now;
        p.x = bx;
        p.y = by;
        p.z = bz;
        p.face = face;
        p.cursorX = cx;
        p.cursorY = cy;
        p.cursorZ = cz;
        p.mainHand = mainHand;
        p.insideBlock = inside;
        p.sequence = sequence;
        p.px = x;
        p.py = y;
        p.pz = z;
        p.ppx = prevX;
        p.lowPose = tick - lowPoseTick <= 3L;
        p.ppy = prevY;
        p.ppz = prevZ;
        p.sneaking = sneaking;
        p.preYaw = yaw;
        p.prePitch = pitch;
        p.clickedId = world.id(bx, by, bz);
        // 0.13.0: anchor and bed optimizers (HCsCR, and by its account the others) drop the player's
        // collision with a charged anchor or a bed it detonates on the click, before the server's
        // explosion arrives. The server removes that block anyway; until it has answered this action
        // the block may already be air for the client.
        BlockTable bt = BlockTable.get();
        if (bt.anchorCharge(p.clickedId) > 1 && world.anchorExplodes()) {
            world.predict(bx, by, bz, 0, tick + 20 + rttTicks(), sequence);
        } else if (bt.bedConnected(p.clickedId) > 0 && world.bedExplodes()) {
            int d = bt.bedConnected(p.clickedId) - 1;
            world.predict(bx, by, bz, 0, tick + 20 + rttTicks(), sequence);
            world.predict(bx + FACE_X[d], by, bz + FACE_Z[d], 0, tick + 20 + rttTicks(), sequence);
        }
        // The client predicts its own placement immediately: treat the neighbouring cell as
        // possibly solid until the server's answer (or a timeout).
        if (face >= 0 && face < 6 && (BlockTable.get().flags(p.clickedId) & BlockTable.REPLACEABLE) == 0
                && blockInHand(mainHand)) {
            int nx = bx + FACE_X[face];
            int ny = by + FACE_Y[face];
            int nz = bz + FACE_Z[face];
            int cube = BlockTable.get().fullCubeId();
            if (cube >= 0 && (BlockTable.get().flags(world.serverId(nx, ny, nz)) & BlockTable.REPLACEABLE) != 0) {
                world.predict(nx, ny, nz, cube, tick + 20 + rttTicks(), sequence);
            }
        }
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.PLACE);
                check.onPlace(p);
            }
        }
    }

    private boolean digOpen;
    private long digOpenKey;

    public void handleDig(int action, int bx, int by, int bz, int face, int sequence) {
        actionThisTick = action == Actions.DIG_START || action == Actions.DIG_FINISH || action == Actions.DIG_CANCEL;
        if (action == Actions.DIG_RELEASE_USE) {
            // TridentItem.releaseUsing needs at least 10 ticks of use (the client's own count: a
            // client standing still sends no movement packets, so real time counts as well).
            float strength = useHandMain ? riptideMain : riptideOff;
            boolean charged = tick - useStartTick >= 10L || System.nanoTime() - useArrivalNanos >= 450_000_000L;
            if (useActive && strength > 0.0F && charged) {
                riptidePending = strength;
            }
            useActive = false;
            useEnded = true;
        }
        if (action == Actions.DIG_SWAP_OFFHAND || action == Actions.DIG_DROP || action == Actions.DIG_DROP_ALL) {
            lastInventoryActivityTick = tick;
        }
        if (action == Actions.DIG_SWAP_OFFHAND && mainHandTotem()) {
            totemProbe.onResponse("swap");
        }
        if (action == Actions.DIG_START) {
            miningActive = true;
            miningUntilTick = tick + 6L;
            int digMode = clientState.latest().gameMode();
            oreProbe.onDigStart(bx, by, bz, x, y + (sneaking ? 1.27 : 1.62) * eyeScale(), z, digMode == 0 || digMode == 2, blockSender);
        } else if (action == Actions.DIG_FINISH || action == Actions.DIG_CANCEL) {
            miningActive = false;
            miningUntilTick = tick + 6L;
        }
        // The client's dig state (MultiPlayerGameMode.isDestroying / destroyBlockPos). This model
        // only ever stays open longer than the client's: the client may also end a dig silently
        // (block gone), never the other way round, so a STOP or ABORT it rejects is impossible.
        long digKey = ClientWorld.blockKey(bx, by, bz);
        boolean validSequence = true;
        boolean otherOpen = false;
        if (action == Actions.DIG_START) {
            digOpen = true;
            digOpenKey = digKey;
        } else if (action == Actions.DIG_FINISH || action == Actions.DIG_CANCEL) {
            validSequence = digOpen && digOpenKey == digKey;
            otherOpen = digOpen && !validSequence;
            if (validSequence) {
                digOpen = false;
            }
        }
        Actions.Dig d = digs[Math.min(digCount, digs.length - 1)];
        if (digCount < digs.length) {
            digCount++;
        }
        d.tick = tick;
        d.action = action;
        d.x = bx;
        d.y = by;
        d.z = bz;
        d.face = face;
        d.sequence = sequence;
        d.px = x;
        d.py = y;
        d.pz = z;
        d.ppx = prevX;
        d.lowPose = tick - lowPoseTick <= 3L;
        d.ppy = prevY;
        d.ppz = prevZ;
        d.sneaking = sneaking;
        d.blockId = world.id(bx, by, bz);
        d.validSequence = validSequence;
        d.otherOpen = otherOpen;
        // A break the vanilla client would not have made is no prediction it can be showing: a
        // STOP with no open dig (NoWeb / Velocity "dig" bypasses) must not hand the client air.
        if ((action == Actions.DIG_FINISH && validSequence) || (action == Actions.DIG_START && clientState.latest().gameMode() == 1)) {
            world.predict(bx, by, bz, 0, tick + 20 + rttTicks(), sequence);
        }
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.DIG);
                check.onDig(d);
            }
        }
    }

    public void handleUseItem(boolean mainHand, int sequence, float useYaw, float usePitch) {
        actionThisTick = true;
        long now = System.nanoTime();
        // Vanilla's handleKeybinds never calls startUseItem while the player is using an item, so
        // a USE_ITEM while the server still runs the client's previous use (no release, no
        // main-hand slot change, not at its natural end, no server-side inventory change) is a
        // re-sent use: NoSlow modes do this to restart an anticheat's item-use tracking.
        boolean repeat = useActive && !useEnded && handRaised;
        int remaining = serverUseRemaining;
        boolean whileUsing = repeat && remaining > rttTicks() + 4 && playerInventoryUpdateNanos < useArrivalNanos;
        if (!repeat) {
            // A re-sent use does not restart the server's use (startUsingItem is a no-op while
            // using), so it must not restart the slowdown clock either.
            useStartTick = tick;
            useHandMain = mainHand;
            useArrivalNanos = now;
        }
        useActive = true;
        useEnded = false;
        lastUseItemTick = tick;
        Actions.Use u = uses[Math.min(useCount, uses.length - 1)];
        if (useCount < uses.length) {
            useCount++;
        }
        u.tick = tick;
        u.mainHand = mainHand;
        u.sequence = sequence;
        u.yaw = useYaw;
        u.pitch = usePitch;
        u.preYaw = yaw;
        u.prePitch = pitch;
        u.preDeltaYaw = deltaYaw;
        u.preDeltaPitch = deltaPitch;
        u.preHadRotation = lastPacketHadRotation;
        u.whileUsing = whileUsing;
        u.serverRemaining = remaining;
        u.activeMainHand = useHandMain;
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.USE);
                check.onUseItem(u);
            }
        }
    }

    public void handleHeldSlot(int slot) {
        lastInventoryActivityTick = tick;
        int previous = lastClientSlot;
        boolean echo = slot == serverSlotEcho;
        if (echo) {
            serverSlotEcho = -1;
        }
        lastClientSlot = slot;
        heldSlot = slot;
        slotChangedTick = tick;
        slotPacketsSinceFlying++;
        if (useHandMain && slot != previous) {
            // Server and client both stop only a main-hand use on a slot change
            // (handleSetCarriedItem, LivingEntity.updatingUsingItem); an offhand use continues.
            useActive = false;
            useEnded = true;
        }
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.SLOT);
                check.onHeldSlot(slot, previous, echo);
            }
        }
    }

    public void handleClick(int windowId, int slot, int button, int mode, boolean totemToOffhand, int changed, long now) {
        handleClick(windowId, slot, button, mode, totemToOffhand, changed, null, null, now);
    }

    /**
     * CLICK_WINDOW. {@code changedSlots}/{@code changedTypes} are the client's predicted slot
     * contents after the click (item type keys, 0 = empty), applied to the container model.
     */
    public void handleClick(int windowId, int slot, int button, int mode, boolean totemToOffhand, int changed,
                            int[] changedSlots, int[] changedTypes, long now) {
        Actions.Click c = click;
        lastInventoryActivityTick = tick;
        boolean container = windowId > 0 && windowId == openWindowId;
        c.container = container;
        c.containerSeq = container ? containerOpenSeq : -1L;
        c.ackedSeq = transactions.ackedSeq();
        c.itemType = container && slot >= 0 && slot < containerSize ? containerItems[slot] : 0;
        c.firstInContainer = container && !containerClicked;
        c.containerVisibleNanos = container ? containerVisibleNanos : 0L;
        c.windowIdReused = container && windowId == previousWindowId;
        c.menuType = windowId == 0 ? SlotLayout.PLAYER_INVENTORY : container ? containerMenuType : SlotLayout.UNKNOWN;
        if (container) {
            containerClicked = true;
        }
        c.tick = tick;
        c.nanos = now;
        c.windowId = windowId;
        c.slot = slot;
        c.button = button;
        c.mode = mode;
        c.totemToOffhand = totemToOffhand;
        c.changedSlots = changed;
        lastClickTick = tick;
        if (windowId == 0 && totemToOffhand) {
            totemProbe.onResponse("click");
        }
        if (windowId == 0) {
            inventoryOpenGuess = true;
        }
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.CLICK);
                check.onClick(c);
            }
        }
        if (container) {
            if (mode == 1 && slot >= 0 && slot < containerSize) {
                containerItems[slot] = 0;  // quick-moved out
            }
            if (changedSlots != null) {
                for (int i = 0; i < changedSlots.length; i++) {
                    int s2 = changedSlots[i];
                    if (s2 >= 0 && s2 < containerSize) {
                        containerItems[s2] = changedTypes[i];
                    }
                }
            }
        }
    }

    public void handleCloseWindow(int windowId) {
        inventoryOpenGuess = false;
        if (windowId == openWindowId) {
            openWindowId = -1;
        }
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.CLOSE);
                check.onCloseWindow(windowId);
            }
        }
    }

    public void handleAbilities(boolean flying) {
        clientFlying = flying;
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.ABILITIES);
                check.onAbilities(flying);
            }
        }
    }

    // =====================================================================================
    // Outbound (server -> client), observed in the encoder
    // =====================================================================================

    public void onTransactionSent(int id, long now) {
        transactions.onSent(id, now);
        entities.onPingSent(transactions.sentSeq());
    }

    public void onSelfVelocity(double vx, double vy, double vz) {
        long tag = transactions.sentSeq();
        pushVelocityEvent(vx, vy, vz, PredictionContext.VELOCITY_SET, tag);
        for (Check check : checks) {
            if (check.enabled()) {
                check.onVelocitySent(vx, vy, vz, tag);
            }
        }
    }

    private void pushVelocityEvent(double vx, double vy, double vz, int mode, long tag) {
        if (evCount == MAX_VEL) {
            System.arraycopy(evX, 1, evX, 0, MAX_VEL - 1);
            System.arraycopy(evY, 1, evY, 0, MAX_VEL - 1);
            System.arraycopy(evZ, 1, evZ, 0, MAX_VEL - 1);
            System.arraycopy(evMode, 1, evMode, 0, MAX_VEL - 1);
            System.arraycopy(evTag, 1, evTag, 0, MAX_VEL - 1);
            evCount--;
        }
        evX[evCount] = vx;
        evY[evCount] = vy;
        evZ[evCount] = vz;
        evMode[evCount] = mode;
        evTag[evCount] = tag;
        evCount++;
    }

    /** Velocity for another entity passed through the encoder (knockback, explosions, ...). */
    public void onEntityVelocity(int entityId) {
        if (entityId == vehicleId && vehicleId >= 0) {
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onVehicleVelocity();
                }
            }
        }
        TrackedEntity e = entities.get(entityId);
        if (e != null) {
            // In flight for ~ackLag ticks, then the target flies for several more.
            e.knockbackUntilTick = tick + (transactions.sentSeq() - transactions.ackedSeq()) + KNOCKBACK_TICKS;
        }
    }

    public void onServerTeleport() {
        onServerTeleport(false, false, false);
    }

    /**
     * A server teleport; relative axes keep the client's velocity (vanilla handleMovePlayer only
     * zeroes the absolute ones), which real clients show after plugin teleports and relative /tp.
     */
    public void onServerTeleport(boolean relX, boolean relY, boolean relZ) {
        if (pendingServerTeleports < teleportRelative.length) {
            teleportSeq[(teleportHead + pendingServerTeleports) % teleportRelative.length] = transactions.sentSeq();
            teleportRelative[(teleportHead + pendingServerTeleports) % teleportRelative.length] =
                    (relX ? 1 : 0) | (relY ? 2 : 0) | (relZ ? 4 : 0);
        }
        pendingServerTeleports++;
        totemProbe.abort();
        decoyProbe.abort();
        ghostProbe.abort();
        resetChecks();
    }

    public void onWorldChange() {
        decoyProbe.abort();
        ghostProbe.abort();
        useActive = false;
        useEnded = true;
        entities.clear();
        world.clear();
        hasPosition = false;
        rotationInitialised = false;
        combatTargetId = -1;
        glideLocal = false;
        glideOffTag = -1L;
        glideOnTag = -1L;
        lastGlideMode = PredictionContext.GLIDE_NONE;
        rocketCount = 0;
        sprinting = false;
        sneaking = false;
        sneakingPrevTick = false;
        lastClientSlot = -1;
        engine.reset();
        evCount = 0;
        clientState.reset();
        aimProbe.clear();
        oreProbe.clear();
        totemProbe.clear();
        deferredBlocks.clear();
        resetChecks();
    }

    /** Explosion: the client adds {@code motion} to its velocity when it processes the packet. */
    public void onExplosion(double mx, double my, double mz) {
        if (mx != 0.0 || my != 0.0 || mz != 0.0) {
            pushVelocityEvent(mx, my, mz, PredictionContext.VELOCITY_ADD, transactions.sentSeq());
        }
        resetChecks();
    }

    /** Our own entity's metadata (shared flags) passed through the encoder. */
    /** Transaction tag of the last self shared-flags metadata (sprint / swim overwrite), or -1. */
    private long selfFlagsTag = -1L;

    /** The server's riptide flag for this player (latest value sent) and its transaction tag. */
    private boolean spinFlag;
    private long spinFlagTag = -1L;
    private long spinOffTick = Long.MIN_VALUE / 2;

    /**
     * Our own living-entity flags (0.10.0). The client takes the 0.6-high SPIN_ATTACK pose only
     * from this flag ({@code useRiptide} sets it on the server alone), at the tick end after it
     * processed the packet.
     */
    public void onSelfLivingFlags(boolean spin) {
        if (spin != spinFlag) {
            spinFlag = spin;
            spinFlagTag = transactions.sentSeq();
        }
    }

    /** The spin-attack pose may be the client's pose this tick. */
    private boolean spinPosePossible(long acked) {
        if (spinFlagTag < 0L) {
            return false;
        }
        if (spinFlag) {
            return acked >= spinFlagTag;            // on, possibly processed
        }
        if (acked <= spinFlagTag) {
            spinOffTick = tick;                     // off, possibly not processed yet
            return true;
        }
        return tick - spinOffTick <= 1L;            // the pose follows at the next tick end
    }

    /** Transaction tag of the last self shared-flags metadata with the glide bit off, or -1 (0.15.0). */
    private long selfGlideOffSeq = -1L;

    public void onSelfFlags(boolean sprintFlag, boolean fallFlyingFlag) {
        selfFlagsTag = transactions.sentSeq();
        if (!fallFlyingFlag) {
            selfGlideOffSeq = transactions.sentSeq();
        }
        clientState.onSelfSprintMetadata(sprintFlag, transactions.sentSeq());
        // Self entity data replaces the client's own shared flags when processed.
        if (!fallFlyingFlag && (glideLocal || glideOnTag >= 0L)) {
            glideOffTag = transactions.sentSeq();
        } else if (fallFlyingFlag && (!glideLocal || glideOffTag >= 0L)) {
            glideOnTag = transactions.sentSeq();
        }
    }

    public void onTotemPop() {
        totemProbe.abort();
        long seq = transactions.sentSeq();
        for (Check check : checks) {
            if (check.enabled()) {
                check.onTotemPop(seq);
            }
        }
    }

    public void onOpenWindow(int windowId) {
        onOpenWindow(windowId, SlotLayout.UNKNOWN);
    }

    /** OPEN_WINDOW with its menu type (registry id, {@link SlotLayout}). */
    public void onOpenWindow(int windowId, int menuType) {
        totemProbe.abort();
        containerMenuType = menuType;
        previousWindowId = openWindowId;
        openWindowId = windowId;
        containerOpenSeq = transactions.sentSeq();
        containerVisibleNanos = 0L;
        containerSize = 0;
        containerClicked = false;
    }

    /** WINDOW_ITEMS (full contents) for a window. */
    public void onWindowItems(int windowId, int[] types) {
        if (windowId <= 0) {
            playerInventoryUpdateNanos = System.nanoTime();
        }
        if (windowId != openWindowId || windowId <= 0) {
            return;
        }
        containerSize = Math.min(types.length, containerItems.length);
        System.arraycopy(types, 0, containerItems, 0, containerSize);
    }

    /** SET_SLOT for a window. */
    public void onSetSlot(int windowId, int slot, int type) {
        if (windowId <= 0) {
            playerInventoryUpdateNanos = System.nanoTime();
        }
        if (windowId == openWindowId && windowId > 0 && slot >= 0 && slot < containerSize) {
            containerItems[slot] = type;
        }
    }

    // ---- entity visibility ----

    /** Any entity spawn packet (all types) with its type key ("boat", "end_crystal", ...). */
    public void onEntitySpawn(int id, String type) {
        onEntitySpawn(id);
        if (type != null) {
            entityTypes.put(id, type);
        }
    }

    /** Any entity spawn packet (all types). */
    public void onEntitySpawn(int id) {
        aimProbe.forget(id);
        long seq = transactions.sentSeq();
        long destroyed = entityDestroySeq.remove(id);
        // A respawn of an id whose removal the client may not have processed yet: the old
        // instance may still be on screen, so the id is visible already.
        entitySpawnSeq.put(id, destroyed >= transactions.ackedSeq() ? 0L : seq);
    }

    public void onEntityDestroy(int id) {
        aimProbe.forget(id);
        onRocketDestroy(id);
        entityTypes.remove(id);
        if (id == vehicleId) {
            vehicleId = -1;
        }
        if (entitySpawnSeq.remove(id) >= 0L || joinObserved) {
            entityDestroySeq.put(id, transactions.sentSeq());
        }
        if (entityDestroySeq.size() > 4096) {
            long cutoff = transactions.ackedSeq() - 600L;
            entityDestroySeq.values().removeIf(v -> v < cutoff);
        }
    }

    /** JOIN_GAME: the client starts with an empty world. */
    public void onJoinGame() {
        joinObserved = true;
        entitySpawnSeq.clear();
        entityDestroySeq.clear();
        entityTypes.clear();
        vehicleId = -1;
    }

    /** SET_PASSENGERS passed through the encoder. */
    public void onSetPassengers(int vehicle, int[] passengers) {
        int self = selfEntityId();
        boolean riding = false;
        for (int p : passengers) {
            if (p == self) {
                riding = true;
                break;
            }
        }
        if (riding) {
            vehicleId = vehicle;
        } else if (vehicle == vehicleId) {
            vehicleId = -1;
        }
    }

    /** VEHICLE_MOVE from the client. */
    public void handleVehicleMove(double vx, double vy, double vz) {
        String type = vehicleId >= 0 ? entityTypes.get(vehicleId) : null;
        for (Check check : checks) {
            if (check.enabled()) {
                check.onVehicleMove(vx, vy, vz, type);
            }
        }
    }

    /**
     * 0.12.0: PLAYER_INPUT (steer vehicle). True if the input is impossible for a vanilla client
     * (BadPackets/Steer flagged it) and the packet should be refused.
     */
    public boolean handleSteer(float sideways, float forward) {
        boolean refuse = false;
        for (Check check : checks) {
            if (check instanceof dev.augur.check.impl.packet.BadPackets.Steer s && s.enabled()) {
                refuse |= s.onSteer(sideways, forward);
            }
        }
        return refuse;
    }

    /** START_RIDING_JUMP (ENTITY_ACTION) with the jump-bar power the client also applies. */
    public void handleRidingJump(int power) {
        for (Check check : checks) {
            if (check.enabled()) {
                check.onRidingJump(power);
            }
        }
    }

    // ---- the vehicle as the server sees it (main thread) ----
    private volatile int bukkitVehicleId = -1;
    private volatile double vehicleSaddledSpeed = -1.0;
    private volatile double vehicleJumpStrength;
    private volatile int vehicleJumpBoost;
    private volatile double vehicleStepHeight = 1.0;
    private volatile boolean vehicleGravityChanged;

    /**
     * Main thread: the player's vehicle and what bounds its movement. {@code saddledSpeed} is the
     * largest movement speed the rider's client can give it ({@code getSaddledSpeed}), or negative
     * for vehicles the client does not control as a ridden mob.
     */
    public void setVehicleState(int id, double saddledSpeed, double jumpStrength, int jumpBoost, double stepHeight,
                                boolean gravityChanged) {
        this.vehicleSaddledSpeed = saddledSpeed;
        this.vehicleJumpStrength = jumpStrength;
        this.vehicleJumpBoost = jumpBoost;
        this.vehicleStepHeight = stepHeight;
        this.vehicleGravityChanged = gravityChanged;
        this.bukkitVehicleId = id;
    }

    /** The Bukkit-side state applies to the vehicle the client rides now. */
    public boolean vehicleStateKnown() {
        return bukkitVehicleId >= 0 && bukkitVehicleId == vehicleId;
    }

    public double vehicleSaddledSpeed() {
        return vehicleSaddledSpeed;
    }

    public double vehicleJumpStrength() {
        return vehicleJumpStrength;
    }

    public int vehicleJumpBoost() {
        return vehicleJumpBoost;
    }

    public double vehicleStepHeight() {
        return vehicleStepHeight;
    }

    public boolean vehicleGravityChanged() {
        return vehicleGravityChanged;
    }

    public int vehicleId() {
        return vehicleId;
    }

    /** The server moved the player's vehicle. */
    public void onServerVehicleMove() {
        for (Check check : checks) {
            check.onVehicleTeleport();
        }
    }

    /** Unit tests: the client rides entity {@code id} of the given type. */
    public void setTestVehicle(int id, String type) {
        vehicleId = id;
        entityTypes.put(id, type);
    }

    /** What the client can know about entity {@code id} right now (ENTITY_* constants). */
    public int entityVisibility(int id) {
        long acked = transactions.ackedSeq();
        long spawn = entitySpawnSeq.get(id);
        if (spawn >= 0L) {
            return acked >= spawn ? ENTITY_VISIBLE : ENTITY_NOT_YET;
        }
        long destroyed = entityDestroySeq.get(id);
        if (destroyed >= 0L) {
            // Allow a frame of stale crosshair target after the removal was processed.
            return acked >= destroyed + 3L ? ENTITY_REMOVED : ENTITY_VISIBLE;
        }
        return joinObserved && id != selfEntityId() ? ENTITY_UNKNOWN : ENTITY_VISIBLE;
    }

    // ---- keepalives ----

    /** Outbound KEEP_ALIVE: remember which pings precede it. */
    public void onKeepAliveSent(long id) {
        int i = keepAliveNext;
        keepAliveIds[i] = id;
        keepAliveSeq[i] = transactions.sentSeq();
        keepAliveNext = (i + 1) % keepAliveIds.length;
    }

    /** Inbound KEEP_ALIVE reply. */
    public void handleKeepAliveReply(long id) {
        long seq = -1L;
        for (int i = 0; i < keepAliveIds.length; i++) {
            if (keepAliveIds[i] == id && keepAliveSeq[i] >= 0L) {
                seq = keepAliveSeq[i];
                keepAliveSeq[i] = -1L;
                break;
            }
        }
        for (Check check : checks) {
            if (check.enabled()) {
                check.onKeepAlive(seq);
            }
        }
    }

    // ---- inbound rate ----

    /** Every inbound PLAY packet (cheap; checks are told once per second). */
    public void countInbound(long now) {
        if (inboundWindowStart == 0L) {
            inboundWindowStart = now;
        }
        inboundCount++;
        long elapsed = now - inboundWindowStart;
        if (elapsed >= 1_000_000_000L) {
            int count = inboundCount;
            inboundCount = 0;
            inboundWindowStart = now;
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onInboundRate(count, elapsed);
                }
            }
        }
    }

    // ---- main thread -> netty hand-off ----

    /** Runs {@code task} on this player's netty event loop (directly in unit tests). */
    public void runOnNetty(Runnable task) {
        Object channel = user != null ? user.getChannel() : null;
        if (channel == null) {
            task.run();
        } else {
            ChannelHelper.runInEventLoop(channel, task);
        }
    }

    /**
     * Main thread: the server processed an attack while it had this player blocking with a shield
     * for {@code usedTicks} ticks (server truth at that point of the packet stream).
     */
    public void postBlockingAttack(int targetId, int usedTicks) {
        runOnNetty(() -> {
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onBlockingAttack(targetId, usedTicks);
                }
            }
        });
    }

    /** Main thread: a fish bit this player's hook (the bite's entity data follows later this tick). */
    public void postFishBite() {
        runOnNetty(() -> {
            long seq = transactions.sentSeq();
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onFishBite(seq);
                }
            }
        });
    }

    /** Main thread: break progress per tick the server computed when it processed START_DESTROY. */
    public void postBreakSpeed(int x, int y, int z, float speed, boolean reliable) {
        runOnNetty(() -> {
            for (Check check : checks) {
                if (check.enabled()) {
                    check.onBreakSpeed(x, y, z, speed, reliable);
                }
            }
        });
    }

    /** A dig-speed effect (haste, mining fatigue, conduit power) or attribute changed for this player. */
    public void onDigSpeedChanged() {
        digSpeedChangedTick = tick;
    }

    public long digSpeedChangedTick() {
        return digSpeedChangedTick;
    }

    /** The last swing was a left click (not mining, placing or using an item). */
    public boolean lastSwingWasClick() {
        return swingIsClick;
    }

    /** Client tick of the last window click, hotbar change, offhand swap or drop. */
    public long lastInventoryActivityTick() {
        return lastInventoryActivityTick;
    }

    /** Last tick after which the client may have ticked without sending a movement packet. */
    public long lastIdleTick() {
        return lastIdleTick;
    }

    /** Median transaction RTT, refreshed every 16 pongs; safe to read from any thread. */
    public double cachedRttMillis() {
        return cachedRttMillis;
    }

    /** Asks the main thread to disconnect this player (crash / flood protection). */
    public void requestKick(String reason) {
        kickRequest = reason;
    }

    /** Main thread: takes a pending kick request. */
    public String takeKickRequest() {
        String r = kickRequest;
        kickRequest = null;
        return r;
    }

    /** Asks the main thread to run the configured punishment for {@code checkName}. */
    public void requestPunish(String checkName) {
        punishRequest = checkName;
    }

    public String takePunishRequest() {
        String r = punishRequest;
        punishRequest = null;
        return r;
    }

    public void onServerCloseWindow() {
        openWindowId = -1;
        inventoryOpenGuess = false;
    }

    public void onServerHeldSlot(int slot) {
        heldSlot = slot;
        slotChangedTick = tick;
        serverSlotChangedTick = tick;
        // The client sets its selected slot and, on its next tick, sends it back.
        serverSlotEcho = slot;
    }

    private void resetChecks() {
        for (Check check : checks) {
            check.onReset();
        }
    }

    private long rttTicks() {
        return Math.max(1L, Math.round(transactions.medianRttMillis() / 50.0));
    }

    // =====================================================================================
    // Main thread
    // =====================================================================================

    /** Copies Bukkit state the checks need. Main thread only. */
    public void refreshBukkitState(boolean exempt, String exemptReason, boolean exemptMovement, double movementSpeed,
                                   boolean serverSprinting, double blockFriction, double entityReach,
                                   double attackSpeed, int knockbackLevel, boolean handRaised, int foodLevel) {
        refreshBukkitState(exempt, exemptReason, exemptMovement, movementSpeed, serverSprinting, blockFriction,
                entityReach, attackSpeed, knockbackLevel, handRaised, foodLevel, 0, true, false);
    }

    /**
     * Main thread: riptide strengths of the held items and whether the player's feet or head cell is
     * rained on (0.10.0).
     */
    public void setRiptideState(float mainHand, float offHand, boolean rainedOn) {
        riptideMain = mainHand;
        riptideOff = offHand;
        if (rainedOn) {
            rainedOnNanos = System.nanoTime();
        }
    }

    // ---- powder snow (0.11.0) ----
    private volatile boolean leatherBoots;
    private volatile long bootsChangedNanos;
    private final long[] frozenNanos = new long[64];
    private final int[] frozenTicks = new int[64];
    private int frozenNext;

    /**
     * Main thread, every tick: whether the player wears leather boots (it may walk on powder snow)
     * and its frozen ticks, which the client turns into a movement-speed modifier from the synced
     * value (LivingEntity.tryAddFrost).
     */
    public void setPowderSnowState(boolean boots, int freezeTicks) {
        long now = System.nanoTime();
        if (boots != leatherBoots) {
            leatherBoots = boots;
            bootsChangedNanos = now;
        }
        synchronized (frozenTicks) {
            frozenNanos[frozenNext] = now;
            frozenTicks[frozenNext] = freezeTicks;
            frozenNext = (frozenNext + 1) % frozenTicks.length;
        }
    }

    /** Leather boots and the freezing modifiers the client may be using (see {@link PredictionContext#frost}). */
    private void fillPowderSnow(PredictionContext p) {
        long now = System.nanoTime();
        long window = (long) (transactions.medianRttMillis() * 1.0E6) + 400_000_000L;
        p.powderWalk = leatherBoots;
        p.powderWalkUncertain = now - bootsChangedNanos <= window;
        synchronized (frozenTicks) {
            // Newest first: thawing changes the value by 2 every tick, more values than fit.
            for (int k = 1; k <= frozenTicks.length; k++) {
                int i = Math.floorMod(frozenNext - k, frozenTicks.length);
                if (frozenNanos[i] != 0L && now - frozenNanos[i] <= window && frozenTicks[i] > 0) {
                    // LivingEntity.tryAddFrost: (double) (-0.05F * getPercentFrozen()), 140 ticks to freeze.
                    float percent = (float) Math.min(frozenTicks[i], 140) / 140.0F;
                    p.addFrost((double) (-0.05F * percent));
                }
            }
        }
    }

    /** Main thread: an elytra is in the main hand or offhand (it could be equipped by right-click). */
    /** 0.12.0: the server sent an elytra into the chest slot (SET_SLOT / WINDOW_ITEMS, window 0 slot 6). */
    public void onElytraSent() {
        elytraUsableNanos = System.nanoTime();
    }

    public void setElytraInHand(boolean held) {
        if (held) {
            elytraInHandNanos = System.nanoTime();
        }
    }

    public void refreshBukkitState(boolean exempt, String exemptReason, boolean exemptMovement, double movementSpeed,
                                   boolean serverSprinting, double blockFriction, double entityReach,
                                   double attackSpeed, int knockbackLevel, boolean handRaised, int foodLevel,
                                   int useRemaining, boolean useMainHand, boolean elytraUsable) {
        dev.augur.record.Journal j = journal;
        if (j != null) {
            j.bukkit(movementSpeed, serverSprinting, blockFriction, entityReach, attackSpeed, knockbackLevel, handRaised,
                    foodLevel, useRemaining, useMainHand, System.nanoTime());
        }
        this.serverUseRemaining = useRemaining;
        this.serverUseMainHand = useMainHand;
        this.elytraUsable = elytraUsable;
        if (elytraUsable) {
            this.elytraUsableNanos = System.nanoTime();
        }
        this.exempt = exempt;
        this.exemptReason = exemptReason;
        this.exemptMovement = exemptMovement;
        this.movementSpeed = movementSpeed;
        this.serverSprinting = serverSprinting;
        this.blockFriction = blockFriction;
        this.entityReach = entityReach;
        this.attackSpeed = attackSpeed;
        this.knockbackLevel = knockbackLevel;
        this.handRaised = handRaised;
        this.foodLevel = foodLevel;
    }

    /** Sends one transaction ping. Main thread only. */
    public void sendTransaction() {
        if (user == null || user.getEncoderState() != ConnectionState.PLAY) {
            return;
        }
        int id = transactions.nextId();
        if (id != 0) {
            user.sendPacket(new WrapperPlayServerPing(id));
        }
    }

    // =====================================================================================
    // Accessors
    // =====================================================================================

    static final int[] FACE_X = {0, 0, 0, 0, -1, 1};
    static final int[] FACE_Y = {-1, 1, 0, 0, 0, 0};
    static final int[] FACE_Z = {0, 0, -1, 1, 0, 0};

    public AlertSink sink() {
        return sink;
    }

    /** Set while this player is being recorded (see {@code dev.augur.record.Recorder}). */
    public volatile dev.augur.record.Journal journal;

    public boolean sprinting() {
        return sprinting;
    }

    /** A server teleport is waiting for the client's confirmation (or its position answer). */
    public boolean teleportPending() {
        return pendingServerTeleports > 0 || teleportConfirmed;
    }

    public boolean sneaking() {
        return sneaking;
    }

    public User user() {
        return user;
    }

    public int selfEntityId() {
        return user != null ? user.getEntityId() : testEntityId;
    }

    /** Unit tests only. */
    public void setTestEntityId(int id) {
        this.testEntityId = id;
    }

    public Check[] checks() {
        return checks;
    }

    public long tick() {
        return tick;
    }

    /** Last client tick on which the player was not in range of / facing its combat target. */
    public long lastDisengagedTick() {
        return lastDisengagedTick;
    }

    public int combatTargetId() {
        return combatTargetId;
    }

    /** Ticks since this player last attacked. */
    public long ticksSinceAttack() {
        return testAlwaysInCombat ? 0L : tick - lastAttackTick;
    }

    private boolean testAlwaysInCombat;

    /** Offline replays of recorded human input: judge every tick as a combat tick (worst case). */
    public void setTestAlwaysInCombat(boolean always) {
        testAlwaysInCombat = always;
    }

    public boolean isSprinting() {
        return sprinting;
    }

    public boolean isSneaking() {
        return sneaking;
    }

    public boolean isExempt() {
        return exempt;
    }

    /**
     * The player's own scale attribute as its client has it (0.13.0): its box and eye heights scale
     * with it. NaN while a change is still in flight (the client may have either value).
     */
    public double ownScale() {
        double a = clientState.confirmed().scale();
        double b = clientState.latest().scale();
        // The client resizes itself after the first tick's move (LivingEntity.tick refreshes dirty
        // attributes after aiStep), and attacks are picked before that tick: one more tick of doubt.
        return a == b && tick - scaleChangedTick > 1 ? a : Double.NaN;
    }

    private double lastConfirmedScale = 1.0;
    private long scaleChangedTick = Long.MIN_VALUE / 2;

    /** Eye-height factor for geometry: {@link #ownScale()}, or the newest scale while one is in flight. */
    public double eyeScale() {
        double s = ownScale();
        return Double.isNaN(s) ? clientState.latest().scale() : s;
    }

    /**
     * Exempt from vehicle checks: riding itself exempts the player's own movement checks
     * ("vehicle"), but the vehicle's movement is what the vehicle checks judge.
     */
    public boolean isExemptForVehicle() {
        return exempt && !"vehicle".equals(exemptReason);
    }

    public boolean isExemptMovement() {
        return exempt || exemptMovement;
    }

    public double movementSpeed() {
        return movementSpeed;
    }

    public boolean serverSprinting() {
        return serverSprinting;
    }

    public double blockFriction() {
        return blockFriction;
    }

    public double entityReach() {
        return entityReach;
    }

    public double transactionPingMillis() {
        return transactions.medianRttMillis();
    }

    public int heldSlot() {
        return heldSlot;
    }

    public long slotChangedTick() {
        return slotChangedTick;
    }

    public boolean useActive() {
        return useActive;
    }

    public boolean handRaised() {
        return handRaised;
    }

    public int foodLevel() {
        return foodLevel;
    }

    public int openWindowId() {
        return openWindowId;
    }

    public boolean inventoryOpenGuess() {
        return inventoryOpenGuess;
    }

    public long lastClickTick() {
        return lastClickTick;
    }

    public boolean clientFlying() {
        return clientFlying;
    }

    public boolean fallFlying() {
        return glideLocal;
    }

    public PredictionEngine engine() {
        return engine;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    public float yaw() {
        return yaw;
    }

    public float pitch() {
        return pitch;
    }

    public boolean onGround() {
        return onGround;
    }

    public long lastSprintChangeTick() {
        return sprintChangedTick;
    }

    public double attackSpeed() {
        return attackSpeed;
    }
}
