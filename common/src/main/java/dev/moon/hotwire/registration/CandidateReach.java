package dev.moon.hotwire.registration;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

final class CandidateReach {
    private static final BitSet NONE = new BitSet();

    private final IdentityHashMap<Object, Object> reached;
    private final IdentityHashMap<Class<?>, Kind> kinds = new IdentityHashMap<>();
    private final Map<String, Integer> numbers = new HashMap<>();
    private final List<String> mods = new ArrayList<>();

    private final List<BitSet> singles = new ArrayList<>();
    private final Map<BitSet, BitSet> shared = new HashMap<>();
    private final IdentityHashMap<BitSet, Set<String>> named = new IdentityHashMap<>();
    private long asked;
    private long computed;

    private static final int MOST = 1_000_000;
    private boolean over;

    private final @Nullable ClosedTypes closed;
    private long skipped;

    private final List<List<Object>> partsAt = new ArrayList<>();

    private final List<BitSet> answerAt = new ArrayList<>();
    private final BitSet byId = new BitSet();

    CandidateReach(int expected, @Nullable Supplier<Class<?>[]> loaded) {
        this.reached = new IdentityHashMap<>(expected);
        this.closed = loaded == null ? null : new ClosedTypes(loaded);
        for (int level = 0; level <= LookRoots.WRAPPER_STEPS; level++) {
            this.partsAt.add(new ArrayList<>());
            this.answerAt.add(new BitSet());
        }
    }

    int countReached() {
        return this.reached.size();
    }

    @Nullable Set<String> find(Object item) {
        this.asked++;
        if (this.over) {
            return null;
        }
        BitSet answer = this.reach(item, LookRoots.WRAPPER_STEPS);
        if (this.over) {
            return null;
        }

        Set<String> names = this.named.get(answer);
        return names != null ? names : this.named.computeIfAbsent(answer, this::toNames);
    }

    String describe() {
        return this.reached.size() + " objects read into for " + this.asked + " elements, " + this.computed
                + " worked out, " + (this.singles.size() + this.shared.size()) + " answers"
                + (this.closed == null ? "" : ", " + this.skipped + " objects of closed classes not read ("
                        + this.closed.describe() + ")")
                + (this.over ? ", over its budget: any mod from then on; most read: " + this.findMostRead() : "");
    }

    private List<String> findMostRead() {
        Map<String, Integer> counts = new HashMap<>();
        this.reached.keySet().forEach(one -> counts.merge(one.getClass().getName(), 1, Integer::sum));
        return counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(8)
                .map(entry -> entry.getKey() + " " + entry.getValue()).toList();
    }

    private BitSet reach(@Nullable Object value, int left) {
        if (value == null) {
            return NONE;
        }

        if (value instanceof Class<?> type) {
            return this.findAnswer(Owners.findModOf(type), type.isHidden() ? ValueOwners.findLambdaOwner(type) : null);
        }
        if (value instanceof Enum<?> constant) {
            return this.findAnswer(Owners.findModOf(constant.getDeclaringClass()), null);
        }
        if (ValueOwners.isPlain(value)) {
            return NONE;
        }
        Kind kind = this.findKind(value.getClass());
        if (!kind.readInto()) {
            String named = ValueOwners.findIdOwner(value);
            if (named == null) {
                return kind.own();
            }
            this.byId.clear();
            this.byId.or(kind.own());
            this.byId.set(this.findNumber(named));
            return this.shareCopy(this.byId);
        }

        if (kind.closed()) {
            this.skipped++;
            return kind.own();
        }

        if (left == 0) {
            String named = ValueOwners.findIdOwner(value);
            if (named == null) {
                return kind.own();
            }
            this.byId.clear();
            this.byId.or(kind.own());
            this.byId.set(this.findNumber(named));
            return this.shareCopy(this.byId);
        }
        Object had = this.reached.get(value);
        BitSet[] known = null;

        if (had instanceof Reach one) {
            if (one.left == left) {
                return one.answer;
            }
            if (one.left > left && one.answer.equals(kind.own())) {
                return kind.own();
            }
        } else if (had != null) {
            known = (BitSet[]) had;
            if (known[left] != null) {
                return known[left];
            }
            for (int more = left + 1; more < known.length; more++) {
                if (known[more] != null && known[more].equals(kind.own())) {
                    known[left] = kind.own();
                    return kind.own();
                }
            }
        }
        if (this.over || this.reached.size() >= MOST) {
            this.over = true;
            return NONE;
        }
        this.computed++;

        BitSet all = this.answerAt.get(left);
        all.clear();
        all.or(kind.own());
        String named = ValueOwners.findIdOwner(value);
        if (named != null) {
            all.set(this.findNumber(named));
        }
        if (left > 0) {
            List<Object> parts = this.partsAt.get(left);
            parts.clear();
            Wrappers.addParts(value, parts);
            for (int at = 0; at < parts.size(); at++) {
                BitSet theirs = this.reach(parts.get(at), left - 1);
                if (!theirs.isEmpty()) {
                    all.or(theirs);
                }
            }
            parts.clear();
        }
        BitSet answer = this.shareCopy(all);
        if (known != null) {
            known[left] = answer;
        } else if (had instanceof Reach one) {
            known = new BitSet[LookRoots.WRAPPER_STEPS + 1];
            known[one.left] = one.answer;
            known[left] = answer;
            this.reached.put(value, known);
        } else {
            this.reached.put(value, new Reach(left, answer));
        }
        return answer;
    }

    private record Reach(int left, BitSet answer) {
    }

    private record Kind(boolean readInto, boolean closed, BitSet own) {
    }

    private Kind findKind(Class<?> type) {
        Kind kind = this.kinds.get(type);
        if (kind == null) {
            boolean hidden = type.isHidden();
            boolean container = Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type)
                    || Object[].class.isAssignableFrom(type);
            String mod = Owners.findModOf(type);
            boolean readInto = (container || hidden || Wrappers.isOfAMod(type)
                    || !Fields.getRecordParts(type).isEmpty()) && !(container && Owners.isRecordedMod(mod));
            BitSet own = this.add(null, hidden ? ValueOwners.findLambdaOwner(type) : null);
            own = this.add(own, mod);
            boolean none = readInto && !container && !hidden && this.closed != null && this.closed.isClosed(type);
            kind = new Kind(readInto, none, own == null ? NONE : this.share(own));
            this.kinds.put(type, kind);
        }
        return kind;
    }

    private @Nullable BitSet add(@Nullable BitSet into, @Nullable String mod) {
        if (mod == null) {
            return into;
        }
        BitSet bits = into == null ? new BitSet() : into;
        bits.set(this.findNumber(mod));
        return bits;
    }

    private int findNumber(String mod) {
        Integer number = this.numbers.get(mod);
        if (number == null) {
            number = this.mods.size();
            this.numbers.put(mod, number);
            this.mods.add(mod);
            BitSet single = new BitSet();
            single.set(number);
            this.singles.add(single);
        }
        return number;
    }

    private BitSet findAnswer(@Nullable String mod, @Nullable String other) {
        if (mod == null || other == null || mod.equals(other)) {
            String one = mod != null ? mod : other;
            return one == null ? NONE : this.singles.get(this.findNumber(one));
        }
        this.byId.clear();
        this.byId.set(this.findNumber(mod));
        this.byId.set(this.findNumber(other));
        return this.shareCopy(this.byId);
    }

    private BitSet shareCopy(BitSet bits) {
        int first = bits.nextSetBit(0);
        if (first < 0) {
            return NONE;
        }
        if (bits.nextSetBit(first + 1) < 0) {
            return this.singles.get(first);
        }
        BitSet known = this.shared.get(bits);
        if (known == null) {
            known = (BitSet) bits.clone();
            this.shared.put(known, known);
        }
        return known;
    }

    private BitSet share(BitSet bits) {
        int first = bits.nextSetBit(0);
        if (first < 0) {
            return NONE;
        }
        if (bits.nextSetBit(first + 1) < 0) {
            return this.singles.get(first);
        }
        return this.shared.computeIfAbsent(bits, same -> same);
    }

    private Set<String> toNames(BitSet bits) {
        Set<String> names = new HashSet<>();
        bits.stream().forEach(number -> names.add(this.mods.get(number)));
        return Set.copyOf(names);
    }
}
