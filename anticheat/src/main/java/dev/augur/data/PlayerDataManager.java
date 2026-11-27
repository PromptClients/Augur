package dev.augur.data;

import com.github.retrooper.packetevents.protocol.player.User;
import dev.augur.alert.AlertSink;
import dev.augur.config.AugurConfig;
import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffectType;

/** Owns every {@link PlayerData}. Lookups happen on netty threads, iteration on the main thread. */
public final class PlayerDataManager {
    private final ConcurrentHashMap<UUID, PlayerData> players = new ConcurrentHashMap<>();
    private volatile AugurConfig config;
    private final AlertSink sink;

    public PlayerDataManager(AugurConfig config, AlertSink sink) {
        this.config = config;
        this.sink = sink;
    }

    /** Netty thread. Returns null until the user has a profile (post-login). */
    public PlayerData getOrCreate(User user) {
        UUID uuid = user.getUUID();
        if (uuid == null) {
            return null;
        }
        if (config.ignoreBedrock && uuid.getMostSignificantBits() == 0L) {
            // Floodgate (Geyser) players: the proxy answers pings, transactions mean nothing.
            return null;
        }
        PlayerData data = players.get(uuid);
        if (data != null && data.user() == user) {
            return data;
        }
        PlayerData created = new PlayerData(uuid, user.getName(), user, config, sink);
        players.put(uuid, created);
        return created;
    }

    public PlayerData get(UUID uuid) {
        return players.get(uuid);
    }

    public void remove(UUID uuid) {
        players.remove(uuid);
    }

    public void remove(User user) {
        UUID uuid = user.getUUID();
        if (uuid != null) {
            players.computeIfPresent(uuid, (k, v) -> v.user() == user ? null : v);
        }
    }

    public Collection<PlayerData> all() {
        return players.values();
    }

    public void setConfig(AugurConfig config) {
        this.config = config;
    }

    /** Main thread, end of every tick: refresh Bukkit-derived state and send a transaction. */
    public void onServerTickEnd(Collection<? extends Player> online) {
        for (Player p : online) {
            PlayerData data = players.get(p.getUniqueId());
            if (data == null) {
                continue;
            }
            GameMode mode = p.getGameMode();
            String reason = null;
            if (mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR) {
                reason = "gamemode";
            } else if (p.isFlying()) {
                reason = "flying";
            } else if (p.isInsideVehicle()) {
                reason = "vehicle";
            } else if (p.isDead()) {
                reason = "dead";
            } else if (p.isRiptiding()) {
                reason = "riptide";
            }
            boolean exemptMovement = p.isInWater() || p.isInLava() || p.isClimbing() || p.isRiptiding() || p.isGliding()
                    || p.hasPotionEffect(PotionEffectType.LEVITATION)
                    || p.hasPotionEffect(PotionEffectType.SLOW_FALLING);
            AttributeInstance speed = p.getAttribute(Attribute.GENERIC_MOVEMENT_SPEED);
            AttributeInstance reach = p.getAttribute(Attribute.PLAYER_ENTITY_INTERACTION_RANGE);
            AttributeInstance attackSpeed = p.getAttribute(Attribute.GENERIC_ATTACK_SPEED);
            ItemStack hand = p.getInventory().getItemInMainHand();
            int knockback = hand.getType().isAir() ? 0 : hand.getEnchantmentLevel(Enchantment.KNOCKBACK);
            data.refreshBukkitState(reason != null, reason, exemptMovement,
                    speed != null ? speed.getValue() : 0.1,
                    p.isSprinting(),
                    frictionBelow(p.getLocation()),
                    reach != null ? reach.getValue() : 3.0,
                    attackSpeed != null ? attackSpeed.getValue() : 4.0,
                    knockback,
                    p.isHandRaised(),
                    p.getFoodLevel(),
                    p.hasActiveItem() ? p.getActiveItemRemainingTime() : 0,
                    p.getActiveItemHand() != org.bukkit.inventory.EquipmentSlot.OFF_HAND,
                    elytraUsable(p.getInventory().getChestplate()));
            data.setElytraInHand(hand.getType() == Material.ELYTRA
                    || p.getInventory().getItemInOffHand().getType() == Material.ELYTRA);
            data.sendTransaction();
            if (p.hasCooldown(Material.SHIELD)) {
                data.shieldCooldownTick = Bukkit.getCurrentTick();
            }
            String kick = data.takeKickRequest();
            if (kick != null) {
                p.kick(net.kyori.adventure.text.Component.text(kick));
                continue;
            }
            String punish = data.takePunishRequest();
            AugurConfig cfg = config;
            if (punish != null && cfg.punishEnabled && !cfg.punishCommand.isBlank()) {
                String cmd = cfg.punishCommand.replace("%player%", p.getName()).replace("%check%", punish);
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.startsWith("/") ? cmd.substring(1) : cmd);
            }
        }
    }

    /** ElytraItem.isFlyEnabled: an elytra with at least two durability points left. */
    private static boolean elytraUsable(ItemStack chest) {
        if (chest == null || chest.getType() != Material.ELYTRA) {
            return false;
        }
        int damage = chest.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable d ? d.getDamage() : 0;
        return damage < chest.getType().getMaxDurability() - 1;
    }

    private static double frictionBelow(Location loc) {
        Material type = loc.clone().subtract(0.0, 0.5000001, 0.0).getBlock().getType();
        return switch (type) {
            case ICE, PACKED_ICE, FROSTED_ICE -> 0.98;
            case BLUE_ICE -> 0.989;
            case SLIME_BLOCK -> 0.8;
            default -> 0.6;
        };
    }
}
