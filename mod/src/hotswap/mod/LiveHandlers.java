package hotswap.mod;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import hotswap.agent.HotswapAgent;

/**
 * Registers a live-loaded mod's @SubscribeEvent methods on Forge's event bus ourselves.
 * Forge normally generates a small helper class per handler, and that fails for live mods,
 * so the handlers never run. Here each handler is called through a plain listener instead.
 */
final class LiveHandlers {

    /** One registered handler. Turned off on unload, since Forge keeps the listener object. */
    private static final class Active {
        volatile boolean on = true;
    }

    /** Handler classes that cannot work after a live load, skipped so the game does not crash. */
    private static final java.util.Set<String> SKIP_CLASSES = new java.util.HashSet<String>(java.util.Arrays.asList(
            // AppleSkin's food tooltip needs a tooltip type registered at startup, so it is off for live loads.
            "squeek.appleskin.client.TooltipOverlayHandler_NONE"));

    private static final Map<String, List<Active>> ACTIVE = new ConcurrentHashMap<String, List<Active>>();

    private LiveHandlers() {
    }

    /** Registers every @SubscribeEvent method found in the jar. Returns how many were added. */
    static int register(String modId, Path jar, ClassLoader loader) {
        List<Active> list = new ArrayList<Active>();
        int count = 0;
        try {
            Class<?> busC = Class.forName("net.minecraftforge.eventbus.api.IEventBus", false, loader);
            Class<?> priorityC = Class.forName("net.minecraftforge.eventbus.api.EventPriority", false, loader);
            Object bus = Class.forName("net.minecraftforge.common.MinecraftForge", true, loader).getField("EVENT_BUS").get(null);
            Method addListener = busC.getMethod("addListener", priorityC, boolean.class, Class.class, Consumer.class);
            Map<Class<?>, Object> instances = new HashMap<Class<?>, Object>();

            try (ZipFile zip = new ZipFile(jar.toFile())) {
                java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (!name.endsWith(".class") || name.endsWith("module-info.class") || name.contains("META-INF")) {
                        continue;
                    }
                    String className = name.substring(0, name.length() - 6).replace('/', '.');
                    Class<?> c;
                    try {
                        c = Class.forName(className, false, loader);
                    } catch (Throwable t) {
                        continue;
                    }
                    for (Method m : c.getDeclaredMethods()) {
                        Object annotation = subscribeAnnotation(m);
                        if (annotation == null) {
                            continue;
                        }
                        if (m.getParameterCount() != 1) {
                            HotswapAgent.log("Live handlers: skipped " + m.getName() + " (not a one-argument event method).");
                            continue;
                        }
                        Object priority = annotation.getClass().getMethod("priority").invoke(annotation);
                        boolean receiveCancelled = (Boolean) annotation.getClass().getMethod("receiveCanceled").invoke(annotation);
                        Class<?> eventType = m.getParameterTypes()[0];
                        if (isModBusEvent(eventType)) {
                            HotswapAgent.log("Live handlers: skipped " + c.getName() + "." + m.getName()
                                    + " (it handles a startup-only event that has already fired).");
                            continue;
                        }
                        if (SKIP_CLASSES.contains(c.getName())) {
                            HotswapAgent.log("Live handlers: skipped " + c.getName()
                                    + " (it needs a startup-only feature that a live load cannot provide).");
                            continue;
                        }
                        Object target = null;
                        if (!Modifier.isStatic(m.getModifiers())) {
                            target = instanceOf(c, instances);
                            if (target == null) {
                                continue;
                            }
                        }
                        m.setAccessible(true);
                        Active active = new Active();
                        final Method handler = m;
                        final Object instance = target;
                        Consumer<Object> listener = event -> {
                            if (!active.on) {
                                return;
                            }
                            try {
                                handler.invoke(instance, event);
                            } catch (Throwable t) {
                                reportOnce(handler, t);
                            }
                        };
                        addListener.invoke(bus, priority, receiveCancelled, eventType, listener);
                        list.add(active);
                        count++;
                    }
                }
            }
        } catch (Throwable t) {
            HotswapAgent.log("Live handlers: registration failed: " + t);
        }
        ACTIVE.put(modId, list);
        return count;
    }

    /** Switches off every handler registered for this mod, so it stops running after unload. */
    static void deactivate(String modId) {
        List<Active> list = ACTIVE.remove(modId);
        if (list == null) {
            return;
        }
        for (Active a : list) {
            a.on = false;
        }
        HotswapAgent.log("Live handlers: turned off " + list.size() + " handler(s) for '" + modId + "'.");
    }

    private static final java.util.Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    /** Logs the real error behind a handler failure, once per handler, so the log stays readable. */
    private static void reportOnce(Method handler, Throwable t) {
        String key = handler.getDeclaringClass().getName() + "." + handler.getName();
        if (!REPORTED.add(key)) {
            return;
        }
        Throwable cause = (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null) ? t.getCause() : t;
        StringBuilder sb = new StringBuilder("Live handlers: " + key + " failed: " + cause);
        StackTraceElement[] frames = cause.getStackTrace();
        for (int i = 0; i < Math.min(4, frames.length); i++) {
            sb.append("\n    at ").append(frames[i]);
        }
        HotswapAgent.log(sb.toString());
    }

    /** True when the event is a mod-bus event (Forge fires these only once, at startup). */
    private static boolean isModBusEvent(Class<?> type) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            if (implementsModBus(c)) {
                return true;
            }
        }
        return false;
    }

    private static boolean implementsModBus(Class<?> c) {
        for (Class<?> i : c.getInterfaces()) {
            if (i.getName().equals("net.minecraftforge.fml.event.IModBusEvent") || implementsModBus(i)) {
                return true;
            }
        }
        return false;
    }

    /** Returns the @SubscribeEvent annotation on a method, or null. Matched by name so no Forge class is needed here. */
    private static Object subscribeAnnotation(Method m) {
        for (java.lang.annotation.Annotation a : m.getAnnotations()) {
            if (a.annotationType().getName().equals("net.minecraftforge.eventbus.api.SubscribeEvent")) {
                return a;
            }
        }
        return null;
    }

    private static Object instanceOf(Class<?> c, Map<Class<?>, Object> instances) {
        if (instances.containsKey(c)) {
            return instances.get(c);
        }
        Object made = null;
        try {
            Constructor<?> ctor = c.getDeclaredConstructor();
            ctor.setAccessible(true);
            made = ctor.newInstance();
        } catch (Throwable t) {
            HotswapAgent.log("Live handlers: could not create " + c.getName() + " (" + t + ")");
        }
        instances.put(c, made);
        return made;
    }
}
