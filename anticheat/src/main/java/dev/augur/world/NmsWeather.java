package dev.augur.world;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Riptide inputs from the running server, main thread only (0.10.0).
 *
 * <p>Vanilla's own answers by reflection (Paper 1.20.5+ runs with Mojang mappings):
 * {@code Level.isRainingAt(BlockPos)} for {@code Entity.isInRain} (the feet cell and the cell at the
 * top of the hitbox), and {@code EnchantmentHelper.getTridentSpinAttackStrength} for the boost, so a
 * datapack that changes the riptide enchantment's effect is still exact. Without reflection, rain
 * falls back to the storm flag plus full sky light, and the strength to the vanilla enchantment
 * ({@code 1.5 + 0.75 * (level - 1)}).</p>
 */
public final class NmsWeather {
    private static boolean initialised;
    private static boolean available;
    private static Method worldHandle;
    private static Method isRainingAt;
    private static Constructor<?> blockPos;
    private static Method asNmsCopy;
    private static Method playerHandle;
    private static Method spinStrength;

    private NmsWeather() {
    }

    private static synchronized void init(World world, Player player) {
        if (initialised) {
            return;
        }
        initialised = true;
        try {
            worldHandle = world.getClass().getMethod("getHandle");
            Object level = worldHandle.invoke(world);
            Class<?> posCls = Class.forName("net.minecraft.core.BlockPos");
            blockPos = posCls.getConstructor(int.class, int.class, int.class);
            Class<?> levelCls = Class.forName("net.minecraft.world.level.Level");
            isRainingAt = levelCls.getMethod("isRainingAt", posCls);
            Class<?> craftStack = Class.forName("org.bukkit.craftbukkit.inventory.CraftItemStack");
            asNmsCopy = craftStack.getMethod("asNMSCopy", ItemStack.class);
            playerHandle = player.getClass().getMethod("getHandle");
            Class<?> nmsStack = Class.forName("net.minecraft.world.item.ItemStack");
            Class<?> living = Class.forName("net.minecraft.world.entity.LivingEntity");
            Class<?> helper = Class.forName("net.minecraft.world.item.enchantment.EnchantmentHelper");
            spinStrength = helper.getMethod("getTridentSpinAttackStrength", nmsStack, living);
            isRainingAt.invoke(level, blockPos.newInstance(0, 0, 0));
            available = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            available = false;
            Logger.getLogger("Augur").warning("riptide: vanilla weather/enchantment lookup unavailable ("
                    + e + "), using the fallback rules");
        }
    }

    /** {@code Entity.isInRain}: the feet cell or the cell at the top of the hitbox is rained on. */
    public static boolean rainedOn(Player p) {
        World w = p.getWorld();
        if (!w.hasStorm()) {
            return false;
        }
        init(w, p);
        int bx = p.getLocation().getBlockX();
        int by = p.getLocation().getBlockY();
        int bz = p.getLocation().getBlockZ();
        int headY = (int) Math.floor(p.getBoundingBox().getMaxY());
        if (available) {
            try {
                Object level = worldHandle.invoke(w);
                return (Boolean) isRainingAt.invoke(level, blockPos.newInstance(bx, by, bz))
                        || (Boolean) isRainingAt.invoke(level, blockPos.newInstance(bx, headY, bz));
            } catch (ReflectiveOperationException | RuntimeException e) {
                available = false;
            }
        }
        // Lenient fallback: open sky (biome precipitation not checked).
        return w.getBlockAt(bx, by, bz).getLightFromSky() >= 15 || w.getBlockAt(bx, headY, bz).getLightFromSky() >= 15;
    }

    /**
     * Spin-attack strength of an item for this player: 0 unless it is a trident with riptide that
     * is not about to break ({@code TridentItem.isAboutToBreak}: one use left).
     */
    public static float riptideStrength(Player p, ItemStack item) {
        if (item == null || item.getType() != Material.TRIDENT) {
            return 0.0F;
        }
        int level = item.getEnchantmentLevel(Enchantment.RIPTIDE);
        ItemMeta meta = item.getItemMeta();
        if (meta instanceof Damageable d && !meta.isUnbreakable()
                && d.getDamage() >= item.getType().getMaxDurability() - 1) {
            return 0.0F;
        }
        init(p.getWorld(), p);
        if (available) {
            try {
                Object nms = asNmsCopy.invoke(null, item);
                return (Float) spinStrength.invoke(null, nms, playerHandle.invoke(p));
            } catch (ReflectiveOperationException | RuntimeException e) {
                available = false;
            }
        }
        return level <= 0 ? 0.0F : 1.5F + 0.75F * (level - 1);
    }
}
