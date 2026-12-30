package dev.moon.hotwire.report;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.classfile.MixinUid;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

public record StartCause(String thrown, @Nullable String mod, boolean hotwire, List<String> named) {
    private static final List<String> NOT_A_MOD = List.of("java.", "javax.", "jdk.", "sun.", "com.sun.",
            "net.fabricmc.loader.", "org.spongepowered.", "com.llamalad7.", "net.minecraft.", "com.mojang.",
            "com.google.", "io.netty.", "it.unimi.", "org.lwjgl.", "org.slf4j.", "org.apache.", "kotlin.", "kotlinx.");
    private static final String OWN = "dev.moon.hotwire.";

    private static final List<String> MARKS = List.of("Minecraft has crashed!", "---- Minecraft Crash Report ----",
            "/FATAL]");

    private static final List<String> NOT_FOUND = List.of("Scanned 0 target(s)", "No candidates were found matching");
    private static final List<String> LINKAGE = List.of("java.lang.LinkageError", "java.lang.VerifyError",
            "java.lang.ClassFormatError", "java.lang.BootstrapMethodError", "java.lang.IncompatibleClassChangeError",
            "java.lang.AbstractMethodError", "java.lang.NoSuchMethodError", "java.lang.NoSuchFieldError",
            "java.lang.IllegalAccessError", "java.lang.NoClassDefFoundError", "java.lang.ClassNotFoundException",
            "java.lang.ClassCastException", "java.lang.ExceptionInInitializerError");

    public static @Nullable StartCause find(String log, Function<String, @Nullable String> modOf) {
        String trace = findLastTrace(log);
        if (trace == null) {
            return null;
        }

        List<String> throwsIn = new ArrayList<>();
        List<List<String>> framesOf = new ArrayList<>();
        for (String line : trace.lines().toList()) {
            if (throwsIn.isEmpty()) {
                if (isThrowLine(line)) {
                    throwsIn.add(line.strip());
                    framesOf.add(new ArrayList<>());
                }
            } else if (line.startsWith("Caused by: ")) {
                throwsIn.add(line.substring("Caused by: ".length()));
                framesOf.add(new ArrayList<>());
            } else if (line.startsWith("\tat ") || line.startsWith("    at ")) {
                framesOf.getLast().add(line.strip());
            } else if (line.isEmpty() || !Character.isWhitespace(line.charAt(0))) {
                break;
            }
        }
        if (throwsIn.isEmpty()) {
            return null;
        }
        boolean hotwire = false;
        String mod = null;
        for (int at = framesOf.size() - 1; at >= 0; at--) {
            for (String frame : framesOf.get(at)) {
                String method = findMethod(frame);
                if (method == null) {
                    continue;
                }
                String type = method.substring(0, method.lastIndexOf('.'));
                String handlerMod = findHandlerMod(method.substring(method.lastIndexOf('.') + 1));
                boolean own = type.startsWith(OWN) || GameNames.isHotwire(handlerMod);
                hotwire |= own;
                if (mod == null) {
                    mod = own ? "hotwire" : handlerMod != null ? handlerMod
                            : NOT_A_MOD.stream().anyMatch(type::startsWith) ? null : modOf.apply(type);
                }
            }
        }
        return new StartCause(throwsIn.getLast(), mod, hotwire, mod == null ? Diagnosis.findNamedMods(throwsIn)
                : List.of());
    }

    public boolean isOtherVersion() {
        return this.isMissingGameClass() || ((this.thrown.startsWith("java.lang.NoSuchMethodError")
                || this.thrown.startsWith("java.lang.NoSuchFieldError")) && namesGame(this.thrown));
    }

    public boolean isMissingGameClass() {
        return (this.thrown.startsWith("java.lang.NoClassDefFoundError")
                || this.thrown.startsWith("java.lang.ClassNotFoundException")) && namesGame(this.thrown)
                && !this.thrown.contains("Could not initialize class");
    }

    public @Nullable String findMissingClass() {
        if ((!this.thrown.startsWith("java.lang.NoClassDefFoundError: ")
                && !this.thrown.startsWith("java.lang.ClassNotFoundException: "))
                || this.thrown.contains("Could not initialize class")) {
            return null;
        }
        String name = this.thrown.substring(this.thrown.indexOf(": ") + 2).split("\\s", 2)[0];
        return name.isEmpty() ? null : name.replace('.', '/') + ".class";
    }

    public boolean isLinkage() {
        return LINKAGE.stream().anyMatch(this.thrown::startsWith);
    }

    public boolean isOtherMods() {
        return !this.hotwire && ((this.mod != null && !GameNames.isHotwire(this.mod)
                && (!this.isLinkage() || this.isMissingGameClass())) || this.isMissedMixin());
    }

    public boolean isMissedMixin() {
        return !this.hotwire && this.mod == null && this.named.size() == 1
                && !GameNames.isHotwire(this.named.getFirst()) && this.thrown.startsWith("org.spongepowered.")
                && NOT_FOUND.stream().anyMatch(this.thrown::contains);
    }

    public @Nullable String findMod() {
        return this.mod != null ? this.mod : this.named.size() == 1 ? this.named.getFirst() : null;
    }

    private static boolean namesGame(String thrown) {
        return thrown.contains("net/minecraft/") || thrown.contains("net.minecraft.") || thrown.contains("com/mojang/")
                || thrown.contains("com.mojang.");
    }

    private static @Nullable String findLastTrace(String log) {
        for (String mark : MARKS) {
            int from = log.length();
            while (from > 0) {
                int at = log.lastIndexOf(mark, from - 1);
                if (at < 0) {
                    break;
                }
                int line = log.lastIndexOf('\n', at) + 1;
                String rest = log.substring(line);
                if (rest.contains("\n\tat ") || rest.contains("\n    at ")) {
                    return rest;
                }
                from = at;
            }
        }
        return null;
    }

    private static boolean isThrowLine(String line) {
        int colon = line.indexOf(':');
        String type = colon < 0 ? line : line.substring(0, colon);
        return type.indexOf(' ') < 0 && type.indexOf('.') > 0 && (type.endsWith("Exception") || type.endsWith("Error")
                || type.endsWith("Throwable"));
    }

    private static @Nullable String findMethod(String frame) {
        int end = frame.indexOf('(');
        if (end < 0) {
            return null;
        }
        String method = frame.substring(Math.max(3, frame.lastIndexOf('/', end) + 1), end);
        return method.lastIndexOf('.') > 0 ? method : null;
    }

    static @Nullable String findHandlerMod(String name) {
        String[] parts = name.split("[$]", -1);
        for (int at = 1; at + 2 < parts.length; at++) {
            if (MixinUid.isAt(parts[at] + "$", 0) && !parts[at + 1].isEmpty()) {
                return parts[at + 1];
            }
        }
        return null;
    }
}
