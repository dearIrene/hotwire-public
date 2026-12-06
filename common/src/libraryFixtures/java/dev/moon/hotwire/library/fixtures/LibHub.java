package dev.moon.hotwire.library.fixtures;

import java.util.LinkedHashMap;
import java.util.Map;

public final class LibHub {
    public static final Map<String, Gate> BY_ID = new LinkedHashMap<>();

    private LibHub() {
    }

    public static boolean isModThere() {
        try {
            Class.forName("dev.moon.hotwire.mixin.fixtures.loader.ModHook", false, LibHub.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    public static final class Gate {
        private final String id;

        public Gate(String id) {
            this.id = id;
        }

        public String getId() {
            return this.id;
        }
    }
}
