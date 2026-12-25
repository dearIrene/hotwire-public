package dev.moon.hotwire.redefine;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

public final class ClassArrivals {
    private static final int MOST = 4096;
    private static final @Nullable ClassLoader GAME = ClassArrivals.class.getClassLoader();
    private final Queue<NewClass> arrived = new ConcurrentLinkedQueue<>();
    private final AtomicInteger count = new AtomicInteger();

    private List<NewClass> unsettled = new ArrayList<>();
    private volatile boolean listening;

    private record NewClass(String binaryName, @Nullable WeakReference<ClassLoader> elsewhere) {
    }

    private final Predicate<String> loaded;
    private final Function<ClassLoader, Class<?>[]> classesOf;

    ClassArrivals(Predicate<String> loaded, Function<ClassLoader, Class<?>[]> classesOf) {
        this.loaded = loaded;
        this.classesOf = classesOf;
    }

    @SuppressWarnings("ReferenceEquality")
    public void note(String internalName, ClassLoader loader) {
        if (!this.listening) {
            return;
        }
        if (this.count.incrementAndGet() > MOST) {
            this.listening = false;
            this.arrived.clear();
            return;
        }
        this.arrived.add(new NewClass(internalName.replace('/', '.'),
                loader == GAME ? null : new WeakReference<>(loader)));
    }

    public synchronized void listen() {
        this.arrived.clear();
        this.unsettled = new ArrayList<>();
        this.count.set(0);
        this.listening = true;
    }

    public synchronized @Nullable List<Class<?>> take() {
        if (!this.listening) {
            return null;
        }
        List<Class<?>> found = new ArrayList<>();
        IdentityHashMap<ClassLoader, Map<String, Class<?>>> listed = new IdentityHashMap<>();
        List<NewClass> again = this.unsettled;
        this.unsettled = new ArrayList<>();
        again.forEach(defined -> this.addFound(defined, found, null, listed));
        for (NewClass defined = this.arrived.poll(); defined != null; defined = this.arrived.poll()) {
            this.count.decrementAndGet();
            this.addFound(defined, found, this.unsettled, listed);
        }
        return found;
    }

    public synchronized @Nullable List<Class<?>> peek() {
        if (!this.listening) {
            return null;
        }
        List<Class<?>> found = new ArrayList<>();
        IdentityHashMap<ClassLoader, Map<String, Class<?>>> listed = new IdentityHashMap<>();
        this.unsettled.forEach(defined -> this.addFound(defined, found, null, listed));
        this.arrived.forEach(defined -> this.addFound(defined, found, null, listed));

        return this.listening ? found : null;
    }

    private void addFound(NewClass defined, List<Class<?>> found, @Nullable List<NewClass> later,
            IdentityHashMap<ClassLoader, Map<String, Class<?>>> listed) {
        if (defined.elsewhere() != null) {
            ClassLoader loader = defined.elsewhere().get();
            Class<?> type = loader == null ? null
                    : listed.computeIfAbsent(loader, this::listByName).get(defined.binaryName());
            if (type != null) {
                found.add(type);
            } else if (loader != null && later != null) {
                later.add(defined);
            }
            return;
        }

        if (!this.loaded.test(defined.binaryName())) {
            if (later != null) {
                later.add(defined);
            }
            return;
        }
        try {
            found.add(Class.forName(defined.binaryName(), false, GAME));
        } catch (ClassNotFoundException | LinkageError e) {
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private Map<String, Class<?>> listByName(ClassLoader loader) {
        Map<String, Class<?>> named = new HashMap<>();
        for (Class<?> type : this.classesOf.apply(loader)) {
            if (type.getClassLoader() == loader) {
                named.put(type.getName(), type);
            }
        }
        return named;
    }
}
