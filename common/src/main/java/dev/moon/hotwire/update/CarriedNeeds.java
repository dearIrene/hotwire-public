package dev.moon.hotwire.update;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

final class CarriedNeeds {
    private static final String CLASS_SUFFIX = ".class";

    private CarriedNeeds() {
    }

    static boolean isNeeded(Path user, Map<String, byte[]> carried, Map<String, byte[]> running) throws IOException {
        Set<String> classes = new HashSet<>();
        Stream.concat(carried.keySet().stream(), running.keySet().stream()).filter(name -> name.endsWith(CLASS_SUFFIX))
                .forEach(name -> classes.add(name.substring(0, name.length() - CLASS_SUFFIX.length())));
        Map<String, Set<String>> named = JarLinks.readOwnNamed(user, classes);
        if (named.isEmpty()) {
            return false;
        }
        BiPredicate<String, @Nullable String> guarded = JarGuards.lazily(user);
        return JarLinks.findMissing(named, classes, read(running), guarded) != null
                && JarLinks.findMissing(named, classes, read(carried), guarded) == null;
    }

    private static JarLinks.GameClassReader read(Map<String, byte[]> entries) {
        return new JarLinks.GameClassReader(name -> entries.get(name + CLASS_SUFFIX));
    }
}
