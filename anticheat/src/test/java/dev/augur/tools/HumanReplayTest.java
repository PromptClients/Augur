package dev.augur.tools;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.augur.alert.AlertSink;
import dev.augur.check.Check;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerData;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Replays recorded <em>human</em> camera input (OpenAI VPT contractor recordings: real players,
 * per-tick yaw/pitch as floats from the client) through Augur's rotation checks, with every tick
 * judged as a combat tick (worst case), and reports what would have flagged plus how well the
 * mouse-sensitivity grid was recovered.
 *
 * <p>Skipped unless {@code -Daugur.humanReplay=<dir>} points at per-episode CSVs (columns: tick,
 * yaw, pitch, dx, dy, attack, use, newAttack, newUse, gui, ...) with a {@code manifest.json}
 * carrying each episode's real {@code mouseSensitivity}. See test-harness/human-data/README.md.</p>
 */
class HumanReplayTest {

    static final class Sink implements AlertSink {
        final Map<String, Integer> flags = new TreeMap<>();
        final List<Double> onGrid = new ArrayList<>();
        final List<Double> sens = new ArrayList<>();
        private static final Pattern ON_GRID = Pattern.compile("\"onGrid\":([0-9.]+)");
        private static final Pattern SENS = Pattern.compile("\"sensitivity\":([0-9.]+)");

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            flags.merge(check.name() + "/" + check.type() + (alert ? " (alert)" : ""), 1, Integer::sum);
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
            if (source.startsWith("Aim/Sensitivity")) {
                Matcher m = ON_GRID.matcher(detailsJson);
                if (m.find()) {
                    onGrid.add(Double.parseDouble(m.group(1)));
                }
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
    }

    @Test
    void replayRecordedHumans() throws IOException {
        String dir = System.getProperty("augur.humanReplay");
        assumeTrue(dir != null && !dir.isBlank(), "set -Daugur.humanReplay=<dir> to run");
        Path root = Paths.get(dir);
        Map<String, Double> trueSens = readManifest(root.resolve("manifest.json"));
        List<Path> files;
        try (Stream<Path> s = Files.list(root)) {
            files = s.filter(p -> p.toString().endsWith(".csv")).sorted().toList();
        }
        Map<String, Integer> total = new TreeMap<>();
        int episodes = 0;
        long ticks = 0;
        long rotations = 0;
        int sensEvaluations = 0;
        int sensCorrect = 0;
        List<Double> allOnGrid = new ArrayList<>();
        int episodesWithAlert = 0;
        StringBuilder perEpisode = new StringBuilder();
        for (Path f : files) {
            String episode = f.getFileName().toString().replace(".csv", "");
            Sink sink = new Sink();
            PlayerData d = new PlayerData(UUID.randomUUID(), "human", null, AugurConfig.defaults(), sink);
            d.setTestEntityId(1);
            d.setTestAlwaysInCombat(true);
            long nanos = 1_000_000_000L;
            float lastYaw = Float.NaN;
            float lastPitch = Float.NaN;
            long epTicks = 0;
            long epRot = 0;
            long vehicleUntil = -1;
            boolean prevMouse = false;
            long row = 0;
            try (BufferedReader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                String line;
                while ((line = r.readLine()) != null) {
                    String[] c = line.split(",", -1);
                    if (c.length < 10 || c[1].isEmpty() || c[2].isEmpty()) {
                        continue;
                    }
                    float yaw = Float.parseFloat(c[1]);
                    float pitch = Float.parseFloat(c[2]);
                    boolean gui = "1".equals(c[9]);
                    boolean mouse = !c[3].isEmpty() && (Double.parseDouble(c[3]) != 0.0 || Double.parseDouble(c[4]) != 0.0);
                    nanos += 50_000_000L;
                    epTicks++;
                    row++;
                    boolean changed = !gui && (yaw != lastYaw || pitch != lastPitch);
                    if (changed && !prevMouse && !Float.isNaN(lastYaw)) {
                        // Rotation with no mouse counts in the frame before it: a vehicle turning
                        // its passenger (boats) or a server-set look. Live, Augur exempts riders;
                        // treat the surrounding two seconds the same way.
                        vehicleUntil = row + 40;
                    }
                    prevMouse = mouse;
                    if (changed) {
                        epRot++;
                    }
                    d.refreshBukkitState(row < vehicleUntil, row < vehicleUntil ? "vehicle" : null, false, 0.1, false,
                            0.6, 3.0, 4.0, 0, false, 20);
                    d.handleFlying(false, 0.0, 0.0, 0.0, changed, yaw, pitch, true, nanos);
                    if (changed || Float.isNaN(lastYaw)) {
                        // Compare with the last rotation actually sent (none while a GUI is open).
                        lastYaw = yaw;
                        lastPitch = pitch;
                    }
                }
            }
            episodes++;
            ticks += epTicks;
            rotations += epRot;
            Double truth = trueSens.get(episode);
            for (double s : sink.sens) {
                sensEvaluations++;
                if (truth != null && Math.abs(s - truth * 200.0) <= 1.0) {
                    sensCorrect++;
                }
            }
            allOnGrid.addAll(sink.onGrid);
            boolean alert = sink.flags.keySet().stream().anyMatch(k -> k.endsWith("(alert)"));
            if (alert) {
                episodesWithAlert++;
            }
            sink.flags.forEach((k, v) -> total.merge(k, v, Integer::sum));
            perEpisode.append(String.format("%-70s ticks=%6d rot=%6d sens=%s flags=%s%n", episode, epTicks, epRot,
                    sink.sens.isEmpty() ? "-" : String.format("%.1f%%", median(sink.sens)), sink.flags));
        }
        Collections.sort(allOnGrid);
        StringBuilder out = new StringBuilder();
        out.append(String.format("episodes=%d ticks=%d (%.1f h) rotation packets=%d%n", episodes, ticks,
                ticks / 20.0 / 3600.0, rotations));
        out.append(String.format("sensitivity evaluations=%d recovered within 1%%=%d (%.1f%%)%n", sensEvaluations,
                sensCorrect, sensEvaluations == 0 ? 0.0 : 100.0 * sensCorrect / sensEvaluations));
        if (!allOnGrid.isEmpty()) {
            out.append(String.format("on-grid fraction: min=%.3f p1=%.3f p5=%.3f median=%.3f%n", allOnGrid.get(0),
                    pct(allOnGrid, 0.01), pct(allOnGrid, 0.05), pct(allOnGrid, 0.5)));
        }
        out.append(String.format("episodes with any alert: %d of %d%n", episodesWithAlert, episodes));
        out.append("violations (all ticks judged as combat): ").append(total).append('\n');
        out.append(perEpisode);
        Path report = Paths.get("build", "reports", "human-replay.txt");
        Files.createDirectories(report.getParent());
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(report, StandardCharsets.UTF_8))) {
            w.print(out);
        }
        System.out.println(out.substring(0, Math.min(out.length(), 4000)));
    }

    private static double median(List<Double> v) {
        List<Double> s = new ArrayList<>(v);
        Collections.sort(s);
        return s.get(s.size() / 2);
    }

    private static double pct(List<Double> sorted, double q) {
        return sorted.get(Math.min(sorted.size() - 1, (int) Math.floor(q * sorted.size())));
    }

    /** Minimal reader for [{"episode": "...", "sensitivity": 0.5, ...}, ...]. */
    private static Map<String, Double> readManifest(Path p) throws IOException {
        Map<String, Double> out = new TreeMap<>();
        if (!Files.exists(p)) {
            return out;
        }
        String s = Files.readString(p, StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("\"episode\":\\s*\"([^\"]+)\",\\s*\"sensitivity\":\\s*([0-9.]+)").matcher(s);
        while (m.find()) {
            out.put(m.group(1), Double.parseDouble(m.group(2)));
        }
        return out;
    }
}
