package dev.augur.data;

import java.util.HashMap;
import java.util.Map;

/**
 * Where a slot sits on screen, in GUI pixels (the top-left corner of its 16x16 box, as vanilla's menu
 * classes place it), for the common inventory screens. A server only sees slot ids; with this it knows
 * how far the player's cursor had to travel between two clicks (Inventory/Fitts, 0.13.0).
 *
 * <p>Screens are identified by the menu type of OPEN_WINDOW (its registry id in 1.21.1, protocol 767,
 * checked against the server's own registry when the plugin loads: {@link #verify()}), or
 * {@link #PLAYER_INVENTORY} for window 0. Screens not listed here (anvils, villagers, enchanting,
 * custom plugin screens with their own layouts...) have no positions, and Inventory/Fitts ignores
 * clicks in them.</p>
 */
public final class SlotLayout {
    /** Window 0: the player's own inventory screen. */
    public static final int PLAYER_INVENTORY = -2;
    public static final int UNKNOWN = -1;

    /** Menu type names in registry order for 1.21.1 (BuiltInRegistries.MENU). */
    static final String[] MENU_NAMES = {
            "generic_9x1", "generic_9x2", "generic_9x3", "generic_9x4", "generic_9x5", "generic_9x6",
            "generic_3x3", "crafter_3x3", "anvil", "beacon", "blast_furnace", "brewing_stand", "crafting",
            "enchantment", "furnace", "grindstone", "hopper", "lectern", "loom", "merchant", "shulker_box",
            "smithing", "smoker", "cartography_table", "stonecutter"};

    private static volatile boolean enabled = true;
    private static volatile String status = "not verified";

    private SlotLayout() {
    }

    /**
     * Slot position packed as {@code x << 16 | y}, or -1 if the screen or slot is not known (slot -999
     * is a click outside the window).
     */
    public static int position(int menuType, int slot) {
        if (!enabled || slot < 0) {
            return -1;
        }
        if (menuType == PLAYER_INVENTORY) {
            return inventory(slot);
        }
        if (menuType >= 0 && menuType <= 5) {
            int rows = menuType + 1;
            int n = rows * 9;
            if (slot < n) {
                return pack(8 + slot % 9 * 18, 18 + slot / 9 * 18);
            }
            int off = (rows - 4) * 18;
            return playerPart(slot - n, 103 + off, 161 + off);
        }
        String name = menuType >= 0 && menuType < MENU_NAMES.length ? MENU_NAMES[menuType] : "";
        switch (name) {
            case "generic_3x3":
                return slot < 9 ? pack(62 + slot % 3 * 18, 17 + slot / 3 * 18) : playerPart(slot - 9, 84, 142);
            case "crafting":
                if (slot == 0) {
                    return pack(124, 35);
                }
                return slot < 10 ? pack(30 + (slot - 1) % 3 * 18, 17 + (slot - 1) / 3 * 18) : playerPart(slot - 10, 84, 142);
            case "furnace":
            case "blast_furnace":
            case "smoker":
                switch (slot) {
                    case 0:
                        return pack(56, 17);
                    case 1:
                        return pack(56, 53);
                    case 2:
                        return pack(116, 35);
                    default:
                        return playerPart(slot - 3, 84, 142);
                }
            case "hopper":
                return slot < 5 ? pack(44 + slot * 18, 20) : playerPart(slot - 5, 51, 109);
            case "shulker_box":
                return slot < 27 ? pack(8 + slot % 9 * 18, 18 + slot / 9 * 18) : playerPart(slot - 27, 84, 142);
            case "brewing_stand":
                switch (slot) {
                    case 0:
                        return pack(56, 51);
                    case 1:
                        return pack(79, 58);
                    case 2:
                        return pack(102, 51);
                    case 3:
                        return pack(79, 17);
                    case 4:
                        return pack(17, 17);
                    default:
                        return playerPart(slot - 5, 84, 142);
                }
            default:
                return -1;
        }
    }

    private static int inventory(int slot) {
        if (slot == 0) {
            return pack(154, 28);
        }
        if (slot <= 4) {
            return pack(98 + (slot - 1) % 2 * 18, 18 + (slot - 1) / 2 * 18);
        }
        if (slot <= 8) {
            return pack(8, 8 + (slot - 5) * 18);
        }
        if (slot <= 44) {
            return playerPart(slot - 9, 84, 142);
        }
        return slot == 45 ? pack(77, 62) : -1;
    }

    /** The 27 main slots then the 9 hotbar slots that every container screen ends with. */
    private static int playerPart(int i, int mainY, int hotbarY) {
        if (i < 0 || i >= 36) {
            return -1;
        }
        return i < 27 ? pack(8 + i % 9 * 18, mainY + i / 9 * 18) : pack(8 + (i - 27) * 18, hotbarY);
    }

    private static int pack(int x, int y) {
        return x << 16 | y;
    }

    public static int x(int packed) {
        return packed >>> 16;
    }

    public static int y(int packed) {
        return packed & 0xFFFF;
    }

    /** Distance between two slots' centres in GUI pixels. */
    public static double distance(int a, int b) {
        return Math.hypot(x(a) - x(b), y(a) - y(b));
    }

    /**
     * Checks the menu type ids against the running server's registry (Mojang mappings); a mismatch
     * (another server version) switches the layouts off, so no check judges clicks by wrong positions.
     */
    public static synchronized String verify() {
        try {
            Class<?> regs = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            Object menu = regs.getField("MENU").get(null);
            Map<String, Integer> ids = new HashMap<>();
            java.lang.reflect.Method getId = null;
            java.lang.reflect.Method getKey = null;
            for (java.lang.reflect.Method m : menu.getClass().getMethods()) {
                if (m.getName().equals("getId") && m.getParameterCount() == 1 && m.getReturnType() == int.class) {
                    getId = m;
                } else if (m.getName().equals("getKey") && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == Object.class) {
                    getKey = m;
                }
            }
            if (getId == null || getKey == null) {
                throw new NoSuchMethodException("Registry.getId/getKey");
            }
            for (Object t : (Iterable<?>) menu) {
                Object key = getKey.invoke(menu, t);
                String name = String.valueOf(key);
                int colon = name.indexOf(':');
                ids.put(colon >= 0 ? name.substring(colon + 1) : name, (Integer) getId.invoke(menu, t));
            }
            for (int i = 0; i < MENU_NAMES.length; i++) {
                Integer id = ids.get(MENU_NAMES[i]);
                if (id == null || id != i) {
                    enabled = false;
                    status = "menu type " + MENU_NAMES[i] + " is " + id + " on this server, expected " + i
                            + ": inventory slot positions off";
                    return status;
                }
            }
            enabled = true;
            status = "verified " + MENU_NAMES.length + " menu types";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // Tests and other server software: keep the 1.21.1 table.
            status = "not verified (" + e.getClass().getSimpleName() + "): using the 1.21.1 table";
        }
        return status;
    }

    public static String status() {
        return status;
    }
}
