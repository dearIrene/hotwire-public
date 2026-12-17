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
    private static final String KEYS = "jar names 1";
    private static final String CLASS_SUFFIX = ".class";
    private static final String JAR_SUFFIX = ".jar";
    private static final int CLASS_ITEM = 7;
    private static volatile JarNames current = new JarNames(null);

    public record Names(Set<String> named, Set<String> withNested) {
    }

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
        Names names = this.find(jar);
        Set<String> all = nested ? names.withNested() : names.named();
        Set<String> found = new HashSet<>();

        if (of.size() < all.size()) {
            of.stream().filter(all::contains).forEach(found::add);
        } else {
            all.stream().filter(of::contains).forEach(found::add);
        }
        return found;
    }

    public Names find(Path jar) throws IOException {
        CacheStore records = this.store;
        CacheKey key = records == null ? null : findKey(jar);
        byte[] stored = records == null || key == null ? null : records.get(key, null);
        if (stored != null) {
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(stored))) {
                return new Names(readSet(in), readSet(in));
            } catch (IOException | IllegalArgumentException unreadable) {
            }
        }
        Names names = read(jar);
        if (records != null && key != null) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                JarScans.writeAll(out, names.named());
                JarScans.writeAll(out, names.withNested());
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

    private static CacheKey findKey(Path jar) throws IOException {
        CacheKey.Builder key = CacheKey.of(KEYS);
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            zip.stream().forEach(entry -> key.add(entry.getName()).add(entry.getSize()).add(entry.getCrc()));
        }
        return key.build();
    }

    static Names read(Path jar) throws IOException {
        Set<String> named = new HashSet<>();
        Set<String> own = new HashSet<>();
        Set<String> namedNested = new HashSet<>();
        Set<String> ownNested = new HashSet<>();

        JarWalk.walk(jar, (name, depth) -> name.endsWith(JAR_SUFFIX), new ZipBudget(), (name, depth, bytes) -> {
            if (name.endsWith(CLASS_SUFFIX)) {
                (depth == 0 ? own : ownNested).add(name.substring(0, name.length() - CLASS_SUFFIX.length()));
                try {
                    (depth == 0 ? named : namedNested).addAll(readClassesNamed(bytes.read()));
                } catch (RuntimeException unreadable) {
                }
            }
            return false;
        });
        Set<String> withNested = new HashSet<>(named);
        withNested.addAll(namedNested);
        withNested.removeAll(own);
        withNested.removeAll(ownNested);
        named.removeAll(own);
        return new Names(Set.copyOf(named), Set.copyOf(withNested));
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
