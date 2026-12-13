package dev.moon.hotwire.jar;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class ModClassTable {
    public static final ModClassTable EMPTY = new ModClassTable(List.of(), new int[0], new int[0], new int[0]);
    private static final int[] NONE = {};

    public static final class Told {
        private final String mod;
        private final ClassNameSet names;
        private final int[] left;

        public Told(String mod, ClassNameSet names, int[] left) {
            this.mod = mod;
            this.names = names;
            this.left = left.clone();
        }

        public String getMod() {
            return this.mod;
        }

        public ClassNameSet getNames() {
            return this.names;
        }

        public boolean isOwn(int place) {
            return place >= 0 && (this.left.length == 0 || Arrays.binarySearch(this.left, place) < 0);
        }

        public Told withNames(ClassNameSet same) {
            return new Told(this.mod, same, this.left);
        }
    }

    private final List<Told> told;
    private final int[] hashes;

    private final int[] owners;
    private final int[] places;

    private ModClassTable(List<Told> told, int[] hashes, int[] owners, int[] places) {
        this.told = told;
        this.hashes = hashes;
        this.owners = owners;
        this.places = places;
    }

    public interface Left {
        boolean isLeft(byte[] name, int length);
    }

    public static int[] findLeft(ClassNameSet names, @Nullable Left left) {
        if (left == null) {
            return NONE;
        }
        BitSet found = new BitSet();
        names.walk((place, name, length) -> {
            if (left.isLeft(name, length)) {
                found.set(place);
            }
        });
        return found.isEmpty() ? NONE : found.stream().toArray();
    }

    public ModClassTable makeWith(List<Told> more) {
        List<Told> all = new ArrayList<>(this.told);
        all.addAll(more);
        int count = this.hashes.length;
        for (Told one : more) {
            count += one.getNames().size();
        }
        long[] keys = new long[count];
        int[] owner = new int[count];
        int[] place = new int[count];
        int made = 0;
        for (int at = 0; at < this.hashes.length; at++) {
            keys[made] = ((long) this.hashes[at] << 32) | made;
            owner[made] = this.owners[at];
            place[made] = this.places[at];
            made++;
        }
        for (int index = this.told.size(); index < all.size(); index++) {
            Told one = all.get(index);
            ClassNameSet names = one.getNames();
            for (int at = 0; at < names.size(); at++) {
                int of = names.getPlaceInOrder(at);
                if (one.isOwn(of)) {
                    keys[made] = ((long) names.getHashInOrder(at) << 32) | made;
                    owner[made] = index;
                    place[made] = of;
                    made++;
                }
            }
        }

        long[] sorted = Arrays.copyOf(keys, made);
        Arrays.sort(sorted);
        int[] hashes = new int[made];
        int[] owners = new int[made];
        int[] places = new int[made];
        for (int at = 0; at < made; at++) {
            int from = (int) sorted[at];
            hashes[at] = (int) (sorted[at] >> 32);
            owners[at] = owner[from];
            places[at] = place[from];
        }
        return new ModClassTable(List.copyOf(all), hashes, owners, places);
    }

    public @Nullable String find(String name) {
        int hash = name.hashCode();
        int low = 0;
        int high = this.hashes.length - 1;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (this.hashes[middle] < hash) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        for (int at = low; at < this.hashes.length && this.hashes[at] == hash; at++) {
            Told one = this.told.get(this.owners[at]);
            if (one.getNames().indexOf(name) == this.places[at]) {
                return one.getMod();
            }
        }
        return null;
    }

    @SuppressWarnings("ReferenceEquality")
    public @Nullable ModClassTable withNames(String mod, ClassNameSet names) {
        for (int at = 0; at < this.told.size(); at++) {
            Told one = this.told.get(at);
            if (one.getMod().equals(mod) && one.getNames().hasSameNames(names)) {
                if (one.getNames() == names) {
                    return this;
                }
                List<Told> now = new ArrayList<>(this.told);
                now.set(at, one.withNames(names));
                return new ModClassTable(List.copyOf(now), this.hashes, this.owners, this.places);
            }
        }
        return null;
    }
}
