package dev.moon.hotwire.registration;

import dev.moon.hotwire.jvm.ClassMemo;
import dev.moon.hotwire.seam.Games;
import org.jspecify.annotations.Nullable;

final class ClassKinds {
    private static final ClassMemo<Integer> BITS = new ClassMemo<>() {
        @Override
        protected Integer computeValue(Class<?> type) {
            return Games.getNow().findBitsOf(type);
        }
    };

    private ClassKinds() {
    }

    static boolean is(@Nullable Object value, int bit) {
        return value != null && (BITS.get(value.getClass()) & bit) != 0;
    }

    static boolean isClass(@Nullable Class<?> type, int bit) {
        return type != null && (BITS.get(type) & bit) != 0;
    }

    static @Nullable String findNamespaceOf(@Nullable Object named, int bits) {
        return named != null && is(named, bits) ? Games.getNow().findNamespaceOf(named) : null;
    }
}
