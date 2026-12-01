package dev.augur.world;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Writes the server's block table to a text file and reads it back (0.11.0), so offline tools
 * (real-player movement replays in natural terrain) can use the exact table without a server.
 *
 * <p>One line per state: id, the state's name as {@code BlockState.toString()} prints it, flags,
 * friction, speed and jump factors, fluid height, offset type, moved shapes, maximum offsets,
 * context kind, host kind, collision boxes and outline boxes (comma-separated, block-local).</p>
 */
public final class BlockTableDump {
    private BlockTableDump() {
    }

    /** A table read back, with its state names. */
    public static final class Loaded {
        public final BlockTable table;
        public final Map<String, Integer> ids;
        public final String[] names;

        Loaded(BlockTable table, Map<String, Integer> ids, String[] names) {
            this.table = table;
            this.ids = ids;
            this.names = names;
        }
    }

    public static void write(BlockTable t, String[] names, Path out) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            w.write("# Augur block table: id\tname\tflags\tfriction\tspeed\tjump\tfluid\toffsetType\toffsetShapes"
                    + "\tmaxH\tmaxV\tcontext\thost\tcollision\toutline\tladder\ttrapdoor\tshulker\tanchor\tbed\n");
            for (int id = 0; id < t.size(); id++) {
                StringBuilder sb = new StringBuilder(160);
                sb.append(id).append('\t').append(names[id] == null ? "" : names[id]).append('\t')
                        .append(t.flags(id)).append('\t')
                        .append(t.friction(id)).append('\t').append(t.speedFactor(id)).append('\t').append(t.jumpFactor(id))
                        .append('\t').append(t.fluidOwnHeight(id)).append('\t').append(t.offsetType(id)).append('\t')
                        .append(t.offsetShapes(id)).append('\t').append(t.offsetMaxH(id)).append('\t').append(t.offsetMaxV(id))
                        .append('\t').append(t.contextKind(id)).append('\t').append(t.host(id)).append('\t');
                boxes(sb, (t.flags(id) & BlockTable.NO_COLLISION) != 0 ? new double[0] : t.collision(id));
                sb.append('\t');
                boxes(sb, t.outline(id));
                // 0.12.0 columns (facing ordinal + 1, 0 for none); older dumps end at the outline.
                sb.append('\t').append(t.ladderFacing(id)).append('\t').append(t.trapdoorFacing(id))
                        .append('\t').append(t.shulkerFacing(id));
                // 0.13.0 columns (anchor charge + 1, bed connected direction + 1).
                sb.append('\t').append(t.anchorCharge(id)).append('\t').append(t.bedConnected(id));
                sb.append('\n');
                w.write(sb.toString());
            }
        }
    }

    private static void boxes(StringBuilder sb, double[] b) {
        for (int i = 0; i < b.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format(Locale.ROOT, "%.17g", b[i]));
        }
    }

    public static Loaded read(Path in) throws IOException {
        java.util.List<String[]> rows = new java.util.ArrayList<>();
        try (BufferedReader r = Files.newBufferedReader(in, StandardCharsets.UTF_8)) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("#") || line.isEmpty()) {
                    continue;
                }
                rows.add(line.split("\t", -1));
            }
        }
        BlockTable.Builder b = BlockTable.builder(rows.size(), "dump");
        Map<String, Integer> ids = new HashMap<>(rows.size() * 2);
        String[] names = new String[rows.size()];
        for (String[] f : rows) {
            int id = Integer.parseInt(f[0]);
            names[id] = f[1];
            ids.put(f[1], id);
            int flags = Integer.parseInt(f[2]);
            double[] col = parse(f[13]);
            double[] out = parse(f[14]);
            b.set(id, flags, Float.parseFloat(f[3]), Float.parseFloat(f[4]), Float.parseFloat(f[5]),
                    col.length == 0 ? null : col, out.length == 0 ? null : out);
            b.fluidHeight(id, Float.parseFloat(f[6]));
            byte offsetType = Byte.parseByte(f[7]);
            if (offsetType != BlockTable.OFFSET_NONE) {
                b.offset(id, offsetType, Byte.parseByte(f[8]), Float.parseFloat(f[9]), Float.parseFloat(f[10]));
            }
            byte ctx = Byte.parseByte(f[11]);
            if (ctx != BlockTable.CTX_NONE) {
                b.context(id, ctx);
            }
            byte host = Byte.parseByte(f[12]);
            if (host != BlockTable.HOST_NONE) {
                b.host(id, host);
            }
            if (f.length >= 18) {
                int ladder = Integer.parseInt(f[15]);
                int trapdoor = Integer.parseInt(f[16]);
                int shulker = Integer.parseInt(f[17]);
                if (ladder > 0) {
                    b.ladder(id, ladder - 1);
                }
                if (trapdoor > 0) {
                    b.openTrapdoor(id, trapdoor - 1);
                }
                if (shulker > 0) {
                    b.shulkerBox(id, shulker - 1);
                }
            }
            if (f.length >= 20) {
                int anchor = Integer.parseInt(f[18]);
                int bed = Integer.parseInt(f[19]);
                if (anchor > 0) {
                    b.anchor(id, anchor - 1);
                }
                if (bed > 0) {
                    b.bed(id, bed - 1);
                }
            }
        }
        return new Loaded(b.build(), ids, names);
    }

    private static double[] parse(String s) {
        if (s.isEmpty()) {
            return new double[0];
        }
        String[] p = s.split(",");
        double[] d = new double[p.length];
        for (int i = 0; i < p.length; i++) {
            d[i] = Double.parseDouble(p[i]);
        }
        return d;
    }
}
