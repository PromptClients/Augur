package dev.augur.data.ring;

/** Fixed-capacity ring of primitive longs. Index 0 is the newest element. */
public final class LongRing {
    private final long[] data;
    private int head;
    private int size;

    public LongRing(int capacity) {
        this.data = new long[capacity];
    }

    public void push(long value) {
        data[head] = value;
        head = (head + 1) % data.length;
        if (size < data.length) {
            size++;
        }
    }

    /** @param age 0 = newest, size()-1 = oldest */
    public long get(int age) {
        if (age < 0 || age >= size) {
            throw new IndexOutOfBoundsException("age " + age + " size " + size);
        }
        return data[(head - 1 - age + data.length) % data.length];
    }

    public int size() {
        return size;
    }

    public int capacity() {
        return data.length;
    }

    public void clear() {
        head = 0;
        size = 0;
    }

    /** Median of the stored values, using {@code scratch} (length >= capacity) for sorting. */
    public long median(long[] scratch) {
        if (size == 0) {
            return 0L;
        }
        for (int i = 0; i < size; i++) {
            scratch[i] = get(i);
        }
        java.util.Arrays.sort(scratch, 0, size);
        return scratch[size / 2];
    }
}
