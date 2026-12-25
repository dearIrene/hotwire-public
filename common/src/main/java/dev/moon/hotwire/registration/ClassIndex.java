package dev.moon.hotwire.registration;

import com.google.common.collect.ImmutableMultimap;
import dev.moon.hotwire.jvm.ClassMemo;
import dev.moon.hotwire.jvm.LoadedClassList;
import dev.moon.hotwire.redefine.ClassArrivals;
import dev.moon.hotwire.redefine.FieldSlots;
import java.lang.instrument.Instrumentation;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

final class ClassIndex {
    static final String NESTED = "nested:";

    private static final String NOBODY = "";
    private static final ClassLoader PLATFORM = ClassLoader.getPlatformClassLoader();

    private static final class Group {
        private final List<Class<?>> classes = new ArrayList<>();

        private final List<Class<?>> holding = new ArrayList<>();

        private final Set<String> used = new HashSet<>();
        private int read;
    }

    private final Instrumentation instrumentation;
    private final ClassArrivals arrivals;
    private final Function<String, @Nullable Class<?>> findLoaded;
    private final Function<Class<?>, Set<String>> usedBy;
    private final Map<String, Group> groups = new HashMap<>();

    private final Map<String, List<Class<?>>> nested = new HashMap<>();

    private final List<WeakReference<Class<?>>> passing = new ArrayList<>();
    private final Set<Class<?>> ofCollections = Collections.newSetFromMap(new WeakHashMap<>());

    private int learned = -1;

    private @Nullable List<Class<?>> fresh;

    ClassIndex(Instrumentation instrumentation, ClassArrivals arrivals,
            Function<String, @Nullable Class<?>> findLoaded, Function<Class<?>, Set<String>> usedBy) {
        this.instrumentation = instrumentation;
        this.arrivals = arrivals;
        this.findLoaded = findLoaded;
        this.usedBy = usedBy;
    }

    synchronized void catchUp() {
        int jars = Owners.countLearned();
        List<Class<?>> came = jars == this.learned ? this.arrivals.take() : null;
        if (came == null) {
            this.learned = jars;
            this.groups.clear();
            this.nested.clear();
            this.passing.clear();
            this.ofCollections.clear();
            this.fresh = null;

            this.arrivals.listen();
            came = Arrays.asList(LoadedClassList.of(this.instrumentation));
        } else if (this.fresh != null) {
            this.fresh.addAll(came);
        }
        came.forEach(this::add);
    }

    private void add(Class<?> type) {
        if (type.isArray() || type.isPrimitive() || type.isHidden()) {
            return;
        }
        if (isCollection(type)) {
            ElementTakes.addWithAbove(type, this.ofCollections);
        }
        ClassLoader loader = type.getClassLoader();
        if (loader == null || loader.equals(PLATFORM)) {
            return;
        }
        if (!ClassMemo.isForGood(type)) {
            this.passing.add(new WeakReference<>(type));
            return;
        }
        String group = findGroupOf(type);
        Group of = this.groups.computeIfAbsent(group, any -> new Group());
        if (!group.equals(NOBODY)) {
            of.classes.add(type);
        }
        String nestedMod = findUnownedNested(type);
        if (nestedMod != null) {
            this.nested.computeIfAbsent(nestedMod, any -> new ArrayList<>()).add(type);
        }
        if (FieldSlots.countStatics(type) != 0) {
            of.holding.add(type);
        }
    }

    private static String findGroupOf(Class<?> type) {
        String mod = Owners.findModOf(type);
        String shipper = mod == null && Owners.isNestedLibrary(type) ? Owners.findShippedBy(type) : null;
        return mod != null ? mod : shipper != null ? NESTED + shipper : NOBODY;
    }

    private static @Nullable String findUnownedNested(Class<?> type) {
        return Owners.findModOf(type) == null ? Owners.findNestedModOf(type) : null;
    }

    private static boolean isCollection(Class<?> type) {
        return Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type)
                || ImmutableMultimap.class.isAssignableFrom(type);
    }

    synchronized boolean canHoldCollection(Class<?> declared) {
        return declared.isArray() || isCollection(declared) || this.ofCollections.contains(declared);
    }

    public @Nullable Class<?> find(String internalName) {
        return this.findLoaded.apply(internalName);
    }

    public synchronized Collection<String> getGroups() {
        return List.copyOf(this.groups.keySet());
    }

    public synchronized List<Class<?>> getClassesOf(String group) {
        Group of = this.groups.get(group);
        List<Class<?>> found = of == null ? new ArrayList<>() : new ArrayList<>(of.classes);
        this.getPassing().stream().filter(type -> group.equals(findGroupOf(type))).forEach(found::add);
        return found;
    }

    synchronized List<Class<?>> getLoadedOf(String mod) {
        this.catchUp();
        List<Class<?>> found = this.getClassesOf(mod);
        found.addAll(this.nested.getOrDefault(mod, List.of()));
        this.getPassing().stream().filter(type -> mod.equals(findUnownedNested(type))).forEach(found::add);
        return found;
    }

    public synchronized Set<String> getUsedBy(String mod) {
        Group of = this.groups.get(mod);
        if (of == null) {
            return Set.of();
        }
        for (; of.read < of.classes.size(); of.read++) {
            of.used.addAll(this.usedBy.apply(of.classes.get(of.read)));
        }
        return of.used;
    }

    synchronized List<Class<?>> findHolding(Predicate<Class<?>> others) {
        List<Class<?>> found = new ArrayList<>();
        for (Group of : this.groups.values()) {
            if (!of.holding.isEmpty() && others.test(of.holding.getFirst())) {
                found.addAll(of.holding);
            }
        }
        this.getPassing().stream().filter(others).forEach(found::add);
        return found;
    }

    synchronized Collection<Class<?>> getKeepers(Class<?> type) {
        this.catchUp();
        String group = findGroupOf(type);
        Group of = group.equals(NOBODY) ? null : this.groups.get(group);
        return of == null ? List.of() : List.copyOf(of.holding);
    }

    List<Class<?>> findHiddenIn(Collection<Class<?>> hosts) {
        List<Class<?>> found = new ArrayList<>();
        for (Class<?> type : LoadedClassList.of(this.instrumentation)) {
            if (type.isHidden() && hosts.contains(type.getNestHost())) {
                found.add(type);
            }
        }
        return found;
    }

    synchronized @Nullable List<Class<?>> takeNew() {
        List<Class<?>> came = this.fresh;
        this.fresh = new ArrayList<>();
        return came;
    }

    private List<Class<?>> getPassing() {
        return this.passing.stream().<@Nullable Class<?>>map(WeakReference::get).filter(Objects::nonNull).toList();
    }
}
