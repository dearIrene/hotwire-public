package dev.moon.hotwire.ui.panels;

import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Part;
import dev.moon.hotwire.ui.widgets.Sheet;

public final class SendProblemsPanel extends Sheet {
    @SuppressWarnings("this-escape")
    public SendProblemsPanel(Runnable yes, Runnable no, Runnable onPolicy, Runnable onContact) {
        super(420, null);
        this.title.set(Lang.get("hotwire.problems.title"));

        this.body.gap(4).with(
                Kit.text(Lang.get("hotwire.problems.why")).wrap(),
                new Part().height(6),
                Kit.text(Lang.get("hotwire.problems.ask"), Palette.ACCENT).wrap(),
                Kit.text(Lang.get("hotwire.problems.how")).wrap(),
                new Part().height(6),
                Kit.text(Lang.get("hotwire.problems.sent.title"), Palette.ACCENT).wrap(),
                Kit.dim(Lang.get("hotwire.problems.sent")).wrap(),
                new Part().height(6),
                Kit.text(Lang.get("hotwire.problems.never.title"), Palette.ACCENT).wrap(),
                Kit.dim(Lang.get("hotwire.problems.never")).wrap(),
                new Part().height(6),
                Kit.text(Lang.get("hotwire.problems.settings"), Palette.FAINT).wrap());
        this.buttons.with(Kit.push(Lang.get("hotwire.problems.policy"), () -> {
                    this.dismiss();
                    onPolicy.run();
                }),
                Kit.push(Lang.get("hotwire.problems.contact"), onContact), Kit.space(),
                Kit.push(Lang.get("hotwire.problems.no"), () -> {
                    this.dismiss();
                    no.run();
                }), this.setLead(Kit.lead(Lang.get("hotwire.problems.yes"), () -> {
                    this.dismiss();
                    yes.run();
                })));
    }

    public void present() {
        this.show();
    }
}
