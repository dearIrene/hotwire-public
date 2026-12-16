package dev.moon.hotwire.fabric.add;

import dev.moon.hotwire.add.AddGame;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.jar.PluginQuestions;
import dev.moon.hotwire.rebuild.TransformerChain;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.update.LiveNames;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.throwables.MixinError;

public final class LivePlugins {
    private static final Logger LOGGER = LoggerFactory.getLogger(LivePlugins.class);

    private static final Map<String, String> RAN = new ConcurrentHashMap<>();

    private static final Map<String, Set<String>> ANSWERED = new ConcurrentHashMap<>();

    private static final Map<String, IMixinConfigPlugin> BY_CONFIG = new ConcurrentHashMap<>();
    private static final Map<String, IMixinConfigPlugin> BY_PACKAGE = new ConcurrentHashMap<>();

    private LivePlugins() {
    }

    public static @Nullable IMixinConfigPlugin findPlugin(String config) {
        return BY_CONFIG.get(config);
    }

    public static @Nullable IMixinConfigPlugin findPluginByPackage(String mixinPackage) {
        return BY_PACKAGE.get(mixinPackage);
    }

    public static @Nullable Set<String> findAnswers(String config) {
        return ANSWERED.get(config);
    }

    static void run(ModManifest manifest, Path jar) {
        List<PluginQuestions> all;
        try {
            all = PluginQuestions.read(jar, manifest);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] {}'s mixin plugins could not be read to run in the game", manifest.id(), e);
            return;
        }

        boolean ownExtras = OwnExtras.isOffered(jar);

        Tripwire.expect(Set.of(manifest.id()), () -> Tripwire.runAsHotwire(() -> {
            for (PluginQuestions questions : all) {
                if (RAN.putIfAbsent(questions.config(), "") == null) {
                    ask(questions, ownExtras);
                }
            }
        }));
    }

    private static void load(IMixinConfigPlugin plugin, String pkg, boolean ownExtras) {
        if (ownExtras) {
            try {
                OwnExtras.runOffered(() -> plugin.onLoad(pkg));
                return;
            } catch (ExceptionInInitializerError | NoClassDefFoundError e) {
                LOGGER.debug("[Hotwire] the game's MixinExtras could not be opened to a mod's own", e);
            }
        }
        plugin.onLoad(pkg);
    }

    public static @Nullable String findRefmap(String config) {
        String refmap = RAN.get(config);
        return refmap == null || refmap.isEmpty() ? null : refmap;
    }

    private static void ask(PluginQuestions questions, boolean ownExtras) {
        boolean passing = false;
        try {
            Class<?> type;
            try {
                type = Class.forName(questions.plugin(), true, LivePlugins.class.getClassLoader());
            } catch (RuntimeException | LinkageError e) {
                if (!TransformerChain.isRefusedByMixin(e)) {
                    throw e;
                }

                passing = true;
                TransformerChain.passRefusals(true);
                type = Class.forName(questions.plugin(), true, LivePlugins.class.getClassLoader());
            }
            IMixinConfigPlugin plugin = type.asSubclass(IMixinConfigPlugin.class).getDeclaredConstructor()
                    .newInstance();
            load(plugin, questions.pkg(), ownExtras);
            if (questions.asksRefmap()) {
                String refmap = plugin.getRefMapperConfig();
                RAN.put(questions.config(), refmap == null ? "" : refmap);
            }
            Set<String> mine = new TreeSet<>();
            Set<String> accepted = new TreeSet<>();
            int asked = askAbout(plugin, questions.listed(), questions, mine, accepted);

            List<String> more = plugin.getMixins();
            if (more != null) {
                for (String name : more) {
                    String mixin = questions.pkg() + "." + name;
                    mine.addAll(questions.targets().getOrDefault(mixin, Set.of()));
                    if (!questions.listed().contains(mixin)) {
                        accepted.add(mixin);
                    }
                }
            }
            plugin.acceptTargets(Collections.unmodifiableSet(mine), Set.of());
            ANSWERED.put(questions.config(), Set.copyOf(accepted));
            BY_CONFIG.put(questions.config(), plugin);
            BY_PACKAGE.put(questions.pkg().endsWith(".") ? questions.pkg().substring(0, questions.pkg().length() - 1)
                    : questions.pkg(), plugin);
            LOGGER.info("[Hotwire] {}'s plugin ran in the game as at a launch, asked about {} mixins and gave {}",
                    questions.config(), asked, more == null ? 0 : more.size());
        } catch (MixinError e) {
            RAN.remove(questions.config());
            throw new AddGame.StartOnlyException(questions.config(), e);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] {}'s plugin failed as it ran in the game, so what it sets up for the mod's own code"
                    + " may be missing", questions.config(), e);
        } finally {
            if (passing) {
                TransformerChain.passRefusals(false);
            }
        }
    }

    private static int askAbout(IMixinConfigPlugin plugin, List<String> mixins, PluginQuestions questions,
            Set<String> mine, Set<String> accepted) {
        for (String mixin : mixins) {
            Set<String> targets = questions.targets().getOrDefault(mixin, Set.of());
            boolean applies = targets.isEmpty();

            String named = String.valueOf(LiveNames.findOwnName(mixin));
            for (String target : targets) {
                applies |= plugin.shouldApplyMixin(target, named);
                mine.add(target);
            }
            if (applies) {
                accepted.add(mixin);
            }
        }
        return mixins.size();
    }
}
