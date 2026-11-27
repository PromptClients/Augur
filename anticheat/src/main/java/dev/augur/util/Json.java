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

    public static void appendNumber(StringBuilder sb, double value, int decimals) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            sb.append("null");
        } else {
            sb.append(String.format(Locale.ROOT, "%." + decimals + "f", value));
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
