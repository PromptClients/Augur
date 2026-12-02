package dev.augur.probe;

import java.util.SplittableRandom;

/** Plausible player names for the probes' fake players (Probe/Decoy, Probe/Ghost). */
final class NameGen {
    private NameGen() {
    }

    private static final String[] A = {"swift", "dark", "silent", "lucky", "frost", "ember", "lazy", "crispy", "neon",
        "salty", "wild", "tiny", "golden", "rusty", "mellow", "hyper", "cozy", "grim", "pixel", "noble", "sour", "blue",
        "red", "jade", "iron", "snowy", "toxic", "zesty", "vivid", "quiet"};
    private static final String[] N = {"otter", "fox", "panda", "wolf", "raven", "toast", "pickle", "falcon", "mango",
        "badger", "comet", "lynx", "noodle", "tiger", "squid", "bean", "ghost", "knight", "wizard", "cactus", "koala",
        "shark", "biscuit", "drake", "moth", "pepper", "turtle", "viper", "waffle", "yeti"};

    /** A plausible player name (3-16 of [A-Za-z0-9_]). */
    static String name(SplittableRandom random) {
        String a = A[random.nextInt(A.length)];
        String n = N[random.nextInt(N.length)];
        StringBuilder sb = new StringBuilder(16);
        switch (random.nextInt(4)) {
            case 0 -> sb.append(cap(a)).append(cap(n));
            case 1 -> sb.append(a).append('_').append(n);
            case 2 -> sb.append(n).append(a.substring(0, Math.min(3, a.length())));
            default -> sb.append(cap(n));
        }
        if (random.nextInt(3) != 0) {
            sb.append(random.nextInt(random.nextBoolean() ? 100 : 10000));
        }
        String s = sb.toString();
        return s.length() > 16 ? s.substring(0, 16) : s;
    }

    private static String cap(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
