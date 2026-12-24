package dev.moon.hotwire.classfile;

public final class MixinUid {
    public static final String PATTERN =
            "(?!lambda)(?:[a-z]{3}[0-9a-f]{3}|[b-p][a-p]{3}[0-9][0-9a-f]{2})(?=\\$)";

    private MixinUid() {
    }

    public static boolean isAt(String name, int at) {
        return findEnd(name, at) >= 0;
    }

    public static int findEnd(String name, int at) {
        int end = at < 0 ? -1 : name.indexOf('$', at);
        int letters = end - at - 3;
        if (end < 0 || letters < 3 || letters > 4 || name.startsWith("lambda", at)) {
            return -1;
        }
        for (int one = at; one < at + letters; one++) {
            char letter = name.charAt(one);
            if (letter < 'a' || letter > (letters == 3 ? 'z' : 'p')) {
                return -1;
            }
        }
        for (int one = at + letters; one < end; one++) {
            char digit = name.charAt(one);
            if ((digit < '0' || digit > '9') && (digit < 'a' || digit > 'f')) {
                return -1;
            }
        }
        return letters == 3 || (name.charAt(at) != 'a' && name.charAt(at + letters) <= '9') ? end : -1;
    }
}
