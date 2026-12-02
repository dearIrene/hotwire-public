package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.fabric.rebuild.GameClasses;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.GameRegistrations;
import dev.moon.hotwire.registration.RegistrationJournal;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OffModClose {
    private static final Logger LOGGER = LoggerFactory.getLogger(OffModClose.class);

    private OffModClose() {
    }

    private static final long EXIT_AFTER_MILLIS = 10_000;

    private static final long WORKING_NANOS = 20_000_000;

    public static void exitWhenStuck(Minecraft client) {
        MinecraftServer server = GameClasses.findServer(client);
        Thread game = Thread.currentThread();
        Thread watch = new Thread(() -> {
            try {
                while (server != null && !server.isShutdown()) {
                    Thread.sleep(100);
                }

                long quiet = 0;
                long spent = countWork();
                for (long waited = 0; quiet < EXIT_AFTER_MILLIS && waited < 6 * EXIT_AFTER_MILLIS; waited += 100) {
                    long now = countWork();
                    boolean working = now - spent > WORKING_NANOS;
                    spent = now;
                    quiet = working || (game.isAlive() && game.getState() == Thread.State.RUNNABLE) ? 0 : quiet + 100;
                    Thread.sleep(100);
                }
                LOGGER.warn("[Hotwire] the game was told to stop {} s ago, yet {} keep it up: it exits now",
                        EXIT_AFTER_MILLIS / 1000, Thread.getAllStackTraces().keySet().stream()
                                .filter(thread -> !thread.isDaemon() && thread.isAlive()
                                        && !thread.getName().equals("DestroyJavaVM"))
                                .map(Thread::getName).toList());

                if (!isExiting()) {
                    Thread exit = new Thread(() -> System.exit(0), "hotwire-close-exit");
                    exit.setDaemon(true);
                    exit.start();

                    Thread.sleep(3 * EXIT_AFTER_MILLIS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            Runtime.getRuntime().halt(0);
        }, "hotwire-close-watch");
        watch.setDaemon(true);
        watch.start();
    }

    private static boolean isExiting() {
        Thread probe = new Thread(() -> { });
        try {
            Runtime.getRuntime().addShutdownHook(probe);
            Runtime.getRuntime().removeShutdownHook(probe);
            return false;
        } catch (IllegalStateException e) {
            return true;
        }
    }

    private static long countWork() {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        if (!threads.isThreadCpuTimeSupported() || !threads.isThreadCpuTimeEnabled()) {
            return 0;
        }
        long all = 0;
        for (long id : threads.getAllThreadIds()) {
            all += Math.max(0, threads.getThreadCpuTime(id));
        }
        return all;
    }

    public static void run(Minecraft client) {
        RegistrationJournal journal = GameRegistrations.getJournal();
        for (String mod : journal.countByOwner().keySet()) {
            if (!Tripwire.isWatched(mod)) {
                continue;
            }
            for (RegistrationJournal.Entry entry : journal.getEntries(mod)) {
                if (entry.registration() instanceof EventRegistration event
                        && event.listensTo(ClientLifecycleEvents.CLIENT_STOPPING) && event.isOutOfEvent()
                        && event.findListener() instanceof ClientLifecycleEvents.ClientStopping stopping) {
                    Tripwire.runAsHotwire(() -> {
                        try {
                            stopping.onClientStopping(client);
                        } catch (RuntimeException | LinkageError e) {
                            LOGGER.info("[Hotwire] {}'s listener for the game's close threw: {}", mod, e.toString());
                        }
                    });
                }
            }
        }
    }
}
