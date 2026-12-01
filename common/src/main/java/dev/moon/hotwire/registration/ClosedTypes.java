package dev.moon.hotwire.registration;

import dev.moon.hotwire.seam.ClassKinds;
import dev.moon.hotwire.seam.Game;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

final class ClosedTypes {
    private static final int MOST = 2_000;
    private static final Set<Class<?>> PLAIN = Set.of(String.class, Integer.class, Long.class, Short.class,
            Byte.class, Character.class, Boolean.class, Double.class, Float.class);

    private final Supplier<Class<?>[]> loaded;
    private final Function<Class<?>, @Nullable String> ownerOf;
    private final Predicate<Class<?>> isId;
    private @Nullable Map<Class<?>, List<Class<?>>> under;

    private final Map<Class<?>, Boolean> answers = new HashMap<>();
    private final Set<Class<?>> never = new HashSet<>();
    private int asked;
    private long nanos;

    ClosedTypes(Supplier<Class<?>[]> loaded) {
        this(loaded, Owners::findModOf, type -> ClassKinds.isClass(type, Game.ID | Game.KEY));
    }

    ClosedTypes(Supplier<Class<?>[]> loaded, Function<Class<?>, @Nullable String> ownerOf, Predicate<Class<?>> isId) {
        this.loaded = loaded;
        this.ownerOf = ownerOf;
        this.isId = isId;
    }

    String describe() {
        return this.asked + " classes asked of in " + this.nanos / 1_000_000 + " ms";
    }

    boolean isClosed(Class<?> type) {
        Boolean known = this.answers.get(type);
        if (known == null) {
            long began = System.nanoTime();
            known = this.ask(type);
            this.answers.put(type, known);
            this.asked++;
            this.nanos += System.nanoTime() - began;
        }
        return known;
    }

    private boolean ask(Class<?> type) {
        if (type.isHidden() || type.isArray() || type.isInterface() || this.isOfTheJdk(type)) {
            return false;
        }
        Question question = new Question(this.ownerOf.apply(type));

        return this.hasClosedFields(type, question);
    }

    private static final class Question {
        final @Nullable String mod;
        final Set<Class<?>> seen = new HashSet<>();
        final ArrayDeque<Class<?>> path = new ArrayDeque<>();

        Question(@Nullable String mod) {
            this.mod = mod;
        }
    }

    private boolean isOfTheJdk(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        return loader == null || loader.equals(ClassLoader.getPlatformClassLoader());
    }

    private boolean hasClosedFields(Class<?> type, Question question) {
        if (this.never.contains(type)) {
            return false;
        }
        if (!question.seen.add(type)) {
            return true;
        }
        String owner = this.ownerOf.apply(type);
        if (question.seen.size() > MOST || (owner != null && !owner.equals(question.mod))) {
            return false;
        }
        if (type.isHidden() || this.isId.test(type)) {
            return this.markNever(type, question);
        }
        question.path.push(type);
        try {
            for (Class<?> at = type; at != null && !this.isOfTheJdk(at); at = at.getSuperclass()) {
                for (Field field : at.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive()
                            && !this.isClosedType(field.getGenericType(), question)) {
                        return false;
                    }
                }
                Class<?> above = at.getSuperclass();

                if (above != null && !above.equals(Object.class) && !above.equals(Enum.class)
                        && !above.equals(Record.class) && this.isOfTheJdk(above)) {
                    return this.markNever(type, question);
                }
            }
            return true;
        } catch (LinkageError | RuntimeException e) {
            return this.markNever(type, question);
        } finally {
            question.path.pop();
        }
    }

    private boolean markNever(@Nullable Class<?> type, Question question) {
        if (type != null) {
            this.never.add(type);
        }
        this.never.addAll(question.path);
        return false;
    }

    private boolean isClosedType(Type type, Question question) {
        if (type instanceof Class<?> plain) {
            if (plain.isPrimitive() || PLAIN.contains(plain)) {
                return true;
            }
            if (plain.isArray()) {
                return this.isClosedType(plain.getComponentType(), question);
            }
            if (plain.isInterface() || this.isOfTheJdk(plain)) {
                return this.markNever(null, question);
            }
            return this.isClosedWithThoseUnder(plain, question);
        }
        if (type instanceof ParameterizedType made) {
            if (!(made.getRawType() instanceof Class<?> raw) || !this.isOfTheJdk(raw)
                    || !(Collection.class.isAssignableFrom(raw) || Map.class.isAssignableFrom(raw))) {
                return this.markNever(null, question);
            }
            return this.isEachClosed(made.getActualTypeArguments(), question);
        }
        if (type instanceof WildcardType wild) {
            return this.isEachClosed(wild.getUpperBounds(), question);
        }
        if (type instanceof GenericArrayType array) {
            return this.isClosedType(array.getGenericComponentType(), question);
        }
        return this.markNever(null, question);
    }

    private boolean isEachClosed(Type[] types, Question question) {
        for (Type one : types) {
            if (!this.isClosedType(one, question)) {
                return false;
            }
        }
        return true;
    }

    private boolean isClosedWithThoseUnder(Class<?> type, Question question) {
        List<Class<?>> all = new ArrayList<>();
        all.add(type);
        Map<Class<?>, List<Class<?>>> index = this.findUnder();
        for (int at = 0; at < all.size(); at++) {
            if (all.size() > MOST) {
                return false;
            }
            all.addAll(index.getOrDefault(all.get(at), List.of()));
        }
        for (Class<?> one : all) {
            if (!this.hasClosedFields(one, question)) {
                return false;
            }
        }
        return true;
    }

    private Map<Class<?>, List<Class<?>>> findUnder() {
        Map<Class<?>, List<Class<?>>> index = this.under;
        if (index == null) {
            index = new HashMap<>();
            for (Class<?> one : this.loaded.get()) {
                Class<?> above = one.getSuperclass();
                if (above != null && !above.equals(Object.class)) {
                    index.computeIfAbsent(above, any -> new ArrayList<>()).add(one);
                }
            }
            this.under = index;
        }
        return index;
    }
}
