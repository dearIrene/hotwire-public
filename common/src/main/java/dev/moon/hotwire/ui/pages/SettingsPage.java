package dev.moon.hotwire.ui.pages;

import dev.moon.hotwire.config.SettingOption;
import dev.moon.hotwire.config.SettingsSection;
import dev.moon.hotwire.telemetry.ProblemSender;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Line;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Part;
import dev.moon.hotwire.ui.widgets.Scroll;
import dev.moon.hotwire.ui.widgets.Tabs;
import dev.moon.hotwire.ui.widgets.TextField;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;
import org.jspecify.annotations.Nullable;

public final class SettingsPage {
    public static final String PRIVACY = "hotwire:privacy";

    private static final int WIDE = 380;
    public static final String DISCORD = "https://discord.gg/NR5cSrvSDA";

    public final Part part;
    public final TextField search;
    private final ObjIntConsumer<String> onChoose;
    private final Line body = Kit.column().gap(14);
    private final Scroll scroll = Kit.scroll(this.body).runOn();

    private final Map<String, Tabs> bars = new HashMap<>();
    private List<SettingsSection> sections = List.of();
    private @Nullable String found;

    public SettingsPage(ObjIntConsumer<String> onChoose, Consumer<String> openLink, Runnable onEscape) {
        this.onChoose = onChoose;
        this.search = new TextField(Lang.get("hotwire.screen.search"), text -> this.fill(), () -> { }, onEscape)
                .clearable().typeToFocus();

        Line header = Kit.row(Kit.row(Kit.text(Lang.get("hotwire.screen.advanced_short")).big(),
                makeDiscordLine(openLink).spare(), Kit.space(),
                Kit.fit(this.search).width(80).height(20).grow(4).most(160)).gap(8).cross(Line.Cross.END).grow(1),
                new Part().width(Scroll.GUTTER)).cross(Line.Cross.END);
        this.scroll.glowTo(() -> header.getY() + header.getHeight());
        this.part = Kit.column(header, this.scroll).pad(12, 10).gap(8);
    }

    private static Part makeDiscordLine(Consumer<String> openLink) {
        return Kit.row(Kit.dim(Lang.get("hotwire.settings.question")), Kit.row(Kit.text(
                Lang.get("hotwire.settings.discord"), Palette.ACCENT)).press((button, modifiers) ->
                openLink.accept(DISCORD)), Kit.space(),

                ProblemSender.isOffered() ? Kit.row(Kit.text(Lang.get("hotwire.problems.policy"), Palette.ACCENT))
                        .press((button, modifiers) -> openLink.accept(PRIVACY)) : Kit.space()).gap(4);
    }

    public void set(List<SettingsSection> sections) {
        this.sections = List.copyOf(sections);
        this.fill();
    }

    public void find(String words) {
        this.found = words;
        this.search.setText(words);
        this.fill();
    }

    public void dropFound() {
        if (this.found != null && this.found.equals(this.search.getText())) {
            this.search.setText("");
            this.fill();
        }
        this.found = null;
    }

    public void scrollToEnd() {
        this.scroll.scrollToEnd();
    }

    private void fill() {
        String sought = this.search.getText().toLowerCase(Locale.ROOT);
        this.body.clear();
        for (SettingsSection section : this.sections) {
            List<SettingOption> options = section.options().stream().filter(option -> holds(option, sought))
                    .toList();
            if (options.isEmpty()) {
                continue;
            }
            Line block = Kit.column(Kit.row(Kit.text(section.title()), Kit.rule().grow(1)).gap(6)).gap(10);
            if (!section.note().isEmpty()) {
                block.with(Kit.column(Kit.text(section.note(), findInk(section.tone())).wrap()).width(WIDE));
            }
            for (SettingOption option : options) {
                Tabs bar = this.bars.computeIfAbsent(option.id(), id -> this.makeBar(option));
                bar.choose(option.chosen());
                boolean enabled = section.enabled() && option.enabled();
                for (int choice = 0; choice < option.choices().size(); choice++) {
                    bar.setActive(choice, enabled);
                }

                boolean named = options.size() > 1 || !option.label().equalsIgnoreCase(section.title());
                Line row = Kit.column().gap(4).cross(Line.Cross.START);
                if (named) {
                    row.with(Kit.text(option.label(), enabled ? Palette.TEXT : Palette.FAINT));
                }
                row.with(bar).with(Kit.dim(option.choices().get(option.chosen()).explains()).wrap());
                block.with(row.width(WIDE));
            }
            this.body.with(block);
        }
        if (!sought.isEmpty() && this.body.isEmpty()) {
            this.body.with(Kit.dim(Lang.get("hotwire.list.no_match", this.search.getText())));
        }
    }

    private Tabs makeBar(SettingOption option) {
        Tabs bar = Kit.tabs(Tabs.Look.BOX, choice -> this.onChoose.accept(option.id(), choice));
        option.choices().forEach(choice -> bar.tab(choice.label()));
        return bar;
    }

    private static boolean holds(SettingOption option, String sought) {
        return option.label().toLowerCase(Locale.ROOT).contains(sought) || option.choices().stream().anyMatch(
                choice -> (choice.label() + " " + choice.explains()).toLowerCase(Locale.ROOT).contains(sought));
    }

    private static int findInk(SettingsSection.Tone tone) {
        return switch (tone) {
            case PLAIN -> Palette.DIM;
            case WARN -> Palette.WARN;
            case GOOD -> Palette.GOOD;
        };
    }

    public float getScrolled() {
        return this.scroll.getScrolled();
    }

    public void resumeAt(float at) {
        this.scroll.scrollTo(at);
    }
}
