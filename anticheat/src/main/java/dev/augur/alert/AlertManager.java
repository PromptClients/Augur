package dev.augur.alert;

import dev.augur.check.Check;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerData;
import dev.augur.util.Json;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Structured alert output: one JSON object per line in {@code alerts.jsonl} (every violation,
 * with an {@code alert} flag once VL crosses the check's threshold), optional
 * {@code telemetry.jsonl}, console lines and throttled staff chat. Lines are built on the
 * caller's (netty) thread and written by a single background thread.
 */
public final class AlertManager implements AlertSink {
    private static final long STAFF_THROTTLE_NANOS = 1_000_000_000L;

    private final Plugin plugin;
    private final Logger logger;
    private final AugurConfig config;
    private final Path alertPath;
    private final Path telemetryPath;
    private final BlockingQueue<String> alertQueue = new LinkedBlockingQueue<>(100_000);
    private final BlockingQueue<String> telemetryQueue = new LinkedBlockingQueue<>(200_000);
    private final ConcurrentHashMap<String, Long> staffThrottle = new ConcurrentHashMap<>();
    private volatile boolean running;
    private Thread writer;

    public AlertManager(Plugin plugin, AugurConfig config) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.config = config;
        Path dir = plugin.getDataFolder().toPath();
        this.alertPath = dir.resolve(config.alertFile);
        this.telemetryPath = dir.resolve(config.telemetryFile);
    }

    public void start() {
        running = true;
        writer = new Thread(this::writeLoop, "Augur-AlertWriter");
        writer.setDaemon(true);
        writer.start();
    }

    public void stop() {
        running = false;
        if (writer != null) {
            writer.interrupt();
            try {
                writer.join(2000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
        StringBuilder sb = new StringBuilder(320);
        sb.append("{\"time\":").append(System.currentTimeMillis());
        sb.append(",\"event\":\"violation\",\"player\":");
        Json.quote(sb, data.name);
        sb.append(",\"uuid\":\"").append(data.uuid).append('"');
        sb.append(",\"check\":");
        Json.quote(sb, check.name());
        sb.append(",\"type\":");
        Json.quote(sb, check.type());
        sb.append(",\"vl\":");
        Json.appendNumber(sb, vl, 2);
        sb.append(",\"alertVl\":");
        Json.appendNumber(sb, check.alertVl(), 2);
        sb.append(",\"alert\":").append(alert);
        sb.append(",\"ping\":");
        Json.appendNumber(sb, data.transactionPingMillis(), 1);
        sb.append(",\"details\":").append(detailsJson == null ? "{}" : detailsJson);
        sb.append('}');
        alertQueue.offer(sb.toString());

        if (!alert) {
            return;
        }
        String summary = String.format(Locale.ROOT, "%s failed %s (%s) vl=%.1f %s",
                data.name, check.name(), check.type(), vl, detailsJson);
        if (config.consoleAlerts) {
            logger.info("[ALERT] " + summary);
        }
        if (config.staffAlerts) {
            String key = data.uuid + "/" + check.name() + "/" + check.type();
            long now = System.nanoTime();
            Long last = staffThrottle.get(key);
            if (last == null || now - last > STAFF_THROTTLE_NANOS) {
                staffThrottle.put(key, now);
                String msg = String.format(Locale.ROOT, "§8[§cAugur§8] §f%s §7failed §c%s §7(%s) §8vl=§f%.1f",
                        data.name, check.name(), check.type(), vl);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (p.hasPermission(config.alertPermission)) {
                            p.sendMessage(msg);
                        }
                    }
                });
            }
        }
    }

    @Override
    public void guard(PlayerData data, String guard, String detailsJson) {
        StringBuilder sb = new StringBuilder(240);
        sb.append("{\"time\":").append(System.currentTimeMillis());
        sb.append(",\"event\":\"guard\",\"player\":");
        Json.quote(sb, data.name);
        sb.append(",\"uuid\":\"").append(data.uuid).append('"');
        sb.append(",\"guard\":");
        Json.quote(sb, guard);
        sb.append(",\"ping\":");
        Json.appendNumber(sb, data.transactionPingMillis(), 1);
        sb.append(",\"details\":").append(detailsJson == null ? "{}" : detailsJson);
        sb.append('}');
        alertQueue.offer(sb.toString());
        if (config.consoleAlerts) {
            String key = data.uuid + "/guard/" + guard;
            long now = System.nanoTime();
            Long last = staffThrottle.get(key);
            if (last == null || now - last > 10_000_000_000L) {
                staffThrottle.put(key, now);
                logger.info("[GUARD] refused a packet from " + data.name + " (" + guard + ") " + detailsJson);
            }
        }
    }

    @Override
    public void telemetry(PlayerData data, String source, String detailsJson) {
        if (!config.telemetry) {
            return;
        }
        StringBuilder sb = new StringBuilder(320);
        sb.append("{\"time\":").append(System.currentTimeMillis());
        sb.append(",\"event\":\"telemetry\",\"player\":");
        Json.quote(sb, data.name);
        sb.append(",\"source\":");
        Json.quote(sb, source);
        sb.append(",\"ping\":");
        Json.appendNumber(sb, data.transactionPingMillis(), 1);
        sb.append(",\"data\":").append(detailsJson);
        sb.append('}');
        telemetryQueue.offer(sb.toString());
    }

    @Override
    public boolean telemetryEnabled() {
        return config.telemetry;
    }

    private void writeLoop() {
        List<String> batch = new ArrayList<>(512);
        try {
            Files.createDirectories(alertPath.getParent());
            try (BufferedWriter alerts = open(alertPath);
                 BufferedWriter telemetry = config.telemetry ? open(telemetryPath) : null) {
                while (running || !alertQueue.isEmpty() || !telemetryQueue.isEmpty()) {
                    String first = alertQueue.poll(100, TimeUnit.MILLISECONDS);
                    if (first != null) {
                        batch.add(first);
                    }
                    alertQueue.drainTo(batch);
                    if (!batch.isEmpty()) {
                        for (String line : batch) {
                            alerts.write(line);
                            alerts.newLine();
                        }
                        alerts.flush();
                        batch.clear();
                    }
                    if (telemetry != null) {
                        telemetryQueue.drainTo(batch);
                        if (!batch.isEmpty()) {
                            for (String line : batch) {
                                telemetry.write(line);
                                telemetry.newLine();
                            }
                            telemetry.flush();
                            batch.clear();
                        }
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Augur alert writer failed", e);
        }
    }

    private static BufferedWriter open(Path path) throws IOException {
        return Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
    }
}
