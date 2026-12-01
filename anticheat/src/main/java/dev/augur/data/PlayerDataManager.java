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
            }
            // Riptide is simulated since 0.10.0 (it was exempt: trident fly hid any movement in it).
            data.setRiptideState(dev.augur.world.NmsWeather.riptideStrength(p, p.getInventory().getItemInMainHand()),
                    dev.augur.world.NmsWeather.riptideStrength(p, p.getInventory().getItemInOffHand()),
                    dev.augur.world.NmsWeather.rainedOn(p));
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
            refreshVehicle(p, data);
            ItemStack boots = p.getInventory().getBoots();
            data.setPowderSnowState(boots != null && boots.getType() == Material.LEATHER_BOOTS, p.getFreezeTicks());
            data.setElytraInHand(hand.getType() == Material.ELYTRA
                    || p.getInventory().getItemInOffHand().getType() == Material.ELYTRA);
            refreshTotems(p, data);
            data.sendTransaction();
            if (data.tickTotemProbe(Bukkit.getCurrentTick(), mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE)) {
                p.updateInventory();
            }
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

    /**
     * The ridden mob's movement bounds, from the same attributes vanilla's {@code getSaddledSpeed}
     * reads: horses, donkeys, mules and skeleton/zombie horses the movement_speed attribute, camels
     * that plus the 0.1 sprint bonus, pigs 0.225x and striders 0.55x it (2.15x more while a stick
     * boost can run: the rider holds the stick or a boost is running).
     */
    private static void refreshVehicle(Player p, PlayerData data) {
        org.bukkit.entity.Entity v = p.getVehicle();
        if (!(v instanceof org.bukkit.entity.LivingEntity le)) {
            data.setVehicleState(v != null ? v.getEntityId() : -1, -1.0, 0.0, 0, 1.0, false);
            return;
        }
        AttributeInstance ms = le.getAttribute(Attribute.GENERIC_MOVEMENT_SPEED);
        double base = ms != null ? ms.getValue() : 0.0;
        double speed = -1.0;
        double jump = 0.0;
        if (le instanceof org.bukkit.entity.Camel) {
            speed = base + 0.1;
        } else if (le instanceof org.bukkit.entity.AbstractHorse && !(le instanceof org.bukkit.entity.Llama)) {
            speed = base;
        } else if (le instanceof org.bukkit.entity.Pig pig) {
            boolean boost = pig.getCurrentBoostTicks() > 0 || holds(p, Material.CARROT_ON_A_STICK);
            speed = base * 0.225 * (boost ? 2.15 : 1.0);
        } else if (le instanceof org.bukkit.entity.Strider strider) {
            boolean boost = strider.getCurrentBoostTicks() > 0 || holds(p, Material.WARPED_FUNGUS_ON_A_STICK);
            speed = base * 0.55 * (boost ? 2.15 : 1.0);
        }
        if (le instanceof org.bukkit.entity.AbstractHorse) {
            AttributeInstance js = le.getAttribute(Attribute.GENERIC_JUMP_STRENGTH);
            jump = js != null ? js.getValue() : 0.7;
        }
        AttributeInstance step = le.getAttribute(Attribute.GENERIC_STEP_HEIGHT);
        double stepHeight = Math.max(1.0, step != null ? step.getValue() : 1.0);
        org.bukkit.potion.PotionEffect jb = le.getPotionEffect(PotionEffectType.JUMP_BOOST);
        boolean gravity = !le.hasGravity() || le.hasPotionEffect(PotionEffectType.SLOW_FALLING)
                || le.hasPotionEffect(PotionEffectType.LEVITATION);
        data.setVehicleState(le.getEntityId(), speed, jump, jb != null ? jb.getAmplifier() + 1 : 0, stepHeight, gravity);
    }

    /**
     * Where the player's totems are: hotbar slots (bit mask), offhand, and how many storage slots
     * (hotbar and main inventory) hold one (AutoTotem/Reaction and Probe/Totem), and which hotbar
     * slots hold block items (the placement prediction: an end crystal used on obsidian places no
     * block).
     */
    private static void refreshTotems(Player p, PlayerData data) {
        org.bukkit.inventory.PlayerInventory inv = p.getInventory();
        int mask = 0;
        int blocks = 0;
        int storage = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack it = inv.getItem(i);
            if (it == null) {
                continue;
            }
            if (it.getType() == Material.TOTEM_OF_UNDYING) {
                storage++;
                if (i < 9) {
                    mask |= 1 << i;
                }
            } else if (i < 9 && it.getType().isBlock() && !it.getType().isAir()) {
                blocks |= 1 << i;
            }
        }
        ItemStack off = inv.getItemInOffHand();
        boolean offhand = off.getType() == Material.TOTEM_OF_UNDYING;
        data.setBlockItems(blocks, off.getType().isBlock() && !off.getType().isAir());
        boolean own = p.getOpenInventory().getType() == org.bukkit.event.inventory.InventoryType.CRAFTING;
        data.setTotemState(mask, offhand, storage, own);
    }

    private static boolean holds(Player p, Material m) {
        return p.getInventory().getItemInMainHand().getType() == m || p.getInventory().getItemInOffHand().getType() == m;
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
