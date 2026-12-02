package dev.moon.hotwire.jvm;

import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

public abstract class ClassMemo<T extends @Nullable Object> {
    private static final Object NONE = new Object();
    private static final @Nullable ClassLoader GAME = ClassMemo.class.getClassLoader();
    private static final ClassLoader PLATFORM = ClassLoader.getPlatformClassLoader();
    private static final ClassLoader APPLICATION = ClassLoader.getSystemClassLoader();

    private final ConcurrentHashMap<Class<?>, Object> kept = new ConcurrentHashMap<>();
    private final ClassValue<T> others = new ClassValue<>() {
        @Override
        protected T computeValue(Class<?> type) {
            return ClassMemo.this.computeValue(type);
        }
    };

    protected abstract T computeValue(Class<?> type);

    public T get(Class<?> type) {
        Object known = this.kept.get(type);
        if (known != null) {
            return this.unmask(known);
        }
        if (!isForGood(type)) {
            return this.others.get(type);
        }

        T made = this.computeValue(type);
        Object was = this.kept.putIfAbsent(type, made == null ? NONE : made);
        return was == null ? made : this.unmask(was);
    }

    @SuppressWarnings({"unchecked", "NullAway", "ReferenceEquality"})
    private T unmask(Object held) {
        return held == NONE ? (T) null : (T) held;
    }

    @SuppressWarnings("ReferenceEquality")
    static boolean isForGood(Class<?> type) {
        Class<?> element = type;
        while (element.isArray()) {
            element = element.getComponentType();
        }
        if (element.isHidden() && !element.getName().contains("$$Lambda")) {
            return false;
        }
        ClassLoader loader = element.getClassLoader();
        return loader == null || loader == GAME || loader == PLATFORM || loader == APPLICATION;
    }
}
