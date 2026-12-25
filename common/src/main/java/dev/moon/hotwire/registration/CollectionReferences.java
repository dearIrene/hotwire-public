package dev.moon.hotwire.registration;

import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.seam.Game;
import dev.moon.hotwire.seam.GameTables;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.update.LiveNames;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class CollectionReferences {
    private static final Logger LOGGER = LoggerFactory.getLogger(CollectionReferences.class);

    static final int WRAPPERS_IN = 512;
    private final Map<String, List<Removal>> removals = new HashMap<>();

    private static volatile @Nullable CollectionReferences running;

    public static List<Object> findTakenOutOfComingOn() {
        CollectionReferences now = running;
        Set<String> coming = Tripwire.getComingOn();

        if (now == null || coming.isEmpty()) {
            return List.of();
        }
        return now.findOut(coming);
    }

    synchronized List<Object> findOut(Collection<String> mods) {
        List<Object> out = new ArrayList<>();
        for (String mod : mods) {
            for (Removal one : this.removals.getOrDefault(mod, List.of())) {
                if (one instanceof Removal.InCollection taken) {
                    out.add(taken.element());
                } else if (one instanceof Removal.InList taken) {
                    out.add(taken.element());
                }
            }
        }
        return out;
    }

    final LazyFields lazyFields = new LazyFields();

    final FixedLists.FirstLists firstLists = new FixedLists.FirstLists();
    final StaticRecomputer.Writer writer;

    final ReflectedOwners reflected = new ReflectedOwners();
    final MultimapParts multimaps = new MultimapParts();

    private final Set<String> unreadable = ConcurrentHashMap.newKeySet();

    CollectionReferences(StaticRecomputer.Writer writer) {
        this.writer = writer;
        running = this;
    }

    boolean addUnreadable(String className) {
        return this.unreadable.add(className);
    }

    ModSearch search(List<String> mods, ModSearch.Types types, Collection<Object> holders,
            Collection<Class<?>> statics, HandedSearch handed, boolean marksEvery) {
        ModSearch search = new ModSearch(mods, types, this, marksEvery);
        Tripwire.runAsHotwire(() -> search.find(holders, statics, handed));
        return search;
    }

    synchronized int takeFound(List<String> mods, ModSearch found, Collection<Object> given) {
        ModSearch search = found.getMods().equals(mods) ? found
                : new ModSearch(mods, found.getTypes(), this, false);
        try {
            Tripwire.runAsHotwire(() -> search.take(found, given));
        } finally {
            this.keep(search);
        }
        return search.getRemovals().values().stream().mapToInt(List::size).sum();
    }

    synchronized int takeFromHolders(List<String> mods, ModSearch.Types types, Collection<Object> holders,
            Collection<Class<?>> statics, BooleanSupplier stale) {
        return stale.getAsBoolean() ? 0 : this.takeFound(mods,
                this.search(mods, types, holders, statics, HandedSearch.NONE, false), List.of());
    }

    private void keep(ModSearch search) {
        this.multimaps.fix(search.getRemovals().values().stream().flatMap(List::stream).map(Removal::container)
                .filter(Objects::nonNull).toList());
        search.getRemovals().forEach((mod, out) -> {
            out.forEach(removal -> removal.resetHolder(this.lazyFields));
            if (!out.isEmpty()) {
                noteChunkTables(out);
                this.removals.computeIfAbsent(mod, any -> new ArrayList<>()).addAll(out);
                LOGGER.info("[Hotwire] {} of {}'s objects were taken out of collections others keep: {}",
                        out.size(), mod, out.stream().map(Removal::describe).distinct().toList());
            }
        });

        if (!search.getUnchangeable().isEmpty()) {
            LOGGER.info("[Hotwire] collections that cannot change keep objects of {}: {}",
                    search.getMods().size() > 4 ? search.getMods().size() + " mods" : search.getMods(),
                    search.getUnchangeable());
        }
    }

    synchronized void putBack(Collection<String> mods) {
        List<Map.Entry<String, Removal>> back = new ArrayList<>();
        for (String mod : mods) {
            List<Removal> removed = this.removals.remove(mod);
            if (removed != null) {
                removed.forEach(one -> back.add(Map.entry(mod, one)));
            }
        }
        back.sort(Comparator.comparingInt(one -> one.getValue() instanceof Removal.InList list ? list.index() : 0));
        noteChunkTables(back.stream().map(Map.Entry::getValue).toList());
        Set<Object> containers = Collections.newSetFromMap(new IdentityHashMap<>());
        back.forEach(one -> {
            if (one.getValue().container() != null) {
                containers.add(one.getValue().container());
            }
        });

        Removal.restoreFixedLists(back.stream().map(Map.Entry::getValue)
                .filter(Removal.InFixedList.class::isInstance).map(Removal.InFixedList.class::cast).toList());
        for (Map.Entry<String, Removal> one : back) {
            if (isOfStoppedSound(one.getValue()) || one.getValue() instanceof Removal.InFixedList) {
                continue;
            }
            try {
                one.getValue().restore();
            } catch (RuntimeException e) {
                LOGGER.warn("[Hotwire] one of {}'s objects could not go back into {}", one.getKey(),
                        one.getValue().describe(), e);
            }
        }
        this.multimaps.fix(containers);

        Set<Object> stillOut = Collections.newSetFromMap(new IdentityHashMap<>());
        this.removals.values().forEach(out -> out.forEach(removal -> {
            if (removal.container() != null) {
                stillOut.add(removal.container());
            }
        }));
        for (Map.Entry<String, Removal> one : back) {
            if (!stillOut.contains(one.getValue().container())) {
                one.getValue().restoreHolder(this.lazyFields);
            }
        }
    }

    private static void noteChunkTables(List<Removal> changed) {
        GameTables tables = Games.getNow().getTables();
        List<Removal> drawn = changed.stream().filter(one -> {
            Object container = one.container();
            return container != null && tables.isDrawnIntoChunks(container);
        }).toList();
        if (!drawn.isEmpty()) {
            tables.redrawChunks(drawn.stream().anyMatch(Removal.InMapValue.class::isInstance));
        }
    }

    private static boolean isOfStoppedSound(Removal removal) {
        Game game = Games.getNow();
        return switch (removal) {
            case Removal.InList one -> game.isStoppedSound(one.element());
            case Removal.InCollection one -> game.isStoppedSound(one.element());
            case Removal.InMap one -> game.isStoppedSound(one.key()) || game.isStoppedSound(one.value());
            default -> false;
        };
    }

    static boolean isCarrier(String statics, Object item) {
        return statics.equals(Owners.findShippedBy(item.getClass())) && !ModPolicy.isStaying(statics);
    }

    private static final String ONECONFIG_NODE = "org.polyfrost.oneconfig.api.config.v1.Node";

    static boolean isOneConfigNode(Class<?> type) {
        for (Class<?> at = type.getSuperclass(); at != null; at = at.getSuperclass()) {
            if (ONECONFIG_NODE.equals(LiveNames.findOwnName(at.getName()))) {
                return true;
            }
        }
        return false;
    }

    static final int UNREADABLE = Integer.MAX_VALUE;

    static int sizeOf(Object many) {
        try {
            return many instanceof Map<?, ?> map ? map.size() : ((Collection<?>) many).size();
        } catch (RuntimeException e) {
            return UNREADABLE;
        }
    }
}
