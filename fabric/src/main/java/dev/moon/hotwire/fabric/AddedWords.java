package dev.moon.hotwire.fabric;

import dev.moon.hotwire.fabric.version.Spellings;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AddedWords {
    private static final Logger LOGGER = LoggerFactory.getLogger(AddedWords.class);
    private static final String ENGLISH = "en_us";

    private AddedWords() {
    }

    public static void addFor(List<String> ids) {
        Minecraft game = Minecraft.getInstance();
        if (game.options == null) {
            return;
        }
        Language table = Language.getInstance();
        Map<String, String> words = new HashMap<>();
        for (String id : ids) {
            FabricLoader.getInstance().getModContainer(id).flatMap(mod -> mod.findPath("assets")).ifPresent(assets -> {
                read(assets, ENGLISH, words);
                if (!ENGLISH.equals(game.options.languageCode)) {
                    read(assets, game.options.languageCode, words);
                }
            });
        }
        words.keySet().removeIf(table::has);
        if (words.isEmpty()) {
            return;
        }
        Spellings.injectLanguage(new AddedLanguage(table, words));
        LOGGER.info("[Hotwire] {} words of {} are in the language table before their start", words.size(), ids);
    }

    private static void read(Path assets, String code, Map<String, String> into) {
        try (Stream<Path> spaces = Files.list(assets)) {
            for (Path space : spaces.toList()) {
                Path file = space.resolve("lang").resolve(code + ".json");
                if (Files.isRegularFile(file)) {
                    try (InputStream in = Files.newInputStream(file)) {
                        Language.loadFromJson(in, into::put);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("[Hotwire] the words in {} could not be read: {}", assets, e.toString());
        }
    }

    private static final class AddedLanguage extends Language {
        private final Language table;
        private final Map<String, String> added;

        AddedLanguage(Language table, Map<String, String> added) {
            this.table = table;
            this.added = Map.copyOf(added);
        }

        @Override
        public String getOrDefault(String key, String fallback) {
            return this.table.has(key) ? this.table.getOrDefault(key, fallback) : this.added.getOrDefault(key,
                    fallback);
        }

        @Override
        public boolean has(String key) {
            return this.table.has(key) || this.added.containsKey(key);
        }

        @Override
        public boolean isDefaultRightToLeft() {
            return this.table.isDefaultRightToLeft();
        }

        @Override
        public FormattedCharSequence getVisualOrder(FormattedText text) {
            return this.table.getVisualOrder(text);
        }
    }
}
