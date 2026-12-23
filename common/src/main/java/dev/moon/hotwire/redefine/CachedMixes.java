package dev.moon.hotwire.redefine;

import dev.moon.hotwire.cache.CacheKey;
import dev.moon.hotwire.cache.CacheStore;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.mixin_copy.ConfigTrim;
import dev.moon.hotwire.mixin_copy.MixinCopy;
import dev.moon.hotwire.mixin_copy.MixinCopyException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CachedMixes {
    private static final Logger LOGGER = LoggerFactory.getLogger(CachedMixes.class);

    private static final int MISSES_NAMED = 12;

    private static final int SPLIT_FROM = 64;
    private static final int WAYS = findWays();

    private final ExecutorService mixers = Executors.newCachedThreadPool(
            Thread.ofPlatform().name("hotwire-mix-", 1).daemon().factory());
    private final MixinCopy copy;
    private volatile @Nullable MixedCache cache;

    private volatile @Nullable Thread auditor;
    private final AtomicInteger audited = new AtomicInteger();
    private final AtomicInteger auditedWrong = new AtomicInteger();
    private volatile String auditNames = "";

    private final LongAdder keysNanos = new LongAdder();
    private final LongAdder readNanos = new LongAdder();
    private final LongAdder copyNanos = new LongAdder();
    private final LongAdder saveNanos = new LongAdder();

    CachedMixes(MixinCopy copy) {
        this.copy = copy;
    }

    public void cacheIn(CacheStore store, PluginAnswers answers) {
        this.cache = new MixedCache(store, this.copy, answers);
    }

    public interface PluginAnswers {
        @Nullable Boolean ask(String config, String target, String mixin);
    }

    public void setAuditing(boolean on) {
        this.auditor = on ? Thread.currentThread() : null;
    }

    public void markAudited(CacheKey step) {
        MixedCache known = this.cache;
        if (known != null) {
            known.markAudited(step);
        }
    }

    public boolean isAudited(CacheKey step) {
        MixedCache known = this.cache;
        return known != null && known.isAudited(step);
    }

    public String takeAuditNames() {
        String names = this.auditNames;
        this.auditNames = "";
        return names;
    }

    public int countAuditWrong() {
        return this.auditedWrong.get();
    }

    public String takeAudit() {
        return this.audited.getAndSet(0) + " classes, " + this.auditedWrong.getAndSet(0)
                + " differed and are made again";
    }

    public long getBytes() {
        MixedCache known = this.cache;
        return known == null ? 0 : known.getBytes();
    }

    public void setLimitBytes(long bytes) {
        MixedCache known = this.cache;
        if (known != null) {
            known.getStore().setCapBytes(bytes);
        }
    }

    public void trim() {
        MixedCache known = this.cache;
        if (known != null) {
            known.getStore().trim();
        }
    }

    public void clear() {
        MixedCache known = this.cache;
        if (known != null) {
            known.clear();
        }
    }

    public long findFilled(CacheKey plan) {
        MixedCache known = this.cache;
        return known == null ? -1 : known.findFilled(plan);
    }

    public void markFilled(CacheKey plan, CacheKey mods, long bytes) {
        MixedCache known = this.cache;
        if (known != null) {
            known.markFilled(plan, mods, bytes);
        }
    }

    public void markStep(CacheKey step) {
        MixedCache known = this.cache;
        if (known != null) {
            known.markStep(step);
        }
    }

    public boolean hasBeenFilled(CacheKey mods) {
        MixedCache known = this.cache;
        return known != null && known.hasBeenFilled(mods);
    }

    public Sizes getSizes() {
        MixedCache known = this.cache;
        return known == null ? new Sizes(0, 0, 0) : known.findSaved();
    }

    public record Sizes(long classes, long classesBefore, long reads) {
    }

    List<MixinCopy.MixResult> mix(Set<String> allTargets, Map<String, byte[]> classes, Map<String, byte[]> resources,
            List<String> configs, BooleanSupplier stop) throws MixinCopyException {
        Set<String> listed = findListed(resources, configs);
        Map<String, byte[]> asTheyAre = findInMixinPackages(allTargets, classes, resources, configs, listed);

        Set<String> targets = new LinkedHashSet<>(allTargets);
        targets.retainAll(listed);
        targets.addAll(allTargets);
        targets.removeAll(asTheyAre.keySet());
        if (targets.isEmpty()) {
            return List.of(new MixinCopy.MixResult(asTheyAre, Map.of(), Map.of(), Set.of()));
        }
        List<MixinCopy.MixResult> mixed = new ArrayList<>(this.mixPatchable(targets, classes, resources, configs,
                stop));
        if (!asTheyAre.isEmpty()) {
            mixed.add(new MixinCopy.MixResult(asTheyAre, Map.of(), Map.of(), Set.of()));
        }
        return mixed;
    }

    private static Set<String> findListed(Map<String, byte[]> resources, List<String> configs) {
        Set<String> listed = new HashSet<>();
        for (String config : configs) {
            byte[] json = resources.get(config);
            if (json != null) {
                ConfigTrim.readListed(json, "CLIENT").forEach(name -> listed.add(name.replace('.', '/')));
                ConfigTrim.readListed(json, "SERVER").forEach(name -> listed.add(name.replace('.', '/')));
            }
        }
        return listed;
    }

    private static Map<String, byte[]> findInMixinPackages(Set<String> targets, Map<String, byte[]> classes,
            Map<String, byte[]> resources, List<String> configs, Set<String> listed) {
        Set<String> prefixes = new HashSet<>();
        for (String config : configs) {
            byte[] json = resources.get(config);
            String prefix = json == null ? "" : ConfigTrim.readPackageOf(json);
            if (!prefix.isEmpty()) {
                prefixes.add(prefix.replace('.', '/'));
            }
        }

        Map<String, byte[]> found = new HashMap<>();
        for (String target : targets) {
            byte[] bytes = classes.get(target);
            if (bytes != null && !listed.contains(target)) {
                for (String prefix : prefixes) {
                    if (target.startsWith(prefix)) {
                        found.put(target, bytes);
                        break;
                    }
                }
            }
        }
        return found;
    }

    private List<MixinCopy.MixResult> mixPatchable(Set<String> targets, Map<String, byte[]> classes,
            Map<String, byte[]> resources, List<String> configs, BooleanSupplier stop) throws MixinCopyException {
        MixedCache known = this.cache;
        long began = System.nanoTime();
        Map<String, CacheKey> keys = known == null ? Map.of() : known.findKeys(targets, classes, resources, configs);
        long keyed = System.nanoTime();
        this.keysNanos.add(keyed - began);
        List<MixinCopy.MixResult> parts = new ArrayList<>();
        Map<String, byte[]> readBack = new HashMap<>();
        Set<String> toMix = new LinkedHashSet<>(targets);
        if (known != null) {
            keys.forEach((target, key) -> {
                MixinCopy.MixResult part;
                try {
                    part = known.find(key, target, Objects.requireNonNull(classes.get(target)));
                } catch (RuntimeException e) {
                    LOGGER.warn("[Hotwire] the switch cache's entry for {} could not be read and is made again: {}",
                            target, e.toString());
                    known.drop(key);
                    part = null;
                }
                if (part != null) {
                    parts.add(part);
                    readBack.putAll(part.classes());
                    toMix.remove(target);
                }
            });
            this.readNanos.add(System.nanoTime() - keyed);
            List<String> missed = new ArrayList<>();
            for (String target : new TreeSet<>(keys.keySet())) {
                if (toMix.contains(target) && missed.size() < MISSES_NAMED) {
                    missed.add(target);
                }
            }
            LOGGER.info("[Hotwire] {} of {} classes were read back from the switch cache, {} missed{}, {} a plugin"
                    + " decides for ({})", readBack.size(), targets.size(), keys.size() - readBack.size(),
                    missed.isEmpty() ? "" : " " + missed, targets.size() - keys.size(), known.describe());

            boolean audit = Thread.currentThread().equals(this.auditor);
            if (!readBack.isEmpty() && (audit || Flags.CACHE_VERIFY)) {
                Map<String, String> differ = verify(readBack, this.copy.mixAll(readBack.keySet(), targets,
                        classes, resources, configs, stop));
                if (audit) {
                    this.audited.addAndGet(readBack.size());
                    this.auditedWrong.addAndGet(differ.size());
                    for (String name : differ.keySet()) {
                        CacheKey key = keys.get(name);
                        if (key != null) {
                            known.drop(key);
                        }
                    }
                    if (!differ.isEmpty()) {
                        LOGGER.warn("[Hotwire] the switch cache gave {} classes a fresh mix makes differently; their"
                                + " entries are made again: {}", differ.size(), differ);
                        this.auditNames = nameMembers(differ);
                    }
                }
            }
        }
        if (!toMix.isEmpty()) {
            long copying = System.nanoTime();
            List<MixinCopy.MixResult> made = this.mixInLots(toMix, targets, classes, resources, configs, stop);
            long copied = System.nanoTime();
            this.copyNanos.add(copied - copying);
            Map<String, CacheKey> keysNow = keys;
            Set<String> unkeyed = new LinkedHashSet<>(toMix);
            unkeyed.removeAll(keys.keySet());
            boolean answered = false;
            for (MixinCopy.MixResult lot : made) {
                answered |= !lot.answers().isEmpty();
            }
            if (known != null && !unkeyed.isEmpty() && answered) {
                for (MixinCopy.MixResult lot : made) {
                    known.learn(lot.answers());
                }
                keysNow = new HashMap<>(keys);
                keysNow.putAll(known.findKeys(targets, classes, resources, configs, unkeyed));
            }
            for (MixinCopy.MixResult lot : made) {
                parts.add(lot);
                Map<String, CacheKey> toSave = new HashMap<>(keysNow);
                toSave.keySet().retainAll(lot.classes().keySet());
                toSave.keySet().retainAll(toMix);
                if (known != null && !toSave.isEmpty() && !stop.getAsBoolean()) {
                    known.save(toSave, lot, classes);
                }
            }
            this.saveNanos.add(System.nanoTime() - copied);
        }
        return parts;
    }

    @SuppressWarnings("ThreadPriorityCheck")
    private List<MixinCopy.MixResult> mixInLots(Set<String> toMix, Set<String> whole, Map<String, byte[]> classes,
            Map<String, byte[]> resources, List<String> configs, BooleanSupplier stop) throws MixinCopyException {
        List<Set<String>> lots = toMix.size() < SPLIT_FROM ? List.of(toMix) : MixSplit.split(toMix,
                name -> classes.containsKey(name) ? classes.get(name) : this.copy.findReadable(name), WAYS);
        if (lots.size() == 1) {
            return List.of(this.copy.mixAll(toMix, whole, classes, resources, configs, stop));
        }
        int priority = Thread.currentThread().getPriority();
        List<Future<MixinCopy.MixResult>> others = new ArrayList<>();
        for (Set<String> lot : lots.subList(1, lots.size())) {
            others.add(this.mixers.submit(() -> {
                Thread.currentThread().setPriority(priority);
                return this.copy.mixAll(lot, whole, classes, resources, configs, stop);
            }));
        }
        List<MixinCopy.MixResult> made = new ArrayList<>();
        MixinCopyException failed = null;
        try {
            made.add(this.copy.mixAll(lots.getFirst(), whole, classes, resources, configs, stop));
        } catch (MixinCopyException e) {
            failed = e;
        }
        for (Future<MixinCopy.MixResult> other : others) {
            try {
                made.add(other.get());
            } catch (ExecutionException e) {
                if (failed == null) {
                    failed = e.getCause() instanceof MixinCopyException cause ? cause
                            : new MixinCopyException("a lot of the mix failed: " + e.getCause(), e.getCause());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (failed == null) {
                    failed = new MixinCopyException("the mix was interrupted", e);
                }
            }
        }
        if (failed != null) {
            throw failed;
        }
        return made;
    }

    private static int findWays() {
        String chosen = Flags.MIX_WAYS;
        return chosen == null ? 1 : Math.max(1, Integer.parseInt(chosen));
    }

    public long[] findTimes() {
        return new long[] {this.keysNanos.sum() / 1_000_000, this.readNanos.sum() / 1_000_000,
            this.copyNanos.sum() / 1_000_000, this.saveNanos.sum() / 1_000_000};
    }

    public void resetTimes() {
        this.keysNanos.reset();
        this.readNanos.reset();
        this.copyNanos.reset();
        this.saveNanos.reset();
    }

    static String nameMembers(Map<String, String> differ) {
        StringBuilder out = new StringBuilder();
        differ.forEach((name, how) -> {
            int end = how.indexOf(": kept \"");
            out.append(out.isEmpty() ? "" : "; ").append(name).append(' ').append(end < 0 ? "differs" : how.substring(0,
                    end));
        });
        return out.toString();
    }

    private static Map<String, String> verify(Map<String, byte[]> readBack, MixinCopy.MixResult fresh) {
        List<String> numbers = new ArrayList<>();
        Map<String, String> differ = new TreeMap<>();
        fresh.classes().forEach((name, bytes) -> {
            byte[] cached = readBack.get(name);
            if (cached == null) {
                differ.put(name, "not kept");
            } else if (!Arrays.equals(cached, bytes)) {
                if (BatchShapes.describeMasked(cached).equals(BatchShapes.describeMasked(bytes))) {
                    numbers.add(name);
                } else {
                    differ.put(name, BatchShapes.describeChange(cached, bytes));
                    String folder = Flags.CACHE_VERIFY_DUMP;
                    RebuildEvidence.dumpCopyTo(folder, name + ".cached", cached);
                    RebuildEvidence.dumpCopyTo(folder, name + ".fresh", bytes);
                }
            }
        });
        LOGGER.info("[Hotwire] cache verify: {} classes, {} in Mixin's numbers alone, {} differ {}",
                fresh.classes().size(), numbers.size(), differ.size(), differ.keySet());
        return differ;
    }
}
