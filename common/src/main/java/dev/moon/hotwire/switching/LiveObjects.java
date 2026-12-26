package dev.moon.hotwire.switching;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.redefine.BuiltCodecs;
import dev.moon.hotwire.redefine.ClassRebuilder;
import dev.moon.hotwire.redefine.ClassSplit;
import dev.moon.hotwire.redefine.ConstructedFields;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.HandlerSetups;
import dev.moon.hotwire.redefine.HeapCensus;
import dev.moon.hotwire.redefine.InitHookReplay;
import dev.moon.hotwire.redefine.InitHookRuns;
import dev.moon.hotwire.redefine.MissedDressings;
import dev.moon.hotwire.redefine.OffWindowObjects;
import dev.moon.hotwire.redefine.OffWindowReplay;
import dev.moon.hotwire.redefine.RebuildException;
import dev.moon.hotwire.redefine.ReplacedStatics;
import dev.moon.hotwire.redefine.StopPoint;
import dev.moon.hotwire.registration.ClassAges;
import dev.moon.hotwire.registration.CollectionParts;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.seam.Games;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class LiveObjects {
    private static final Pattern HOOK_OF_MOD = Pattern.compile("[\\[ ]([a-z0-9_-]+)\\$[A-Za-z0-9_]+\\(");
    private static final Logger LOGGER = LoggerFactory.getLogger(LiveObjects.class);

    private static final ThreadLocal<Boolean> AHEAD = ThreadLocal.withInitial(() -> false);

    private LiveObjects() {
    }

    static void setAhead(boolean ahead) {
        AHEAD.set(ahead);
    }

    static Predicate<Class<?>> makeAliveCheck(Supplier<Class<?>[]> loaded, Predicate<Class<?>> knownAlive) {
        boolean ahead = AHEAD.get();
        return type -> ahead || knownAlive.test(type) || holdsItsOwn(type) || HeapCensus.hasObjectsOf(type, loaded);
    }

    private static boolean holdsItsOwn(Class<?> type) {
        for (FieldSlots.Slot field : Fields.getReferenceFields(type, true)) {
            try {
                if (type.isInstance(field.get(null))) {
                    return true;
                }
            } catch (IllegalAccessException e) {
            }
        }
        return false;
    }

    static ClassRebuilder.PreparedRebuild check(ClassRebuilder.PreparedRebuild prepared, Map<String, byte[]> current,
            Predicate<Class<?>> recomputed, SwitchApplier.Game game, Function<String, byte @Nullable []> originalOf,
            ClassRebuilder rebuilder, String what, Predicate<String> offMixin, Predicate<String> offClass)
            throws RebuildException {
        StopPoint.check();

        Predicate<Class<?>> alive = makeAliveCheck(rebuilder::getLoadedClasses, game::isKnownAlive);
        Map<Class<?>, InitHookReplay.Due> hooked = findHooked(prepared, type -> true);

        Set<String> remade = new TreeSet<>();
        hooked.forEach((type, due) -> {
            if (recomputed.test(type) && (!due.onObjects().isEmpty() || !due.missed().isEmpty())) {
                remade.add(Type.getInternalName(type));
            }
        });
        hooked.keySet().removeIf(recomputed);

        Set<String> byReload = new TreeSet<>();
        hooked.keySet().removeIf(type -> game.isMadeByReload(type) && byReload.add(Type.getInternalName(type)));
        leaveToReload(hooked, game, byReload);

        List<RebuildException> standing = new ArrayList<>();

        if (InitHookRuns.isAdding()) {
            List<String> built = new ArrayList<>();
            hooked.forEach((type, due) -> {
                if (!due.builtWith().isEmpty() && game.isMadeOnce(type)) {
                    built.add(type.getSimpleName() + " " + due.builtWith());
                }
            });
            if (!built.isEmpty()) {
                standing.add(RebuildException.ofRestartOnly("the " + what + " changes how the game itself is built: "
                        + built + ". That is built once, when the game starts, so it takes a restart"));
            }
        }
        List<String> entries = findRegistryEntries(hooked, game);
        if (!entries.isEmpty()) {
            standing.add(RebuildException.ofRestartOnly("the " + what
                    + " changes how entries of the game's registries are"
                    + " made: " + entries + ". Those are made once, when the game starts, so it takes a restart")
                    .withBlamed(Stream.concat(
                    entries.stream().map(entry -> entry.substring(0, entry.lastIndexOf('.')).replace('.', '/')),
                    findMakersOf(entries, hooked)).collect(Collectors.toSet())));
        }
        boolean gathers = what.equals("update");
        if (!gathers && !standing.isEmpty()) {
            throw standing.getFirst();
        }
        try {
            checkHandlerSetups(prepared, current, game, originalOf, what, offMixin, offClass, alive);
        } catch (RebuildException e) {
            standing.add(e);
            throw RebuildException.ofAll(standing);
        }
        ConstructedFields.Unmade unset = InitHookRuns.findUnset(hooked, game::isWorldObject, game.isInWorld(),
                alive);
        if (!unset.lines().isEmpty()) {
            standing.add(makeRefusal(what, unset));
            if (!gathers) {
                throw standing.getFirst();
            }
        }
        Map<Class<?>, ClassSplit.Result> retained = new LinkedHashMap<>(prepared.splits());
        retained.keySet().removeIf(recomputed);
        ClassRebuilder.PreparedRebuild reloading = withReloading(prepared, retained, game, originalOf, rebuilder,
                current);
        Map<Class<?>, byte[]> targets = new LinkedHashMap<>();
        retained.forEach((type, split) -> targets.put(type, prepared.mixed().getOrDefault(
                Type.getInternalName(type), split.target())));

        targets.keySet().removeIf(type -> game.isMadeByReload(type) && byReload.add(Type.getInternalName(type)));
        targets.keySet().removeIf(type -> byReload.contains(Type.getInternalName(type)));
        ClassRebuilder.PreparedRebuild out = reloading;
        byReload.addAll(remade);
        prepared.splits().keySet().stream().map(Type::getInternalName)
                .filter(name -> MissedDressings.isDue(name, offMixin)).forEach(byReload::add);
        if (!byReload.isEmpty()) {
            LOGGER.info("[Hotwire] objects of {} a reload makes anew meet their new hooks then", byReload);
            Set<String> classes = new TreeSet<>(reloading.pausedReloads());
            classes.addAll(byReload);
            out = reloading.withPausedReloads(classes);
        }
        Map<String, byte[]> running = new HashMap<>(current);
        running.replaceAll((name, bytes) -> Objects.requireNonNullElse(rebuilder.findMixedNow(name), bytes));
        Predicate<Class<?>> live = type -> !game.isWorldObject(type) || game.isInWorld();
        Function<String, Set<String>> replayed = name -> prepared.replayed().getOrDefault(name, Set.of());
        Supplier<ConstructedFields.Unmade> unmade = () -> ConstructedFields.findUnmade(targets, running, live,
                game::isWorldObject, originalOf, OffWindowObjects::countAlive, replayed, alive,
                rebuilder::findLaunchBytes);
        ConstructedFields.Unmade now = unmade.get();
        if (now.lines().isEmpty()) {
            if (!standing.isEmpty()) {
                throw RebuildException.ofAll(standing);
            }
            return out;
        }
        if (!ConstructedFields.findUnmade(targets, running, live, game::isWorldObject, originalOf, name -> 0, replayed,
                alive, rebuilder::findLaunchBytes).lines().isEmpty()) {
            standing.add(makeRefusal(what, now));
        }
        if (!standing.isEmpty()) {
            throw RebuildException.ofAll(standing);
        }

        return out.withPausedCheck(() -> new ConstructedFields.Unmade(unmade.get().lines(), game.isInWorld()));
    }

    private static void checkHandlerSetups(ClassRebuilder.PreparedRebuild prepared, Map<String, byte[]> current,
            SwitchApplier.Game game, Function<String, byte @Nullable []> originalOf, String what,
            Predicate<String> offMixin, Predicate<String> offClass, Predicate<Class<?>> alive) throws RebuildException {
        if (!game.isInWorld()) {
            return;
        }
        List<String> worldFills = new ArrayList<>();
        for (Class<?> type : prepared.splits().keySet()) {
            String name = Type.getInternalName(type);
            byte[] running = current.get(name);
            if (running == null) {
                continue;
            }
            List<String> fills = HandlerSetups.find(running, originalOf.apply(name), offMixin, offClass);

            if (!fills.isEmpty() && !game.isMadeOnce(type) && (game.isWorldObject(type) || alive.test(type))
                    && isAnyFilled(game.findAllKnown(type), type, fills, offClass)) {
                worldFills.add(type.getSimpleName() + " " + fills);
            }
        }
        if (!worldFills.isEmpty()) {
            throw RebuildException.ofWorldBuilt("the " + what + " would leave the mod's objects in the game's own"
                    + " fields of objects this world built: " + worldFills + ". The world is saved and opened again,"
                    + " which builds them anew");
        }
    }

    static boolean isAnyFilled(@Nullable List<Object> objects, Class<?> type, List<String> fills,
            Predicate<String> offClass) {
        if (objects == null) {
            return true;
        }
        for (String fill : fills) {
            Field field;
            try {
                field = type.getDeclaredField(fill.substring(0, fill.indexOf(' ')));
                field.setAccessible(true);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return true;
            }
            for (Object object : objects) {
                Object value;
                try {
                    value = field.get(object);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return true;
                }
                if (value == null && fill.endsWith(HandlerSetups.EMPTIED)) {
                    return true;
                }
                Class<?> of = value == null ? null : value.getClass().isHidden() ? value.getClass().getNestHost()
                        : value.getClass();
                if (of != null && offClass.test(Type.getInternalName(of))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Stream<String> findMakersOf(List<String> entries, Map<Class<?>, InitHookReplay.Due> hooked) {
        List<String> makers = new ArrayList<>();
        hooked.forEach((type, due) -> due.statics().forEach((name, hook) -> {
            if (entries.contains(type.getName() + "." + name)) {
                makers.add(hook);
                makers.addAll(due.earlyOnClass());
                makers.addAll(due.onClass());
            }
        }));
        return makers.stream();
    }

    static List<String> findRegistryEntries(Map<Class<?>, InitHookReplay.Due> hooked,
            SwitchApplier.Game game) {
        List<String> found = new ArrayList<>();

        hooked.forEach((type, due) -> Fields.getDeclared(type).stream()
                .filter(field -> field.isStatic() && due.statics().containsKey(field.getName()))
                .forEach(field -> {
                    Object value = CollectionParts.read(field, null);
                    if (value != null && game.isRegistryEntry(value)) {
                        found.add(type.getName() + "." + field.getName());
                    }
                }));
        return found;
    }

    static void leaveToReload(Map<Class<?>, InitHookReplay.Due> hooked, SwitchApplier.Game game,
            Set<String> byReload) {
        hooked.entrySet().removeIf(one -> !one.getValue().unset().isEmpty() && game.isBakedByReload(one.getKey())
                && byReload.add(Type.getInternalName(one.getKey())));
    }

    private static ClassRebuilder.PreparedRebuild withReloading(ClassRebuilder.PreparedRebuild prepared,
            Map<Class<?>, ClassSplit.Result> retained, SwitchApplier.Game game,
            Function<String, byte @Nullable []> originalOf, ClassRebuilder rebuilder,
            Map<String, byte[]> current) {
        Set<String> reload = new TreeSet<>();
        long epoch = ClassAges.findQuietEpoch();
        retained.forEach((type, split) -> {
            String name = Type.getInternalName(type);

            byte[] mixed = prepared.mixed().getOrDefault(name, split.target());
            rebuilder.limitReloadedWith(name, ConstructedFields.findFieldKeys(mixed), epoch);
            byte[] original = originalOf.apply(name);
            byte[] launched = rebuilder.findLaunchBytes(name);

            Set<String> sinceLaunch = launched == null || OffWindowObjects.isMadeElsewhere(name)
                    || ClassAges.isMadeElsewhere(name) ? Set.of()
                    : ConstructedFields.findSetOutsideConstructors(mixed, launched);
            boolean madeWithout = OffWindowObjects.countAliveFromReload(name) > 0
                    || !rebuilder.isReloadedWith(name, sinceLaunch, epoch);
            byte[] running = current.get(name);
            byte[] base = running != null ? running : original;
            Set<String> missing = base == null || game.isWorldObject(type) || !madeWithout ? Set.of()
                    : ConstructedFields.findSetOutsideConstructors(mixed, base);

            if (!missing.isEmpty() && game.isNeverMadeByReload(type)) {
                LOGGER.info("[Hotwire] objects of {} made without {} stay as they are: no reload makes one", name,
                        missing);
            } else if (!missing.isEmpty()) {
                reload.add(name + " " + missing + " " + findLikeNamed(missing, Objects.requireNonNull(base)));
            }
        });
        if (reload.isEmpty()) {
            return prepared;
        }
        LOGGER.info("[Hotwire] objects of {} made without a mod's setup (the fields named) are made anew by a resource"
                + " reload", reload);
        reload.forEach(one -> LOGGER.debug("[Hotwire] the age of {}: {}", one.substring(0, one.indexOf(' ')),
                ClassAges.describe(one.substring(0, one.indexOf(' ')))));
        Set<String> classes = new TreeSet<>();
        reload.forEach(one -> classes.add(one.substring(0, one.indexOf(' '))));
        return prepared.withPausedReloads(classes);
    }

    static void noteReloaded(ClassRebuilder.PreparedRebuild prepared, ClassRebuilder rebuilder) {
        Map<String, byte[]> targets = new HashMap<>();
        prepared.splits().forEach((type, split) -> targets.put(Type.getInternalName(type), split.target()));
        for (String name : prepared.pausedReloads()) {
            byte[] mixed = prepared.mixed().getOrDefault(name, targets.get(name));
            byte[] launched = rebuilder.findLaunchBytes(name);
            if (mixed != null && launched != null) {
                rebuilder.noteReloadedWith(name, ConstructedFields.findSetOutsideConstructors(mixed, launched));
            }
        }
    }

    private static List<String> findLikeNamed(Set<String> missing, byte[] running) {
        List<String> like = new ArrayList<>();
        for (String key : missing) {
            int first = key.indexOf('$');
            int second = first < 0 ? -1 : key.indexOf('$', first + 1);
            if (second < 0) {
                continue;
            }
            String middle = key.substring(first, second + 1);
            for (ClassHeader.Member field : ClassHeader.of(running).fields()) {
                if (field.name().contains(middle)) {
                    like.add(field.name() + field.desc());
                }
            }
        }
        return like;
    }

    static void checkWhilePaused(ClassRebuilder.PreparedRebuild prepared) throws RebuildException {
        Supplier<ConstructedFields.Unmade> check = prepared.pausedCheck();
        if (check == null) {
            return;
        }
        long began = System.nanoTime();

        ConstructedFields.Unmade unmade = check.get();
        if (!unmade.lines().isEmpty()) {
            OffWindowObjects.awaitCollection();
            unmade = check.get();
        }
        if (!unmade.lines().isEmpty()) {
            throw makeRefusal("rebuild", unmade);
        }
        LOGGER.info("[Hotwire] the objects made while a mod was out of their classes are gone ({} ms)",
                (System.nanoTime() - began) / 1_000_000);
    }

    static int replay(ClassRebuilder.PreparedRebuild prepared, Consumer<Runnable> onGameThread) {
        return replay(prepared, onGameThread, type -> true);
    }

    static int replay(ClassRebuilder.PreparedRebuild prepared, Consumer<Runnable> onGameThread,
            Predicate<Class<?>> which) {
        if (prepared.replayed().isEmpty() && prepared.hooked().isEmpty() && !BuiltCodecs.isAnyDue()) {
            return 0;
        }
        Map<Class<?>, InitHookReplay.Due> hooked = findHooked(prepared, which);

        if (!prepared.replayed().isEmpty()) {
            OffWindowObjects.pruneAll();
        }
        SwitchTimes.mark("replay: collection");
        AtomicInteger failed = new AtomicInteger();
        ReplacedStatics.runInOneWalk(onGameThread, () -> {
            Runnable close = hooked.isEmpty() ? () -> { } : Games.getNow().openRegistries();
            try {
                BuiltCodecs.buildDue();
                failed.addAndGet(InitHookRuns.run(hooked));
            } finally {
                close.run();
            }
            prepared.splits().keySet().stream().filter(which).forEach(type -> {
                Set<String> fields = prepared.replayed().get(Type.getInternalName(type));
                if (fields != null) {
                    failed.addAndGet(OffWindowReplay.run(type, fields));
                }
            });
        });
        SwitchTimes.mark("replay: setups");
        return failed.get();
    }

    static int replayBeforeStart(ClassRebuilder.PreparedRebuild prepared, Consumer<Runnable> onGameThread) {
        Map<Class<?>, InitHookReplay.Due> hooked = findHooked(prepared, type -> !isGameEntry(type));
        hooked.values().removeIf(due -> due.earlyOnObjects().isEmpty());
        if (hooked.isEmpty()) {
            return 0;
        }
        AtomicInteger failed = new AtomicInteger();
        ReplacedStatics.runInOneWalk(onGameThread, () -> {
            Runnable close = Games.getNow().openRegistries();
            try {
                failed.addAndGet(InitHookRuns.runBeforeStart(hooked));
            } finally {
                close.run();
            }
        });
        return failed.get();
    }

    static Map<Class<?>, InitHookReplay.Due> findHooked(ClassRebuilder.PreparedRebuild prepared,
            Predicate<Class<?>> which) {
        Map<Class<?>, InitHookReplay.Due> hooked = new LinkedHashMap<>();
        prepared.splits().keySet().stream().filter(which).forEach(type -> Optional.ofNullable(prepared.hooked()
                .get(type.getName().replace('.', '/'))).ifPresent(due -> hooked.put(type, due)));
        return hooked;
    }

    static boolean isGameEntry(Class<?> type) {
        return type.getName().equals("net.minecraft.client.main.Main")
                || type.getName().equals("net.minecraft.server.Main");
    }

    static void reopenFirst(Set<String> switched, Set<String> onAfter, Predicate<String> tookFrom,
            SwitchApplier.Game game) throws RebuildException {
        List<String> back = switched.stream().filter(onAfter::contains).filter(tookFrom).toList();
        if (!back.isEmpty() && game.isInWorld()) {
            throw new RebuildException(back + " come back to what other mods or the game held in its place while it"
                    + " was off, and this world's objects were made from that: they are the world's, so it changes"
                    + " with the world saved and opened again", true);
        }
    }

    static void reopenFirstOff(Set<String> switched, Set<String> onAfter,
            Function<Set<String>, Set<String>> calledByWorld, SwitchApplier.Game game) throws RebuildException {
        Set<String> off = new HashSet<>(switched);
        off.removeAll(onAfter);
        if (off.isEmpty() || !game.isInWorld()) {
            return;
        }
        Set<String> stay = calledByWorld.apply(off);
        if (!stay.isEmpty()) {
            throw new RebuildException(stay + " left code of theirs in what this world's connection runs for every"
                    + " packet, and only a new connection is made without it: it is the world's, so it changes with"
                    + " the world saved and opened again", true);
        }
    }

    private static RebuildException makeRefusal(String what, ConstructedFields.Unmade unmade) {
        String message = "the " + what + " changes how objects the game already made are built: "
                + String.join("; ", unmade.lines()) + ". Those objects would break, so this can't change while"
                + " they live: " + (unmade.reopenFixes() ? "they are the world's, so it changes with the world"
                + " saved and opened again" : "it takes a restart");
        IllegalStateException cause = new IllegalStateException(String.join("; ", unmade.lines()));

        Set<String> classes = unmade.lines().stream().flatMap(line -> Arrays.stream(line.split(" ", -1)))
                .filter(word -> word.indexOf('/') > 0 && word.indexOf('(') < 0)
                .collect(Collectors.toCollection(HashSet::new));

        unmade.lines().forEach(line -> HOOK_OF_MOD.matcher(line).results().forEach(hook ->
                classes.add(RebuildException.MOD_MARK + hook.group(1))));
        return (unmade.reopenFixes() ? RebuildException.ofWorldBuilt(message, cause)
                : RebuildException.ofRestartOnly(message, cause)).withBlamed(classes);
    }
}
