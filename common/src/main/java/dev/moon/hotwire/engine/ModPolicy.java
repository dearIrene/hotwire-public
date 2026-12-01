package dev.moon.hotwire.engine;

import com.google.common.base.Splitter;
import com.google.common.collect.Sets;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.plan.KnownUses;
import dev.moon.hotwire.plan.ModGraph;
import dev.moon.hotwire.plan.SwitchPlanner;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.ui.Lang;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import org.jspecify.annotations.Nullable;

public final class ModPolicy {
    public static final Set<String> BUILT_IN = Set.of("minecraft", "java", "fabricloader", "mixinextras");

    private static final String MODULE_MARK = "fabric-api:module-lifecycle";

    static final Set<String> NEVER_TOUCHED = Set.of("ixeris", "ferritecore", "c2me");
    private static final String NEVER_TOUCHED_PARTS = "c2me-";

    static final Set<String> ALWAYS_ON = Sets.difference(Set.of("sodium", "lithium", "phosphor", "vulkanmod",
            "modernfix", "debugify", "gnetum"), Set.copyOf(Splitter.on(',').omitEmptyStrings().trimResults()
            .splitToList(Flags.UNLOCK))).immutableCopy();

    private static volatile SwitchPlanner.NestedJars nestedJars = SwitchPlanner.NestedJars.AUTO;

    private static volatile @Nullable SeenUses seenUses;
    private static volatile Predicate<String> staying = mod -> false;

    private static volatile Set<String> stayingThrough = Set.of();

    private static volatile Predicate<String> gone = mod -> false;

    private ModPolicy() {
    }

    static boolean isGuarded(String id) {
        return id.equals(GameNames.HOTWIRE) || id.startsWith(GameNames.HOTWIRE + "-") || isFabricApi(id)
                || ALWAYS_ON.contains(id) || isNeverTouched(id);
    }

    public static boolean isNeverTouched(String id) {
        return NEVER_TOUCHED.contains(id) || id.startsWith(NEVER_TOUCHED_PARTS);
    }

    public static boolean isFabricApi(String id) {
        if (id.equals("fabric-api")) {
            return true;
        }
        Optional<ModContainer> container = FabricLoader.getInstance().getModContainer(id);
        if (container.isPresent() && container.get().getMetadata().containsCustomValue(MODULE_MARK)) {
            return true;
        }
        while (container.isPresent()) {
            if (container.get().getMetadata().getId().equals("fabric-api")) {
                return true;
            }
            container = container.get().getContainingMod();
        }
        return false;
    }

    public static boolean isBuiltIn(String id) {
        return BUILT_IN.contains(id);
    }

    public static boolean isHotwire(String id) {
        return id.equals(GameNames.HOTWIRE) || id.startsWith(GameNames.HOTWIRE + "-");
    }

    public static boolean isStartOnly(String id) {
        return ALWAYS_ON.contains(id) || isNeverTouched(id);
    }

    public static String describeSelfChange() {
        return Lang.get("hotwire.self_change");
    }

    public static boolean isUpdatedLive(String id) {
        return isSwitchable(id) || isFabricApi(id);
    }

    public static boolean isSwitchable(String id) {
        return !isGuarded(id) && !BUILT_IN.contains(id);
    }

    public static final Comparator<String> VERSION_ORDER = (left, right) -> {
        try {
            return Version.parse(left).compareTo(Version.parse(right));
        } catch (VersionParsingException e) {
            return left.compareTo(right);
        }
    };

    public static boolean isNewer(String candidate, String running) {
        return VERSION_ORDER.compare(candidate, running) > 0;
    }

    public static boolean satisfies(String version, List<String> ranges) {
        try {
            Version parsed = Version.parse(version);
            for (String range : ranges) {
                if (VersionPredicate.parse(range).test(parsed)) {
                    return true;
                }
            }
            return ranges.isEmpty();
        } catch (VersionParsingException e) {
            return true;
        }
    }

    private static final SwitchPlanner.Versions VERSIONS = new SwitchPlanner.Versions() {
        @Override
        public boolean matches(String version, List<String> ranges) {
            return satisfies(version, ranges);
        }

        @Override
        public boolean isNamedBy(String version, List<String> ranges) {
            return ModPolicy.isNamedBy(version, ranges);
        }
    };

    public static boolean isNamedBy(String version, List<String> ranges) {
        try {
            Version parsed = Version.parse(version);
            for (String range : ranges) {
                if (VersionPredicate.parse(range).test(parsed)) {
                    return true;
                }
            }
            return ranges.isEmpty();
        } catch (VersionParsingException e) {
            return false;
        }
    }

    public static ModManifest.Environment getSide() {
        return FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT
                ? ModManifest.Environment.CLIENT : ModManifest.Environment.SERVER;
    }

    public static void setNestedJars(SwitchPlanner.NestedJars choice) {
        nestedJars = choice;
    }

    public static void setSeenUses(SeenUses seen) {
        seenUses = seen;
    }

    public static void setStaying(Predicate<String> mods) {
        staying = mods;
    }

    public static void setGone(Predicate<String> mods) {
        gone = mods;
    }

    private static boolean isGone(String mod) {
        return gone.test(mod);
    }

    public static void setStayingThrough(Set<String> libraries) {
        stayingThrough = Set.copyOf(libraries);
    }

    private static boolean isStaying(String mod) {
        return staying.test(mod) || stayingThrough.contains(mod);
    }

    public static @Nullable SeenUses getSeenUses() {
        return seenUses;
    }

    public static SwitchPlanner makePlannerFor(ModGraph graph) {
        return makePlannerFor(graph, true);
    }

    public static SwitchPlanner makePlannerFor(ModGraph graph, boolean isInstalling) {
        return makePlannerFor(graph, isInstalling, Set.of());
    }

    public static SwitchPlanner makePlannerFor(ModGraph graph, boolean isInstalling, Set<String> back) {
        Set<String> guarded = new HashSet<>();
        graph.getIds().stream().filter(ModPolicy::isGuarded).forEach(guarded::add);
        guarded.addAll(findNeededByUnread(graph.getIds()));
        SwitchPlanner planner = new SwitchPlanner(graph, new SwitchPlanner.Settings(nestedJars,
                findBuiltIn(graph.getIds()), guarded, VERSIONS,
                seenUses != null ? seenUses : KnownUses.NONE, ModPolicy::isStaying,
                mod -> !back.contains(mod) && isGone(mod)));

        if (isInstalling) {
            Set<String> own = new HashSet<>(graph.findSharedNested());
            own.addAll(planner.findNestedStayingOn());
            Owners.useShared(own);
        }
        return planner;
    }

    static Set<String> findNeededByUnread(Set<String> known) {
        Set<String> needed = new HashSet<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            String id = mod.getMetadata().getId();
            if (known.contains(id) || BUILT_IN.contains(id) || mod.getContainingMod().isPresent()) {
                continue;
            }
            for (ModDependency dependency : mod.getMetadata().getDependencies()) {
                if (dependency.getKind() == ModDependency.Kind.DEPENDS && known.contains(dependency.getModId())) {
                    needed.add(dependency.getModId());
                }
            }
        }
        return needed;
    }

    static Set<String> findBuiltIn(Set<String> known) {
        Set<String> builtIn = new HashSet<>(BUILT_IN);
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            List<String> ids = new ArrayList<>(mod.getMetadata().getProvides());
            ids.add(mod.getMetadata().getId());
            ids.stream().filter(id -> !known.contains(id)).forEach(builtIn::add);
            ModContainer parent = mod.getContainingMod().orElse(null);
            while (parent != null) {
                if (BUILT_IN.contains(parent.getMetadata().getId())) {
                    builtIn.add(mod.getMetadata().getId());
                    break;
                }
                parent = parent.getContainingMod().orElse(null);
            }
        }
        return builtIn;
    }
}
