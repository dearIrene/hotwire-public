package hotswap.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Shows a message in the Minecraft chat window, using reflection only.
 *
 * Why reflection: the agent is loaded by the system class loader, which cannot see
 * Minecraft's classes on modern Forge (they live in a separate module layer). So we first
 * find the already loaded Minecraft classes through the Instrumentation API, then call them
 * through java.lang.reflect.
 *
 * Why "by shape": in a normal Forge install the Minecraft CLASS names are readable
 * (net.minecraft.client.Minecraft) but the METHOD and FIELD names are scrambled
 * (m_91087_, f_91074_ ...). So instead of calling methods by name we look them up by their
 * shape: parameter types, return type and whether they are static. That also survives the
 * names changing between versions.
 *
 * Why "open modules": Forge puts Minecraft into a named Java module. Reflection from outside
 * that module is refused unless the module opens its packages to us. When we have an
 * Instrumentation we can ask the JVM to open them (Instrumentation.redefineModule).
 *
 * The 1.20.1 calls we are making, in readable form:
 *
 *   Minecraft mc = Minecraft.getInstance();
 *   LocalPlayer player = mc.player;                       // null until you join a world
 *   Component text = Component.nullToEmpty("...");
 *   mc.execute(() -> player.displayClientMessage(text, false));   // on the render thread
 *
 * It works in two modes:
 *   - inst != null: classes are found through the Instrumentation API (used by the agent).
 *   - inst == null: classes are found through the given class loader (used by the mod itself
 *     to report a failure when the agent could not be loaded).
 *
 * Compiled for Java 8 like the rest of the agent.
 */
final class ChatNotifier {

    enum Status { SENT, PENDING, FAILED }

    static final class Result {
        final Status status;
        final String detail;

        Result(Status status, String detail) {
            this.status = status;
            this.detail = detail == null ? "" : detail;
        }
    }

    // Class names stay readable in production Forge 1.17+ (only methods and fields are scrambled).
    private static final String MINECRAFT_CLASS = "net.minecraft.client.Minecraft";
    private static final String PLAYER_CLASS = "net.minecraft.client.player.LocalPlayer";
    private static final String COMPONENT_CLASS = "net.minecraft.network.chat.Component";

    // If several methods have the right shape, prefer one with a known name (readable or scrambled).
    private static final String[] PREFERRED_DISPLAY_NAMES = {"displayClientMessage", "m_5661_"};

    private static final long WAIT_FOR_WORLD_MILLIS = 60L * 60L * 1000L;

    private final Instrumentation inst;
    private final ClassLoader loader;
    private final AtomicBoolean waiterStarted = new AtomicBoolean(false);
    private final Set<Object> openedModules = new HashSet<>();
    private Class<?> minecraftClass;

    ChatNotifier(Instrumentation inst, ClassLoader loader) {
        this.inst = inst;
        this.loader = loader;
    }

    /**
     * Tries to show the message now. If the player has not joined a world yet, returns PENDING
     * and keeps trying in the background (for up to an hour) until the message is shown.
     */
    Result show(String text) {
        Result first = attempt(text);
        if (first.status == Status.PENDING && waiterStarted.compareAndSet(false, true)) {
            Thread waiter = new Thread(() -> waitForWorld(text), "Hotswap-ChatWaiter");
            waiter.setDaemon(true);
            waiter.start();
        }
        return first;
    }

    private void waitForWorld(String text) {
        HotswapAgent.log("Chat: you are not in a world yet, will show the message when you join one.");
        long deadline = System.currentTimeMillis() + WAIT_FOR_WORLD_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return;
            }
            Result r = attempt(text);
            if (r.status == Status.PENDING) {
                continue;
            }
            HotswapAgent.log("Chat: " + r.status + (r.detail.isEmpty() ? "" : " - " + r.detail));
            return;
        }
        HotswapAgent.log("Chat: gave up waiting for a world after one hour.");
    }

    /** Synchronized: chat can be requested from several threads (commands, the waiting thread, ...). */
    private synchronized Result attempt(String text) {
        try {
            if (minecraftClass == null) {
                minecraftClass = findClass(MINECRAFT_CLASS);
            }
            Class<?> mcClass = minecraftClass;
            if (mcClass == null) {
                return failed("The Minecraft client class is not loaded (is this a dedicated server?).");
            }
            ensureOpen(mcClass);

            Object mc = getMinecraft(mcClass);
            if (mc == null) {
                return new Result(Status.PENDING, "Minecraft is still starting up");
            }
            Field playerField = findFieldByTypeName(mcClass, PLAYER_CLASS);
            if (playerField == null) {
                return failed("Could not find the player field inside Minecraft.");
            }
            makeAccessible(playerField);
            Object player = playerField.get(mc);
            if (player == null) {
                return new Result(Status.PENDING, "no world joined yet");
            }
            ensureOpen(player.getClass());

            Method display = findDisplayMethod(player.getClass());
            if (display == null) {
                return failed("Could not find the method that shows a message to the player.");
            }
            Class<?> componentClass = display.getParameterTypes()[0];
            ensureOpen(componentClass);
            Method factory = findComponentFactory(componentClass);
            if (factory == null) {
                return failed("Could not find a way to create chat text.");
            }
            Method execute = findExecute(mc.getClass());
            if (execute == null) {
                return failed("Could not find the render thread scheduler.");
            }
            ensureOpen(execute.getDeclaringClass());

            makeAccessible(display);
            makeAccessible(factory);
            makeAccessible(execute);
            Object component = factory.invoke(null, text);
            return deliver(mc, execute, player, display, component);
        } catch (Throwable t) {
            return failed(describe(t));
        }
    }

    /** Runs the display call on the game's render thread and reports whether it worked. */
    private Result deliver(Object mc, Method execute, Object player, Method display, Object component)
            throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Runnable task = () -> {
            try {
                display.invoke(player, component, Boolean.FALSE); // false = chat window, true = action bar
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        };
        execute.invoke(mc, task);

        if (!done.await(3, TimeUnit.SECONDS)) {
            return new Result(Status.SENT, "queued, the game has not run it yet");
        }
        Throwable t = error.get();
        if (t != null) {
            return failed(describe(t));
        }
        return new Result(Status.SENT, "");
    }

    // ------------------------------------------------------------------
    // Finding things by shape
    // ------------------------------------------------------------------

    private Class<?> findClass(String name) {
        if (inst != null) {
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (c.getName().equals(name)) {
                    return c;
                }
            }
            return null;
        }
        try {
            return Class.forName(name, false, loader);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Minecraft.getInstance(): a static method with no parameters that returns Minecraft itself. */
    private static Object getMinecraft(Class<?> mcClass) throws Exception {
        for (Method m : mcClass.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) && m.getParameterTypes().length == 0
                    && m.getReturnType() == mcClass) {
                makeAccessible(m);
                Object instance = m.invoke(null);
                if (instance != null) {
                    return instance;
                }
            }
        }
        // Fallback: the static field that holds the instance.
        for (Field f : mcClass.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == mcClass) {
                makeAccessible(f);
                Object instance = f.get(null);
                if (instance != null) {
                    return instance;
                }
            }
        }
        return null;
    }

    private static Field findFieldByTypeName(Class<?> owner, String typeName) {
        for (Field f : owner.getDeclaredFields()) {
            if (f.getType().getName().equals(typeName)) {
                return f;
            }
        }
        return null;
    }

    /** displayClientMessage: an instance method (Component, boolean) -> void, somewhere in the player's class chain. */
    private static Method findDisplayMethod(Class<?> playerClass) {
        for (Class<?> c = playerClass; c != null && c != Object.class; c = c.getSuperclass()) {
            Method firstMatch = null;
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (Modifier.isStatic(m.getModifiers()) || m.isBridge() || m.isSynthetic()
                        || m.getReturnType() != void.class || p.length != 2
                        || p[1] != boolean.class || !p[0].getName().equals(COMPONENT_CLASS)) {
                    continue;
                }
                for (String preferred : PREFERRED_DISPLAY_NAMES) {
                    if (m.getName().equals(preferred)) {
                        return m;
                    }
                }
                if (firstMatch == null) {
                    firstMatch = m;
                }
            }
            if (firstMatch != null) {
                return firstMatch;
            }
        }
        return null;
    }

    /**
     * Component.nullToEmpty(String): the only static method on Component that takes a String and
     * returns exactly Component. Falls back to any static String -> (subtype of Component) method.
     */
    private static Method findComponentFactory(Class<?> componentClass) {
        Method fallback = null;
        for (Method m : componentClass.getDeclaredMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (!Modifier.isStatic(m.getModifiers()) || m.isSynthetic() || p.length != 1 || p[0] != String.class) {
                continue;
            }
            if (m.getReturnType() == componentClass) {
                return m;
            }
            if (fallback == null && componentClass.isAssignableFrom(m.getReturnType())) {
                fallback = m;
            }
        }
        return fallback;
    }

    /** execute(Runnable) comes from java.util.concurrent.Executor, so its name is never scrambled. */
    private static Method findExecute(Class<?> mcClass) {
        try {
            return mcClass.getMethod("execute", Runnable.class);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Opening Forge's modules so reflection is allowed
    // ------------------------------------------------------------------

    /**
     * If the class lives in a named Java module, asks the JVM to open all of that module's
     * packages to the module this code runs in. Only possible with an Instrumentation (agent
     * mode). Uses reflection because the agent is compiled for Java 8, which has no modules.
     * Best effort: on any problem we just carry on and let the normal reflection errors speak.
     */
    private void ensureOpen(Class<?> target) {
        if (inst == null) {
            return;
        }
        try {
            Method getModule = Class.class.getMethod("getModule");
            Object module = getModule.invoke(target);
            Class<?> moduleClass = module.getClass();
            if (!(Boolean) moduleClass.getMethod("isNamed").invoke(module) || !openedModules.add(module)) {
                return;
            }
            Object ourModule = getModule.invoke(HotswapAgent.class);
            @SuppressWarnings("unchecked")
            Set<String> packages = (Set<String>) moduleClass.getMethod("getPackages").invoke(module);

            Map<String, Set<Object>> opens = new HashMap<>();
            for (String pkg : packages) {
                opens.put(pkg, Collections.singleton(ourModule));
            }
            Method redefine = Instrumentation.class.getMethod("redefineModule", moduleClass, Set.class,
                    Map.class, Map.class, Set.class, Map.class);
            redefine.invoke(inst, module, Collections.emptySet(), opens, opens, Collections.emptySet(),
                    Collections.emptyMap());
            HotswapAgent.log("Opened " + packages.size() + " packages of module '"
                    + moduleClass.getMethod("getName").invoke(module) + "' for reflection.");
        } catch (NoSuchMethodException e) {
            // Java 8: no modules, nothing to open.
        } catch (Throwable t) {
            HotswapAgent.log("Could not open the module of " + target.getName() + ": " + describe(t));
        }
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private static void makeAccessible(AccessibleObject object) {
        try {
            object.setAccessible(true);
        } catch (RuntimeException ignored) {
            // Not needed for public members, and may be refused by the module system.
        }
    }

    private static Result failed(String detail) {
        return new Result(Status.FAILED, detail);
    }

    private static String describe(Throwable t) {
        if (t instanceof InvocationTargetException && t.getCause() != null) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }
}
