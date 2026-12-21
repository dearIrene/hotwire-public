package dev.moon.hotwire.ui.pages;

import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Line;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Part;
import dev.moon.hotwire.ui.widgets.Push;
import dev.moon.hotwire.ui.widgets.Scroll;
import dev.moon.hotwire.update.PendingChange;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

public final class PendingPage {
    private static final DateTimeFormatter QUEUED_AT = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ROOT);

    public final Part part;
    private final Line list = Kit.column().gap(12);
    private final HistoryPage history;
    private final Scroll scroll;

    private final Part none = Kit.column(Kit.space(), Kit.row(Kit.space(),
            Kit.dim(Lang.get("hotwire.history.none")), Kit.space()), Kit.space()).grow(1);
    private final Push cleanUpAll;
    private final Push closeGame;

    private List<PendingChange> waiting = List.of();
    private List<PendingChange> changes = List.of();

    private final Set<Kind> opened = EnumSet.allOf(Kind.class);
    private final Consumer<PendingChange> onAct;

    private final Consumer<String> onCleanUp;
    private final Function<String, Canvas.@Nullable Image> icons;
    private final ZoneId zone;

    public PendingPage(Consumer<PendingChange> onAct, Consumer<String> onCleanUp,
            Function<String, Canvas.@Nullable Image> icons, ZoneId zone, Consumer<List<PendingChange>> onClose,
            HistoryPage history) {
        this.history = history;
        this.onAct = onAct;
        this.onCleanUp = onCleanUp;
        this.icons = icons;
        this.zone = zone;
        this.cleanUpAll = Kit.push(Lang.get("hotwire.pending.clean_up_all"), () -> onCleanUp.accept(""));
        this.closeGame = Kit.lead(Lang.get("hotwire.pending.close_game"), () -> onClose.accept(this.waiting));

        this.scroll = Kit.scroll(Kit.column(this.list, history.list).gap(12)).runOn();
        this.part = Kit.column(Kit.row(Kit.text(Lang.get("hotwire.screen.history")).big(), Kit.space(),
                this.cleanUpAll), Kit.row(this.closeGame, Kit.space()), this.scroll, this.none).pad(12, 10).gap(10);
    }

    public void showEmpty() {
        boolean empty = this.changes.isEmpty() && this.history.isEmpty();
        this.none.show(empty);
        this.scroll.show(!empty);
    }

    public void set(List<PendingChange> changes) {
        this.changes = List.copyOf(changes);
        this.list.clear();
        this.showEmpty();
        for (Kind kind : Kind.values()) {
            List<PendingChange> ofKind = changes.stream().filter(kind.type::isInstance).toList();
            if (!ofKind.isEmpty()) {
                boolean shown = !kind.folded || this.opened.contains(kind);
                Line head = Kit.row(Kit.text(Lang.get(kind.label), Palette.TEXT),
                        Kit.text(String.valueOf(ofKind.size()), Palette.ON), Kit.rule().grow(1)).gap(6);
                if (kind.folded) {
                    head.with(Kit.dim(Lang.get(shown ? "hotwire.pending.hide" : "hotwire.pending.show")))
                            .press((button, modifiers) -> this.toggle(kind));
                }
                this.list.with(head);
                if (shown) {
                    ofKind.forEach(this::addRow);
                }
            }
        }
        this.cleanUpAll.show(changes.stream().anyMatch(PendingChange.Revertable.class::isInstance));
        this.waiting = changes.stream().filter(change -> change instanceof PendingChange.Update
                || change instanceof PendingChange.OffAtStart).toList();
        this.closeGame.show(!this.waiting.isEmpty());
    }

    private void toggle(Kind kind) {
        if (!this.opened.remove(kind)) {
            this.opened.add(kind);
        }
        this.set(this.changes);
    }

    private enum Kind {
        UPDATES(PendingChange.Update.class, "hotwire.pending.kind.updates", false),
        OFF(PendingChange.OffAtStart.class, "hotwire.pending.kind.off", false),
        ADDED(PendingChange.Copied.class, "hotwire.pending.kind.added", true),
        EARLIER(PendingChange.Revertable.class, "hotwire.pending.kind.earlier", true);

        private final Class<? extends PendingChange> type;
        private final String label;
        private final boolean folded;

        Kind(Class<? extends PendingChange> type, String label, boolean folded) {
            this.type = type;
            this.label = label;
            this.folded = folded;
        }
    }

    private void addRow(PendingChange change) {
        Line words = Kit.column(Kit.text(change.name())).gap(3);
        this.describe(change, words);
        words.grow(1);
        Line row = Kit.row(Kit.picture(() -> this.icons.apply(change.modId()), change.name(), 16), words).gap(8);
        if (change instanceof PendingChange.Revertable back) {
            row.with(Kit.push(Lang.get("hotwire.pending.clean_up"), () -> this.onCleanUp.accept(back.modId())));
        }
        this.list.with(row.with(Kit.push(findLabel(change), () -> this.onAct.accept(change))));
    }

    private static String findLabel(PendingChange change) {
        return switch (change) {
            case PendingChange.Update update -> Lang.get("hotwire.button.cancel");
            case PendingChange.Copied copied -> Lang.get("hotwire.pending.undo");
            case PendingChange.OffAtStart off -> Lang.get("hotwire.pending.undo");
            case PendingChange.Revertable back -> Lang.get("hotwire.pending.revert", back.oldVersion());
        };
    }

    private void describe(PendingChange change, Line words) {
        String queued = change instanceof PendingChange.Update update && update.queuedAtMillis() != 0
                ? Lang.get("hotwire.pending.queued", QUEUED_AT.format(Instant.ofEpochMilli(update.queuedAtMillis())
                        .atZone(this.zone))) : "";
        words.with(Kit.dim(describeAtClose(change) + queued).wrap());
        if (change instanceof PendingChange.Update update && !update.reason().isEmpty()) {
            words.with(Kit.text(Lang.get("hotwire.pending.close_failed", update.reason()), Palette.BAD).wrap());
        }
    }

    public static String describeAtClose(PendingChange change) {
        return switch (change) {
            case PendingChange.Update update -> update.oldJar().isEmpty()
                    ? Lang.get("hotwire.pending.update", update.newJar())
                    : Lang.get("hotwire.pending.update_replacing", update.newJar(), update.oldJar());
            case PendingChange.Copied copied -> Lang.get("hotwire.pending.copied", copied.jar());
            case PendingChange.OffAtStart off -> Lang.get("hotwire.pending.off_at_start");
            case PendingChange.Revertable back -> Lang.get("hotwire.pending.revertable", back.oldVersion());
        };
    }

    public float getScrolled() {
        return this.scroll.getScrolled();
    }

    public void resumeAt(float at) {
        this.scroll.scrollTo(at);
    }
}
