package dev.moon.hotwire.ui.widgets;

import java.util.List;
import org.jspecify.annotations.Nullable;

public final class Popup extends Element {
    public record Item(String label, int ink, @Nullable Runnable action, @Nullable String icon) {
        public Item(String label, int ink, @Nullable Runnable action) {
            this(label, ink, action, null);
        }

        public Item icon(String name) {
            String words = this.label.startsWith(TICK) ? this.label.substring(TICK.length()) : this.label;
            return new Item(words, this.ink, this.action, name);
        }
    }

    public static Item tick(String label, boolean ticked, @Nullable Runnable action) {
        return new Item((ticked ? TICK : "") + label, ticked ? Palette.TEXT : Palette.DIM, action);
    }

    private static final int ITEM = 16;
    private static final int ICON = 9;
    private static final int ICON_GAP = 5;
    public static final String TICK = "- ";

    public static final Item SEPARATOR = new Item("", 0, null);
    private static final int MOST_ROWS = 12;

    private boolean whole;

    private static final int BEATS = 5;
    private static final int PAD = 8;

    private final EasedValue shown = EasedValue.ofSpeed(18);
    private final EasedValue markAt = EasedValue.ofSpeed(24);
    private final EasedValue markShown = EasedValue.ofSpeed(16);

    private final EasedValue squish = EasedValue.ofSpeed(25);
    private int pressedRow = -1;
    private int squishRow = -1;
    private double lastX;
    private double lastY;
    private List<Item> items = List.of();
    private boolean wanted;
    private long openedAt;

    private int atX;
    private int atY;

    private int besideX = -1;
    private @Nullable Element hungFrom;
    private int right;
    private int bottom;
    private boolean sized;

    private final EasedValue scrolled = EasedValue.ofSpeed(20);
    private float scrollTo;
    private int rows;

    public Popup() {
        this.setVisible(false);
    }

    public Popup whole() {
        this.whole = true;
        return this;
    }

    @SuppressWarnings("ReferenceEquality")
    public void openBelow(Element button, int right, int bottom, List<Item> items) {
        if (this.wanted && button == this.hungFrom) {
            this.whole = false;
            this.dismiss();
            return;
        }
        this.openAt(button.getX(), button.getY() + button.getHeight(), right, bottom, items);
        this.besideX = button.getX() + button.getWidth();
        this.hungFrom = button;
    }

    public void openAt(double x, double y, int right, int bottom, List<Item> items) {
        this.besideX = -1;
        this.hungFrom = null;
        boolean all = this.whole;
        this.whole = false;
        this.items = List.copyOf(items);
        this.atX = (int) x;
        this.atY = (int) y;
        this.right = right;
        this.bottom = bottom;
        this.sized = false;
        this.scrollTo = 0;
        this.scrolled.snap(0);
        this.rows = all ? this.items.size() : Math.min(this.items.size(), MOST_ROWS);
        this.wanted = true;
        this.openedAt = System.nanoTime();
        this.shown.snap(0);
        this.markShown.snap(0);
        this.pressedRow = -1;
        this.squish.snap(0);
        this.setVisible(true);
    }

    @Override
    @SuppressWarnings("ReferenceEquality")
    public boolean isHungFrom(@Nullable Element button) {
        return button != null && button == this.hungFrom;
    }

    @Override
    public boolean isOpenedSince(long nanos) {
        return this.wanted && this.openedAt - nanos >= 0;
    }

    @Override
    public boolean open() {
        return this.wanted && this.isVisible();
    }

    @Override
    public void dismiss() {
        this.wanted = false;
        this.pressedRow = -1;
        this.setHeld(false);
    }

    public boolean press(String label) {
        for (Item item : this.items) {
            if (this.wanted && item.label().equals(label) && item.action() != null) {
                this.dismiss();
                item.action().run();
                return true;
            }
        }
        return false;
    }

    @Override
    public void step(float dt) {
        this.shown.to(this.wanted ? 1 : 0);
        this.shown.step(dt);
        this.markAt.step(dt);
        this.markShown.step(dt);
        this.scrolled.to(this.scrollTo);
        this.scrolled.step(dt);
        this.squish.to(this.pressedRow >= 0 ? 1 : 0);
        this.squish.step(dt);
        if (!this.wanted && this.shown.getValue() <= 0.01f) {
            this.setVisible(false);
        }
    }

    private int findUnder() {
        double down = this.getPointerY() - this.getY() - 2;
        int item = (int) Math.floor((down + this.scrolled.getValue()) / ITEM);
        return this.isHovered() && down >= 0 && down < this.rows * ITEM && item < this.items.size() ? item : -1;
    }

    private int findWordsX(Item item) {
        return this.getX() + PAD + (item.icon() == null ? 0 : ICON + ICON_GAP);
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        if (!this.sized) {
            int width = this.items.stream().mapToInt(item -> canvas.measureText(item.label())
                    + (item.icon() == null ? 0 : ICON + ICON_GAP)).max().orElse(0) + 2 * PAD;

            width = Math.min(width, this.right);
            this.rows = Math.max(1, Math.min(this.rows, (this.bottom - 4) / ITEM));
            int height = this.rows * ITEM + 4;
            int left = this.atX + width > this.right && this.besideX >= 0 ? this.besideX - width : this.atX;
            this.setBounds(Math.max(0, Math.min(left, this.right - width)),
                    Math.max(0, Math.min(this.atY, this.bottom - height)), width, height);
            this.sized = true;
        }
        float open = this.shown.getValue();
        int x = this.getX();
        int y = this.getY();

        float originX = Math.clamp(this.atX, x, x + this.getWidth());
        float originY = Math.clamp(this.atY, y, y + this.getHeight());
        canvas.pushScale(0.8f + 0.2f * open, 0.6f + 0.4f * open, originX, originY);
        int far = x + this.getWidth();
        Palette.backing(canvas, x, y, far, y + this.getHeight(), alpha * open);
        Palette.outlinedFace(canvas, x, y, far, y + this.getHeight(), Palette.PANEL | 0xFF000000, alpha * open);
        Shapes.boxOutline(canvas, x, y, far - 1, y + this.getHeight() - 1,
                Colors.fade(Palette.outline(), alpha * open));
        int under = this.findUnder();
        boolean live = under >= 0 && this.items.get(under).action() != null;
        if (live && this.markShown.getValue() < 0.05f) {
            this.markAt.snap(under * ITEM);
        } else if (live) {
            this.markAt.to(under * ITEM);
        }
        this.markShown.to(live ? 1 : 0);
        float down = this.scrolled.getValue();

        canvas.pushClip(x + 1, y + 2, far - 1, y + 2 + this.rows * ITEM);
        float mark = y + 2 + this.markAt.getValue() - down;
        canvas.fill(x + 1, mark, far - 1, mark + ITEM, Colors.fade(Palette.PANEL_EDGE,
                alpha * open * this.markShown.getValue()));
        int top = (int) Math.floor(down / ITEM);
        for (int at = top; at <= top + this.rows && at < this.items.size(); at++) {
            Item item = this.items.get(at);
            int row = at - top;
            int words = this.findWordsX(item);

            float in = Math.clamp(open * 1.8f - Math.min(row, BEATS) * 0.14f, 0, 1);
            boolean held = at == this.squishRow;
            float rowY = y + 2 + at * ITEM - down;
            if (held) {
                float squeezed = 1 - this.squish.getValue() * 0.15f;
                canvas.pushScale(squeezed, words + canvas.measureText(item.label()) / 2f, rowY + ITEM / 2f);
            }
            if (item.equals(SEPARATOR)) {
                canvas.fill(x + PAD, rowY + ITEM / 2, far - PAD, rowY + ITEM / 2 + 1,
                        Colors.fade(Palette.PANEL_EDGE, alpha * in));
            } else {
                int ink = Colors.fade(item.action() == null ? Palette.FAINT : item.ink(), alpha * in);
                String icon = item.icon();
                if (icon != null) {
                    canvas.pushShift(-(1 - in) * 4, 0);
                    canvas.drawIcon(icon, x + PAD, Math.round(rowY) + (ITEM - ICON) / 2, ICON, ink);
                    canvas.popShift();
                }
                canvas.drawText(canvas.clip(item.label(), far - PAD - words), words - (1 - in) * 4,
                        rowY + (ITEM - 8) / 2f, ink);
            }
            if (held) {
                canvas.popScale();
            }
        }
        canvas.popClip();
        int more = this.items.size() - this.rows;
        if (more > 0) {
            int track = this.rows * ITEM;
            int thumb = Math.max(8, track * this.rows / this.items.size());
            float thumbTop = y + 2 + (track - thumb) * down / (more * ITEM);
            canvas.fill(far - 3, thumbTop, far - 1, thumbTop + thumb, Colors.fade(Palette.FAINT, alpha * open));
        }
        canvas.popScale();
    }

    @Override
    protected boolean onScroll(double amount) {
        this.scrollTo = Math.clamp(this.scrollTo - (float) amount * 3 * ITEM, 0,
                Math.max(0, this.items.size() - this.rows) * ITEM);
        return true;
    }

    @Override
    protected boolean onClick(double px, double py, int button) {
        int under = this.findUnder();
        if (button == 0 && under >= 0 && this.items.get(under).action() != null) {
            this.pressedRow = under;
            this.squishRow = under;
            this.setHeld(true);
            this.lastX = px;
            this.lastY = py;
        }
        return true;
    }

    @Override
    public boolean onDrag(double px, double py, int button) {
        if (this.pressedRow < 0) {
            return false;
        }
        this.dragWobble(px - this.lastX, py - this.lastY);
        this.lastX = px;
        this.lastY = py;
        return true;
    }

    @Override
    public boolean onRelease(double px, double py, int button) {
        int row = this.pressedRow;
        this.pressedRow = -1;
        this.setHeld(false);
        if (row < 0 || button != 0) {
            return false;
        }
        Runnable action = this.items.get(row).action();
        if (row == this.findUnder() && action != null) {
            Clicks.play();
            this.dismiss();
            action.run();
        }
        return true;
    }
}
