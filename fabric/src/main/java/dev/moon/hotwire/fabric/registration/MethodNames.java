package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.registration.Fields;
import java.lang.reflect.Method;
import org.objectweb.asm.Type;

final class MethodNames {
    private MethodNames() {
    }

    static String find(Class<?> owner, String desc, int access, String fallback) {
        byte[] bytes = Fields.findClassBytes(owner);
        if (bytes != null) {
            for (ClassHeader.Member method : ClassHeader.of(bytes).methods()) {
                if (method.desc().equals(desc) && (method.access() & access) == access) {
                    return method.name();
                }
            }
            return fallback;
        }
        for (Method method : owner.getDeclaredMethods()) {
            if (Type.getMethodDescriptor(method).equals(desc) && (method.getModifiers() & access) == access) {
                return method.getName();
            }
        }
        return fallback;
    }
}
