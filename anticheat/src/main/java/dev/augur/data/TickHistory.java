package dev.augur.data;

/**
 * Struct-of-arrays ring buffer holding the last {@link #CAPACITY} client ticks (one entry per
 * movement packet): position, rotation, rotation deltas, ground state, transaction state and
 * clicks. No objects are created per tick.
 */
public final class TickHistory {
    public static final int CAPACITY = 100;

    public static final int FLAG_GROUND = 1;
    public static final int FLAG_POSITION = 1 << 1;
    public static final int FLAG_ROTATION = 1 << 2;
    public static final int FLAG_TELEPORT = 1 << 3;
    public static final int FLAG_ATTACK = 1 << 4;

    private final long[] tick = new long[CAPACITY];
    private final long[] nanos = new long[CAPACITY];
    private final long[] ackedSeq = new long[CAPACITY];
    private final double[] x = new double[CAPACITY];
    private final double[] y = new double[CAPACITY];
    private final double[] z = new double[CAPACITY];
    private final float[] yaw = new float[CAPACITY];
    private final float[] pitch = new float[CAPACITY];
    private final float[] deltaYaw = new float[CAPACITY];
    private final float[] deltaPitch = new float[CAPACITY];
    private final int[] flags = new int[CAPACITY];
    private final int[] clicks = new int[CAPACITY];
    private int head;
    private int size;

    public void push(long tick, long nanos, long ackedSeq, double x, double y, double z,
                     float yaw, float pitch, float deltaYaw, float deltaPitch, int flags, int clicks) {
        int i = head;
        this.tick[i] = tick;
        this.nanos[i] = nanos;
        this.ackedSeq[i] = ackedSeq;
        this.x[i] = x;
        this.y[i] = y;
        this.z[i] = z;
        this.yaw[i] = yaw;
        this.pitch[i] = pitch;
        this.deltaYaw[i] = deltaYaw;
        this.deltaPitch[i] = deltaPitch;
        this.flags[i] = flags;
        this.clicks[i] = clicks;
        head = (head + 1) % CAPACITY;
        if (size < CAPACITY) {
            size++;
        }
    }

    private int index(int age) {
        if (age < 0 || age >= size) {
            throw new IndexOutOfBoundsException("age " + age + " size " + size);
        }
        return (head - 1 - age + CAPACITY) % CAPACITY;
    }

    public int size() {
        return size;
    }

    public void clear() {
        head = 0;
        size = 0;
    }

    public long tick(int age) {
        return tick[index(age)];
    }

    public long nanos(int age) {
        return nanos[index(age)];
    }

    public long ackedSeq(int age) {
        return ackedSeq[index(age)];
    }

    public double x(int age) {
        return x[index(age)];
    }

    public double y(int age) {
        return y[index(age)];
    }

    public double z(int age) {
        return z[index(age)];
    }

    public float yaw(int age) {
        return yaw[index(age)];
    }

    public float pitch(int age) {
        return pitch[index(age)];
    }

    public float deltaYaw(int age) {
        return deltaYaw[index(age)];
    }

    public float deltaPitch(int age) {
        return deltaPitch[index(age)];
    }

    public int flags(int age) {
        return flags[index(age)];
    }

    public int clicks(int age) {
        return clicks[index(age)];
    }

    public boolean hasFlag(int age, int flag) {
        return (flags[index(age)] & flag) != 0;
    }
}
