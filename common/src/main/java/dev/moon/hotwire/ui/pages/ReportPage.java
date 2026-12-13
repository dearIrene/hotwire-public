package dev.moon.hotwire.ui.pages;

import dev.moon.hotwire.store.OutdatedNotice;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.notices.Notice;
import dev.moon.hotwire.ui.notices.Notices;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Line;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Part;
import dev.moon.hotwire.ui.widgets.Text;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

public final class ReportPage {
    private static final int WIDE = 360;
    public final Part part;
    private final Text title = Kit.text(Lang.get("hotwire.report.page")).big();

    private final Text warning = Kit.text("", Palette.BAD).wrap().lines(4);
    private final Text where = Kit.text("", Palette.PATH).wrap();
    private final Line fileButtons;
    private final Line result;
    private final Supplier<@Nullable Path> file;
    private final Supplier<List<SessionReport>> session;
    private final Consumer<Path> reveal;

    private final Line sessionRows = Kit.column().gap(4);
    private final Line sessionBlock;
    private @Nullable Path shown;

    public ReportPage(Supplier<String> report, Runnable onShowFile, Consumer<String> openLink,
            Supplier<@Nullable Path> file, Consumer<String> onCopy, Supplier<List<SessionReport>> session,
            Consumer<Path> reveal) {
        this.file = file;
        this.session = session;
        this.reveal = reveal;
        this.sessionBlock = Kit.column(Kit.text(Lang.get("hotwire.report.session")), this.sessionRows).gap(6);
        this.fileButtons = Kit.row(Kit.lead(Lang.get("hotwire.report.show_file"), onShowFile),
                Kit.push(Lang.get("hotwire.report.copy_path"), () -> {
                    Path zip = this.shown;
                    if (zip != null) {
                        onCopy.accept(zip.toAbsolutePath().toString());
                        Notices.show(Notice.ofOn(Lang.get("hotwire.report.path_copied"), ""));
                    }
                }), Kit.space()).gap(8);
        this.result = Kit.column(this.warning, this.where, this.fileButtons,
                Kit.text(Lang.get("hotwire.report.send")).wrap(), Kit.dim(Lang.get("hotwire.report.holds")).wrap())
                .gap(8);
        this.result.show(false);
        Part block = Kit.column(this.title, Kit.dim(Lang.get("hotwire.report.about")).wrap(),
                Kit.row(Kit.push(Lang.get("hotwire.report.make"), () -> this.show(Lang.get("hotwire.report.title"),
                        report.get(), "")), Kit.push(Lang.get("hotwire.report.discord"),
                        () -> openLink.accept(SettingsPage.DISCORD)), Kit.space()).gap(8), this.result,
                this.sessionBlock).gap(10).width(WIDE);
        this.refreshSession();

        this.part = Kit.column(Kit.space(), Kit.row(Kit.space(), block, Kit.space()), Kit.space().grow(2))
                .pad(12, 10);
    }

    public void show(String title, String where, String warning) {
        this.title.set(title);
        this.where.set(where);
        String warned = OutdatedNotice.addTo(warning);
        this.warning.set(warned).show(!warned.isEmpty());

        Path zip = this.file.get();
        String named = zip == null ? "" : String.valueOf(zip.getFileName());
        this.shown = zip != null && where.contains(named) ? zip : null;
        this.fileButtons.show(this.shown != null);
        this.result.show(true);
        this.result.rise();
        this.refreshSession();
    }

    public void refreshSession() {
        List<SessionReport> made = this.session.get();
        List<Part> rows = new ArrayList<>();
        for (int i = made.size() - 1; i >= 0; i--) {
            SessionReport one = made.get(i);
            rows.add(Kit.row(Kit.dim(TIME.format(Instant.ofEpochMilli(one.at()))), Kit.text(one.title()),
                    Kit.space(), Kit.push(Lang.get("hotwire.report.session_show"), () -> this.reveal.accept(
                            one.file()))).gap(8));
        }
        this.sessionRows.clear().with(rows.toArray(Part[]::new));
        this.sessionBlock.show(!made.isEmpty());
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
}
