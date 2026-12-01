package dev.augur.netsink;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

/** One JSON object per line: time, kind, the value, the thread and the non-JDK part of the stack. */
final class Log {
    private static final String PATH = System.getProperty("augur.netsink.log", "netsink.jsonl");
    private static final int MAX_EVENTS = 20000;
    private static int written;
    private static OutputStream out;

    private Log() {
    }

    static synchronized void event(String kind, String key, String value) {
        if (written >= MAX_EVENTS) {
            return;
        }
        try {
            if (out == null) {
                out = new FileOutputStream(PATH, true);
            }
            List<String> frames = StackWalker.getInstance().walk(s -> s
                    .filter(f -> !isPlatform(f.getClassName()))
                    .limit(16)
                    .map(f -> f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber())
                    .collect(Collectors.toList()));
            String line = "{\"t\":" + System.currentTimeMillis() + ",\"kind\":" + q(kind) + "," + q(key) + ":" + q(value)
                    + ",\"thread\":" + q(Thread.currentThread().getName())
                    + ",\"stack\":[" + frames.stream().map(Log::q).collect(Collectors.joining(",")) + "]}\n";
            out.write(line.getBytes(StandardCharsets.UTF_8));
            out.flush();
            written++;
        } catch (IOException | RuntimeException ignored) {
            // Monitoring must never break the game.
        }
    }

    private static boolean isPlatform(String cls) {
        return cls.startsWith("java.") || cls.startsWith("jdk.") || cls.startsWith("sun.") || cls.startsWith("com.sun.")
                || cls.startsWith("dev.augur.netsink.");
    }

    static String q(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length() && i < 2000; i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }
}
