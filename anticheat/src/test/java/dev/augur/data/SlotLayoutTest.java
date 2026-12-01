package dev.augur.data;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** 0.13.0: slot positions of the common screens, as vanilla's menu classes place them. */
class SlotLayoutTest {
    private static void at(int menu, int slot, int x, int y) {
        int p = SlotLayout.position(menu, slot);
        assertEquals(x, SlotLayout.x(p), "x of slot " + slot + " in menu " + menu);
        assertEquals(y, SlotLayout.y(p), "y of slot " + slot + " in menu " + menu);
    }

    @Test
    void chestsAndInventoryMatchVanilla() {
        // ChestMenu, three rows: container 0-26, then the player's main inventory (y 85) and hotbar (143).
        at(2, 0, 8, 18);
        at(2, 26, 152, 54);
        at(2, 27, 8, 85);
        at(2, 62, 152, 143);
        // Six rows: the inventory part moves down by 54.
        at(5, 53, 152, 108);
        at(5, 54, 8, 139);
        at(5, 89, 152, 197);
        // InventoryMenu (window 0): result, 2x2 grid, armour, main, hotbar, offhand.
        at(SlotLayout.PLAYER_INVENTORY, 0, 154, 28);
        at(SlotLayout.PLAYER_INVENTORY, 4, 116, 36);
        at(SlotLayout.PLAYER_INVENTORY, 8, 8, 62);
        at(SlotLayout.PLAYER_INVENTORY, 9, 8, 84);
        at(SlotLayout.PLAYER_INVENTORY, 44, 152, 142);
        at(SlotLayout.PLAYER_INVENTORY, 45, 77, 62);
        // Crafting table, furnace, hopper, shulker box.
        at(12, 0, 124, 35);
        at(12, 9, 66, 53);
        at(12, 10, 8, 84);
        at(14, 2, 116, 35);
        at(16, 4, 116, 20);
        at(16, 5, 8, 51);
        at(20, 27, 8, 84);
    }

    @Test
    void unknownScreensAndOutsideClicksHaveNoPosition() {
        assertEquals(-1, SlotLayout.position(SlotLayout.UNKNOWN, 3));
        assertEquals(-1, SlotLayout.position(19, 0)); // merchant: not laid out
        assertEquals(-1, SlotLayout.position(2, -999));
        assertEquals(-1, SlotLayout.position(2, 63));
    }
}
