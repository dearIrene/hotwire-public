package dev.moon.hotwire.fabric;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.Reader;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

final class AtlasSources {
    private final Set<String> folders = new HashSet<>();
    private final Set<String> singles = new HashSet<>();
    private boolean unknown;

    private AtlasSources() {
    }

    static AtlasSources read(ResourceManager manager) {
        AtlasSources read = new AtlasSources();
        for (List<Resource> stack : manager.listResourceStacks("atlases", id -> id.getPath().endsWith(".json"))
                .values()) {
            for (Resource one : stack) {
                try (Reader in = one.openAsReader()) {
                    read.add(JsonParser.parseReader(in));
                } catch (IOException | JsonParseException | IllegalStateException e) {
                    read.unknown = true;
                }
            }
        }
        return read;
    }

    private void add(JsonElement file) {
        if (!file.isJsonObject() || !file.getAsJsonObject().has("sources")) {
            this.unknown = true;
            return;
        }
        for (JsonElement each : file.getAsJsonObject().getAsJsonArray("sources")) {
            JsonObject source = each.getAsJsonObject();
            String type = source.get("type").getAsString();
            switch (type.startsWith("minecraft:") ? type.substring(10) : type) {
                case "directory" -> this.folders.add(source.get("source").getAsString() + "/");
                case "single", "unstitch" -> this.singles.add(named(source.get("resource").getAsString()));
                case "paletted_permutations" -> source.getAsJsonArray("textures")
                        .forEach(texture -> this.singles.add(named(texture.getAsString())));

                case "filter" -> { }
                default -> this.unknown = true;
            }
        }
    }

    private static String named(String id) {
        return id.indexOf(':') < 0 ? "minecraft:" + id : id;
    }

    boolean takes(String namespace, String name) {
        if (this.unknown) {
            return true;
        }
        String plain = name.endsWith(".png") ? name.substring(0, name.length() - 4) : name;
        return this.singles.contains(namespace + ":" + plain) || this.folders.stream().anyMatch(plain::startsWith);
    }
}
