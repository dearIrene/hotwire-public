package hotswap.mod;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import hotswap.agent.HotswapAgent;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Forge only fires the tooltip factory event during startup, so a live mod's tooltip types would be unknown.
 * This runs the mod's own static registration methods against a fresh event, then merges the result into Forge's table.
 */
final class LiveTooltips {
    private LiveTooltips() {
    }

    @SuppressWarnings("unchecked")
    static void register(Path jar, ClassLoader loader) {
        try {
            Class<?> eventC = Class.forName("net.minecraftforge.client.event.RegisterClientTooltipComponentFactoriesEvent", true, loader);
            Class<?> managerC = Class.forName("net.minecraftforge.client.gui.ClientTooltipComponentManager", true, loader);
            java.lang.reflect.Field factories = managerC.getDeclaredField("FACTORIES");
            factories.setAccessible(true);

            Map<Object, Object> merged = new HashMap<Object, Object>();
            Map<Object, Object> current = (Map<Object, Object>) factories.get(null);
            if (current != null) {
                merged.putAll(current);
            }
            Map<Object, Object> added = new HashMap<Object, Object>();
            Object event = eventC.getConstructor(Map.class).newInstance(added);

            int calls = 0;
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (!name.endsWith(".class") || name.endsWith("module-info.class")) {
                        continue;
                    }
                    Class<?> c;
                    try {
                        c = Class.forName(name.substring(0, name.length() - 6).replace('/', '.'), false, loader);
                    } catch (Throwable t) {
                        continue;
                    }
                    for (Method m : c.getDeclaredMethods()) {
                        if (Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
                                && m.getParameterTypes()[0] == eventC) {
                            m.invoke(null, event);
                            calls++;
                        }
                    }
                }
            }
            if (calls == 0) {
                return;
            }
            merged.putAll(added);
            Class<?> immutableC = Class.forName("com.google.common.collect.ImmutableMap", true, loader);
            factories.set(null, immutableC.getMethod("copyOf", Map.class).invoke(null, merged));
            HotswapAgent.log("Live tooltips: registered " + added.size() + " tooltip type(s) from " + jar.getFileName() + ".");
        } catch (Throwable t) {
            HotswapAgent.log("Live tooltips: could not register the tooltip types (" + t + ")");
        }
    }
}
