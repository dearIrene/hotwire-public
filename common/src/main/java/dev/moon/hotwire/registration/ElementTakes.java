package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.seam.Games;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ElementTakes {
    private static final Logger LOGGER = LoggerFactory.getLogger(ElementTakes.class);

    private ElementTakes() {
    }

    private static volatile Set<String> leaving = Set.of();

    private static final ThreadLocal<@Nullable IdentityHashMap<List<?>, Boolean>> EMPTY_PLACES = new ThreadLocal<>();

    static void runInOneSwitch(Collection<String> mods, Runnable work) {
        leaving = Set.copyOf(mods);
        EMPTY_PLACES.set(new IdentityHashMap<>());
        try {
            work.run();
        } finally {
            EMPTY_PLACES.remove();
            leaving = Set.of();
        }
    }

    @SuppressWarnings("ReferenceEquality")
    static void takeOrUnwrapInList(List<Object> items, Object item, String mod, List<Removal> out) {
        String listOf = Owners.findModOrShipper(items.getClass());
        if (mod.equals(listOf) || (listOf != null && leaving.contains(listOf))) {
            LOGGER.debug("[Hotwire] {} stays in {}'s own {}: the list goes with the mod", item.getClass().getName(),
                    mod, items.getClass().getName());
            return;
        }

        Object inner = isByPlace(items) ? findWrappedValue(item, mod) : null;
        if (inner == null) {
            takeFromList(items, item, out);
            return;
        }

        int index = items.size();
        for (ListIterator<Object> walk = items.listIterator(index); walk.hasPrevious();) {
            index--;
            if (walk.previous() == item) {
                walk.set(inner);
                out.add(new Removal.InListPlace(items, index, item, inner));
                LOGGER.info("[Hotwire] {} gave way to {} in {}", item.getClass().getName(), inner.getClass().getName(),
                        items.getClass().getName());
            }
        }
    }

    @SuppressWarnings("ReferenceEquality")
    static void takeFromList(List<Object> items, Object item, List<Removal> out) {
        int index = items.size();
        for (ListIterator<Object> walk = items.listIterator(index); walk.hasPrevious();) {
            index--;
            if (walk.previous() == item) {
                boolean inPlace = hasEmptyPlace(items);
                Object game = Games.getNow().getTables().findGameDefault(items, index);
                if (game != null) {
                    items.set(index, game);
                    out.add(new Removal.InListPlace(items, index, item, game));
                    return;
                }

                if (!inPlace && Games.getNow().getTables().isByPlace(items)) {
                    LOGGER.info("[Hotwire] {} stays in place {} of {}: the game reads it by number",
                            item.getClass().getName(), index, items.getClass().getName());
                    return;
                }
                int size = items.size();
                try {
                    if (inPlace) {
                        items.set(index, null);
                    } else {
                        items.remove(index);
                    }
                } catch (RuntimeException e) {
                    if (items.size() < size || (inPlace && items.get(index) == null)) {
                        out.add(new Removal.InList(items, index, item, inPlace));
                        LOGGER.info("[Hotwire] {} left {}, whose own listener then threw: {}",
                                item.getClass().getName(), items.getClass().getName(), e.toString());
                        return;
                    }
                    throw e;
                }
                out.add(new Removal.InList(items, index, item, inPlace));
                return;
            }
        }
    }

    private static boolean isByPlace(List<Object> items) {
        return Games.getNow().getTables().isByPlace(items) || hasEmptyPlace(items);
    }

    private static boolean hasEmptyPlace(List<Object> items) {
        IdentityHashMap<List<?>, Boolean> known = EMPTY_PLACES.get();
        if (known == null) {
            return findEmptyPlace(items);
        }
        return known.computeIfAbsent(items, list -> findEmptyPlace(items));
    }

    private static boolean findEmptyPlace(List<Object> items) {
        for (Object one : items) {
            if (one == null) {
                return true;
            }
        }
        return false;
    }

    static void changeOnItsThread(Object container, Runnable change) {
        if (GuavaCaches.isCache(container) && !Games.getNow().isOnGameThread()) {
            Games.getNow().runOnGameAndWait(change);
        } else {
            change.run();
        }
    }

    static void takeFromCollection(Collection<Object> items, Object item, List<Removal> out) {
        changeOnItsThread(items, () -> takeFromCollectionHere(items, item, out));
    }

    private static void takeFromCollectionHere(Collection<Object> items, Object item, List<Removal> out) {
        if (!items.contains(item)) {
            return;
        }
        try {
            if (items.add(item) && !(items instanceof Set<?>)) {
                items.remove(item);
            }
        } catch (UnsupportedOperationException | IllegalStateException e) {
            return;
        }
        if (items.remove(item)) {
            out.add(new Removal.InCollection(items, item));
        }
    }

    static boolean isGameEntry(@Nullable Object key, @Nullable Object value) {
        if (key == null || value == null || !isGameClass(key) || !isGameClass(value)
                || CollectionParts.findNamespaceOf(key) != null) {
            return false;
        }
        IdentityHashMap<Object, String> out = Games.getNow().findOutContent();
        return !out.containsKey(key) && !out.containsKey(value);
    }

    private static boolean isGameClass(Object item) {
        Class<?> type = item.getClass();
        String name = type.getName();
        return !type.isHidden() && !type.isRecord() && GameNames.isGame(name);
    }

    @SuppressWarnings("NullAway")
    static void takeFromMap(Map<Object, Object> entries, @Nullable Object key, @Nullable Object value,
            List<Removal> out) {
        if (CollectionParts.takesNoPut(entries)) {
            return;
        }
        changeOnItsThread(entries, () -> {
            Object game = isGameEntry(key, value) ? null : Games.getNow().getTables().findGameDefault(entries, key);
            if (game != null && entries.replace(key, value, game)) {
                out.add(new Removal.InMapValue(entries, key, value, game));
            } else if (!isGameEntry(key, value) && entries.remove(key, value)) {
                out.add(new Removal.InMap(entries, key, value));
            } else if (Games.getNow().findOutContent().containsKey(key)) {
                LOGGER.debug("[Hotwire] a {} keeps a key that left the registries: the game's own entry {}, held {},"
                        + " with that value {}", entries.getClass().getName(), isGameEntry(key, value),
                        entries.containsKey(key), entries.containsValue(value));
            }
        });
    }

    static @Nullable Object findWrappedValue(Object value, String mod) {
        Class<?> shape = findShape(value.getClass());

        if (shape == Object.class || shape == Record.class) {
            return null;
        }
        Class<?> above = findGameClassAbove(value.getClass());
        Object inner = Lambdas.findWrapped(value, shape, mod);
        return inner == null || !shape.isInstance(inner) || (above != Object.class && !above.isInstance(inner))
                || inner instanceof Collection<?> || inner instanceof Map<?, ?>
                || !isGameOwn(inner.getClass())
                || mod.equals(Owners.findModOrShipper(inner.getClass())) ? null : inner;
    }

    static Set<Class<?>> findHoldersOfWrappers(Collection<Class<?>> theirs,
            Function<Collection<Class<?>>, List<Class<?>>> hidden) {
        Set<Class<?>> found = new HashSet<>();
        Set<Class<?>> untold = new HashSet<>();
        Set<String> lambdas = new HashSet<>();
        for (Class<?> type : theirs) {
            if (canWrap(type)) {
                addWithAbove(type, found);
            }
            Set<String> captures = Fields.findCaptures(type);
            if (captures == null) {
                untold.add(type);
            } else {
                lambdas.addAll(captures);
            }
        }
        for (String lambda : lambdas) {
            int split = lambda.indexOf('>');
            Class<?> kind = findLoaded(lambda.substring(0, split));
            Class<?> held = kind == null ? null : findLoaded(lambda.substring(split + 1));
            if (kind != null && held != null && (kind.isAssignableFrom(held) || Map.Entry.class.isAssignableFrom(held))) {
                addWithAbove(kind, found);
                found.add(Object.class);
            }
        }
        if (!untold.isEmpty()) {
            for (Class<?> type : hidden.apply(untold)) {
                if (canWrap(type)) {
                    addWithAbove(type, found);
                }
            }
        }
        return found;
    }

    private static @Nullable Class<?> findLoaded(String internalName) {
        String name = internalName.replace('/', '.');
        try {
            return name.startsWith("java.") ? Class.forName(name, false, ClassLoader.getPlatformClassLoader())
                    : Fields.findLoadedNamed(name);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    private static boolean canWrap(Class<?> type) {
        Class<?> shape = findShape(type);
        if (shape == Object.class || shape == Record.class) {
            return false;
        }
        for (FieldSlots.Slot field : Fields.getDeclared(type)) {
            if (!field.isStatic() && (Map.Entry.class.isAssignableFrom(field.getType())
                    || shape.isAssignableFrom(field.getType()))) {
                return true;
            }
        }
        return false;
    }

    static void addWithAbove(Class<?> type, Set<Class<?>> found) {
        for (Class<?> one = type; one != null && found.add(one); one = one.getSuperclass()) {
            for (Class<?> face : one.getInterfaces()) {
                addWithAbove(face, found);
            }
        }
    }

    private static Class<?> findShape(Class<?> type) {
        Class<?>[] faces = type.getInterfaces();
        return faces.length == 1 ? faces[0] : findGameClassAbove(type);
    }

    private static boolean isGameOwn(Class<?> type) {
        return Owners.isGameOwn(type);
    }

    private static Class<?> findGameClassAbove(Class<?> type) {
        Class<?> above = type;

        while (above != null && !Owners.isGameOwn(above) && Owners.findModOf(above) != null
                && !"minecraft".equals(Owners.findModOf(above))) {
            above = above.getSuperclass();
        }
        return above == null ? Object.class : above;
    }

    static void replaceInMap(Map<Object, Object> entries, Object key, Object value, Object inner,
            List<Removal> out) {
        changeOnItsThread(entries, () -> {
            if (entries.replace(key, value, inner)) {
                out.add(new Removal.InMapValue(entries, key, value, inner));
                LOGGER.info("[Hotwire] {} gave way to {} under {} in {}", value.getClass().getName(),
                        inner.getClass().getName(), key, entries.getClass().getName());
            }
        });
    }

    @SuppressWarnings("ReferenceEquality")
    static void replaceInArray(Object[] array, int index, Object item, Object standIn, List<Removal> out) {
        if (array[index] == item) {
            array[index] = standIn;
            out.add(new Removal.InArray(array, index, item, standIn));
        }
    }
}
