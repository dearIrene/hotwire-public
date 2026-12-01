package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.fabric.mixin.core.fabric.base.event.ArrayBackedEventAccessor;
import dev.moon.hotwire.registration.RecorderSupport;
import org.jspecify.annotations.Nullable;

public final class EventRecorder {
    private static final ThreadLocal<@Nullable Object> EVENT = new ThreadLocal<>();
    private static int unowned;

    private EventRecorder() {
    }

    private static final ThreadLocal<Object @Nullable []> BEFORE = new ThreadLocal<>();

    public static void onEntering(Object event) {
        EVENT.set(event);
        if (EventShape.isCounted() && event instanceof ArrayBackedEventAccessor access) {
            BEFORE.set(access.hotwire$getHandlers());
        }
    }

    @SuppressWarnings("ReferenceEquality")
    public static void onUpdating(Object event) {
        Object[] before = BEFORE.get();
        if (before == null || EVENT.get() != event || !(event instanceof ArrayBackedEventAccessor access)) {
            return;
        }
        Object[] now = access.hotwire$getHandlers();
        if (now.length != before.length + 1) {
            return;
        }
        BEFORE.remove();
        int at = 0;
        while (at < before.length && before[at] == now[at]) {
            at++;
        }
        int end = 0;
        for (Object phase : access.hotwire$getSortedPhases()) {
            end += EventShape.getSize(phase);
            if (at < end) {
                onAdded(phase, now[at]);
                return;
            }
        }
        EVENT.remove();
    }

    public static void onAdded(Object phase, Object listener) {
        Object event = EVENT.get();

        EVENT.remove();
        if (event == null) {
            return;
        }
        if (!RecorderSupport.record(listener, new EventRegistration(event, phase, listener))) {
            synchronized (EventRecorder.class) {
                unowned++;
            }
        }
    }

    public static synchronized int countUnowned() {
        return unowned;
    }
}
