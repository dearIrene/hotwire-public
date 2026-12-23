package dev.moon.hotwire.redefine;

import org.jspecify.annotations.Nullable;

public final class EarlyCasts {
    private static final String OWN = "dev/moon/hotwire/";

    private EarlyCasts() {
    }

    @SuppressWarnings("ReferenceEquality")
    public static byte @Nullable [] bridge(String internalName, byte[] bytes) {
        if (internalName.startsWith(OWN)) {
            return null;
        }
        byte[] made = ReflectionBridge.rewriteAsks(bytes);
        return made == bytes ? null : made;
    }
}
