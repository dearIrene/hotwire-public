package dev.moon.hotwire.registration;

import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.switching.HoldBudgetException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

final class LookRoots {
    static final int GAME_STEPS = 2;
    static final int PATCHED_STEPS = 4;

    static final int WRAPPED_STEPS = 3;

    static final int NESTED_STEPS = 64;

    static final int WRAPPER_STEPS = 9;

    static final int LARGEST = 100_000;

    record Roots(List<Object> holders, Collection<Class<?>> statics, HandedSearch handed) {
    }

    private static volatile Supplier<List<String>> everyMod = List::of;

    private final Function<String, Set<String>> mixinTargets;

    LookRoots(Function<String, Set<String>> mixinTargets) {
        this.mixinTargets = mixinTargets;
    }

    static void useMods(Supplier<List<String>> mods) {
        everyMod = mods;
    }

    static List<String> findEvery(Collection<String> also) {
        Set<String> all = new LinkedHashSet<>(everyMod.get());
        all.addAll(also);
        return List.copyOf(all);
    }

    Roots findFor(Collection<String> mods, ClassIndex classes, List<Object> entities, Predicate<Class<?>> others) {
        return new Roots(findHolders(entities, this.findPatched(classes), others), classes.findHolding(others),
                findHanded(mods, classes::getClassesOf));
    }

    private Set<String> findPatched(ClassIndex classes) {
        Set<String> patched = new HashSet<>();
        findEvery(classes.getGroups()).forEach(mod -> patched.addAll(this.mixinTargets.apply(mod)));
        return patched;
    }

    Roots findNear(String mod, ClassIndex classes, Predicate<Class<?>> others) {
        Set<Class<?>> statics = new LinkedHashSet<>();
        for (Set<String> names : List.of(this.mixinTargets.apply(mod), classes.getUsedBy(mod))) {
            for (String name : names) {
                Class<?> type = classes.find(name.replace('.', '/'));
                if (type != null && others.test(type)) {
                    statics.add(type);
                }
            }
        }
        for (String group : classes.getGroups()) {
            List<Class<?>> theirs = classes.getClassesOf(group);
            if (!theirs.isEmpty() && others.test(theirs.getFirst())) {
                statics.addAll(theirs);
            }
        }
        return new Roots(findHolders(List.of(), this.findPatched(classes), others), statics, HandedSearch.NONE);
    }

    private static HandedSearch findHanded(Collection<String> mods, Function<String, List<Class<?>>> classesOf) {
        Set<Object> handed = LoaderModList.findHanded(mods);
        Set<String> consumers = HandedSearch.findConsumers(handed);
        List<Class<?>> consumerClasses = new ArrayList<>();
        consumers.forEach(consumer -> consumerClasses.addAll(classesOf.apply(consumer)));
        return new HandedSearch(handed, consumers, consumerClasses);
    }

    private static List<Object> findHolders(List<Object> entities, Set<String> targets, Predicate<Class<?>> others) {
        Object game = Games.getNow().getRoot();
        Holders holders = new Holders(targets, others);
        holders.add(game);
        findGameObjectsBelow(game, 1).forEach(holders::add);
        entities.forEach(holders::add);
        for (Object one : findGameObjectsBelow(game, PATCHED_STEPS)) {
            if (holders.isPatched(one)) {
                holders.add(one);
            }
        }

        for (Object one : List.copyOf(holders.patched)) {
            HoldBudgetException.throwIfOver();
            Fields.forEachNear(one, type -> GameNames.isMinecraft(type.getName()), holders::add);
        }
        return holders.found;
    }

    private static final class Holders {
        private final List<Object> found = new ArrayList<>();
        private final List<Object> patched = new ArrayList<>();
        private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        private final IdentityHashMap<Class<?>, Boolean> others = new IdentityHashMap<>();
        private final IdentityHashMap<Class<?>, Boolean> ofPatched = new IdentityHashMap<>();
        private final Predicate<Class<?>> isOther;
        private final Predicate<Class<?>> isOfPatched;

        Holders(Set<String> targets, Predicate<Class<?>> others) {
            this.isOther = others;
            this.isOfPatched = type -> SuperclassNames.containsAny(type, targets);
        }

        boolean isPatched(Object one) {
            return this.ofPatched.computeIfAbsent(one.getClass(), this.isOfPatched::test);
        }

        void add(Object one) {
            if (!this.seen.add(one)) {
                return;
            }
            if (this.others.computeIfAbsent(one.getClass(), this.isOther::test)) {
                this.found.add(one);
            }
            if (this.isPatched(one)) {
                this.patched.add(one);
            }
        }
    }

    static List<Object> findGameObjectsBelow(Object holder, int steps) {
        return Fields.findBelow(holder, steps, type -> GameNames.isMinecraft(type.getName()));
    }
}
