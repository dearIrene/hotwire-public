package dev.moon.hotwire.registration;

import dev.moon.hotwire.jvm.ClassPathIndex;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.seam.ClassKinds;
import dev.moon.hotwire.seam.Game;
import java.lang.ref.WeakReference;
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
import java.util.Optional;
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
    private final Function<Class<?>, @Nullable Collection<String>> fieldTypesOf;
    private final Function<String, @Nullable Class<?>> named;
    private final Predicate<String> listed;
    private @Nullable Map<Class<?>, List<Class<?>>> under;

    private final Map<Class<?>, Boolean> answers = new HashMap<>();
    private final Set<Class<?>> never = new HashSet<>();
    private int asked;
    private long nanos;
    private long listingNanos;

    private static final ClassValue<Optional<Set<String>>> FIELD_TYPES = new ClassValue<>() {
        @Override
        protected Optional<Set<String>> computeValue(Class<?> type) {
            return Optional.ofNullable(Fields.findInstanceTypes(type));
        }
    };

    ClosedTypes(Supplier<Class<?>[]> loaded) {
        this(loaded, Owners::findModOf, type -> ClassKinds.isClass(type, Game.ID | Game.KEY),
                ClosedTypes::findFieldTypes, Fields::findLoadedNamed, ClassPathIndex::isListed);
    }

    ClosedTypes(Supplier<Class<?>[]> loaded, Function<Class<?>, @Nullable String> ownerOf, Predicate<Class<?>> isId) {
        this(loaded, ownerOf, isId, type -> null, name -> null, name -> false);
    }

    ClosedTypes(Supplier<Class<?>[]> loaded, Function<Class<?>, @Nullable String> ownerOf, Predicate<Class<?>> isId,
            Function<Class<?>, @Nullable Collection<String>> fieldTypesOf, Function<String, @Nullable Class<?>> named,
            Predicate<String> listed) {
        this.loaded = loaded;
        this.ownerOf = ownerOf;
        this.isId = isId;
        this.fieldTypesOf = fieldTypesOf;
        this.named = named;
        this.listed = listed;
    }

    String describe() {
        return this.asked + " classes asked of in " + this.nanos / 1_000_000 + " ms, "
                + this.listingNanos / 1_000_000 + " ms of it listing the loaded classes";
    }

    private static @Nullable Collection<String> findFieldTypes(Class<?> type) {
        return ClassPathIndex.isActive() ? FIELD_TYPES.get(type).orElse(null) : null;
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
                Collection<String> types = this.fieldTypesOf.apply(at);
                if (types != null) {
                    for (String fieldType : types) {
                        if (!this.isClosedSignature(fieldType, question)) {
                            return false;
                        }
                    }
                } else if (!FieldSlots.isSetUp(at)) {
                    return false;
                } else {
                    for (Field field : at.getDeclaredFields()) {
                        if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive()
                                && !this.isClosedType(field.getGenericType(), question)) {
                            return false;
                        }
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

    private boolean isClosedSignature(String declared, Question question) {
        return this.isClosedAt(declared, new int[] {0}, question);
    }

    private boolean isClosedAt(String declared, int[] at, Question question) {
        char kind = declared.charAt(at[0]);
        if (kind == '[') {
            at[0]++;
            return this.isClosedAt(declared, at, question);
        }
        if (kind == 'T') {
            return this.markNever(null, question);
        }
        if (kind != 'L') {
            at[0]++;
            return true;
        }

        StringBuilder name = new StringBuilder();
        int arguments = -1;
        boolean parameterized = false;
        int index = at[0] + 1;
        while (declared.charAt(index) != ';') {
            char letter = declared.charAt(index);
            if (letter == '<') {
                parameterized = true;
                arguments = index + 1;
                index = skipArguments(declared, index);
            } else {
                if (letter == '.') {
                    arguments = -1;
                }
                name.append(letter == '/' ? '.' : letter == '.' ? '$' : letter);
                index++;
            }
        }
        at[0] = index + 1;
        Class<?> named = this.named.apply(name.toString());
        if (!parameterized) {
            return named != null ? this.isClosedType(named, question)
                    : this.listed.test(name.toString().replace('.', '/') + ".class") || this.markNever(null, question);
        }
        if (named == null || !this.isOfTheJdk(named)
                || !(Collection.class.isAssignableFrom(named) || Map.class.isAssignableFrom(named))) {
            return this.markNever(null, question);
        }
        for (int[] argument = {arguments}; arguments >= 0 && declared.charAt(argument[0]) != '>'; ) {
            char bound = declared.charAt(argument[0]);

            if (bound == '*' || bound == '-') {
                return this.isClosedType(Object.class, question);
            }
            if (bound == '+') {
                argument[0]++;
            }
            if (!this.isClosedAt(declared, argument, question)) {
                return false;
            }
        }
        return true;
    }

    private static int skipArguments(String declared, int open) {
        int depth = 0;
        for (int at = open; ; at++) {
            char letter = declared.charAt(at);
            if (letter == '<') {
                depth++;
            } else if (letter == '>' && --depth == 0) {
                return at + 1;
            }
        }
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

    @SuppressWarnings("ArrayRecordComponent")
    private record Under(Class<?>[] from, Map<Class<?>, List<Class<?>>> index) {
    }

    private static volatile WeakReference<@Nullable Under> lastUnder = new WeakReference<>(null);

    @SuppressWarnings("ReferenceEquality")
    private Map<Class<?>, List<Class<?>>> findUnder() {
        Map<Class<?>, List<Class<?>>> index = this.under;
        if (index == null) {
            long began = System.nanoTime();
            Class<?>[] all = this.loaded.get();
            Under last = lastUnder.get();
            if (last != null && last.from() == all) {
                index = last.index();
            } else {
                index = new HashMap<>();
                for (Class<?> one : all) {
                    Class<?> above = one.getSuperclass();
                    if (above != null && !this.isOfTheJdk(above)) {
                        index.computeIfAbsent(above, any -> new ArrayList<>()).add(one);
                    }
                }
                lastUnder = new WeakReference<>(new Under(all, index));
            }
            this.under = index;
            this.listingNanos = System.nanoTime() - began;
        }
        return index;
    }
}
