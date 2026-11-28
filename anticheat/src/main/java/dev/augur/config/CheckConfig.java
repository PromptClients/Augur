package dev.augur.config;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Immutable settings for one check. Values are copied out of Bukkit's configuration on the main
 * thread so netty threads can read them without synchronisation.
 */
public final class CheckConfig {
    private final String name;
    private final Map<String, Object> values;

    public CheckConfig(String name, Map<String, Object> values) {
        this.name = name;
        this.values = Collections.unmodifiableMap(new HashMap<>(values));
    }

    public static CheckConfig defaults(String name) {
        return new CheckConfig(name, Map.of());
    }

    public String name() {
        return name;
    }

    public boolean enabled() {
        return getBoolean("enabled", true);
    }

    /** VL at which a violation becomes an alert. */
    public double alertVl(double def) {
        return getDouble("alert-vl", def);
    }

    /** Linear VL decay per second since the last flag. */
    public double decayPerSecond(double def) {
        return getDouble("decay-per-second", def);
    }

    public double getDouble(String key, double def) {
        Object v = values.get(key);
        return v instanceof Number n ? n.doubleValue() : def;
    }

    public int getInt(String key, int def) {
        Object v = values.get(key);
        return v instanceof Number n ? n.intValue() : def;
    }

    public String getString(String key, String def) {
        Object v = values.get(key);
        return v != null ? String.valueOf(v) : def;
    }

    public boolean getBoolean(String key, boolean def) {
        Object v = values.get(key);
        return v instanceof Boolean b ? b : def;
    }
}
