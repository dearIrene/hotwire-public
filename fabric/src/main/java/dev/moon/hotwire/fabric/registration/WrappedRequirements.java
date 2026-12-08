package dev.moon.hotwire.fabric.registration;

import com.mojang.brigadier.tree.CommandNode;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.FinalWrites;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.Lambdas;
import dev.moon.hotwire.registration.Owners;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class WrappedRequirements {
    private static final Logger LOGGER = LoggerFactory.getLogger(WrappedRequirements.class);

    private static final int DEPTH = 8;

    private WrappedRequirements() {
    }

    static Runnable giveBack(CommandNode<?> command, String mod) {
        List<BooleanSupplier> undo = new ArrayList<>();
        visit(command, mod, DEPTH, Collections.newSetFromMap(new IdentityHashMap<>()), undo);
        if (undo.isEmpty()) {
            return () -> { };
        }
        String name = command.getName();
        LOGGER.info("[Hotwire] /{} checks with what {} of {}'s wrappers held until its on", name, undo.size(), mod);
        return () -> {
            long back = undo.stream().filter(BooleanSupplier::getAsBoolean).count();
            LOGGER.info("[Hotwire] /{} checks with {} of {} of {}'s wrappers again", name, back, undo.size(),
                    mod);
        };
    }

    private static void visit(CommandNode<?> node, String mod, int depth, Set<Object> seen,
            List<BooleanSupplier> undo) {
        if (depth == 0 || !seen.add(node)) {
            return;
        }
        Object check = node.getRequirement();
        if (check != null && seen.add(check)) {
            giveBackIn(check, mod, undo);
        }
        for (CommandNode<?> child : node.getChildren()) {
            visit(child, mod, depth - 1, seen, undo);
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private static void giveBackIn(Object check, String mod, List<BooleanSupplier> undo) {
        for (FieldSlots.Slot field : Fields.getReferenceFields(check.getClass(), false)) {
            Object value;
            try {
                value = field.get(check);
            } catch (IllegalAccessException | RuntimeException e) {
                continue;
            }
            if (value == null) {
                continue;
            }
            boolean proxied = Proxy.isProxyClass(value.getClass());
            Object calls = proxied ? Proxy.getInvocationHandler(value) : value;
            Object inner = mod.equals(Owners.findModOf(calls.getClass().getNestHost()))
                    ? Lambdas.findWrapped(calls, field.getType(), mod, proxied) : null;
            if (inner == null) {
                continue;
            }
            try {
                FinalWrites.write(field.asField(), check, inner);
            } catch (ReflectiveOperationException | RuntimeException e) {
                LOGGER.info("[Hotwire] {}.{} keeps {}'s wrapper: {}", check.getClass().getSimpleName(), field.getName(),
                        mod, e.toString());
                continue;
            }
            undo.add(() -> {
                try {
                    if (field.get(check) != inner) {
                        return false;
                    }
                    FinalWrites.write(field.asField(), check, value);
                    return true;
                } catch (ReflectiveOperationException | RuntimeException e) {
                    LOGGER.info("[Hotwire] {}.{} was not given {}'s wrapper back: {}",
                            check.getClass().getSimpleName(), field.getName(), mod, e.toString());
                    return false;
                }
            });
        }
    }
}
