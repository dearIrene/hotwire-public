package dev.moon.hotwire.registration;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;

final class WeakIdentityTable<E extends WeakIdentityTable.Entry> {
    abstract static class Entry extends WeakReference<Object> {
        final int hash;

        Entry(Object referent, @Nullable ReferenceQueue<Object> queue) {
            super(referent, queue);
            this.hash = System.identityHashCode(referent);
        }
    }

    private @Nullable Entry[] slots = new Entry[16];
    private int count;

    @SuppressWarnings("unchecked")
    @Nullable E get(Object referent) {
        @Nullable Entry[] at = this.slots;
        int mask = at.length - 1;
        for (int slot = place(System.identityHashCode(referent), mask); ; slot = (slot + 1) & mask) {
            Entry entry = at[slot];
            if (entry == null) {
                return null;
            }
            if (entry.refersTo(referent)) {
                return (E) entry;
            }
        }
    }

    void put(E entry) {
        Object referent = entry.get();
        if (referent == null) {
            return;
        }
        if ((this.count + 1) * 2 > this.slots.length) {
            this.grow();
        }
        @Nullable Entry[] at = this.slots;
        int mask = at.length - 1;
        for (int slot = place(entry.hash, mask); ; slot = (slot + 1) & mask) {
            Entry there = at[slot];
            if (there == null) {
                at[slot] = entry;
                this.count++;
                return;
            }
            if (there.refersTo(referent)) {
                at[slot] = entry;
                return;
            }
        }
    }

    @SuppressWarnings("ReferenceEquality")
    boolean remove(Entry entry) {
        @Nullable Entry[] at = this.slots;
        int mask = at.length - 1;
        for (int slot = place(entry.hash, mask); ; slot = (slot + 1) & mask) {
            Entry there = at[slot];
            if (there == null) {
                return false;
            }
            if (there == entry) {
                this.closeUp(slot);
                return true;
            }
        }
    }

    int size() {
        return this.count;
    }

    @SuppressWarnings("unchecked")
    void forEach(BiConsumer<Object, E> each) {
        for (@Nullable Entry entry : this.slots) {
            Object referent = entry == null ? null : entry.get();
            if (entry != null && referent != null) {
                each.accept(referent, (E) entry);
            }
        }
    }

    private static int place(int hash, int mask) {
        return (hash ^ (hash >>> 16)) & mask;
    }

    private void closeUp(int emptied) {
        @Nullable Entry[] at = this.slots;
        int mask = at.length - 1;
        int gap = emptied;
        at[gap] = null;
        for (int slot = (gap + 1) & mask; ; slot = (slot + 1) & mask) {
            Entry entry = at[slot];
            if (entry == null) {
                break;
            }
            int home = place(entry.hash, mask);
            if (((slot - home) & mask) >= ((slot - gap) & mask)) {
                at[gap] = entry;
                at[slot] = null;
                gap = slot;
            }
        }
        this.count--;
    }

    private void grow() {
        @Nullable Entry[] at = new Entry[this.slots.length * 2];
        int mask = at.length - 1;
        for (@Nullable Entry entry : this.slots) {
            if (entry != null) {
                int slot = place(entry.hash, mask);
                while (at[slot] != null) {
                    slot = (slot + 1) & mask;
                }
                at[slot] = entry;
            }
        }
        this.slots = at;
    }
}
