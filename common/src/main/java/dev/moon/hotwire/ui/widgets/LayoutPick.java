package dev.moon.hotwire.ui.widgets;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class LayoutPick extends Part {
    private final boolean tiled;
    private final BooleanSupplier isGrid;

    private LayoutPick(boolean tiled, BooleanSupplier isGrid, Consumer<Boolean> setGrid) {
        this.tiled = tiled;
        this.isGrid = isGrid;
        this.width(Push.HEIGHT).height(Push.HEIGHT);
        this.press((button, modifiers) -> setGrid.accept(tiled));
    }

    public static Line both(BooleanSupplier isGrid, Consumer<Boolean> setGrid) {
        return Kit.row(new LayoutPick(false, isGrid, setGrid), new LayoutPick(true, isGrid, setGrid)).gap(2);
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        boolean chosen = this.isGrid.getAsBoolean() == this.tiled;
        int x = this.getX();
        int y = this.getY();
        int side = Push.HEIGHT;
        if (Palette.textured) {
            Palette.card(canvas, x, y, x + side, y + side, chosen ? 1 : this.getHoverGlow(), this.getHeldGlow(), alpha);
        } else {
            canvas.fill(x, y, x + side, y + side, Colors.fade(chosen || this.isHovered() ? Palette.TRACK
                    : Palette.HAIRLINE, alpha));
        }
        int ink = Colors.fade(chosen ? Palette.ON : Palette.DIM, alpha);
        for (int at = 0; at < (this.tiled ? 4 : 3); at++) {
            if (this.tiled) {
                int left = x + 5 + at % 2 * 6;
                int top = y + 5 + at / 2 * 6;
                canvas.fill(left, top, left + 4, top + 4, ink);
            } else {
                canvas.fill(x + 5, y + 5 + at * 4, x + side - 5, y + 7 + at * 4, ink);
            }
        }
    }
}
