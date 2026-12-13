package dev.moon.hotwire.redefine;

import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.util.Arrays;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

public final class NextRedefinition {
    private static final NextRedefinition NEXT = new NextRedefinition();

    private @Nullable ClassDefinition waiting;

    private @Nullable Consumer<@Nullable String> told;

    private NextRedefinition() {
    }

    public static void offer(ClassDefinition change, Consumer<@Nullable String> told) {
        synchronized (NEXT) {
            NEXT.waiting = change;
            NEXT.told = told;
        }
    }

    static void redefine(Instrumentation instrumentation, ClassDefinition[] given)
            throws ClassNotFoundException, UnmodifiableClassException {
        ClassDefinition[] definitions = given.clone();
        for (int at = 0; at < definitions.length; at++) {
            Class<?> type = definitions[at].getDefinitionClass();
            definitions[at] = new ClassDefinition(type, OldClasses.frameForRedefinition(
                    definitions[at].getDefinitionClassFile(), type.getClassLoader()));
        }
        ClassDefinition along;
        Consumer<@Nullable String> tell;
        synchronized (NEXT) {
            along = NEXT.waiting;
            tell = NEXT.told;
            if (along == null || tell == null || definitions.length == 0 || isAmong(along, definitions)) {
                along = null;
            } else {
                NEXT.waiting = null;
                NEXT.told = null;
            }
        }
        if (along == null || tell == null) {
            instrumentation.redefineClasses(definitions);
            return;
        }
        ClassDefinition[] all = Arrays.copyOf(definitions, definitions.length + 1);
        all[definitions.length] = along;
        try {
            instrumentation.redefineClasses(all);
        } catch (ClassNotFoundException | UnmodifiableClassException | RuntimeException | LinkageError
                | InternalError e) {
            tell.accept(e.toString());
            instrumentation.redefineClasses(definitions);
            return;
        }
        tell.accept(null);
    }

    private static boolean isAmong(ClassDefinition along, ClassDefinition[] definitions) {
        for (ClassDefinition definition : definitions) {
            if (definition.getDefinitionClass().equals(along.getDefinitionClass())) {
                return true;
            }
        }
        return false;
    }
}
