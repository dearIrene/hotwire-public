package dev.moon.hotwire.ui.pages;

import dev.moon.hotwire.cache.CacheVersion;
import dev.moon.hotwire.ui.CacheFill;
import dev.moon.hotwire.ui.CacheHost;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.StoreCacheView;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Line;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Part;
import dev.moon.hotwire.ui.widgets.Push;
import dev.moon.hotwire.ui.widgets.Scroll;
import dev.moon.hotwire.ui.widgets.Text;
import dev.moon.hotwire.ui.widgets.TextField;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;

public final class CachePage {
    private static final int EXPAND_MEGABYTES = 256;

    private static final int EXPAND_STEP = 64;
    private static final int LARGE_MEGABYTES = 512;
    private static final int MOST_MEGABYTES = 1024;
    private static final int LEAST_MEGABYTES = 16;

    private static final long SURE_NANOS = 3_000_000_000L;
    private static final long LIST_NANOS = 1_000_000_000L;
    private static final String ALL = "";

    private static final String OLD_JARS = "old jars";

    private static final List<String> STORE_KINDS = List.of("search", "page", "versions", "picture");

    private record Row(String key, String name, long bytes, boolean inUse) {
    }

    public final Part part;
    private final CacheHost caches;
    private final Text once = Kit.text("", Palette.BAD).wrap();
    private final Text over = Kit.text("", Palette.WARN).wrap();
    private final Push expand;
    private final Push fill = Kit.lead(Lang.get("hotwire.cache.fill_button"), this::toggleFill);
    private final Text status = Kit.dim("");
    private final Text estimate = Kit.dim("");
    private final Line fillSection;
    private int expandTo = EXPAND_MEGABYTES;
    private final Limit switchLimit;
    private final Limit storeLimit;
    private final Section switches;
    private final Section store;
    private final Scroll scroll;

    private @Nullable String asked;
    private long askedAt;
    private long listedAt;
    private long now;

    public CachePage(CacheHost caches) {
        this.caches = caches;
        StoreCacheView store = caches.getStoreCache();
        this.expand = Kit.push(Lang.get("hotwire.cache.limit_expand", EXPAND_MEGABYTES),
                () -> caches.setCacheLimit(this.expandTo));
        this.switchLimit = new Limit("hotwire.advanced.cache_limit", "hotwire.cache.limit",
                () -> findMegabytes(caches.getCacheFill()), caches::setCacheLimit);
        this.storeLimit = new Limit("hotwire.advanced.store_limit", "hotwire.cache.store_limit", store::getLimit,
                store::setLimit);

        this.fillSection = Kit.column(
                Kit.text(Lang.get("hotwire.cache.fill_title")).big(),
                Kit.text(Lang.get("hotwire.cache.fill_explains")).wrap(),
                Kit.dim(Lang.get("hotwire.cache.fill_playing")).wrap(), this.once, this.over,
                Kit.row(this.fill, this.expand, this.status, Kit.space()).gap(8),
                Kit.cells(this::findPart), this.estimate).gap(8);
        this.switches = new Section(false, Lang.get("hotwire.cache.manage_title"), this.switchLimit);
        this.store = new Section(true, Lang.get("hotwire.cache.store_title"), this.storeLimit);
        this.scroll = Kit.scroll(Kit.column(this.fillSection, this.switches.part, this.store.part).gap(18)).runOn();

        this.part = Kit.column(Kit.text(Lang.get("hotwire.cache.title")).big(),
                this.scroll.grow(1)).pad(12, 10).gap(8);
    }

    public float getScrolled() {
        return this.scroll.getScrolled();
    }

    public void resumeAt(float at) {
        this.scroll.scrollTo(at);
    }

    private static int findMegabytes(@Nullable CacheFill fill) {
        return fill == null || fill.limitBytes() <= 0 ? 0 : (int) (fill.limitBytes() >> 20);
    }

    private double findPart() {
        CacheFill fill = this.caches.getCacheFill();
        return fill == null || fill.of() == 0 ? 0 : fill.done() / (double) fill.of();
    }

    private void toggleFill() {
        CacheFill fill = this.caches.getCacheFill();
        if (fill != null && !fill.isFull()) {
            this.caches.fillCache(!fill.running());
        }
    }

    public void refresh(long nowNanos) {
        this.now = nowNanos;
        CacheFill fill = this.caches.getCacheFill();
        boolean outdated = fill != null && fill.outdated();
        this.once.set(Lang.get(outdated ? "hotwire.cache.outdated" : "hotwire.cache.fill_once"))
                .ink(outdated ? Palette.WARN : Palette.BAD);
        boolean isOver = fill != null && fill.isOverLimit();
        if (fill != null && isOver) {
            this.over.set(Lang.get("hotwire.cache.limit_over", CacheFill.describeBytes(Math.max(
                    fill.estimatedBytes(), fill.folderBytes())), CacheFill.describeBytes(fill.limitBytes())));
        }
        this.over.show(isOver);

        if (fill != null && isOver) {
            long needed = Math.max(fill.estimatedBytes(), fill.folderBytes());
            int megabytes = (int) Math.min(MOST_MEGABYTES, (needed + (1 << 20) - 1) >> 20);
            this.expandTo = Math.min(MOST_MEGABYTES, Math.max(EXPAND_MEGABYTES,
                    (megabytes + EXPAND_STEP - 1) / EXPAND_STEP * EXPAND_STEP));
            this.expand.label(Lang.get("hotwire.cache.limit_expand", this.expandTo));
        }
        this.expand.show(fill != null && isOver && fill.limitBytes() < (long) this.expandTo << 20);
        this.fill.show(fill != null);
        if (fill != null) {
            this.showFill(fill);
        }
        if (this.asked != null && nowNanos - this.askedAt > SURE_NANOS) {
            this.asked = null;
            this.listedAt = 0;
        }
        if (this.listedAt == 0 || nowNanos - this.listedAt > LIST_NANOS) {
            this.listedAt = nowNanos;
            this.switches.fill();
            this.store.fill();
        }
        this.switchLimit.refresh();
        this.storeLimit.refresh();
    }

    private void showFill(CacheFill fill) {
        String label = "hotwire.cache.fill_button";
        if (fill.isFull()) {
            label = "hotwire.cache.filled_button";
        } else if (fill.running()) {
            label = "hotwire.cache.pause_button";
        } else if (fill.outdated()) {
            label = "hotwire.cache.refill_button";
        } else if (fill.done() > 0) {
            label = "hotwire.cache.resume_button";
        }
        this.fill.label(Lang.get(label)).active(!fill.isFull());
        String left = fill.millisLeft() < 0 || fill.isFull() ? ""
                : Lang.get("hotwire.cache.fill_left", CacheFill.describeMillis(fill.millisLeft()));

        String status = fill.isFull() ? Lang.get("hotwire.cache.fill_full",
                CacheFill.describeBytes(fill.folderBytes())) : Lang.get("hotwire.cache.fill_progress",
                Math.round(this.findPart() * 100), left, CacheFill.describeBytes(fill.savedBytes()));
        this.status.set(fill.running() || fill.done() > 0 ? status : "");
        this.estimate.set(fill.estimatedBytes() < 0 ? Lang.get("hotwire.cache.fill_size_pending")
                : Lang.get("hotwire.cache.fill_size", CacheFill.describeBytes(fill.estimatedBytes())))
                .show(!fill.isFull());
    }

    private static String findAsk(boolean store, String key) {
        return (store ? "store:" : "switch:") + key;
    }

    private void clear(boolean store, String key) {
        String ask = findAsk(store, key);
        if (!ask.equals(this.asked)) {
            this.asked = ask;
            this.askedAt = this.now;
        } else if (store) {
            this.caches.getStoreCache().clear(key.equals(ALL) ? null : key);
            this.asked = null;
        } else if (key.equals(OLD_JARS)) {
            this.caches.clearOldJars();
            this.asked = null;
        } else {
            this.caches.clearCache(key.equals(ALL) ? null : key);
            this.asked = null;
        }
        this.switches.fill();
        this.store.fill();
    }

    private final class Section {
        private final boolean store;
        private final Part part;
        private final Line list = Kit.column().gap(4);
        private final Text total = Kit.dim("");
        private final Push clearAll;

        private @Nullable List<Row> listed;
        private @Nullable String listedAsked;

        Section(boolean store, String title, Limit limit) {
            this.store = store;
            this.clearAll = Kit.push(Lang.get("hotwire.cache.clear_all"), () -> CachePage.this.clear(store, ALL));
            this.part = Kit.column(Kit.row(Kit.text(title), Kit.rule().grow(1), this.total, this.clearAll).gap(8)
                    .cross(Line.Cross.CENTER), this.list, limit.part).gap(8);
        }

        private List<Row> find() {
            List<Row> found = new ArrayList<>();
            CacheHost caches = CachePage.this.caches;
            if (this.store) {
                Map<String, Long> sizes = caches.getStoreCache().getSizes();
                for (String kind : STORE_KINDS) {
                    long bytes = sizes.getOrDefault(kind, 0L);
                    if (bytes > 0) {
                        found.add(new Row(kind, Lang.get("hotwire.cache.store." + kind), bytes, false));
                    }
                }
                return found;
            }
            for (CacheVersion one : caches.getCacheVersions()) {
                found.add(new Row(one.version(), one.current() ? Lang.get("hotwire.cache.version_current",
                        one.version()) : one.version(), one.bytes(), one.inUse()));
            }
            if (caches.getOldJarsBytes() > 0) {
                found.add(new Row(OLD_JARS, Lang.get("hotwire.cache.old_jars"), caches.getOldJarsBytes(), false));
            }
            return found;
        }

        void fill() {
            List<Row> found = this.find();
            String asked = CachePage.this.asked;
            if (found.equals(this.listed) && Objects.equals(asked, this.listedAsked)) {
                return;
            }
            this.listed = found;
            this.listedAsked = asked;
            this.list.clear();
            if (found.isEmpty()) {
                this.list.with(Kit.dim(Lang.get("hotwire.cache.none")));
            }
            for (Row row : found) {
                Part end = row.inUse() ? Kit.dim(Lang.get("hotwire.cache.version_in_use"))
                        : Kit.push(Lang.get(findAsk(this.store, row.key()).equals(asked) ? "hotwire.cache.clear_sure"
                                : "hotwire.cache.clear_one"), () -> CachePage.this.clear(this.store, row.key()));
                this.list.with(Kit.row(Kit.text(row.name()), Kit.space(),
                        Kit.dim(CacheFill.describeBytes(row.bytes())), end).gap(10));
            }

            List<Row> cleared = found.stream().filter(row -> !row.key().equals(OLD_JARS)).toList();
            this.total.set(Lang.get("hotwire.cache.total", CacheFill.describeBytes(cleared.stream()
                    .mapToLong(Row::bytes).sum()))).show(!cleared.isEmpty());
            this.clearAll.label(Lang.get(findAsk(this.store, ALL).equals(asked) ? "hotwire.cache.clear_sure"
                    : "hotwire.cache.clear_all")).show(!cleared.isEmpty());
        }
    }

    private static final class Limit {
        private final Part part;
        private final TextField field;
        private final Text note = Kit.dim("").wrap();
        private final String noteKey;
        private final IntSupplier limit;

        Limit(String labelKey, String noteKey, IntSupplier limit, IntConsumer onLimit) {
            this.noteKey = noteKey;
            this.limit = limit;

            this.field = new TextField("", this::holdToMost, () -> {
                int megabytes = findTyped(this.getTyped());
                if (megabytes > 0) {
                    onLimit.accept(Math.max(LEAST_MEGABYTES, megabytes));
                }
                this.stop();
            }, this::stop);
            this.field.acceptOnly(Character::isDigit);
            this.field.typeOnlyOnceClicked();
            this.field.setInk(Limit::findInk);
            this.part = Kit.row(Kit.column(Kit.text(Lang.get(labelKey)), this.note).gap(3).grow(1),
                    Kit.fit(this.field).width(56).height(Push.HEIGHT),
                    Kit.dim(Lang.get("hotwire.cache.limit_unit"))).gap(6);
        }

        private String getTyped() {
            return this.field.getText();
        }

        private void stop() {
            this.field.stopTyping();
        }

        void refresh() {
            this.note.set(Lang.get(this.field.isTyping() ? "hotwire.cache.limit_set" : this.noteKey));
            int megabytes = this.limit.getAsInt();
            String text = megabytes <= 0 ? "" : Integer.toString(megabytes);
            if (!this.field.isTyping() && !text.equals(this.field.getText())) {
                this.field.setText(text);
            }
        }

        private void holdToMost(String text) {
            if (findTyped(text) > MOST_MEGABYTES) {
                this.field.setText(Integer.toString(MOST_MEGABYTES));
            }
        }

        private static int findTyped(String text) {
            if (text.isEmpty()) {
                return 0;
            }
            return text.length() > 5 ? Integer.MAX_VALUE : Integer.parseInt(text);
        }

        private static int findInk(String text) {
            int megabytes = findTyped(text);
            if (megabytes > MOST_MEGABYTES) {
                return Palette.BAD;
            }
            return megabytes > LARGE_MEGABYTES ? Palette.WARN : Palette.TEXT;
        }
    }
}
