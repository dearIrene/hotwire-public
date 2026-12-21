package dev.moon.hotwire.classfile;

public final class MixinUid {
    private MixinUid() {
    }

    public static boolean isAt(String name, int at) {
        if (at < 0 || name.length() <= at + 6 || name.charAt(at + 6) != '$' || name.startsWith("lambda", at)) {
            return false;
        }
        for (int one = at; one < at + 6; one++) {
            char letter = name.charAt(one);
            boolean fits = one < at + 3 ? letter >= 'a' && letter <= 'z' : Character.digit(letter, 16) >= 0
                    && !Character.isUpperCase(letter);
            if (!fits) {
                return false;
            }
        }
        return true;
    }
}
