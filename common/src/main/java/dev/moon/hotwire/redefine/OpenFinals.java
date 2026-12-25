package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.PoolStarts;
import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OpenFinals {
    private static final Logger LOGGER = LoggerFactory.getLogger(OpenFinals.class);

    private static final Map<String, Set<String>> MET = new ConcurrentHashMap<>();

    private static final Map<String, Set<String>> OPENED = new ConcurrentHashMap<>();
    private static volatile @Nullable Path file;
    private static volatile boolean unsaved;

    private OpenFinals() {
    }

    public static void readFrom(Path list) {
        file = list;
        try {
            for (String line : Files.exists(list) ? Files.readAllLines(list) : List.<String>of()) {
                int end = line.indexOf(' ');
                if (end > 0) {
                    MET.computeIfAbsent(line.substring(0, end), owner -> ConcurrentHashMap.newKeySet())
                            .add(line.substring(end + 1));
                }
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("[Hotwire] no finals are opened from {}: {}", list, e.toString());
        }
    }

    public static void meet(Class<?> owner, String field) {
        boolean plain = field.indexOf('[') < 0 && (!field.endsWith(";") || field.endsWith("Ljava/lang/String;"));
        if (plain && !owner.isInterface() && !Serializable.class.isAssignableFrom(owner)
                && MET.computeIfAbsent(owner.getName().replace('.', '/'), name -> ConcurrentHashMap.newKeySet())
                        .add(field)) {
            unsaved = true;
        }
    }

    public static synchronized void save() {
        Path list = file;
        if (!unsaved || list == null) {
            return;
        }
        unsaved = false;
        Set<String> lines = new TreeSet<>();
        MET.forEach((owner, fields) -> fields.forEach(field -> lines.add(owner + " " + field)));
        try {
            Files.createDirectories(list.getParent());
            Files.write(list, lines);
        } catch (IOException e) {
            LOGGER.debug("[Hotwire] {} was not written: {}", list, e.toString());
        }
    }

    static byte @Nullable [] open(String internalName, byte[] bytes, boolean loaded) {
        Set<String> wanted = (loaded ? OPENED : MET).get(internalName);
        if (wanted == null) {
            return null;
        }

        Set<String> cleared = new TreeSet<>();
        byte[] opened = null;
        int[] starts = PoolStarts.take(bytes);
        try {
            int at = starts[0];
            if ((PoolStarts.readShort(bytes, at) & Opcodes.ACC_INTERFACE) != 0) {
                return null;
            }
            int field = at + 8 + 2 * PoolStarts.readShort(bytes, at + 6);
            int left = PoolStarts.readShort(bytes, field);
            field += 2;
            for (; left > 0; left--) {
                int access = PoolStarts.readShort(bytes, field);
                int shut = Opcodes.ACC_STATIC | Opcodes.ACC_FINAL;
                if ((access & shut) == shut && (access & Opcodes.ACC_ENUM) == 0) {
                    String key = PoolStarts.readText(bytes, starts[PoolStarts.readShort(bytes, field + 2)])
                            + PoolStarts.readText(bytes, starts[PoolStarts.readShort(bytes, field + 4)]);
                    if (wanted.contains(key)) {
                        opened = opened == null ? bytes.clone() : opened;
                        opened[field + 1] = (byte) (access & ~Opcodes.ACC_FINAL);
                        cleared.add(key);
                    }
                }
                field = OpenGameClasses.skipAttributes(bytes, field + 6);
            }
        } finally {
            PoolStarts.giveBack(starts);
        }
        if (opened != null && !loaded) {
            OPENED.put(internalName, cleared);
        }
        return opened;
    }
}
