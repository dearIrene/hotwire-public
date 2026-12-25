package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.registration.RecorderSupport;

public final class EventRecorder {
    private static int unowned;

    private EventRecorder() {
    }

    public static void onRegistering(Object event, Object phase, Object listener) {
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
