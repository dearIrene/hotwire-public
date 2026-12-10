package dev.moon.hotwire.update;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.jar.ZipBudget;
import dev.moon.hotwire.jar.ZipBytes;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;

public final class JarLinks {
    private static final List<String> OWN_CLASSES_OF_NOBODY = List.of("java/", "javax/", "jdk/", "sun/", "[");
    private static final String CLASS_SUFFIX = ".class";
    private static final String JAR_SUFFIX = ".jar";
    private static final int CLASS_ITEM = 7;
    private static final int FIELD_ITEM = 9;
    private static final int METHOD_ITEM = 10;
    private static final int INTERFACE_METHOD_ITEM = 11;

    private JarLinks() {
    }

    static void visitClasses(InputStream jar, Consumer<byte[]> each, int depth, ZipBudget budget)
            throws IOException {
        ZipBudget.checkDepth(depth);
        ZipInputStream zip = new ZipInputStream(jar);
        for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
            if (entry.getName().endsWith(CLASS_SUFFIX)) {
                each.accept(budget.read(zip));
            } else if (entry.getName().endsWith(JAR_SUFFIX)) {
                visitClasses(new ByteArrayInputStream(budget.read(zip)), each, depth + 1, budget);
            }
        }
    }

    public static Set<String> readClassNames(Path jar) throws IOException {
        Set<String> names = new HashSet<>();
        readClassNames(jar, names::add);
        return names;
    }

    public static boolean hasRepeatedClass(Path jar) throws IOException {
        List<String> names = new ArrayList<>();
        readClassNames(jar, names::add);
        return names.size() != new HashSet<>(names).size();
    }

    private static void readClassNames(Path jar, Consumer<String> into) throws IOException {
        ZipBudget budget = new ZipBudget();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                addClassName(entry.getName(), into);
                if (entry.getName().endsWith(JAR_SUFFIX)) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        collectNames(budget.read(in), into, 1, budget);
                    }
                }
            }
        }
    }

    public static boolean hasEverythingOf(Set<String> old, Map<String, byte[]> oldBytes, Map<String, byte[]> fresh) {
        for (String name : old) {
            byte[] before = oldBytes.get(name);
            byte[] after = fresh.get(name);
            if (before == null || after == null) {
                return false;
            }
            ClassHeader was;
            ClassHeader is;
            try {
                was = ClassHeader.of(before);
                is = ClassHeader.of(after);
            } catch (RuntimeException e) {
                return false;
            }
            if (!was.findAbove().equals(is.findAbove()) || !findKeys(is.methods()).containsAll(findKeys(was.methods()))
                    || !findKeys(is.fields()).containsAll(findKeys(was.fields()))) {
                return false;
            }
            for (String above : was.findAbove()) {
                if (!old.contains(above) && fresh.containsKey(above)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Set<String> findKeys(List<ClassHeader.Member> members) {
        Set<String> keys = new HashSet<>();
        members.forEach(member -> keys.add(member.name() + " " + member.desc()));
        return keys;
    }

    private static void collectNames(byte[] jar, Consumer<String> into, int depth, ZipBudget budget)
            throws IOException {
        ZipBudget.checkDepth(depth);
        ZipBytes zip;
        try {
            zip = new ZipBytes(jar);
        } catch (ZipException e) {
            collectNamesOfStream(new ByteArrayInputStream(jar), into, depth, budget);
            return;
        }
        for (String name : zip.getNames()) {
            addClassName(name, into);
            byte[] nested = name.endsWith(JAR_SUFFIX) ? zip.read(name, budget) : null;
            if (nested != null) {
                collectNames(nested, into, depth + 1, budget);
            }
        }
    }

    private static void collectNamesOfStream(InputStream jar, Consumer<String> into, int depth, ZipBudget budget)
            throws IOException {
        ZipInputStream zip = new ZipInputStream(jar);
        for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
            addClassName(entry.getName(), into);
            if (entry.getName().endsWith(JAR_SUFFIX)) {
                collectNames(budget.read(zip), into, depth + 1, budget);
            }
        }
    }

    private static void addClassName(String entry, Consumer<String> into) {
        if (entry.endsWith(CLASS_SUFFIX)) {
            into.accept(entry.substring(0, entry.length() - CLASS_SUFFIX.length()));
        }
    }

    public static Map<String, Set<String>> readNamed(Path jar, Set<String> notLoaded, Set<String> mayDiffer)
            throws IOException {
        Set<String> own = readClassNames(jar);
        Map<String, Map<String, Set<String>>> byClass = new HashMap<>();
        Map<String, Set<String>> namedBy = new HashMap<>();
        try (InputStream in = Files.newInputStream(jar)) {
            visitClasses(in, bytes -> {
                ClassReader reader = new ClassReader(bytes);
                String self = reader.getClassName();
                collectNamed(reader, own, mayDiffer, byClass.computeIfAbsent(self, any -> new HashMap<>()));
                if (!notLoaded.isEmpty()) {
                    collectOwn(reader, self, own, namedBy);
                }
            }, 0, new ZipBudget());
        }
        Set<String> out = new HashSet<>(notLoaded);
        boolean grew = !notLoaded.isEmpty();
        while (grew) {
            grew = false;
            for (Map.Entry<String, Set<String>> one : namedBy.entrySet()) {
                if (!out.contains(one.getKey()) && out.containsAll(one.getValue())) {
                    out.add(one.getKey());
                    grew = true;
                }
            }
        }
        Map<String, Set<String>> named = new HashMap<>();
        byClass.forEach((self, names) -> {
            if (!out.contains(self)) {
                names.forEach((owner, members) -> named.computeIfAbsent(owner, any -> new HashSet<>()).addAll(members));
            }
        });
        return named;
    }

    public static Map<String, Set<String>> readOwnNamed(Path jar, Set<String> mayDiffer) throws IOException {
        Set<String> own = new HashSet<>();
        Map<String, Set<String>> named = new HashMap<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            List<? extends ZipEntry> classes = Collections.list(zip.entries()).stream()
                    .filter(entry -> entry.getName().endsWith(CLASS_SUFFIX)).toList();
            classes.forEach(entry -> addClassName(entry.getName(), own::add));
            for (ZipEntry entry : classes) {
                try (InputStream in = zip.getInputStream(entry)) {
                    collectNamed(new ClassReader(in.readAllBytes()), own, mayDiffer, named);
                }
            }
        }
        return named;
    }

    private static void collectOwn(ClassReader reader, String self, Set<String> own, Map<String, Set<String>> namedBy) {
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            int at = reader.getItem(i);
            if (at != 0 && reader.readByte(at - 1) == CLASS_ITEM) {
                String name = reader.readUTF8(at, buffer);
                if (own.contains(name) && !name.equals(self)) {
                    namedBy.computeIfAbsent(name, any -> new HashSet<>()).add(self);
                }
            }
        }
    }

    private static void collectNamed(ClassReader reader, Set<String> own, Set<String> mayDiffer,
            Map<String, Set<String>> into) {
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            int at = reader.getItem(i);
            if (at == 0) {
                continue;
            }
            int tag = reader.readByte(at - 1);
            if (tag == CLASS_ITEM) {
                String owner = reader.readUTF8(at, buffer);
                if (mayDiffer.contains(owner) && isForeign(owner, own)) {
                    into.computeIfAbsent(owner, any -> new HashSet<>());
                }
            } else if (tag == FIELD_ITEM || tag == METHOD_ITEM || tag == INTERFACE_METHOD_ITEM) {
                String owner = reader.readClass(at, buffer);
                if (mayDiffer.contains(owner) && isForeign(owner, own)) {
                    int described = reader.getItem(reader.readUnsignedShort(at + 2));
                    into.computeIfAbsent(owner, any -> new HashSet<>()).add(reader.readUTF8(described, buffer) + " "
                            + reader.readUTF8(described + 2, buffer));
                }
            }
        }
    }

    private static boolean isForeign(String owner, Set<String> own) {
        return !own.contains(owner) && OWN_CLASSES_OF_NOBODY.stream().noneMatch(owner::startsWith);
    }

    public static final class GameClassReader {
        private final Function<String, byte @Nullable []> reader;
        private final Map<String, Optional<ClassHeader>> headers = new HashMap<>();

        public GameClassReader(Function<String, byte @Nullable []> reader) {
            this.reader = reader;
        }

        private @Nullable ClassHeader find(String name) {
            return this.headers.computeIfAbsent(name, any -> Optional.ofNullable(this.reader.apply(any))
                    .map(ClassHeader::of)).orElse(null);
        }
    }

    public static @Nullable String findMissing(Map<String, Set<String>> named, Set<String> suspects,
            GameClassReader running) {
        return findMissing(named, suspects, running, (owner, member) -> false);
    }

    public static @Nullable String findMissing(Map<String, Set<String>> named, Set<String> suspects,
            GameClassReader running, BiPredicate<String, @Nullable String> excused) {
        for (Map.Entry<String, Set<String>> one : named.entrySet()) {
            String owner = one.getKey();
            if (!suspects.contains(owner)) {
                continue;
            }
            if (running.find(owner) == null) {
                if (excused.test(owner, null)) {
                    continue;
                }
                return "the class " + owner;
            }
            for (String member : one.getValue()) {
                if (!hasMember(owner, member, running) && !excused.test(owner, member)) {
                    return owner + "." + member;
                }
            }
        }
        return null;
    }

    private static boolean isOfObject(String name, String desc) {
        for (Method method : Object.class.getDeclaredMethods()) {
            if (method.getName().equals(name) && MethodType.methodType(method.getReturnType(),
                    method.getParameterTypes()).toMethodDescriptorString().equals(desc)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMember(String owner, String member, GameClassReader running) {
        int space = member.indexOf(' ');
        String name = member.substring(0, space);
        String desc = member.substring(space + 1);
        Deque<String> next = new ArrayDeque<>(List.of(owner));
        Set<String> seen = new HashSet<>();
        while (!next.isEmpty()) {
            String type = next.removeFirst();

            if (type.equals("java/lang/Object") && isOfObject(name, desc)) {
                return true;
            }
            if (!seen.add(type) || type.equals("java/lang/Object")) {
                continue;
            }
            ClassHeader header = running.find(type);
            if (header == null) {
                return true;
            }
            boolean found = desc.startsWith("(")
                    ? header.methods().stream().anyMatch(one -> one.name().equals(name) && one.desc().equals(desc))
                    : header.fields().stream().anyMatch(one -> one.name().equals(name) && one.desc().equals(desc));
            if (found) {
                return true;
            }
            next.addAll(header.findAbove());
        }
        return false;
    }
}
