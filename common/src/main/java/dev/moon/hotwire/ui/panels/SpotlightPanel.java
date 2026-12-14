package dev.moon.hotwire.ui.panels;

import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.Colors;
import dev.moon.hotwire.ui.widgets.EasedValue;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Line;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Part;
import dev.moon.hotwire.ui.widgets.Push;
import dev.moon.hotwire.ui.widgets.Sheet;
import dev.moon.hotwire.ui.widgets.Text;
import dev.moon.hotwire.ui.widgets.TextField;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

public final class SpotlightPanel extends Sheet {
    private static final int MOST = 8;
    private static final int ROW = 16;
    private static final int ICON = 10;

    public record Hit(String name, String kind, String icon, Supplier<Canvas.@Nullable Image> image, Runnable open) {
    }

    private final Supplier<List<Hit>> everything;
    private final TextField field;
    private final Line list = Kit.column().cross(Line.Cross.STRETCH);
    private List<Hit> found = List.of();

    @SuppressWarnings("this-escape")
    public SpotlightPanel(Supplier<List<Hit>> everything) {
        super(300, null);
        this.everything = everything;
        this.field = new TextField(Lang.get("hotwire.spotlight.hint"), typed -> this.fill(), this::openFirst,
                this::dismiss);

        this.compact();
        this.body.gap(4).cross(Line.Cross.STRETCH).with(Kit.fit(this.field).height(Push.HEIGHT), this.list);
    }

    public void present() {
        this.field.setText("");
        this.field.startTyping();
        this.fill();
        this.show();
    }

    private void fill() {
        String sought = this.field.getText().strip().toLowerCase(Locale.ROOT);

        this.found = this.everything.get().stream()
                .filter(hit -> hit.name().toLowerCase(Locale.ROOT).contains(sought))
                .sorted(Comparator.comparingInt(hit -> hit.name().toLowerCase(Locale.ROOT).startsWith(sought) ? 0 : 1))
                .limit(MOST).toList();
        this.list.clear();
        for (int at = 0; at < this.found.size(); at++) {
            this.list.with(new Result(this.found.get(at), at == 0));
        }
        if (this.found.isEmpty()) {
            this.list.with(Kit.dim(Lang.get("hotwire.list.no_match", this.field.getText())));
        }
    }

    private void openFirst() {
        if (!this.found.isEmpty()) {
            this.go(this.found.getFirst());
        }
    }

    private void go(Hit hit) {
        this.dismiss();
        hit.open().run();
    }

    private final class Result extends Part {
        private final Hit hit;
        private final boolean first;
        private final EasedValue hover = EasedValue.ofSpeed(15);

        Result(Hit hit, boolean first) {
            this.hit = hit;
            this.first = first;
            this.press((button, modifiers) -> {
                if (button == 0) {
                    SpotlightPanel.this.go(hit);
                }
            });
        }

        @Override
        public void measure(Canvas canvas, int room) {
            this.hugWidth = room;
            this.hugHeight = ROW;
        }

        @Override
        public void step(float dt) {
            this.hover.to(this.isHovered() ? 1 : 0);
            this.hover.step(dt);
        }

        @Override
        protected void paint(Canvas canvas, float alpha) {
            int x = this.getX();
            int y = this.getY();
            int right = x + this.getWidth();
            float lit = Math.max(this.hover.getValue(), this.first ? 0.5f : 0);
            canvas.fill(x, y, right, y + ROW, Colors.fade(Palette.HAIRLINE, alpha * lit));
            canvas.fill(x, y, x + 2, y + ROW, Colors.fade(Palette.ACCENT, alpha * lit));
            int iconY = y + (ROW - ICON) / 2;
            Canvas.Image picture = this.hit.image().get();
            if (picture == null || !canvas.drawImage(picture, x + 6, iconY, ICON, ICON, alpha)) {
                canvas.drawIcon(this.hit.icon(), x + 6, iconY, ICON, Colors.fade(Palette.DIM, alpha));
            }
            int textY = y + (ROW - Text.HEIGHT) / 2;
            int kindWide = canvas.measureText(this.hit.kind());
            canvas.drawText(this.hit.kind(), right - 6 - kindWide, textY, Colors.fade(Palette.FAINT, alpha));
            int textX = x + 6 + ICON + 6;
            canvas.drawText(canvas.clip(this.hit.name(), right - 12 - kindWide - textX), textX, textY,
                    Colors.fade(Colors.mix(Palette.DIM, Palette.TEXT, lit), alpha));
        }
    }
}
