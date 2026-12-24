package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class SwitchTables {
    private static final Logger LOGGER = LoggerFactory.getLogger(SwitchTables.class);

    private SwitchTables() {
    }

    static void fill(Class<?> type, byte @Nullable [] bytes) {
        if (bytes == null || !isAllTables(ClassHeader.of(bytes)) || !FieldSlots.isSetUp(type)) {
            return;
        }
        try {
            Class<?> made = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                    .defineHiddenClass(bytes, true, MethodHandles.Lookup.ClassOption.NESTMATE).lookupClass();
            for (Field field : made.getDeclaredFields()) {
                Field running = ChangedStatics.findField(type, field.getName());
                if (running != null) {
                    field.setAccessible(true);
                    running.setAccessible(true);
                    int[] now = (int[]) field.get(null);
                    int[] table = (int[]) running.get(null);
                    System.arraycopy(now, 0, table, 0, Math.min(now.length, table.length));
                }
            }
            LOGGER.debug("[Hotwire] the switches of {} take the numbers of their new code", type.getName());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] The switches of {} keep the numbers of their old code", type.getName(), e);
        }
    }

    private static boolean isAllTables(ClassHeader header) {
        List<ClassHeader.Member> methods = header.methods();
        return !header.fields().isEmpty() && methods.size() == 1 && methods.getFirst().name().equals("<clinit>")
                && header.fields().stream().allMatch(field -> field.isStatic() && field.desc().equals("[I")
                        && (field.access() & Opcodes.ACC_SYNTHETIC) != 0);
    }
}
