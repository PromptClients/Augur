package dev.augur.record;

import java.util.Locale;

/**
 * One player's recording: the inputs Augur's checks receive (movement packets, clicks, attacks,
 * pings and their answers, sprint and sneak, other players' positions as sent to this client,
 * knockback, teleports), as text lines buffered in memory and written by {@link Recorder}.
 *
 * <p>Every line starts with a type letter and the time in milliseconds since the recording began.
 * Horizontal coordinates are shifted by a random whole-block offset chosen per recording, so a
 * recording does not reveal where on the server it was made (whole blocks keep the client's
 * 1/4096 entity position grid). The offset itself is never written.</p>
 *
 * <pre>
 * F,t,pos,x,y,z,rot,yaw,pitch,ground   movement packet (pos/rot/ground 0 or 1)
 * S,t                                  arm swing
 * A,t,id / I,t,id                      attack / interact with an entity
 * E,t,code                             1 start sprint, 2 stop sprint, 3 start sneak, 4 stop sneak, 5 elytra
 * U,t,main / H,t,slot / C,t            use item, held slot, teleport confirm
 * T,t,id / P,t,id                      ping sent by the server / pong from the client
 * N,t,id,x,y,z / M,t,id,dx,dy,dz       player spawned / relative move (as sent to this client)
 * X,t,id,x,y,z / D,t,id                player absolute position / removed
 * V,t,vx,vy,vz / Q,t,rx,ry,rz          knockback on this player / server teleport (relative axes)
 * B,t,speed,sprint,friction,reach,attackSpeed,knockback,hand,food,useTicks,mainHand
 * </pre>
 *
 * <p>Thread-safe: inbound and outbound packets arrive on the player's netty thread, the periodic
 * state on the main thread.</p>
 */
public final class Journal {
    private final String path;
    private final String header;
    private final long startNanos;
    private final double offX;
    private final double offZ;
    private StringBuilder buffer = new StringBuilder(16384);
    private boolean closed;
    private long written;
    private String lastBukkit = "";

    Journal(String path, String header, long startNanos, double offX, double offZ) {
        this.path = path;
        this.header = header;
        this.startNanos = startNanos;
        this.offX = offX;
        this.offZ = offZ;
    }

    String path() {
        return path;
    }

    String header() {
        return header;
    }

    private String t(long nanos) {
        return String.format(Locale.ROOT, "%.3f", (nanos - startNanos) / 1.0E6);
    }

    private static String d(double v) {
        return Double.toString(v);
    }

    private void line(String s) {
        synchronized (this) {
            if (!closed) {
                buffer.append(s).append('\n');
            }
        }
    }

    /** Takes what is buffered (writer thread). */
    synchronized String drain() {
        String s = buffer.toString();
        written += s.length();
        buffer = new StringBuilder(Math.max(16384, s.length()));
        return s;
    }

    synchronized void close() {
        closed = true;
    }

    synchronized boolean closed() {
        return closed;
    }

    synchronized long written() {
        return written;
    }

    public void flying(boolean pos, double x, double y, double z, boolean rot, float yaw, float pitch, boolean ground,
                       long nanos) {
        line("F," + t(nanos) + "," + (pos ? 1 : 0) + "," + (pos ? d(x + offX) : "0") + "," + (pos ? d(y) : "0") + ","
                + (pos ? d(z + offZ) : "0") + "," + (rot ? 1 : 0) + "," + Float.toString(yaw) + ","
                + Float.toString(pitch) + "," + (ground ? 1 : 0));
    }

    public void swing(long nanos) {
        line("S," + t(nanos));
    }

    public void attack(int id, long nanos) {
        line("A," + t(nanos) + "," + id);
    }

    public void interact(int id, long nanos) {
        line("I," + t(nanos) + "," + id);
    }

    public void action(int code, long nanos) {
        line("E," + t(nanos) + "," + code);
    }

    public void useItem(boolean mainHand, long nanos) {
        line("U," + t(nanos) + "," + (mainHand ? 1 : 0));
    }

    public void heldSlot(int slot, long nanos) {
        line("H," + t(nanos) + "," + slot);
    }

    public void teleportConfirm(long nanos) {
        line("C," + t(nanos));
    }

    public void pingSent(int id, long nanos) {
        line("T," + t(nanos) + "," + id);
    }

    public void pong(int id, long nanos) {
        line("P," + t(nanos) + "," + id);
    }

    public void spawnPlayer(int id, double x, double y, double z, long nanos) {
        line("N," + t(nanos) + "," + id + "," + d(x + offX) + "," + d(y) + "," + d(z + offZ));
    }

    public void relativeMove(int id, double dx, double dy, double dz, long nanos) {
        line("M," + t(nanos) + "," + id + "," + d(dx) + "," + d(dy) + "," + d(dz));
    }

    public void position(int id, double x, double y, double z, long nanos) {
        line("X," + t(nanos) + "," + id + "," + d(x + offX) + "," + d(y) + "," + d(z + offZ));
    }

    public void destroy(int id, long nanos) {
        line("D," + t(nanos) + "," + id);
    }

    public void velocity(double vx, double vy, double vz, long nanos) {
        line("V," + t(nanos) + "," + d(vx) + "," + d(vy) + "," + d(vz));
    }

    public void serverTeleport(boolean rx, boolean ry, boolean rz, long nanos) {
        line("Q," + t(nanos) + "," + (rx ? 1 : 0) + "," + (ry ? 1 : 0) + "," + (rz ? 1 : 0));
    }

    /** The main thread's per-tick player state, written only when it changes. */
    public void bukkit(double speed, boolean sprinting, double friction, double reach, double attackSpeed, int knockback,
                       boolean handRaised, int food, int useTicks, boolean mainHand, long nanos) {
        String s = d(speed) + "," + (sprinting ? 1 : 0) + "," + d(friction) + "," + d(reach) + "," + d(attackSpeed) + ","
                + knockback + "," + (handRaised ? 1 : 0) + "," + food + "," + useTicks + "," + (mainHand ? 1 : 0);
        synchronized (this) {
            if (s.equals(lastBukkit)) {
                return;
            }
            lastBukkit = s;
        }
        line("B," + t(nanos) + "," + s);
    }
}
