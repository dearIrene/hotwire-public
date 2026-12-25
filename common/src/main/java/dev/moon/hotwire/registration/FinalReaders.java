package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.RecordCounts;
import dev.moon.hotwire.concurrent.Pace;
import dev.moon.hotwire.concurrent.Parallel;
import dev.moon.hotwire.jvm.LoadedClassList;
import dev.moon.hotwire.rebuild.ConstantPools;
import dev.moon.hotwire.redefine.ClassRebuilder;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class FinalReaders {
    private static final Logger LOGGER = LoggerFactory.getLogger(FinalReaders.class);
    private FinalReaders() {
    }

    private static boolean isRead(Class<?> type, ClassLoader game, Instrumentation instrumentation) {
        return Objects.equals(type.getClassLoader(), game) && !type.isHidden() && !type.isArray()
                && instrumentation.isModifiableClass(type);
    }

    static int readAhead(Instrumentation instrumentation, @Nullable ConstantPools pools) {
        if (pools == null) {
            return 0;
        }
        ClassLoader game = FinalReaders.class.getClassLoader();
        int read = 0;
        for (Class<?> type : LoadedClassList.of(instrumentation)) {
            Pace.rest();
            if (isRead(type, game, instrumentation)) {
                pools.namesField(type, Map.of());
                read++;
            }
        }
        return read;
    }

    static Map<String, Set<String>> findNamedThrough(Map<Class<?>, Set<String>> byClass, Class<?>[] loaded) {
        Map<String, Set<String>> fields = new HashMap<>();
        byClass.forEach((owner, names) -> fields.computeIfAbsent(Type.getInternalName(owner), name -> new HashSet<>())
                .addAll(names));
        Class<?>[] owners = byClass.keySet().toArray(Class<?>[]::new);
        for (Class<?> type : loaded) {
            for (Class<?> owner : owners) {
                if (type != owner && !type.isArray() && owner.isAssignableFrom(type)) {
                    fields.computeIfAbsent(Type.getInternalName(type), name -> new HashSet<>()).addAll(byClass.get(owner));
                }
            }
        }
        return fields;
    }

    static void refresh(Instrumentation instrumentation, @Nullable ConstantPools pools, Set<Field> written,
            Set<Class<?>> refused, Collection<String> leaving) {
        if (written.isEmpty()) {
            return;
        }
        long began = System.nanoTime();
        Map<Class<?>, Set<String>> byClass = new HashMap<>();
        Set<Class<?>> readers = new LinkedHashSet<>();
        for (Field field : written) {
            readers.addAll(Arrays.asList(field.getDeclaringClass().getNestMembers()));

            if (!Modifier.isPrivate(field.getModifiers())) {
                byClass.computeIfAbsent(field.getDeclaringClass(), owner -> new HashSet<>()).add(field.getName());
            }
        }
        ClassLoader game = FinalReaders.class.getClassLoader();
        if (pools != null && !byClass.isEmpty()) {
            Class<?>[] loaded = LoadedClassList.of(instrumentation);
            Map<String, Set<String>> fields = findNamedThrough(byClass, loaded);
            ConstantPools.Asked asked = pools.ask(fields);
            readers.addAll(Parallel.call(() -> Arrays.<Class<?>>stream(loaded).parallel()
                    .filter(type -> isRead(type, game, instrumentation) && pools.namesField(type, asked))
                    .toList()));
        }
        long found = System.nanoTime();
        readers.removeAll(refused);
        readers.removeIf(type -> isOf(type, leaving));
        instrumentation.addTransformer(RecordCounts.TRANSFORMER, true);
        try {
            readBack(instrumentation, List.copyOf(readers), refused);
        } finally {
            instrumentation.removeTransformer(RecordCounts.TRANSFORMER);
        }
        LOGGER.info("[Hotwire] {} classes reading {} statics made again were read anew in {} ms (found in {} ms)",
                readers.size(), written.size(), (System.nanoTime() - began) / 1_000_000, (found - began) / 1_000_000);
    }

    private static boolean isOf(Class<?> type, Collection<String> mods) {
        String mod = mods.isEmpty() ? null : Owners.findModOrShipper(type);
        return mod != null && mods.contains(mod);
    }

    private static void readBack(Instrumentation instrumentation, List<Class<?>> readers, Set<Class<?>> refused) {
        if (readers.isEmpty()) {
            return;
        }
        try {
            synchronized (ClassRebuilder.REDEFINING) {
                instrumentation.retransformClasses(readers.toArray(Class<?>[]::new));
            }
        } catch (UnmodifiableClassException | RuntimeException | LinkageError | InternalError e) {
            if (readers.size() > 1) {
                int half = readers.size() / 2;
                readBack(instrumentation, readers.subList(0, half), refused);
                readBack(instrumentation, readers.subList(half, readers.size()), refused);
                return;
            }
            Class<?> reader = readers.get(0);
            refused.add(reader);
            LOGGER.warn("[Hotwire] {} keeps the old value of a static it reads compiled in: {}", reader.getName(),
                    e.toString());
        }
    }
}
