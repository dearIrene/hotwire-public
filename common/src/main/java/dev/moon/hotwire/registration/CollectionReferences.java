package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.concurrent.Pace;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.seam.Game;
import dev.moon.hotwire.seam.GameTables;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.update.LiveNames;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class CollectionReferences implements FixedLists.Walk {
    private static final Logger LOGGER = LoggerFactory.getLogger(CollectionReferences.class);

    private final Set<String> saidWrapped = ConcurrentHashMap.newKeySet();

    static final int WRAPPERS_IN = 512;
    private final Map<String, List<Removal>> removals = new HashMap<>();

    private static volatile @Nullable CollectionReferences running;

    public static List<Object> findTakenOutOfComingOn() {
        CollectionReferences now = running;
        Set<String> coming = Tripwire.getComingOn();

        if (now == null || coming.isEmpty()) {
            return List.of();
        }
        List<Object> out = new ArrayList<>();
        synchronized (now) {
            for (String mod : coming) {
                for (Removal one : now.removals.getOrDefault(mod, List.of())) {
                    if (one instanceof Removal.InCollection taken) {
                        out.add(taken.element());
                    } else if (one instanceof Removal.InList taken) {
                        out.add(taken.element());
                    }
                }
            }
        }
        return out;
    }

    private final LazyFields lazyFields = new LazyFields();

    private final FixedLists.FirstLists firstLists = new FixedLists.FirstLists();
    private final StaticRecomputer.Writer writer;

    private IdentityHashMap<Object, Set<String>> seen = new IdentityHashMap<>();

    private Set<String> reader = TakeReach.GAME;
    List<String> mods = List.of();

    final ReflectedOwners reflected = new ReflectedOwners();

    private ElementOwners owners = new ElementOwners(List.of(), Set.of(), new IdentityHashMap<>(), this.reflected);
    private Map<String, List<Removal>> mine = Map.of();

    @Nullable String readingStaticsOf;

    static volatile @Nullable String staticsOrder;

    private @Nullable Object collecting;

    private @Nullable Set<String> collectingReaders;

    private @Nullable String keptFor;

    private @Nullable Set<Object> wrapping;

    private final CheckReport checkReport = new CheckReport();
    private ElementTakes.@Nullable Answers lastAnswered;

    private Set<Object> readThrough = Collections.newSetFromMap(new IdentityHashMap<>());

    private WalkReport report = new WalkReport();

    private ElementTakes.@Nullable Answers prepared;
    private List<String> preparedFor = List.of();

    private static final boolean NO_PRINTS = Flags.NO_FINGERPRINTS;
    private static final @Nullable String TRACE = Flags.TRACE_ELEMENT;
    private boolean inSmall;

    final TakeCandidates candidates = new TakeCandidates(this.reflected);

    synchronized void forgetPrepared() {
        this.prepared = null;
    }

    void forgetClosedWorld() {
        this.forgetPrepared();
        this.owners.getWrappers().forgetObjects();
        this.candidates.forgetObjects();
    }

    private final Map<String, Integer> cannotChange = new ConcurrentHashMap<>();

    final ElementLook look = new ElementLook();

    CollectionReferences(StaticRecomputer.Writer writer) {
        this.writer = writer;
        running = this;
    }

    private final MultimapParts multimaps = new MultimapParts();

    synchronized void takeOut(List<String> mods, Collection<Object> holders, Collection<Class<?>> statics,
            HandedSearch handed) {
        Tripwire.runAsHotwire(() -> this.takeOutNow(mods, holders, statics, handed));
    }

    private void takeOutNow(List<String> mods, Collection<Object> holders, Collection<Class<?>> statics,
            HandedSearch handed) {
        ElementTakes.Answers ready = this.prepared != null && this.preparedFor.equals(mods) ? this.prepared : null;
        this.prepared = null;

        if (ready == null) {
            this.owners = new ElementOwners(List.of(), Set.of(), new IdentityHashMap<>(), this.reflected);
        }
        List<Runnable> ahead = ready != null ? List.of() : this.look.open(mods);
        try {
            if (ready != null) {
                this.takeAll(ready, mods);
                this.takeWrappedIn(holders);
            } else if (ahead == null) {
                this.candidates.beginWalk();
                try {
                    this.walk(mods, holders, statics, handed);
                } finally {
                    this.candidates.endWalk();
                }
                this.look.close();
            } else {
                this.begin(mods);
                this.takeAll(ElementTakes.prepare(ahead, mods, this.look.takeContainersOfTakes(),
                        this.look.getNotes()::findPrint, this::isOfRemoval), mods);
                this.takeWrappedIn(holders);
            }
        } catch (RuntimeException | LinkageError e) {
            this.look.drop();
            throw e;
        } finally {
            this.endRemoval(mods);
        }
    }

    synchronized int takeFromHolders(List<String> mods, Collection<Object> holders, Collection<Class<?>> statics,
            BooleanSupplier stale) {
        if (stale.getAsBoolean()) {
            return 0;
        }
        int[] count = new int[1];
        Tripwire.runAsHotwire(() -> {
            this.prepared = null;
            try {
                this.candidates.beginWalk();
                try {
                    this.walk(mods, holders, statics, HandedSearch.NONE);
                } finally {
                    this.candidates.endWalk();
                }
                for (List<Removal> out : this.mine.values()) {
                    count[0] += out.size();
                }
            } finally {
                this.endRemoval(mods);
            }
        });
        return count[0];
    }

    private void endRemoval(List<String> mods) {
        this.walkBegan = 0;
        this.multimaps.fix(this.mine.values().stream().flatMap(List::stream).map(Removal::container)
                .filter(Objects::nonNull).toList());
        this.mine.forEach((mod, out) -> {
            out.forEach(removal -> removal.resetHolder(this.lazyFields));
            if (!out.isEmpty()) {
                noteChunkTables(out);
                this.removals.computeIfAbsent(mod, any -> new ArrayList<>()).addAll(out);
                LOGGER.info("[Hotwire] {} of {}'s objects were taken out of collections others keep: {}",
                        out.size(), mod, out.stream().map(Removal::describe).distinct().toList());
            }
        });
        if (!this.cannotChange.isEmpty()) {
            LOGGER.info("[Hotwire] collections that cannot change keep objects of {}: {}",
                    mods.size() > 4 ? mods.size() + " mods" : mods,
                    new TreeMap<>(this.cannotChange));
            this.cannotChange.clear();
        }

        this.seen = new IdentityHashMap<>();
        this.readThrough = Collections.newSetFromMap(new IdentityHashMap<>());
        this.mods = List.of();
        this.owners = new ElementOwners(List.of(), Set.of(), new IdentityHashMap<>(), this.reflected);

        this.ownClassAsked = null;
        this.ownClassOwner = null;
        this.ownStaticsAsked = null;
        this.ownOwnersAsked = null;
        this.ownReadersAsked = null;
        this.mine = Map.of();
    }

    boolean visit(Object value) {
        Set<String> before = this.seen.get(value);
        if (before == null) {
            this.seen.put(value, this.reader);
            return true;
        }
        Set<String> now = TakeReach.join(before, this.reader);
        if (now.equals(before)) {
            return false;
        }
        this.seen.put(value, now);
        return true;
    }

    Set<String> getReader() {
        return this.reader;
    }

    void leave(Set<String> was) {
        this.reader = was;
    }

    Set<String> enter(Object object) {
        Set<String> was = this.reader;
        if (ElementLook.isLooking()) {
            this.reader = TakeReach.findReaders(object.getClass(), was);
        }
        return was;
    }

    synchronized String describeTakesFor(List<String> mods, IdentityHashMap<Object, CollectionNotes.NoteSummary> known,
            IdentityHashMap<Object, CollectionNotes.Holder> watched) {
        List<Object> containers = new ArrayList<>();
        List<Runnable> takes = this.look.getNotes().findTakesFor(mods, false, containers);
        Map<String, Integer> found = new TreeMap<>();

        this.begin(mods);
        try {
            for (int at = 0; at < takes.size(); at++) {
                Object container = containers.get(at);
                if (takes.get(at) instanceof ElementTakes.NotedTake noted && noted.ask() != null
                        && this.holdsOwned(container) && this.checkReport.isOnlyThroughNotes(container)) {
                    this.onlyThroughNotes.merge(container.getClass().getSimpleName() + " of " + describeSize(container)
                            + " from " + this.look.getNotes().findOrigin(container).staticsOf(), 1, Integer::sum);
                } else if (takes.get(at) instanceof ElementTakes.NotedTake noted && noted.ask() != null
                        && this.holdsOwned(container) && this.isReadOnlyBy(container, mods)) {
                    this.readOnlyByOff.merge(container.getClass().getSimpleName() + " of " + describeSize(container)
                            + " from " + this.look.getNotes().findOrigin(container).staticsOf() + " holding "
                            + this.findClassesOwned(container), 1, Integer::sum);
                } else if (takes.get(at) instanceof ElementTakes.NotedTake noted && noted.ask() != null
                        && this.holdsOwned(container)) {
                    CollectionNotes.Origin origin = this.look.getNotes().findOrigin(container);
                    found.merge(container.getClass().getSimpleName() + " of " + describeSize(container) + " from "
                            + origin.staticsOf() + (origin.field() == null ? "" : " " + origin.field()
                            .getDeclaringClass().getName() + "." + origin.field().getName())
                            + (this.look.getNotes().isOfWorld(container) ? " (world)" : "")
                            + CheckReport.describeKnown(known.get(container))
                            + CheckReport.describeAnswered(this.lastAnswered, container)
                            + CheckReport.describeFiled(noted)
                            + this.checkReport.describePath(container, known, watched) + " holding "
                            + this.findClassesOwned(container), 1, Integer::sum);
                }
            }
        } finally {
            this.endRemoval(mods);
        }
        return found.toString();
    }

    private final Map<String, Integer> onlyThroughNotes = new TreeMap<>();

    private final Map<String, Integer> readOnlyByOff = new TreeMap<>();

    @SuppressWarnings("ReferenceEquality")
    private boolean isReadOnlyBy(Object container, List<String> mods) {
        Set<String> readers = this.look.getNotes().findReaders(container);
        return readers != TakeReach.GAME && !readers.isEmpty() && mods.containsAll(readers);
    }

    synchronized String takeReadOnlyByOff() {
        String said = this.readOnlyByOff.toString();
        this.readOnlyByOff.clear();
        return said;
    }

    synchronized String takeOnlyThroughNotes() {
        String said = this.onlyThroughNotes.toString();
        this.onlyThroughNotes.clear();
        return said;
    }

    synchronized void traceReach(boolean on) {
        if (on) {
            this.checkReport.begin();
        } else {
            this.checkReport.endCheck();
        }
    }

    synchronized void traceLook(boolean on) {
        if (on) {
            this.checkReport.begin();
        } else {
            this.checkReport.endLook();
        }
    }

    private boolean holdsOwned(Object container) {
        for (Object item : findItems(container)) {
            if (item != null && this.owners.findOwnerOf(item, false) != null) {
                return true;
            }
        }
        return false;
    }

    private static List<?> findItems(Object container) {
        return new ArrayList<>(container instanceof Map<?, ?> map ? map.values()
                : container instanceof Collection<?> all ? all : container instanceof Object[] array
                ? Arrays.asList(array) : List.of());
    }

    private Set<String> findClassesOwned(Object container) {
        Set<String> found = new TreeSet<>();
        for (Object item : findItems(container)) {
            String owner = item == null || found.size() >= 4 ? null : this.owners.findOwnerOf(item, false);
            if (item != null && owner != null) {
                found.add(item.getClass().getName() + " of " + owner);
            }
        }
        return found;
    }

    private static final String ONECONFIG_NODE = "org.polyfrost.oneconfig.api.config.v1.Node";

    private static boolean isOneConfigNode(Class<?> type) {
        for (Class<?> at = type.getSuperclass(); at != null; at = at.getSuperclass()) {
            if (ONECONFIG_NODE.equals(LiveNames.findOwnName(at.getName()))) {
                return true;
            }
        }
        return false;
    }

    synchronized void takeRevealed(Collection<String> coming) {
        Tripwire.runAsHotwire(() -> {
            List<String> stillOff = Tripwire.findWatched().stream().filter(mod -> !coming.contains(mod)).toList();
            if (stillOff.isEmpty()) {
                return;
            }
            List<Object> containers = new ArrayList<>();
            List<Runnable> revealed = this.look.getNotes().findTakesRevealed(coming, containers);
            if (revealed.isEmpty()) {
                return;
            }
            LOGGER.info("[Hotwire] {} coming on can reach {} objects of mods still off", coming, revealed.size());
            this.begin(stillOff);
            try {
                this.takeAll(ElementTakes.prepare(revealed, stillOff, containers, this.look.getNotes()::findPrint,
                        this::isOfRemoval), stillOff);
            } finally {
                this.endRemoval(stillOff);
            }
        });
    }

    private void readStatic(FieldSlots.Slot field, Object value, boolean game) {
        if ((field.isPlainOnly() && (value instanceof Collection<?> || value instanceof Map<?, ?>
                || value instanceof Object[])) || CollectionParts.holdsNoTake(value)) {
            return;
        }
        if (FixedMultimaps.isFixed(value)) {
            FixedMultimaps.removeFromField(this, field, null);
            return;
        }
        CollectionNotes notes = ElementLook.isLooking() ? this.look.getNotes() : null;

        if (notes != null && !NO_PRINTS && !this.rereading && notes.isReadBy(value, this.reader)
                && notes.isUnchanged(value)) {
            return;
        }
        if (notes != null) {
            notes.begin(value, new CollectionNotes.Origin(this.readingStaticsOf, game, field), this.reader);
        }
        boolean completed = false;
        if (this.checkReport.isOn()) {
            this.checkReport.enter("static " + field.getDeclaringClass().getName() + "." + field.getName());
        }
        try {
            if (game && value instanceof Map<?, ?> map && sizeOf(map) <= LookRoots.LARGEST) {
                this.readChanging(map, now -> NamespacedMaps.removeFrom(this, (Map<?, ?>) now));
            }
            this.collect(value);

            if (value instanceof List<?> list && (sizeOf(list) <= LookRoots.LARGEST
                    || (this.rereading && sizeOf(list) != UNREADABLE))
                    && CollectionParts.isFixedSize(list) && field.getType().isAssignableFrom(List.class)) {
                FixedLists.removeFromField(this, field, null);
            }

            if (game && CollectionParts.isGameObject(value)) {
                this.noteWrappedInside(value, LookRoots.WRAPPED_STEPS);
            }

            if (!(value instanceof Collection<?>) && !(value instanceof Map<?, ?>) && !(value instanceof Object[])
                    && (ElementLook.isLooking() || this.owners.findOwnerAmong(value) == null)) {
                this.lookInto(value);
            }
            completed = true;
        } finally {
            this.checkReport.leave();
            if (notes != null) {
                notes.end(value, completed);
            }
        }
    }

    synchronized boolean prepare(List<String> mods) {
        boolean[] ready = new boolean[1];
        Tripwire.runAsHotwire(() -> ready[0] = this.prepareNow(mods));
        return ready[0];
    }

    private boolean prepareNow(List<String> mods) {
        this.prepared = null;
        if (ElementLook.isLooking()) {
            return false;
        }
        List<Runnable> ahead = this.look.open(mods);
        if (ahead == null) {
            return false;
        }
        this.begin(mods);
        long began = System.nanoTime();
        List<Object> containers = this.look.takeContainersOfTakes();
        ElementTakes.Answers made = ElementTakes.prepare(ahead, mods, containers, this.look.getNotes()::findPrint,
                this::isOfRemoval);
        this.prepared = made;
        this.lastAnswered = ElementLook.isChecking() ? made : null;
        this.preparedFor = List.copyOf(mods);
        LOGGER.info("[Hotwire] {} of {} noted takes answered for {} ahead of the hold in {} ms; {} left in place, where"
                + " nothing on can reach them", made.takes().size(), ahead.size(), mods,
                (System.nanoTime() - began) / 1_000_000, this.look.getNotes().countLastLeft());
        return true;
    }

    private void takeWrappedIn(Collection<Object> holders) {
        for (Object holder : holders) {
            if (CollectionParts.isGameObject(holder) && this.owners.findOwnerAmong(holder) == null) {
                this.noteWrappedInside(holder, LookRoots.WRAPPED_STEPS);
            }
        }
    }

    private void takeAll(ElementTakes.Answers answers, List<String> mods) {
        this.look.getNotes().notePrintsAfter(answers.prints().keySet(), () -> {
            for (Object changed : ElementTakes.applyPrepared(answers, mods, this::describeOrigin)) {
                if (this.visit(changed)) {
                    this.collect(changed);
                }
            }
        });
    }

    private String describeOrigin(Object container) {
        return String.valueOf(this.look.getNotes().findOrigin(container).staticsOf());
    }

    private boolean rereading;
    private @Nullable IdentityHashMap<Object, String> walkOut;

    private void begin(List<String> mods) {
        this.keptFor = null;
        this.seen = new IdentityHashMap<>();
        this.readThrough = Collections.newSetFromMap(new IdentityHashMap<>());
        this.reader = TakeReach.GAME;
        this.mods = List.copyOf(mods);
        IdentityHashMap<Object, String> out = Games.getNow().findOutContent();
        this.owners = new ElementOwners(mods, Games.getNow().getRegistered(), out, this.reflected);

        CollectionNotes notes = ElementLook.isLooking() ? this.look.getNotes() : null;
        this.rereading = notes != null && !out.isEmpty() && notes.isOutUnread(out);
        this.walkOut = out;
        if (!out.isEmpty()) {
            LOGGER.debug("[Hotwire] the walk for {} takes {} objects that left the registries as their mods'{}",
                    mods.size() > 4 ? mods.size() + " mods" : mods, out.size(),
                    ElementLook.isLooking() ? ", in a look" : "");
        }
        Map<String, List<Removal>> mine = new LinkedHashMap<>();
        mods.forEach(mod -> mine.put(mod, new ArrayList<>()));
        this.mine = mine;
    }

    private void walk(List<String> mods, Collection<Object> holders, Collection<Class<?>> statics,
            HandedSearch handed) {
        long began = System.nanoTime();
        this.begin(mods);

        this.walkBegan = ElementLook.isLooking() ? 0 : began;
        this.walkSaid = began;
        this.steps = 0;
        this.report = new WalkReport();

        CollectionNotes notes = ElementLook.isLooking() ? this.look.getNotes() : null;
        long holdersBegan = System.nanoTime();
        if (notes != null) {
            notes.setInWorld(true);
        }

        Set<Object> looked = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Object> read = new ArrayList<>(holders.size());
        Set<Object> wrapped = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Object holder : holders) {
            if (looked.add(holder) && !ElementLook.isLeftToOthers(holder)
                    && (ElementLook.isLooking() || this.owners.findOwnerAmong(holder) == null)) {
                read.add(holder);
                if (CollectionParts.isGameObject(holder)) {
                    wrapped.add(holder);
                }
            }
        }
        this.wrapping = wrapped;
        try {
            for (Object holder : read) {
                ElementLook.stopIfAsked();
                Pace.rest();
                long holderBegan = System.nanoTime();
                this.lookInto(holder);
                if (wrapped.contains(holder)) {
                    this.noteWrappedInside(holder, LookRoots.WRAPPED_STEPS);
                }
                this.report.timeHolder(holder.getClass(), holderBegan);
            }
        } finally {
            this.wrapping = null;
        }
        this.report.time(holdersBegan, holders.size() + " game objects");
        long handedBegan = System.nanoTime();
        for (Object holder : handed.findHolders()) {
            if (this.visit(holder)) {
                this.collect(holder);
            }
        }
        if (notes != null) {
            notes.setInWorld(false);
        }
        this.report.time(handedBegan, "what was handed to " + handed.consumers());

        List<Class<?>> ordered = new ArrayList<>(statics.size());
        List<Class<?>> ofMods = new ArrayList<>();
        for (Class<?> owner : statics) {
            (Owners.findModOf(owner) == null ? ordered : ofMods).add(owner);
        }
        String order = staticsOrder;
        if (order != null) {
            Collections.reverse(ordered);
            Collections.reverse(ofMods);
        }
        if ("backwards".equals(order)) {
            ofMods.addAll(ordered);
            ordered = ofMods;
        } else {
            ordered.addAll(ofMods);
        }
        int unchanged = 0;
        StaticsTimes times = new StaticsTimes();
        for (Class<?> owner : ordered) {
            ElementLook.stopIfAsked();
            Pace.rest();

            long listsBegan = System.nanoTime();
            List<FieldSlots.Slot> fields = Fields.getReferenceFields(owner, true);
            long printBegan = System.nanoTime();
            times.lists += printBegan - listsBegan;

            long print = notes == null ? Fingerprints.UNKNOWN : printFields(owner);
            long ownerBegan = System.nanoTime();
            times.prints += ownerBegan - printBegan;
            if (notes != null && !this.rereading && notes.isStaticsUnchanged(owner, print)) {
                unchanged++;
                continue;
            }
            boolean game = GameNames.isGame(owner.getName());

            this.readingStaticsOf = Owners.findModOrShipper(owner);
            this.reader = notes == null ? TakeReach.GAME : TakeReach.findReaders(owner, TakeReach.GAME);
            long readsBegan = System.nanoTime();
            times.owners += readsBegan - ownerBegan;
            for (FieldSlots.Slot field : fields) {
                Object value = CollectionParts.read(field, null);
                if (value != null && this.visit(value)) {
                    this.readStatic(field, value, game);
                }
            }
            if (notes != null) {
                notes.noteStatics(owner, print);
            }
            long ended = System.nanoTime();
            times.reads += ended - readsBegan;
            if (fields.isEmpty()) {
                times.empty++;
                times.emptyNanos += ended - listsBegan;
            }
            this.report.time(ownerBegan, owner.getName());
        }
        LOGGER.info("[Hotwire] the statics walk by part: field lists {} ms, prints {} ms, owners {} ms, reads and"
                + " below {} ms; {} classes with no reference statics took {} ms of it; read the old way: {}",
                times.lists / 1_000_000, times.prints / 1_000_000, times.owners / 1_000_000, times.reads / 1_000_000,
                times.empty, times.emptyNanos / 1_000_000, Fields.takeOldWay());
        if (notes != null) {
            this.readNotedAgain(notes, unchanged);
        }
        this.readingStaticsOf = null;
        this.reader = TakeReach.GAME;

        if (this.rereading) {
            this.look.getNotes().markOutRead(this.walkOut);
        }
        this.report.end(ElementLook.isLooking(), mods, statics.size(), began, this.owners.getWrappers().describe(),
                this.candidates);
    }

    private static final class StaticsTimes {
        private long lists;
        private long prints;
        private long owners;
        private long reads;
        private int empty;
        private long emptyNanos;
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    private static String describeSize(Object container) {
        try {
            return switch (container) {
                case Collection<?> all -> String.valueOf(all.size());
                case Map<?, ?> map -> String.valueOf(map.size());
                case Object[] array -> String.valueOf(array.length);
                default -> "?";
            };
        } catch (RuntimeException e) {
            return "?";
        }
    }

    private static final long SLOW_READ_NANOS = 1_000_000;

    private void readNotedAgain(CollectionNotes notes, int staticsUnchanged) {
        long began = System.nanoTime();
        int again = 0;
        List<Object> changed = notes.findChanged();
        long printed = System.nanoTime();
        for (Object container : changed) {
            ElementLook.stopIfAsked();
            if (this.seen.containsKey(container)) {
                continue;
            }
            this.reader = notes.findReaders(container);
            this.seen.put(container, this.reader);
            again++;
            CollectionNotes.Origin origin = notes.findOrigin(container);
            this.readingStaticsOf = origin.staticsOf();
            this.checkReport.enter(CheckReport.NOTES);
            long readBegan = System.nanoTime();
            try {
                if (origin.field() != null) {
                    this.readStatic(origin.field(), container, origin.game());
                } else if (!(container instanceof Collection<?>) && !(container instanceof Map<?, ?>)
                        && !(container instanceof Object[]) && notes.findWrapped(container) > 0) {
                    this.noteWrappedInside(container, notes.findWrapped(container));
                } else if (notes.isLookedInto(container)) {
                    this.lookIntoNow(container);
                } else {
                    this.collect(container);
                }
            } finally {
                this.checkReport.leave();
            }

            if (System.nanoTime() - readBegan >= SLOW_READ_NANOS) {
                this.report.time(readBegan, "notes: " + container.getClass().getName() + " of "
                        + describeSize(container) + " (" + origin.staticsOf() + ")");
            }
        }
        long readAgain = System.nanoTime();
        int moved = 0;

        boolean whole = notes.isWhole();
        List<Map.Entry<Object, CollectionNotes.Holder>> holders = notes.findHolders();

        long[] prints = new long[holders.size()];
        if (!whole) {
            LookWorkers.runEach(prints.length, at -> {
                Map.Entry<Object, CollectionNotes.Holder> one = holders.get(at);
                prints[at] = one.getValue().print() == Fingerprints.UNKNOWN ? Fingerprints.UNKNOWN
                        : printFields(one.getKey());
            });
        }
        for (int at = 0; at < prints.length; at++) {
            Map.Entry<Object, CollectionNotes.Holder> one = holders.get(at);
            ElementLook.stopIfAsked();
            Object holder = one.getKey();
            long was = one.getValue().print();
            if (!whole && was != Fingerprints.UNKNOWN && was == prints[at]) {
                continue;
            }
            this.reader = one.getValue().readers();
            this.readingStaticsOf = one.getValue().staticsOf();

            boolean firstVisit = this.visit(holder);
            if (firstVisit || (one.getValue().through() && !this.readThrough.contains(holder))) {
                moved++;
                notes.setInWorld(one.getValue().ofWorld());
                this.checkReport.enter(CheckReport.NOTES);
                try {
                    this.lookIntoNow(holder);
                } finally {
                    this.checkReport.leave();
                    notes.setInWorld(false);
                }
            }
        }
        long ended = System.nanoTime();
        LOGGER.info("[Hotwire] the look read {} collections of the notes again in {} ms ({} passed as unchanged), {}"
                + " objects whose fields moved (of {} watched), and passed the statics of {} classes unchanged; prints"
                + " {} ms, reads again {} ms, holders {} ms", again,
                (ended - began) / 1_000_000, notes.countLeftUnchanged(), moved, holders.size(), staticsUnchanged,
                (printed - began) / 1_000_000, (readAgain - printed) / 1_000_000, (ended - readAgain) / 1_000_000);
    }

    void takeOrNote(String owner, @Nullable Set<String> candidates, Supplier<@Nullable String> asked,
            Consumer<String> take, @Nullable Object element) {
        this.takeOrNote(owner, candidates, asked, take, element, null);
    }

    private void takeOrNote(String owner, @Nullable Set<String> candidates, Supplier<@Nullable String> asked,
            Consumer<String> take, @Nullable Object element, @Nullable Set<String> calledThrough) {
        String kept = this.keptFor;
        this.keptFor = null;
        if (!ElementLook.isLooking()) {
            this.takeNow(owner, element, take);
            return;
        }
        Set<String> under = this.findUnder(candidates, owner, element);
        if (this.isPassedInLook(owner, under, calledThrough, element)) {
            return;
        }
        boolean small = this.inSmall;
        Supplier<@Nullable String> whose = ElementTakes.timeAsk(() -> {
            boolean was = this.inSmall;
            this.inSmall = small;
            try {
                return asked.get();
            } finally {
                this.inSmall = was;
            }
        }, element == null ? "null" : element.getClass().getName());
        this.report.count(candidates != null);
        this.note(new ElementTakes.FunctionTake(whose, take, under, calledThrough, true, kept), owner, element, under);
    }

    @SuppressWarnings("unchecked")
    private void takeOrNoteItem(String owner, Collection<Object> items, Object item, boolean inList) {
        String kept = this.keptFor;
        this.keptFor = null;
        if (!ElementLook.isLooking()) {
            this.trace(item, "is taken for", owner);
            if (inList) {
                ElementTakes.takeOrUnwrapInList((List<Object>) items, item, owner, this.getRemovalsOf(owner));
            } else {
                ElementTakes.takeFromCollection(items, item, this.getRemovalsOf(owner));
            }
            this.look.getNotes().forgetPrint(this.collecting);
            return;
        }
        Set<String> candidates = this.candidates.find(item, this.inSmall);
        Set<String> calledThrough = TakeReach.findCalledThrough(item);
        Set<String> under = this.findUnder(candidates, owner, item);
        if (this.isPassedInLook(owner, under, calledThrough, item)) {
            return;
        }
        this.report.count(candidates != null);
        this.note(new ElementTakes.ItemTake(item, this.findCollectingRef(items), this, this.inSmall, inList, under,
                calledThrough, kept), owner, item, under);
    }

    @SuppressWarnings("NullAway")
    private void takeOrNoteEntry(String owner, Map<Object, Object> entries, @Nullable Object key,
            @Nullable Object value) {
        String kept = this.keptFor;
        this.keptFor = null;
        if (!ElementLook.isLooking()) {
            this.trace(value, "is taken for", owner);
            ElementTakes.takeFromMap(entries, key, value, this.getRemovalsOf(owner));
            this.look.getNotes().forgetPrint(this.collecting);
            return;
        }
        Set<String> candidates = this.candidates.findForEntry(key, value, this.inSmall, this.owners.getNames());
        Set<String> calledThrough = TakeReach.findCalledThrough(key, value);
        Set<String> under = this.findUnder(candidates, owner, value);
        if (this.isPassedInLook(owner, under, calledThrough, value)) {
            return;
        }
        this.report.count(candidates != null);
        this.note(new ElementTakes.MapTake(key, value, this.findCollectingRef(entries), this, this.inSmall, under,
                calledThrough, kept), owner, value, under);
    }

    private void takeNow(String owner, @Nullable Object element, Consumer<String> take) {
        this.trace(element, "is taken for", owner);
        take.accept(owner);
        this.look.getNotes().forgetPrint(this.collecting);
    }

    private boolean isPassedInLook(String owner, @Nullable Set<String> under, @Nullable Set<String> calledThrough,
            @Nullable Object element) {
        if (under != null && under.size() == 1 && this.isInOwnCollection(under)) {
            this.trace(element, "is its collection's own, of", owner);
            this.report.countOwnLeft();
            return true;
        }

        Set<String> readers = this.collectingReaders;
        if (this.collecting != null && readers != null
                && TakeReach.isNeverNeeded(owner, under, calledThrough, readers)) {
            this.trace(element, "is never needed, of", owner);
            this.report.countOwnLeft();
            return true;
        }
        return false;
    }

    private void note(ElementTakes.NotedTake noted, String owner, @Nullable Object element,
            @Nullable Set<String> under) {
        if (this.look.hasNoted(noted)) {
            this.trace(element, "is noted under", under);
            this.report.countNoted(owner);
        } else {
            this.takeNow(owner, element, noted::take);
        }
    }

    private @Nullable WeakReference<Object> collectingRef;

    private WeakReference<Object> findCollectingRef(Object container) {
        WeakReference<Object> ref = this.collectingRef;
        if (ref == null || !ref.refersTo(container)) {
            ref = new WeakReference<>(container);
            this.collectingRef = ref;
        }
        return ref;
    }

    private @Nullable Set<String> findUnder(@Nullable Set<String> candidates, String owner, @Nullable Object element) {
        List<String> recorded = this.recorded;
        recorded.clear();
        this.owners.addRecordedCandidates(element, recorded);
        return this.candidates.withEach(this.candidates.withOwner(candidates, owner), recorded);
    }

    @Override
    public @Nullable Set<String> joinUnder(@Nullable Set<String> so, Object item, String owner) {
        Set<String> under = so == null ? null : this.findUnder(this.candidates.find(item, this.inSmall), owner, item);
        this.trace(item, "in a list that cannot change is filed under", under);
        return under == null ? null : this.candidates.withEach(so, List.copyOf(under));
    }

    private boolean isOfRemoval(Object container) {
        return (container instanceof Collection<?> || container instanceof Map<?, ?>)
                && this.owners.findOwnerAmong(container) != null;
    }

    private boolean isInOwnCollection(Set<String> under) {
        Object in = this.collecting;
        if ((!(in instanceof Collection<?>) && !(in instanceof Map<?, ?>)) || !this.look.getNotes().isBeingRead(in)) {
            return false;
        }
        String own = this.owners.findOwnerAmong(in);
        return own != null && under.contains(own);
    }

    private boolean isOwnPlain(String mod, Object item) {
        Set<String> readers = this.collectingReaders;
        String statics = this.readingStaticsOf;
        return !this.inSmall && (readers != null ? isReadByOwnOnly(readers, mod, item)
                : statics != null && (mod.equals(statics) || isCarrier(statics, item)))
                && Fields.getRecordParts(item.getClass()).isEmpty() && !ValueOwners.isLambda(item)
                && mod.equals(Owners.findModOrShipper(item.getClass()));
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean isReadByOwnOnly(Set<String> readers, String mod, Object item) {
        if (readers == TakeReach.GAME || readers.isEmpty()) {
            return false;
        }
        for (String reader : readers) {
            if (!reader.equals(mod) && !isCarrier(reader, item)) {
                return false;
            }
        }
        return true;
    }

    private @Nullable Map<String, List<String>> fileUnderOthers(@Nullable Object key, Object element,
            @Nullable Map<String, List<String>> filed) {
        if (!ElementLook.isLooking() || !(key instanceof String name) || ValueOwners.isPlain(element)
                || !Wrappers.isOfAnotherMod(element.getClass())) {
            return filed;
        }
        String own = Owners.findModOrShipper(element.getClass());
        Map<String, List<String>> found = filed;
        for (String mod : this.owners.getNames().findAll(name)) {
            if (!mod.equals(own)) {
                if (found == null) {
                    found = new HashMap<>();
                }
                found.computeIfAbsent(mod, any -> new ArrayList<>()).add(name);
            }
        }
        return found;
    }

    private void noteFiledUnder(Map<Object, Object> entries, Map<String, List<String>> filed) {
        filed.forEach((mod, keys) -> this.takeOrNote(mod, Set.of(mod), ElementTakes.askWeak(entries, one -> mod),
                new FiledEntries(entries, mod, Set.copyOf(keys)), null, null));
    }

    private final class FiledEntries implements ElementTakes.TwoStepTake, Consumer<String> {
        private final WeakReference<Map<Object, Object>> map;
        private final String mod;
        private final Set<String> keys;
        private @Nullable List<Map.Entry<Object, Object>> asked;

        FiledEntries(Map<Object, Object> map, String mod, Set<String> keys) {
            this.map = new WeakReference<>(map);
            this.mod = mod;
            this.keys = keys;
        }

        @Override
        public void askAhead() {
            this.asked = this.findTaken();
        }

        private @Nullable List<Map.Entry<Object, Object>> findTaken() {
            Map<Object, Object> now = this.map.get();
            if (now == null) {
                return null;
            }
            List<Map.Entry<Object, Object>> taken = new ArrayList<>();
            for (Map.Entry<Object, Object> entry : Wrappers.copyEntries(now)) {
                Object value = entry.getValue();
                if (entry.getKey() instanceof String key && value != null && this.keys.contains(key)
                        && this.mod.equals(CollectionReferences.this.owners.findOwnerOfEntry(key, value, false))) {
                    taken.add(entry);
                }
            }
            return taken;
        }

        @Override
        public void accept(String owner) {
            List<Map.Entry<Object, Object>> found = this.asked != null ? this.asked : this.findTaken();
            this.asked = null;
            Map<Object, Object> now = this.map.get();
            if (now == null || found == null) {
                return;
            }
            for (Map.Entry<Object, Object> entry : found) {
                ElementTakes.takeFromMap(now, entry.getKey(), entry.getValue(),
                        CollectionReferences.this.getRemovalsOf(owner));
            }
        }
    }

    private static boolean isCarrier(String statics, Object item) {
        return statics.equals(Owners.findShippedBy(item.getClass())) && !ModPolicy.isStaying(statics);
    }

    private boolean isRecordOfAnother(Object item, @Nullable String owner) {
        if (!ElementLook.isLooking() || !this.owners.canRecordAnother(item.getClass())) {
            return false;
        }
        String recorded = this.owners.findRecordOfAnother(item);
        return recorded != null && !recorded.equals(owner);
    }

    private void trace(@Nullable Object item, String what, @Nullable Object answer) {
        if (TRACE == null || item == null || !item.getClass().getSimpleName().equals(TRACE)) {
            return;
        }
        Object in = this.collecting;
        LOGGER.info("[Hotwire] trace: a {} {} {}, in a {} of {}'s statics{}{}", TRACE, what, answer,
                in == null ? "field" : ElementTakes.describe(in), this.readingStaticsOf, this.inSmall ? ", small" : "",
                ElementLook.isLooking() ? ", in a look" : ", in a hold");
    }

    private @Nullable Class<?> ownClassAsked;
    private @Nullable String ownStaticsAsked;
    private @Nullable Set<String> ownReadersAsked;
    private @Nullable ElementOwners ownOwnersAsked;
    private boolean ownClassAnswer;
    private @Nullable String ownClassOwner;

    @SuppressWarnings("ReferenceEquality")
    private @Nullable String findOwnPlainOwner(Object item) {
        String statics = this.readingStaticsOf;
        Set<String> readers = this.collectingReaders;
        if (this.inSmall || (readers != null ? readers == TakeReach.GAME : statics == null)
                || this.owners.isRegistered(item)) {
            return null;
        }
        Class<?> type = item.getClass();
        if (type != this.ownClassAsked || this.owners != this.ownOwnersAsked || readers != this.ownReadersAsked
                || !Objects.equals(statics, this.ownStaticsAsked)) {
            this.ownClassAsked = type;
            this.ownStaticsAsked = statics;
            this.ownReadersAsked = readers;
            this.ownOwnersAsked = this.owners;
            String owner = ElementOwners.isGameObject(item) || ValueOwners.isLambda(item) ? null
                    : this.owners.findOwnOwner(item);
            this.ownClassAnswer = owner != null && this.isOwnPlain(owner, item);
            this.ownClassOwner = owner;
        }
        return this.ownClassAnswer ? this.ownClassOwner : null;
    }

    @Override
    public List<Removal> getRemovalsOf(String mod) {
        return this.mine.computeIfAbsent(mod, any -> new ArrayList<>());
    }

    @Override
    public List<String> getMods() {
        return this.mods;
    }

    @Override
    public ElementOwners getOwners() {
        return this.owners;
    }

    @Override
    public boolean isInSmall() {
        return this.inSmall;
    }

    @Override
    public void setInSmall(boolean small) {
        this.inSmall = small;
    }

    @Override
    public ElementLook getLook() {
        return this.look;
    }

    @Override
    public StaticRecomputer.Writer getWriter() {
        return this.writer;
    }

    @Override
    public FixedLists.FirstLists getFirstLists() {
        return this.firstLists;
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

        this.look.getNotes().notePrintsAfter(containers, () -> {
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
        });
    }

    private static void noteChunkTables(List<Removal> changed) {
        GameTables tables = Games.getNow().getTables();
        List<Removal> drawn = changed.stream().filter(one -> one.container() != null
                && tables.isDrawnIntoChunks(one.container())).toList();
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

    void lookInto(Object holder) {
        if (ElementLook.isLeftToOthers(holder)) {
            return;
        }
        if (this.isWatchedAsRead(holder)) {
            this.readThrough.add(holder);
            return;
        }
        this.lookIntoNow(holder);
    }

    @SuppressWarnings("ReferenceEquality")
    private boolean isWatchedAsRead(Object holder) {
        if (!ElementLook.isLooking() || NO_PRINTS || CollectionParts.isGameObject(holder)) {
            return false;
        }
        CollectionNotes notes = this.look.getNotes();
        CollectionNotes.Holder was = notes.isWhole() ? null : notes.findHolder(holder);
        return was != null && was.through() && was.print() != Fingerprints.UNKNOWN
                && TakeReach.join(was.readers(), this.reader) == was.readers() && was.print() == printFields(holder);
    }

    void lookIntoNow(Object holder) {
        this.multimaps.note(holder);
        this.readThrough.add(holder);
        Set<String> was = this.enter(holder);
        CollectionNotes notes = ElementLook.isLooking() && !CollectionParts.isGameObject(holder) ? this.look.getNotes()
                : null;
        if (notes != null) {
            notes.begin(holder, notes.findStaticsOrigin(this.readingStaticsOf), this.reader);
            notes.markLookedInto(holder);
        }
        boolean completed = false;
        this.checkReport.enter(holder);
        try {
            this.lookIntoFields(holder);
            completed = true;
        } finally {
            this.checkReport.leave();
            if (notes != null) {
                notes.end(holder, completed);
            }
            this.reader = was;
        }
    }

    private void noteHolder(Object holder) {
        if (!ElementLook.isLooking()) {
            return;
        }
        if (Fields.getMovingFields(holder.getClass(), false).isEmpty()) {
            this.look.getNotes().forgetHolder(holder);
            return;
        }
        this.look.getNotes().noteHolder(holder, new CollectionNotes.Holder(this.readingStaticsOf, this.reader,
                printFields(holder), this.look.getNotes().isInWorld(), true));
    }

    private void noteHolderInside(Object holder) {
        if (!ElementLook.isLooking() || Fields.getMovingFields(holder.getClass(), false).isEmpty()) {
            return;
        }
        this.look.getNotes().noteHolderInside(holder, new CollectionNotes.Holder(this.readingStaticsOf, this.reader,
                printFields(holder), this.look.getNotes().isInWorld(), false));
    }

    static long printFields(Object holder) {
        boolean statics = holder instanceof Class<?>;
        List<FieldSlots.Slot> fields = Fields.getMovingFields(statics ? (Class<?>) holder : holder.getClass(), statics);
        long print = fields.size();

        for (int at = 0; at < fields.size(); at++) {
            print = Fingerprints.addInOrder(print, CollectionParts.read(fields.get(at), statics ? null : holder));
        }
        return print;
    }

    static boolean canMove(Class<?> owner) {
        return !Fields.getMovingFields(owner, true).isEmpty();
    }

    private void lookIntoFields(Object holder) {
        if (ClassKinds.is(holder, Game.REGISTRY)) {
            return;
        }

        if (isOneConfigNode(holder.getClass())) {
            return;
        }

        if (Proxy.isProxyClass(holder.getClass())) {
            Object handler = Proxy.getInvocationHandler(holder);
            if (this.visit(handler)) {
                this.lookInto(handler);
            }
            return;
        }
        this.noteHolder(holder);
        for (FieldSlots.Slot field : Fields.getReferenceFields(holder.getClass(), false)) {
            Object value = CollectionParts.read(field, holder);
            if ((value instanceof Collection<?> || value instanceof Map<?, ?> || value instanceof Object[])
                    && !field.isPlainOnly() && this.visit(value)) {
                this.lazyFields.noteHolder(value, holder);
                this.collectField(field, holder, value);
            } else if (value != null && FixedMultimaps.isFixed(value) && this.visit(value)) {
                FixedMultimaps.removeFromField(this, field, holder);
            } else if (value != null && Wrappers.isLookedInto(value) && !isOneConfigNode(value.getClass())
                    && !ElementLook.isLeftToOthers(value) && this.visit(value)) {
                Set<String> was = this.enter(value);
                this.checkReport.enter(value);
                try {
                    this.noteHolderInside(value);
                    for (FieldSlots.Slot inner : Fields.getReferenceFields(value.getClass(), false)) {
                        Object innerValue = CollectionParts.read(inner, value);
                        if ((innerValue instanceof Collection<?> || innerValue instanceof Map<?, ?>
                                || innerValue instanceof Object[]) && !inner.isPlainOnly() && this.visit(innerValue)) {
                            this.collectField(inner, value, innerValue);
                        } else if (innerValue != null && FixedMultimaps.isFixed(innerValue) && this.visit(innerValue)) {
                            FixedMultimaps.removeFromField(this, inner, value);
                        }
                    }
                } finally {
                    this.checkReport.leave();
                    this.reader = was;
                }
            }
        }
    }

    private void collectField(FieldSlots.Slot field, Object holder, Object value) {
        boolean fixed = value instanceof List<?> list && sizeOf(list) <= LookRoots.LARGEST
                && CollectionParts.isFixedSize(list) && field.getType().isAssignableFrom(List.class);
        CollectionNotes notes = fixed && ElementLook.isLooking() && CollectionParts.isGameObject(holder)
                ? this.look.getNotes() : null;
        if (notes != null && !NO_PRINTS && !this.rereading && notes.isReadBy(value, this.reader)
                && notes.isUnchanged(value)) {
            return;
        }
        if (notes != null) {
            notes.begin(value, notes.findStaticsOrigin(this.readingStaticsOf), this.reader);
        }
        boolean completed = false;
        try {
            this.collect(value);
            if (fixed) {
                FixedLists.removeFromField(this, field, holder);
            }
            completed = true;
        } finally {
            if (notes != null) {
                notes.end(value, completed);
            }
        }
    }

    private int depth;

    private long walkBegan;
    private long walkSaid;
    private long steps;

    private void collect(Object value) {
        ElementLook.stopIfAsked();
        this.step();

        if (CollectionParts.holdsPrimitivesOnly(value) || CollectionParts.holdsNoTake(value)
                || CollectionParts.isUnmade(value) || (!ElementLook.isLooking() && this.owners.findOwnerAmong(value) != null)
                || Owners.isOfOffMod(value.getClass()) || this.depth >= LookRoots.NESTED_STEPS) {
            return;
        }
        this.depth++;
        this.checkReport.enter(value);
        try {
            this.collectWithin(value);
        } finally {
            this.checkReport.leave();
            this.depth--;
        }
    }

    private void step() {
        if ((++this.steps & 1023) != 0 || this.walkBegan == 0) {
            return;
        }
        long now = System.nanoTime();
        if (now - this.walkSaid > 10_000_000_000L) {
            this.walkSaid = now;
            Object in = this.collecting;
            String below = this.readingStaticsOf == null ? "the game's objects or classes"
                    : this.readingStaticsOf + "'s statics";
            LOGGER.info("[Hotwire] the walk for {} has run {} s and {} steps; it reads a {}, below {}",
                    this.mods.size() > 4 ? this.mods.size() + " mods" : this.mods,
                    (now - this.walkBegan) / 1_000_000_000L, this.steps,
                    in == null ? "nothing" : in.getClass().getName() + " of " + describeSize(in), below);
        }
    }

    private void collectWithin(Object value) {
        CollectionNotes notes = ElementLook.isLooking() ? this.look.getNotes() : null;

        if (notes != null && !NO_PRINTS && !notes.isBeingRead(value)) {
            if (!this.rereading && notes.isReadBy(value, this.reader) && notes.isUnchanged(value)) {
                return;
            }
        }
        this.readChanging(value, this.collectOnceRead);
    }

    private final List<String> recorded = new ArrayList<>();

    private final Consumer<Object> collectOnceRead = this::collectOnce;

    private void readChanging(Object value, Consumer<Object> read) {
        CollectionParts.readChanging(value, read, this.look, this.mods);
    }

    @SuppressWarnings("unchecked")
    private void collectOnce(Object value) {
        boolean outer = this.inSmall;
        CollectionNotes notes = ElementLook.isLooking() ? this.look.getNotes() : null;
        if (notes != null) {
            notes.begin(value, notes.findStaticsOrigin(this.readingStaticsOf), this.reader);
        }
        Object collectingBefore = this.collecting;
        Set<String> readersBefore = this.collectingReaders;
        this.collecting = value;
        this.collectingReaders = notes == null ? null : notes.findReaders(value);
        boolean completed = false;
        try {
            this.inSmall = switch (value) {
                case Collection<?> all -> sizeOf(all) <= WRAPPERS_IN;
                case Map<?, ?> map -> sizeOf(map) <= WRAPPERS_IN;
                default -> false;
            };
            switch (value) {
                case List<?> list when sizeOf(list) <= LookRoots.LARGEST -> {
                    List<Object> items = (List<Object>) list;
                    boolean fixed = CollectionParts.isFixedSize(items);
                    for (int index = items.size() - 1; index >= 0; index--) {
                        this.step();
                        Object item = items.get(index);
                        String kept = item == null ? null : this.findOwnPlainOwner(item);
                        if (item != null && kept != null && !this.isRecordOfAnother(item, kept)) {
                            this.trace(item, "is left as its class's own", null);
                            this.report.countOwnLeft();
                            continue;
                        }
                        String mod = item == null ? null : this.owners.findOwnerOf(item, this.inSmall);
                        this.trace(item, "is owned by", mod);
                        if (mod != null && this.isOwnPlain(mod, item) && !this.isRecordOfAnother(item, mod)) {
                            this.report.countOwnLeft();
                        } else if (mod != null && fixed) {
                            this.cannotChange.merge(value.getClass().getName(), 1, Integer::sum);
                            break;
                        } else if (mod != null) {
                            this.keptFor = kept;
                            this.takeOrNoteItem(mod, items, item, true);
                        } else if (this.isNestedRead(item)) {
                            this.collect(Objects.requireNonNull(item));
                        } else if (item != null) {
                            this.followLambda(item);
                            if (!(item instanceof Collection<?>) && !(item instanceof Map<?, ?>)
                                    && !Wrappers.isOfAnotherMod(item.getClass())) {
                                this.noteWrappedInside(item, LookRoots.WRAPPED_STEPS);
                            }
                        }
                    }
                }
                case Collection<?> collection when sizeOf(collection) <= LookRoots.LARGEST -> {
                    Collection<Object> items = (Collection<Object>) collection;
                    for (Object item : Wrappers.readItems(items)) {
                        this.step();
                        String kept = item == null ? null : this.findOwnPlainOwner(item);
                        if (item != null && kept != null && !this.isRecordOfAnother(item, kept)) {
                            this.trace(item, "is left as its class's own", null);
                            this.report.countOwnLeft();
                            continue;
                        }
                        String mod = item == null ? null : this.owners.findOwnerOf(item, this.inSmall);
                        this.trace(item, "is owned by", mod);
                        if (mod != null && this.isOwnPlain(mod, item) && !this.isRecordOfAnother(item, mod)) {
                            this.report.countOwnLeft();
                        } else if (mod != null) {
                            this.keptFor = kept;
                            this.takeOrNoteItem(mod, items, item, false);
                        } else if (this.isNestedRead(item)) {
                            this.collect(Objects.requireNonNull(item));
                        }
                    }
                }
                case Object[] array when array.length <= LookRoots.LARGEST -> {
                    Class<?> slot = array.getClass().getComponentType();
                    for (int index = 0; index < array.length; index++) {
                        Object item = array[index];
                        String whole = item == null ? null : this.owners.findWholeOwnerOfSlot(item);

                        if (whole != null && !StandIns.fits(slot)) {
                            whole = null;
                        }
                        String parts = item == null || whole != null ? null : this.owners.findPartsOwnerOfSlot(item);
                        if (TRACE != null) {
                            this.trace(item, "in a slot is wholly of " + whole + ", by parts of", parts);
                        }
                        Object standIn = whole != null ? StandIns.of(slot)
                                : parts != null ? CollectionParts.withStandIns(parts, Objects.requireNonNull(item))
                                : null;
                        boolean ownWhole = whole != null;
                        if (item != null && standIn != null) {
                            String found = whole != null ? whole : Objects.requireNonNull(parts);
                            int at = index;
                            this.takeOrNote(found, this.candidates.find(item, true),

                                    ElementTakes.askWeak(item, one -> this.owners.findOwnerOfSlot(one)),

                                    ElementTakes.makeWeak(array, item, (now, one, owner) -> {
                                        Object game = ownWhole
                                                ? Games.getNow().getTables().findGameDefault(now, at) : null;
                                        Object in = game != null ? game : ownWhole ? StandIns.of(slot)
                                                : CollectionParts.withStandIns(Objects.requireNonNull(parts), one);
                                        if (in != null) {
                                            ElementTakes.replaceInArray(now, at, one, in, this.getRemovalsOf(owner));
                                        }
                                    }), item,
                                    TakeReach.findCalledThrough(item));
                        }
                    }
                }
                case Map<?, ?> map when sizeOf(map) <= LookRoots.LARGEST -> {
                    Map<Object, Object> entries = (Map<Object, Object>) map;
                    Map<String, List<String>> filed = null;
                    boolean colors = Games.getNow().getTables().isDrawnIntoChunks(entries);
                    for (Map.Entry<Object, Object> entry : Wrappers.copyEntries(entries)) {
                        this.step();
                        Object key = entry.getKey();
                        Object element = entry.getValue();
                        String kept = element != null && (key == null || ValueOwners.isPlain(key))
                                ? this.findOwnPlainOwner(element) : null;
                        if (element != null && kept != null && !this.isRecordOfAnother(element, kept)) {
                            filed = this.fileUnderOthers(key, element, filed);
                            this.report.countOwnLeft();
                            continue;
                        }
                        String mod = this.owners.findOwnerOfEntry(key, element, this.inSmall);
                        this.trace(element, "as a value is owned by", mod);

                        if (mod != null && element != null && this.isOwnPlain(mod, element)
                                && (key == null || ValueOwners.isPlain(key) || this.isOwnPlain(mod, key))
                                && !this.isRecordOfAnother(element, mod)) {
                            filed = this.fileUnderOthers(key, element, filed);
                            this.report.countOwnLeft();
                            continue;
                        }

                        String placed = mod == null && colors && key != null && element != null
                                ? this.owners.findOwnerAmong(element) : null;
                        if (placed != null) {
                            Object was = element;
                            this.keptFor = kept;
                            this.takeOrNote(placed, this.candidates.findForEntry(key, element, this.inSmall,
                                    this.owners.getNames()), ElementTakes.askWeakEntry(key, was, (oneKey, one) ->
                                            one == null ? null : this.owners.findOwnerAmong(one)),
                                    ElementTakes.makeWeakEntry(entries, key, was, (now, oneKey, one, owner) ->
                                            ElementTakes.takeFromMap(now, oneKey, one, this.getRemovalsOf(owner))),
                                    was);
                            continue;
                        }
                        Object wrapped = mod == null || element == null ? null
                                : ElementTakes.findWrappedValue(element, mod);

                        if (mod != null && wrapped != null && key != null && !this.owners.isOut(key)) {
                            Object was = element;

                            WeakReference<Object> wrappedRef = new WeakReference<>(wrapped);
                            this.keptFor = kept;
                            this.takeOrNote(mod, this.candidates.findForEntry(key, element, this.inSmall,
                                    this.owners.getNames()), ElementTakes.askWeakEntry(key, was, (oneKey, one) ->
                                            this.owners.findOwnerOfEntry(oneKey, one, this.inSmall)),
                                    ElementTakes.makeWeakEntry(entries, key, was, (now, oneKey, one, owner) -> {
                                        Object in = wrappedRef.get();
                                        if (in != null) {
                                            ElementTakes.replaceInMap(now, oneKey, one, in, this.getRemovalsOf(owner));
                                        }
                                    }), was);
                            continue;
                        }
                        if (mod != null) {
                            this.keptFor = kept;
                            this.takeOrNoteEntry(mod, entries, key, element);

                            if (ElementLook.isLooking() && element != null && this.visit(element)) {
                                if (element instanceof Map<?, ?> || element instanceof Collection<?>) {
                                    this.collect(element);
                                } else if (Wrappers.isOfAnotherMod(element.getClass())) {
                                    this.lookInto(element);
                                }
                            }
                        } else if (element instanceof Object[] && this.visit(element)) {
                            this.collect(element);
                        } else if (element != null && !(element instanceof Collection<?>)
                                && !(element instanceof Map<?, ?>) && !Wrappers.isOfAnotherMod(element.getClass())) {
                            this.noteWrappedInside(element, LookRoots.WRAPPED_STEPS);
                        } else if (element instanceof Collection<?> nested) {
                            this.collect(nested);
                            if (nested instanceof List<?> list && sizeOf(list) <= LookRoots.LARGEST
                                    && CollectionParts.isFixedSize(list)) {
                                FixedLists.removeFromValue(this, entries, key);
                            }
                        } else if (element instanceof Map<?, ?> && this.visit(element)) {
                            this.collect(element);
                        } else if (element != null && this.visit(element)
                                && Wrappers.isOfAnotherMod(element.getClass())) {
                            this.lookInto(element);
                        }
                    }
                    if (filed != null) {
                        this.noteFiledUnder(entries, filed);
                    }
                }
                default -> { }
            }
            completed = true;
        } catch (UnsupportedOperationException | IllegalStateException e) {
            this.cannotChange.merge(value.getClass().getName(), 1, Integer::sum);
            completed = true;
        } finally {
            this.inSmall = outer;
            this.collecting = collectingBefore;
            this.collectingReaders = readersBefore;
            if (notes != null) {
                notes.end(value, completed);
            }
        }
    }

    private boolean isNestedRead(@Nullable Object item) {
        if ((item instanceof Collection<?> || item instanceof Object[] || item instanceof Map<?, ?>)
                && this.visit(item)) {
            this.report.countNestedRead();
            return true;
        }
        return false;
    }

    void noteWrappedInside(Object holder, int steps) {
        if (holdsNoWrapper(holder.getClass())) {
            this.report.countWrapperLook(false);
            return;
        }
        this.report.countWrapperLook(true);
        CollectionNotes notes = ElementLook.isLooking() ? this.look.getNotes() : null;
        Set<String> was = this.enter(holder);
        if (notes != null) {
            notes.begin(holder, notes.findStaticsOrigin(this.readingStaticsOf), this.getReader());
            notes.markWrapped(holder, steps);
        }
        try {
            this.noteWrappedFields(holder, steps);
        } finally {
            if (notes != null) {
                notes.end(holder, true);
            }
            this.leave(was);
        }
    }

    static boolean holdsNoWrapper(Class<?> type) {
        List<FieldSlots.Slot> fields = Fields.getReferenceFields(type, false);
        for (int at = 0; at < fields.size(); at++) {
            Class<?> held = fields.get(at).getType();
            if (!held.isArray() && !Collection.class.isAssignableFrom(held) && !Map.class.isAssignableFrom(held)
                    && !Number.class.isAssignableFrom(held) && !Enum.class.isAssignableFrom(held)
                    && held != String.class && held != Boolean.class && held != Character.class) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("ReferenceEquality")
    void noteWrappedFields(Object holder, int steps) {
        List<FieldSlots.Slot> fields = Fields.getReferenceFields(holder.getClass(), false);
        for (int at = 0; at < fields.size(); at++) {
            FieldSlots.Slot field = fields.get(at);
            Object value;
            try {
                value = field.get(holder);
            } catch (ReflectiveOperationException | RuntimeException e) {
                continue;
            }

            if (value == null || ValueOwners.isPlain(value) || value instanceof Collection<?>
                    || value instanceof Map<?, ?> || value.getClass().isArray()) {
                continue;
            }
            String mod = Owners.findModOrShipper(value.getClass());
            if (mod == null && steps > 1 && !Wrappers.isOfAnotherMod(value.getClass()) && this.visit(value)) {
                Set<Object> holders = this.wrapping;
                if (holders == null || !holders.contains(value)) {
                    this.noteWrappedInside(value, steps - 1);
                }
                continue;
            }
            if (mod == null || !this.owners.isAmong(mod)) {
                continue;
            }
            Object inner = ElementTakes.findWrappedValue(value, mod);
            if (inner == null || !field.getType().isInstance(inner)) {
                continue;
            }
            String owner = mod;

            if (this.saidWrapped.add(holder.getClass().getName() + "." + field.getName() + " " + mod)) {
                LOGGER.debug("[Hotwire] {}.{} holds {}'s {} around {}; the field takes the wrapped one at the off",
                        holder.getClass().getName(), field.getName(), mod, value.getClass().getName(),
                        inner.getClass());
            }

            WeakReference<Object> weak = new WeakReference<>(holder);
            WeakReference<Object> mods = new WeakReference<>(value);
            WeakReference<Object> wrapped = new WeakReference<>(inner);
            this.takeOrNote(owner, this.candidates.withOwner(Set.of(), owner), () -> {
                try {
                    Object now = weak.get();
                    Object was = mods.get();
                    return now != null && was != null && field.get(now) == was ? owner : null;
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return null;
                }
            }, ElementTakes.makeWeak(holder, (now, taker) -> {
                Object was = mods.get();
                Object in = wrapped.get();
                if (was == null || in == null) {
                    return;
                }
                try {
                    this.writer.write(field, now, in);
                    this.getRemovalsOf(taker).add(new Removal.InField(now, field, was, in, this.writer));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    LOGGER.info("[Hotwire] {}.{} keeps {}'s object: {}", now.getClass().getName(),
                            field.getName(), taker, e.toString());
                }
            }), value);
        }
    }

    void followLambda(Object item) {
        Class<?> type = item.getClass();
        if (!type.isHidden() || !type.getName().contains("$$Lambda")) {
            return;
        }
        for (FieldSlots.Slot field : Fields.getReferenceFields(type, false)) {
            Object captured = CollectionParts.read(field, item);
            if (captured != null && GameNames.isMinecraft(captured.getClass().getName())
                    && this.visit(captured)) {
                this.lookInto(captured);
            }
        }
    }

    private static final int UNREADABLE = Integer.MAX_VALUE;

    static int sizeOf(Object many) {
        try {
            return many instanceof Map<?, ?> map ? map.size() : ((Collection<?>) many).size();
        } catch (RuntimeException e) {
            return UNREADABLE;
        }
    }
}
