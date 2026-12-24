package dev.moon.hotwire.add;

import com.google.common.collect.ForwardingMap;
import dev.moon.hotwire.redefine.ArrivingClasses;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

final class ArrivingMods<M> extends ForwardingMap<String, M> {
    private static final StackWalker FRAMES = StackWalker.getInstance();
    private final Map<String, M> all;
    private final Set<M> arriving = ConcurrentHashMap.newKeySet();

    ArrivingMods(Map<String, M> all) {
        this.all = all;
    }

    void add(M mod) {
        this.arriving.add(mod);
    }

    @Override
    protected Map<String, M> delegate() {
        return this.all;
    }

    @Override
    public boolean containsKey(@Nullable Object id) {
        return this.get(id) != null;
    }

    @Override
    public @Nullable M get(@Nullable Object id) {
        M mod = this.all.get(id);
        return mod != null && this.arriving.contains(mod) && !ArrivingClasses.isIn() && !isAskedForIt() ? null : mod;
    }

    private static boolean isAskedForIt() {
        return ArrivingClasses.isStarting() || FRAMES.walk(frames -> frames.map(StackWalker.StackFrame::getClassName)
                .dropWhile(ArrivingMods.class.getName()::equals)
                .anyMatch(name -> name.startsWith("dev.moon.hotwire.") || ArrivingClasses.isArriving(name)));
    }
}
