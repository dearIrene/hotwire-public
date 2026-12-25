package dev.moon.hotwire.fabric;

import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.engine.CrashGuard;
import dev.moon.hotwire.engine.HotwireEngine;
import dev.moon.hotwire.engine.InstalledMods;
import dev.moon.hotwire.engine.JvmParts;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.engine.SeenUses;
import dev.moon.hotwire.fabric.add.WorldReopen;
import dev.moon.hotwire.fabric.rebuild.GameClasses;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.plan.ModGraph;
import dev.moon.hotwire.redefine.SidecarReflection;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.MergedMembers;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.report.ActionJournal;
import dev.moon.hotwire.report.ThreadFrames;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.switching.OffChecker;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.ModScreen;
import dev.moon.hotwire.ui.panels.ReopenPanel;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class OffCodeNotice {
    private static final Logger LOGGER = LoggerFactory.getLogger(OffCodeNotice.class);
    private static final long TOLD_APART = 60_000_000_000L;
    private static final Set<String> CALL_PLUMBING = Set.of("java.lang.invoke", "java.lang.reflect",
            "jdk.internal.reflect");

    private final Map<String, Object> told = new ConcurrentHashMap<>();

    private final Map<String, FirstRun> ranOnce = new ConcurrentHashMap<>();

    private final Map<String, Long> toldName = new ConcurrentHashMap<>();

    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    private final Set<String> cameBack = ConcurrentHashMap.newKeySet();

    private record FirstRun(@Nullable Object watch, long runs) {
    }

    private OffCodeNotice() {
    }

    static void install(HotwireEngine engine, InstalledMods installed) {
        Tripwire.setOwners(Owners::findModOrShipper);
        Tripwire.setOffCheck(LoaderModList::isHidden, LoaderModList::isAnyHidden);

        Tripwire.setGameThreads(() -> {
            Minecraft client = Minecraft.getInstance();
            MinecraftServer server = GameClasses.findServer(client);
            return client.isSameThread() || (server != null ? server.isSameThread()
                    : Thread.currentThread().getName().equals("Server thread"));
        });
        Tripwire.setLibraries(engine::findUses);
        Tripwire.setGameIds(ModPolicy.BUILT_IN);

        OffCodeNotice notice = new OffCodeNotice();
        Tripwire.onFirstCall(mod -> Spellings.runSoon(() -> notice.onOffCodeCalled(engine, installed, mod)));
    }

    private void onOffCodeCalled(HotwireEngine engine, InstalledMods installed, String mod) {
        if (engine.isOn(mod)) {
            return;
        }

        if (Games.getNow().isServerSaving()) {
            Tripwire.listenAgain(mod);
            return;
        }
        List<String> first = Tripwire.peek(mod).first();
        boolean ran = Tripwire.hasRun(mod);
        if (ran && isOwnThreadAlone(mod, first)) {
            LOGGER.info("[Hotwire] {}'s own thread went on with work it had begun before the off: {}", mod,
                    String.join(" < ", first));
            return;
        }

        String user = findUser(engine, installed, mod, first);
        SeenUses seen = ModPolicy.getSeenUses();
        if (user != null && seen != null && seen.add(user, mod)) {
            LOGGER.info("[Hotwire] {} runs {}'s code by its own hand: what it calls of it goes on answering", user,
                    mod);
        }

        JvmParts parts = engine.findParts();
        if (parts != null) {
            parts.runner().takeStillCalled(mod, first);
        }

        if (ran && ActionJournal.get().isChangeUnderWay()) {
            LOGGER.info("[Hotwire] {}'s code ran while a change was still under way: {}", mod,
                    String.join(" < ", first));
            return;
        }
        String shared = ran ? findSharedByName(first) : null;
        if (shared != null) {
            LOGGER.info("[Hotwire] {} is off and {} of its jar ran for another mod: another jar carries that class"
                    + " too, and the game loads one copy for both", mod, shared);
            return;
        }
        Object watch = Tripwire.findWatch(mod);
        if (ran && !this.hasRunAgain(mod, watch)) {
            return;
        }
        if (ran && watch != null && this.isToldFor(mod, watch)) {
            return;
        }
        if (ran && OffChecker.isKeepingContent(mod)) {
            LOGGER.info("[Hotwire] {} is off but its content is still in the game, so its code ran: {}", mod,
                    String.join(" < ", first));
        } else if (ran && user != null) {
            LOGGER.info("[Hotwire] {} is off, and {}, which is on, still calls it: {}", mod, user,
                    String.join(" < ", first));
        } else if (ran && engine.getTripwire().answerAsParents(mod, findEntered(mod, first)) > 0) {
            LOGGER.info("[Hotwire] {} is off and an object of it is still held and called; it answers as the class"
                    + " above it from now on: {}", mod, String.join(" < ", first));
            return;
        } else if (ran && installed.isDeleted(mod)
                && (parts == null || !((GameClasses) parts.classes()).isReachedFromWorld(mod, first))) {
            LOGGER.info("[Hotwire] {} is deleted and its code still ran; the next start is without it: {}", mod,
                    String.join(" < ", first));
            return;
        } else if (ran && this.comeBackOn(engine, installed, parts, mod, first)) {
            return;
        } else if (ran && parts != null && ((GameClasses) parts.classes()).isReachedFromWorld(mod, first)) {
            LOGGER.info("[Hotwire] {} is off and the world still holds what it made, so its code ran: {}", mod,
                    String.join(" < ", first));
        } else if (ran && parts != null && !parts.runner().hasSearched(mod)) {
            LOGGER.info("[Hotwire] {} is off and its code ran; said once the search for what holds it has ended: {}",
                    mod, String.join(" < ", first));
            return;
        } else if (ran) {
            LOGGER.info("[Hotwire] the search for what holds {}'s code came to: {}", mod,
                    new Telemetry.Plain(parts == null ? "none" : parts.runner().findSearched(mod)));

            LOGGER.warn("[Hotwire] {} is off, yet its code ran: {}", mod, String.join(" < ", first),
                    ThreadFrames.fromLines(first));
            if (this.reported.add(mod)) {
                boolean caught = CrashGuard.isOffForOwnCrash(mod);
                engine.reportAfterSwitch(Lang.get(caught ? "hotwire.report.file.off_ran.caught"
                                : "hotwire.report.file.off_ran", installed.nameOf(mod)),
                        (caught ? "ANTI-CRASH: " + installed.nameOf(mod) + " crashed by itself, a bug of its own and"
                                + " not Hotwire's; Anti-Crash turned it off. " : "")
                                + installed.nameOf(mod) + " (" + mod + ") was turned off, and its code ran after: "
                                + String.join(" < ", first));
            }
        } else {
            LOGGER.info("[Hotwire] {} is off and was called all the same, and answered with nothing: {}", mod,
                    String.join(" < ", first));
        }

        if (user != null) {
            return;
        }
        if (!ran) {
            return;
        }
        ModScreen current = engine.getScreen();
        boolean fromWorld = parts != null && ((GameClasses) parts.classes()).isReachedFromWorld(mod, first);
        if (current != null && fromWorld && WorldReopen.findRefusal().isEmpty()) {
            current.offerReopen(new ReopenPanel.Offer(true, List.of(), installed.nameOf(mod),
                    Lang.get("hotwire.off_code.world")));
            return;
        }

        this.tellRan(engine, installed, mod, fromWorld ? "hotwire.off_code.reopen" : "hotwire.off_code.restart");
    }

    private void tellRan(HotwireEngine engine, InstalledMods installed, String mod, String clears) {
        String shown = findShownName(installed, mod);
        Long last = this.toldName.put(shown, System.nanoTime());
        if (last == null || System.nanoTime() - last > TOLD_APART) {
            boolean caught = CrashGuard.isOffForOwnCrash(mod);
            engine.showMessage(Lang.get(caught ? "hotwire.off_code.ran.caught" : "hotwire.off_code.ran", shown,
                    Lang.get(clears)), true);
        }
    }

    static @Nullable String findSharedByName(List<String> frames) {
        if (frames.isEmpty()) {
            return null;
        }
        String frame = frames.getFirst();
        int paren = frame.indexOf('(');
        String method = paren < 0 ? frame : frame.substring(0, paren);
        int slash = method.lastIndexOf('/');
        int dot = method.lastIndexOf('.');
        if (dot <= slash) {
            return null;
        }
        String name = method.substring(slash + 1, dot);
        try {
            Enumeration<URL> copies = OffCodeNotice.class.getClassLoader()
                    .getResources(name.replace('.', '/') + ".class");
            Set<String> jars = new HashSet<>();
            while (copies.hasMoreElements()) {
                String at = copies.nextElement().toString();
                int inside = at.lastIndexOf('!');
                jars.add(inside < 0 ? at : at.substring(0, inside));
            }
            return jars.size() > 1 ? name : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static List<Class<?>> findEntered(String mod, List<String> frames) {
        List<Class<?>> entered = new ArrayList<>();
        for (String frame : frames) {
            int paren = frame.indexOf('(');
            String method = paren < 0 ? frame : frame.substring(0, paren);
            int slash = method.lastIndexOf('/');
            int dot = method.lastIndexOf('.');
            Class<?> type;
            try {
                type = dot <= slash ? null
                        : Class.forName(method.substring(slash + 1, dot), false, OffCodeNotice.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                type = null;
            }
            if (type == null || !mod.equals(Owners.findModOrShipper(type))) {
                break;
            }
            if (!entered.contains(type)) {
                entered.add(type);
            }
        }
        return entered;
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private boolean comeBackOn(HotwireEngine engine, InstalledMods installed, @Nullable JvmParts parts, String mod,
            List<String> first) {
        if (parts == null || CrashGuard.isTurningOff(mod) || !engine.findCrashedOnWarning(List.of(mod)).isEmpty()
                || ((GameClasses) parts.classes()).isReachedFromWorld(mod, first) || !this.cameBack.add(mod)) {
            return false;
        }
        LOGGER.info("[Hotwire] {} is off and its code still ran, with nothing left to take out: it comes back on,"
                + " and goes off at a start from now on: {}", mod, String.join(" < ", first));
        parts.runner().getSwitcher().learnRestartOnly(mod, "its code went on running after its off: "
                + first.getFirst());

        String shown = findShownName(installed, mod);
        engine.switchForServer(false, List.of(mod)).thenAccept(result -> {
            if (result.isDone()) {
                engine.showMessage(Lang.get("hotwire.off_code.back_on", shown), true);
            } else {
                LOGGER.warn("[Hotwire] {} is off, its code still runs, and it would not come back on: {}", mod,
                        result.message());

                this.tellRan(engine, installed, mod, "hotwire.off_code.restart");
            }
        });
        return true;
    }

    private static String findShownName(InstalledMods installed, String mod) {
        String at = mod;
        for (int depth = 0; depth < 8; depth++) {
            Set<String> containers = installed.getGraph().getContainers(at);
            if (containers.size() != 1) {
                break;
            }
            at = containers.iterator().next();
        }
        return installed.nameOf(at);
    }

    @SuppressWarnings("ReferenceEquality")
    private boolean hasRunAgain(String mod, @Nullable Object watch) {
        long runs = Tripwire.countRuns(mod);
        FirstRun once = this.ranOnce.get(mod);
        if (once != null && once.watch() == watch) {
            return runs > once.runs();
        }
        this.ranOnce.put(mod, new FirstRun(watch, runs));
        LOGGER.info("[Hotwire] {} is off and its code ran as something built with it shut down ({} runs); said if"
                + " it runs again: {}", mod, runs, String.join(" < ", Tripwire.peek(mod).first()));
        Tripwire.listenForRun(mod);
        return false;
    }

    @SuppressWarnings("ReferenceEquality")
    private boolean isToldFor(String mod, Object watch) {
        return this.told.put(mod, watch) == watch;
    }

    private static boolean isOwnThreadAlone(String mod, List<String> frames) {
        boolean any = false;
        for (String frame : frames) {
            int paren = frame.indexOf('(');
            String method = paren < 0 ? frame : frame.substring(0, paren);
            int slash = method.lastIndexOf('/');
            int dot = method.lastIndexOf('.');
            if (dot <= slash) {
                return false;
            }
            Class<?> type;
            try {
                type = Class.forName(method.substring(slash + 1, dot), false, OffCodeNotice.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                return false;
            }
            ClassLoader loader = type.getClassLoader();
            if (loader == null || loader.equals(ClassLoader.getPlatformClassLoader())) {
                continue;
            }
            if (!mod.equals(Owners.findModOrShipper(type))) {
                return false;
            }
            any = true;
        }
        return any;
    }

    private static @Nullable String findUser(HotwireEngine engine, InstalledMods installed, String mod,
            List<String> frames) {
        @Nullable Class<?> entered = null;
        String enteredMethod = "";
        boolean kept = false;

        boolean reflected = false;
        for (String frame : frames) {
            int paren = frame.indexOf('(');
            String method = paren < 0 ? frame : frame.substring(0, paren);
            int slash = method.lastIndexOf('/');
            int dot = method.lastIndexOf('.');
            if (dot <= slash) {
                continue;
            }
            Class<?> type;
            try {
                type = Class.forName(method.substring(slash + 1, dot), false, OffCodeNotice.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                continue;
            }

            if (CALL_PLUMBING.contains(type.getPackageName()) || type == SidecarReflection.class) {
                reflected = entered != null;
                continue;
            }

            if (type.getName().equals(Tripwire.class.getPackageName() + ".Linker")) {
                kept = true;
                continue;
            }
            if (kept) {
                kept = false;
                entered = type;
                enteredMethod = method.substring(dot + 1);
                continue;
            }

            String owner = Owners.findModOrShipper(type);

            String merged = owner != null && ModPolicy.isSwitchable(owner) ? null
                    : MergedMembers.findMergedModOf(type, method.substring(dot + 1));
            if (merged != null && !merged.equals(mod) && !merged.equals(owner) && Owners.isRecordedMod(merged)
                    && (owner == null || !ModPolicy.isSwitchable(owner))) {
                owner = merged;
            }
            if (mod.equals(owner)) {
                entered = type;
                enteredMethod = method.substring(dot + 1);
                reflected = false;
                continue;
            }

            String nested = Owners.findNestedModOf(type);
            String why;
            if (owner == null || !ModPolicy.isSwitchable(owner) || !engine.isOn(owner)) {
                why = "no mod that is on";
            } else if (isCallingTheMod(type, frame, mod)) {
                return owner;
            } else if (isLibraryOf(installed.getGraph(), mod, owner)
                    || (nested != null && isLibraryOf(installed.getGraph(), mod, nested))) {
                why = "a library of it";
            } else if (entered != null && isDeclaredOutside(entered, enteredMethod, mod)) {
                why = "the method is another type's";
            } else if (reflected) {
                return owner;
            } else if (isCallingOthersOnly(type, frame, mod)) {
                why = "its line calls others only";
            } else {
                return owner;
            }
            LOGGER.info("[Hotwire] {} is not taken for {}'s user, as {}: {}", owner, mod, why, frame);
            return null;
        }
        return null;
    }

    private static boolean isLibraryOf(ModGraph graph, String mod, String owner) {
        Set<String> seen = new HashSet<>();
        Deque<String> next = new ArrayDeque<>(List.of(mod));
        while (!next.isEmpty()) {
            String one = next.poll();
            Set<String> reached = new HashSet<>(graph.getUses(one));
            Set<String> shippedIn = graph.getContainers(one);
            if (!shippedIn.contains(mod)) {
                reached.addAll(shippedIn);
            }
            for (String other : reached) {
                if (other.equals(owner)) {
                    return true;
                }
                if (seen.add(other)) {
                    next.add(other);
                }
            }
        }
        return false;
    }

    private static boolean isCallingOthersOnly(Class<?> type, String frame, String mod) {
        return findCalled(type, frame, mod) == 0;
    }

    private static boolean isCallingTheMod(Class<?> type, String frame, String mod) {
        return findCalled(type, frame, mod) > 0;
    }

    private static int findCalled(Class<?> type, String frame, String mod) {
        int colon = frame.lastIndexOf(':');
        int close = frame.lastIndexOf(')');
        int line;
        try {
            line = colon < 0 || close < colon ? -1 : Integer.parseInt(frame.substring(colon + 1, close));
        } catch (NumberFormatException e) {
            return -1;
        }
        ClassLoader loader = type.getClassLoader();
        if (line < 0 || loader == null) {
            return -1;
        }
        byte[] bytes;
        try (InputStream in = loader.getResourceAsStream(type.getName().replace('.', '/') + ".class")) {
            if (in == null) {
                return -1;
            }
            bytes = in.readAllBytes();
        } catch (IOException e) {
            return -1;
        }
        boolean any = false;

        boolean indirect = false;
        for (MethodNode method : ClassNodes.read(bytes, ClassReader.SKIP_FRAMES).methods) {
            int at = -1;
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof LineNumberNode number) {
                    at = number.line;
                } else if (at == line && insn instanceof MethodInsnNode call) {
                    any = true;
                    indirect |= call.owner.equals("java/lang/invoke/MethodHandle") && call.name.startsWith("invoke");
                    try {
                        Class<?> called = Class.forName(call.owner.replace('/', '.'), false, loader);
                        if (mod.equals(Owners.findModOrShipper(called))) {
                            return 1;
                        }
                    } catch (ClassNotFoundException | LinkageError e) {
                        return -1;
                    }
                }
            }
        }
        return any && !indirect ? 0 : -1;
    }

    private static boolean isDeclaredOutside(Class<?> type, String method, String mod) {
        Deque<Class<?>> next = new ArrayDeque<>(List.of(type));
        Set<Class<?>> seen = new HashSet<>();
        while (!next.isEmpty()) {
            Class<?> one = next.poll();
            if (!seen.add(one)) {
                continue;
            }
            if (one != type && !mod.equals(Owners.findModOf(one))) {
                try {
                    for (Method declared : one.getDeclaredMethods()) {
                        if (declared.getName().equals(method)) {
                            return true;
                        }
                    }
                } catch (LinkageError e) {
                }
            }
            if (one.getSuperclass() != null) {
                next.add(one.getSuperclass());
            }
            next.addAll(List.of(one.getInterfaces()));
        }
        return false;
    }
}
