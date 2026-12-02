package dev.augur.packet;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.InteractionHand;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientClickWindow;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCloseWindow;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPong;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientVehicleMove;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientSteerVehicle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAcknowledgeBlockChanges;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChangeGameState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityPositionSync;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerExplosion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnExperienceOrb;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUnloadChunk;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import dev.augur.data.Actions;
import dev.augur.data.PlayerData;
import dev.augur.data.PlayerDataManager;
import dev.augur.data.TrackedEntity;
import dev.augur.world.BlockTable;
import dev.augur.data.TransactionTracker;
import dev.augur.sim.PhysicsParams;
import dev.augur.world.EntitySizes;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Single PacketEvents listener. Runs at MONITOR priority and does not modify packets. It cancels
 * a packet in two cases only: inventory actions while a Probe/Totem stimulus is shown, and packets
 * a guard refuses ({@link dev.augur.guard.Guard}: attacks on unknown entities, out-of-reach hits,
 * hits from unexplained positions, early block breaks, attacks over the click cap). Wrappers are
 * constructed only for packet types we consume; everything else returns after a reference
 * comparison.
 */
public final class PacketHandler extends PacketListenerAbstract {
    private static final java.util.Set<String> DIG_EFFECTS = java.util.Set.of("haste", "mining_fatigue", "conduit_power");
    private final PlayerDataManager players;

    public PacketHandler(PlayerDataManager players) {
        super(PacketListenerPriority.MONITOR);
        this.players = players;
    }

    private static boolean consumedInbound(PacketTypeCommon type) {
        return type == PacketType.Play.Client.INTERACT_ENTITY
                || type == PacketType.Play.Client.ANIMATION
                || type == PacketType.Play.Client.PONG
                || type == PacketType.Play.Client.ENTITY_ACTION
                || type == PacketType.Play.Client.TELEPORT_CONFIRM
                || type == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT
                || type == PacketType.Play.Client.PLAYER_DIGGING
                || type == PacketType.Play.Client.USE_ITEM
                || type == PacketType.Play.Client.HELD_ITEM_CHANGE
                || type == PacketType.Play.Client.CLICK_WINDOW
                || type == PacketType.Play.Client.CLOSE_WINDOW
                || type == PacketType.Play.Client.PLAYER_ABILITIES
                || type == PacketType.Play.Client.KEEP_ALIVE
                || type == PacketType.Play.Client.VEHICLE_MOVE
                || type == PacketType.Play.Client.STEER_VEHICLE;
    }

    private static boolean isElytra(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getType() == ItemTypes.ELYTRA;
    }

    /** Stable key for an item type (0 = empty). */
    static int itemKey(ItemStack stack) {
        if (stack == null || stack.isEmpty() || stack.getType() == null) {
            return 0;
        }
        int h = stack.getType().getName().hashCode();
        return h == 0 ? 1 : h;
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.isCancelled() || event.getConnectionState() != ConnectionState.PLAY) {
            return;
        }
        long start = System.nanoTime();
        try {
            receive(event);
        } finally {
            dev.augur.util.Perf.record(WrapperPlayClientPlayerFlying.isFlying(event.getPacketType())
                    ? dev.augur.util.Perf.MOVEMENT : dev.augur.util.Perf.OTHER_IN, System.nanoTime() - start);
        }
    }

    private void receive(PacketReceiveEvent event) {
        PacketTypeCommon type = event.getPacketType();
        PlayerData data = players.getOrCreate(event.getUser());
        if (data == null) {
            return;
        }
        long now = System.nanoTime();
        data.countInbound(now);
        data.guard.clear();
        boolean flying = WrapperPlayClientPlayerFlying.isFlying(type);
        if (!flying && !consumedInbound(type)) {
            return;
        }

        if (flying) {
            WrapperPlayClientPlayerFlying f = new WrapperPlayClientPlayerFlying(event);
            Location loc = f.getLocation();
            boolean pos = f.hasPositionChanged();
            boolean rot = f.hasRotationChanged();
            dev.augur.record.Journal j = data.journal;
            if (j != null) {
                j.flying(pos, loc.getX(), loc.getY(), loc.getZ(), rot, loc.getYaw(), loc.getPitch(), f.isOnGround(), now);
            }
            data.handleFlying(pos, pos ? loc.getX() : 0.0, pos ? loc.getY() : 0.0, pos ? loc.getZ() : 0.0,
                    rot, rot ? loc.getYaw() : 0.0F, rot ? loc.getPitch() : 0.0F, f.isOnGround(), now);
        } else if (type == PacketType.Play.Client.INTERACT_ENTITY) {
            WrapperPlayClientInteractEntity w = new WrapperPlayClientInteractEntity(event);
            if (data.decoyProbe.isDecoy(w.getEntityId())) {
                // A decoy (Probe/Decoy) exists only on this client: the server and the other checks
                // never see an attack or interaction on it.
                data.decoyProbe.onDecoyHit(w.getEntityId());
                event.setCancelled(true);
                return;
            }
            if (data.ghostProbe.isGhost(w.getEntityId())) {
                // An invisible ghost (Probe/Ghost, 0.14.0): likewise only on this client.
                data.ghostProbe.onGhostHit(w.getEntityId());
                event.setCancelled(true);
                return;
            }
            dev.augur.record.Journal j = data.journal;
            if (w.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
                if (j != null) {
                    j.attack(w.getEntityId(), now);
                }
                data.handleAttack(w.getEntityId(), now);
            } else {
                if (j != null) {
                    j.interact(w.getEntityId(), now);
                }
                data.handleInteract(w.getEntityId());
            }
            applyGuard(event, data, -1);
        } else if (type == PacketType.Play.Client.ANIMATION) {
            if (data.journal != null) {
                data.journal.swing(now);
            }
            data.handleSwing(now);
        } else if (type == PacketType.Play.Client.PONG) {
            int pongId = new WrapperPlayClientPong(event).getId();
            if (data.journal != null) {
                data.journal.pong(pongId, now);
            }
            data.handlePong(pongId, now);
        } else if (type == PacketType.Play.Client.ENTITY_ACTION) {
            WrapperPlayClientEntityAction w = new WrapperPlayClientEntityAction(event);
            dev.augur.record.Journal j = data.journal;
            if (j != null) {
                int code = switch (w.getAction()) {
                    case START_SPRINTING -> 1;
                    case STOP_SPRINTING -> 2;
                    case START_SNEAKING -> 3;
                    case STOP_SNEAKING -> 4;
                    case START_FLYING_WITH_ELYTRA -> 5;
                    default -> 0;
                };
                if (code > 0) {
                    j.action(code, now);
                }
            }
            switch (w.getAction()) {
                case START_SPRINTING -> data.handleSprint(true);
                case STOP_SPRINTING -> data.handleSprint(false);
                case START_SNEAKING -> data.handleSneak(true);
                case STOP_SNEAKING -> data.handleSneak(false);
                case START_FLYING_WITH_ELYTRA -> data.handleStartFallFlying();
                case START_JUMPING_WITH_HORSE -> data.handleRidingJump(w.getJumpBoost());
                default -> {
                }
            }
        } else if (type == PacketType.Play.Client.TELEPORT_CONFIRM) {
            if (data.journal != null) {
                data.journal.teleportConfirm(now);
            }
            data.handleTeleportConfirm();
        } else if (type == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT) {
            WrapperPlayClientPlayerBlockPlacement w = new WrapperPlayClientPlayerBlockPlacement(event);
            Vector3i p = w.getBlockPosition();
            Vector3f cursor = w.getCursorPosition();
            int face = w.getFaceId();
            data.handlePlace(p.getX(), p.getY(), p.getZ(), face >= 0 && face < 6 ? face : -1,
                    cursor.getX(), cursor.getY(), cursor.getZ(), w.getHand() == InteractionHand.MAIN_HAND,
                    w.getInsideBlock().orElse(false), w.getSequence(), now);
        } else if (type == PacketType.Play.Client.PLAYER_DIGGING) {
            WrapperPlayClientPlayerDigging w = new WrapperPlayClientPlayerDigging(event);
            int action = switch (w.getAction()) {
                case START_DIGGING -> Actions.DIG_START;
                case CANCELLED_DIGGING -> Actions.DIG_CANCEL;
                case FINISHED_DIGGING -> Actions.DIG_FINISH;
                case DROP_ITEM_STACK -> Actions.DIG_DROP_ALL;
                case DROP_ITEM -> Actions.DIG_DROP;
                case RELEASE_USE_ITEM -> Actions.DIG_RELEASE_USE;
                case SWAP_ITEM_WITH_OFFHAND -> Actions.DIG_SWAP_OFFHAND;
                default -> -1;
            };
            if (action >= 0) {
                Vector3i p = w.getBlockPosition();
                int face = w.getBlockFaceId();
                data.handleDig(action, p.getX(), p.getY(), p.getZ(), face >= 0 && face < 6 ? face : -1, w.getSequence());
                if (action == Actions.DIG_SWAP_OFFHAND && data.totemProbe.cancelInventoryActions()) {
                    event.setCancelled(true);
                }
                applyGuard(event, data, action == Actions.DIG_FINISH ? w.getSequence() : -1);
            }
        } else if (type == PacketType.Play.Client.USE_ITEM) {
            WrapperPlayClientUseItem w = new WrapperPlayClientUseItem(event);
            if (data.journal != null) {
                data.journal.useItem(w.getHand() == InteractionHand.MAIN_HAND, now);
            }
            data.handleUseItem(w.getHand() == InteractionHand.MAIN_HAND, w.getSequence(), w.getYaw(), w.getPitch());
        } else if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
            int slot = new WrapperPlayClientHeldItemChange(event).getSlot();
            if (data.journal != null) {
                data.journal.heldSlot(slot, now);
            }
            data.handleHeldSlot(slot);
        } else if (type == PacketType.Play.Client.CLICK_WINDOW) {
            WrapperPlayClientClickWindow w = new WrapperPlayClientClickWindow(event);
            boolean totem = false;
            int changed = 0;
            int[] changedSlots = null;
            int[] changedTypes = null;
            Optional<Map<Integer, ItemStack>> slots = w.getSlots();
            if (slots.isPresent()) {
                Map<Integer, ItemStack> map = slots.get();
                changed = map.size();
                ItemStack offhand = map.get(45);
                totem = w.getWindowId() == 0 && offhand != null && !offhand.isEmpty()
                        && offhand.getType() == ItemTypes.TOTEM_OF_UNDYING;
                // A totem moved into the held hotbar slot (the first half of a click + hand-swap
                // refill): the client holds it in the main hand before the server's next sample.
                ItemStack selected = map.get(36 + data.heldSlot());
                if (w.getWindowId() == 0 && selected != null && !selected.isEmpty()
                        && selected.getType() == ItemTypes.TOTEM_OF_UNDYING) {
                    data.claimMainHandTotem();
                }
                if (changed <= 128) {
                    changedSlots = new int[changed];
                    changedTypes = new int[changed];
                    int i = 0;
                    for (Map.Entry<Integer, ItemStack> e : map.entrySet()) {
                        changedSlots[i] = e.getKey() == null ? -1 : e.getKey();
                        changedTypes[i] = itemKey(e.getValue());
                        i++;
                    }
                }
            }
            int mode = w.getWindowClickType() == null ? -1 : w.getWindowClickType().ordinal();
            data.handleClick(w.getWindowId(), w.getSlot(), w.getButton(), mode, totem, changed,
                    changedSlots, changedTypes, now);
            if (w.getWindowId() == 0 && data.totemProbe.cancelInventoryActions()) {
                // The client was shown a fake empty offhand (Probe/Totem); the server's offhand
                // still holds the totem. The real inventory is re-sent right after the round.
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Client.CLOSE_WINDOW) {
            data.handleCloseWindow(new WrapperPlayClientCloseWindow(event).getWindowId());
        } else if (type == PacketType.Play.Client.PLAYER_ABILITIES) {
            data.handleAbilities(new WrapperPlayClientPlayerAbilities(event).isFlying());
        } else if (type == PacketType.Play.Client.KEEP_ALIVE) {
            data.handleKeepAliveReply(new WrapperPlayClientKeepAlive(event).getId());
        } else if (type == PacketType.Play.Client.VEHICLE_MOVE) {
            Vector3d v = new WrapperPlayClientVehicleMove(event).getPosition();
            data.handleVehicleMove(v.getX(), v.getY(), v.getZ());
        } else if (type == PacketType.Play.Client.STEER_VEHICLE) {
            WrapperPlayClientSteerVehicle w = new WrapperPlayClientSteerVehicle(event);
            if (data.handleSteer(w.getSideways(), w.getForward())) {
                // A non-finite or out-of-range steering input never reaches the server's mount code
                // (0.12.0; a public horse-fly addon sends NaN to break prediction maths).
                event.setCancelled(true);
            }
        }
    }

    /**
     * Refuses the packet just handled if a guard asked to (see {@link dev.augur.guard.Guard}).
     * A refused dig STOP is acknowledged to the client by its sequence, which makes the client
     * drop its predicted break and show the server's block again.
     */
    private static void applyGuard(PacketReceiveEvent event, PlayerData data, int digSequence) {
        int verdict = data.guard.take();
        if (verdict < 0) {
            return;
        }
        String details = data.guard.takenDetails();
        event.setCancelled(true);
        if (verdict == dev.augur.guard.Guard.BREAK && digSequence > 0) {
            event.getUser().sendPacket(new WrapperPlayServerAcknowledgeBlockChanges(digSequence));
        }
        data.sink().guard(data, dev.augur.guard.Guard.name(verdict), details);
    }

    private static boolean consumedOutbound(PacketTypeCommon type) {
        return type == PacketType.Play.Server.PING
                || type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE
                || type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION
                || type == PacketType.Play.Server.ENTITY_TELEPORT
                || type == PacketType.Play.Server.ENTITY_POSITION_SYNC
                || type == PacketType.Play.Server.ENTITY_VELOCITY
                || type == PacketType.Play.Server.SPAWN_ENTITY
                || type == PacketType.Play.Server.SPAWN_PLAYER
                || type == PacketType.Play.Server.DESTROY_ENTITIES
                || type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK
                || type == PacketType.Play.Server.RESPAWN
                || type == PacketType.Play.Server.JOIN_GAME
                || type == PacketType.Play.Server.EXPLOSION
                || type == PacketType.Play.Server.CHUNK_DATA
                || type == PacketType.Play.Server.UNLOAD_CHUNK
                || type == PacketType.Play.Server.BLOCK_CHANGE
                || type == PacketType.Play.Server.MULTI_BLOCK_CHANGE
                || type == PacketType.Play.Server.ENTITY_EFFECT
                || type == PacketType.Play.Server.REMOVE_ENTITY_EFFECT
                || type == PacketType.Play.Server.UPDATE_ATTRIBUTES
                || type == PacketType.Play.Server.PLAYER_ABILITIES
                || type == PacketType.Play.Server.CHANGE_GAME_STATE
                || type == PacketType.Play.Server.ENTITY_STATUS
                || type == PacketType.Play.Server.ENTITY_METADATA
                || type == PacketType.Play.Server.OPEN_WINDOW
                || type == PacketType.Play.Server.CLOSE_WINDOW
                || type == PacketType.Play.Server.HELD_ITEM_CHANGE
                || type == PacketType.Play.Server.KEEP_ALIVE
                || type == PacketType.Play.Server.SPAWN_EXPERIENCE_ORB
                || type == PacketType.Play.Server.WINDOW_ITEMS
                || type == PacketType.Play.Server.SET_SLOT
                || type == PacketType.Play.Server.ACKNOWLEDGE_BLOCK_CHANGES
                || type == PacketType.Play.Server.SET_PASSENGERS
                || type == PacketType.Play.Server.VEHICLE_MOVE
                || type == PacketType.Play.Server.BLOCK_ACTION;
    }

    /** Aim probe offset change for a relative move of a player entity, or null. */
    private static int[] probeMove(PlayerData data, TrackedEntity e, double deltaX, double deltaZ, long seq) {
        if (!data.aimProbe.enabled()) {
            return null;
        }
        return data.aimProbe.onEntityMove(e, data.aimProbing(e.id), data.aimSuspect(), data.x(), data.z(), seq,
                System.nanoTime(), (int) Math.round(deltaX * 4096.0), (int) Math.round(deltaZ * 4096.0));
    }

    /** A probe coin was flipped on this packet: send a ping right behind it. */
    private static void probePing(PacketSendEvent event, PlayerData data) {
        if (data.aimProbe.eventRecorded()) {
            event.getPostTasks().add(data::sendProbeTransaction);
        }
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        long start = System.nanoTime();
        try {
            send(event);
        } finally {
            dev.augur.util.Perf.record(dev.augur.util.Perf.OUTBOUND, System.nanoTime() - start);
        }
    }

    private void send(PacketSendEvent event) {
        if (event.isCancelled() || event.getConnectionState() != ConnectionState.PLAY) {
            return;
        }
        PacketTypeCommon type = event.getPacketType();
        if (!consumedOutbound(type)) {
            return;
        }
        PlayerData data = players.getOrCreate(event.getUser());
        if (data == null) {
            return;
        }
        long seq = data.transactions.sentSeq();

        if (type == PacketType.Play.Server.PING) {
            int id = new WrapperPlayServerPing(event).getId();
            if (TransactionTracker.isOurs(id)) {
                long sentAt = System.nanoTime();
                if (data.journal != null) {
                    data.journal.pingSent(id, sentAt);
                }
                data.onTransactionSent(id, sentAt);
            }
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
            WrapperPlayServerEntityRelativeMove w = new WrapperPlayServerEntityRelativeMove(event);
            TrackedEntity e = data.entities.get(w.getEntityId());
            if (e != null && e.player) {
                int[] d = probeMove(data, e, w.getDeltaX(), w.getDeltaZ(), seq);
                if (d != null) {
                    w.setDeltaX(w.getDeltaX() + d[0] / 4096.0);
                    w.setDeltaZ(w.getDeltaZ() + d[1] / 4096.0);
                    event.markForReEncode(true);
                }
                probePing(event, data);
            }
            if (e != null) {
                if (e.player && data.journal != null) {
                    data.journal.relativeMove(e.id, w.getDeltaX(), w.getDeltaY(), w.getDeltaZ(), System.nanoTime());
                }
                e.relativeMove(w.getDeltaX(), w.getDeltaY(), w.getDeltaZ());
            }
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
            WrapperPlayServerEntityRelativeMoveAndRotation w = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
            TrackedEntity e = data.entities.get(w.getEntityId());
            if (e != null && e.player) {
                int[] d = probeMove(data, e, w.getDeltaX(), w.getDeltaZ(), seq);
                if (d != null) {
                    w.setDeltaX(w.getDeltaX() + d[0] / 4096.0);
                    w.setDeltaZ(w.getDeltaZ() + d[1] / 4096.0);
                    event.markForReEncode(true);
                }
                probePing(event, data);
            }
            if (e != null) {
                if (e.player && data.journal != null) {
                    data.journal.relativeMove(e.id, w.getDeltaX(), w.getDeltaY(), w.getDeltaZ(), System.nanoTime());
                }
                e.relativeMove(w.getDeltaX(), w.getDeltaY(), w.getDeltaZ());
            }
        } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
            WrapperPlayServerEntityTeleport w = new WrapperPlayServerEntityTeleport(event);
            TrackedEntity e = data.entities.get(w.getEntityId());
            if (e != null && e.player && data.aimProbe.enabled()) {
                // An absolute position: the client gets the real one plus the (possibly new) offset.
                data.aimProbe.onEntityMove(e, data.aimProbing(e.id), data.aimSuspect(), data.x(), data.z(), seq,
                        System.nanoTime(), Integer.MIN_VALUE, Integer.MIN_VALUE);
                probePing(event, data);
                double ox = data.aimProbe.offsetX(e.id);
                double oz = data.aimProbe.offsetZ(e.id);
                if (ox != 0.0 || oz != 0.0) {
                    Vector3d real = w.getPosition();
                    w.setPosition(new Vector3d(real.getX() + ox, real.getY(), real.getZ() + oz));
                    event.markForReEncode(true);
                }
            }
            if (e != null) {
                Vector3d p = w.getPosition();
                if (e.player && data.journal != null) {
                    data.journal.position(e.id, p.getX(), p.getY(), p.getZ(), System.nanoTime());
                }
                e.setPosition(p.getX(), p.getY(), p.getZ());
            }
        } else if (type == PacketType.Play.Server.ENTITY_POSITION_SYNC) {
            WrapperPlayServerEntityPositionSync w = new WrapperPlayServerEntityPositionSync(event);
            TrackedEntity e = data.entities.get(w.getId());
            if (e != null) {
                Vector3d p = w.getValues().getPosition();
                if (e.player && data.journal != null) {
                    data.journal.position(e.id, p.getX(), p.getY(), p.getZ(), System.nanoTime());
                }
                e.setPosition(p.getX(), p.getY(), p.getZ());
            }
        } else if (type == PacketType.Play.Server.ENTITY_VELOCITY) {
            WrapperPlayServerEntityVelocity w = new WrapperPlayServerEntityVelocity(event);
            if (w.getEntityId() == data.selfEntityId()) {
                Vector3d v = w.getVelocity();
                if (data.journal != null) {
                    data.journal.velocity(v.getX(), v.getY(), v.getZ(), System.nanoTime());
                }
                data.onSelfVelocity(v.getX(), v.getY(), v.getZ());
            } else {
                data.onEntityVelocity(w.getEntityId());
            }
        } else if (type == PacketType.Play.Server.SPAWN_ENTITY) {
            WrapperPlayServerSpawnEntity w = new WrapperPlayServerSpawnEntity(event);
            EntityType et = w.getEntityType();
            data.onEntitySpawn(w.getEntityId(), et != null ? et.getName().getKey() : null);
            Vector3d p = w.getPosition();
            TrackedEntity spawned = null;
            if (EntityTypes.PLAYER.equals(et)) {
                if (data.journal != null) {
                    data.journal.spawnPlayer(w.getEntityId(), p.getX(), p.getY(), p.getZ(), System.nanoTime());
                }
                spawned = data.entities.spawnPlayer(w.getEntityId(), p.getX(), p.getY(), p.getZ());
            } else if (et != null) {
                String key = et.getName().getKey();
                if (key.equals("firework_rocket")) {
                    double rx = p.getX() - data.x();
                    double ry = p.getY() - data.y();
                    double rz = p.getZ() - data.z();
                    // The server spawns an attached rocket at its (older) view of the player, which
                    // trails a fast elytra by up to a round trip of flight: be generous.
                    if (rx * rx + ry * ry + rz * rz < 48.0 * 48.0) {
                        data.onRocketSpawn(w.getEntityId());
                    }
                }
                double[] size = EntitySizes.get(key);
                if (size != null) {
                    spawned = data.entities.spawn(w.getEntityId(), key, false, size[0], size[1], p.getX(), p.getY(), p.getZ());
                }
            }
            if (spawned != null) {
                spawned.spawnSeq = seq;
            }
        } else if (type == PacketType.Play.Server.SPAWN_PLAYER) {
            WrapperPlayServerSpawnPlayer w = new WrapperPlayServerSpawnPlayer(event);
            data.onEntitySpawn(w.getEntityId());
            Vector3d p = w.getPosition();
            if (data.journal != null) {
                data.journal.spawnPlayer(w.getEntityId(), p.getX(), p.getY(), p.getZ(), System.nanoTime());
            }
            data.entities.spawnPlayer(w.getEntityId(), p.getX(), p.getY(), p.getZ()).spawnSeq = seq;
        } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
            for (int id : new WrapperPlayServerDestroyEntities(event).getEntityIds()) {
                TrackedEntity gone = data.entities.get(id);
                if (gone != null && gone.player && data.journal != null) {
                    data.journal.destroy(id, System.nanoTime());
                }
                data.entities.remove(id);
                data.onEntityDestroy(id);
            }
        } else if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
            WrapperPlayServerPlayerPositionAndLook w = new WrapperPlayServerPlayerPositionAndLook(event);
            if (data.journal != null) {
                data.journal.serverTeleport(w.isRelativeFlag(RelativeFlag.X), w.isRelativeFlag(RelativeFlag.Y),
                        w.isRelativeFlag(RelativeFlag.Z), System.nanoTime());
            }
            data.onServerTeleport(w.isRelativeFlag(RelativeFlag.X), w.isRelativeFlag(RelativeFlag.Y),
                    w.isRelativeFlag(RelativeFlag.Z));
        } else if (type == PacketType.Play.Server.EXPLOSION) {
            WrapperPlayServerExplosion w = new WrapperPlayServerExplosion(event);
            Vector3d m = w.getKnockback();
            if (m != null) {
                data.onExplosion(m.getX(), m.getY(), m.getZ());
            } else {
                data.onExplosion(0.0, 0.0, 0.0);
            }
        } else if (type == PacketType.Play.Server.CHUNK_DATA) {
            User user = event.getUser();
            data.world.setDimension(user.getMinWorldHeight(), user.getTotalWorldHeight());
            try {
                data.world.setUltraWarm(user.getDimensionType() != null && user.getDimensionType().isUltraWarm());
                if (user.getDimensionType() != null) {
                    data.world.setSpawnBlocks(user.getDimensionType().isBedWorking(), user.getDimensionType().isRespawnAnchorWorking());
                }
            } catch (RuntimeException ignored) {
                // dimension type unknown: keep the previous value
            }
            WrapperPlayServerChunkData w = new WrapperPlayServerChunkData(event);
            data.world.loadColumn(w.getColumn().getX(), w.getColumn().getZ(), w.getColumn().getChunks());
            data.oreProbe.onLoadColumn(w.getColumn().getX(), w.getColumn().getZ());
        } else if (type == PacketType.Play.Server.UNLOAD_CHUNK) {
            WrapperPlayServerUnloadChunk w = new WrapperPlayServerUnloadChunk(event);
            data.world.unloadColumn(w.getChunkX(), w.getChunkZ());
            data.oreProbe.onUnloadColumn(w.getChunkX(), w.getChunkZ());
        } else if (type == PacketType.Play.Server.BLOCK_CHANGE) {
            WrapperPlayServerBlockChange w = new WrapperPlayServerBlockChange(event);
            Vector3i p = w.getBlockPosition();
            data.world.setBlock(p.getX(), p.getY(), p.getZ(), w.getBlockId(), seq);
            data.oreProbe.onServerBlockChange(p.getX(), p.getY(), p.getZ(), w.getBlockId(), BlockTable.get(),
                    data.deferredBlockSender);
        } else if (type == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
            WrapperPlayServerMultiBlockChange w = new WrapperPlayServerMultiBlockChange(event);
            for (WrapperPlayServerMultiBlockChange.EncodedBlock b : w.getBlocks()) {
                data.world.setBlock(b.getX(), b.getY(), b.getZ(), b.getBlockId(), seq);
                data.oreProbe.onServerBlockChange(b.getX(), b.getY(), b.getZ(), b.getBlockId(), BlockTable.get(),
                        data.deferredBlockSender);
            }
        } else if (type == PacketType.Play.Server.BLOCK_ACTION) {
            // 0.12.0: a shulker box's lid opens (viewers > 0) or closes (ShulkerBoxBlockEntity event 1).
            WrapperPlayServerBlockAction w = new WrapperPlayServerBlockAction(event);
            Vector3i p = w.getBlockPosition();
            if (w.getActionId() == 1 && BlockTable.get().shulkerFacing(data.world.serverId(p.getX(), p.getY(), p.getZ())) != 0) {
                data.world.shulkerEvent(p.getX(), p.getY(), p.getZ(), w.getActionData() > 0, seq);
            }
        } else if (type == PacketType.Play.Server.ENTITY_EFFECT) {
            WrapperPlayServerEntityEffect w = new WrapperPlayServerEntityEffect(event);
            if (w.getEntityId() == data.selfEntityId()) {
                String key = w.getPotionType().getName().getKey();
                if (DIG_EFFECTS.contains(key)) {
                    data.onDigSpeedChanged();
                }
                int amp = w.getEffectAmplifier() + 1;
                data.clientState.update(p -> p.withEffect(key, amp), seq, false);
            }
        } else if (type == PacketType.Play.Server.REMOVE_ENTITY_EFFECT) {
            WrapperPlayServerRemoveEntityEffect w = new WrapperPlayServerRemoveEntityEffect(event);
            if (w.getEntityId() == data.selfEntityId()) {
                String key = w.getPotionType().getName().getKey();
                if (DIG_EFFECTS.contains(key)) {
                    data.onDigSpeedChanged();
                }
                data.clientState.update(p -> p.withEffect(key, 0), seq, false);
            }
        } else if (type == PacketType.Play.Server.UPDATE_ATTRIBUTES) {
            WrapperPlayServerUpdateAttributes w = new WrapperPlayServerUpdateAttributes(event);
            if (w.getEntityId() == data.selfEntityId()) {
                applyAttributes(data, w, seq);
            } else {
                // 0.12.0: another entity's scale changes its hitbox (EntityDimensions.scale) for
                // Reach, Hitbox and WallHit; scaled-up players read as reach before.
                TrackedEntity e = data.entities.get(w.getEntityId());
                if (e != null) {
                    for (WrapperPlayServerUpdateAttributes.Property prop : w.getProperties()) {
                        String key = prop.getAttribute() != null ? prop.getAttribute().getName().toString() : "";
                        if (key.endsWith("scale")) {
                            e.setScale(computeSimple(prop), seq);
                        }
                    }
                }
            }
        } else if (type == PacketType.Play.Server.PLAYER_ABILITIES) {
            WrapperPlayServerPlayerAbilities w = new WrapperPlayServerPlayerAbilities(event);
            boolean mayFly = w.isFlightAllowed();
            boolean flyingNow = w.isFlying();
            data.clientState.update(p -> p.withAbilities(mayFly, flyingNow), seq, false);
        } else if (type == PacketType.Play.Server.CHANGE_GAME_STATE) {
            WrapperPlayServerChangeGameState w = new WrapperPlayServerChangeGameState(event);
            if (w.getReason() == WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE) {
                int mode = Math.round(w.getValue());
                data.clientState.update(p -> p.withGameMode(mode), seq, false);
            }
        } else if (type == PacketType.Play.Server.ENTITY_STATUS) {
            WrapperPlayServerEntityStatus w = new WrapperPlayServerEntityStatus(event);
            if (w.getEntityId() == data.selfEntityId() && w.getStatus() == 35) {
                data.onTotemPop();
            }
        } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
            WrapperPlayServerEntityMetadata w = new WrapperPlayServerEntityMetadata(event);
            if (w.getEntityId() == data.selfEntityId()) {
                for (EntityData<?> d : w.getEntityMetadata()) {
                    if (d.getIndex() == 0 && d.getValue() instanceof Byte b) {
                        data.onSelfFlags((b & 0x08) != 0, (b & 0x80) != 0);
                    } else if (d.getIndex() == 8 && d.getValue() instanceof Byte b) {
                        // LivingEntity flags: 0x04 is the riptide spin attack (SPIN_ATTACK pose).
                        data.onSelfLivingFlags((b & 0x04) != 0);
                    }
                }
            } else {
                TrackedEntity e = data.entities.get(w.getEntityId());
                if (e != null && "shulker".equals(e.type)) {
                    // 0.12.0: Shulker DATA_PEEK_ID (17): its collision box grows while it peeks.
                    for (EntityData<?> d : w.getEntityMetadata()) {
                        if (d.getIndex() == 17 && d.getValue() instanceof Byte b) {
                            e.setPeek(b & 0xFF, seq);
                        }
                    }
                }
            }
        } else if (type == PacketType.Play.Server.OPEN_WINDOW) {
            WrapperPlayServerOpenWindow open = new WrapperPlayServerOpenWindow(event);
            data.onOpenWindow(open.getContainerId(), open.getType());
        } else if (type == PacketType.Play.Server.CLOSE_WINDOW) {
            data.onServerCloseWindow();
        } else if (type == PacketType.Play.Server.HELD_ITEM_CHANGE) {
            data.onServerHeldSlot(new WrapperPlayServerHeldItemChange(event).getSlot());
        } else if (type == PacketType.Play.Server.SET_PASSENGERS) {
            WrapperPlayServerSetPassengers w = new WrapperPlayServerSetPassengers(event);
            data.onSetPassengers(w.getEntityId(), w.getPassengers());
        } else if (type == PacketType.Play.Server.VEHICLE_MOVE) {
            data.onServerVehicleMove();
        } else if (type == PacketType.Play.Server.ACKNOWLEDGE_BLOCK_CHANGES) {
            data.world.acknowledgePredictions(new WrapperPlayServerAcknowledgeBlockChanges(event).getSequence(), seq);
        } else if (type == PacketType.Play.Server.KEEP_ALIVE) {
            data.onKeepAliveSent(new WrapperPlayServerKeepAlive(event).getId());
        } else if (type == PacketType.Play.Server.SPAWN_EXPERIENCE_ORB) {
            data.onEntitySpawn(new WrapperPlayServerSpawnExperienceOrb(event).getEntityId());
        } else if (type == PacketType.Play.Server.WINDOW_ITEMS) {
            WrapperPlayServerWindowItems w = new WrapperPlayServerWindowItems(event);
            List<ItemStack> items = w.getItems();
            if (w.getWindowId() == 0 && items.size() > 6 && isElytra(items.get(6))) {
                data.onElytraSent();
            }
            int[] keys = new int[items.size()];
            for (int i = 0; i < keys.length; i++) {
                keys[i] = itemKey(items.get(i));
            }
            data.onWindowItems(w.getWindowId(), keys);
        } else if (type == PacketType.Play.Server.SET_SLOT) {
            WrapperPlayServerSetSlot w = new WrapperPlayServerSetSlot(event);
            if (w.getWindowId() == 0 && w.getSlot() == 6 && isElytra(w.getItem())) {
                // 0.12.0: an elytra the server puts in the chest slot (a command, a kit, an armour
                // swap) is usable from the moment the client processes it, before the main thread's
                // next look at the inventory.
                data.onElytraSent();
            }
            data.onSetSlot(w.getWindowId(), w.getSlot(), itemKey(w.getItem()));
        } else {
            // JOIN_GAME / RESPAWN
            if (type == PacketType.Play.Server.JOIN_GAME) {
                data.onJoinGame();
            }
            data.onWorldChange();
            data.clientState.update(PhysicsParams::clearEffects, seq, false);
        }
    }

    private static void applyAttributes(PlayerData data, WrapperPlayServerUpdateAttributes w, long seq) {
        for (WrapperPlayServerUpdateAttributes.Property prop : w.getProperties()) {
            String key = prop.getAttribute() != null ? prop.getAttribute().getName().toString() : "";
            int dot = Math.max(key.lastIndexOf('.'), key.lastIndexOf(':'));
            String name = dot >= 0 ? key.substring(dot + 1) : key;
            if (name.equals("block_break_speed") || name.equals("mining_efficiency") || name.equals("submerged_mining_speed")) {
                data.onDigSpeedChanged();
            }
            if (name.equals("movement_speed")) {
                int nAdd = 0;
                int nBase = 0;
                int nTotal = 0;
                boolean sprintMod = false;
                double[] add = new double[prop.getModifiers().size()];
                double[] base = new double[add.length];
                double[] total = new double[add.length];
                for (WrapperPlayServerUpdateAttributes.PropertyModifier m : prop.getModifiers()) {
                    String id = m.getName() != null ? m.getName().toString() : String.valueOf(m.getUUID());
                    if (id.endsWith("sprinting") || "662a6b8d-da3e-4c1c-8813-96ea6097278d".equals(id)) {
                        sprintMod = true;
                        continue;
                    }
                    if (id.endsWith("powder_snow") || "1eaf83ff-7207-4596-b37a-d7a07b3ec4ce".equals(id)) {
                        // The client recomputes the freezing modifier after every travel from its
                        // synced frozen ticks (0.11.0): the engine tries the recent values itself.
                        continue;
                    }
                    switch (m.getOperation()) {
                        case ADDITION -> add[nAdd++] = m.getAmount();
                        case MULTIPLY_BASE -> base[nBase++] = m.getAmount();
                        default -> total[nTotal++] = m.getAmount();
                    }
                }
                double baseValue = prop.getValue();
                double[] fa = java.util.Arrays.copyOf(add, nAdd);
                double[] fb = java.util.Arrays.copyOf(base, nBase);
                double[] ft = java.util.Arrays.copyOf(total, nTotal);
                boolean sm = sprintMod;
                data.clientState.update(p -> p.withSpeed(baseValue, fa, fb, ft, sm), seq, true);
            } else {
                double value = computeSimple(prop);
                data.clientState.update(p -> p.withAttribute(name, value), seq, false);
            }
        }
    }

    /** Full attribute value (base + modifiers) for attributes the engine reads directly. */
    private static double computeSimple(WrapperPlayServerUpdateAttributes.Property prop) {
        double d = prop.getValue();
        for (WrapperPlayServerUpdateAttributes.PropertyModifier m : prop.getModifiers()) {
            if (m.getOperation() == WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.ADDITION) {
                d += m.getAmount();
            }
        }
        double e = d;
        for (WrapperPlayServerUpdateAttributes.PropertyModifier m : prop.getModifiers()) {
            if (m.getOperation() == WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.MULTIPLY_BASE) {
                e += d * m.getAmount();
            }
        }
        for (WrapperPlayServerUpdateAttributes.PropertyModifier m : prop.getModifiers()) {
            if (m.getOperation() == WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.MULTIPLY_TOTAL) {
                e *= 1.0 + m.getAmount();
            }
        }
        return e;
    }

    @Override
    public void onUserDisconnect(UserDisconnectEvent event) {
        players.remove(event.getUser());
    }
}
