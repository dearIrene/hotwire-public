package dev.moon.hotwire.add;

import dev.moon.hotwire.redefine.LoadedChecks;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;

final class AskedAtStart {
    private static final int FIELD_REF = 9;
    private static final List<String> OUTSIDE = List.of("java/", "javax/", "jdk/", "net/minecraft/", "com/mojang/");

    record Found(String owner, String field) {
    }

    private AskedAtStart() {
    }

    static @Nullable Found find(Collection<Map<String, byte[]>> jars, Set<String> ids,
            Function<String, @Nullable Class<?>> loaded, Function<String, byte @Nullable []> original) {
        Set<String> owned = new HashSet<>();
        jars.forEach(jar -> owned.addAll(jar.keySet()));
        Map<String, Set<String>> read = new TreeMap<>();
        for (Map<String, byte[]> jar : jars) {
            for (byte[] bytes : jar.values()) {
                collectFieldReads(bytes, owned, read);
            }
        }
        for (Map.Entry<String, Set<String>> entry : read.entrySet()) {
            Class<?> type = loaded.apply(entry.getKey());
            if (type == null) {
                continue;
            }
            byte[] bytes = original.apply(entry.getKey());
            if (bytes == null) {
                continue;
            }
            for (Map.Entry<String, List<LoadedChecks.Ask>> asked : LoadedChecks.findAll(bytes).entrySet()) {
                if (!isAbout(asked.getKey(), ids, owned)) {
                    continue;
                }
                for (LoadedChecks.Ask one : asked.getValue()) {
                    if (entry.getValue().contains(one.field()) && isWithout(type, one.field())) {
                        return new Found(entry.getKey(), one.field());
                    }
                }
            }
        }
        return null;
    }

    static boolean isAbout(String key, Set<String> ids, Set<String> owned) {
        return key.startsWith(LoadedChecks.CLASS)
                ? owned.contains(key.substring(LoadedChecks.CLASS.length()).replace('.', '/'))
                : ids.contains(key);
    }

    static boolean isWithout(Class<?> type, String field) {
        try {
            for (Field one : type.getDeclaredFields()) {
                if (Modifier.isStatic(one.getModifiers())
                        && field.equals(one.getName() + Type.getDescriptor(one.getType()))) {
                    one.setAccessible(true);
                    Object value = one.get(null);
                    return value == null || Boolean.FALSE.equals(value);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return false;
        }
        return false;
    }

    private static void collectFieldReads(byte[] bytes, Set<String> owned, Map<String, Set<String>> into) {
        ClassReader reader = new ClassReader(bytes);
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            int offset = reader.getItem(i);
            if (offset <= 0 || reader.readByte(offset - 1) != FIELD_REF) {
                continue;
            }
            String owner = reader.readClass(offset, buffer);
            if (owned.contains(owner) || OUTSIDE.stream().anyMatch(owner::startsWith)) {
                continue;
            }
            int member = reader.getItem(reader.readUnsignedShort(offset + 2));
            into.computeIfAbsent(owner, key -> new HashSet<>())
                    .add(reader.readUTF8(member, buffer) + reader.readUTF8(member + 2, buffer));
        }
    }
}
