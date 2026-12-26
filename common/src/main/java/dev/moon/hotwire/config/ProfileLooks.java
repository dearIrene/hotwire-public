package dev.moon.hotwire.config;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ProfileLooks {
    private static final Logger LOGGER = LoggerFactory.getLogger(ProfileLooks.class);

    public interface Side {
        Look read();

        void apply(Look look, boolean packs, boolean shaders);
    }

    public record Look(List<String> packs, @Nullable String shader, boolean shadersOn) {
    }

    static final class LookEntry {
        boolean packs;
        boolean shaders;
        @Nullable List<String> packList;
        @Nullable String shader;
        boolean shadersOn;

        boolean hasLook() {
            return this.packList != null || this.shader != null || this.shadersOn;
        }

        Look toLook() {
            return new Look(this.packList == null ? List.of() : List.copyOf(this.packList), this.shader,
                    this.shadersOn);
        }
    }

    static final class LookFile {
        Map<String, LookEntry> profiles = new LinkedHashMap<>();
    }

    private final JsonFile<LookFile> file;
    private @Nullable LookFile saved;
    private @Nullable Side side;

    public ProfileLooks(Path file) {
        this.file = new JsonFile<>(file, LookFile.class, LookFile::new);
    }

    public synchronized void setSide(Side side) {
        this.side = side;
    }

    public synchronized boolean isPacks(String name) {
        LookEntry entry = this.load().profiles.get(name);
        return entry != null && entry.packs;
    }

    public synchronized boolean isShaders(String name) {
        LookEntry entry = this.load().profiles.get(name);
        return entry != null && entry.shaders;
    }

    public synchronized void set(String name, boolean packs, boolean shaders) {
        LookEntry entry = this.load().profiles.computeIfAbsent(name, any -> new LookEntry());
        boolean packsNew = packs && !entry.packs;
        boolean shadersNew = shaders && !entry.shaders;
        entry.packs = packs;
        entry.shaders = shaders;
        if (!packs && !shaders) {
            this.load().profiles.remove(name);
        } else {
            this.remember(entry, packsNew, shadersNew);
        }
        this.write();
    }

    public record Changing(boolean packs, boolean shader) {
    }

    public synchronized Changing findChanging(String name) {
        Side reading = this.side;
        LookEntry entry = this.load().profiles.get(name);
        if (reading == null || entry == null || !entry.hasLook()) {
            return new Changing(false, false);
        }
        Look now = reading.read();
        return new Changing(entry.packs && !entry.toLook().packs().equals(now.packs()), entry.shaders
                && (entry.shadersOn != now.shadersOn() || !Objects.equals(entry.shader, now.shader())));
    }

    synchronized void onSwitch(@Nullable String was, @Nullable String now) {
        Side reading = this.side;
        if (reading == null || Objects.equals(now, was)) {
            return;
        }
        Map<String, LookEntry> all = this.load().profiles;
        LookEntry left = was == null ? null : all.get(was);
        if (left != null) {
            this.remember(left, left.packs, left.shaders);
            this.write();
        }
        LookEntry picked = now == null ? null : all.get(now);
        if (picked != null && picked.hasLook()) {
            LOGGER.info("[Hotwire] the profile {} puts back its{}{}", now, picked.packs ? " resource packs" : "",
                    picked.shaders ? " shader" : "");
            reading.apply(picked.toLook(), picked.packs, picked.shaders);
        }
    }

    synchronized void rename(String from, String to) {
        LookEntry entry = this.load().profiles.remove(from);
        if (entry != null) {
            this.load().profiles.put(to, entry);
            this.write();
        }
    }

    synchronized void delete(String name) {
        if (this.load().profiles.remove(name) != null) {
            this.write();
        }
    }

    private void remember(LookEntry entry, boolean packs, boolean shaders) {
        Side reading = this.side;
        if (reading == null || !(packs || shaders)) {
            return;
        }
        Look now = reading.read();
        if (packs) {
            entry.packList = new ArrayList<>(now.packs());
        }
        if (shaders) {
            entry.shader = now.shader();
            entry.shadersOn = now.shadersOn();
        }
    }

    private LookFile load() {
        LookFile read = this.saved;
        if (read == null) {
            read = this.file.load();

            if (read.profiles == null) {
                read.profiles = new LinkedHashMap<>();
            }
            read.profiles.values().removeIf(entry -> entry == null);
            this.saved = read;
        }
        return read;
    }

    private void write() {
        try {
            this.file.save(this.load());
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the packs entry with the profiles could not be written", e);
        }
    }
}
