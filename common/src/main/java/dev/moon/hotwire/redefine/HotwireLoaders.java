package dev.moon.hotwire.redefine;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import org.jspecify.annotations.Nullable;

public final class HotwireLoaders {
    private final Map<ClassLoader, Boolean> seeing = Collections.synchronizedMap(new WeakHashMap<>());

    @SuppressWarnings("ReferenceEquality")
    public boolean seesHotwire(@Nullable ClassLoader loader) {
        if (loader == null) {
            return false;
        }
        if (loader == Linker.class.getClassLoader()) {
            return true;
        }
        Boolean known = this.seeing.get(loader);
        if (known != null) {
            return known;
        }
        boolean sees;
        try {
            sees = Class.forName(Linker.class.getName(), false, loader) == Linker.class;
        } catch (ClassNotFoundException | LinkageError e) {
            sees = false;
        }
        this.seeing.put(loader, sees);
        return sees;
    }
}
