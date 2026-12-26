package dev.moon.hotwire.update;

import dev.moon.hotwire.jar.WorldData;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.objectweb.asm.ClassReader;

final class StartKinds {
    private static final Pattern KIND = Pattern.compile("\"(?:type|\\w+_type|function|condition)\"\\s*:\\s*\""
            + "(?!minecraft:)([a-z0-9_.-]+):([a-z0-9_./-]+)\"");
    private static final int TEXT = 8;

    private StartKinds() {
    }

    static boolean isData(String path) {
        return path.endsWith(".json") && WorldData.isWorldData(path);
    }

    static List<String> find(Map<String, byte[]> running, Map<String, byte[]> incoming) {
        Set<String> kinds = new TreeSet<>();
        incoming.forEach((path, bytes) -> {
            if (isData(path)) {
                Matcher kind = KIND.matcher(new String(bytes, StandardCharsets.UTF_8));
                while (kind.find()) {
                    kinds.add(kind.group(1) + ":" + kind.group(2));
                }
            }
        });
        if (kinds.isEmpty()) {
            return List.of();
        }
        Set<String> had = findTexts(running);
        Set<String> has = findTexts(incoming);
        List<String> found = new ArrayList<>(kinds);
        found.removeIf(kind -> isAmong(kind, had) || !isAmong(kind, has));
        return found;
    }

    private static boolean isAmong(String kind, Set<String> texts) {
        return texts.contains(kind) || texts.contains(kind.substring(kind.indexOf(':') + 1));
    }

    private static Set<String> findTexts(Map<String, byte[]> entries) {
        Set<String> texts = new TreeSet<>();
        entries.forEach((path, bytes) -> {
            if (path.endsWith(".class")) {
                ClassReader reader = new ClassReader(bytes);
                char[] buffer = new char[reader.getMaxStringLength()];
                for (int item = 1; item < reader.getItemCount(); item++) {
                    int at = reader.getItem(item);
                    if (at > 0 && reader.readByte(at - 1) == TEXT) {
                        texts.add(reader.readUTF8(at, buffer));
                    }
                }
            }
        });
        return texts;
    }
}
