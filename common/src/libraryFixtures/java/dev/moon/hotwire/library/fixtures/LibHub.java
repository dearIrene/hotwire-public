package dev.moon.hotwire.library.fixtures;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class LibHub {
    public static final Map<String, Gate> BY_ID = new LinkedHashMap<>();

    public static final List<Object> WATCHING = new ArrayList<>();
    private static final String MOD_CLASS = "dev.moon.hotwire.mixin.fixtures.loader.ModHook";

    private LibHub() {
    }

    public static boolean isModThere() {
        try {
            Class.forName(MOD_CLASS, false, LibHub.class.getClassLoader());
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

    public static Method findRun() throws ReflectiveOperationException {
        return Class.forName(MOD_CLASS, false, LibHub.class.getClassLoader()).getMethod("run");
    }

    public static final class Watcher {
        public boolean isOn() {
            return LibHub.isModThere();
        }
    }

    public static final class Probe {
        private final Method method;

        public Probe(Method method) {
            this.method = method;
        }

        public Object call(Object on) throws ReflectiveOperationException {
            return this.method.invoke(on);
        }
    }
}
