package dev.augur.sim;

import dev.augur.world.ClientWorld;

/** Public test helpers for other packages. */
public final class TestSupport {
    private TestSupport() {
    }

    public static final int STONE = TestWorlds.STONE;
    public static final int LADDER = TestWorlds.LADDER;

    /** The test block table (stone, ice, slabs, ladder facing north, cobweb, ...). */
    public static dev.augur.world.BlockTable table() {
        return TestWorlds.table();
    }

    /** Places a block through an acknowledged server block change. */
    public static void place(ClientWorld world, int x, int y, int z, int id) {
        TestWorlds.place(world, x, y, z, id);
    }

    /** Loads chunks [-2, 2]^2 with a floor of {@code id} at y = 63 (world min Y 0, height 256). */
    public static void loadFloor(ClientWorld world, int id) {
        world.setDimension(0, 256);
        for (int cx = -2; cx <= 2; cx++) {
            for (int cz = -2; cz <= 2; cz++) {
                TestWorlds.Section[] sections = new TestWorlds.Section[16];
                for (int i = 0; i < sections.length; i++) {
                    sections[i] = new TestWorlds.Section();
                }
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        sections[63 >> 4].set(x, 63 & 15, z, id);
                    }
                }
                world.loadColumn(cx, cz, sections);
            }
        }
    }
}
