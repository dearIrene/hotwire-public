package dev.moon.hotwire.add;

import com.google.common.collect.LinkedListMultimap;
import com.google.common.collect.Multimap;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import net.fabricmc.loader.api.ModContainer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class MenuMods {
    private static final Logger LOGGER = LoggerFactory.getLogger(MenuMods.class);

    record Types(Class<?> menu, Class<?> mod, Class<?> entry, @Nullable Class<?> standIn) {
    }

    private final Types types;
    private final Function<String, List<String>> copiesOf;
    private final Method getParent;
    private final Map<String, Object> listed;
    private final Map<String, Object> made = new LinkedHashMap<>();
    private final Map<String, Object> standIns = new LinkedHashMap<>();

    private MenuMods(Types types, Function<String, List<String>> copiesOf) throws ReflectiveOperationException {
        this.types = types;
        this.copiesOf = copiesOf;
        this.getParent = types.mod().getMethod("getParent");
        this.listed = readMap(types.menu(), "MODS");
    }

    static List<String> file(Types types, Collection<ModContainer> running, Predicate<String> joins,
            Function<String, List<String>> copiesOf) throws ReflectiveOperationException {
        return new MenuMods(types, copiesOf).file(running, joins);
    }

    @SuppressWarnings("unchecked")
    private List<String> file(Collection<ModContainer> running, Predicate<String> joins)
            throws ReflectiveOperationException {
        List<String> joined = new ArrayList<>();
        for (ModContainer mod : running) {
            String id = mod.getMetadata().getId();
            Object had = this.listed.get(id);
            if (this.types.entry().isInstance(had)) {
                this.made.put(id, had);
            } else if (joins.test(id)) {
                try {
                    this.made.put(id, this.types.entry().getConstructor(ModContainer.class, Set.class)
                            .newInstance(mod, Set.of()));
                    joined.add(id);
                } catch (InvocationTargetException e) {
                    LOGGER.info("[Hotwire] {} could not be listed in Mod Menu; it shows there after a restart", id, e);
                }
            }
        }
        this.listed.forEach((id, had) -> {
            if (!this.types.entry().isInstance(had) && !this.isStandIn(had)) {
                this.made.putIfAbsent(id, had);
            }
        });
        Map<String, Object> roots = new LinkedHashMap<>();
        Multimap<Object, Object> children = LinkedListMultimap.create();
        for (Map.Entry<String, Object> one : this.made.entrySet()) {
            Object parent = this.findTop(one.getValue());
            if (parent == null) {
                roots.put(one.getKey(), one.getValue());
            } else {
                children.put(parent, one.getValue());
            }
        }
        this.made.putAll(this.standIns);
        put(readMap(this.types.menu(), "ROOT_MODS"), roots);
        Multimap<Object, Object> parents = (Multimap<Object, Object>) read(this.types.menu(), "PARENT_MAP");
        parents.clear();
        parents.putAll(children);
        put(this.listed, this.made);
        this.types.menu().getMethod("clearModCountCache").invoke(null);
        return joined;
    }

    private static void put(Map<String, Object> list, Map<String, Object> made) {
        list.keySet().retainAll(made.keySet());
        list.putAll(made);
    }

    private @Nullable Object findTop(Object mod) throws ReflectiveOperationException {
        Object parent = null;
        Set<Object> seen = new HashSet<>();
        for (Object id = this.getParent.invoke(mod); id != null; id = this.getParent.invoke(parent)) {
            parent = seen.add(id) ? this.findParent(String.valueOf(id), mod) : null;
            if (parent == null) {
                return null;
            }
        }
        return parent;
    }

    private @Nullable Object findParent(String declared, Object child) throws ReflectiveOperationException {
        for (String copy : this.copiesOf.apply(declared)) {
            if (this.made.containsKey(copy)) {
                return this.made.get(copy);
            }
        }
        Object found = this.made.getOrDefault(declared, this.standIns.get(declared));
        if (found == null && this.types.standIn() != null && this.types.entry().isInstance(child)) {
            Object had = this.listed.get(declared);
            found = had != null && this.isStandIn(had) && this.isMadeOfOne(had) ? had : this.types.standIn()
                    .getConstructor(this.types.entry(), String.class).newInstance(child, declared);
            this.standIns.put(declared, found);
        }
        return found;
    }

    private boolean isStandIn(@Nullable Object listed) {
        return this.types.standIn() != null && this.types.standIn().isInstance(listed);
    }

    private boolean isMadeOfOne(Object standIn) throws ReflectiveOperationException {
        for (Field field : standIn.getClass().getDeclaredFields()) {
            if (this.types.entry().isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                return this.made.containsValue(field.get(standIn));
            }
        }
        return false;
    }

    private static Object read(Class<?> menu, String field) throws ReflectiveOperationException {
        Field found = menu.getDeclaredField(field);
        found.setAccessible(true);
        return found.get(null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readMap(Class<?> menu, String field) throws ReflectiveOperationException {
        return (Map<String, Object>) read(menu, field);
    }
}
