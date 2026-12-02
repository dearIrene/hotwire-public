package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.jvm.ClassMemo;
import java.io.Serializable;
import java.lang.constant.Constable;
import java.lang.constant.ConstantDesc;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

final class TakeReach {
    private static final String ALWAYS_ON = "";
    static final Set<String> GAME = Set.of(ALWAYS_ON);
    static final Set<String> NOBODY = Set.of();

    private static final Map<Set<String>, Set<String>> SHARED = new ConcurrentHashMap<>();

    private static final Set<Class<?>> NOTHING_TO_CALL = Set.of(Object.class, Record.class, Enum.class,
            Comparable.class, Serializable.class, Cloneable.class, Constable.class, ConstantDesc.class);
    private static final ClassMemo<Optional<Set<String>>> CALLED_THROUGH = new ClassMemo<>() {
        @Override
        protected Optional<Set<String>> computeValue(Class<?> type) {
            Set<String> mods = new HashSet<>();
            return addModsOfTypes(type, mods) ? Optional.of(share(mods)) : Optional.empty();
        }
    };

    private TakeReach() {
    }

    private static Set<String> share(Set<String> mods) {
        return SHARED.computeIfAbsent(mods, Set::copyOf);
    }

    static {
        SHARED.put(GAME, GAME);
        SHARED.put(NOBODY, NOBODY);
    }

    static Set<String> findReaders(Class<?> type, Set<String> reachedBy) {
        String mod = Owners.findModOrShipper(type);
        String name = type.getName();
        if ((mod == null || mod.equals("minecraft"))
                && GameNames.isGame(name)) {
            return GAME;
        }
        return mod == null ? reachedBy : share(Set.of(mod));
    }

    private record Joined(Set<String> one, Set<String> other, Set<String> both) {
    }

    private static final Joined[] JOINED = new Joined[1024];

    @SuppressWarnings("ReferenceEquality")
    static Set<String> join(Set<String> one, Set<String> other) {
        if (one == other || one == GAME) {
            return one;
        }
        if (other == GAME) {
            return other;
        }
        int slot = (System.identityHashCode(one) * 31 + System.identityHashCode(other)) & (JOINED.length - 1);
        Joined last = JOINED[slot];
        if (last != null && last.one() == one && last.other() == other) {
            return last.both();
        }
        Set<String> both;
        if (one.containsAll(other)) {
            both = one;
        } else if (other.containsAll(one)) {
            both = other;
        } else {
            Set<String> all = new HashSet<>(one);
            all.addAll(other);
            both = share(all);
        }
        JOINED[slot] = new Joined(one, other, both);
        return both;
    }

    static @Nullable Set<String> findCalledThrough(@Nullable Object one) {
        if (one == null || one instanceof String || one instanceof Number || one instanceof Boolean
                || one instanceof Character || one instanceof Class<?> || CollectionParts.isGameObject(one)) {
            return NOBODY;
        }
        Class<?> type = one.getClass();
        if (type.isArray() || (type.getName().startsWith("java.util.")
                && (one instanceof Collection<?> || one instanceof Map<?, ?>))) {
            return NOBODY;
        }
        return CALLED_THROUGH.get(type).orElse(null);
    }

    static @Nullable Set<String> findCalledThrough(@Nullable Object key, @Nullable Object value) {
        Set<String> ofKey = findCalledThrough(key);
        Set<String> ofValue = findCalledThrough(value);
        return ofKey == null || ofValue == null ? null : join(ofKey, ofValue);
    }

    private static boolean addModsOfTypes(@Nullable Class<?> type, Set<String> mods) {
        if (type == null || NOTHING_TO_CALL.contains(type)) {
            return true;
        }
        String mod = Owners.findModOrShipper(type);
        if (mod == null) {
            return false;
        }
        mods.add(mod);
        if (!addModsOfTypes(type.getSuperclass(), mods)) {
            return false;
        }
        for (Class<?> implemented : type.getInterfaces()) {
            if (!addModsOfTypes(implemented, mods)) {
                return false;
            }
        }
        return true;
    }

    static boolean isNeverNeeded(String owner, @Nullable Set<String> candidates, @Nullable Set<String> calledThrough,
            Set<String> readers) {
        return calledThrough != null && candidates != null && candidates.size() == 1 && candidates.contains(owner)
                && readers.size() == 1 && readers.contains(owner) && isOnly(calledThrough, owner);
    }

    private static boolean isOnly(Set<String> mods, String mod) {
        return mods.isEmpty() || (mods.size() == 1 && mods.contains(mod));
    }

    static boolean isAllOff(Set<String> readers, Predicate<String> off) {
        if (readers.isEmpty()) {
            return false;
        }
        for (String reader : readers) {
            if (!off.test(reader)) {
                return false;
            }
        }
        return true;
    }

    static boolean isCallableOnlyByOff(Set<String> calledThrough, Predicate<String> off) {
        return calledThrough.isEmpty() || isAllOff(calledThrough, off);
    }
}
