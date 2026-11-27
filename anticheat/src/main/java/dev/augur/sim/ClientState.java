package dev.augur.sim;

import java.util.function.UnaryOperator;

/**
 * Latency-compensated server state as the client sees it.
 *
 * <p>Every server change (attributes, effects, abilities, game mode) creates a new
 * {@link PhysicsParams} version tagged with the transaction sequence {@code T} of the last ping
 * sent before it. The client may have applied it once ping {@code T} is acknowledged and has
 * definitely applied it once ping {@code T + 1} is. Between the two, both the old and the new
 * version are possible and the prediction engine tries each.</p>
 *
 * <p>It also tracks whether the client's movement_speed attribute holds the sprint modifier.
 * The client adds and removes it in {@code setSprinting}, but every attribute packet replaces the
 * modifier set with the server's (one round trip old). So after a short sprint toggle the client
 * can sprint without the modifier, or walk with it, until its next {@code setSprinting} call.
 * Vanilla behaves this way and the engine must allow it.</p>
 */
public final class ClientState {
    private static final int MAX = 64;

    private PhysicsParams confirmed = PhysicsParams.DEFAULT;
    private PhysicsParams latest = PhysicsParams.DEFAULT;

    private final PhysicsParams[] pending = new PhysicsParams[MAX];
    private final long[] pendingSeq = new long[MAX];
    private final boolean[] pendingSpeed = new boolean[MAX];
    private final boolean[] pendingToggled = new boolean[MAX];
    private int head;
    private int count;

    private long acked;

    // Sprint modifier tracking.
    private boolean clientSprinting;
    private boolean modifier;
    private boolean modifierAmbiguous;
    private long metadataSprintSeq = Long.MIN_VALUE;
    private boolean metadataSprint;

    /** Server-side change passed through the encoder. */
    public void update(UnaryOperator<PhysicsParams> change, long seq, boolean speedAttribute) {
        PhysicsParams next = change.apply(latest);
        if (next == latest && !speedAttribute) {
            return;
        }
        latest = next;
        if (count == MAX) {
            confirmed = pending[head];
            head = (head + 1) % MAX;
            count--;
        }
        int slot = (head + count) % MAX;
        pending[slot] = next;
        pendingSeq[slot] = seq;
        pendingSpeed[slot] = speedAttribute;
        pendingToggled[slot] = false;
        count++;
    }

    /** The client acknowledged ping {@code ackedSeq}. */
    public void acknowledge(long ackedSeq) {
        this.acked = ackedSeq;
        while (count > 0 && pendingSeq[head] + 1 <= ackedSeq) {
            PhysicsParams p = pending[head];
            if (pendingSpeed[head]) {
                if (pendingToggled[head]) {
                    modifierAmbiguous = true;
                } else {
                    modifier = p.serverSprintModifier;
                    modifierAmbiguous = modifier != clientSprinting;
                }
            }
            confirmed = p;
            head = (head + 1) % MAX;
            count--;
        }
    }

    /** START/STOP_SPRINTING from the client (setSprinting adds/removes the modifier). */
    public void onClientSprint(boolean sprinting) {
        clientSprinting = sprinting;
        modifier = sprinting;
        boolean anyPossible = false;
        for (int i = 0; i < count; i++) {
            int slot = (head + i) % MAX;
            if (pendingSeq[slot] <= acked) {
                pendingToggled[slot] = true;
                anyPossible |= pendingSpeed[slot];
            }
        }
        // A STOP right after the server's metadata cleared the sprint flag may not have touched the
        // attribute (the flag was set without setSprinting), so keep both possibilities then.
        boolean metadataRace = !sprinting && metadataSprintSeq != Long.MIN_VALUE && !metadataSprint
                && metadataSprintSeq <= acked + 1;
        modifierAmbiguous = anyPossible || metadataRace;
    }

    /** The server sent the player's own sprint flag in entity metadata. */
    public void onSelfSprintMetadata(boolean sprinting, long seq) {
        metadataSprintSeq = seq;
        metadataSprint = sprinting;
        if (sprinting != clientSprinting) {
            modifierAmbiguous = true;
        }
    }

    public boolean clientSprinting() {
        return clientSprinting;
    }

    /**
     * Writes every params version the client may be using right now into {@code out}.
     *
     * @return number of versions (>= 1)
     */
    public int possibleVersions(PhysicsParams[] out) {
        int n = 0;
        out[n++] = confirmed;
        for (int i = 0; i < count && n < out.length; i++) {
            int slot = (head + i) % MAX;
            if (pendingSeq[slot] <= acked) {
                PhysicsParams p = pending[slot];
                boolean dup = false;
                for (int j = 0; j < n; j++) {
                    if (out[j].samePhysics(p)) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    out[n++] = p;
                }
            }
        }
        return n;
    }

    /** Sprint modifier states the client's attribute may currently have (1 or 2 entries). */
    public int possibleModifiers(boolean[] out) {
        boolean anyPendingSpeed = false;
        boolean pendingValue = false;
        for (int i = 0; i < count; i++) {
            int slot = (head + i) % MAX;
            if (pendingSpeed[slot] && pendingSeq[slot] <= acked) {
                anyPendingSpeed = true;
                pendingValue = pending[slot].serverSprintModifier;
            }
        }
        out[0] = modifier;
        if (modifierAmbiguous || (anyPendingSpeed && pendingValue != modifier)) {
            out[1] = !modifier;
            return 2;
        }
        return 1;
    }

    /** Newest version the server sent (may not be applied yet). */
    public PhysicsParams latest() {
        return latest;
    }

    /** Version the client has definitely applied. */
    public PhysicsParams confirmed() {
        return confirmed;
    }

    public void reset() {
        confirmed = latest;
        count = 0;
        modifier = clientSprinting;
        modifierAmbiguous = false;
    }
}
