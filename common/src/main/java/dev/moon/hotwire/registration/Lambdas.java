package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.jvm.ClassMemo;
import dev.moon.hotwire.rebuild.ConstantPools;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.HandlerGuards;
import dev.moon.hotwire.redefine.Linker;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;

public final class Lambdas {
    private final Instrumentation instrumentation;
    private boolean asked;
    private @Nullable ConstantPools pools;

    private final ClassMemo<Optional<String>> told = new ClassMemo<>() {
        @Override
        protected Optional<String> computeValue(Class<?> type) {
            return Optional.ofNullable(Lambdas.this.tell(type));
        }
    };

    public Lambdas(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
    }

    private static volatile Predicate<String> patched = name -> true;

    public static void readPatchedWith(Predicate<String> isPatched) {
        patched = isPatched;
    }

    static boolean isPatched(String internalName) {
        return patched.test(internalName);
    }

    public @Nullable String findModOf(Class<?> type) {
        return this.told.get(type).orElse(null);
    }

    private @Nullable String tell(Class<?> type) {
        Class<?> maker = type.isHidden() ? Linker.findSpunMaker(type) : null;
        String made = maker == null ? null : Owners.findModOf(maker);
        if (made != null) {
            return made;
        }
        Method spun = type.isHidden() ? Linker.findSpunBody(type) : null;
        if (spun != null) {
            return MergedMembers.findMergedMod(spun);
        }
        if (!type.isHidden() || !type.getName().contains("$$Lambda")) {
            return null;
        }
        Class<?> host = type.getNestHost();
        String[] member = this.findTarget(type, host);
        if (member == null) {
            return this.findModCalled(type, host);
        }
        String target = member[1];

        String hostName = Type.getInternalName(host);
        if (!patched.test(hostName) && HandlerGuards.getPresentMixins(hostName).isEmpty()) {
            return MergedMembers.findMergedModByName(target);
        }

        MergedMembers.Marks marks = MergedMembers.findMarks(host);
        if (marks != null) {
            return marks.findMergedMod(target, member[2]);
        }
        try {
            for (Method method : host.getDeclaredMethods()) {
                if (method.getName().equals(target)) {
                    return MergedMembers.findMergedMod(method);
                }
            }
        } catch (LinkageError e) {
        }
        return null;
    }

    private @Nullable String findModCalled(Class<?> lambda, Class<?> host) {
        ConstantPools opened = this.open();
        String hostMod = Owners.findModOrShipper(host);
        if (opened == null || (hostMod != null && !hostMod.equals(GameNames.MINECRAFT)
                && !GameNames.isHotwire(hostMod))) {
            return null;
        }
        String hostName = Type.getInternalName(host);
        for (String[] member : opened.getMembers(lambda)) {
            if (member[0].equals(hostName) || member[1].startsWith("<")) {
                continue;
            }

            Class<?> named = Fields.findLoadedNamed(member[0].replace('/', '.'));
            String mod = named == null ? null : Owners.findModOf(named);
            if (mod != null) {
                return mod;
            }
        }
        return null;
    }

    static @Nullable Object findWrapped(Object lambda, Class<?> type, String mod) {
        return findWrapped(lambda, type, mod, false);
    }

    public static @Nullable Object findWrapped(Object lambda, Class<?> type, String mod, boolean wide) {
        Object found = null;
        for (FieldSlots.Slot field : Fields.getDeclared(lambda.getClass())) {
            boolean entry = Map.Entry.class.isAssignableFrom(field.getType());
            if (field.isStatic() || (!entry && !type.isAssignableFrom(field.getType())
                    && !(wide && field.getType().isAssignableFrom(type)))) {
                continue;
            }
            try {
                Object value = field.get(lambda);
                if (entry) {
                    value = value instanceof Map.Entry<?, ?> one && type.isInstance(one.getValue()) ? one.getValue()
                            : null;
                } else if (!type.isInstance(value)) {
                    value = null;
                }
                if (value != null && !mod.equals(Owners.findModOf(value.getClass()))) {
                    if (found != null) {
                        return null;
                    }
                    found = value;
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return found;
    }

    private String @Nullable [] findTarget(Class<?> lambda, Class<?> host) {
        ConstantPools opened = this.open();
        if (opened == null) {
            return null;
        }
        String hostName = Type.getInternalName(host);
        for (String[] member : opened.getMembers(lambda)) {
            if (member[0].equals(hostName) && !member[1].startsWith("<")) {
                return member;
            }
        }
        return null;
    }

    synchronized @Nullable ConstantPools open() {
        if (!this.asked) {
            this.asked = true;
            this.pools = ConstantPools.open(this.instrumentation);
        }
        return this.pools;
    }
}
