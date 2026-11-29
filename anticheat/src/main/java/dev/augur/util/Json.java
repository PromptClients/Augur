package dev.augur.util;

import java.util.Locale;

/**
 * Minimal reusable JSON object writer. One instance is owned by a single thread (a check belongs
 * to one player's netty thread), so the internal builder is reused between flags.
 */
public final class Json {
    private final StringBuilder sb = new StringBuilder(256);
    private boolean first = true;

    public Json begin() {
        sb.setLength(0);
        sb.append('{');
        first = true;
        return this;
    }

    private void key(String key) {
        if (!first) {
            sb.append(',');
        }
        first = false;
        sb.append('"').append(key).append("\":");
    }

    public Json put(String key, double value, int decimals) {
        key(key);
        appendNumber(sb, value, decimals);
        return this;
    }

    public Json put(String key, long value) {
        key(key);
        sb.append(value);
        return this;
    }

    public Json put(String key, boolean value) {
        key(key);
        sb.append(value);
        return this;
    }

    public Json put(String key, String value) {
        key(key);
        quote(sb, value);
        return this;
    }

    public String end() {
        sb.append('}');
        return sb.toString();
    }

    private static final long[] POW10 = {1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L, 10_000_000L,
        100_000_000L, 1_000_000_000L};

    /**
     * Fixed-point decimal, like {@code String.format("%.nf")} (half-up), without building and
     * parsing a format string per number: violations and telemetry carry dozens of numbers each.
     */
    public static void appendNumber(StringBuilder sb, double value, int decimals) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            sb.append("null");
            return;
        }
        if (decimals < 0 || decimals >= POW10.length || Math.abs(value) >= 1.0E9) {
            sb.append(String.format(Locale.ROOT, "%." + Math.max(0, decimals) + "f", value));
            return;
        }
        long scale = POW10[decimals];
        long units = (long) Math.floor(Math.abs(value) * scale + 0.5);
        if (value < 0.0 && units != 0L) {
            sb.append('-');
        }
        sb.append(units / scale);
        if (decimals > 0) {
            sb.append('.');
            long frac = units % scale;
            for (long p = scale / 10L; p > 1L && frac < p; p /= 10L) {
                sb.append('0');
            }
            sb.append(frac);
        }
    }

    public static void quote(StringBuilder sb, String value) {
        if (value == null) {
            sb.append("null");
            return;
        }
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
