package dev.moon.hotwire.registration;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.SetupHandlerStatics;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class TakeCandidates {
    private static final Logger LOGGER = LoggerFactory.getLogger(TakeCandidates.class);

    private final Map<Set<String>, Set<String>> shared = new HashMap<>();

    private final IdentityHashMap<Set<String>, Map<String, Set<String>>> withMod = new IdentityHashMap<>();
    private final IdentityHashMap<Set<String>, IdentityHashMap<Set<String>, Set<String>>> withSet =
            new IdentityHashMap<>();
    private final IdentityHashMap<Set<String>, Set<String>> keptOf = new IdentityHashMap<>();

    private @Nullable CandidateReach reach;

    private @Nullable IdentityHashMap<Class<?>, ClassPart> ofClass;

    private record ClassPart(Set<String> named, Set<String> whole, boolean record, boolean lambda) {
    }

    private int lastReached;
    private final ReflectedOwners reflected;

    private volatile @Nullable Supplier<Class<?>[]> loaded;

    TakeCandidates(ReflectedOwners reflected) {
        this.reflected = reflected;
    }

    void readLoadedWith(Supplier<Class<?>[]> loaded) {
        this.loaded = loaded;
    }

    void forgetObjects() {
        this.reach = null;
        this.ofClass = null;
    }

    private static final boolean VERIFY = Flags.VERIFY_CANDIDATES;
    private int differed;

    @Nullable Set<String> find(@Nullable Object element, boolean deep) {
        if (!ElementLook.isLooking() || element == null) {
            return null;
        }
        boolean isClass = element instanceof Class<?>;
        Class<?> type = element instanceof Class<?> named ? named : element.getClass();
        ClassPart ofType = this.findClassPart(type);
        Set<String> all = this.with(ofType.named(), SetupHandlerStatics.findOwner(element));
        if (deep && !(element instanceof Class<?>) && Wrappers.isAsked(type)) {
            CandidateReach walk = this.reach;
            if (walk != null) {
                Set<String> reached = walk.find(element);
                if (reached == null) {
                    return null;
                }
                if (VERIFY) {
                    this.verify(element, reached);
                }
                all = this.withAll(all, this.kept(reached));
            } else {
                Set<String> reached = Wrappers.findCandidates(element);
                if (reached == null) {
                    return null;
                }
                all = this.withAll(all, this.keep(reached));
            }
            return this.count(all, element);
        }
        all = this.withAll(all, ofType.whole());

        if (!isClass && ofType.record()) {
            all = this.with(all, Wrappers.findWhollyOwner(element));
        }
        if (!isClass && ofType.lambda()) {
            all = this.with(all, ValueOwners.findForwardedTo(element));

            for (FieldSlots.Slot field : Fields.getReferenceFields(type, false)) {
                Object part = CollectionParts.read(field, element);
                if (!deep || part == null || ValueOwners.isPlain(part) || ValueOwners.isLambda(part)
                        || !Wrappers.isAsked(part.getClass())) {
                    continue;
                }
                Set<String> captured = this.find(part, true);
                if (captured == null) {
                    return null;
                }
                all = this.withAll(all, captured);
            }
        }
        return this.count(all, element);
    }

    void beginWalk() {
        SetupHandlerStatics.lookUp();
        this.reach = new CandidateReach(this.lastReached, this.loaded);
        this.ofClass = new IdentityHashMap<>();
        this.differed = 0;
    }

    private ClassPart findClassPart(Class<?> type) {
        IdentityHashMap<Class<?>, ClassPart> parts = this.ofClass;
        ClassPart part = parts == null ? null : parts.get(type);
        if (part == null) {
            part = this.makeClassPart(type);
            if (parts != null) {
                parts.put(type, part);
            }
        } else if (VERIFY) {
            ClassPart now = this.makeClassPart(type);
            if (!now.equals(part) && this.partsDiffered++ < 5) {
                LOGGER.warn("[Hotwire] a class's part of the candidates differs: {} kept {}, now {}", type.getName(),
                        part, now);
            }
        }
        return part;
    }

    private ClassPart makeClassPart(Class<?> type) {
        Set<String> named = this.kept(this.reflected.findAllOwnersOf(type));
        Set<String> whole = this.with(this.with(named, Owners.findModOf(type)),
                type.isHidden() ? ValueOwners.findLambdaOwner(type) : null);
        return new ClassPart(named, whole, !Fields.getRecordParts(type).isEmpty(),
                type.isHidden() && type.getName().contains("$$Lambda"));
    }

    private int partsDiffered;

    void endWalk() {
        CandidateReach walk = this.reach;
        this.reach = null;
        this.ofClass = null;

        this.keptOf.clear();
        if (walk != null) {
            this.lastReached = walk.countReached();
            LOGGER.info("[Hotwire] the walk's candidates: {}{}", walk.describe(),
                    VERIFY ? ", " + this.differed + " differed from a walk of each, " + this.unjoined
                            + " kept sets not the sets joined, " + this.partsDiffered + " class parts differed" : "");
            this.partsDiffered = 0;
            this.unjoined = 0;
        }
    }

    private void verify(Object element, Set<String> reached) {
        Set<String> walked = Wrappers.findCandidates(element);

        if (walked != null && !walked.equals(reached) && this.differed++ < 5) {
            LOGGER.warn("[Hotwire] candidates of a {} differ: {} once, {} afresh, {} walked",
                    element.getClass().getName(), reached, new CandidateReach(0, this.loaded).find(element), walked);
        }
    }

    private Set<String> count(Set<String> all, Object element) {
        if (all.size() >= WIDE) {
            this.wide.merge(element.getClass().getName(), 1, Integer::sum);
        }
        return all;
    }

    private static final int WIDE = 50;
    private final Map<String, Integer> wide = new HashMap<>();

    List<String> takeWidest(int most) {
        List<String> top = this.wide.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(most)
                .map(entry -> entry.getKey() + " " + entry.getValue()).toList();
        this.wide.clear();
        return top;
    }

    @Nullable Set<String> withOwner(@Nullable Set<String> candidates, String owner) {
        return candidates == null ? null : this.with(this.keep(candidates), owner);
    }

    @Nullable Set<String> withEach(@Nullable Set<String> candidates, List<String> more) {
        Set<String> all = candidates;
        for (int at = 0; all != null && at < more.size(); at++) {
            all = this.with(all, more.get(at));
        }
        return all;
    }

    private Set<String> keep(Set<String> candidates) {
        Set<String> kept = this.shared.get(candidates);
        if (kept == null) {
            kept = Set.copyOf(candidates);
            this.shared.put(kept, kept);
        }
        return kept;
    }

    private Set<String> kept(Set<String> held) {
        Set<String> kept = this.keptOf.get(held);
        if (kept == null) {
            kept = this.keep(held);
            this.keptOf.put(held, kept);
        }
        if (VERIFY && !kept.equals(held)) {
            this.unjoined++;
        }
        return kept;
    }

    private Set<String> with(Set<String> kept, @Nullable String mod) {
        if (mod == null || kept.contains(mod)) {
            return kept;
        }
        Map<String, Set<String>> more = this.withMod.computeIfAbsent(kept, any -> new HashMap<>());
        Set<String> found = more.get(mod);
        if (found == null) {
            Set<String> all = new HashSet<>(kept);
            all.add(mod);
            found = this.keep(all);
            more.put(mod, found);
        }
        if (VERIFY && !this.isJoined(found, kept, Set.of(mod))) {
            this.unjoined++;
        }
        return found;
    }

    @SuppressWarnings("ReferenceEquality")
    private Set<String> withAll(Set<String> kept, Set<String> more) {
        if (more.isEmpty() || more == kept) {
            return kept;
        }
        IdentityHashMap<Set<String>, Set<String>> with = this.withSet.computeIfAbsent(kept,
                any -> new IdentityHashMap<>());
        Set<String> found = with.get(more);
        if (found == null) {
            if (kept.containsAll(more)) {
                found = kept;
            } else {
                Set<String> all = new HashSet<>(kept);
                all.addAll(more);
                found = this.keep(all);
            }
            with.put(more, found);
        }
        if (VERIFY && !this.isJoined(found, kept, more)) {
            this.unjoined++;
        }
        return found;
    }

    private int unjoined;

    private boolean isJoined(Set<String> found, Set<String> one, Set<String> other) {
        Set<String> joined = new HashSet<>(one);
        joined.addAll(other);
        return found.equals(joined);
    }

    @Nullable Set<String> findForEntry(@Nullable Object key, @Nullable Object element, boolean deep, ModNames names) {
        if (!ElementLook.isLooking()) {
            return null;
        }
        Set<String> ofKey = key == null ? this.keep(Set.of()) : this.find(key, false);
        Set<String> ofValue = element == null ? Set.of() : this.find(element, deep);
        if (ofKey == null || ofValue == null) {
            return null;
        }
        Set<String> all = this.withAll(ofKey, ofValue);
        if (key instanceof String name && element != null && !ValueOwners.isPlain(element)
                && Wrappers.isOfAnotherMod(element.getClass())) {
            for (String mod : names.findAll(name)) {
                all = this.with(all, mod);
            }
        }
        return all;
    }
}
