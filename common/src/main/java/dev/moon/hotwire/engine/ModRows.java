package dev.moon.hotwire.engine;

import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.plan.ModGraph;
import dev.moon.hotwire.ui.list.Badges;
import dev.moon.hotwire.ui.list.ModStatus;
import dev.moon.hotwire.update.PendingChange;
import dev.moon.hotwire.update.PendingChanges;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

public final class ModRows {
    private final InstalledMods installed;
    private final Predicate<String> isOn;
    private final PendingChanges pending;
    private final Supplier<@Nullable JvmParts> parts;

    public ModRows(InstalledMods installed, Predicate<String> isOn, PendingChanges pending,
            Supplier<@Nullable JvmParts> parts) {
        this.installed = installed;
        this.isOn = isOn;
        this.pending = pending;
        this.parts = parts;
    }

    public List<ModStatus> getMods() {
        List<ModStatus> out = new ArrayList<>();
        ModGraph graph = this.installed.getGraph();
        for (String id : this.installed.getTopLevel()) {
            boolean disabled = this.installed.isDisabled(id);
            String container = graph.getContainers(id).stream().filter(this.isOn).findFirst()
                    .map(this.installed::nameOf).orElse(null);

            (disabled && this.installed.isDisabledSinceStart(id) ? this.installed.findDisabled(id)
                    : this.installed.find(id).or(() -> this.installed.findDisabled(id))).ifPresent(mod -> out.add(
                    new ModStatus(id, mod.name(), mod.version(), this.isOn.test(id), String.join(", ", mod.authors()),
                            mod.library(), disabled, container)));
        }
        out.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));

        Set<String> ids = new HashSet<>();
        out.forEach(row -> ids.add(row.id()));
        out.removeIf(row -> row.library() && this.isPartOfAnother(row.id(), ids));
        return out;
    }

    public List<ModStatus> getDeleted() {
        List<ModStatus> out = new ArrayList<>();
        for (String id : this.installed.getDeleted()) {
            this.installed.find(id).ifPresent(mod -> out.add(new ModStatus(id, mod.name(), mod.version(), false,
                    String.join(", ", mod.authors()), mod.library(), false, null)));
        }
        return out;
    }

    private boolean isPartOfAnother(String id, Set<String> ids) {
        for (int dash = id.indexOf('-'); dash > 0; dash = id.indexOf('-', dash + 1)) {
            String other = id.substring(0, dash);
            if (ids.contains(other) && !this.isBeside(id, other)) {
                return true;
            }
        }
        return false;
    }

    private boolean isBeside(String id, String other) {
        Path jar = this.installed.findJarOf(id);
        Path theirs = this.installed.findJarOf(other);
        return jar != null && theirs != null
                && Objects.equals(jar.toAbsolutePath().getParent(), theirs.toAbsolutePath().getParent());
    }

    public Badges getBadges() {
        return new Badges() {
            @Override

            public String getEnvironmentOf(String id) {
                return ModRows.this.installed.find(id).map(mod -> switch (mod.environment()) {
                    case CLIENT -> "client";
                    case SERVER -> "server";
                    case BOTH -> mod.entrypoints().containsKey("client") && !mod.entrypoints().containsKey("main")
                            && !mod.entrypoints().containsKey("server") ? "client" : "*";
                }).orElse("*");
            }
        };
    }

    public List<PendingChange> getPendingChanges() {
        List<PendingChange> out = new ArrayList<>();
        for (PendingChange change : this.pending.list()) {
            if (!(change instanceof PendingChange.Revertable back) || this.installed.findJarOf(back.modId()) != null) {
                out.add(change);
            }
        }
        JvmParts found = this.parts.get();
        if (found != null) {
            out.addAll(found.adds().getCopied());
        }
        return out;
    }

    public void removeCopy(String id) throws IOException {
        JvmParts found = this.parts.get();
        if (found != null) {
            found.adds().removeCopy(id);
        }
    }

    public void revertAtNextStart(String id) throws IOException {
        Path jar = this.installed.findFolderJarOf(id);
        if (jar == null) {
            throw new IllegalStateException(id + " is not installed, so there is nothing to revert.");
        }
        String version = this.installed.find(id).map(ModManifest::version).orElseThrow(
                () -> new IllegalStateException("The running version of " + id + " is not known."));
        this.pending.revert(id, jar, version, System.currentTimeMillis());
    }
}
