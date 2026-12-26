package dev.moon.hotwire.rebuild;

import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.jvm.ClassPathIndex;
import dev.moon.hotwire.jvm.JarLists;
import dev.moon.hotwire.jvm.JvmAccess;
import dev.moon.hotwire.jvm.JvmAccessException;
import dev.moon.hotwire.jvm.PrivateField;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.jar.JarFile;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import net.fabricmc.loader.impl.launch.FabricLauncher;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

public final class KnotInternals {
    private static final Logger LOGGER = LoggerFactory.getLogger(KnotInternals.class);

    private static final int CHECKED_READS = 64;
    private final Function<String, byte @Nullable []> preMixin;
    private final Predicate<String> loaded;

    private final @Nullable Function<String, @Nullable Class<?>> loadedClass;
    private final ClassLoader game;

    private volatile @Nullable PreMixinReads ownFileReads;
    private final AtomicInteger checkedReads = new AtomicInteger();

    private KnotInternals(Function<String, byte @Nullable []> preMixin, Predicate<String> loaded,
            @Nullable Function<String, @Nullable Class<?>> loadedClass, ClassLoader game) {
        this.preMixin = preMixin;
        this.loaded = loaded;
        this.loadedClass = loadedClass;
        this.game = game;
        this.ownFileReads = PreMixinReads.bind();
    }

    @SuppressWarnings("unchecked")
    public static KnotInternals bind() {
        FabricLauncher launcher = FabricLauncherBase.getLauncher();
        Object delegate = PrivateField.of(launcher.getClass(), "classLoader").get(launcher, Object.class);
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(delegate.getClass(), MethodHandles.lookup());
            MethodHandle bytes = lookup.findVirtual(delegate.getClass(), "getPreMixinClassBytes",
                    MethodType.methodType(byte[].class, String.class)).bindTo(delegate);
            MethodHandle isLoaded = lookup.findVirtual(delegate.getClass(), "isClassLoaded",
                    MethodType.methodType(boolean.class, String.class)).bindTo(delegate);
            ClassLoader game = launcher.getTargetClassLoader();
            Function<String, @Nullable Class<?>> loadedClass = null;
            try {
                MethodHandle found = MethodHandles.privateLookupIn(game.getClass(), MethodHandles.lookup())
                        .findVirtual(game.getClass(), "findLoadedClassFwd",
                                MethodType.methodType(Class.class, String.class)).bindTo(game);
                loadedClass = MethodHandleProxies.asInterfaceInstance(Function.class, found);
            } catch (NoSuchMethodException | IllegalAccessException | RuntimeException e) {
                LOGGER.debug("[Hotwire] Knot's loaded classes are asked through its lock: {}", e.toString());
            }
            return new KnotInternals(MethodHandleProxies.asInterfaceInstance(Function.class, bytes),
                    MethodHandleProxies.asInterfaceInstance(Predicate.class, isLoaded), loadedClass, game);
        } catch (NoSuchMethodException | IllegalAccessException e) {
            throw new IllegalStateException("[Hotwire] cannot reach Knot's class bytes in "
                    + delegate.getClass().getName() + ": " + e, e);
        }
    }

    private record Reach(Object delegate, URLClassLoader urls) {
    }

    private static @Nullable Reach reach() {
        FabricLauncher launcher = FabricLauncherBase.getLauncher();
        if (launcher == null) {
            return null;
        }
        try {
            Object delegate = PrivateField.of(launcher.getClass(), "classLoader").get(launcher, Object.class);
            Object knot = PrivateField.of(delegate.getClass(), "classLoader").get(delegate, Object.class);
            return new Reach(delegate, PrivateField.of(knot.getClass(), "urlLoader").get(knot, URLClassLoader.class));
        } catch (IllegalStateException e) {
            return null;
        }
    }

    public static void dropFromClassPath(Path jar) throws IOException {
        Path wanted = jar.toAbsolutePath().normalize();
        ClassPathIndex.drop(wanted);
        Reach reach = reach();
        if (reach == null) {
            return;
        }
        Object delegate = reach.delegate();
        try {
            VarHandle sources = JvmAccess.findTrustedLookup().findVarHandle(delegate.getClass(), "codeSources",
                    Set.class);
            synchronized (delegate) {
                Set<Path> left = new HashSet<>();
                for (Object source : (Set<?>) sources.get(delegate)) {
                    if (source instanceof Path known && !isSame(known, wanted)) {
                        left.add(known);
                    }
                }
                sources.set(delegate, left);
            }
        } catch (JvmAccessException | ReflectiveOperationException e) {
            throw new IOException("Knot's class path is out of reach: " + e.getMessage(), e);
        }
        drop(reach.urls(), wanted);
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    static void drop(URLClassLoader urls, Path wanted) throws IOException {
        try {
            MethodHandles.Lookup trusted = JvmAccess.findTrustedLookup();
            Class<?> pathType = Class.forName("jdk.internal.loader.URLClassPath");
            Class<?> loaderType = Class.forName("jdk.internal.loader.URLClassPath$Loader");
            Object classPath = trusted.findVarHandle(URLClassLoader.class, "ucp", pathType).get(urls);
            List<Collection<URL>> lists = getJarLists(trusted, classPath);
            Field counted = JarLists.findCount();
            VarHandle count = counted == null ? null : trusted.unreflectVarHandle(counted);
            VarHandle loaders = trusted.findVarHandle(pathType, "loaders", ArrayList.class);
            VarHandle byName = trusted.findVarHandle(pathType, "lmap", HashMap.class);
            MethodHandle baseOf = trusted.findVirtual(loaderType, "getBaseURL", MethodType.methodType(URL.class));
            MethodHandle close = trusted.findVirtual(loaderType, "close", MethodType.methodType(void.class));
            int closed = 0;
            synchronized (classPath) {
                if (count != null) {
                    URL[] given = urls.getURLs();
                    int opened = (int) count.get(classPath);
                    for (int at = opened - 1; at >= 0; at--) {
                        opened -= isAt(given[at], wanted) ? 1 : 0;
                    }
                    count.set(classPath, opened);
                }
                for (Collection<URL> list : lists) {
                    list.removeIf(url -> isAt(url, wanted));
                }
                for (Iterator<?> opened = ((ArrayList<?>) loaders.get(classPath)).iterator(); opened.hasNext();) {
                    Object loader = opened.next();
                    if (isAt((URL) baseOf.invoke(loader), wanted)) {
                        opened.remove();
                        ((HashMap<?, ?>) byName.get(classPath)).values().remove(loader);
                        close.invoke(loader);
                        closed++;
                    }
                }
            }
            closed += closeCached(trusted, wanted);
            LOGGER.info("[Hotwire] {} let go by {} holder(s) of Knot's", wanted.getFileName(), closed);
        } catch (JvmAccessException | ReflectiveOperationException e) {
            if (Arrays.stream(urls.getURLs()).anyMatch(url -> isAt(url, wanted))) {
                throw new IOException("Knot's class path is out of reach: " + e.getMessage(), e);
            }
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new IOException("Knot's class path could not be changed: " + e, e);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Collection<URL>> getJarLists(MethodHandles.Lookup trusted, Object classPath)
            throws ReflectiveOperationException {
        List<Collection<URL>> lists = new ArrayList<>();
        for (Field list : JarLists.findAll()) {
            lists.add((Collection<URL>) trusted.unreflectVarHandle(list).get(classPath));
        }
        return lists;
    }

    private static final String JAR_CACHE = "sun.net.www.protocol.jar.JarFileFactory";

    private static int closeCached(MethodHandles.Lookup trusted, Path wanted) throws ReflectiveOperationException,
            IOException {
        Class<?> factory = Class.forName(JAR_CACHE);
        return closeCached(findCacheLock(trusted, factory), (HashMap<?, ?>) trusted.findStaticVarHandle(factory,
                "fileCache", HashMap.class).get(), (HashMap<?, ?>) trusted.findStaticVarHandle(factory, "urlCache",
                HashMap.class).get(), wanted);
    }

    private static Object findCacheLock(MethodHandles.Lookup trusted, Class<?> factory)
            throws ReflectiveOperationException {
        return trusted.findStaticVarHandle(factory, "instance", factory).get();
    }

    private static int closeCached(Object lock, Map<?, ?> byUrl, Map<?, ?> urlOf, Path wanted)
            throws IOException {
        int closed = 0;
        synchronized (lock) {
            for (Iterator<? extends Map.Entry<?, ?>> cached = byUrl.entrySet().iterator(); cached.hasNext();) {
                Map.Entry<?, ?> entry = cached.next();
                if (entry.getValue() instanceof JarFile open && wanted.equals(Path.of(open.getName())
                        .toAbsolutePath().normalize())) {
                    cached.remove();
                    urlOf.remove(open);
                    open.close();
                    closed++;
                }
            }
        }
        return closed;
    }

    public static void renameOnClassPath(Path jar, Path renamed) throws IOException {
        Path wanted = jar.toAbsolutePath().normalize();
        Path now = renamed.toAbsolutePath().normalize();
        ClassPathIndex.drop(wanted);
        Reach reach = reach();
        if (reach == null) {
            throw new IOException("Knot's class path is out of reach: the game runs under another launcher");
        }
        Object delegate = reach.delegate();
        URLClassLoader urls = reach.urls();
        try {
            MethodHandles.Lookup trusted = JvmAccess.findTrustedLookup();
            VarHandle sources = trusted.findVarHandle(delegate.getClass(), "codeSources", Set.class);
            renameInPlace(urls, jar, renamed);
            synchronized (delegate) {
                Set<Path> mapped = new HashSet<>();
                for (Object source : (Set<?>) sources.get(delegate)) {
                    if (source instanceof Path known) {
                        mapped.add(known.toAbsolutePath().normalize().equals(wanted) ? now : known);
                    }
                }
                sources.set(delegate, mapped);
            }
        } catch (JvmAccessException | ReflectiveOperationException e) {
            throw new IOException("Knot's class path is out of reach: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    static void renameInPlace(URLClassLoader urls, Path jar, Path renamed) throws IOException {
        Path wanted = jar.toAbsolutePath().normalize();
        try {
            MethodHandles.Lookup trusted = JvmAccess.findTrustedLookup();
            Class<?> pathType = Class.forName("jdk.internal.loader.URLClassPath");
            Class<?> loaderType = Class.forName("jdk.internal.loader.URLClassPath$Loader");
            Object classPath = trusted.findVarHandle(URLClassLoader.class, "ucp", pathType).get(urls);
            List<Collection<URL>> lists = getJarLists(trusted, classPath);
            @SuppressWarnings("unchecked")
            ArrayList<Object> loaders = (ArrayList<Object>) trusted.findVarHandle(pathType, "loaders",
                    ArrayList.class).get(classPath);
            @SuppressWarnings("unchecked")
            HashMap<String, Object> byName = (HashMap<String, Object>) trusted.findVarHandle(pathType, "lmap",
                    HashMap.class).get(classPath);
            MethodHandle baseOf = trusted.findVirtual(loaderType, "getBaseURL", MethodType.methodType(URL.class));
            MethodHandle close = trusted.findVirtual(loaderType, "close", MethodType.methodType(void.class));
            MethodHandle make = trusted.findVirtual(pathType, "getLoader", MethodType.methodType(loaderType,
                    URL.class));
            MethodHandle key = trusted.findStatic(Class.forName("sun.net.util.URLUtil"), "urlNoFragString",
                    MethodType.methodType(String.class, URL.class));

            Class<?> cache = Class.forName(JAR_CACHE);
            HashMap<?, ?> byUrl = (HashMap<?, ?>) trusted.findStaticVarHandle(cache, "fileCache", HashMap.class).get();
            HashMap<?, ?> urlOf = (HashMap<?, ?>) trusted.findStaticVarHandle(cache, "urlCache", HashMap.class).get();
            Object cacheLock = findCacheLock(trusted, cache);
            URL to = renamed.toAbsolutePath().normalize().toUri().toURL();
            boolean opened;
            try {
                synchronized (classPath) {
                    int slot = -1;
                    URL from = null;
                    for (int at = 0; at < loaders.size() && slot < 0; at++) {
                        URL base = (URL) baseOf.invoke(loaders.get(at));
                        if (isAt(base, wanted)) {
                            slot = at;
                            from = base;
                        }
                    }
                    for (URL url : urls.getURLs()) {
                        if (isAt(url, wanted)) {
                            from = url;
                        }
                    }
                    opened = slot >= 0;
                    boolean moved = false;
                    try {
                        if (slot >= 0) {
                            byName.values().remove(loaders.get(slot));
                            close.invoke(loaders.get(slot));
                        }
                        closeCached(cacheLock, byUrl, urlOf, wanted);

                        if (Files.exists(jar) || !Files.isRegularFile(renamed)) {
                            AtomicFiles.rename(jar, renamed);
                        }
                        moved = true;
                        for (Collection<URL> list : lists) {
                            URL[] all = list.toArray(new URL[0]);
                            list.clear();
                            for (URL url : all) {
                                list.add(isAt(url, wanted) ? to : url);
                            }
                        }
                    } finally {
                        if (slot >= 0) {
                            URL at = moved ? to : from;
                            Object made = make.invoke(classPath, at);
                            loaders.set(slot, made);
                            byName.put((String) key.invoke(at), made);
                        }
                    }
                }
            } catch (IOException e) {
                throw new IOException(e.getMessage() + " (" + describeOpenZips(jar) + ")", e);
            }
            LOGGER.info("[Hotwire] {} is read as {} where it stood on the class path{}", wanted.getFileName(),
                    renamed.getFileName(), opened ? "" : " (never opened)");
        } catch (JvmAccessException | ReflectiveOperationException e) {
            throw new IOException("Knot's class path is out of reach: " + e.getMessage(), e);
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new IOException("Knot's class path could not be changed: " + e, e);
        }
    }

    public static String describeOpenZips(Path jar) {
        Path wanted = jar.toAbsolutePath().normalize();
        try {
            MethodHandles.Lookup trusted = JvmAccess.findTrustedLookup();
            Class<?> sourceType = Class.forName(ZipFile.class.getName() + "$Source");
            Class<?> keyType = Class.forName(ZipFile.class.getName() + "$Source$Key");
            HashMap<?, ?> files = (HashMap<?, ?>) trusted.findStaticVarHandle(sourceType, "files", HashMap.class)
                    .get();
            VarHandle fileOf = trusted.findVarHandle(keyType, "file", File.class);
            StringBuilder out = new StringBuilder();

            synchronized (files) {
                for (Object key : files.keySet()) {
                    File file = (File) fileOf.get(key);
                    if (file != null && wanted.equals(file.toPath().toAbsolutePath().normalize())) {
                        out.append("an open zip file of the JDK's holds it");
                    }
                }
            }
            return out.isEmpty() ? "no open zip file of the JDK's" : out.toString();
        } catch (JvmAccessException | ReflectiveOperationException | RuntimeException e) {
            return "the JDK's zip files could not be read: " + e;
        }
    }

    private static boolean isSame(Path one, Path other) {
        try {
            return Files.isSameFile(one, other);
        } catch (IOException e) {
            return one.toAbsolutePath().normalize().equals(other);
        }
    }

    private static boolean isAt(URL url, Path wanted) {
        try {
            String text = url.toString();
            if (text.startsWith("jar:") && text.endsWith("!/")) {
                text = text.substring("jar:".length(), text.length() - "!/".length());
            }
            return text.startsWith("file:") && Path.of(new URI(text)).toAbsolutePath().normalize()
                    .equals(wanted);
        } catch (URISyntaxException | RuntimeException notAFile) {
            return false;
        }
    }

    public @Nullable Class<?> findLoadedNamed(String name) {
        Class<?> type = name.contains("/") ? null : this.findLoadedClass(name);
        if (type != null || !(name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
                || name.startsWith("sun.") || name.startsWith("com.sun."))) {
            return type;
        }
        try {
            return Class.forName(name, false, ClassLoader.getPlatformClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    public @Nullable Class<?> findLoadedClass(String binary) {
        Function<String, @Nullable Class<?>> quick = this.loadedClass;
        try {
            if (quick != null) {
                return quick.apply(binary);
            }
            return this.loaded.test(binary) ? Class.forName(binary, false, this.game) : null;
        } catch (ClassNotFoundException | RuntimeException | LinkageError e) {
            return null;
        } catch (Error e) {
            if (e.getClass().getName().endsWith(".IllegalClassLoadError")) {
                return null;
            }
            throw e;
        }
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    public boolean isLoaded(String internal) {
        String binary = internal.replace('/', '.');
        Function<String, @Nullable Class<?>> quick = this.loadedClass;
        if (quick != null) {
            try {
                return quick.apply(binary) != null;
            } catch (RuntimeException | LinkageError e) {
            }
        }
        return this.loaded.test(binary);
    }

    public byte @Nullable [] findPreMixinBytes(String internal) {
        if (isMadeAtRuntime(internal)) {
            return null;
        }
        try {
            return this.preMixin.apply(internal.replace('/', '.'));
        } catch (RuntimeException e) {
            boolean damaged = e.getCause() instanceof ZipException || e.getCause() instanceof EOFException;
            LOGGER.atLevel(damaged ? Level.INFO : Level.WARN).log("[Hotwire] {} could not be read from its jar: {}{}",
                    internal.replace('/', '.'), e, e.getCause() == null ? "" : ", met as " + e.getCause());
            return null;
        }
    }

    static boolean isMadeAtRuntime(String internal) {
        int simple = internal.lastIndexOf('/') + 1;
        return internal.startsWith("jdk/proxy") || internal.startsWith("$Proxy", simple)
                || internal.contains("$$Lambda");
    }

    public boolean isReadAsFiled(String internal) {
        PreMixinReads reads = this.ownFileReads;
        return reads != null && reads.isReadAsFiled(internal);
    }

    public byte @Nullable [] findSamePoolBytes(String internal, @Nullable Class<?> loaded) {
        PreMixinReads reads = this.ownFileReads;
        return reads == null || loaded == null ? null : reads.readSamePool(internal, loaded);
    }

    public byte @Nullable [] findPreMixinBytes(String internal, @Nullable Class<?> loaded) {
        PreMixinReads reads = this.ownFileReads;
        byte[] own = reads == null || loaded == null ? null : reads.read(internal, loaded);
        if (own == null) {
            return this.findPreMixinBytes(internal);
        }
        if (this.checkedReads.getAndIncrement() < CHECKED_READS) {
            byte[] knot = this.findPreMixinBytes(internal);
            if (!Arrays.equals(own, knot)) {
                this.ownFileReads = null;
                LOGGER.warn("[Hotwire] {} read from its own file differs from Knot's read; Knot reads every class now",
                        internal);
                return knot;
            }
        }
        return own;
    }
}
