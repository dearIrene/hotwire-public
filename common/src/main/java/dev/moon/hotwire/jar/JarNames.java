package dev.moon.hotwire.jar;

import dev.moon.hotwire.cache.CacheKey;
import dev.moon.hotwire.cache.CacheStore;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;

public final class JarNames {
    private static final String KEYS = "jar names 2";
    private static final String CLASS_SUFFIX = ".class";
    private static final String JAR_SUFFIX = ".jar";
    private static final int CLASS_ITEM = 7;
    private static volatile JarNames current = new JarNames(null);

    private final @Nullable CacheStore store;

    public JarNames(@Nullable CacheStore store) {
        this.store = store;
    }

    public static JarNames get() {
        return current;
    }

    public static void open(CacheStore store) {
        current = new JarNames(store);
    }

    public Set<String> findNamedOf(Path jar, Set<String> of, boolean nested) throws IOException {
        Set<String> all = this.find(jar, nested);
        Set<String> found = new HashSet<>();

        if (of.size() < all.size()) {
            of.stream().filter(all::contains).forEach(found::add);
        } else {
            all.stream().filter(of::contains).forEach(found::add);
        }
        return found;
    }

    private Set<String> find(Path jar, boolean nested) throws IOException {
        CacheStore records = this.store;
        CacheKey key = records == null ? null : findKey(jar, nested);
        byte[] stored = records == null || key == null ? null : records.get(key, null);
        if (stored != null) {
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(stored))) {
                return readSet(in);
            } catch (IOException | IllegalArgumentException unreadable) {
            }
        }
        Set<String> names = read(jar, nested);
        if (records != null && key != null) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                JarScans.writeAll(out, names);
            }
            records.put(key, bytes.toByteArray(), null);
        }
        return names;
    }

    public void flush() {
        CacheStore records = this.store;
        if (records != null) {
            records.flush();
        }
    }

    private static CacheKey findKey(Path jar, boolean nested) throws IOException {
        CacheKey.Builder key = CacheKey.of(nested ? KEYS + " with nested" : KEYS);
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            zip.stream().forEach(entry -> key.add(entry.getName()).add(entry.getSize()).add(entry.getCrc()));
        }
        return key.build();
    }

    static Set<String> read(Path jar, boolean nested) throws IOException {
        Set<String> named = new HashSet<>();
        Set<String> own = new HashSet<>();

        JarWalk.walk(jar, (name, depth) -> nested && name.endsWith(JAR_SUFFIX), new ZipBudget(),
                (name, depth, bytes) -> {
                    if (name.endsWith(CLASS_SUFFIX)) {
                        own.add(name.substring(0, name.length() - CLASS_SUFFIX.length()));
                        try {
                            named.addAll(readClassesNamed(bytes.read()));
                        } catch (RuntimeException unreadable) {
                        }
                    }
                    return false;
                });
        named.removeAll(own);
        return named;
    }

    public static Set<String> readClassesNamed(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        char[] buffer = new char[reader.getMaxStringLength()];
        Set<String> named = new HashSet<>();
        for (int item = 1; item < reader.getItemCount(); item++) {
            int at = reader.getItem(item);
            if (at > 0 && bytes[at - 1] == CLASS_ITEM) {
                named.add(reader.readUTF8(at, buffer));
            }
        }
        return named;
    }

    private static Set<String> readSet(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0) {
            throw new IllegalArgumentException("a count below nothing");
        }
        Set<String> names = HashSet.newHashSet(count);
        for (int i = 0; i < count; i++) {
            names.add(in.readUTF());
        }
        return names;
    }
}
