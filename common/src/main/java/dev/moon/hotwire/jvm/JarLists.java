package dev.moon.hotwire.jvm;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

public final class JarLists {
    private JarLists() {
    }

    public static Field findGiven() throws ReflectiveOperationException {
        return find(field -> List.class.isAssignableFrom(field.getType())).getFirst();
    }

    public static List<Field> findAll() throws ReflectiveOperationException {
        return find(field -> field.getGenericType().getTypeName().endsWith("<" + URL.class.getName() + ">"));
    }

    public static @Nullable Field findCount() throws ReflectiveOperationException {
        Predicate<Field> counts = field -> field.getType() == int.class;
        return findFields().stream().anyMatch(counts) ? find(counts).getFirst() : null;
    }

    private static List<Field> find(Predicate<Field> kind) throws ReflectiveOperationException {
        List<Field> found = findFields().stream().filter(kind).toList();
        if (found.isEmpty()) {
            throw new NoSuchFieldException("the jars of a class path are kept some other way by this Java");
        }
        return found;
    }

    private static List<Field> findFields() throws ClassNotFoundException {
        return Arrays.stream(Class.forName("jdk.internal.loader.URLClassPath").getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers())).toList();
    }
}
