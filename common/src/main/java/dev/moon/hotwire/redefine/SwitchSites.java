package dev.moon.hotwire.redefine;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Optional;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;

final class SwitchSites {
    private static final String JAVA = "java/lang/runtime/SwitchBootstraps";
    private static final String ENUM_SWITCH = "enumSwitch";
    private static final Handle LINK = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkSwitch",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                    + "[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;", false);

    private static final char CLASS = 'c';
    private static final char TEXT = 's';

    private SwitchSites() {
    }

    static boolean rewrite(InvokeDynamicInsnNode site, Predicate<String> isBridged) {
        boolean here = site.bsm.equals(LINK);
        if (!here && !site.bsm.getOwner().equals(JAVA)) {
            return false;
        }
        boolean named = isBridged(Type.getArgumentTypes(site.desc)[0], isBridged);
        for (Object label : site.bsmArgs) {
            named |= isBridged(label, isBridged);
        }
        if (!named) {
            return false;
        }
        for (int i = 0; i < site.bsmArgs.length; i++) {
            if (isBridged(site.bsmArgs[i], isBridged)) {
                site.bsmArgs[i] = CLASS + ((Type) site.bsmArgs[i]).getInternalName();
            } else if (!here && site.bsmArgs[i] instanceof String text) {
                site.bsmArgs[i] = TEXT + text;
            }
        }
        if (!here) {
            site.name = site.bsm.getName();
            site.bsm = LINK;
        }
        return true;
    }

    private static boolean isBridged(Object label, Predicate<String> isBridged) {
        return label instanceof Type type && type.getSort() == Type.OBJECT && isBridged.test(type.getInternalName());
    }

    static CallSite link(MethodHandles.Lookup caller, String name, MethodType type, Object... labels)
            throws ReflectiveOperationException {
        Object[] read = labels.clone();
        for (int i = 0; i < read.length; i++) {
            if (read[i] instanceof String text) {
                String rest = text.substring(1);
                read[i] = text.charAt(0) == CLASS ? new Kind(Class.forName(rest.replace('/', '.'), false,
                        caller.lookupClass().getClassLoader()), rest)
                        : name.equals(ENUM_SWITCH) ? new Constant(rest) : rest;
            }
        }
        MethodHandle pick = MethodHandles.lookup().findStatic(SwitchSites.class, "pick",
                MethodType.methodType(int.class, Object[].class, Object.class, int.class));
        return new ConstantCallSite(MethodHandles.insertArguments(pick, 0, (Object) read).asType(type));
    }

    static int pick(Object[] labels, @Nullable Object target, int from) {
        if (target == null) {
            return -1;
        }
        for (int i = from; i < labels.length; i++) {
            if (takes(labels[i], target)) {
                return i;
            }
        }
        return labels.length;
    }

    private static boolean takes(Object label, Object target) {
        return switch (label) {
            case Kind kind -> kind.type().isInstance(target)
                    || Linker.carriesClass(kind.name(), target.getClass());
            case Class<?> type -> type.isInstance(target);
            case Constant constant -> target instanceof Enum<?> one && one.name().equals(constant.name());
            case Enum.EnumDesc<?> constant -> target instanceof Enum<?> one
                    && one.describeConstable().equals(Optional.of(constant));
            case Integer number -> (target instanceof Number one && one.intValue() == number)
                    || (target instanceof Character letter && letter == number.intValue());
            default -> label.equals(target);
        };
    }

    private record Kind(Class<?> type, String name) {
    }

    private record Constant(String name) {
    }
}
