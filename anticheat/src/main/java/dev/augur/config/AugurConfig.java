package dev.augur.config;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

/** Snapshot of config.yml. Rebuilt on reload; never mutated. */
public final class AugurConfig {
    public final boolean consoleAlerts;
    public final boolean staffAlerts;
    public final String alertPermission;
    public final String alertFile;
    public final boolean telemetry;
    public final String telemetryFile;
    public final boolean punishEnabled;
    public boolean ignoreBedrock = true;
    public final String punishCommand;
    private final Map<String, CheckConfig> checks;

    public AugurConfig(boolean consoleAlerts, boolean staffAlerts, String alertPermission, String alertFile,
                       boolean telemetry, String telemetryFile, Map<String, CheckConfig> checks) {
        this(consoleAlerts, staffAlerts, alertPermission, alertFile, telemetry, telemetryFile, false, "", checks);
    }

    public AugurConfig(boolean consoleAlerts, boolean staffAlerts, String alertPermission, String alertFile,
                       boolean telemetry, String telemetryFile, boolean punishEnabled, String punishCommand,
                       Map<String, CheckConfig> checks) {
        this.consoleAlerts = consoleAlerts;
        this.staffAlerts = staffAlerts;
        this.alertPermission = alertPermission;
        this.alertFile = alertFile;
        this.telemetry = telemetry;
        this.telemetryFile = telemetryFile;
        this.punishEnabled = punishEnabled;
        this.punishCommand = punishCommand;
        this.checks = Map.copyOf(checks);
    }

    /** Defaults only; used by unit tests. */
    public static AugurConfig defaults() {
        return new AugurConfig(false, false, "augur.alerts", "alerts.jsonl", false, "telemetry.jsonl", Map.of());
    }

    public static AugurConfig load(FileConfiguration cfg) {
        Map<String, CheckConfig> checks = new HashMap<>();
        ConfigurationSection section = cfg.getConfigurationSection("checks");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                ConfigurationSection c = section.getConfigurationSection(key);
                if (c == null) {
                    continue;
                }
                Map<String, Object> values = new HashMap<>();
                for (String k : c.getKeys(false)) {
                    values.put(k, c.get(k));
                }
                checks.put(key, new CheckConfig(key, values));
            }
        }
        // Mitigation settings live in their own top-level section; checks read them as "guard".
        ConfigurationSection guard = cfg.getConfigurationSection("guard");
        if (guard != null) {
            Map<String, Object> values = new HashMap<>();
            for (String k : guard.getKeys(false)) {
                values.put(k, guard.get(k));
            }
            checks.put("guard", new CheckConfig("guard", values));
        }
        return new AugurConfig(
                cfg.getBoolean("alerts.console", true),
                cfg.getBoolean("alerts.staff", true),
                cfg.getString("alerts.permission", "augur.alerts"),
                cfg.getString("alerts.file", "alerts.jsonl"),
                cfg.getBoolean("telemetry.enabled", false),
                cfg.getString("telemetry.file", "telemetry.jsonl"),
                cfg.getBoolean("punishments.enabled", false),
                cfg.getString("punishments.command", "kick %player% [Augur] Unfair advantage (%check%)"),
                checks).withIgnoreBedrock(cfg.getBoolean("ignore-bedrock", true));
    }

    private AugurConfig withIgnoreBedrock(boolean ignore) {
        this.ignoreBedrock = ignore;
        return this;
    }

    public CheckConfig check(String key) {
        CheckConfig c = checks.get(key);
        return c != null ? c : CheckConfig.defaults(key);
    }
}
