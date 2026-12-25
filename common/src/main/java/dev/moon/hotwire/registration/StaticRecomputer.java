package dev.moon.hotwire.registration;

import com.google.common.collect.Sets;
import dev.moon.hotwire.concurrent.Parallel;
import dev.moon.hotwire.jvm.LoadedClassList;
import dev.moon.hotwire.rebuild.ConstantPools;
import dev.moon.hotwire.redefine.ClassRebuilder;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.InitialValues;
import dev.moon.hotwire.redefine.KeptStatics;
import dev.moon.hotwire.redefine.LoadedClassBytes;
import dev.moon.hotwire.redefine.RebuildException;
import dev.moon.hotwire.redefine.StaticRecomputation;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class StaticRecomputer {
    private static final Logger LOGGER = LoggerFactory.getLogger(StaticRecomputer.class);

    private static final int MOST_READERS_FOLLOWED = 32;
    private static final int MOST_STEPS_DOWN = 16;
    private final Map<Set<String>, Scan> scans = new HashMap<>();

    record Recomputation(FieldSlots.Slot field, @Nullable Object holder, Object old, Object made) {
    }

    interface Writer {
        void write(FieldSlots.Slot field, @Nullable Object holder, @Nullable Object value)
                throws IllegalAccessException;
    }

    private final ClassRebuilder rebuilder;
    private final Function<Class<?>, @Nullable String> lambdaOwner;
    private final Function<String, List<String>> generatedBy;

    StaticRecomputer(ClassRebuilder rebuilder, Function<Class<?>, @Nullable String> lambdaOwner,
            Function<String, List<String>> generatedBy) {
        this.rebuilder = rebuilder;
        this.lambdaOwner = lambdaOwner;
        this.generatedBy = generatedBy;
    }

    List<Recomputation> recompute(String mod, Set<String> targets, Function<String, @Nullable Class<?>> loaded,
            Predicate<Class<?>> others, Writer writer) {
        List<Recomputation> made = new ArrayList<>();

        Set<Object> replaced = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<String> generated = Set.copyOf(this.generatedBy.apply(mod));
        for (String target : targets) {
            Class<?> owner = loaded.apply(target);
            if (owner == null || !others.test(owner)) {
                continue;
            }
            byte[] launched = this.rebuilder.launchBytes(target);
            List<String> keys = launched == null ? List.of() : StaticRecomputation.findMadeWith(launched, mod);

            List<String> overwritten = launched == null ? List.of()
                    : StaticRecomputation.findOverwrittenBy(launched, mod);
            if (!overwritten.isEmpty()) {
                List<String> both = new ArrayList<>(keys);
                overwritten.stream().filter(key -> !both.contains(key)).forEach(both::add);
                keys = both;
            }

            byte[] running = keys.isEmpty() ? null : this.rebuilder.getLoadedBytes().findKnown(owner);
            if (running == null) {
                continue;
            }
            for (String key : keys) {
                FieldSlots.Slot field = Fields.getDeclared(owner).stream()
                        .filter(one -> key.equals(one.getName() + one.getType().descriptorString())).findFirst()
                        .orElse(null);
                if (field == null || Collection.class.isAssignableFrom(field.getType())
                        || Map.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                try {
                    Object old = field.get(null);
                    boolean mine = overwritten.contains(key);
                    if (old == null || (!mine && !this.reaches(old, mod, replaced, generated))) {
                        continue;
                    }
                    Object now = InitialValues.ofStatic(owner, running, field.getName(),
                            field.getType().descriptorString()).orElse(null);
                    if (now != null && old instanceof Enum<?>) {
                        made.addAll(this.giveFields(old, now, mod, replaced, generated, writer));
                    } else if (now != null) {
                        writer.write(field, null, now);
                        made.add(new Recomputation(field, null, old, now));
                        replaced.add(old);
                        this.clearCachesBuiltFrom(owner, field.getName());
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    LOGGER.warn("[Hotwire] {}.{} keeps what {} made of it: {}", owner.getName(), field.getName(), mod,
                            e.toString());
                }
            }
        }
        return made;
    }

    void clearCachesBuiltFrom(Class<?> owner, String field) {
        byte[] running = this.rebuilder.getLoadedBytes().findKnown(owner);
        if (running == null) {
            return;
        }
        for (String name : StaticRecomputation.findCachesBuiltFrom(running, field)) {
            for (FieldSlots.Slot cache : Fields.getDeclared(owner)) {
                if (!cache.getName().equals(name) || !Map.class.isAssignableFrom(cache.getType())) {
                    continue;
                }
                try {
                    if (cache.get(null) instanceof Map<?, ?> map) {
                        LOGGER.info("[Hotwire] {}.{} emptied of {} built from {}", owner.getName(), name, map.size(),
                                field);
                        map.clear();
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    LOGGER.warn("[Hotwire] {}.{} keeps what it built from {}: {}", owner.getName(), name, field,
                            e.toString());
                }
            }
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private List<Recomputation> giveFields(Object constant, Object fresh, String mod, Set<Object> replaced,
            Set<String> generated, Writer writer) throws IllegalAccessException {
        List<Recomputation> given = new ArrayList<>();
        for (FieldSlots.Slot field : Fields.getReferenceFields(constant.getClass(), false)) {
            Object old = field.get(constant);
            Object now = field.get(fresh);

            if (old != null && now != null && old != now && !(old instanceof Collection<?>)
                    && !(old instanceof Map<?, ?>) && this.reaches(old, mod, replaced, generated)) {
                writer.write(field, constant, now);
                given.add(new Recomputation(field, constant, old, now));
                replaced.add(old);
            }
        }
        return given;
    }

    List<Class<?>> findHolders(Set<String> statics, @Nullable ConstantPools pools, Instrumentation instrumentation,
            Predicate<Class<?>> initialized) {
        return this.findHolders(statics, pools, instrumentation, initialized, Set.of());
    }

    List<Class<?>> findHolders(Set<String> statics, @Nullable ConstantPools pools, Instrumentation instrumentation,
            Predicate<Class<?>> initialized, Set<String> rebuilt) {
        List<Class<?>> holders = new ArrayList<>();
        if (pools == null || statics.isEmpty()) {
            return holders;
        }
        ClassLoader game = StaticRecomputer.class.getClassLoader();
        Set<Class<?>> known = new HashSet<>();
        Set<String> names = statics;
        StringBuilder steps = new StringBuilder();
        List<Class<?>> classes = Arrays.<Class<?>>stream(LoadedClassList.of(instrumentation))
                .filter(type -> Objects.equals(type.getClassLoader(), game) && !type.isHidden() && !type.isArray())
                .toList();
        Predicate<Class<?>> passing = type -> !rebuilt.isEmpty() && rebuilt.contains(Type.getInternalName(type));

        Set<Set<String>> askedSets = new HashSet<>();
        for (int depth = 0; depth < 6 && !names.isEmpty() && askedSets.add(names); depth++) {
            long began = System.nanoTime();
            Set<String> asked = names;
            Scan scan = this.scans.computeIfAbsent(asked, any -> new Scan());
            List<Class<?>> unread = classes.stream().filter(type -> !scan.looked.contains(type)).toList();
            long listed = System.nanoTime();
            List<Class<?>> naming = depth == 0 ? findNaming(unread, asked, pools) : findCalling(unread, asked, pools);
            long scanned = System.nanoTime();
            unread.stream().filter(passing.negate()).forEach(scan.looked::add);
            List<Class<?>> staying = naming.stream().filter(passing.negate()).toList();
            scan.readers.addAll(staying);
            if (!staying.isEmpty()) {
                scan.handing = this.findHandedOn(scan.readers, asked);
            }
            scan.readers.stream().filter(initialized).filter(known::add).forEach(holders::add);
            names = staying.size() == naming.size() ? scan.handing
                    : this.findHandedOn(Sets.union(Set.copyOf(scan.readers), Set.copyOf(naming)), asked);
            steps.append(depth == 0 ? "" : "; ").append(asked.size()).append(" asked of ").append(unread.size())
                    .append(", ").append(naming.size()).append(" naming, ").append(names.size())
                    .append(" handed on, ").append((listed - began) / 1_000_000).append('+')
                    .append((scanned - listed) / 1_000_000).append('+')
                    .append((System.nanoTime() - scanned) / 1_000_000).append(" ms");
        }
        LOGGER.debug("[Hotwire] the classes naming statics made again, by depth: {}", steps);
        return holders;
    }

    private static List<Class<?>> findNaming(List<Class<?>> among, Set<String> fields, ConstantPools pools) {
        Map<String, Set<String>> byOwner = new HashMap<>();
        for (String field : fields) {
            int at = field.lastIndexOf('.');
            byOwner.computeIfAbsent(field.substring(0, at), any -> new HashSet<>()).add(field.substring(at + 1));
        }
        ConstantPools.Asked asked = pools.ask(byOwner);
        return Parallel.filter(among, type -> pools.namesField(type, asked));
    }

    private static List<Class<?>> findCalling(List<Class<?>> among, Set<String> methods, ConstantPools pools) {
        Set<String> owners = new HashSet<>();
        methods.forEach(name -> owners.add(name.substring(0, name.lastIndexOf('.'))));
        Set<String> loadedNames = new HashSet<>();
        owners.forEach(owner -> loadedNames.add(owner.replace('/', '.')));
        return Parallel.filter(among, type -> pools.names(type, owners::contains,
                loaded -> loadedNames.contains(loaded.getName())) && pools.getMembers(type).stream()
                .anyMatch(member -> methods.contains(member[0] + "." + member[1])));
    }

    Set<Field> findKept(Set<Field> tables, Map<String, byte[]> mixed, @Nullable ConstantPools pools,
            Instrumentation instrumentation) throws RebuildException {
        List<Class<?>> classes = Arrays.<Class<?>>stream(LoadedClassList.of(instrumentation)).filter(type ->
                !type.isArray() && !type.isHidden() && type.getClassLoader() != null
                        && !Objects.equals(type.getClassLoader(), ClassLoader.getPlatformClassLoader())).toList();
        Set<String> open = new HashSet<>();
        tables.stream().filter(field -> !Modifier.isPrivate(field.getModifiers())).forEach(field ->
                open.add(Type.getInternalName(field.getDeclaringClass()) + "." + field.getName()));
        List<Class<?>> naming = open.isEmpty() || pools == null ? List.of() : findNaming(classes, open, pools);
        Set<Class<?>> above = new HashSet<>();
        classes.forEach(type -> above.add(type.getSuperclass()));
        LoadedClassBytes loaded = this.rebuilder.getLoadedBytes();
        Set<Field> kept = new HashSet<>();
        for (Field field : tables) {
            Class<?> owner = field.getDeclaringClass();
            boolean closed = Modifier.isPrivate(field.getModifiers());

            if (!closed && (pools == null || owner.isInterface() || above.contains(owner))) {
                continue;
            }
            String outer = owner.getName().split("\\$", 2)[0];
            List<Class<?>> readers = closed ? classes.stream().filter(type -> type.getName().equals(outer)
                    || type.getName().startsWith(outer + "$")).toList() : naming;
            loaded.read(readers.stream().filter(type -> loaded.findKnown(type) == null).toList(), new ArrayList<>());
            List<byte @Nullable []> codes = new ArrayList<>(mixed.values());
            codes.addAll(this.rebuilder.getMixedNow());
            for (Class<?> reader : readers) {
                codes.add(this.rebuilder.findLaunchBytes(Type.getInternalName(reader)));
            }
            if (readers.stream().allMatch(type -> isKept(loaded.findKnown(type), field))
                    && codes.stream().allMatch(bytes -> bytes == null || isKept(bytes, field))) {
                kept.add(field);
            }
        }
        return kept;
    }

    private static boolean isKept(byte @Nullable [] bytes, Field field) {
        return bytes != null
                && KeptStatics.isKept(bytes, Type.getInternalName(field.getDeclaringClass()), field.getName());
    }

    private static final class Scan {
        private final Set<Class<?>> looked = new HashSet<>();
        private final List<Class<?>> readers = new ArrayList<>();
        private Set<String> handing = Set.of();
    }

    private Set<String> findHandedOn(Collection<Class<?>> readers, Set<String> names) {
        if (readers.size() > MOST_READERS_FOLLOWED) {
            return Set.of();
        }

        LoadedClassBytes loaded = this.rebuilder.getLoadedBytes();
        try {
            loaded.read(readers.stream().filter(reader -> loaded.findKnown(reader) == null).toList(),
                    new ArrayList<>());
        } catch (RebuildException e) {
        }
        Set<String> handing = new HashSet<>();
        for (Class<?> reader : readers) {
            byte[] bytes = loaded.findKnown(reader);
            if (bytes != null) {
                handing.addAll(StaticRecomputation.findMethodsHandingOn(bytes, names));
            }
        }
        return handing;
    }

    @SuppressWarnings("ReferenceEquality")
    static String findNameRead(Recomputation one) {
        FieldSlots.Slot named = one.field();
        if (one.holder() instanceof Enum<?> constant) {
            for (FieldSlots.Slot field : Fields.getReferenceFields(constant.getDeclaringClass(), true)) {
                try {
                    if (field.get(null) == constant) {
                        named = field;
                    }
                } catch (IllegalAccessException e) {
                }
            }
        }
        return Type.getInternalName(named.getDeclaringClass()) + "." + named.getName();
    }

    private boolean reaches(Object start, String mod, Set<Object> replaced, Set<String> generated) {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Object> step = List.of(start);
        for (int depth = 0; depth < MOST_STEPS_DOWN && !step.isEmpty() && seen.size() < 2000; depth++) {
            List<Object> next = new ArrayList<>();
            for (Object one : step) {
                Class<?> type = one.getClass();
                if (!seen.add(one) || (type.isArray() && !(one instanceof Object[]))) {
                    continue;
                }
                if (replaced.contains(one) || generated.contains(type.getName())
                        || mod.equals(Owners.findModOf(type))
                        || (type.isHidden() && mod.equals(this.lambdaOwner.apply(type)))) {
                    return true;
                }
                if (one instanceof Collection<?> || one instanceof Map<?, ?>) {
                    addItems(next, one);
                } else if (one instanceof Object[] array && array.length < 1000) {
                    for (Object item : array) {
                        addIfObject(next, item);
                    }
                } else if (!type.getName().startsWith("java.lang.")) {
                    for (FieldSlots.Slot field : Fields.getReferenceFields(type, false)) {
                        try {
                            addIfObject(next, field.get(one));
                        } catch (IllegalAccessException e) {
                        }
                    }
                }
            }
            step = next;
        }
        return false;
    }

    private static void addItems(List<Object> next, Object container) {
        try {
            if (container instanceof Collection<?> items && items.size() < 1000) {
                items.forEach(item -> addIfObject(next, item));
            } else if (container instanceof Map<?, ?> map && map.size() < 1000) {
                map.forEach((key, value) -> {
                    addIfObject(next, key);
                    addIfObject(next, value);
                });
            }
        } catch (RuntimeException e) {
        }
    }

    private static void addIfObject(List<Object> next, @Nullable Object value) {
        if (value != null && !(value instanceof String) && !(value instanceof Number) && !(value instanceof Enum<?>)) {
            next.add(value);
        }
    }
}
