package dev.moon.hotwire.redefine;

import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;

public final class EarlyCasts {
    private static final byte[] CLASS = makeEntry("java/lang/Class");
    private static final byte[][] ASKS = {makeEntry("cast"), makeEntry("isInstance"), makeEntry("isAssignableFrom")};
    private static final String OWN = "dev/moon/hotwire/";

    private EarlyCasts() {
    }

    private static byte[] makeEntry(String text) {
        byte[] utf = text.getBytes(StandardCharsets.UTF_8);
        byte[] made = new byte[utf.length + 3];
        made[0] = 1;
        made[1] = (byte) (utf.length >> 8);
        made[2] = (byte) utf.length;
        System.arraycopy(utf, 0, made, 3, utf.length);
        return made;
    }

    static boolean canAsk(byte[] bytes) {
        if (!ClassBytes.mentions(bytes, CLASS)) {
            return false;
        }
        for (byte[] ask : ASKS) {
            if (ClassBytes.mentions(bytes, ask)) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("ReferenceEquality")
    public static byte @Nullable [] bridge(String internalName, byte[] bytes) {
        if (internalName.startsWith(OWN) || !canAsk(bytes)) {
            return null;
        }
        byte[] made = ReflectionBridge.rewriteAsks(bytes);
        return made == bytes ? null : made;
    }
}
