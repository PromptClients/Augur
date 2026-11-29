package dev.augur.guard;

import dev.augur.config.CheckConfig;

/**
 * Mitigation (0.9.0): refuses single packets that no vanilla client could have sent, before the
 * server processes them. Checks only score evidence; a guard stops the effect of one packet the
 * moment it is provably impossible, the way a vanilla server already refuses a break below 70%
 * progress or an attack beyond 4 blocks.
 *
 * <ul>
 *   <li><b>entity</b>: an attack or interaction on an entity the client cannot know (never sent,
 *       or spawned after the last ping the client answered): crystal-aura ID prediction gets no
 *       head start.</li>
 *   <li><b>reach</b>: an attack whose closest point on every hitbox the client could have been
 *       rendering is farther than the player's entity reach plus {@code reach-margin} from every
 *       possible eye position. A ray cannot hit closer than the closest point, so this only
 *       refuses hits no view ray could have made.</li>
 *   <li><b>move</b>: an attack in the tick of a movement the prediction engine could not
 *       explain by at least {@code move-offset} (1 block), or the tick after it. Fall-distance
 *       spoofing for mace smashes (Wurst MaceDMG, LiquidBounce MaceKill, Meteor Criticals' mace
 *       option) sends a fake fall of more than 1.5 blocks right before the hit.</li>
 *   <li><b>break</b>: a block finished in fewer mining ticks than its break speed needs (at least
 *       {@code break-faster} faster). The client's prediction is undone by acknowledging the
 *       dig's sequence, so the block reappears where the client mined it.</li>
 *   <li><b>clicks</b>: attacks beyond {@code max-attacks-per-second} in any one-second window
 *       (the fastest recorded human window is 20.8; the cooldown makes more useless for melee).</li>
 * </ul>
 *
 * <p>One instance per player, used on that player's netty thread only.</p>
 */
public final class Guard {
    public static final int ENTITY = 0;
    public static final int REACH = 1;
    public static final int MOVE = 2;
    public static final int BREAK = 3;
    public static final int CLICKS = 4;
    private static final String[] NAMES = {"entity", "reach", "move", "break", "clicks"};

    private final boolean[] enabled = new boolean[NAMES.length];
    private final long[] counts = new long[NAMES.length];
    public final double reachMargin;
    public final double moveOffset;
    public final double breakFaster;
    public final int maxAttacksPerSecond;

    private final long[] attackNanos = new long[64];
    private int attackHead;

    private int verdict = -1;
    private String verdictDetails;

    public Guard(CheckConfig config) {
        boolean on = config.getBoolean("enabled", true);
        for (int i = 0; i < NAMES.length; i++) {
            enabled[i] = on && config.getBoolean(NAMES[i], true);
        }
        this.reachMargin = config.getDouble("reach-margin", 0.3);
        // A fake smash needs more than 1.5 blocks of fake fall; legit players' largest unexplained
        // moves were 0.40 (harness bots, both seeds) and 0.51 blocks (a real client in crystal
        // explosions, 0.9.0), and the check itself treats such single flags as weak evidence.
        this.moveOffset = config.getDouble("move-offset", 1.0);
        this.breakFaster = config.getDouble("break-faster", 0.1);
        this.maxAttacksPerSecond = Math.min(attackNanos.length - 1, Math.max(1, config.getInt("max-attacks-per-second", 30)));
    }

    public static String name(int guard) {
        return guard >= 0 && guard < NAMES.length ? NAMES[guard] : "unknown";
    }

    public boolean enabled(int guard) {
        return enabled[guard];
    }

    /**
     * Asks to refuse the packet being handled. The first request per packet wins; disabled guards
     * are ignored.
     */
    public void request(int guard, String detailsJson) {
        if (verdict < 0 && enabled[guard]) {
            verdict = guard;
            verdictDetails = detailsJson;
        }
    }

    /** Drops a verdict left over from work outside packet handling. */
    public void clear() {
        verdict = -1;
        verdictDetails = null;
    }

    /** The verdict for the packet just handled, or -1; clears it. */
    public int take() {
        int v = verdict;
        verdict = -1;
        if (v >= 0) {
            counts[v]++;
        }
        return v;
    }

    /** Details of the verdict {@link #take()} just returned. */
    public String takenDetails() {
        String d = verdictDetails;
        verdictDetails = null;
        return d;
    }

    /** Records an attack; true if it exceeds the per-second cap. */
    public boolean overClickCap(long nanos) {
        attackNanos[attackHead] = nanos;
        attackHead = (attackHead + 1) % attackNanos.length;
        // The attack maxAttacksPerSecond places back must be older than one second.
        int back = Math.floorMod(attackHead - 1 - maxAttacksPerSecond, attackNanos.length);
        long older = attackNanos[back];
        return older != 0L && nanos - older < 1_000_000_000L;
    }

    public long count(int guard) {
        return counts[guard];
    }

    public long total() {
        long t = 0;
        for (long c : counts) {
            t += c;
        }
        return t;
    }
}
