package dev.moon.hotwire.jvm;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ClassPathListing {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClassPathListing.class);
    private static final String VERSIONED = "META-INF/versions/";

    private static final @Nullable MethodHandle LOADER_PATH = findLoaderPath();
    private static final @Nullable Supplier<URL[]> SEARCH_PATH = findSearchPath();

    private static final @Nullable MethodHandle PATH_LENGTH = findPathLength();
    private static final String CLASS = ".class";

    private static final long[] JDK = findJdkPackages();

    private record Built(@Nullable Listing listing, int forLength) {
    }

    private static volatile Built built = new Built(null, -1);

    private static final AtomicBoolean MAKING = new AtomicBoolean();
    private static final Object MADE = new Object();
    private static final long MOST_WAIT = 2_000_000_000L;

    private static @Nullable JarFile @Nullable [] opened;

    static final class Listing {
        final long[] hashes;
        final int[] firstJar;
        final Path[] jars;

        Listing(long[] hashes, int[] firstJar, Path[] jars) {
            this.hashes = hashes;
            this.firstJar = firstJar;
            this.jars = jars;
        }

        int size() {
            return this.hashes.length;
        }

        boolean lists(String file) {
            return Arrays.binarySearch(this.hashes, hash(file)) >= 0;
        }

        int findFirstJar(String file) {
            int row = Arrays.binarySearch(this.hashes, hash(file));
            return row < 0 ? -1 : this.firstJar[row];
        }
    }

    private ClassPathListing() {
    }

    public static boolean canHave(String file) {
        if (isJdkPackage(file, file.lastIndexOf('/'))) {
            return true;
        }
        Listing known = findListed();
        return known == null || Arrays.binarySearch(known.hashes, hash(file)) >= 0;
    }

    public static boolean canHaveClass(String name, int length) {
        if (isJdkPackage(name, name.lastIndexOf('/', length - 1))) {
            return true;
        }
        Listing known = findListed();
        return known == null || Arrays.binarySearch(known.hashes, hash(name, length, CLASS)) >= 0;
    }

    public static boolean canHaveClass(byte[] name, int length) {
        int slash = length - 1;
        while (slash >= 0 && name[slash] != '/') {
            slash--;
        }
        if (Arrays.binarySearch(JDK, hash(name, Math.max(slash, 0), "")) >= 0) {
            return true;
        }
        Listing known = findListed();
        return known == null || Arrays.binarySearch(known.hashes, hash(name, length, CLASS)) >= 0;
    }

    public static boolean isUnlistable() {
        if (SEARCH_PATH == null) {
            return true;
        }
        Built known = built;
        return known.listing() == null && known.forLength() >= 0 && !MAKING.get();
    }

    private static boolean isJdkPackage(String name, int slash) {
        return Arrays.binarySearch(JDK, hash(name, Math.max(slash, 0), "")) >= 0;
    }

    public static @Nullable Path findFirstJar(String file) {
        Listing known = findListed();
        if (known == null) {
            return null;
        }
        long[] hashes = known.hashes;
        long hash = hash(file);
        int row = Arrays.binarySearch(hashes, hash);
        if (row < 0 || (row > 0 && hashes[row - 1] == hash) || (row + 1 < hashes.length && hashes[row + 1] == hash)) {
            return null;
        }
        int jar = known.firstJar[row];
        return jar >= 0 && hasEntry(known, jar, file) ? known.jars[jar] : null;
    }

    private static synchronized boolean hasEntry(Listing known, int at, String file) {
        @Nullable JarFile @Nullable [] was = opened;
        @Nullable JarFile[] open;
        if (was == null || was.length != known.jars.length) {
            open = new JarFile[known.jars.length];
            opened = open;
        } else {
            open = was;
        }
        try {
            JarFile jar = open[at];
            if (jar == null) {
                jar = new JarFile(known.jars[at].toFile(), true, ZipFile.OPEN_READ, Runtime.version());
                open[at] = jar;
            }
            return jar.getEntry(file) != null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static long hash(String name) {
        return hash(name, name.length(), "");
    }

    private static long hash(byte[] name, int length, String more) {
        long hash = 0xcbf29ce484222325L;
        for (int at = 0; at < length; at++) {
            hash = (hash ^ name[at]) * 0x100000001b3L;
        }
        for (int at = 0; at < more.length(); at++) {
            hash = (hash ^ more.charAt(at)) * 0x100000001b3L;
        }
        return hash;
    }

    private static long hash(String name, int length, String more) {
        long hash = 0xcbf29ce484222325L;
        for (int at = 0; at < length; at++) {
            hash = (hash ^ name.charAt(at)) * 0x100000001b3L;
        }
        for (int at = 0; at < more.length(); at++) {
            hash = (hash ^ more.charAt(at)) * 0x100000001b3L;
        }
        return hash;
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    private static @Nullable Listing findListed() {
        Supplier<URL[]> searchPath = SEARCH_PATH;
        if (searchPath == null) {
            return null;
        }
        Built known = built;
        URL[] path;
        try {
            MethodHandle length = PATH_LENGTH;
            if (length != null && (int) length.invokeExact() == known.forLength()) {
                return known.listing();
            }
            path = searchPath.get();
        } catch (RuntimeException e) {
            return null;
        } catch (Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
        if (path.length == known.forLength()) {
            return known.listing();
        }
        if (!MAKING.compareAndSet(false, true)) {
            return waitForListing(path.length);
        }
        try {
            Listing made = read(path);
            built = new Built(made, path.length);
            LOGGER.debug("[Hotwire] the class path's listing: {}", made == null
                    ? "none, its loader answers for every class (" + path.length + " entries)"
                    : made.size() + " class files in " + path.length + " entries");
            return made;
        } finally {
            MAKING.set(false);
            synchronized (MADE) {
                MADE.notifyAll();
            }
        }
    }

    private static @Nullable Listing waitForListing(int length) {
        long until = System.nanoTime() + MOST_WAIT;
        synchronized (MADE) {
            while (MAKING.get() && built.forLength() != length) {
                long left = until - System.nanoTime();
                if (left <= 0) {
                    return null;
                }
                try {
                    MADE.wait(Math.max(1, left / 1_000_000));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
        Built known = built;
        return known.forLength() == length ? known.listing() : null;
    }

    private static Listing makeListing(Firsts names, URL[] path) {
        long[] sorted = names.findHashes();
        Arrays.sort(sorted);
        int[] firstJar = new int[sorted.length];
        for (int row = 0; row < sorted.length; row++) {
            firstJar[row] = names.find(sorted[row]);
        }
        Path[] files = new Path[path.length];
        for (int jar = 0; jar < path.length; jar++) {
            try {
                files[jar] = Path.of(path[jar].toURI());
            } catch (URISyntaxException | IllegalArgumentException e) {
                files[jar] = Path.of("");
            }
        }
        return new Listing(sorted, firstJar, files);
    }

    static @Nullable Listing read(URL[] path) {
        ZipNames reader = new ZipNames();
        try {
            return read(path, reader);
        } finally {
            reader.close();
        }
    }

    private static @Nullable Listing read(URL[] path, ZipNames reader) {
        Firsts names = new Firsts();
        int runtime = Runtime.version().feature();
        for (int at = 0; at < path.length; at++) {
            URL url = path[at];
            int place = at;
            Path file;
            try {
                if (!"file".equals(url.getProtocol())) {
                    return null;
                }
                file = Path.of(url.toURI());
            } catch (URISyntaxException | IllegalArgumentException e) {
                return null;
            }
            if (!Files.isRegularFile(file)) {
                if (Files.exists(file)) {
                    return null;
                }
                continue;
            }
            boolean read;
            try {
                read = reader.read(file, (bytes, start, length) -> addListed(names, bytes, start, length, runtime,
                        place), true);
            } catch (IOException | RuntimeException e) {
                read = false;
            }
            int says = reader.getManifestSays();
            if (read && says >= 0 && (says & ZipNames.NAMES_MORE) == 0) {
                continue;
            }
            try (JarFile jar = new JarFile(file.toFile(), false)) {
                Manifest manifest = jar.getManifest();
                if (manifest != null && manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH) != null) {
                    return null;
                }

                if (!read) {
                    jar.stream().map(ZipEntry::getName).filter(name -> name.endsWith(CLASS))
                            .forEach(name -> addListed(names, name, runtime, place));
                }
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }
        return makeListing(names, path);
    }

    private static void addListed(Firsts names, byte[] bytes, int start, int length, int runtime, int place) {
        int end = start + length;
        if (length < CLASS.length() || !matches(bytes, end - CLASS.length(), CLASS)) {
            return;
        }
        long hash = 0xcbf29ce484222325L;
        for (int at = start; at < end; at++) {
            if (bytes[at] < 0) {
                addListed(names, new String(bytes, start, length, StandardCharsets.UTF_8), runtime, place);
                return;
            }
            hash = (hash ^ bytes[at]) * 0x100000001b3L;
        }
        if (length >= VERSIONED.length() && matches(bytes, start, VERSIONED)) {
            addListed(names, new String(bytes, start, length, StandardCharsets.UTF_8), runtime, place);
            return;
        }
        names.putIfAbsent(hash, place);
    }

    private static boolean matches(byte[] bytes, int start, String text) {
        for (int at = 0; at < text.length(); at++) {
            if (bytes[start + at] != text.charAt(at)) {
                return false;
            }
        }
        return true;
    }

    private static void addListed(Firsts names, String name, int runtime, int place) {
        if (!name.startsWith(VERSIONED)) {
            names.putIfAbsent(hash(name), place);
            return;
        }
        int end = name.indexOf('/', VERSIONED.length());
        String version = end < 0 ? "" : name.substring(VERSIONED.length(), end);
        if (!version.isEmpty() && version.chars().allMatch(Character::isDigit)
                && Integer.parseInt(version) <= runtime) {
            names.putIfAbsent(hash(name.substring(end + 1)), place);
        }
    }

    static final class Firsts {
        private long[] hashes = new long[1 << 12];
        private int[] places = new int[1 << 12];
        private int count;
        private int zero = -1;

        void putIfAbsent(long hash, int place) {
            if (hash == 0) {
                this.zero = this.zero < 0 ? place : this.zero;
                return;
            }
            if (this.count * 2 >= this.hashes.length) {
                this.grow();
            }
            int mask = this.hashes.length - 1;
            for (int slot = spread(hash) & mask; ; slot = (slot + 1) & mask) {
                if (this.hashes[slot] == 0) {
                    this.hashes[slot] = hash;
                    this.places[slot] = place;
                    this.count++;
                    return;
                }
                if (this.hashes[slot] == hash) {
                    return;
                }
            }
        }

        int find(long hash) {
            if (hash == 0) {
                return this.zero;
            }
            int mask = this.hashes.length - 1;
            for (int slot = spread(hash) & mask; this.hashes[slot] != 0; slot = (slot + 1) & mask) {
                if (this.hashes[slot] == hash) {
                    return this.places[slot];
                }
            }
            return -1;
        }

        long[] findHashes() {
            long[] all = new long[this.count + (this.zero < 0 ? 0 : 1)];
            int made = 0;
            for (long hash : this.hashes) {
                if (hash != 0) {
                    all[made++] = hash;
                }
            }
            if (this.zero >= 0) {
                all[made] = 0;
            }
            return all;
        }

        private void grow() {
            long[] was = this.hashes;
            int[] wasPlaces = this.places;
            this.hashes = new long[was.length * 2];
            this.places = new int[was.length * 2];
            this.count = 0;
            for (int slot = 0; slot < was.length; slot++) {
                if (was[slot] != 0) {
                    this.putIfAbsent(was[slot], wasPlaces[slot]);
                }
            }
        }

        private static int spread(long hash) {
            return (int) (hash ^ (hash >>> 32));
        }
    }

    private static @Nullable MethodHandle findLoaderPath() {
        try {
            ClassLoader system = ClassLoader.getSystemClassLoader();
            Class<?> builtin = Class.forName("jdk.internal.loader.BuiltinClassLoader");
            if (!builtin.isInstance(system)) {
                return null;
            }
            return JvmAccess.findTrustedLookup().findGetter(builtin, "ucp",
                    Class.forName("jdk.internal.loader.URLClassPath")).bindTo(system);
        } catch (JvmAccessException | ReflectiveOperationException | RuntimeException e) {
            LOGGER.debug("[Hotwire] the system loader's search path cannot be read, so it answers for every class: {}",
                    e.toString());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Supplier<URL[]> findSearchPath() {
        MethodHandle path = LOADER_PATH;
        if (path == null) {
            return null;
        }
        try {
            MethodHandle urls = JvmAccess.findTrustedLookup().findVirtual(path.type().returnType(), "getURLs",
                    MethodType.methodType(URL[].class));
            return MethodHandleProxies.asInterfaceInstance(Supplier.class, MethodHandles.filterReturnValue(path,
                    urls));
        } catch (JvmAccessException | ReflectiveOperationException | RuntimeException e) {
            LOGGER.debug("[Hotwire] the system loader's search path cannot be read, so it answers for every class: {}",
                    e.toString());
            return null;
        }
    }

    private static @Nullable MethodHandle findPathLength() {
        MethodHandle path = LOADER_PATH;
        if (path == null) {
            return null;
        }
        try {
            MethodHandles.Lookup trusted = JvmAccess.findTrustedLookup();
            MethodHandle list = MethodHandles.filterReturnValue(path,
                    trusted.findGetter(path.type().returnType(), "path", ArrayList.class));
            return MethodHandles.filterReturnValue(list,
                    trusted.findVirtual(ArrayList.class, "size", MethodType.methodType(int.class)));
        } catch (JvmAccessException | ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static long[] findJdkPackages() {
        Set<String> packages = new HashSet<>();
        ModuleLayer.boot().modules().forEach(module -> module.getPackages()
                .forEach(name -> packages.add(name.replace('.', '/'))));
        return packages.stream().mapToLong(ClassPathListing::hash).sorted().toArray();
    }
}
