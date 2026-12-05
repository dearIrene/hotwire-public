package dev.moon.hotwire.redefine;

import org.jspecify.annotations.Nullable;

final class NameMods {
    private long[] hashes = new long[1 << 12];
    private @Nullable String[] mods = new String[1 << 12];
    private int count;

    void put(String name, String mod) {
        this.putHash(hash(name), mod);
    }

    @Nullable String get(String name) {
        return this.getHash(hash(name));
    }

    boolean contains(String name) {
        return this.getHash(hash(name)) != null;
    }

    void remove(String name) {
        this.removeHash(hash(name));
    }

    synchronized int count(String mod) {
        int count = 0;
        for (String of : this.mods) {
            if (mod.equals(of)) {
                count++;
            }
        }
        return count;
    }

    private synchronized void putHash(long hash, String mod) {
        if ((this.count + 1) * 2 > this.hashes.length) {
            this.grow();
        }
        int at = this.find(hash);
        if (this.hashes[at] == 0) {
            this.hashes[at] = hash;
            this.count++;
        }
        this.mods[at] = mod;
    }

    private synchronized @Nullable String getHash(long hash) {
        return this.mods[this.find(hash)];
    }

    private synchronized void removeHash(long hash) {
        int gap = this.find(hash);
        if (this.hashes[gap] == 0) {
            return;
        }
        int mask = this.hashes.length - 1;
        for (int next = (gap + 1) & mask; this.hashes[next] != 0; next = (next + 1) & mask) {
            int home = findHome(this.hashes[next]) & mask;
            if (((next - home) & mask) >= ((next - gap) & mask)) {
                this.hashes[gap] = this.hashes[next];
                this.mods[gap] = this.mods[next];
                gap = next;
            }
        }
        this.hashes[gap] = 0;
        this.mods[gap] = null;
        this.count--;
    }

    private int find(long hash) {
        int mask = this.hashes.length - 1;
        int at = findHome(hash) & mask;
        while (this.hashes[at] != 0 && this.hashes[at] != hash) {
            at = (at + 1) & mask;
        }
        return at;
    }

    private void grow() {
        long[] wasHashes = this.hashes;
        @Nullable String[] wasMods = this.mods;
        this.hashes = new long[wasHashes.length * 2];
        this.mods = new String[wasHashes.length * 2];
        for (int at = 0; at < wasHashes.length; at++) {
            if (wasHashes[at] != 0) {
                int to = this.find(wasHashes[at]);
                this.hashes[to] = wasHashes[at];
                this.mods[to] = wasMods[at];
            }
        }
    }

    private static int findHome(long hash) {
        return (int) (hash ^ (hash >>> 32));
    }

    private static long hash(String name) {
        long hash = 0xcbf29ce484222325L;
        for (int at = 0; at < name.length(); at++) {
            hash = (hash ^ name.charAt(at)) * 0x100000001b3L;
        }
        return hash == 0 ? 1 : hash;
    }
}
