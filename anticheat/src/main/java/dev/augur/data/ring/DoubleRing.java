package dev.augur.data.ring;

/** Fixed-capacity ring of primitive doubles. Index 0 is the newest element. */
public final class DoubleRing {
    private final double[] data;
    private int head;
    private int size;

    public DoubleRing(int capacity) {
        this.data = new double[capacity];
    }

    public void push(double value) {
        data[head] = value;
        head = (head + 1) % data.length;
        if (size < data.length) {
            size++;
        }
    }

    /** @param age 0 = newest, size()-1 = oldest */
    public double get(int age) {
        if (age < 0 || age >= size) {
            throw new IndexOutOfBoundsException("age " + age + " size " + size);
        }
        return data[(head - 1 - age + data.length) % data.length];
    }

    public double newest() {
        return get(0);
    }

    /** Copies the newest {@code n} values into {@code dst} in chronological order (oldest first). */
    public int copyChronological(double[] dst, int n) {
        int count = Math.min(n, size);
        for (int i = 0; i < count; i++) {
            dst[i] = get(count - 1 - i);
        }
        return count;
    }

    public int size() {
        return size;
    }

    public int capacity() {
        return data.length;
    }

    public boolean isFull() {
        return size == data.length;
    }

    public void clear() {
        head = 0;
        size = 0;
    }
}
