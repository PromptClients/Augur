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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Replays recorded <em>human</em> left clicks (Minecraft Mouse Dynamics dataset: 40 real players,
 * press times with sub-millisecond resolution) through AutoClicker, as an engaged player would
 * send them: each press becomes a swing in the client tick it falls into (random tick phase), before
 * that tick's movement packet, as vanilla's handleKeybinds orders them.
 *
 * <p>The recorded players click at survival tempo (bursts reach about 7 CPS). To see how the same
 * hands would look at PvP tempo, each player's whole stream is also time-compressed so that their
 * median in-burst interval maps to 10, 12, 14 and 16 CPS. Compression keeps every relative property
 * of the timing (spread relative to the tempo, serial correlation, drift, pause pattern); it assumes
 * that timing variability scales with tempo, which is the usual finding for human interval timing
 * but was not measured here. For comparison, the same pipeline runs the harness's cheat clickers.</p>
 *
 * <p>Skipped unless {@code -Daugur.clickReplay=<dir>} points at one press-time file per player
 * (seconds, one per line; see test-harness/human-data/extract_mmd.py). Writes
 * {@code build/reports/human-clicks.txt} and the tick-interval streams AutoClicker received to
 * {@code build/reports/human-click-intervals.csv}.</p>
 */
class HumanClickReplayTest {

    private static final int TARGET = 99;
    private static final double[] TEMPOS = {0.0, 10.0, 12.0, 14.0, 16.0};
    private static final int PHASES = 4;

    static final class Sink implements AlertSink {
        int flags;
        int alerts;
        int evaluations;
        final List<String> reasons = new ArrayList<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            if (check.name().equals("AutoClicker")) {
                flags++;
                if (alert) {
                    alerts++;
                }
                if (reasons.size() < 3) {
                    reasons.add(detailsJson);
                }
            }
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
            if (source.startsWith("AutoClicker")) {
                evaluations++;
            }
        }

        @Override
        public boolean telemetryEnabled() {
            return true;
        }
    }

    record Result(String label, int streams, int evaluations, int flags, int alerts, int streamsAlerted,
                  List<String> examples) {
    }

    @Test
    void replayRecordedClicks() throws IOException {
        String dir = System.getProperty("augur.clickReplay");
        assumeTrue(dir != null && !dir.isBlank(), "set -Daugur.clickReplay=<dir> to run");
        List<Path> files;
        try (Stream<Path> s = Files.list(Paths.get(dir))) {
            files = s.filter(p -> p.toString().endsWith(".txt")).sorted().toList();
        }
        Map<String, double[]> players = new TreeMap<>();
        for (Path f : files) {
            double[] t = Files.readAllLines(f).stream().filter(l -> !l.isBlank())
                    .mapToDouble(Double::parseDouble).sorted().toArray();
            players.put(f.getFileName().toString().replace(".txt", ""), t);
        }

        Path csv = Paths.get("build", "reports", "human-click-intervals.csv");
        Files.createDirectories(csv.getParent());
        StringBuilder out = new StringBuilder();
        try (PrintWriter iv = new PrintWriter(Files.newBufferedWriter(csv, StandardCharsets.UTF_8))) {
            iv.println("source,tempo,phase,intervals");
            long presses = 0;
            double seconds = 0;
            for (double[] t : players.values()) {
                presses += t.length;
                seconds += t.length == 0 ? 0 : t[t.length - 1];
            }
            out.append(String.format(Locale.ROOT, "players=%d presses=%d (%.1f h of recording)%n", players.size(),
                    presses, seconds / 3600.0));
            for (double tempo : TEMPOS) {
                List<double[]> streams = new ArrayList<>();
                List<String> names = new ArrayList<>();
                for (Map.Entry<String, double[]> e : players.entrySet()) {
                    double[] t = e.getValue();
                    double median = medianBurstInterval(t);
                    if (tempo > 0.0 && Double.isNaN(median)) {
                        continue; // no clicking bursts to scale
                    }
                    double scale = tempo == 0.0 ? 1.0 : (1.0 / tempo) / median;
                    double[] s = new double[t.length];
                    for (int i = 0; i < t.length; i++) {
                        s[i] = t[i] * scale;
                    }
                    streams.add(s);
                    names.add(e.getKey());
                }
                out.append(format(run(tempo == 0.0 ? "humans, recorded tempo" : String.format(Locale.ROOT,
                        "humans compressed to %.0f CPS", tempo), streams, names, tempo, iv)));
            }
            Random rng = new Random(5);
            out.append(format(run("uniform autoclicker 11-14 CPS", synthetic(rng, "uniform", 40), null, -1, iv)));
            out.append(format(run("log-normal clicker 11-14 CPS", synthetic(rng, "lognormal", 40), null, -2, iv)));
        }
        Path report = Paths.get("build", "reports", "human-clicks.txt");
        Files.writeString(report, out, StandardCharsets.UTF_8);
        System.out.println(out);
    }

    private static String format(Result r) {
        return String.format(Locale.ROOT, "%-34s streams=%3d evaluations=%5d flags=%4d alerts=%3d streams alerted=%3d %s%n",
                r.label, r.streams, r.evaluations, r.flags, r.alerts, r.streamsAlerted,
                r.examples.isEmpty() ? "" : r.examples.get(0));
    }

    private Result run(String label, List<double[]> streams, List<String> names, double tempo, PrintWriter iv) {
        int evaluations = 0;
        int flags = 0;
        int alerts = 0;
        int alerted = 0;
        List<String> examples = new ArrayList<>();
        Random phaseRng = new Random(17);
        for (int s = 0; s < streams.size(); s++) {
            for (int p = 0; p < PHASES; p++) {
                Sink sink = new Sink();
                double phase = phaseRng.nextDouble() * 0.05;
                List<Integer> ticks = replay(streams.get(s), phase, sink);
                evaluations += sink.evaluations;
                flags += sink.flags;
                alerts += sink.alerts;
                if (sink.alerts > 0) {
                    alerted++;
                }
                if (!sink.reasons.isEmpty() && examples.size() < 3) {
                    examples.add((names == null ? "synthetic" : names.get(s)) + " " + sink.reasons.get(0));
                }
                StringBuilder line = new StringBuilder();
                for (int i = 1; i < ticks.size(); i++) {
                    if (i > 1) {
                        line.append(' ');
                    }
                    line.append(ticks.get(i) - ticks.get(i - 1));
                }
                iv.println((names == null ? label.replace(',', ' ') : names.get(s)) + "," + tempo + "," + p + "," + line);
            }
        }
        return new Result(label, streams.size() * PHASES, evaluations, flags, alerts, alerted, examples);
    }

    /** Feeds one click stream; returns the client tick of every click. */
    private static List<Integer> replay(double[] times, double phase, Sink sink) {
        PlayerData d = new PlayerData(UUID.randomUUID(), "human", null, AugurConfig.defaults(), sink);
        d.setTestEntityId(1);
        long[] nanos = {1_000_000_000L};
        int[] ping = {0};
        d.entities.spawnPlayer(TARGET, 0.0, 64.0, 2.5);
        for (int i = 0; i < 3; i++) {
            tick(d, nanos, ping);
        }
        d.handleAttack(TARGET, nanos[0]); // the engaged combat target: in range, straight ahead
        tick(d, nanos, ping);
        List<Integer> clickTicks = new ArrayList<>();
        int idx = 0;
        int end = times.length == 0 ? 0 : (int) Math.ceil((times[times.length - 1] + phase) / 0.05) + 2;
        for (int tk = 0; tk < end; tk++) {
            double tickEnd = (tk + 1) * 0.05 - phase;
            while (idx < times.length && times[idx] < tickEnd) {
                d.handleSwing(nanos[0] + 1_000_000L);
                clickTicks.add(tk);
                idx++;
            }
            tick(d, nanos, ping);
        }
        return clickTicks;
    }

    private static void tick(PlayerData d, long[] nanos, int[] ping) {
        int id = TransactionTracker.TAG | (++ping[0]);
        d.onTransactionSent(id, nanos[0]);
        d.handlePong(id, nanos[0] + 1);
        nanos[0] += 50_000_000L;
        d.refreshBukkitState(false, null, false, 0.1, false, 0.6, 3.0, 4.0, 0, false, 20);
        d.handleFlying(true, 0.0, 64.0, 0.0, true, 0.0F, 0.0F, true, nanos[0]);
    }

    /** Median interval inside clicking bursts (consecutive presses under 250 ms apart). */
    static double medianBurstInterval(double[] t) {
        double[] iv = new double[t.length];
        int n = 0;
        for (int i = 1; i < t.length; i++) {
            double d = t[i] - t[i - 1];
            if (d < 0.25) {
                iv[n++] = d;
            }
        }
        if (n < 30) {
            return Double.NaN;
        }
        double[] s = Arrays.copyOf(iv, n);
        Arrays.sort(s);
        return s[n / 2];
    }

    /** Cheat clickers as the harness bots run them, in combos of 2-8 s separated by 1-3 s pauses. */
    private static List<double[]> synthetic(Random rng, String kind, int streams) {
        List<double[]> out = new ArrayList<>();
        for (int s = 0; s < streams; s++) {
            List<Double> t = new ArrayList<>();
            double now = 0.0;
            while (now < 600.0) {
                double comboEnd = now + 2.0 + rng.nextDouble() * 6.0;
                double cps = 11.0 + rng.nextDouble() * 3.0;
                while (now < comboEnd) {
                    t.add(now);
                    if (kind.equals("uniform")) {
                        now += 1.0 / (11.0 + rng.nextDouble() * 3.0);
                    } else {
                        double sigma = 0.45;
                        double mu = Math.log(1.0 / cps) - sigma * sigma / 2.0;
                        now += Math.exp(mu + sigma * rng.nextGaussian());
                    }
                }
                now += 1.0 + rng.nextDouble() * 2.0;
            }
            out.add(t.stream().mapToDouble(Double::doubleValue).toArray());
        }
        return out;
    }
}
