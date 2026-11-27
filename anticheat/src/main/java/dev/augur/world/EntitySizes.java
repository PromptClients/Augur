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
        return m;
    }
}
