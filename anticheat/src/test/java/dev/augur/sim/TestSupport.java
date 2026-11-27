package dev.augur.sim;

import dev.augur.world.ClientWorld;

/** Public test helpers for other packages. */
public final class TestSupport {
    private TestSupport() {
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
