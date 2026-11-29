package dev.augur.world;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Entity hitbox sizes by type key ("player", "end_crystal", ...), loaded from the server's
 * entity type registry so non-player targets (crystals, mobs) can be ray-traced too.
 */
public final class EntitySizes {
    private static volatile Map<String, double[]> sizes = defaults();

    private EntitySizes() {
    }

    /** {width, height}, or null if unknown. */
    public static double[] get(String type) {
        return sizes.get(type);
    }

    private static final java.util.Set<String> CLIENT_SIMULATED = java.util.Set.of(
            "wind_charge", "breeze_wind_charge", "fireball", "small_fireball", "dragon_fireball", "wither_skull",
            "shulker_bullet", "arrow", "spectral_arrow", "trident", "snowball", "egg", "ender_pearl", "potion",
            "experience_bottle", "llama_spit", "firework_rocket", "fishing_bobber");

    /**
     * Projectiles the vanilla client moves itself every tick from their velocity (dead reckoning),
     * instead of interpolating toward the server's positions like living entities and crystals.
     * Wind charges and fireballs can be hit (to deflect them), but where the client drew one is
     * not the interpolated server position, so attack geometry is not judged on them (0.9.0: a
     * real client punching a wind charge read as a 3.26-block "reach").
     */
    public static boolean clientSimulated(String type) {
        return type != null && CLIENT_SIMULATED.contains(type);
    }

    public static void load(Logger logger) {
        try {
            Class<?> registries = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            Object registry = registries.getField("ENTITY_TYPE").get(null);
            Method getKey = registry.getClass().getMethod("getKey", Object.class);
            Class<?> typeCls = Class.forName("net.minecraft.world.entity.EntityType");
            Method dims = typeCls.getMethod("getDimensions");
            Map<String, double[]> out = new HashMap<>(defaults());
            for (Object type : (Iterable<?>) registry) {
                Object key = getKey.invoke(registry, type);
                Object d = dims.invoke(type);
                float w = (Float) d.getClass().getMethod("width").invoke(d);
                float h = (Float) d.getClass().getMethod("height").invoke(d);
                String path = key.toString();
                int colon = path.indexOf(':');
                out.put(colon >= 0 ? path.substring(colon + 1) : path, new double[] {w, h});
            }
            sizes = out;
            logger.info("Entity sizes: " + out.size() + " types from the server registry");
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("Could not read entity sizes from the server (" + e + "); using built-in defaults");
        }
    }

    private static Map<String, double[]> defaults() {
        Map<String, double[]> m = new HashMap<>();
        m.put("player", new double[] {0.6F, 1.8F});
        m.put("end_crystal", new double[] {2.0F, 2.0F});
        m.put("zombie", new double[] {0.6F, 1.95F});
        m.put("skeleton", new double[] {0.6F, 1.99F});
        m.put("villager", new double[] {0.6F, 1.95F});
        m.put("armor_stand", new double[] {0.5F, 1.975F});
        // Mounts (the vehicle checks): the server registry overrides these when it loads.
        for (String horse : new String[] {"horse", "mule", "skeleton_horse", "zombie_horse"}) {
            m.put(horse, new double[] {1.3964844F, 1.6F});
        }
        m.put("donkey", new double[] {1.3964844F, 1.5F});
        m.put("camel", new double[] {1.7F, 2.375F});
        m.put("pig", new double[] {0.9F, 0.9F});
        m.put("strider", new double[] {0.9F, 1.7F});
        m.put("boat", new double[] {1.375F, 0.5625F});
        m.put("chest_boat", new double[] {1.375F, 0.5625F});
        return m;
    }
}
