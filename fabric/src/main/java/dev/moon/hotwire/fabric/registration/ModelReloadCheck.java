package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.classfile.PlainTypes;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.registration.CollectionParts;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.GuavaCaches;
import dev.moon.hotwire.registration.ModelWrappers;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.registration.Wrappers;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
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

    private static final int TRIES = 3;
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
        return new Walk(mods, DEPTH).run(Minecraft.getInstance().getModelManager());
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
        return new Walk(mods, FONT_DEPTH).run(fonts);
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

        private final boolean leads;
        private final boolean leadsAtLast;
        private final List<Step> steps;

        Row(Object one, Set<String> mods) {
            Class<?> type = one.getClass();
            String owner = Owners.findModOf(type);
            this.wanted = owner != null && mods.contains(owner) ? owner : null;
            boolean container = one instanceof Map<?, ?> || one instanceof Collection<?> || one instanceof Object[];
            boolean plain = this.wanted != null || container || type.getName().startsWith("java.");
            this.steps = plain ? List.of() : findSteps(type);

            boolean read = container && (owner == null || one instanceof Object[]);
            this.leads = (read || !this.steps.isEmpty()) && !isShared(one);
            this.leadsAtLast = this.leads && (read || this.steps.stream().anyMatch(Step::wrapped));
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
        private final IdentityHashMap<Class<?>, Row> rows = new IdentityHashMap<>();

        private final IdentityHashMap<Object, Object> from = new IdentityHashMap<>();
        private int depth;

        private List<Object> near = new ArrayList<>();
        private List<Object> far = new ArrayList<>();

        private int left;

        private final Predicate<Object> gone = ContentRemovals.isAnyGone() ? ContentRemovals::isGone : key -> false;

        Walk(Collection<String> mods, int most) {
            this.mods = Set.copyOf(mods);
            this.most = most;
        }

        Set<String> run(Object manager) {
            this.passGameParts();
            this.from.remove(manager);
            this.meet(manager, manager, 0);
            for (; !this.near.isEmpty(); this.depth++) {
                for (int at = 0; at < this.near.size() && this.found.size() < this.mods.size(); at += 2) {
                    if (!this.from.containsKey(this.near.get(at))) {
                        this.from.put(this.near.get(at), this.near.get(at + 1));
                        this.enter(this.near.get(at));
                    }
                }
                this.near = this.far;
                this.far = new ArrayList<>();
            }
            return this.found;
        }

        private void passGameParts() {
            for (FieldSlots.Slot field : Fields.getDeclared(Minecraft.class)) {
                int access = field.getModifiers();
                if (Modifier.isFinal(access) && !Modifier.isStatic(access) && !field.getType().isPrimitive()) {
                    Object part = CollectionParts.read(field, Minecraft.getInstance());
                    this.from.putIfAbsent(part, part);
                }
            }
        }

        private void meet(@Nullable Object value, Object holder, int at) {
            if (value == null) {
                return;
            }
            Row row = this.rows.get(value.getClass());
            if (row == null) {
                row = new Row(value, this.mods);
                this.rows.put(value.getClass(), row);
            }
            if (row.wanted != null) {
                if (this.found.add(row.wanted)) {
                    LOGGER.info("[Hotwire] the game's models hold {}'s {} at {}", row.wanted,
                            value.getClass().getName(), this.describe(holder));
                }
                return;
            }

            boolean leads = at == 0 || (at < this.most && row.leads) || (at == this.most && row.leadsAtLast);
            if (leads && !this.from.containsKey(value)) {
                List<Object> step = at == this.depth ? this.near : this.far;
                step.add(value);
                step.add(holder);
            }
        }

        private void enter(Object value) {
            for (Step step : Objects.requireNonNull(this.rows.get(value.getClass())).steps) {
                if (step.wrapped() || this.depth < this.most) {
                    this.meet(CollectionParts.read(step.field(), value), value,
                            step.wrapped() ? this.depth : this.depth + 1);
                }
            }
            for (int tries = 1; !this.enterContainer(value); tries++) {
                if (tries == TRIES) {
                    this.found.addAll(this.mods);
                    return;
                }
            }
        }

        private boolean enterContainer(Object value) {
            this.left = value instanceof Object[] ? ARRAY_LOOKED_AT : LOOKED_AT;
            try {
                if (value instanceof Object[] array) {
                    for (int at = 0; at < array.length && this.left > 0; at++) {
                        this.meetElement(array[at], value);
                    }
                } else if (value instanceof Map<?, ?> map) {
                    this.enterMap(map);
                } else if (value instanceof Collection<?> items) {
                    Wrappers.readItems(items).forEach(item -> this.meetElement(item, value));
                }
            } catch (ConcurrentModificationException changing) {
                return false;
            } catch (RuntimeException | LinkageError refused) {
            }
            return true;
        }

        private void enterMap(Map<?, ?> map) {
            if (GuavaCaches.isCache(map)) {
                Wrappers.readValues(map).forEach(one -> this.meetElement(one, map));
                return;
            }
            map.forEach((key, one) -> {
                if (!this.gone.test(key)) {
                    this.meetElement(one, map);
                }
            });
        }

        private void meetElement(@Nullable Object one, Object holder) {
            if (one != null && this.left-- > 0) {
                this.meet(one, holder, this.depth + 1);
            }
        }

        @SuppressWarnings("ReferenceEquality")
        private String describe(Object holder) {
            StringBuilder way = new StringBuilder(holder.getClass().getSimpleName());
            for (Object at = holder; this.from.get(at) != at && this.from.get(at) != null; at = this.from.get(at)) {
                way.insert(0, this.from.get(at).getClass().getSimpleName() + " > ");
            }
            return way.toString();
        }
    }

    private static boolean isWrapped(FieldSlots.Slot field, Class<?> holder) {
        Class<?> type = field.getType();
        return type != Object.class && !type.getName().startsWith("java.") && type.isAssignableFrom(holder);
    }

    private static boolean isShared(Object value) {
        return value instanceof PreparableReloadListener || value instanceof ResourceManager
                || value instanceof TextureAtlas || value instanceof Minecraft;
    }
}
