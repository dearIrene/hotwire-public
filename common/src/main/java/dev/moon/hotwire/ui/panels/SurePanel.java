package dev.moon.hotwire.ui.panels;

import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Sheet;
import dev.moon.hotwire.ui.widgets.Text;
import java.util.List;
import java.util.function.Consumer;

public final class SurePanel extends Sheet {
    private final Text line = Kit.text("", Palette.WARN).wrap();
    private final Text question = Kit.text("").wrap();
    private List<String> ids = List.of();

    @SuppressWarnings("this-escape")
    public SurePanel(Consumer<List<String>> onSure, Runnable cancel) {
        super(360, cancel);
        this.body.with(this.line, this.question);
        this.buttons.with(Kit.space());
        this.buttons.with(Kit.push(Lang.get("hotwire.button.cancel"), cancel));
        this.buttons.with(this.setLead(Kit.lead(Lang.get("hotwire.on.anyway"), () -> onSure.accept(this.ids))));
    }

    public void present(List<String> ids, String heading, String warning, String ask) {
        this.ids = List.copyOf(ids);
        this.title.set(heading);
        this.line.set(warning);
        this.question.set(ask);
        this.show();
    }
}
