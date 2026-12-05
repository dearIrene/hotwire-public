package dev.moon.hotwire.seam;

import org.jspecify.annotations.Nullable;

public record SharedMod(String mod, boolean on, String version, String project) {
    public static final int LONGEST = 64;

    public static @Nullable SharedMod of(String mod, boolean on, String version, String project) {
        boolean known = project.isEmpty() || (project.length() == 8 && isAll(project, 0, ""));
        return mod.length() >= 2 && mod.length() <= LONGEST && mod.charAt(0) >= 'a' && mod.charAt(0) <= 'z'
                && isAll(mod, 1, "_-") && isLower(mod) && !version.isEmpty() && version.length() <= LONGEST
                && isAll(version, 0, "._+-") && known ? new SharedMod(mod, on, version, project) : null;
    }

    private static boolean isAll(String text, int from, String others) {
        for (int at = from; at < text.length(); at++) {
            char c = text.charAt(at);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || others.indexOf(c) >= 0)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isLower(String text) {
        for (int at = 0; at < text.length(); at++) {
            if (text.charAt(at) >= 'A' && text.charAt(at) <= 'Z') {
                return false;
            }
        }
        return true;
    }
}
