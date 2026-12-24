package dev.moon.hotwire.fabric.add;

import dev.moon.hotwire.fabric.mixin.core.core.HolderReferenceInvoker;
import dev.moon.hotwire.fabric.mixin.core.core.MappedRegistryAccessor;
import dev.moon.hotwire.fabric.registration.InternedKeys;
import dev.moon.hotwire.fabric.version.RegistryBands;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.notices.Notices;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OpenRegistries implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(OpenRegistries.class);

    private static final String REMAP_COPY = "fabric_prevEntries";
    private static boolean copyMissed;

    private static int depth;

    private final List<MappedRegistry<?>> opened = new ArrayList<>();
    private final IdentityHashMap<MappedRegistry<?>, Integer> sizes = new IdentityHashMap<>();
    private List<String> grew = List.of();
    private boolean closed;

    private OpenRegistries() {
    }

    private static String nameOf(Registry<?> registry) {
        return InternedKeys.findIdOf(registry.key()).toString();
    }

    @SuppressWarnings("unchecked")
    private static List<Registry<? extends Registry<?>>> findRoots() {
        List<Registry<? extends Registry<?>>> roots = new ArrayList<>();
        roots.add(BuiltInRegistries.REGISTRY);
        if (findClientRoot() instanceof Registry<?> registry) {
            roots.add((Registry<? extends Registry<?>>) registry);
        }
        return roots;
    }

    private static @Nullable Object findClientRoot() {
        try {
            return Class.forName("net.minecraft.client.core.registries.BuiltInClientRegistries", false,
                    OpenRegistries.class.getClassLoader()).getField("REGISTRY").get(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    public static synchronized boolean isOpen() {
        return depth > 0;
    }

    public static OpenRegistries open() {
        OpenRegistries open = new OpenRegistries();
        synchronized (OpenRegistries.class) {
            depth++;
        }

        List<Registry<?>> all = new ArrayList<>();
        for (Registry<? extends Registry<?>> root : findRoots()) {
            all.add(root);
            root.forEach(all::add);
        }
        for (Registry<?> registry : all) {
            if (registry instanceof MappedRegistry<?> mapped && ((MappedRegistryAccessor) mapped).hotwire$isFrozen()) {
                MappedRegistryAccessor access = (MappedRegistryAccessor) mapped;

                ((HeldRegistry) mapped).hotwire$setHeld(true);
                access.hotwire$setFrozen(false);
                open.sizes.put(mapped, mapped.size());
                if (isIntrusive(mapped) && access.hotwire$getUnregisteredIntrusiveHolders() == null) {
                    access.hotwire$setUnregisteredIntrusiveHolders(new IdentityHashMap<>());
                }
                open.opened.add(mapped);
            }
        }
        LOGGER.debug("[Hotwire] {} of {} registries opened", open.opened.size(), all.size());
        return open;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        boolean last;
        synchronized (OpenRegistries.class) {
            depth--;
            last = depth == 0;
        }
        List<String> grew = new ArrayList<>();
        try {
            this.freezeAgain(grew);
        } finally {
            for (MappedRegistry<?> registry : this.opened) {
                MappedRegistryAccessor access = (MappedRegistryAccessor) registry;
                if (isIntrusive(registry)) {
                    access.hotwire$setUnregisteredIntrusiveHolders(null);
                }
                access.hotwire$setFrozen(true);
                ((HeldRegistry) registry).hotwire$setHeld(false);
            }
        }

        List<Registry<?>> now = new ArrayList<>();
        if (last) {
            findRoots().forEach(root -> root.forEach(now::add));
        }
        for (Registry<?> registry : now) {
            if (registry instanceof MappedRegistry<?> made && !this.sizes.containsKey(made)
                    && !((MappedRegistryAccessor) made).hotwire$isFrozen()) {
                ((MappedRegistryAccessor) made).hotwire$setFrozen(true);
                bindNoRegistryTags(made);
                grew.add(nameOf(made) + " (new)");
            }
        }
        LOGGER.info("[Hotwire] registries closed again; a late mod's entries went into {}",
                grew.isEmpty() ? "none" : String.join(", ", grew));
        this.grew = List.copyOf(grew);
    }

    private void freezeAgain(List<String> grew) {
        List<String> untaken = new ArrayList<>();
        for (MappedRegistry<?> registry : this.opened) {
            MappedRegistryAccessor access = (MappedRegistryAccessor) registry;

            Map<Object, Object> unregistered = access.hotwire$getUnregisteredIntrusiveHolders();
            if (unregistered != null && !unregistered.isEmpty()) {
                LOGGER.info("[Hotwire] {} entries of {} were made and never registered: {}", unregistered.size(),
                        nameOf(registry), unregistered.keySet().stream().map(made -> made.getClass().getName())
                                .distinct().limit(8).toList());
                untaken.add(String.valueOf(nameOf(registry)));
            }
            if (isIntrusive(registry)) {
                access.hotwire$setUnregisteredIntrusiveHolders(null);
            }
            access.hotwire$setFrozen(true);
            int before = this.sizes.getOrDefault(registry, registry.size());
            if (registry.size() > before) {
                grew.add(nameOf(registry) + " +" + (registry.size() - before));
                bindNoTags(registry);
                joinRemapCopy(registry);
            }
        }
        if (!untaken.isEmpty()) {
            Notices.show("Hotwire", Lang.get("hotwire.add.heads_up", String.join(", ", untaken)));
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> void bindNoTags(MappedRegistry<T> registry) {
        for (T value : registry) {
            if (registry.wrapAsHolder(value) instanceof Holder.Reference<T> holder && !hasTagsBound(holder)) {
                ((HolderReferenceInvoker<T>) holder).hotwire$bindTags(List.of());
            }
        }
    }

    private static boolean hasTagsBound(Holder.Reference<?> holder) {
        try {
            holder.tags();
            return true;
        } catch (IllegalStateException unbound) {
            return false;
        }
    }

    private static <T> void joinRemapCopy(MappedRegistry<T> registry) {
        Map<Object, Object> copy = findRemapCopy(registry);
        if (copy == null) {
            return;
        }
        int joined = 0;
        try {
            for (T value : registry) {
                Object key = registry.getKey(value);
                if (key != null && !copy.containsKey(key)
                        && registry.wrapAsHolder(value) instanceof Holder.Reference<T> holder) {
                    copy.put(key, holder);
                    joined++;
                }
            }
        } catch (IllegalArgumentException | UnsupportedOperationException e) {
            LOGGER.warn("[Hotwire] {}'s new entries could not be kept for the server's leave: {}", nameOf(registry),
                    e.toString());
        }
        if (joined > 0) {
            LOGGER.info("[Hotwire] {} new entries of {} are kept for when the player leaves the server", joined,
                    nameOf(registry));
        }
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Map<Object, Object> findRemapCopy(MappedRegistry<?> registry) {
        for (Field field : MappedRegistry.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || !field.getName().startsWith(REMAP_COPY)) {
                continue;
            }
            try {
                field.setAccessible(true);
                return field.get(registry) instanceof Map<?, ?> copy ? (Map<Object, Object>) copy : null;
            } catch (IllegalAccessException | RuntimeException e) {
                LOGGER.warn("[Hotwire] Fabric's copy of {} could not be read: {}", nameOf(registry), e.toString());
                return null;
            }
        }
        if (!copyMissed) {
            copyMissed = true;
            LOGGER.warn("[Hotwire] Fabric keeps its copy of a registry under a name this Hotwire does not know; what is"
                    + " added on a server may lose its name as the player leaves");
        }
        return null;
    }

    private static <T> void bindNoRegistryTags(MappedRegistry<T> registry) {
        try {
            RegistryBands.bindNoTags(registry);
        } catch (IllegalStateException bound) {
            LOGGER.info("[Hotwire] {} keeps the tags it has: {}", nameOf(registry), bound.getMessage());
        }
    }

    private static boolean isIntrusive(MappedRegistry<?> registry) {
        return ((IntrusiveRegistry) registry).hotwire$isIntrusive();
    }

    public interface HeldRegistry {
        void hotwire$setHeld(boolean held);
    }

    public interface IntrusiveRegistry {
        boolean hotwire$isIntrusive();
    }

    List<String> getGrown() {
        return this.grew;
    }
}
