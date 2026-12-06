package dev.moon.hotwire.registration;

import dev.moon.hotwire.config.Flags;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

final class CandidateReach {
    private static final BitSet NONE = new BitSet();

    private final IdentityHashMap<Object, Reach> reached;
    private final IdentityHashMap<Class<?>, Kind> kinds = new IdentityHashMap<>();
    private final Map<String, Integer> numbers = new HashMap<>();
    private final List<String> mods = new ArrayList<>();

    private final List<BitSet> singles = new ArrayList<>();
    private final Map<BitSet, BitSet> shared = new HashMap<>();
    private final IdentityHashMap<BitSet, Set<String>> named = new IdentityHashMap<>();
    private long asked;
    private long computed;

    private long deeper;
    private long shallower;

    private static final int MOST = 1_000_000;
    private boolean over;

    private final @Nullable ClosedTypes closed;
    private long skipped;

    private final List<List<Object>> partsAt = new ArrayList<>();

    private final List<BitSet> sameAt = new ArrayList<>();
    private final List<BitSet[]> grownAt = new ArrayList<>();
    private final List<BitSet[]> stepsAt = new ArrayList<>();
    private final BitSet byId = new BitSet();

    private static final boolean COUNTS = Flags.REACH_COUNTS;
    private long cuts;
    private int againDepth;
    private long againAsked;
    private long againBelowAgain;
    private long againBelowFirst;
    private long againOfWhole;
    private final long[] againBy = new long[LookRoots.WRAPPER_STEPS + 1];
    private final @Nullable IdentityHashMap<Object, Integer> againOf = COUNTS ? new IdentityHashMap<>() : null;
    private final @Nullable Set<Object> whole = COUNTS ? Collections.newSetFromMap(new IdentityHashMap<>()) : null;
    private final @Nullable Map<String, Integer> againAskedClasses = COUNTS ? new HashMap<>() : null;

    CandidateReach(int expected, @Nullable Supplier<Class<?>[]> loaded) {
        this.reached = new IdentityHashMap<>(expected);
        this.closed = loaded == null ? null : new ClosedTypes(loaded);
        for (int level = 0; level <= LookRoots.WRAPPER_STEPS; level++) {
            this.partsAt.add(new ArrayList<>());
            this.sameAt.add(new BitSet());
            BitSet[] grown = new BitSet[level + 1];
            for (int steps = 0; steps <= level; steps++) {
                grown[steps] = new BitSet();
            }
            this.grownAt.add(grown);
            this.stepsAt.add(new BitSet[level + 1]);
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
        BitSet answer = findWithin(this.reach(item, LookRoots.WRAPPER_STEPS), LookRoots.WRAPPER_STEPS);
        if (this.over) {
            return null;
        }

        Set<String> names = this.named.get(answer);
        return names != null ? names : this.named.computeIfAbsent(answer, this::toNames);
    }

    String describe() {
        return this.reached.size() + " objects read into for " + this.asked + " elements, " + this.computed
                + " worked out (" + this.deeper + " asks within fewer steps than read for, " + this.shallower
                + " read again for more), " + (this.singles.size() + this.shared.size()) + " answers"
                + (this.closed == null ? "" : ", " + this.skipped + " objects of closed classes not read ("
                        + this.closed.describe() + ")")
                + (this.over ? ", over its budget: any mod from then on; most read: " + this.findMostRead() : "")
                + (COUNTS ? this.describeAgain() : "");
    }

    private String describeAgain() {
        int[] times = new int[4];
        Objects.requireNonNull(this.againOf).values().forEach(count -> times[Math.min(count, 3)]++);
        List<String> most = Objects.requireNonNull(this.againAskedClasses).entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(12)
                .map(entry -> entry.getKey() + " " + entry.getValue()).toList();
        return "; again for more: " + this.againAsked + " as asked, " + this.againBelowAgain + " below another, "
                + this.againBelowFirst + " below a first read, " + this.againOfWhole + " of a read that cut nothing;"
                + " by steps more " + Arrays.toString(this.againBy) + "; objects read again once " + times[1]
                + ", twice " + times[2] + ", three times or more " + times[3] + "; asked again most: " + most;
    }

    private List<String> findMostRead() {
        Map<String, Integer> counts = new HashMap<>();
        this.reached.keySet().forEach(one -> counts.merge(one.getClass().getName(), 1, Integer::sum));
        return counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(8)
                .map(entry -> entry.getKey() + " " + entry.getValue()).toList();
    }

    private Object reach(@Nullable Object value, int left) {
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
            return this.findOwn(value, kind);
        }

        if (kind.closed()) {
            this.skipped++;
            return kind.own();
        }

        if (left == 0) {
            this.cuts++;
            return this.findOwn(value, kind);
        }
        Reach had = this.reached.get(value);
        boolean again = false;
        if (had != null) {
            if (had.left() >= left) {
                if (had.left() > left) {
                    this.deeper++;
                }
                if (COUNTS && !Objects.requireNonNull(this.whole).contains(value)) {
                    this.cuts++;
                }
                return had.answers();
            }
            this.shallower++;
            again = COUNTS;
        }
        if (this.over || this.reached.size() >= MOST) {
            this.over = true;
            this.cuts++;
            return NONE;
        }
        if (again) {
            this.countAgain(value, left - Objects.requireNonNull(had).left(), left);
        }
        this.computed++;
        long cutsBefore = this.cuts;
        BitSet own = this.findOwn(value, kind);

        BitSet same = this.sameAt.get(left);
        same.clear();
        same.or(own);
        BitSet[] grown = this.grownAt.get(left);
        boolean grows = false;
        List<Object> parts = this.partsAt.get(left);
        parts.clear();
        Wrappers.addParts(value, parts);
        for (int at = 0; at < parts.size(); at++) {
            Object theirs = this.reach(parts.get(at), left - 1);
            if (theirs instanceof BitSet alike) {
                if (!alike.isEmpty()) {
                    same.or(alike);
                }
                continue;
            }
            if (!grows) {
                for (int steps = 1; steps <= left; steps++) {
                    grown[steps].clear();
                }
                grows = true;
            }
            BitSet[] byCount = (BitSet[]) theirs;
            for (int steps = 1; steps <= left; steps++) {
                BitSet one = byCount[Math.min(steps - 1, byCount.length - 1)];
                if (!one.isEmpty()) {
                    grown[steps].or(one);
                }
            }
        }
        parts.clear();
        Object answers = this.makeAnswers(own, same, grows ? grown : null, left);
        this.reached.put(value, new Reach(left, answers));
        if (COUNTS) {
            Set<Object> cutNothing = Objects.requireNonNull(this.whole);
            if (this.cuts == cutsBefore) {
                cutNothing.add(value);
            } else {
                cutNothing.remove(value);
            }
            if (again) {
                this.againDepth--;
            }
        }
        return answers;
    }

    private void countAgain(Object value, int more, int left) {
        if (left == LookRoots.WRAPPER_STEPS) {
            this.againAsked++;
            Objects.requireNonNull(this.againAskedClasses).merge(value.getClass().getName(), 1, Integer::sum);
        } else if (this.againDepth > 0) {
            this.againBelowAgain++;
        } else {
            this.againBelowFirst++;
        }
        if (Objects.requireNonNull(this.whole).contains(value)) {
            this.againOfWhole++;
        }
        this.againBy[more]++;
        Objects.requireNonNull(this.againOf).merge(value, 1, Integer::sum);
        this.againDepth++;
    }

    private Object makeAnswers(BitSet own, BitSet same, BitSet @Nullable [] grown, int left) {
        BitSet[] steps = this.stepsAt.get(left);
        steps[0] = own;
        BitSet last = own;
        int length = 1;
        for (int count = 1; count <= left; count++) {
            BitSet all = same;
            if (grown != null) {
                all = grown[count];
                all.or(same);
            }
            if (!all.equals(last)) {
                last = this.shareCopy(all);
                length = count + 1;
            }
            steps[count] = last;
            if (grown == null) {
                break;
            }
        }
        return length == 1 ? own : Arrays.copyOf(steps, length);
    }

    private static BitSet findWithin(Object answers, int steps) {
        if (answers instanceof BitSet alike) {
            return alike;
        }
        BitSet[] byCount = (BitSet[]) answers;
        return byCount[Math.min(steps, byCount.length - 1)];
    }

    private BitSet findOwn(Object value, Kind kind) {
        String named = ValueOwners.findIdOwner(value);
        if (named == null) {
            return kind.own();
        }
        this.byId.clear();
        this.byId.or(kind.own());
        this.byId.set(this.findNumber(named));
        return this.shareCopy(this.byId);
    }

    private record Reach(int left, Object answers) {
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
