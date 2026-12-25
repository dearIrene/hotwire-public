package dev.moon.hotwire.jvm;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

public abstract class ClassMemo<T extends @Nullable Object> {
    private static final Object NONE = new Object();

    private static final int RECENT = 512;
    private static final @Nullable ClassLoader GAME = ClassMemo.class.getClassLoader();
    private static final ClassLoader PLATFORM = ClassLoader.getPlatformClassLoader();
    private static final ClassLoader APPLICATION = ClassLoader.getSystemClassLoader();

    private final ConcurrentHashMap<Class<?>, Object> kept = new ConcurrentHashMap<>();

    private final Map.@Nullable Entry<?, ?> @Nullable [] recent;
    private final ClassValue<T> others = new ClassValue<>() {
        @Override
        protected T computeValue(Class<?> type) {
            return ClassMemo.this.computeValue(type);
        }
    };

    protected ClassMemo() {
        this(false);
    }

    protected ClassMemo(boolean keepsRecent) {
        this.recent = keepsRecent ? new Map.Entry<?, ?>[RECENT] : null;
    }

    protected abstract T computeValue(Class<?> type);

    @SuppressWarnings("ReferenceEquality")
    public T get(Class<?> type) {
        Map.@Nullable Entry<?, ?>[] slots = this.recent;
        int slot = slots == null ? 0 : System.identityHashCode(type) & (RECENT - 1);
        Map.Entry<?, ?> last = slots == null ? null : slots[slot];
        if (last != null && last.getKey() == type) {
            return this.unmask(last.getValue());
        }
        Object known = this.kept.get(type);
        if (known != null) {
            if (slots != null) {
                slots[slot] = Map.entry(type, known);
            }
            return this.unmask(known);
        }
        if (!isForGood(type)) {
            return this.others.get(type);
        }

        T made = this.computeValue(type);
        Object masked = made == null ? NONE : made;
        Object was = this.kept.putIfAbsent(type, masked);
        Object stands = was == null ? masked : was;
        if (slots != null) {
            slots[slot] = Map.entry(type, stands);
        }
        return this.unmask(stands);
    }

    @SuppressWarnings({"unchecked", "NullAway", "ReferenceEquality"})
    private T unmask(Object held) {
        return held == NONE ? (T) null : (T) held;
    }

    @SuppressWarnings("ReferenceEquality")
    public static boolean isForGood(Class<?> type) {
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
