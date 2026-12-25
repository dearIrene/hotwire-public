package dev.moon.hotwire.registration;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

final class Marks {
    private static final int SMALLEST = 1 << 4;
    private static final int OF_A_SEARCH = 7;

    private @Nullable Object[] objects;
    private short[] bits;
    private int count;

    Marks(int expected) {
        int size = Integer.highestOneBit(Math.max(expected, SMALLEST)) << 2;
        this.objects = new Object[size];
        this.bits = new short[size];
    }

    static int barren(int steps) {
        return ((1 << Math.max(steps, 1)) - 1) << OF_A_SEARCH;
    }

    boolean add(Object one, int added) {
        int at = this.findPlace(one);
        if (this.objects[at] == null) {
            this.objects[at] = one;
            if (++this.count > this.objects.length >> 1) {
                this.grow();
                at = this.findPlace(one);
            }
        }
        int was = this.bits[at];
        this.bits[at] = (short) (was | added);
        return (was & added) != added;
    }

    boolean has(Object one, int asked) {
        return (this.bits[this.findPlace(one)] & asked) == asked;
    }

    int getCount() {
        return this.count;
    }

    void clear() {
        Arrays.fill(this.objects, null);
        Arrays.fill(this.bits, (short) 0);
        this.count = 0;
    }

    @SuppressWarnings("ReferenceEquality")
    private int findPlace(Object one) {
        int last = this.objects.length - 1;
        int hash = System.identityHashCode(one);
        int at = (hash ^ (hash >>> 15)) & last;
        while (this.objects[at] != null && this.objects[at] != one) {
            at = (at + 1) & last;
        }
        return at;
    }

    private void grow() {
        @Nullable Object[] objects = this.objects;
        short[] bits = this.bits;
        this.objects = new Object[objects.length << 1];
        this.bits = new short[bits.length << 1];
        for (int from = 0; from < objects.length; from++) {
            Object one = objects[from];
            if (one != null) {
                int at = this.findPlace(one);
                this.objects[at] = one;
                this.bits[at] = bits[from];
            }
        }
    }
}
