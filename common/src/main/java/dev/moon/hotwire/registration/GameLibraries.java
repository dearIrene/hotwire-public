package dev.moon.hotwire.registration;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.jvm.ClassPathListing;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class GameLibraries {
    private static final boolean VERIFY = Flags.VERIFY_LIBRARIES;
    private static final Logger LOGGER = LoggerFactory.getLogger(GameLibraries.class);

    private GameLibraries() {
    }

    public static boolean has(String internalName, @Nullable String modJar) {
        int nested = internalName.indexOf('$');
        int length = nested < 0 ? internalName.length() : nested;
        if (!ClassPathListing.canHaveClass(internalName, length)) {
            if (VERIFY) {
                String file = internalName.substring(0, length) + ".class";
                if (ClassLoader.getSystemClassLoader().getResource(file) != null) {
                    LOGGER.warn("[Hotwire] the class path listing missed {}", file);
                }
            }
            return false;
        }
        String file = internalName.substring(0, length) + ".class";
        Path first = ClassPathListing.findFirstJar(file);
        if (first != null) {
            return modJar == null || !first.toString().contains(modJar);
        }
        URL own = ClassLoader.getSystemClassLoader().getResource(file);
        return own != null && (modJar == null || !own.toString().contains(modJar));
    }

    public static boolean has(byte[] name, int length, @Nullable String modJar) {
        int top = length;
        boolean ascii = true;
        for (int at = 0; at < length; at++) {
            if (name[at] == '$' && top == length) {
                top = at;
            }
            ascii &= name[at] >= 0;
        }
        if (ascii && !VERIFY && !ClassPathListing.canHaveClass(name, top)) {
            return false;
        }
        return has(new String(name, 0, length, StandardCharsets.UTF_8), modJar);
    }
}
