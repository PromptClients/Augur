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
        m.put("cow", new double[] {0.9F, 1.4F});
        m.put("sheep", new double[] {0.9F, 1.3F});
        m.put("chicken", new double[] {0.4F, 0.7F});
        m.put("slime", new double[] {0.52F, 0.52F});
        return m;
    }

    /**
     * Living entity types of 1.21.1 (LivingEntity subclasses), the built-in list; {@link #load}
     * replaces it with the server's own (Bukkit's entity classes) when the plugin starts.
     */
    private static volatile java.util.Set<String> living = java.util.Set.of(
            "allay", "armadillo", "armor_stand", "axolotl", "bat", "bee", "blaze", "bogged", "breeze", "camel", "cat",
            "cave_spider", "chicken", "cod", "cow", "creeper", "dolphin", "donkey", "drowned", "elder_guardian",
            "ender_dragon", "enderman", "endermite", "evoker", "fox", "frog", "ghast", "giant", "glow_squid", "goat",
            "guardian", "hoglin", "horse", "husk", "illusioner", "iron_golem", "llama", "magma_cube", "mooshroom", "mule",
            "ocelot", "panda", "parrot", "phantom", "pig", "piglin", "piglin_brute", "pillager", "player", "polar_bear",
            "pufferfish", "rabbit", "ravager", "salmon", "sheep", "shulker", "silverfish", "skeleton", "skeleton_horse",
            "slime", "sniffer", "snow_golem", "spider", "squid", "stray", "strider", "tadpole", "trader_llama",
            "tropical_fish", "turtle", "vex", "villager", "vindicator", "wandering_trader", "warden", "witch", "wither",
            "wither_skeleton", "wolf", "zoglin", "zombie", "zombie_horse", "zombie_villager", "zombified_piglin");

    /**
     * Living entities that never push a player (0.14.0): a bat's and an armor stand's
     * {@code pushEntities}/{@code doPush} do nothing to players, a parrot's {@code doPush} skips
     * players, and a vex or the ender dragon has {@code noPhysics} set, which {@code Entity.push}
     * refuses.
     */
    private static final java.util.Set<String> NO_PUSH = java.util.Set.of("bat", "armor_stand", "parrot", "vex",
            "ender_dragon");

    /**
     * 0.14.0: whether an entity of this type pushes the local player on the client. In vanilla
     * 1.21.1 every living entity's {@code aiStep} calls {@code pushEntities}, which on the client
     * finds the players its box overlaps ({@code EntitySelector.pushableBy}: only the local one) and
     * applies {@code Entity.push(Entity)} to it; the local player's own {@code pushEntities} only
     * looks for players. So mobs push the player exactly as other players do.
     */
    public static boolean pushesPlayers(String type) {
        return type != null && living.contains(type) && !NO_PUSH.contains(type);
    }

    /**
     * Width a pusher of this type may have on the client, at least its registry width: slimes and
     * magma cubes grow with their size (up to 4 when spawned naturally, 2.08 blocks), so the largest
     * natural box is assumed (an extra candidate costs nothing; a missing one is a false offset).
     */
    public static double pushWidth(String type, double width) {
        if ("slime".equals(type) || "magma_cube".equals(type)) {
            return Math.max(width, 0.52 * 4.0);
        }
        return width;
    }

    /** Refreshes the living-type list from the server's entity classes (Bukkit). */
    public static void loadLiving(Logger logger) {
        try {
            Class<?> bukkitType = Class.forName("org.bukkit.entity.EntityType");
            Class<?> livingCls = Class.forName("org.bukkit.entity.LivingEntity");
            Method getClassM = bukkitType.getMethod("getEntityClass");
            Method keyM = bukkitType.getMethod("getKey");
            java.util.Set<String> out = new java.util.HashSet<>();
            for (Object t : bukkitType.getEnumConstants()) {
                Class<?> c = (Class<?>) getClassM.invoke(t);
                if (c == null || !livingCls.isAssignableFrom(c)) {
                    continue;
                }
                Object key;
                try {
                    key = keyM.invoke(t);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    continue; // UNKNOWN has no key
                }
                String k = key.toString();
                int colon = k.indexOf(':');
                out.add(colon >= 0 ? k.substring(colon + 1) : k);
            }
            if (out.size() > 20) {
                living = java.util.Set.copyOf(out);
                logger.info("Living entity types: " + out.size() + " from the server");
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("Could not read living entity types (" + e + "); using the built-in list");
        }
    }
}
