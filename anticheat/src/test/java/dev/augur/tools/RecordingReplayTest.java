package dev.augur.tools;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.augur.alert.AlertSink;
import dev.augur.check.Check;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerData;
import dev.augur.data.TrackedEntity;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

/**
 * Re-runs gameplay recordings ({@code dev.augur.record.Recorder}, {@code *.augrec.gz}) through the
 * current build's checks: every movement packet, click, attack, ping answer, sprint and sneak
 * change, the other players' positions as they were sent to the client, knockback and teleports,
 * at their recorded times. The world is not recorded, so movement prediction treats every tick as
 * unloaded terrain; aim, click, reach, timing and packet checks see what they saw live.
 *
 * <p>Skipped unless {@code -Daugur.recordingReplay=<dir>} points at a folder of recordings (searched
 * recursively). Writes {@code build/reports/recording-replay.txt}: per recording its label, length,
 * attacks and violations, and totals per label.</p>
 */
class RecordingReplayTest {
    private static final Pattern SELF = Pattern.compile("\"selfId\":(-?\\d+)");
    private static final Pattern LABEL = Pattern.compile("\"label\":\"([^\"]*)\"");
    private static final Pattern PLAYER = Pattern.compile("\"player\":\"([^\"]*)\"");

    static final class Sink implements AlertSink {
        final Map<String, Integer> flags = new TreeMap<>();

        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
            flags.merge(check.name() + "/" + check.type() + (alert ? " (alert)" : ""), 1, Integer::sum);
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
        }

        @Override
        public boolean telemetryEnabled() {
            return false;
        }
    }

    /** Result of one replayed recording. */
    record Replay(String player, String label, double seconds, int moves, int attacks, Map<String, Integer> flags) {
    }

    @Test
    void replayRecordings() throws IOException {
        String dir = System.getProperty("augur.recordingReplay");
        assumeTrue(dir != null && !dir.isBlank(), "set -Daugur.recordingReplay=<dir> to run");
        List<Path> files;
        try (Stream<Path> s = Files.walk(Paths.get(dir))) {
            files = s.filter(p -> p.toString().endsWith(".augrec.gz")).sorted().toList();
        }
        StringBuilder out = new StringBuilder();
        Map<String, Map<String, Integer>> byLabel = new TreeMap<>();
        Map<String, double[]> labelTime = new TreeMap<>();
        for (Path f : files) {
            Replay r = replay(f);
            String label = r.label.isEmpty() ? "(unlabelled)" : r.label;
            r.flags.forEach((k, v) -> byLabel.computeIfAbsent(label, x -> new TreeMap<>()).merge(k, v, Integer::sum));
            double[] t = labelTime.computeIfAbsent(label, x -> new double[3]);
            t[0] += r.seconds;
            t[1]++;
            t[2] += r.flags.keySet().stream().anyMatch(k -> k.endsWith("(alert)")) ? 1 : 0;
            out.append(String.format(Locale.ROOT, "%-60s player=%s label=%s %.0f s moves=%d attacks=%d %s%n",
                    f.getFileName(), r.player, label, r.seconds, r.moves, r.attacks, r.flags));
        }
        StringBuilder head = new StringBuilder();
        head.append(String.format(Locale.ROOT, "recordings=%d%n", files.size()));
        byLabel.keySet().forEach(l -> labelTime.computeIfAbsent(l, x -> new double[3]));
        for (Map.Entry<String, double[]> e : labelTime.entrySet()) {
            double[] t = e.getValue();
            head.append(String.format(Locale.ROOT, "label %-20s recordings=%3.0f minutes=%6.1f with an alert=%3.0f  %s%n",
                    e.getKey(), t[1], t[0] / 60.0, t[2], byLabel.getOrDefault(e.getKey(), Map.of())));
        }
        head.append('\n').append(out);
        Path report = Paths.get("build", "reports", "recording-replay.txt");
        Files.createDirectories(report.getParent());
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(report, StandardCharsets.UTF_8))) {
            w.print(head);
        }
        System.out.println(head.substring(0, Math.min(head.length(), 6000)));
    }

    /** Replays one recording into a fresh PlayerData with the default configuration. */
    static Replay replay(Path f) throws IOException {
        Sink sink = new Sink();
        PlayerData d = new PlayerData(UUID.randomUUID(), "recorded", null, AugurConfig.defaults(), sink);
        String player = "?";
        String label = "";
        int moves = 0;
        int attacks = 0;
        double lastT = 0.0;
        float yaw = 0.0F;
        float pitch = 0.0F;
        final long base = 1_000_000_000L;
        // A recording starts mid-session: answers to pings and teleports sent before its first
        // line cannot be replayed (the requests are not in it), so they are skipped.
        java.util.Set<Integer> sentPings = new java.util.HashSet<>();
        int teleports = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(f)),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("#")) {
                    Matcher m = SELF.matcher(line);
                    if (m.find()) {
                        d.setTestEntityId(Integer.parseInt(m.group(1)));
                    }
                    Matcher l = LABEL.matcher(line);
                    if (l.find()) {
                        label = l.group(1);
                    }
                    Matcher p = PLAYER.matcher(line);
                    if (p.find()) {
                        player = p.group(1);
                    }
                    continue;
                }
                String[] c = line.split(",");
                if (c.length < 2) {
                    continue;
                }
                double t = Double.parseDouble(c[1]);
                lastT = Math.max(lastT, t);
                long nanos = base + Math.round(t * 1.0E6);
                switch (c[0]) {
                    case "F" -> {
                        boolean pos = c[2].equals("1");
                        boolean rot = c[6].equals("1");
                        if (rot) {
                            yaw = Float.parseFloat(c[7]);
                            pitch = Float.parseFloat(c[8]);
                        }
                        d.handleFlying(pos, pos ? Double.parseDouble(c[3]) : 0.0, pos ? Double.parseDouble(c[4]) : 0.0,
                                pos ? Double.parseDouble(c[5]) : 0.0, rot, rot ? yaw : 0.0F, rot ? pitch : 0.0F,
                                c[9].equals("1"), nanos);
                        moves++;
                    }
                    case "S" -> d.handleSwing(nanos);
                    case "A" -> {
                        d.handleAttack(Integer.parseInt(c[2]), nanos);
                        attacks++;
                    }
                    case "I" -> d.handleInteract(Integer.parseInt(c[2]));
                    case "E" -> {
                        switch (Integer.parseInt(c[2])) {
                            case 1 -> d.handleSprint(true);
                            case 2 -> d.handleSprint(false);
                            case 3 -> d.handleSneak(true);
                            case 4 -> d.handleSneak(false);
                            case 5 -> d.handleStartFallFlying();
                            default -> { }
                        }
                    }
                    case "U" -> d.handleUseItem(c[2].equals("1"), 0, yaw, pitch);
                    case "H" -> d.handleHeldSlot(Integer.parseInt(c[2]));
                    case "C" -> {
                        if (teleports > 0) {
                            teleports--;
                            d.handleTeleportConfirm();
                        }
                    }
                    case "T" -> {
                        sentPings.add(Integer.parseInt(c[2]));
                        d.onTransactionSent(Integer.parseInt(c[2]), nanos);
                    }
                    case "P" -> {
                        if (sentPings.remove(Integer.parseInt(c[2]))) {
                            d.handlePong(Integer.parseInt(c[2]), nanos);
                        }
                    }
                    case "N" -> {
                        int id = Integer.parseInt(c[2]);
                        d.onEntitySpawn(id);
                        TrackedEntity e = d.entities.spawnPlayer(id, Double.parseDouble(c[3]), Double.parseDouble(c[4]),
                                Double.parseDouble(c[5]));
                        e.spawnSeq = d.transactions.sentSeq();
                    }
                    case "M" -> {
                        TrackedEntity e = d.entities.get(Integer.parseInt(c[2]));
                        if (e != null) {
                            e.relativeMove(Double.parseDouble(c[3]), Double.parseDouble(c[4]), Double.parseDouble(c[5]));
                        }
                    }
                    case "X" -> {
                        TrackedEntity e = d.entities.get(Integer.parseInt(c[2]));
                        if (e != null) {
                            e.setPosition(Double.parseDouble(c[3]), Double.parseDouble(c[4]), Double.parseDouble(c[5]));
                        }
                    }
                    case "D" -> {
                        int id = Integer.parseInt(c[2]);
                        d.entities.remove(id);
                        d.onEntityDestroy(id);
                    }
                    case "V" -> d.onSelfVelocity(Double.parseDouble(c[2]), Double.parseDouble(c[3]), Double.parseDouble(c[4]));
                    case "Q" -> {
                        teleports++;
                        d.onServerTeleport(c[2].equals("1"), c[3].equals("1"), c[4].equals("1"));
                    }
                    case "B" -> d.refreshBukkitState(false, null, false, Double.parseDouble(c[2]), c[3].equals("1"),
                            Double.parseDouble(c[4]), Double.parseDouble(c[5]), Double.parseDouble(c[6]),
                            Integer.parseInt(c[7]), c[8].equals("1"), Integer.parseInt(c[9]), Integer.parseInt(c[10]),
                            c[11].equals("1"), false);
                    default -> { }
                }
            }
        }
        List<String> movement = new ArrayList<>();
        sink.flags.keySet().forEach(k -> {
            // Without the world every tick is unloaded terrain; drop what can only come from that.
            if (k.startsWith("Simulation/") || k.startsWith("GroundSpoof/")) {
                movement.add(k);
            }
        });
        movement.forEach(sink.flags::remove);
        return new Replay(player, label, lastT / 1000.0, moves, attacks, sink.flags);
    }
}
