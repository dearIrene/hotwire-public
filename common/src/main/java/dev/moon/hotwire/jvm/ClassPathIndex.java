package dev.moon.hotwire.jvm;

import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;

public final class ClassPathIndex implements Function<String, @Nullable URL>, AutoCloseable {
    private static final String CLASS = ".class";
    private static final String META = "META-INF/";
    private static final int JAR_BITS = 16;

    private static final long HASH_MASK = (1L << 47) - 1;

    private static volatile @Nullable ClassPathIndex active;

    private static final List<Consumer<Path>> LEAVING = new CopyOnWriteArrayList<>();

    private final long[] keys;
    private final @Nullable OpenJar[] jars;

    private final @Nullable JarFile[] readers;
    private final List<String> samples;

    private record OpenJar(Path path, @Nullable JarFile file, String base, boolean own) {
        JarFile open() {
            return Objects.requireNonNull(this.file);
        }
    }

    private ClassPathIndex(long[] keys, @Nullable OpenJar[] jars, List<String> samples) {
        this.keys = keys;
        this.jars = jars;
        this.readers = new JarFile[jars.length];
        this.samples = samples;
    }

    public static ClassPathIndex of(URL[] path) {
        List<OpenJar> opened = new ArrayList<>();
        List<URL> urls = new ArrayList<>();
        for (URL url : path) {
            OpenJar jar = opened.size() < (1 << JAR_BITS) ? open(url) : null;
            if (jar == null) {
                break;
            }
            opened.add(jar);
            urls.add(url);
        }

        Queue<ZipNames> readers = new ConcurrentLinkedQueue<>();
        Listed[] found = IntStream.range(0, opened.size()).parallel().mapToObj(number -> {
            ZipNames reader = readers.poll();
            ZipNames used = reader != null ? reader : new ZipNames();
            try {
                return list(opened.get(number), number, used);
            } finally {
                readers.add(used);
            }
        }).toArray(Listed[]::new);
        readers.forEach(ZipNames::close);
        int count = opened.size();
        for (int number = 0; number < opened.size(); number++) {
            int says = found[number].manifestSays();
            boolean silent = says >= 0 && (says & ZipNames.NAMES_MORE) == 0;
            if (!silent && namesMore(opened.get(number), urls.get(number))) {
                count = number + 1;
                break;
            }
        }
        for (int number = count; number < opened.size(); number++) {
            closeOwn(opened.get(number));
        }
        List<OpenJar> listed = opened.subList(0, count);
        long[] keys = Arrays.stream(found, 0, count).flatMapToLong(each -> Arrays.stream(each.keys())).toArray();
        Arrays.parallelSort(keys);
        List<String> samples = new ArrayList<>();
        for (int number = 0; number < count; number++) {
            String sample = found[number].sample();
            if (sample != null) {
                samples.add(sample);
            }
        }
        return new ClassPathIndex(keys, listed.toArray(OpenJar[]::new), samples);
    }

    @SuppressWarnings("ArrayRecordComponent")
    private record Listed(long[] keys, @Nullable String sample, int manifestSays) {
    }

    private static @Nullable OpenJar open(URL url) {
        if (!url.getProtocol().equals("file")) {
            return null;
        }
        try {
            Path path = Path.of(url.toURI());
            if (!Files.isRegularFile(path)) {
                return null;
            }

            return new OpenJar(path.toAbsolutePath().normalize(), new JarFile(path.toFile(), false, ZipFile.OPEN_READ,
                    JarFile.runtimeVersion()), "jar:" + url + "!/", true);
        } catch (URISyntaxException | IOException | RuntimeException e) {
            return null;
        }
    }

    private static boolean namesMore(OpenJar jar, URL url) {
        try {
            ZipEntry entry = jar.open().getEntry(JarFile.MANIFEST_NAME);
            if (entry == null) {
                return false;
            }
            try (InputStream in = jar.open().getInputStream(entry)) {
                if (!mentionsClassPath(in)) {
                    return false;
                }
            }
            Manifest manifest = jar.open().getManifest();
            String named = manifest == null ? null : manifest.getMainAttributes().getValue("Class-Path");
            if (named == null) {
                return false;
            }
            for (String one : Pattern.compile("\\s+").splitAsStream(named.trim()).toList()) {
                URI more = url.toURI().resolve(one);
                if (!"file".equals(more.getScheme()) || Files.exists(Path.of(more))) {
                    return true;
                }
            }
            return false;
        } catch (IOException | URISyntaxException | RuntimeException e) {
            return true;
        }
    }

    static boolean mentionsClassPath(InputStream in) throws IOException {
        byte[] buffer = new byte[1024];
        int matched = 0;
        for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
            matched = ZipNames.scanForClassPath(buffer, 0, read, matched);
            if (matched < 0) {
                return true;
            }
        }
        return false;
    }

    private static Listed list(OpenJar jar, int number, ZipNames reader) {
        JarFile file = jar.open();
        Keys keys = new Keys(number);
        boolean read;
        try {
            read = reader.read(jar.path(), keys, true);
        } catch (IOException | RuntimeException e) {
            read = false;
        }
        int says = read ? reader.getManifestSays() : ZipNames.UNKNOWN;
        if (read && ((says >= 0 && (says & ZipNames.HAS_VERSIONS) == 0) || !file.isMultiRelease())) {
            return new Listed(keys.toArray(), keys.first, says);
        }
        long[] listed = file.versionedStream().map(ZipEntry::getName)

                .map(name -> name.endsWith("/") ? name.substring(0, name.length() - 1) : name)
                .filter(ClassPathIndex::isAnswered).mapToLong(name -> (hash(name) << JAR_BITS) | number).toArray();
        String sample = file.versionedStream().map(ZipEntry::getName).filter(ClassPathIndex::isAnswered).findFirst()
                .orElse(null);
        return new Listed(listed, sample, says);
    }

    private static final class Keys implements ZipNames.Names {
        private final int number;
        private long[] keys = new long[256];
        private int count;
        private @Nullable String first;

        Keys(int number) {
            this.number = number;
        }

        @Override
        public void accept(byte[] bytes, int start, int length) {
            int end = start + length;

            if (end > start && bytes[end - 1] == '/') {
                end--;
            }
            if (!isAnswered(bytes, start, end)) {
                return;
            }
            if (this.first == null && end == start + length) {
                this.first = new String(bytes, start, length, StandardCharsets.ISO_8859_1);
            }
            if (this.count == this.keys.length) {
                this.keys = Arrays.copyOf(this.keys, this.count * 2);
            }
            long hash = 0xcbf29ce484222325L;
            for (int at = start; at < end; at++) {
                hash = (hash ^ bytes[at]) * 0x100000001b3L;
            }
            this.keys[this.count++] = (((hash ^ (hash >>> 29)) & HASH_MASK) << JAR_BITS) | this.number;
        }

        long[] toArray() {
            return Arrays.copyOf(this.keys, this.count);
        }
    }

    private static boolean isAnswered(byte[] bytes, int start, int end) {
        if (end - start < CLASS.length() || !startsWith(bytes, end - CLASS.length(), end, CLASS)
                || startsWith(bytes, start, end, META)) {
            return false;
        }
        for (int at = start; at < end; at++) {
            byte letter = bytes[at];
            if ((letter < 'a' || letter > 'z') && (letter < 'A' || letter > 'Z') && (letter < '0' || letter > '9')
                    && letter != '/' && letter != '$' && letter != '_' && letter != '.' && letter != '-') {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWith(byte[] bytes, int start, int end, String prefix) {
        if (end - start < prefix.length()) {
            return false;
        }
        for (int at = 0; at < prefix.length(); at++) {
            if (bytes[start + at] != prefix.charAt(at)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAnswered(String name) {
        if (!name.endsWith(CLASS) || name.startsWith(META)) {
            return false;
        }
        for (int at = 0; at < name.length(); at++) {
            char letter = name.charAt(at);
            if ((letter < 'a' || letter > 'z') && (letter < 'A' || letter > 'Z') && (letter < '0' || letter > '9')
                    && letter != '/' && letter != '$' && letter != '_' && letter != '.' && letter != '-') {
                return false;
            }
        }
        return true;
    }

    private static long hash(String name) {
        long hash = 0xcbf29ce484222325L;
        for (int at = 0; at < name.length(); at++) {
            hash = (hash ^ name.charAt(at)) * 0x100000001b3L;
        }
        return (hash ^ (hash >>> 29)) & HASH_MASK;
    }

    @Override
    public @Nullable URL apply(@Nullable String name) {
        if (name == null || !isAnswered(name)) {
            return null;
        }
        int at = this.find(hash(name));
        if (at < 0) {
            return null;
        }
        OpenJar jar = this.jars[(int) (this.keys[at] & ((1 << JAR_BITS) - 1))];
        try {
            JarFile file = jar == null ? null : jar.file();
            JarEntry entry = file == null ? null : file.getJarEntry(name);
            if (jar == null || file == null || entry == null) {
                return null;
            }

            boolean versioned = file.isMultiRelease();
            return versioned && entry.isDirectory() ? null
                    : URI.create(jar.base() + (versioned ? entry.getRealName() : name)).toURL();
        } catch (RuntimeException | MalformedURLException e) {
            return null;
        }
    }

    private int find(long hash) {
        int low = 0;
        int high = this.keys.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (this.keys[middle] >>> JAR_BITS < hash) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low < this.keys.length && this.keys[low] >>> JAR_BITS == hash ? low : -1;
    }

    public boolean isAbsent(@Nullable String name) {
        return name != null && isAnswered(name) && this.find(hash(name)) < 0;
    }

    public static @Nullable Path findJarWithSame(String name, byte[] bytes) {
        ClassPathIndex index = active;
        if (index == null || !isAnswered(name)) {
            return null;
        }
        int at = index.find(hash(name));
        OpenJar jar = at < 0 ? null : index.jars[(int) (index.keys[at] & ((1 << JAR_BITS) - 1))];
        try {
            JarFile file = jar == null ? null : jar.file();
            JarEntry entry = file == null ? null : file.getJarEntry(name);
            if (jar == null || entry == null || entry.getSize() != bytes.length) {
                return null;
            }
            CRC32 sum = new CRC32();
            sum.update(bytes);
            return sum.getValue() == entry.getCrc() ? jar.path() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static boolean isActive() {
        return active != null;
    }

    public static boolean isListed(String name) {
        return findJarOf(name) != null;
    }

    public static @Nullable Path findJarOf(String name) {
        ClassPathIndex index = active;
        if (index == null || !isAnswered(name)) {
            return null;
        }
        int at = index.find(hash(name));
        OpenJar jar = at < 0 ? null : index.jars[(int) (index.keys[at] & ((1 << JAR_BITS) - 1))];
        try {
            JarFile file = jar == null ? null : jar.file();
            return jar != null && file != null && file.getJarEntry(name) != null ? jar.path() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static @Nullable ZipEntry findListed(String name, Path from) {
        ClassPathIndex index = active;
        if (index == null || !isAnswered(name)) {
            return null;
        }
        int at = index.find(hash(name));
        OpenJar jar = at < 0 ? null : index.jars[(int) (index.keys[at] & ((1 << JAR_BITS) - 1))];
        try {
            JarFile file = jar == null || !jar.path().equals(from) ? null : jar.file();
            return file == null ? null : file.getJarEntry(name);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static byte @Nullable [] read(String name, Path from) {
        ClassPathIndex index = active;
        if (index == null) {
            return null;
        }
        int at = index.find(hash(name));
        int number = at < 0 ? -1 : (int) (index.keys[at] & ((1 << JAR_BITS) - 1));
        OpenJar jar = number < 0 ? null : index.jars[number];
        if (jar == null || jar.file() == null || !jar.path().equals(from)) {
            return null;
        }
        try {
            JarFile file = index.findReader(number, jar);
            if (file == null) {
                return null;
            }
            JarEntry entry = file.getJarEntry(name);
            if (entry == null) {
                return null;
            }

            long size = entry.getSize();
            if (size < 0 || size > Integer.MAX_VALUE) {
                return null;
            }
            try (InputStream in = file.getInputStream(entry)) {
                byte[] bytes = new byte[(int) size];
                return in.readNBytes(bytes, 0, bytes.length) == bytes.length && in.read() < 0 ? bytes : null;
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private synchronized @Nullable JarFile findReader(int number, OpenJar jar) throws IOException {
        if (!jar.equals(this.jars[number])) {
            return null;
        }
        JarFile reader = this.readers[number];
        if (reader == null) {
            reader = new JarFile(jar.path().toFile(), false, ZipFile.OPEN_READ, JarFile.runtimeVersion());
            this.readers[number] = reader;
        }
        return reader;
    }

    private void closeReader(int number) {
        JarFile reader = this.readers[number];
        this.readers[number] = null;
        if (reader != null) {
            try {
                reader.close();
            } catch (IOException e) {
            }
        }
    }

    public static List<String> listClasses(Path jar) {
        List<String> names = new ArrayList<>();

        try (JarFile file = new JarFile(jar.toFile(), false, ZipFile.OPEN_READ, JarFile.runtimeVersion())) {
            file.versionedStream().map(JarEntry::getName)
                    .filter(name -> name.endsWith(".class") && !name.startsWith("META-INF/"))
                    .forEach(name -> names.add(name.substring(0, name.length() - ".class".length())));
        } catch (IOException e) {
        }
        return names;
    }

    public static void onLeaving(Consumer<Path> listener) {
        LEAVING.add(listener);
    }

    public static void drop(Path jar) {
        ClassPathIndex index = active;
        if (index == null) {
            return;
        }
        Path wanted = jar.toAbsolutePath().normalize();
        LEAVING.forEach(listener -> listener.accept(wanted));
        synchronized (index) {
            for (int number = 0; number < index.jars.length; number++) {
                OpenJar listed = index.jars[number];
                if (listed != null && listed.path().equals(wanted)) {
                    index.jars[number] = null;
                    index.closeReader(number);
                    closeOwn(listed);
                }
            }
        }
    }

    private static void closeOwn(OpenJar jar) {
        JarFile file = jar.file();
        if (jar.own() && file != null) {
            try {
                file.close();
            } catch (IOException e) {
            }
        }
    }

    public synchronized void useFiles(Function<Path, @Nullable JarFile> loaders) {
        for (int number = 0; number < this.jars.length; number++) {
            OpenJar jar = this.jars[number];
            if (jar != null && jar.own()) {
                this.jars[number] = new OpenJar(jar.path(), loaders.apply(jar.path()), jar.base(), false);
                closeOwn(jar);
            }
        }
    }

    @Override
    public synchronized void close() {
        for (int number = 0; number < this.jars.length; number++) {
            OpenJar jar = this.jars[number];
            this.jars[number] = null;
            this.closeReader(number);
            if (jar != null) {
                closeOwn(jar);
            }
        }
    }

    public void activate() {
        active = this;
    }

    public int countJars() {
        return this.jars.length;
    }

    public int countNames() {
        return this.keys.length;
    }

    public List<String> getSamples() {
        return this.samples;
    }
}
