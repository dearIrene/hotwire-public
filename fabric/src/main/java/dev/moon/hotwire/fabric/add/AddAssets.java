package dev.moon.hotwire.fabric.add;

import dev.moon.hotwire.add.ModAdder;
import dev.moon.hotwire.add.ReloadHooks;
import dev.moon.hotwire.engine.ModShaderFiles;
import dev.moon.hotwire.fabric.GameParts;
import dev.moon.hotwire.fabric.PackChoices;
import dev.moon.hotwire.fabric.ResourceReload;
import dev.moon.hotwire.fabric.WordsReload;
import dev.moon.hotwire.fabric.mixin.core.client.ReloadableResourceManagerAccessor;
import dev.moon.hotwire.fabric.registration.EntityRendererProviders;
import dev.moon.hotwire.fabric.registration.ReloadedLists;
import dev.moon.hotwire.fabric.version.ReloadBands;

import dev.moon.hotwire.jar.ZipBytes;
import dev.moon.hotwire.registration.GameRegistrations;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import org.jspecify.annotations.Nullable;

public final class AddAssets {
    private static volatile long packsOpened = Long.MIN_VALUE;

    private static volatile boolean modelsDue;

    private AddAssets() {
    }

    static void noteRegistered(Collection<String> grown) {
        modelsDue = ReloadHooks.needsModels(grown);
    }

    static void reloadForAssets(Collection<ModAdder.Part> parts) {
        List<String> all = parts.stream().map(part -> part.jar().manifest().id()).toList();
        LaunchSteps.tellStartFirst(all);

        Set<String> makers = new HashSet<>(ReloadedLists.findLayerMakers(all));
        makers.addAll(EntityRendererProviders.findMakers(all));
        boolean models = modelsDue;
        List<ModAdder.Part> shipping = parts.stream().filter(part -> models || ZipBytes.shipsAssets(part.path())
                || makers.contains(part.jar().manifest().id())).toList();
        if (shipping.isEmpty()) {
            return;
        }
        BooleanSupplier listens = () -> parts.stream().anyMatch(part -> GameRegistrations.getJournal()
                .countByKind(part.jar().manifest().id()).containsKey("resource reloader"))
                || parts.stream().anyMatch(part -> ReloadHooks.isIn(part.path(), AddAssets::isListener));

        boolean wordsAlone = !models && makers.isEmpty()
                && shipping.stream().allMatch(part -> WordsReload.isWordsAlone(part.path()))
                && !listens.getAsBoolean();
        List<String> ids = shipping.stream().map(part -> part.jar().manifest().id()).toList();

        if (!wordsAlone && ModShaderFiles.isAnyIn(ids)) {
            LaunchSteps.runClientStartedFirst(all);
        }
        Set<String> patched = new HashSet<>();
        parts.forEach(part -> patched.addAll(part.jar().patches().patches()));
        ResourceReload.reloadBeforeFrame(ids + " bring assets", wordsAlone, ids, listens, packsOpened, patched);
    }

    private static boolean isListener(String type) {
        try {
            return PreparableReloadListener.class.isAssignableFrom(Class.forName(type, false,
                    AddAssets.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    static void openPacks(Collection<ModAdder.Part> parts) {
        packsOpened = System.nanoTime();
        if (parts.stream().noneMatch(part -> ZipBytes.shipsAssets(part.path()))
                || !(Minecraft.getInstance().getResourceManager() instanceof ReloadableResourceManager manager)) {
            return;
        }
        reopenPacks(manager);

        if (parts.stream().anyMatch(part -> ZipBytes.shipsShaders(part.path()))) {
            ReloadBands.readShadersFromOpenPacks(Minecraft.getInstance());
        }
    }

    public static void reloadForUpdated(Map<String, Path> jars, Map<String, Path> running, Runnable then) {
        Map<String, Set<String>> changed = new LinkedHashMap<>();
        jars.forEach((id, jar) -> {
            if (ZipBytes.shipsAssets(jar)) {
                changed.put(id, findChangedAssets(running.get(id), jar));
            }
        });
        Set<String> listening = changed.keySet().stream().filter(id -> GameRegistrations.getJournal()
                .countByKind(id).containsKey("resource reloader")).collect(Collectors.toSet());
        List<Map.Entry<String, Path>> shipping = jars.entrySet().stream()
                .filter(entry -> changed.containsKey(entry.getKey()))
                .filter(entry -> !changed.getOrDefault(entry.getKey(), EVERY_ASSET).isEmpty()
                        || listening.contains(entry.getKey()))
                .toList();
        if (shipping.isEmpty()) {
            then.run();
            return;
        }
        GameParts.getHoldWork().runNextAtFrameEdge(() -> {
            if (Minecraft.getInstance().getResourceManager() instanceof ReloadableResourceManager manager) {
                reopenPacks(manager);

                if (shipping.stream().anyMatch(entry -> ZipBytes.shipsShaders(entry.getValue()))) {
                    ReloadBands.readShadersFromOpenPacks(Minecraft.getInstance());
                }
            }
            boolean wordsAlone = listening.isEmpty() && shipping.stream().allMatch(entry
                    -> changed.getOrDefault(entry.getKey(), EVERY_ASSET).stream().allMatch(WordsReload::isWords));
            List<String> ids = shipping.stream().map(Map.Entry::getKey).toList();
            ResourceReload.reloadBeforeFrame(ids + " bring new assets", wordsAlone, ids, () -> !listening.isEmpty()
                    || jars.values().stream().anyMatch(jar -> ReloadHooks.isIn(jar, AddAssets::isListener)));
            GameParts.getBackgroundReload().runAfterReload(then);
        });
    }

    private static void reopenPacks(ReloadableResourceManager manager) {
        PackRepository packs = Minecraft.getInstance().getResourcePackRepository();

        PackChoices.runReselecting(packs::reload);
        ReloadableResourceManagerAccessor access = (ReloadableResourceManagerAccessor) manager;

        CloseableResourceManager old = access.hotwire$getResources();
        if (GameParts.getOngoingReload().getOldPacks().isClosedNow(old::close)) {
            old.close();
        }
        access.hotwire$setResources(new MultiPackResourceManager(PackType.CLIENT_RESOURCES, packs.openAllSelected()));
    }

    private static final Set<String> EVERY_ASSET = Set.of("assets/every/asset");

    private static Set<String> findChangedAssets(@Nullable Path running, Path jar) {
        if (running == null) {
            return EVERY_ASSET;
        }
        try {
            return ZipBytes.findChangedEntries(running, jar, "assets/");
        } catch (IOException e) {
            return EVERY_ASSET;
        }
    }
}
