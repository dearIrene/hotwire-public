package dev.moon.hotwire.update;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class CarriedNeeds {
    private static final Logger LOGGER = LoggerFactory.getLogger(CarriedNeeds.class);
    private static final String CLASS_SUFFIX = ".class";

    private CarriedNeeds() {
    }

    static List<Path> findNeeded(List<Path> users, Map<String, List<Path>> carried,
            Function<Path, Map<String, byte[]>> entriesOf, Function<String, Map<String, byte[]>> runningOf)
            throws IOException {
        Map<Path, Map<String, byte[]>> copies = new LinkedHashMap<>();
        Map<Path, Set<String>> classesOf = new HashMap<>();
        Set<String> all = new HashSet<>();
        for (List<Path> list : carried.values()) {
            for (Path copy : list) {
                Map<String, byte[]> entries = entriesOf.apply(copy);
                Set<String> classes = readClassNames(entries);
                copies.put(copy, entries);
                classesOf.put(copy, classes);
                all.addAll(classes);
            }
        }
        Map<Path, Map<String, Set<String>>> namedBy = new LinkedHashMap<>();
        for (Path user : users) {
            namedBy.put(user, JarLinks.readOwnNamed(user, all));
        }
        List<Path> needed = new ArrayList<>();
        for (Map.Entry<String, List<Path>> library : carried.entrySet()) {
            Path found = findNeededCopy(library.getKey(), library.getValue(), namedBy, copies, classesOf, runningOf);
            if (found != null) {
                needed.add(found);
            }
        }
        return needed;
    }

    private static @Nullable Path findNeededCopy(String id, List<Path> copies,
            Map<Path, Map<String, Set<String>>> namedBy, Map<Path, Map<String, byte[]>> entriesOf,
            Map<Path, Set<String>> classesOf, Function<String, Map<String, byte[]>> runningOf) {
        Map<String, byte[]> running = null;
        for (Path copy : copies) {
            Set<String> classes = classesOf.getOrDefault(copy, Set.of());
            Map<String, byte[]> entries = entriesOf.getOrDefault(copy, Map.of());
            for (Map.Entry<Path, Map<String, Set<String>>> user : namedBy.entrySet()) {
                Map<String, Set<String>> named = new HashMap<>();
                user.getValue().forEach((owner, members) -> {
                    if (classes.contains(owner)) {
                        named.put(owner, members);
                    }
                });
                if (named.isEmpty()) {
                    continue;
                }
                if (running == null) {
                    running = runningOf.apply(id);
                }

                if (running.isEmpty()) {
                    return null;
                }
                BiPredicate<String, @Nullable String> guarded = JarGuards.lazily(user.getKey());
                if (JarLinks.findMissing(named, classes, read(running), guarded) != null
                        && JarLinks.findMissing(named, classes, read(entries), guarded) == null) {
                    LOGGER.info("[Hotwire] {} needs the copy of {} it carries over the one the game runs",
                            user.getKey().getFileName(), id);
                    return copy;
                }
            }
        }
        return null;
    }

    private static Set<String> readClassNames(Map<String, byte[]> entries) {
        Set<String> classes = new HashSet<>();
        for (String name : entries.keySet()) {
            if (name.endsWith(CLASS_SUFFIX)) {
                classes.add(name.substring(0, name.length() - CLASS_SUFFIX.length()));
            }
        }
        return classes;
    }

    private static JarLinks.GameClassReader read(Map<String, byte[]> entries) {
        return new JarLinks.GameClassReader(name -> entries.get(name + CLASS_SUFFIX));
    }
}
