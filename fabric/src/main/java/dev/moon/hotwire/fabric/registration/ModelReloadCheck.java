package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.classfile.PlainTypes;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.registration.CollectionParts;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.ModelWrappers;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.registration.Wrappers;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModelReloadCheck {
    private static final int DEPTH = 3;

    private static final int FONT_DEPTH = 10;

    private static final int LOOKED_AT = 50_000;

    private static final int ARRAY_LOOKED_AT = 64;

    private static volatile int modelsSeen = 32;
    private static volatile int fontsSeen = 32;
    private static final Logger LOGGER = LoggerFactory.getLogger(ModelReloadCheck.class);

    private final Set<String> modelOwners = ConcurrentHashMap.newKeySet();
    private final Set<String> fontOwners = ConcurrentHashMap.newKeySet();

    private final Set<String> modelsAtPause = ConcurrentHashMap.newKeySet();
    private final Set<String> fontsAtPause = ConcurrentHashMap.newKeySet();

    private record EarlyOwners(Set<String> mods, List<Integer> made, Set<String> owners,
            List<ModelWrappers.Swap> swaps) {
        boolean standsFor(Collection<String> asked) {
            return this.mods.equals(Set.copyOf(asked)) && this.made.equals(findMade());
        }
    }

    private static volatile @Nullable EarlyOwners modelsAhead;

    public static void unwrapModels(Collection<String> mods) {
        EarlyOwners ahead = modelsAhead;
        if (ahead != null && ahead.standsFor(mods)) {
            ModelWrappers.apply(ahead.swaps(), mods);
        } else {
            ModelWrappers.unwrap(Minecraft.getInstance().getModelManager(), mods);
        }
    }

    public static void readAheadUnlessStanding(Collection<String> mods) {
        EarlyOwners ahead = modelsAhead;
        if (ahead == null || !ahead.standsFor(mods)) {
            readAhead(mods);
        }
    }

    public static void readAhead(Collection<String> mods) {
        List<Integer> made = findMade();
        Set<String> owners = Set.copyOf(findModelOwners(mods));
        List<ModelWrappers.Swap> swaps = owners.isEmpty() ? List.of()
                : ModelWrappers.find(Minecraft.getInstance().getModelManager(), mods);
        modelsAhead = new EarlyOwners(Set.copyOf(mods), made, owners, swaps);
    }

    public static void forgetAhead() {
        EarlyOwners ahead = modelsAhead;
        if (ahead != null && !ahead.made().equals(findMade())) {
            modelsAhead = null;
        }
    }

    private static List<Integer> findMade() {
        Object manager = Minecraft.getInstance().getModelManager();
        List<Integer> made = new ArrayList<>();
        for (Class<?> at = manager.getClass(); at != null && at != Object.class; at = at.getSuperclass()) {
            for (FieldSlots.Slot field : Fields.getDeclared(at)) {
                int access = field.getModifiers();
                if (!Modifier.isStatic(access) && !Modifier.isFinal(access) && !field.getType().isPrimitive()) {
                    made.add(System.identityHashCode(CollectionParts.read(field, manager)));
                }
            }
        }
        return made;
    }

    public boolean hasModelsOf(Collection<String> mods) {
        EarlyOwners ahead = modelsAhead;
        modelsAhead = null;
        Set<String> found = ahead != null && ahead.standsFor(mods) ? ahead.owners() : findModelOwners(mods);
        this.noteModels(found);
        return !found.isEmpty();
    }

    public static Set<String> findModelOwners(Collection<String> mods) {
        Object manager = Minecraft.getInstance().getModelManager();
        Walk walk = new Walk(mods, DEPTH, modelsSeen);
        walk.seen.add(manager);

        for (Class<?> at = manager.getClass(); at != null && at != Object.class; at = at.getSuperclass()) {
            for (FieldSlots.Slot field : Fields.getDeclared(at)) {
                int access = field.getModifiers();
                if (!Modifier.isStatic(access) && !field.getType().isPrimitive()) {
                    walk.path.add(field);
                    walk.look(CollectionParts.read(field, manager), 1);
                    walk.path.removeLast();
                }
            }
        }
        modelsSeen = walk.seen.size();
        return walk.found;
    }

    public void noteModels(Collection<String> mods) {
        this.modelOwners.addAll(mods);
    }

    public boolean hasFontsOf(Object fonts, Collection<String> mods) {
        Set<String> found = findFontOwners(fonts, mods);
        this.noteFonts(found);
        return !found.isEmpty();
    }

    public static Set<String> findFontOwners(Object fonts, Collection<String> mods) {
        Walk walk = new Walk(mods, FONT_DEPTH, fontsSeen);
        walk.look(fonts, 0);
        fontsSeen = walk.seen.size();
        return walk.found;
    }

    public void noteFonts(Collection<String> mods) {
        this.fontOwners.addAll(mods);
    }

    public void noteAtPause(Collection<String> hidden, @Nullable Object fonts) {
        this.modelsAtPause.addAll(findModelOwners(hidden));
        if (fonts != null) {
            this.fontsAtPause.addAll(findFontOwners(fonts, hidden));
        }
    }

    public void rememberAtPause(Collection<String> mods) {
        this.noteModels(mods.stream().filter(this.modelsAtPause::contains).toList());
        this.noteFonts(mods.stream().filter(this.fontsAtPause::contains).toList());
    }

    public void forgetPause() {
        this.modelsAtPause.clear();
        this.fontsAtPause.clear();
    }

    public boolean hasFontsAtOn(Collection<String> mods) {
        boolean any = false;
        for (String mod : mods) {
            any |= this.fontOwners.remove(mod);
        }
        return any;
    }

    public boolean bakeAtOn(Collection<String> mods) {
        boolean any = false;
        for (String mod : mods) {
            any |= this.modelOwners.remove(mod);
        }
        return any;
    }

    private static final class Row {
        private final @Nullable String wanted;
        private final boolean ofMod;
        private final boolean ofJava;
        private final boolean shared;

        private final boolean container;
        private final List<Step> steps;

        Row(Object one, Set<String> mods) {
            Class<?> type = one.getClass();
            String owner = Owners.findModOf(type);
            this.wanted = owner != null && mods.contains(owner) ? owner : null;
            this.ofMod = owner != null;
            this.ofJava = type.getName().startsWith("java.");
            this.shared = isShared(one);
            this.container = one instanceof Map<?, ?> || one instanceof Collection<?> || one instanceof Object[];
            this.steps = this.wanted != null || this.ofJava || this.container ? List.of() : findSteps(type);
        }

        private static List<Step> findSteps(Class<?> type) {
            List<Step> steps = new ArrayList<>();
            for (Class<?> at = type; at != null && at != Object.class; at = at.getSuperclass()) {
                for (FieldSlots.Slot field : Fields.getDeclared(at)) {
                    if (!field.isStatic() && !field.getType().isPrimitive()
                            && !PlainTypes.isPlainValue(field.getType())) {
                        steps.add(new Step(field, isWrapped(field, type)));
                    }
                }
            }
            return steps;
        }
    }

    private record Step(FieldSlots.Slot field, boolean wrapped) {
    }

    private static final class Walk {
        private final Set<String> mods;
        private final int most;
        private final Set<String> found = new HashSet<>();
        private final Set<Object> seen;
        private final IdentityHashMap<Class<?>, Row> rows = new IdentityHashMap<>();

        private final List<Object> path = new ArrayList<>();

        private final Predicate<Object> gone = ContentRemovals.isAnyGone() ? ContentRemovals::isGone : key -> false;

        Walk(Collection<String> mods, int most, int expected) {
            this.mods = Set.copyOf(mods);
            this.most = most;
            this.seen = Collections.newSetFromMap(new IdentityHashMap<>(expected));
        }

        private Row rowOf(Object one) {
            Row row = this.rows.get(one.getClass());
            if (row == null) {
                row = new Row(one, this.mods);
                this.rows.put(one.getClass(), row);
            }
            return row;
        }

        private void look(@Nullable Object value, int depth) {
            if (value != null) {
                this.look(value, this.rowOf(value), depth);
            }
        }

        private void look(Object value, Row row, int depth) {
            if ((row.ofJava && !row.container) || !this.seen.add(value) || this.found.size() == this.mods.size()) {
                return;
            }
            if (row.wanted != null) {
                if (this.found.add(row.wanted)) {
                    LOGGER.info("[Hotwire] the game's models hold {}'s {} at {}", row.wanted,
                            value.getClass().getName(), describe(this.path));
                }
                return;
            }
            if (depth > 0 && row.shared) {
                return;
            }
            if (row.container) {
                if (!row.ofMod || value instanceof Map<?, ?> || value instanceof Object[]) {
                    this.path.add(value.getClass());
                    this.lookThrough(value, depth);
                    this.path.removeLast();
                }
                return;
            }
            for (Step step : row.steps) {
                int next = step.wrapped() ? depth : depth + 1;
                if (next <= this.most) {
                    this.path.add(step.field());
                    this.look(CollectionParts.read(step.field(), value), next);
                    this.path.removeLast();
                }
            }
        }

        private void lookThrough(Object value, int depth) {
            Iterable<?> items = value instanceof Map<?, ?> map ? Wrappers.readValuesBut(map, this.gone)
                    : value instanceof Object[] array ? Arrays.asList(array)
                    : Wrappers.readItems((Collection<?>) value);
            int limit = value instanceof Object[] ? ARRAY_LOOKED_AT : LOOKED_AT;
            int at = 0;
            try {
                for (Object item : items) {
                    if (item == null) {
                        continue;
                    }
                    if (at++ >= limit) {
                        break;
                    }
                    Row row = this.rowOf(item);
                    if (row.wanted != null) {
                        if (this.found.add(row.wanted)) {
                            LOGGER.info("[Hotwire] the game's models hold {}'s {} at {}[{}]", row.wanted,
                                    item.getClass().getName(), describe(this.path), at - 1);
                        }
                    } else if (depth < this.most && !row.ofJava) {
                        this.look(item, row, depth + 1);
                    }
                }
            } catch (ConcurrentModificationException changing) {
                this.found.addAll(this.mods);
            } catch (RuntimeException refused) {
            }
        }
    }

    private static String describe(List<Object> path) {
        return path.stream().map(step -> step instanceof FieldSlots.Slot field
                ? field.getDeclaringClass().getSimpleName() + "." + field.getName()
                : ((Class<?>) step).getSimpleName()).collect(Collectors.joining(" > "));
    }

    private static boolean isWrapped(FieldSlots.Slot field, Class<?> holder) {
        Class<?> type = field.getType();
        return type != Object.class && !type.getName().startsWith("java.") && type.isAssignableFrom(holder);
    }

    private static boolean isShared(Object value) {
        return value instanceof PreparableReloadListener || value instanceof ResourceManager
                || value instanceof Minecraft;
    }
}
