package dev.moon.hotwire.registration;

import dev.moon.hotwire.jvm.LoadedClassList;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;

record LoadedClasses(Map<String, Class<?>> byName, Map<String, Set<String>> used,
        Map<String, List<Class<?>>> classesOf, int scanned) {
    static final String NESTED = "nested:";

    record Kind(String internal, @Nullable String mod, @Nullable String group) {
    }

    static Kind makeKind(Class<?> type) {
        String mod = Owners.findModOf(type);
        String shipper = mod == null && Owners.isNestedLibrary(type)
                ? Owners.findShippedBy(type) : null;

        return new Kind(Type.getInternalName(type).intern(), mod, mod != null ? mod
                : shipper != null ? NESTED + shipper : null);
    }

    static LoadedClasses scan(Instrumentation instrumentation, Collection<String> mods,
            BiFunction<Class<?>, String, Set<String>> usedBy) {
        Class<?>[] all = LoadedClassList.of(instrumentation);

        Set<String> wanted = Set.copyOf(mods);
        Map<String, Class<?>> loaded = HashMap.newHashMap(all.length);
        Map<String, Set<String>> used = new HashMap<>();
        Map<String, List<Class<?>>> classesOf = new HashMap<>();
        int scanned = 0;
        for (Class<?> type : all) {
            Kind kind = !isRead(type) ? null : Owners.findScanned(type, LoadedClasses::makeKind);
            if (kind == null) {
                continue;
            }
            scanned++;
            loaded.put(kind.internal(), type);
            if (kind.group() != null) {
                classesOf.computeIfAbsent(kind.group(), any -> new ArrayList<>()).add(type);
            }
            if (kind.mod() != null && wanted.contains(kind.mod())) {
                used.computeIfAbsent(kind.mod(), any -> new HashSet<>()).addAll(usedBy.apply(type, kind.internal()));
            }
        }
        return new LoadedClasses(loaded, used, classesOf, scanned);
    }

    static int countScanned(Class<?>[] all) {
        int scanned = 0;
        for (Class<?> type : all) {
            if (isRead(type)) {
                scanned++;
            }
        }
        return scanned;
    }

    private static boolean isRead(Class<?> type) {
        return !type.isArray() && !type.isPrimitive() && !type.isHidden();
    }
}
