package dev.moon.hotwire.switching;

import dev.moon.hotwire.mixin_copy.MixinCopyException;
import dev.moon.hotwire.redefine.RebuildException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class UnloadedDryRun {
    private static final Logger LOGGER = LoggerFactory.getLogger(UnloadedDryRun.class);

    private static final Pattern MIX_REFUSED = Pattern.compile("Mixin could not patch ([\\w.$/]+):");
    private static final Pattern FROM_MOD = Pattern.compile("from mod ([\\w-]+)");

    private static final int BATCH = 48;

    private static final int MOST_FAULTS = 1;

    private UnloadedDryRun() {
    }

    public record Fault(String className, String why, Set<String> beside) {
    }

    public static List<Fault> run(SwitchApplier applier, Set<String> added, Set<String> waited) {
        long began = System.nanoTime();
        Set<String> onBefore = new HashSet<>(applier.getOnState().mods());
        onBefore.removeAll(added);
        Set<String> onAfter = new HashSet<>(onBefore);
        onAfter.addAll(added);
        Map<String, byte[]> originals = new LinkedHashMap<>();
        for (String target : findTargets(applier, added)) {
            if (applier.getGame().findLoaded(target) != null) {
                continue;
            }
            byte[] original = applier.findOriginal(target);
            if (original != null) {
                originals.put(target, original);
            }
        }
        List<Fault> faults = new ArrayList<>();
        List<String> names = new ArrayList<>(originals.keySet());
        for (int from = 0; from < names.size() && faults.size() < MOST_FAULTS; from += BATCH) {
            Set<String> batch = new TreeSet<>(names.subList(from, Math.min(names.size(), from + BATCH)));
            tryBatch(applier, batch, originals, onBefore, onAfter, added, faults, waited);
        }
        LOGGER.info("[Hotwire] the add of {} was tried on {} classes not loaded yet in {} ms: {}", added,
                originals.size(), (System.nanoTime() - began) / 1_000_000, faults.isEmpty() ? "all take it"
                        : faults.size() + " would not, " + faults.getFirst().className() + " first");
        return faults;
    }

    public static List<Fault> runAfterPlugins(SwitchApplier applier, Set<String> added, Set<String> waited) {
        Set<String> onBefore = new HashSet<>(applier.getOnState().mods());
        onBefore.removeAll(added);
        Set<String> onAfter = new HashSet<>(onBefore);
        onAfter.addAll(added);
        Map<String, byte[]> originals = new LinkedHashMap<>();
        for (String target : waited) {
            byte[] original = applier.getGame().findLoaded(target) == null ? applier.findOriginal(target) : null;
            if (original != null) {
                originals.put(target, original);
            }
        }
        List<Fault> faults = new ArrayList<>();
        tryBatch(applier, new TreeSet<>(originals.keySet()), originals, onBefore, onAfter, added, faults, null);
        LOGGER.info("[Hotwire] the {} classes the add of {} put off for its plugins were tried again: {}",
                originals.size(), added, faults.isEmpty() ? "all take it" : faults.getFirst().className() + " would not");
        return faults;
    }

    private static Set<String> findTargets(SwitchApplier applier, Set<String> added) {
        Set<String> targets = new TreeSet<>();
        for (String id : added) {
            ModMixins mixins = applier.mods.get(id);
            if (mixins != null) {
                mixins.targetsOf().values().forEach(targets::addAll);
            }
        }
        return targets;
    }

    private static void tryBatch(SwitchApplier applier, Set<String> batch, Map<String, byte[]> originals,
            Set<String> onBefore, Set<String> onAfter, Set<String> added, List<Fault> faults,
            @Nullable Set<String> waited) {
        Set<String> left = new TreeSet<>(batch);
        while (!left.isEmpty() && faults.size() < MOST_FAULTS) {
            String failed;
            RebuildException thrown;
            try {
                mix(applier, left, originals, onAfter);
                return;
            } catch (RebuildException e) {
                thrown = e;
                failed = findRefused(e, left);
            }
            if (failed == null) {
                LOGGER.warn("[Hotwire] the add's dry run of {} classes ended without naming one: {}", left.size(),
                        thrown.getMessage());
                return;
            }
            left.remove(failed);
            Fault fault = findFault(applier, failed, originals, onBefore, onAfter, added, waited);
            if (fault != null) {
                faults.add(fault);
            }
        }
    }

    private static @Nullable String findRefused(RebuildException thrown, Set<String> among) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            Matcher refused = MIX_REFUSED.matcher(String.valueOf(at.getMessage()));
            while (refused.find()) {
                String name = refused.group(1).replace('.', '/');
                if (among.contains(name)) {
                    return name;
                }
            }
        }
        return among.size() == 1 ? among.iterator().next() : null;
    }

    private static @Nullable Fault findFault(SwitchApplier applier, String target, Map<String, byte[]> originals,
            Set<String> onBefore, Set<String> onAfter, Set<String> added, @Nullable Set<String> waited) {
        String why;
        try {
            mix(applier, Set.of(target), originals, onAfter);
            return null;
        } catch (RebuildException e) {
            why = describe(e);
        }
        try {
            mix(applier, Set.of(target), originals, onBefore);
        } catch (RebuildException alsoBefore) {
            LOGGER.info("[Hotwire] {} does not mix on the copy without {} either, so the add is not known to it: {}",
                    target, added, alsoBefore.getMessage());
            return null;
        }

        Set<String> addedConfigs = Set.copyOf(applier.getConfigsOf(added));
        List<String> configs = applier.findPatching(applier.getConfigsOf(waited == null ? onBefore : onAfter),
                Set.of(target));
        for (String config : configs) {
            if (why.contains(config) && applier.getDecisions().hasPlugin(config)
                    && applier.getGame().findLaunchMixinsOf(config, target) == null) {
                if (waited != null && addedConfigs.contains(config)) {
                    waited.add(target);
                    LOGGER.info("[Hotwire] {} would not mix with {} until {}'s plugin has answered; it is tried again"
                            + " then", target, added, config);
                    return null;
                }
                LOGGER.info("[Hotwire] {} would not mix with {} ({}), but {} has a plugin whose launch answers are not"
                        + " known for a class not loaded: the add is not known to it", target, added, why, config);
                return null;
            }
        }
        Set<String> beside = new TreeSet<>();
        Matcher named = FROM_MOD.matcher(why);
        while (named.find()) {
            if (!added.contains(named.group(1))) {
                beside.add(named.group(1));
            }
        }

        if (beside.isEmpty()) {
            try {
                mix(applier, Set.of(target), originals, added);
                Set<String> patching = new TreeSet<>();
                for (String config : configs) {
                    String owner = applier.findOwnerOfConfig(config);
                    if (owner != null) {
                        patching.add(owner);
                    }
                }

                for (String owner : patching) {
                    Set<String> pair = new HashSet<>(added);
                    pair.add(owner);
                    try {
                        mix(applier, Set.of(target), originals, pair);
                    } catch (RebuildException together) {
                        beside.add(owner);
                    }
                }
                if (beside.isEmpty()) {
                    beside.addAll(patching);
                }
            } catch (RebuildException alone) {
            }
        }
        return new Fault(target, why, beside);
    }

    private static String describe(RebuildException thrown) {
        String said = String.valueOf(thrown.getMessage());
        for (Throwable at = thrown.getCause(); at != null; at = at.getCause()) {
            if (at.getMessage() != null && !at.getMessage().isBlank()) {
                said = at.getMessage();
            }
        }
        return said;
    }

    private static void mix(SwitchApplier applier, Set<String> targets, Map<String, byte[]> originals,
            Set<String> on) throws RebuildException {
        List<String> configs = applier.findPatching(applier.getConfigsOf(on), targets);
        if (configs.isEmpty()) {
            return;
        }
        Map<String, Set<String>> applied = new LinkedHashMap<>();
        Map<String, byte[]> classes = new LinkedHashMap<>();
        for (String target : targets) {
            Set<String> launched = new TreeSet<>();
            for (String config : configs) {
                String owner = applier.findOwnerOfConfig(config);
                if (owner != null && applier.onAtLaunch.contains(owner)) {
                    Set<String> known = applier.getGame().findLaunchMixinsOf(config, target);
                    launched.addAll(known != null ? known : applier.getDecisions().findListed(config));
                }
            }
            applied.put(target, launched);
            classes.put(target, originals.get(target));
        }
        LaunchDecisions.Result decided = applier.getDecisions().of(configs, applied, on::contains);
        try {
            applier.getRebuilder().copy().mixAll(targets, classes, decided.configs(), decided.names());
        } catch (MixinCopyException e) {
            throw new RebuildException(e.getMessage(), e);
        }
    }
}
