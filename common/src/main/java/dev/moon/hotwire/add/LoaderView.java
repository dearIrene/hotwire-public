package dev.moon.hotwire.add;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.jspecify.annotations.Nullable;

public final class LoaderView implements InvocationHandler, Supplier<Object>, Predicate<byte[]> {
    private final Object loader = Proxy.newProxyInstance(FabricLoader.class.getClassLoader(),
            new Class<?>[] {FabricLoader.class}, this);
    private final Map<String, Boolean> heard = new ConcurrentHashMap<>();
    private volatile Map<String, Boolean> mods = Map.of();

    @Override
    public Object get() {
        return this.loader;
    }

    @Override
    public boolean test(byte[] states) {
        Map<String, Boolean> now = new HashMap<>();
        new String(states, StandardCharsets.UTF_8).lines().forEach(line -> {
            int tab = line.indexOf('\t');
            now.put(line.substring(0, tab), line.endsWith("1"));
        });
        this.mods = now;
        boolean same = this.heard.entrySet().stream().allMatch(one -> this.isOn(one.getKey()) == one.getValue());
        if (!same) {
            this.heard.clear();
        }
        return same;
    }

    private boolean isOn(String id) {
        ModContainer mod = LoaderModList.findContainer(id);
        Boolean on = this.mods.get(mod == null ? id : mod.getMetadata().getId());
        return on != null ? on : FabricLoader.getInstance().isModLoaded(id);
    }

    private boolean hear(String id) {
        boolean on = this.isOn(id);
        this.heard.put(id, on);
        return on;
    }

    @Override
    public @Nullable Object invoke(Object proxy, Method method, Object @Nullable [] args) throws Throwable {
        if (args != null && args.length == 1 && args[0] instanceof String id) {
            if (method.getName().equals("isModLoaded")) {
                return this.hear(id);
            }
            if (method.getName().equals("getModContainer")) {
                return this.hear(id) ? Optional.ofNullable(LoaderModList.findContainer(id)) : Optional.empty();
            }
        }
        if (method.getName().equals("getAllMods")) {
            return this.findAll();
        }
        try {
            return method.invoke(FabricLoader.getInstance(), args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private List<ModContainer> findAll() {
        this.mods.keySet().forEach(this::hear);
        List<ModContainer> all = new ArrayList<>(FabricLoader.getInstance().getAllMods());
        all.addAll(LoaderModList.getHiddenContainers().values());
        all.removeIf(mod -> !this.isOn(mod.getMetadata().getId()));
        return all;
    }
}
