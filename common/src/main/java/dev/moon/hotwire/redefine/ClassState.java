package dev.moon.hotwire.redefine;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;

final class ClassState {
    private static final Map<String, ClassState> ALL = new ConcurrentHashMap<>();

    volatile @Nullable Set<String> guarded;

    private @Nullable Set<String> staged;

    volatile @Nullable Set<String> present;
    private @Nullable Set<String> stagedPresent;

    private volatile @Nullable Set<String> directMods;

    volatile @Nullable Set<String> putIn;

    volatile @Nullable Set<String> behaving;

    private volatile @Nullable Set<String> unflippable;
    private volatile @Nullable Map<String, String> unflippableWhy;

    private volatile @Nullable Set<String> savesRun;
    private volatile @Nullable Map<String, String> savesLost;

    volatile @Nullable Set<String> unsited;
    volatile @Nullable Set<String> sited;

    volatile @Nullable Set<String> examined;

    volatile boolean rebuilt;

    private static final ClassState UNMIXED = new ClassState();

    private static final Hashes UNMIXED_NAMES = new Hashes();

    static {
        UNMIXED.present = Set.of();
    }

    private ClassState() {
    }

    static ClassState of(String internalName) {
        ClassState found = ALL.get(internalName);
        if (found != null) {
            return found;
        }
        synchronized (UNMIXED_NAMES) {
            found = ALL.get(internalName);
            if (found != null) {
                return found;
            }
            ClassState made = new ClassState();
            made.present = UNMIXED_NAMES.remove(hash(internalName)) ? Set.of() : null;

            ALL.put(internalName.intern(), made);
            return made;
        }
    }

    static boolean markUnmixed(String internalName) {
        if (ALL.containsKey(internalName)) {
            return false;
        }
        synchronized (UNMIXED_NAMES) {
            if (ALL.containsKey(internalName)) {
                return false;
            }
            UNMIXED_NAMES.add(hash(internalName));
            return true;
        }
    }

    static void forgetUnmixed(String internalName) {
        synchronized (UNMIXED_NAMES) {
            UNMIXED_NAMES.remove(hash(internalName));
        }
    }

    static @Nullable ClassState find(String internalName) {
        ClassState found = ALL.get(internalName);
        if (found != null) {
            return found;
        }
        long hash = hash(internalName);
        synchronized (UNMIXED_NAMES) {
            found = ALL.get(internalName);
            return found != null ? found : UNMIXED_NAMES.contains(hash) ? UNMIXED : null;
        }
    }

    private static long hash(String internalName) {
        long hash = 0xcbf29ce484222325L;
        for (int at = 0; at < internalName.length(); at++) {
            hash = (hash ^ internalName.charAt(at)) * 0x100000001b3L;
        }
        return hash == 0 ? 1 : hash;
    }

    static final class Hashes {
        private long[] table = new long[1 << 12];
        private int count;

        boolean contains(long hash) {
            int mask = this.table.length - 1;
            for (int at = spread(hash) & mask; this.table[at] != 0; at = (at + 1) & mask) {
                if (this.table[at] == hash) {
                    return true;
                }
            }
            return false;
        }

        void add(long hash) {
            if ((this.count + 1) * 2 > this.table.length) {
                long[] was = this.table;
                this.table = new long[was.length * 2];
                this.count = 0;
                for (long held : was) {
                    if (held != 0) {
                        this.add(held);
                    }
                }
            }
            int mask = this.table.length - 1;
            int at = spread(hash) & mask;
            while (this.table[at] != 0) {
                if (this.table[at] == hash) {
                    return;
                }
                at = (at + 1) & mask;
            }
            this.table[at] = hash;
            this.count++;
        }

        boolean remove(long hash) {
            int mask = this.table.length - 1;
            int at = spread(hash) & mask;
            while (this.table[at] != hash) {
                if (this.table[at] == 0) {
                    return false;
                }
                at = (at + 1) & mask;
            }
            int gap = at;
            for (int next = (gap + 1) & mask; this.table[next] != 0; next = (next + 1) & mask) {
                int home = spread(this.table[next]) & mask;
                if (((next - home) & mask) >= ((next - gap) & mask)) {
                    this.table[gap] = this.table[next];
                    gap = next;
                }
            }
            this.table[gap] = 0;
            this.count--;
            return true;
        }

        int size() {
            return this.count;
        }

        private static int spread(long hash) {
            return (int) (hash ^ (hash >>> 32));
        }
    }

    synchronized void addDirectMod(String mod) {
        Set<String> mods = this.directMods;
        if (mods == null) {
            mods = ConcurrentHashMap.newKeySet();
            this.directMods = mods;
        }
        mods.add(mod);
    }

    synchronized void clearDirectMods() {
        Set<String> mods = this.directMods;
        if (mods != null) {
            mods.clear();
        }
    }

    synchronized void addUnflippable(String mixin, @Nullable String why) {
        Set<String> mixins = this.unflippable;
        if (mixins == null) {
            mixins = ConcurrentHashMap.newKeySet();
            this.unflippable = mixins;
        }
        mixins.add(mixin);
        if (why == null) {
            return;
        }
        Map<String, String> reasons = this.unflippableWhy;
        if (reasons == null) {
            reasons = new ConcurrentHashMap<>();
            this.unflippableWhy = reasons;
        }
        reasons.merge(mixin, why, (had, more) -> had.contains(more) ? had : had + ", " + more);
    }

    synchronized void addSaveRun(String mixin) {
        Set<String> mixins = this.savesRun;
        if (mixins == null) {
            mixins = ConcurrentHashMap.newKeySet();
            this.savesRun = mixins;
        }
        mixins.add(mixin);
    }

    synchronized void addSaveLost(String mixin, String why) {
        Map<String, String> mixins = this.savesLost;
        if (mixins == null) {
            mixins = new ConcurrentHashMap<>();
            this.savesLost = mixins;
        }
        mixins.putIfAbsent(mixin, why);
    }

    Set<String> getSavesRun() {
        Set<String> mixins = this.savesRun;
        return mixins == null ? Set.of() : mixins;
    }

    Map<String, String> getSavesLost() {
        Map<String, String> mixins = this.savesLost;
        return mixins == null ? Map.of() : mixins;
    }

    static void visitAll(BiConsumer<String, ClassState> action) {
        ALL.forEach(action);
    }

    Set<String> getDirectMods() {
        Set<String> mods = this.directMods;
        return mods == null ? Set.of() : mods;
    }

    Set<String> getUnflippable() {
        Set<String> mixins = this.unflippable;
        return mixins == null ? Set.of() : mixins;
    }

    Map<String, String> getUnflippableWhy() {
        Map<String, String> reasons = this.unflippableWhy;
        return reasons == null ? Map.of() : reasons;
    }

    synchronized void setStaged(Set<String> mixins) {
        this.staged = mixins;
    }

    synchronized void setStagedPresent(Set<String> mixins) {
        this.stagedPresent = mixins;
    }

    synchronized @Nullable Set<String> takeStaged() {
        Set<String> was = this.staged;
        this.staged = null;
        return was;
    }

    synchronized @Nullable Set<String> takeStagedPresent() {
        Set<String> was = this.stagedPresent;
        this.stagedPresent = null;
        return was;
    }
}
