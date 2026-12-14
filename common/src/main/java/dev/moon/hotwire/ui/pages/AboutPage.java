package dev.moon.hotwire.ui.pages;

import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.GlowTitle;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Line;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Part;
import java.util.function.Consumer;

public final class AboutPage {
    private static final int WIDE = 360;
    private static final String SOURCE = "https://github.com/moonshee/hotwire";
    private static final String MODRINTH = "https://modrinth.com/mod/irenehotwire";

    public final Part part;

    public AboutPage(String version, Consumer<String> openLink) {
        Part links = Kit.row(Kit.push(Lang.get("hotwire.about.source"), () -> openLink.accept(SOURCE)),
                Kit.push(Lang.get("hotwire.report.discord"), () -> openLink.accept(SettingsPage.DISCORD)),
                Kit.push(Lang.get("hotwire.about.modrinth"), () -> openLink.accept(MODRINTH)), Kit.space()).gap(8);
        Part block = Kit.column(Kit.dim(Lang.get("hotwire.about.what")).wrap(),
                section("hotwire.about.made_by", Kit.text(ModsPage.AUTHOR)),
                section("hotwire.about.thanks", Kit.text(Lang.get("hotwire.about.thanks_who"), Palette.FAINT).wrap()),
                section("hotwire.about.license", Kit.column(Kit.text(Lang.get("hotwire.about.license_name")),
                        Kit.dim(Lang.get("hotwire.about.copyright", ModsPage.AUTHOR))).gap(4)),
                section("hotwire.about.links", links))
                .gap(10).width(WIDE);

        this.part = Kit.column(Kit.space(), Kit.row(Kit.space(), new GlowTitle("Hotwire").scale(4), Kit.space()),
                new Part().height(8), Kit.row(Kit.space(), block, Kit.space()), Kit.space().grow(2),
                Kit.row(Kit.space(), Kit.text(version, Palette.FAINT), Kit.space())).pad(12, 10);
    }

    private static Part section(String title, Part body) {
        return Kit.column(Kit.row(Kit.text(Lang.get(title)), Kit.rule().grow(1)).gap(6).cross(Line.Cross.CENTER),
                body).gap(6).cross(Line.Cross.STRETCH);
    }
}
