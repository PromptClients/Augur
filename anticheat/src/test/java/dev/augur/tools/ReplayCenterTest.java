package dev.augur.tools;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.augur.alert.AlertSink;
import dev.augur.check.Check;
import dev.augur.config.AugurConfig;
import dev.augur.config.CheckConfig;
import dev.augur.data.PlayerData;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Real players' aim against real targets: Replay Center replays converted by
 * {@code test-harness/human-data/mcpr_to_augrec.py}, run through the current build with Aim/Reaction
 * switched on, collecting the statistics Aim/Smooth and Aim/Reaction judge.
 *
 * <p>Replays carry rotations on ReplayMod's 1.40625-degree byte grid (and 1.8 positions on a
 * 1/32-block grid), so checks that test the rotation grid itself are left out of the report. To
 * measure what that grid does to the aim checks, set {@code -Daugur.replayQuantize=true} and point
 * the test at full-precision harness recordings: they are then cut to the same grids before the
 * checks see them.</p>
 *
 * <p>Skipped unless {@code -Daugur.replayCenter=<dir>} is set. Writes
 * {@code build/reports/replay-center.txt}.</p>
 */
class ReplayCenterTest {
    /** Checks that judge the rotation grid, exact view rays or click timing at full precision. */
    private static final Set<String> GRID_CHECKS = Set.of("Aim/Sensitivity", "Aim/Linear", "Aim/Snap",
            "BadPackets/DuplicateRotation", "TriggerBot/Latency", "Reach/A", "Hitbox/Aim", "WallHit/Blocks",
            "Backtrack/Stale", "AutoClicker/Distribution", "NoSwing/Attack", "UseRotation/Mismatch",
            "UseRotation/Snap", "KeepSprint/Slowdown", "Velocity/Horizontal", "Velocity/JumpReset",
            "Timer/Clock", "Timer/Balance", "PacketOrder/Post", "SprintReset/Order", "Disabler/Transaction",
            "BadPackets/Transaction", "MultiAura/Targets", "Probe/Aim", "BadPackets/Position",
            // Journals carry one synthetic ping per recorded own movement, stamped with ReplayMod's
            // recording time (ReplayMod 1.0.x records the player only when it moves: 18.5-19.9 records
            // per second with gaps of seconds), so tick-rate checks have nothing real to measure.
            "Timer/Drift");
    private static final Pattern NUM = Pattern.compile("\"([A-Za-z0-9]+)\":(-?[0-9.]+(?:E-?\\d+)?|true|false)");

    static final class Stats implements AlertSink {
        final Map<String, Integer> flags = new TreeMap<>();
        final List<Map<String, Double>> smooth = new ArrayList<>();
        final List<Map<String, Double>> reaction = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            flags.merge(check.name() + "/" + check.type() + (alert ? " (alert)" : ""), 1, Integer::sum);
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
            if (detailsJson.contains("\"trace\"")) {
                return;
            }
            Map<String, Double> m = new HashMap<>();
            Matcher x = NUM.matcher(detailsJson);
            while (x.find()) {
                String v = x.group(2);
                m.put(x.group(1), v.equals("true") ? 1.0 : v.equals("false") ? 0.0 : Double.parseDouble(v));
            }
            if (source.equals("Aim/Smooth")) {
                smooth.add(m);
            } else if (source.equals("Aim/Reaction")) {
                reaction.add(m);
            }
        }

        @Override
        public boolean telemetryEnabled() {
            return true;
        }
    }

    static AugurConfig config() {
        Map<String, CheckConfig> checks = new HashMap<>();
        checks.put("aim-reaction", new CheckConfig("aim-reaction", Map.of("enabled", true)));
        if (Boolean.getBoolean("augur.replayExcludeKnockback")) {
            checks.put("aim-smooth", new CheckConfig("aim-smooth", Map.of("exclude-knockback", true)));
        }
        return new AugurConfig(false, false, "augur.alerts", "alerts.jsonl", true, "telemetry.jsonl", checks);
    }

    @Test
    void replayCenter() throws IOException {
        String dir = System.getProperty("augur.replayCenter");
        assumeTrue(dir != null && !dir.isBlank(), "set -Daugur.replayCenter=<dir> to run");
        boolean quantize = Boolean.getBoolean("augur.replayQuantize");
        double rotGrid = quantize ? 360.0 / 256.0 : 0.0;
        double posGrid = quantize ? Double.parseDouble(System.getProperty("augur.replayPositionGrid", "0.03125")) : 0.0;
        List<Path> files;
        try (Stream<Path> s = Files.walk(Paths.get(dir))) {
            files = s.filter(p -> p.toString().endsWith(".augrec.gz")).sorted().toList();
        }
        StringBuilder rows = new StringBuilder();
        Map<String, List<double[]>> perLabel = new TreeMap<>();
        Map<String, Map<String, Integer>> alertsPerLabel = new TreeMap<>();
        for (Path f : files) {
            Stats st = new Stats();
            RecordingReplayTest.Replay r = RecordingReplayTest.replay(f, config(), st, rotGrid, posGrid);
            // Aim/Smooth: the most assist-like evaluation of the session.
            double maxR0 = Double.NaN;
            double tAtMax = Double.NaN;
            double maxEarly = Double.NaN;
            double maxR0Sig = Double.NaN;
            int evals = 0;
            int lag0Verdicts = 0;
            for (Map<String, Double> m : st.smooth) {
                evals++;
                double r0 = m.getOrDefault("r0", Double.NaN);
                double t = m.getOrDefault("t", 0.0);
                if (Double.isNaN(maxR0) || r0 > maxR0) {
                    maxR0 = r0;
                    tAtMax = t;
                }
                if (t >= 3.0 && (Double.isNaN(maxR0Sig) || r0 > maxR0Sig)) {
                    maxR0Sig = r0;
                }
                double early = m.getOrDefault("early", Double.NaN);
                if (Double.isNaN(maxEarly) || early > maxEarly) {
                    maxEarly = early;
                }
                lag0Verdicts += m.getOrDefault("verdict", 0.0) > 0.5 ? 1 : 0;
            }
            double maxReaction = Double.NaN;
            double reactionT = Double.NaN;
            double events = 0;
            for (Map<String, Double> m : st.reaction) {
                double ev = m.getOrDefault("events", 0.0);
                events = Math.max(events, ev);
                if (ev >= 30) {
                    double e = m.getOrDefault("early", Double.NaN);
                    if (Double.isNaN(maxReaction) || e > maxReaction) {
                        maxReaction = e;
                        reactionT = m.getOrDefault("t", Double.NaN);
                    }
                }
            }
            Map<String, Integer> kept = new TreeMap<>();
            st.flags.forEach((k, v) -> {
                String check = k.replace(" (alert)", "");
                // Without the world every tick is unloaded terrain: movement checks have nothing to judge.
                if (!GRID_CHECKS.contains(check) && !check.startsWith("Simulation/") && !check.startsWith("GroundSpoof/")) {
                    kept.put(k, v);
                }
            });
            String label = r.label().isEmpty() ? "(unlabelled)" : r.label();
            perLabel.computeIfAbsent(label, x -> new ArrayList<>()).add(new double[] {
                    r.seconds(), r.attacks(), evals, maxR0, tAtMax, maxR0Sig, maxEarly, lag0Verdicts, maxReaction,
                    reactionT, events});
            kept.forEach((k, v) -> {
                if (k.endsWith("(alert)")) {
                    alertsPerLabel.computeIfAbsent(label, x -> new TreeMap<>()).merge(k, 1, Integer::sum);
                }
            });
            rows.append(String.format(Locale.ROOT,
                    "%-34s %-6s %6.0fs atk=%4d smooth: evals=%3d maxR0=%6.3f (t %5.2f) maxR0(t>=3)=%6.3f "
                            + "maxEarly=%6.3f verdicts=%d | reaction: events=%3.0f maxEarly=%6.3f (t %5.2f) | %s%n",
                    f.getFileName(), label, r.seconds(), r.attacks(), evals, maxR0, tAtMax, maxR0Sig, maxEarly,
                    lag0Verdicts, events, maxReaction, reactionT, kept));
            // The early-response path's margin: the largest R0+R1 among evaluations that meet its other
            // two conditions (R0 >= 0.3, t >= 4), i.e. what min-early-response must stay above.
            double earlyQualified = Double.NaN;
            for (Map<String, Double> m : st.smooth) {
                if (m.getOrDefault("verdict", 0.0) > 0.5) {
                    rows.append("    Aim/Smooth verdict ").append(new TreeMap<>(m)).append('\n');
                }
                if (m.getOrDefault("r0", 0.0) >= 0.3 && m.getOrDefault("tEarly", 0.0) >= 4.0) {
                    double e = m.getOrDefault("early", Double.NaN);
                    if (Double.isNaN(earlyQualified) || e > earlyQualified) {
                        earlyQualified = e;
                    }
                }
            }
            if (!Double.isNaN(earlyQualified)) {
                rows.append(String.format(Locale.ROOT, "    early-path max R0+R1 %.3f%n", earlyQualified));
            }
        }
        StringBuilder head = new StringBuilder();
        head.append(String.format(Locale.ROOT, "replays=%d quantize=%s rotationGrid=%.5f positionGrid=%.5f%n",
                files.size(), quantize, rotGrid, posGrid));
        for (Map.Entry<String, List<double[]>> e : perLabel.entrySet()) {
            List<double[]> v = e.getValue();
            double minutes = v.stream().mapToDouble(a -> a[0]).sum() / 60.0;
            int attacks = (int) v.stream().mapToDouble(a -> a[1]).sum();
            long withEval = v.stream().filter(a -> a[2] > 0).count();
            long withVerdict = v.stream().filter(a -> a[7] > 0).count();
            long withReaction = v.stream().filter(a -> !Double.isNaN(a[8])).count();
            head.append(String.format(Locale.ROOT,
                    "label %-8s replays=%d minutes=%.1f attacks=%d | Aim/Smooth evaluated in %d, verdict in %d; "
                            + "maxR0 %s; maxR0(t>=3) %s; maxEarly %s | Aim/Reaction (>=30 events) in %d: maxEarly %s%n",
                    e.getKey(), v.size(), minutes, attacks, withEval, withVerdict, pct(v, 3), pct(v, 5), pct(v, 6),
                    withReaction, pct(v, 8)));
            head.append("   alerts (replays): ").append(alertsPerLabel.getOrDefault(e.getKey(), Map.of())).append('\n');
        }
        head.append('\n').append(rows);
        Path report = Paths.get("build", "reports", quantize ? "replay-center-quantized.txt" : "replay-center.txt");
        Files.createDirectories(report.getParent());
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(report, StandardCharsets.UTF_8))) {
            w.print(head);
        }
        System.out.println(head.substring(0, Math.min(head.length(), 8000)));
    }

    /** "p50 / p90 / p99 / max" of column {@code col} over the replays where it is defined. */
    private static String pct(List<double[]> v, int col) {
        double[] x = v.stream().mapToDouble(a -> a[col]).filter(d -> !Double.isNaN(d)).sorted().toArray();
        if (x.length == 0) {
            return "-";
        }
        return String.format(Locale.ROOT, "p50 %.3f p90 %.3f p99 %.3f max %.3f (n %d)", q(x, 0.5), q(x, 0.9),
                q(x, 0.99), x[x.length - 1], x.length);
    }

    private static double q(double[] x, double p) {
        return x[Math.min(x.length - 1, (int) Math.floor(p * (x.length - 1) + 0.5))];
    }
}
