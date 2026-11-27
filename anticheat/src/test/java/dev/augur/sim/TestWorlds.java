package dev.augur.sim;

import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import dev.augur.world.BlockTable;
import dev.augur.world.ClientWorld;

/** Synthetic block tables and worlds for engine tests. */
final class TestWorlds {
    static final int AIR = 0;
    static final int STONE = 1;
    static final int ICE = 2;
    static final int SLAB = 3;
    static final int SLIME = 4;
    static final int WATER = 5;
    static final int SOUL_SAND = 6;
    static final int LADDER = 7;
    static final int COBWEB = 8;
    static final int BERRY = 9;
    static final int TOP_SLAB = 10;
    static final int HONEY = 11;

    private TestWorlds() {
    }

    static BlockTable table() {
        BlockTable.Builder b = BlockTable.builder(12, "test");
        b.air(AIR);
        b.solid(STONE, 0.6F);
        b.solid(ICE, 0.98F);
        b.set(SLAB, 0, 0.6F, 1.0F, 1.0F, new double[] {0, 0, 0, 1, 0.5, 1}, new double[] {0, 0, 0, 1, 0.5, 1});
        b.set(SLIME, BlockTable.SLIME, 0.8F, 1.0F, 1.0F, new double[] {0, 0, 0, 1, 1, 1}, new double[] {0, 0, 0, 1, 1, 1});
        b.set(WATER, BlockTable.WATER | BlockTable.FLUID | BlockTable.REPLACEABLE, 0.6F, 1.0F, 1.0F, null, null);
        b.set(SOUL_SAND, 0, 0.6F, 0.4F, 1.0F, new double[] {0, 0, 0, 1, 0.875, 1}, new double[] {0, 0, 0, 1, 1, 1});
        b.set(LADDER, BlockTable.CLIMBABLE, 0.6F, 1.0F, 1.0F, new double[] {0, 0, 0.8125, 1, 1, 1}, new double[] {0, 0, 0.8125, 1, 1, 1});
        b.set(COBWEB, BlockTable.STUCK, 0.6F, 1.0F, 1.0F, null, new double[] {0, 0, 0, 1, 1, 1});
        b.set(BERRY, BlockTable.STUCK | BlockTable.BERRY | BlockTable.REPLACEABLE, 0.6F, 1.0F, 1.0F, null,
                new double[] {0.1875, 0, 0.1875, 0.8125, 0.5, 0.8125});
        b.set(TOP_SLAB, 0, 0.6F, 1.0F, 1.0F, new double[] {0, 0.5, 0, 1, 1, 1}, new double[] {0, 0.5, 0, 1, 1, 1});
        b.set(HONEY, BlockTable.HONEY, 0.6F, 0.4F, 0.5F, new double[] {0.0625, 0, 0.0625, 0.9375, 0.9375, 0.9375},
                new double[] {0, 0, 0, 1, 1, 1});
        return b.build();
    }

    /** Mutable 16^3 section. */
    static final class Section implements BaseChunk {
        final int[] ids = new int[4096];

        @Override
        public int getBlockId(int x, int y, int z) {
            return ids[(y << 8) | (z << 4) | x];
        }

        @Override
        public void set(int x, int y, int z, int id) {
            ids[(y << 8) | (z << 4) | x] = id;
        }

        @Override
        public boolean isEmpty() {
            for (int id : ids) {
                if (id != 0) {
                    return false;
                }
            }
            return true;
        }
    }

    /** World with min Y 0 and height 256 where every chunk in [-r, r] has a floor of {@code floor} at y=63. */
    static ClientWorld flat(int radiusChunks, int floor) {
        ClientWorld w = new ClientWorld();
        w.setDimension(0, 256);
        for (int cx = -radiusChunks; cx <= radiusChunks; cx++) {
            for (int cz = -radiusChunks; cz <= radiusChunks; cz++) {
                Section[] sections = new Section[16];
                for (int i = 0; i < sections.length; i++) {
                    sections[i] = new Section();
                }
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        sections[63 >> 4].set(x, 63 & 15, z, floor);
                    }
                }
                w.loadColumn(cx, cz, sections);
            }
        }
        return w;
    }

    /** Places a block via a server block change already acknowledged by the client. */
    static void place(ClientWorld w, int x, int y, int z, int id) {
        w.setBlock(x, y, z, id, 0);
        w.acknowledge(10);
    }
}
