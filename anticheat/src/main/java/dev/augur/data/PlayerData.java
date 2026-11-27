package dev.augur.data;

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
    private int attacksSinceFlying;
    private int swingsSinceFlying;
    private int heldSlot;
    private int lastClientSlot = -1;
    private int serverSlotEcho = -1;
    private long slotChangedTick = Long.MIN_VALUE / 2;
    private boolean clientFlying;
    private boolean fallFlying;

    // ---- combat state ----
    /** Client tick counter value when the attack strength ticker was last reset. */
    private long strengthResetTick = Long.MIN_VALUE / 2;
    private boolean actionThisTick;

    // ---- item use ----
    private boolean useActive;
    private long useStartTick = Long.MIN_VALUE / 2;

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
    private volatile int foodLevel = 20;
    private volatile int testEntityId = -1;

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
        this.engagementDistance = config.check("autoclicker").getDouble("engagement-distance", 4.0);
        this.engagementAngle = config.check("autoclicker").getDouble("engagement-angle", 60.0);
        this.predictionEnabled = config.check("simulation").enabled();
        this.engine = new PredictionEngine(config.check("simulation").getDouble("threshold", 0.003));
        this.checks = CheckRegistry.create(this, config);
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
        } else {
            c.targetViewKnown = false;
        }
        c.targetId = combatTargetId;
        boolean engaged = false;
        if (c.targetViewKnown) {
            double ex = x;
            double ey = y + 1.62;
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
        if (gap) {
            lastIdleTick = tick;
        }
        lastFlyingNanos = now;
        if (!teleport) {
            entities.advanceViews(acked, transactions.sentSeq());
        }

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

        lastPacketHadRotation = c.rotationChanged;
        lastPacketHadPosition = positionChanged;
        attacksSinceFlying = 0;
        swingsSinceFlying = 0;
        actionThisTick = false;
        sneakingPrevTick = sneaking;
        world.expirePredictions(tick);
    }

    private PredictionResult predict(boolean positionChanged, boolean teleport, boolean gap, long now) {
        PredictionContext p = pctx;
        p.resetTick();
        p.world = world;
        p.table = BlockTable.get();
        p.tick = tick;
        p.x = x;
        p.y = y;
        p.z = z;
        p.positionChanged = positionChanged;
        p.onGround = onGround;
        p.yaw = yaw;
        p.teleport = teleport;
        String reason = exemptReason;
        if (exempt) {
            p.exempt = true;
            p.exemptReason = reason != null ? reason : "bukkit";
        } else if (fallFlying) {
            p.exempt = true;
            p.exemptReason = "elytra";
        } else if (clientFlying) {
            p.exempt = true;
            p.exemptReason = "flying";
        } else if (BlockTable.get().size() <= 1) {
            p.exempt = true;
            p.exemptReason = "no-block-table";
        }
        p.sprinting = sprinting;
        p.sprintUncertain = tick - sprintChangedTick <= 1;
        p.shiftDown = sneaking;
        p.shiftPrevious = sneakingPrevTick;
        p.shiftUncertain = tick - sneakChangedTick <= 2;
        p.useItemPossible = useActive || handRaised;
        p.useItemCertain = useActive && handRaised && tick - useStartTick >= 4;
        p.skippedTicksPossible = gap || !lastPacketHadPosition;
        p.pushPossible = pushPossible();
        p.needNoInputOffset = inventoryOpenGuess || openWindowId >= 0;
        p.versionCount = clientState.possibleVersions(p.versions);
        p.modifierCount = clientState.possibleModifiers(p.modifiers);

        // Sprint-hit slowdowns (Player.attack on a RemotePlayer: x0.6 horizontal when sprinting with
        // a charged attack, or with a knockback weapon).
        int playerHits = 0;
        int certainHits = 0;
        int possibleHits = 0;
        boolean sprintHitUsed = false;
        boolean stableItem = tick - slotChangedTick > 5;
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
                if (charged && stableItem) {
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

        PredictionResult r = engine.process(p);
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

    private boolean pushPossible() {
        // Other players overlapping our hitbox push us by up to 0.05 per tick (client-side).
        return entities.anyPlayerNear(x, y, z, 0.65, 1.9);
    }

    public void handleAttack(int targetId, long now) {
        combatTargetId = targetId;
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
        r.targetKnown = target != null && target.buildCandidateBox(idleRecently, r.candidateBox);
        if (target != null && target.hasView()) {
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
    }

    public void handleInteract(int targetId) {
        actionThisTick = true;
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.INTERACT);
                check.onInteract(targetId);
            }
        }
    }

    public void handleSwing(long now) {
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
        boolean matched = transactions.onPong(id, now);
        if (ours) {
            long acked = transactions.ackedSeq();
            clientState.acknowledge(acked);
            world.acknowledge(acked);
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

    /** START_FALL_FLYING (elytra). */
    public void handleStartFallFlying() {
        fallFlying = true;
    }

    public void handleTeleportConfirm() {
        boolean expected = pendingServerTeleports > 0;
        if (pendingServerTeleports > 0) {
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
        p.ppy = prevY;
        p.ppz = prevZ;
        p.sneaking = sneaking;
        p.clickedId = world.id(bx, by, bz);
        // The client predicts its own placement immediately: treat the neighbouring cell as
        // possibly solid until the server's answer (or a timeout).
        if (face >= 0 && face < 6 && (BlockTable.get().flags(p.clickedId) & BlockTable.REPLACEABLE) == 0) {
            int nx = bx + FACE_X[face];
            int ny = by + FACE_Y[face];
            int nz = bz + FACE_Z[face];
            int cube = BlockTable.get().fullCubeId();
            if (cube >= 0 && (BlockTable.get().flags(world.serverId(nx, ny, nz)) & BlockTable.REPLACEABLE) != 0) {
                world.predict(nx, ny, nz, cube, tick + 20 + rttTicks());
            }
        }
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.PLACE);
                check.onPlace(p);
            }
        }
    }

    public void handleDig(int action, int bx, int by, int bz, int face, int sequence) {
        actionThisTick = action == Actions.DIG_START || action == Actions.DIG_FINISH || action == Actions.DIG_CANCEL;
        if (action == Actions.DIG_RELEASE_USE) {
            useActive = false;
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
        d.ppy = prevY;
        d.ppz = prevZ;
        d.sneaking = sneaking;
        d.blockId = world.id(bx, by, bz);
        if (action == Actions.DIG_FINISH || (action == Actions.DIG_START && clientState.latest().gameMode() == 1)) {
            world.predict(bx, by, bz, 0, tick + 20 + rttTicks());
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
        useActive = true;
        useStartTick = tick;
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
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.USE);
                check.onUseItem(u);
            }
        }
    }

    public void handleHeldSlot(int slot) {
        int previous = lastClientSlot;
        boolean echo = slot == serverSlotEcho;
        if (echo) {
            serverSlotEcho = -1;
        }
        lastClientSlot = slot;
        heldSlot = slot;
        slotChangedTick = tick;
        useActive = false;
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.SLOT);
                check.onHeldSlot(slot, previous, echo);
            }
        }
    }

    public void handleClick(int windowId, int slot, int button, int mode, boolean totemToOffhand, int changed, long now) {
        Actions.Click c = click;
        c.tick = tick;
        c.nanos = now;
        c.windowId = windowId;
        c.slot = slot;
        c.button = button;
        c.mode = mode;
        c.totemToOffhand = totemToOffhand;
        c.changedSlots = changed;
        lastClickTick = tick;
        if (windowId == 0) {
            inventoryOpenGuess = true;
        }
        for (Check check : checks) {
            if (check.enabled()) {
                check.onPacketOrder(PacketKind.CLICK);
                check.onClick(c);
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
        TrackedEntity e = entities.get(entityId);
        if (e != null) {
            // In flight for ~ackLag ticks, then the target flies for several more.
            e.knockbackUntilTick = tick + (transactions.sentSeq() - transactions.ackedSeq()) + KNOCKBACK_TICKS;
        }
    }

    public void onServerTeleport() {
        pendingServerTeleports++;
        resetChecks();
    }

    public void onWorldChange() {
        entities.clear();
        world.clear();
        hasPosition = false;
        rotationInitialised = false;
        combatTargetId = -1;
        fallFlying = false;
        sprinting = false;
        sneaking = false;
        sneakingPrevTick = false;
        lastClientSlot = -1;
        engine.reset();
        evCount = 0;
        clientState.reset();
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
    public void onSelfFlags(boolean sprintFlag, boolean fallFlyingFlag) {
        clientState.onSelfSprintMetadata(sprintFlag, transactions.sentSeq());
        if (!fallFlyingFlag) {
            fallFlying = false;
        } else {
            fallFlying = true;
        }
    }

    public void onTotemPop() {
        long seq = transactions.sentSeq();
        for (Check check : checks) {
            if (check.enabled()) {
                check.onTotemPop(seq);
            }
        }
    }

    public void onOpenWindow(int windowId) {
        openWindowId = windowId;
    }

    public void onServerCloseWindow() {
        openWindowId = -1;
        inventoryOpenGuess = false;
    }

    public void onServerHeldSlot(int slot) {
        heldSlot = slot;
        slotChangedTick = tick;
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
        return tick - lastAttackTick;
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
        return fallFlying;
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
