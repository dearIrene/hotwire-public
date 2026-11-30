package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.seam.Games;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.objectweb.asm.Type;

public final class ClassAges {
    private static final Set<String> YOUNG = ConcurrentHashMap.newKeySet();
    private static final int STEPS = 3;
    private static volatile Set<String> old = Set.of();
    private static final AtomicInteger RELOADS = new AtomicInteger();
    private static final AtomicInteger ENDED = new AtomicInteger();

    private ClassAges() {
    }

    public static void noteDefined(String internalName) {
        if (RELOADS.get() == ENDED.get()) {
            YOUNG.add(internalName);
        }
    }

    public static void onReloadEnded() {
        ENDED.incrementAndGet();
    }

    public static long findQuietEpoch() {
        int begun = RELOADS.get();
        return begun == ENDED.get() ? begun : -1;
    }

    public static boolean isMadeElsewhere(String internalName) {
        return old.contains(internalName) || (YOUNG.contains(internalName) && RELOADS.get() == ENDED.get());
    }

    public static void onReloadBegun() {
        if (RELOADS.getAndIncrement() == 0) {
            Set<String> met = new HashSet<>();
            try {
                Object game = Games.getNow().getRoot();
                met.add(Type.getInternalName(game.getClass()));
                Fields.findBelow(game, STEPS, type -> GameNames.isMinecraft(type.getName()))
                        .forEach(one -> met.add(Type.getInternalName(one.getClass())));
            } catch (RuntimeException e) {
                met.clear();
            }
            old = Set.copyOf(met);
        }
        YOUNG.clear();
    }

    public static String describe(String internalName) {
        return (YOUNG.contains(internalName) ? "young" : old.contains(internalName) ? "old" : "none")
                + " (after " + RELOADS.get() + " reloads, " + old.size() + " old, " + YOUNG.size() + " young)";
    }
}
