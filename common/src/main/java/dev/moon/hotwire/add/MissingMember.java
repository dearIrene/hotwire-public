package dev.moon.hotwire.add;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.jar.ModJarException;
import dev.moon.hotwire.jar.ModManifestParser;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

final class MissingMember {
    private static final Pattern FIELD = Pattern.compile("Class (\\S+) does not have member field '\\S+ (\\S+)'");
    private static final Pattern METHOD = Pattern.compile("'\\S+ ([^\\s(]+)\\.([^.\\s(]+)\\((.*)\\)'");

    private static final Pattern GAME_MEMBER = Pattern.compile("(?:field|method|comp)_[0-9]+");

    private static final Pattern KIND = Pattern.compile(
            "Method '\\S+ ([^\\s(]+)\\.([^.\\s(]+)\\(.*\\)' must be (Interface)?Methodref constant");

    private static final Pattern CLASS_NAME = Pattern.compile("[\\w$./]+");
    private static final String MANIFEST = "fabric.mod.json";

    private static volatile Predicate<String> widened = type -> true;

    private static final Pattern PRIVATE_FIELD = Pattern.compile(
            "class ([\\w.$]+) tried to access private field ([\\w.$]+)\\.([\\w$]+)");

    private MissingMember() {
    }

    static boolean isFailingAtLaunchToo(@Nullable Throwable cause, ClassLoader loader, Predicate<String> patched) {
        for (Throwable at = cause; at != null; at = at.getCause()) {
            boolean field = at instanceof NoSuchFieldError;
            if ((field || at instanceof NoSuchMethodError) && at.getMessage() != null) {
                Matcher named = (field ? FIELD : METHOD).matcher(at.getMessage());
                return named.find() && isMissingFromAll(named.group(1), named.group(2),
                        field ? null : List.of(named.group(3).isEmpty() ? new String[0] : named.group(3).split(", ")),
                        loader, GAME_MEMBER.matcher(named.group(2)).matches() ? type -> false : patched);
            }

            if ((at instanceof NoClassDefFoundError || at instanceof ClassNotFoundException)
                    && at.getMessage() != null && CLASS_NAME.matcher(at.getMessage()).matches()) {
                return loader.getResource(at.getMessage().replace('.', '/') + ".class") == null;
            }

            if (at instanceof IllegalAccessError && at.getMessage() != null) {
                Matcher access = PRIVATE_FIELD.matcher(at.getMessage());
                return access.find() && isPrivateAsLaunched(access.group(1), access.group(2), access.group(3), loader,
                        patched);
            }
            if (at.getClass() == IncompatibleClassChangeError.class && at.getMessage() != null) {
                Matcher kind = KIND.matcher(at.getMessage());
                return kind.find() && isOwnCall(at, kind.group(1).replace('.', '/'), kind.group(2),
                        kind.group(3) == null, loader);
            }
        }
        return false;
    }

    static void readWidenedWith(Predicate<String> isWidened) {
        widened = isWidened;
    }

    private static boolean isPrivateAsLaunched(String reader, String owner, String field, ClassLoader loader,
            Predicate<String> patched) {
        if (patched.test(reader.replace('.', '/')) || patched.test(owner.replace('.', '/')) || widened.test(owner)) {
            return false;
        }
        try {
            return Modifier.isPrivate(Class.forName(owner, false, loader).getDeclaredField(field).getModifiers())
                    && isOpeningNothing(Class.forName(reader, false, loader));
        } catch (ClassNotFoundException | NoSuchFieldException | LinkageError | SecurityException e) {
            return false;
        }
    }

    private static boolean isOpeningNothing(Class<?> type) {
        try {
            CodeSource from = type.getProtectionDomain().getCodeSource();
            if (from == null || from.getLocation() == null) {
                return false;
            }
            Path where = Path.of(from.getLocation().toURI());
            byte[] manifest;
            if (Files.isDirectory(where)) {
                manifest = Files.readAllBytes(where.resolve(MANIFEST));
            } else {
                try (ZipFile jar = new ZipFile(where.toFile())) {
                    ZipEntry entry = jar.getEntry(MANIFEST);
                    if (entry == null) {
                        return false;
                    }
                    try (InputStream in = jar.getInputStream(entry)) {
                        manifest = in.readAllBytes();
                    }
                }
            }
            return ModManifestParser.parse(manifest, where.toString()).accessWidener().isEmpty();
        } catch (IOException | URISyntaxException | ModJarException | RuntimeException e) {
            return false;
        }
    }

    private static boolean isOwnCall(Throwable thrown, String owner, String name, boolean asInterface,
            ClassLoader loader) {
        StackTraceElement[] frames = thrown.getStackTrace();
        if (frames.length == 0) {
            return false;
        }
        byte[] bytes;
        try (InputStream in = loader.getResourceAsStream(frames[0].getClassName().replace('.', '/') + ".class")) {
            if (in == null) {
                return false;
            }
            bytes = in.readAllBytes();
        } catch (IOException e) {
            return false;
        }
        for (MethodNode method : ClassNodes.read(bytes, ClassReader.SKIP_FRAMES).methods) {
            if (!method.name.equals(frames[0].getMethodName())) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name)
                        && call.itf == asInterface) {
                    return true;
                }
            }
        }
        return false;
    }

    static @Nullable RunningClass findRunning(@Nullable Throwable cause, ClassLoader loader) {
        for (Throwable at = cause; at != null; at = at.getCause()) {
            boolean field = at instanceof NoSuchFieldError;
            if (!(field || at instanceof NoSuchMethodError) || at.getMessage() == null) {
                continue;
            }
            Matcher named = (field ? FIELD : METHOD).matcher(at.getMessage());
            if (!named.find()) {
                return null;
            }
            try {
                Class<?> type = Class.forName(named.group(1), false, loader);
                CodeSource from = type.getProtectionDomain().getCodeSource();
                String path = from == null || from.getLocation() == null ? "" : from.getLocation().getPath();
                String file = path.replaceAll("/+$", "");
                file = file.substring(file.lastIndexOf('/') + 1);
                return file.isEmpty() ? null : new RunningClass(type.getName(), file);
            } catch (ClassNotFoundException | LinkageError | SecurityException e) {
                return null;
            }
        }
        return null;
    }

    record RunningClass(String type, String file) {
    }

    private static boolean isMissingFromAll(String owner, String member, @Nullable List<String> takes,
            ClassLoader loader, Predicate<String> patched) {
        try {
            Class<?> first = Class.forName(owner, false, loader);
            if ("<init>".equals(member)) {
                String name = first.getName().replace('.', '/');
                return takes != null && (GameNames.isGameInternal(name) || !patched.test(name))
                        && Arrays.stream(first.getDeclaredConstructors()).noneMatch(made -> isTaking(made, takes));
            }
            Deque<Class<?>> left = new ArrayDeque<>();
            left.add(first);
            Set<Class<?>> seen = new HashSet<>();
            while (!left.isEmpty()) {
                Class<?> type = left.poll();
                if (!seen.add(type)) {
                    continue;
                }
                if (patched.test(type.getName().replace('.', '/')) || has(type, member, takes)) {
                    return false;
                }
                if (type.getSuperclass() != null) {
                    left.add(type.getSuperclass());
                }
                left.addAll(Set.of(type.getInterfaces()));
            }
            return true;
        } catch (ClassNotFoundException | LinkageError | RuntimeException e) {
            return false;
        }
    }

    private static boolean has(Class<?> type, String member, @Nullable List<String> takes) {
        if (takes == null) {
            for (Field declared : type.getDeclaredFields()) {
                if (declared.getName().equals(member)) {
                    return true;
                }
            }
            return false;
        }
        for (Method declared : type.getDeclaredMethods()) {
            if (declared.getName().equals(member) && isTaking(declared, takes)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTaking(Executable made, List<String> takes) {
        Class<?>[] types = made.getParameterTypes();
        if (types.length != takes.size()) {
            return false;
        }
        for (int i = 0; i < types.length; i++) {
            if (!types[i].getTypeName().equals(takes.get(i))) {
                return false;
            }
        }
        return true;
    }
}
