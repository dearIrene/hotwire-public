package dev.moon.hotwire.classfile;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

public final class Refmap {
    public static final Refmap NONE = new Refmap(null);

    private byte @Nullable [] unread;
    private Map<String, String> classes = Map.of();

    public Refmap(byte @Nullable [] json) {
        this.unread = json;
    }

    public synchronized String getTarget(String mixin, String written) {
        if (this.unread != null) {
            this.classes = readClasses(this.unread);
            this.unread = null;
        }
        return this.classes.getOrDefault(mixin + ' ' + written, written).replace('.', '/');
    }

    private static Map<String, String> readClasses(byte[] json) {
        Map<String, String> classes = new HashMap<>();
        try {
            if (JsonParser.parseString(new String(json, StandardCharsets.UTF_8)) instanceof JsonObject root
                    && root.get("mappings") instanceof JsonObject mixins) {
                mixins.entrySet().forEach(mixin -> {
                    if (mixin.getValue() instanceof JsonObject names) {
                        names.entrySet().forEach(name -> {
                            if (name.getValue() instanceof JsonPrimitive mapped && isClass(mapped.getAsString())) {
                                classes.put(mixin.getKey() + ' ' + name.getKey(), mapped.getAsString());
                            }
                        });
                    }
                });
            }
        } catch (JsonParseException e) {
            return Map.of();
        }
        return classes;
    }

    private static boolean isClass(String mapped) {
        return mapped.indexOf('(') < 0 && mapped.indexOf(':') < 0;
    }
}
