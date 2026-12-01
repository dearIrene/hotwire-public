package dev.moon.hotwire.ui.panels;

import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Push;
import dev.moon.hotwire.ui.widgets.Sheet;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

abstract class JarSheet<P> extends Sheet {
    private final Runnable onChange;
    private boolean picked = true;
    private final Runnable onCancel;
    private @Nullable Path jar;
    private CompletableFuture<P> reading = new CompletableFuture<>();
    private @Nullable P preview;

    JarSheet(int width, Runnable onChange, Runnable onCancel) {
        super(width, onCancel);
        this.onChange = onChange;
        this.onCancel = onCancel;
    }

    @Override
    public boolean isReading() {
        return this.preview == null;
    }

    public void read(Path jar, CompletableFuture<P> dryRun) {
        this.read(jar, dryRun, true);
    }

    public void read(Path jar, CompletableFuture<P> dryRun, boolean picked) {
        this.picked = picked;
        this.jar = jar;
        this.reading = dryRun;
        this.preview = null;
        this.setRefused(false);
        this.title.set(Lang.get("hotwire.add.lead.reading") + this.getFileName()).ink(Palette.TEXT);
        this.setSub("");
        this.body.clear().with(Kit.dim(Lang.get("hotwire.panel.just_a_moment")));
        this.setButtons(null);
        this.show();
    }

    @Nullable P getPreview() {
        return this.preview;
    }

    protected String getFileName() {
        Path picked = this.jar;
        Path name = picked == null ? null : picked.getFileName();
        return name == null ? "" : name.toString();
    }

    protected void setButtons(@Nullable Push lead) {
        this.buttons.clear();
        if (this.picked) {
            this.buttons.with(Kit.push(Lang.get("hotwire.button.pick_another"), this.onChange)
                    .active(this.preview != null));
        }
        this.buttons.with(Kit.space());
        this.setLead(lead);
        if (lead != null) {
            this.buttons.with(lead);
        }
        this.buttons.with(Kit.push(Lang.get("hotwire.button.cancel"), this.onCancel));
    }

    protected abstract P makeFailed(Throwable cause);

    protected abstract void fill(P preview, Path jar);

    @Override
    public void step(float dt) {
        Path picked = this.jar;
        if (this.preview == null && picked != null && this.reading.isDone()) {
            P found;
            try {
                found = this.reading.join();
            } catch (RuntimeException e) {
                found = this.makeFailed(e.getCause() == null ? e : e.getCause());
            }
            this.preview = found;
            this.fill(found, picked);
        }
        super.step(dt);
    }
}
