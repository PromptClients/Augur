package dev.augur.tools;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import dev.augur.sim.CollisionSpace;
import dev.augur.sim.PhysicsParams;
import dev.augur.sim.PredictionContext;
import dev.augur.sim.PredictionEngine;
import dev.augur.sim.PredictionResult;
import dev.augur.world.BlockTable;
import dev.augur.world.BlockTableDump;
import dev.augur.world.ClientWorld;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

/**
 * Real players' survival movement in their own worlds through the prediction engine (0.11.0).
 *
 * <p>The streams come from GamingDatasets' recordings (test-harness/human-data/gamecrate_convert.py):
 * every client tick's exact position and rotation, the keys of that tick, the chunks around the
 * player and every block change. The block table is the server's own (dumped by the plugin). What
 * the recordings do not contain is left uncertain (sprint state, item use) or reported as such
 * (knockback, riding, elytra and creative flight are not recorded, so their ticks fail).</p>
 *
 * <p>Skipped unless {@code -Daugur.gamecrate=<dir with streams/ and block-table-1.21.1.tsv>}. Writes
 * {@code build/reports/gamecrate-replay.txt}.</p>
 */
class GamecrateReplayTest {
    private static final double THRESHOLD = 0.003;

    /** One 16^3 section of block ids. */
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
            return false;
        }
    }

    static final class Tick {
        int tick;
        double x;
        double y;
        double z;
        float yaw;
        float pitch;
        int dim;
        int flags;
        int forward;
        int strafe;
        int actionFlags;
        boolean hasAction;
    }

    static final class Stats {
        long ticks;
        long predicted;
        long over;
        long over01;
        long paused;
        long teleports;
        long vehicleTicks;
        long vehicleOver;
        final Map<String, Long> exempt = new TreeMap<>();
        final Map<String, Long> overEnv = new HashMap<>();
        final Map<String, Long> overKind = new HashMap<>();
        final List<String> examples = new ArrayList<>();
        final long[] hist = new long[12];
        final Map<String, Long> unknownNames = new HashMap<>();

        void add(Stats o) {
            ticks += o.ticks;
            predicted += o.predicted;
            over += o.over;
            over01 += o.over01;
            paused += o.paused;
            teleports += o.teleports;
            vehicleTicks += o.vehicleTicks;
            vehicleOver += o.vehicleOver;
            o.exempt.forEach((k, v) -> exempt.merge(k, v, Long::sum));
            o.overEnv.forEach((k, v) -> overEnv.merge(k, v, Long::sum));
            o.overKind.forEach((k, v) -> overKind.merge(k, v, Long::sum));
            o.unknownNames.forEach((k, v) -> unknownNames.merge(k, v, Long::sum));
            for (int i = 0; i < hist.length; i++) {
                hist[i] += o.hist[i];
            }
            if (examples.size() < 80) {
                examples.addAll(o.examples.subList(0, Math.min(o.examples.size(), 80 - examples.size())));
            }
        }
    }

    @Test
    void replayRealSurvivalMovement() throws IOException {
        String dir = System.getProperty("augur.gamecrate");
        assumeTrue(dir != null && !dir.isBlank(), "set -Daugur.gamecrate=<dir> to run");
        Path root = Paths.get(dir);
        BlockTableDump.Loaded loaded = BlockTableDump.read(root.resolve("block-table-1.21.1.tsv"));
        namesRef = loaded.names;
        BlockTable previous = BlockTable.get();
        BlockTable.install(loaded.table);
        try {
            List<Path> streams = new ArrayList<>();
            try (var s = Files.list(root.resolve("streams"))) {
                s.filter(p -> p.toString().endsWith(".bin.gz")).sorted().forEach(streams::add);
            }
            String only = System.getProperty("augur.gamecrateOnly", "");
            Stats total = new Stats();
            StringBuilder perFile = new StringBuilder();
            for (Path p : streams) {
                if (!only.isEmpty() && !p.getFileName().toString().startsWith(only)) {
                    continue;
                }
                Stats st = replay(p, loaded);
                total.add(st);
                perFile.append(String.format(Locale.ROOT, "%-28s ticks %6d predicted %6d over %5d (%.3f%%) over0.1 %4d tp %3d%n",
                        p.getFileName(), st.ticks, st.predicted, st.over, 100.0 * st.over / Math.max(1, st.predicted),
                        st.over01, st.teleports));
            }
            StringBuilder out = new StringBuilder();
            out.append(String.format(Locale.ROOT, "files %d ticks %d predicted %d over-threshold %d (%.3f%%) over-0.1 %d paused %d teleports %d%n",
                    streams.size(), total.ticks, total.predicted, total.over, 100.0 * total.over / Math.max(1, total.predicted),
                    total.over01, total.paused, total.teleports));
            out.append(String.format(Locale.ROOT, "riding or gliding (left out): %d ticks, %d over the threshold%n",
                    total.vehicleTicks, total.vehicleOver));
            out.append("offset histogram (log10 buckets from <1e-9 to >=1): ").append(Arrays.toString(total.hist)).append('\n');
            out.append("exempt reasons: ").append(total.exempt).append('\n');
            out.append("over-threshold by kind: ").append(sorted(total.overKind, 30)).append('\n');
            out.append("over-threshold by nearby block: ").append(sorted(total.overEnv, 40)).append('\n');
            out.append("unknown palette names: ").append(sorted(total.unknownNames, 30)).append('\n');
            out.append(perFile);
            out.append("examples:\n");
            for (String e : total.examples) {
                out.append("  ").append(e).append('\n');
            }
            Path report = Paths.get("build", "reports", "gamecrate-replay.txt");
            Files.createDirectories(report.getParent());
            Files.writeString(report, out.toString());
            System.out.println(out);
        } finally {
            BlockTable.install(previous);
        }
    }

    private static String sorted(Map<String, Long> m, int n) {
        StringBuilder sb = new StringBuilder("{");
        m.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).limit(n)
                .forEach(e -> sb.append(e.getKey()).append('=').append(e.getValue()).append(", "));
        return sb.append('}').toString();
    }

    private static int idOf(BlockTableDump.Loaded l, String name, Stats st) {
        Integer id = l.ids.get(name);
        if (id == null) {
            // States of a newer version, or block entities' extra properties: unknown (dynamic).
            st.unknownNames.merge(name.replaceAll("\\[.*", ""), 1L, Long::sum);
            return l.table.size();
        }
        return id;
    }

    private Stats replay(Path file, BlockTableDump.Loaded l) throws IOException {
        Stats st = new Stats();
        vehicleUntil = Integer.MIN_VALUE;
        BlockTable table = l.table;
        ClientWorld world = new ClientWorld();
        world.setDimension(-64, 384);
        PredictionEngine engine = new PredictionEngine(THRESHOLD);
        PredictionContext ctx = new PredictionContext();
        ctx.world = world;
        ctx.table = table;
        ctx.versions[0] = PhysicsParams.DEFAULT;
        ctx.versionCount = 1;
        Map<String, Integer> cache = new HashMap<>();
        Tick pending = null;
        Tick last = null;
        boolean sneakPrev = false;
        int sneakChanged = -100;
        int sprintChanged = -100;
        boolean sprintKeyPrev = false;
        int useUntil = -1;
        int attackTick = -100;
        int lastDim = -1;
        long seq = 0;
        CollisionSpace probe = new CollisionSpace();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(Files.newInputStream(file), 1 << 16), 1 << 16))) {
            while (true) {
                int type;
                try {
                    type = in.readUnsignedByte();
                } catch (EOFException e) {
                    break;
                }
                switch (type) {
                    case 1 -> {
                        Tick t = new Tick();
                        t.tick = in.readInt();
                        in.readLong();
                        t.x = in.readDouble();
                        t.y = in.readDouble();
                        t.z = in.readDouble();
                        t.yaw = in.readFloat();
                        t.pitch = in.readFloat();
                        t.dim = in.readUnsignedByte();
                        t.flags = in.readUnsignedByte();
                        if (pending != null) {
                            // A tick without its action: process with no keys known.
                            last = process(pending, last, engine, ctx, world, table, probe, st, sneakPrev, sneakChanged,
                                    sprintChanged, useUntil, attackTick, lastDim);
                            lastDim = pending.dim;
                        }
                        pending = t;
                    }
                    case 2 -> {
                        int tick = in.readInt();
                        int forward = in.readByte();
                        int strafe = in.readByte();
                        int flags = in.readUnsignedByte();
                        in.readFloat();
                        in.readFloat();
                        in.readByte();
                        if (pending != null && pending.tick == tick) {
                            pending.forward = forward;
                            pending.strafe = strafe;
                            pending.actionFlags = flags;
                            pending.hasAction = true;
                            boolean sneak = (flags & 2) != 0;
                            if (sneak != sneakPrev) {
                                sneakChanged = tick;
                            }
                            boolean sprintKey = (flags & 4) != 0;
                            if (sprintKey != sprintKeyPrev) {
                                sprintChanged = tick;
                            }
                            if ((flags & 16) != 0) {
                                useUntil = tick + 40;
                            }
                            if ((flags & 8) != 0) {
                                attackTick = tick;
                            }
                            last = process(pending, last, engine, ctx, world, table, probe, st, sneakPrev, sneakChanged,
                                    sprintChanged, useUntil, attackTick, lastDim);
                            lastDim = pending.dim;
                            sneakPrev = sneak;
                            sprintKeyPrev = sprintKey;
                            pending = null;
                        }
                    }
                    case 3 -> {
                        in.readInt();
                        int cx = in.readInt();
                        int cz = in.readInt();
                        int n = in.readUnsignedShort();
                        BaseChunk[] sections = new BaseChunk[24];
                        for (int i = 0; i < n; i++) {
                            int sy = in.readByte();
                            int pal = in.readUnsignedShort();
                            int[] ids = new int[pal];
                            for (int k = 0; k < pal; k++) {
                                String name = readString(in);
                                Integer id = cache.get(name);
                                if (id == null) {
                                    id = idOf(l, name, st);
                                    cache.put(name, id);
                                }
                                ids[k] = id;
                            }
                            Section s = new Section();
                            for (int k = 0; k < 4096; k++) {
                                int v = in.readUnsignedShort();
                                s.ids[k] = v < pal ? ids[v] : table.size();
                            }
                            int index = sy + 4;
                            if (index >= 0 && index < sections.length) {
                                sections[index] = s;
                            }
                        }
                        for (int i = 0; i < sections.length; i++) {
                            if (sections[i] == null) {
                                sections[i] = new Section();
                            }
                        }
                        world.loadColumn(cx, cz, sections);
                    }
                    case 4 -> {
                        in.readInt();
                        world.unloadColumn(in.readInt(), in.readInt());
                    }
                    case 5 -> {
                        in.readInt();
                        int x = in.readInt();
                        int y = in.readInt();
                        int z = in.readInt();
                        String name = readString(in);
                        if (name.equals("minecraft:air")) {
                            name = "Block{minecraft:air}";
                        }
                        Integer id = cache.get(name);
                        if (id == null) {
                            id = idOf(l, name, st);
                            cache.put(name, id);
                        }
                        if (world.isLoaded(x, z)) {
                            world.setBlock(x, y, z, id, ++seq);
                            world.acknowledge(seq);
                        }
                    }
                    default -> throw new IOException("bad record " + type + " in " + file);
                }
            }
        }
        return st;
    }

    private static String readString(DataInputStream in) throws IOException {
        int n = in.readUnsignedShort();
        byte[] b = new byte[n];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    private Tick process(Tick t, Tick last, PredictionEngine engine, PredictionContext ctx, ClientWorld world, BlockTable table,
                         CollisionSpace probe, Stats st, boolean sneakPrev, int sneakChanged, int sprintChanged, int useUntil,
                         int attackTick, int lastDim) {
        st.ticks++;
        if ((t.flags & 1) != 0) {
            st.paused++;
            return last;
        }
        boolean teleport = last == null || t.dim != lastDim
                || Math.abs(t.x - last.x) + Math.abs(t.y - last.y) + Math.abs(t.z - last.z) > 8.0
                || t.tick != last.tick + 1;
        ctx.resetTick();
        ctx.x = t.x;
        ctx.y = t.y;
        ctx.z = t.z;
        ctx.positionChanged = true;
        ctx.yaw = t.yaw;
        ctx.pitch = t.pitch;
        ctx.prevYaw = last != null ? last.yaw : t.yaw;
        ctx.prevPitch = last != null ? last.pitch : t.pitch;
        ctx.onGround = groundBelow(probe, world, table, t, last);
        boolean sneak = (t.actionFlags & 2) != 0;
        boolean sprintKey = (t.actionFlags & 4) != 0;
        ctx.shiftDown = sneak;
        ctx.shiftPrevious = sneakPrev;
        ctx.shiftUncertain = t.tick - sneakChanged <= 2 || !t.hasAction;
        // The sprint state is not recorded (only the key): both states are possible.
        ctx.sprinting = sprintKey || t.forward > 0;
        ctx.sprintUncertain = true;
        ctx.modifiers[0] = true;
        ctx.modifiers[1] = false;
        ctx.modifierCount = 2;
        ctx.useItemPossible = t.tick <= useUntil;
        ctx.attackSlowdownMax = t.tick - attackTick <= 1 && (t.flags & 4) != 0 ? 1 : 0;
        ctx.needNoInputOffset = (t.flags & 2) != 0;
        ctx.versionCount = 1;
        if (teleport) {
            ctx.teleport = true;
            ctx.teleportRelative = 0;
            st.teleports++;
            if (last == null || t.dim != lastDim) {
                engine.reset();
            }
        }
        PredictionResult r = engine.process(ctx);
        // Riding and gliding are not recorded: flat movement faster than any player on foot (no
        // ice below) or anything faster than 0.7 blocks per tick marks the next 40 ticks.
        if (last != null && !teleport) {
            double hs = Math.hypot(t.x - last.x, t.z - last.z);
            double dy = t.y - last.y;
            boolean flatFast = hs > 0.3 && Math.abs(dy) < 1.0E-7 && !iceBelow(world, table, t);
            if (flatFast || hs > 0.7) {
                vehicleUntil = t.tick + 40;
            }
        }
        if (r.predicted && t.tick <= vehicleUntil) {
            st.vehicleTicks++;
            if (r.offset > THRESHOLD) {
                st.vehicleOver++;
            }
            return t;
        }
        if (!r.predicted) {
            if (r.exemptReason != null) {
                st.exempt.merge(r.exemptReason, 1L, Long::sum);
            }
            return t;
        }
        st.predicted++;
        double off = r.offset;
        int bucket = off < 1.0E-9 ? 0 : Math.min(11, (int) Math.floor(Math.log10(off)) + 10);
        st.hist[bucket]++;
        if (off > THRESHOLD) {
            st.over++;
            if (off > 0.1) {
                st.over01++;
            }
            String kind = Math.abs(r.offsetY) >= Math.hypot(r.offsetX, r.offsetZ) ? (r.offsetY > 0 ? "up" : "down")
                    : (Math.hypot(r.actualX, r.actualZ) > Math.hypot(r.predictedX, r.predictedZ) ? "faster" : "slower");
            if ((t.flags & 2) != 0) {
                kind += "+screen";
            }
            if (t.tick - attackTick <= 2) {
                kind += "+attack";
            }
            if (r.fluid) {
                kind += "+fluid";
            }
            st.overKind.merge(kind, 1L, Long::sum);
            String env = environment(world, table, t);
            st.overEnv.merge(env, 1L, Long::sum);
            if (st.examples.size() < 30 || (off > 0.1 && st.examples.size() < 60)) {
                st.examples.add(String.format(Locale.ROOT, "t%d off %.5f o=(%.4f,%.4f,%.4f) a=(%.4f,%.4f,%.4f) in[%s] keys f%d s%d %s%s%s env %s alt %s",
                        t.tick, off, r.offsetX, r.offsetY, r.offsetZ, r.actualX, r.actualY, r.actualZ, r.input,
                        t.forward, t.strafe, sneak ? "sneak " : "", sprintKey ? "sprint " : "",
                        (t.actionFlags & 1) != 0 ? "jump" : "", env, r.startAlternative)
                        + (System.getProperty("augur.gamecrateBlocks") != null ? " blocks " + blocksAround(world, t) : ""));
            }
        }
        return t;
    }

    /** Debugging: the names of the blocks under and around the feet. */
    private static String blocksAround(ClientWorld world, Tick t) {
        java.util.TreeSet<String> names = new java.util.TreeSet<>();
        String[] all = namesRef;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    int id = world.id((int) Math.floor(t.x) + dx, (int) Math.floor(t.y) + dy, (int) Math.floor(t.z) + dz);
                    if (id >= 0 && all != null && id < all.length && !all[id].contains("minecraft:air")) {
                        names.add((dy < 0 ? "below:" : "") + all[id].replace("Block{minecraft:", "").replace("}", ""));
                    }
                }
            }
        }
        return String.format(Locale.ROOT, "pos(%.3f,%.4f,%.3f) %s", t.x, t.y, t.z, names);
    }

    private static String[] namesRef;

    private int vehicleUntil = Integer.MIN_VALUE;

    private static boolean iceBelow(ClientWorld world, BlockTable table, Tick t) {
        for (int dy = 1; dy <= 2; dy++) {
            int id = world.id((int) Math.floor(t.x), (int) Math.floor(t.y - 0.5) - (dy - 1), (int) Math.floor(t.z));
            if (id >= 0 && (table.flags(id) & BlockTable.ICE) != 0 || id >= 0 && table.friction(id) > 0.7F) {
                return true;
            }
        }
        return false;
    }

    /** The reported ground state: no vertical movement and a block top within 1e-6 under the box. */
    private static boolean groundBelow(CollisionSpace cs, ClientWorld world, BlockTable table, Tick t, Tick last) {
        if (last == null || Math.abs(t.y - last.y) > 1.0E-9) {
            return false;
        }
        double hw = 0.3;
        cs.gather(world, table, false, t.x - 1, t.y - 2, t.z - 1, t.x + 1, t.y + 1, t.z + 1,
                t.x - 1, t.y - 1, t.z - 1, t.x + 1, t.y + 1, t.z + 1);
        cs.context(t.y, false, 0.0F, false);
        return !cs.noCollision(t.x - hw, t.y - 1.0E-6, t.z - hw, t.x + hw, t.y, t.z + hw);
    }

    /** The least common movement-relevant block around the player's feet, to group failures by. */
    private static String environment(ClientWorld world, BlockTable table, Tick t) {
        String best = "plain";
        int bestRank = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = -1; dy <= 2; dy++) {
                    int id = world.id((int) Math.floor(t.x) + dx, (int) Math.floor(t.y) + dy, (int) Math.floor(t.z) + dz);
                    if (id == ClientWorld.UNLOADED) {
                        return "unloaded";
                    }
                    int f = table.flags(id);
                    int rank;
                    String name;
                    if ((f & BlockTable.DYNAMIC) != 0) {
                        rank = 9;
                        name = "dynamic";
                    } else if ((f & (BlockTable.WATER | BlockTable.LAVA)) != 0) {
                        rank = 8;
                        name = (f & BlockTable.WATER) != 0 ? "water" : "lava";
                    } else if ((f & (BlockTable.CLIMBABLE | BlockTable.SCAFFOLDING | BlockTable.POWDER_SNOW)) != 0) {
                        rank = 7;
                        name = "climbable";
                    } else if ((f & (BlockTable.STUCK | BlockTable.HONEY | BlockTable.SLIME | BlockTable.BED)) != 0) {
                        rank = 6;
                        name = "special";
                    } else if ((f & BlockTable.OFFSET) != 0) {
                        rank = 4;
                        name = "offset-plant";
                    } else if ((f & (BlockTable.NO_COLLISION | BlockTable.FULL_COLLISION)) == 0) {
                        rank = 5;
                        name = "partial-shape";
                    } else {
                        continue;
                    }
                    if (rank > bestRank) {
                        bestRank = rank;
                        best = name;
                    }
                }
            }
        }
        return best;
    }
}
