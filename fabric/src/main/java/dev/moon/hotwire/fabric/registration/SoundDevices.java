package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.CallerOwner;
import dev.moon.hotwire.registration.RecorderSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.ALC11;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SoundDevices {
    private static final Logger LOGGER = LoggerFactory.getLogger(SoundDevices.class);
    private static final SoundDevices DEVICES = new SoundDevices();

    private final Map<Long, Device> open = new ConcurrentHashMap<>();

    private SoundDevices() {
    }

    private record Device(String mod, boolean recording) {
    }

    public static void noteOpened(long device, boolean recording) {
        if (device == 0) {
            return;
        }
        CallerOwner.Owner owner = RecorderSupport.findOwner();
        if (owner != null) {
            DEVICES.open.put(device, new Device(owner.mod(), recording));
        }
    }

    public static void noteClosed(long device) {
        DEVICES.open.remove(device);
    }

    public static void closeOffMods() {
        List<String> closed = new ArrayList<>();
        for (Map.Entry<Long, Device> entry : DEVICES.open.entrySet()) {
            Device opened = entry.getValue();
            if (!Tripwire.isWatched(opened.mod())) {
                continue;
            }
            long device = entry.getKey();
            try {
                if (opened.recording()) {
                    ALC11.alcCaptureCloseDevice(device);
                } else {
                    ALC10.alcCloseDevice(device);
                }
                closed.add(opened.mod() + (opened.recording() ? "'s microphone" : "'s speakers"));
            } catch (RuntimeException | LinkageError e) {
                LOGGER.warn("[Hotwire] {}'s sound device could not be closed as the game closed", opened.mod(), e);
            }
        }
        if (!closed.isEmpty()) {
            LOGGER.info("[Hotwire] sound devices off mods left open, closed with the game: {}", closed);
        }
    }
}
