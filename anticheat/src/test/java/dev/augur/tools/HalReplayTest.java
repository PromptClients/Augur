package dev.augur.tools;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.augur.alert.AlertSink;
import dev.augur.check.Check;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerData;
import dev.augur.data.TransactionTracker;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Replays FrozenOrb's HALData: 30-second clips of real PvP recorded server-side on a 1.8 PvP server
 * in 2016, every movement packet with its rotation change, every arm swing and attack with its
 * arrival time. The {@code Vanilla} clips are five legit players fighting, the {@code Hacks} clips
 * 2016 cheat clients (Huzuni, Wolfram, Wurst, ...) with named modules, {@code UnidentifiedHacks}
 * players caught cheating, {@code Advantages} an external autoclicker at 10 and 100 CPS.
 *
 * <p>Two passes per clip, because the clips hold no positions and no target:</p>
 * <ul>
 *   <li><b>clicks</b>: the swings at the client tick they arrived in (number of movement packets
 *   before them), the player facing an engaged target, through AutoClicker and the other click
 *   checks;</li>
 *   <li><b>rotations</b>: the rotation stream (integrated from the recorded deltas), every tick
 *   judged as combat, through the rotation checks that need no target (sensitivity grid, linear
 *   aim, rotation invariants).</li>
 * </ul>
 *
 * <p>Skipped unless {@code -Daugur.halReplay=<dir>} points at the extracted HALData folders (see
 * test-harness/human-data/fetch_haldata.py). Writes {@code build/reports/hal-replay.txt}.</p>
 */
class HalReplayTest {
    private static final int TARGET = 99;
    private static final String[] CATEGORIES = {"Vanilla", "Advantages", "Hacks", "UnidentifiedHacks"};
    private static final Pattern CPS = Pattern.compile("\"cps\":([0-9.]+)");
    private static final Pattern CONSISTENT = Pattern.compile("\"consistentWindow\":(true|false)");
    private static final Pattern SENS = Pattern.compile("\"sensitivity\":([0-9.]+)");

    static final class Sink implements AlertSink {
        final Map<String, Integer> flags = new TreeMap<>();
        final List<Double> windowCps = new ArrayList<>();
        int consistent;
        final List<Double> sens = new ArrayList<>();
        final List<String> examples = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            if (check.name().equals("NoSwing")) {
                // 1.8 sends the swing before its attack and the clips record attacks on arrival at
                // the game thread: the order of the two is not the 1.21 packet order NoSwing checks.
                return;
            }
            String key = check.name() + "/" + check.type() + (alert ? " (alert)" : "");
            flags.merge(key, 1, Integer::sum);
            if (alert && examples.size() < 2) {
                examples.add(check.name() + "/" + check.type() + " " + detailsJson);
            }
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
            if (source.startsWith("AutoClicker")) {
                Matcher m = CPS.matcher(detailsJson);
                if (m.find()) {
                    windowCps.add(Double.parseDouble(m.group(1)));
                }
                Matcher c = CONSISTENT.matcher(detailsJson);
                if (c.find() && c.group(1).equals("true")) {
                    consistent++;
                }
            } else if (source.startsWith("Aim/Sensitivity")) {
                Matcher s = SENS.matcher(detailsJson);
                if (s.find()) {
                    sens.add(Double.parseDouble(s.group(1)));
                }
            }
        }

        @Override
        public boolean telemetryEnabled() {
            return true;
        }

        boolean alerted() {
            return flags.keySet().stream().anyMatch(k -> k.endsWith("(alert)"));
        }
    }

    /** One recorded event: move (with rotation deltas), animation (swing) or attack. */
    record Event(char kind, double yawDelta, double pitchDelta, long millis) {
    }

    @Test
    void replayHalData() throws IOException {
        String dir = System.getProperty("augur.halReplay");
        assumeTrue(dir != null && !dir.isBlank(), "set -Daugur.halReplay=<dir> to run");
        Path root = Paths.get(dir);
        StringBuilder out = new StringBuilder();
        StringBuilder detail = new StringBuilder();
        for (String category : CATEGORIES) {
            Path catDir = root.resolve(category);
            if (!Files.isDirectory(catDir)) {
                continue;
            }
            List<Path> files;
            try (Stream<Path> s = Files.list(catDir)) {
                files = s.filter(p -> p.toString().endsWith(".csv")).sorted().toList();
            }
            int clips = 0;
            long moves = 0;
            long swings = 0;
            long attacks = 0;
            int clickAlerts = 0;
            int rotAlerts = 0;
            Map<String, Integer> clickFlags = new TreeMap<>();
            Map<String, Integer> rotFlags = new TreeMap<>();
            List<Double> cps = new ArrayList<>();
            int windows = 0;
            int consistent = 0;
            List<Double> sens = new ArrayList<>();
            Map<String, int[]> perClient = new TreeMap<>();
            for (Path f : files) {
                List<Event> events = read(f);
                if (events.isEmpty()) {
                    continue;
                }
                clips++;
                for (Event e : events) {
                    switch (e.kind) {
                        case 'm' -> moves++;
                        case 's' -> swings++;
                        case 'a' -> attacks++;
                        default -> { }
                    }
                }
                Sink clicks = clicks(events);
                Sink rots = rotations(events);
                clicks.flags.forEach((k, v) -> clickFlags.merge(k, v, Integer::sum));
                rots.flags.forEach((k, v) -> rotFlags.merge(k, v, Integer::sum));
                if (clicks.alerted()) {
                    clickAlerts++;
                }
                if (rots.alerted()) {
                    rotAlerts++;
                }
                cps.addAll(clicks.windowCps);
                windows += clicks.windowCps.size();
                consistent += clicks.consistent;
                sens.addAll(rots.sens);
                String name = f.getFileName().toString();
                String[] parts = name.replace(".csv", "").split("-", 3);
                String client = parts.length == 3 ? parts[2] : name;
                int[] pc = perClient.computeIfAbsent(client, k -> new int[3]);
                pc[0]++;
                pc[1] += clicks.alerted() || rots.alerted() ? 1 : 0;
                detail.append(String.format(Locale.ROOT, "%-20s %-70s swings=%4d windows=%3d maxCps=%5.1f sens=%s clicks=%s rot=%s%n",
                        category, name, clicks.windowCps.isEmpty() ? 0 : countSwings(events), clicks.windowCps.size(),
                        clicks.windowCps.stream().mapToDouble(Double::doubleValue).max().orElse(0.0),
                        rots.sens.isEmpty() ? "-" : String.format(Locale.ROOT, "%.0f%%", median(rots.sens)),
                        clicks.flags, rots.flags));
                for (String ex : clicks.examples) {
                    detail.append("      ").append(ex, 0, Math.min(ex.length(), 220)).append('\n');
                }
                for (String ex : rots.examples) {
                    detail.append("      ").append(ex, 0, Math.min(ex.length(), 220)).append('\n');
                }
            }
            Collections.sort(cps);
            out.append(String.format(Locale.ROOT, "== %s: %d clips (%.1f min), %d moves, %d swings, %d attacks%n",
                    category, clips, moves / 20.0 / 60.0, moves, swings, attacks));
            out.append(String.format(Locale.ROOT, "   clips with an alert: click pass %d, rotation pass %d%n", clickAlerts, rotAlerts));
            out.append(String.format(Locale.ROOT, "   AutoClicker windows=%d consistent=%d (%.1f%%) window CPS p50=%.1f p90=%.1f p99=%.1f max=%.1f%n",
                    windows, consistent, windows == 0 ? 0.0 : 100.0 * consistent / windows, pct(cps, 0.5), pct(cps, 0.9),
                    pct(cps, 0.99), cps.isEmpty() ? 0.0 : cps.get(cps.size() - 1)));
            out.append("   click-pass violations: ").append(clickFlags).append('\n');
            out.append("   rotation-pass violations: ").append(rotFlags).append('\n');
            out.append(String.format(Locale.ROOT, "   sensitivity estimates=%d median=%s%n", sens.size(),
                    sens.isEmpty() ? "-" : String.format(Locale.ROOT, "%.1f%%", median(sens))));
            if (!category.equals("Vanilla")) {
                out.append("   per client/module (clips, clips with an alert): ");
                perClient.forEach((k, v) -> out.append(k).append('=').append(v[0]).append('/').append(v[1]).append(' '));
                out.append('\n');
            }
        }
        out.append('\n').append(detail);
        Path report = Paths.get("build", "reports", "hal-replay.txt");
        Files.createDirectories(report.getParent());
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(report, StandardCharsets.UTF_8))) {
            w.print(out);
        }
        System.out.println(out.substring(0, Math.min(out.length(), 6000)));
    }

    private static int countSwings(List<Event> events) {
        int n = 0;
        for (Event e : events) {
            if (e.kind == 's') {
                n++;
            }
        }
        return n;
    }

    /** Parses one HALData clip; columns EVENT,XZ_DELTA,Y_DELTA,PITCH_DELTA,YAW_DELTA,...,TIMESTAMP,offset. */
    static List<Event> read(Path f) throws IOException {
        List<Event> events = new ArrayList<>();
        for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] c = line.split(",", -1);
            if (c.length < 12) {
                continue;
            }
            long ms;
            try {
                ms = Long.parseLong(c[11].trim());
            } catch (NumberFormatException e) {
                continue;
            }
            switch (c[0]) {
                case "move" -> {
                    double pitch = c[3].isEmpty() ? 0.0 : Double.parseDouble(c[3]);
                    double yaw = c[4].isEmpty() ? 0.0 : Double.parseDouble(c[4]);
                    events.add(new Event('m', yaw, pitch, ms));
                }
                case "animation" -> events.add(new Event('s', 0, 0, ms));
                case "attack" -> events.add(new Event('a', 0, 0, ms));
                default -> { }
            }
        }
        return events;
    }

    /** Click pass: swings in their arrival tick, facing an engaged target 2.5 blocks ahead. */
    private static Sink clicks(List<Event> events) {
        Sink sink = new Sink();
        PlayerData d = new PlayerData(UUID.randomUUID(), "hal", null, AugurConfig.defaults(), sink);
        d.setTestEntityId(1);
        long[] nanos = {1_000_000_000L};
        int[] ping = {0};
        d.entities.spawnPlayer(TARGET, 0.0, 64.0, 2.5);
        for (int i = 0; i < 3; i++) {
            tick(d, nanos, ping, 0.0F, 0.0F, false);
        }
        d.handleAttack(TARGET, nanos[0]);
        tick(d, nanos, ping, 0.0F, 0.0F, false);
        long base = events.get(0).millis;
        // 1.8 sends the swing before the attack it belongs to; 1.9+ sends the attack first.
        boolean heldSwing = false;
        long heldAt = 0L;
        for (Event e : events) {
            long at = nanos[0] - 50_000_000L + Math.max(0L, Math.min(49L, e.millis - base)) * 1_000_000L;
            if (heldSwing && e.kind != 'a') {
                d.handleSwing(heldAt);
                heldSwing = false;
            }
            switch (e.kind) {
                case 'm' -> tick(d, nanos, ping, 0.0F, 0.0F, false);
                case 's' -> {
                    heldSwing = true;
                    heldAt = at;
                }
                case 'a' -> {
                    d.handleAttack(TARGET, at);
                    if (heldSwing) {
                        d.handleSwing(heldAt);
                        heldSwing = false;
                    }
                }
                default -> { }
            }
            base = e.kind == 'm' ? e.millis : base;
        }
        return sink;
    }

    /** Rotation pass: the recorded rotation changes, every tick a combat tick, no clicks. */
    private static Sink rotations(List<Event> events) {
        Sink sink = new Sink();
        PlayerData d = new PlayerData(UUID.randomUUID(), "hal", null, AugurConfig.defaults(), sink);
        d.setTestEntityId(1);
        d.setTestAlwaysInCombat(true);
        // Integrate the pitch first to centre it inside [-90, 90] (the clips start at an unknown pitch).
        double p = 0.0;
        double lo = 0.0;
        double hi = 0.0;
        for (Event e : events) {
            if (e.kind == 'm') {
                p += e.pitchDelta;
                lo = Math.min(lo, p);
                hi = Math.max(hi, p);
            }
        }
        double offset = hi - lo < 180.0 ? -(lo + hi) / 2.0 : 0.0;
        float yaw = 0.0F;
        float pitch = (float) offset;
        long[] nanos = {1_000_000_000L};
        int[] ping = {0};
        for (Event e : events) {
            if (e.kind != 'm') {
                continue;
            }
            boolean changed = e.yawDelta != 0.0 || e.pitchDelta != 0.0;
            yaw = (float) (yaw + e.yawDelta);
            pitch = (float) (pitch + e.pitchDelta);
            tick(d, nanos, ping, yaw, pitch, changed);
        }
        return sink;
    }

    private static void tick(PlayerData d, long[] nanos, int[] ping, float yaw, float pitch, boolean rotated) {
        int id = TransactionTracker.TAG | (++ping[0]);
        d.onTransactionSent(id, nanos[0]);
        d.handlePong(id, nanos[0] + 1);
        nanos[0] += 50_000_000L;
        d.refreshBukkitState(false, null, false, 0.1, false, 0.6, 3.0, 4.0, 0, false, 20);
        if (rotated || yaw != 0.0F || pitch != 0.0F) {
            d.handleFlying(false, 0.0, 0.0, 0.0, rotated, yaw, pitch, true, nanos[0]);
        } else {
            d.handleFlying(true, 0.0, 64.0, 0.0, false, 0.0F, 0.0F, true, nanos[0]);
        }
    }

    private static double median(List<Double> v) {
        List<Double> s = new ArrayList<>(v);
        Collections.sort(s);
        return s.get(s.size() / 2);
    }

    private static double pct(List<Double> sorted, double q) {
        if (sorted.isEmpty()) {
            return 0.0;
        }
        return sorted.get(Math.min(sorted.size() - 1, (int) Math.floor(q * sorted.size())));
    }
}
