package dev.moon.hotwire.ui.widgets;

import dev.moon.hotwire.seam.Games;
import java.lang.ref.WeakReference;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.ToIntFunction;
import org.jspecify.annotations.Nullable;

public final class TextField extends Element {
    public static final int ENTER = 257;
    public static final int ESCAPE = 256;
    public static final int BACKSPACE = 259;
    static final int DELETE = 261;
    static final int RIGHT = 262;
    static final int LEFT = 263;
    static final int HOME = 268;
    static final int END = 269;
    static final int KEY_A = 65;
    private static final int KEY_C = 67;
    private static final int KEY_V = 86;
    private static final int KEY_X = 88;
    static final int SHIFT = 1;
    static final int CONTROL = 2;
    private static final int SUPER = 8;

    static final int SHORTCUT = System.getProperty("os.name", "").startsWith("Mac") ? SUPER : CONTROL;
    private static final int FILL = 0xFF0E0B17;
    private static final int SELECTION = 0x80B48CFF;
    private static final float BLINK = 0.3f;
    private static final int CLEAR = 9;

    private final String hint;
    private @Nullable String shortHint;
    private final Consumer<String> onChange;
    private final Runnable onEnter;
    private final Runnable onEscape;

    private IntPredicate accepts = codePoint -> true;
    private ToIntFunction<String> ink = text -> Palette.TEXT;

    private boolean clickToType;
    private boolean clicked;
    private String text = "";
    private int cursor;
    private int anchor;
    private int scrolled;
    private float clock;

    private final EasedValue hover = EasedValue.ofSpeed(15);
    private final EasedValue clearShown = EasedValue.ofSpeed(20);
    private final EasedValue clearHover = EasedValue.ofSpeed(20);
    private boolean down;
    private boolean clearable;
    private boolean typeToFocus;
    private double dragX;
    private double dragY;
    private int caretFor = Integer.MIN_VALUE;

    private final EasedValue caretX = EasedValue.ofSpeed(15);
    private final EasedValue caretY = EasedValue.ofSpeed(15);
    private final EasedValue caretWide = EasedValue.ofSpeed(15);
    private final EasedValue caretTall = EasedValue.ofSpeed(15);
    private final EasedValue selectFrom = EasedValue.ofSpeed(15);
    private final EasedValue selectTo = EasedValue.ofSpeed(15);
    private boolean caretFresh = true;

    private static int presses;

    private static WeakReference<Element> lastPressed = new WeakReference<>(null);
    private int seenPresses;
    private boolean selectionFresh = true;

    private boolean selecting;
    private double placeAt = Double.NaN;
    private boolean placeExtends;
    private int textLeft;

    public TextField(String hint, Consumer<String> onChange, Runnable onEnter, Runnable onEscape) {
        this.hint = hint;
        this.onChange = onChange;
        this.onEnter = onEnter;
        this.onEscape = onEscape;
    }

    public TextField typeToFocus() {
        this.typeToFocus = true;
        return this;
    }

    public TextField shortHint(String hint) {
        this.shortHint = hint;
        return this;
    }

    public TextField clearable() {
        this.clearable = true;
        return this;
    }

    private int findClearLeft() {
        return this.getX() + this.getWidth() - CLEAR - 4;
    }

    private int findClearTop() {
        return this.getY() + (this.getHeight() - CLEAR) / 2;
    }

    private boolean isOnClear(double px, double py) {
        return this.clearable && !this.text.isEmpty() && px >= this.findClearLeft() - 1
                && px < this.findClearLeft() + CLEAR + 1 && py >= this.findClearTop() - 1
                && py < this.findClearTop() + CLEAR + 1;
    }

    public void acceptOnly(IntPredicate accepts) {
        this.accepts = accepts;
    }

    public void typeOnlyOnceClicked() {
        this.clickToType = true;
    }

    public static void notePress(@Nullable Element pressed) {
        presses++;
        lastPressed = new WeakReference<>(pressed);
    }

    public void startTyping() {
        this.clicked = true;
        this.clock = 0;
        this.seenPresses = presses;
    }

    public void stopTyping() {
        this.clicked = false;
    }

    public boolean isTyping() {
        return this.clicked || (this.isFocused() && !this.typeToFocus);
    }

    public void setInk(ToIntFunction<String> ink) {
        this.ink = ink;
    }

    public String getText() {
        return this.text;
    }

    public void setText(String text) {
        this.text = text;
        this.cursor = text.length();
        this.anchor = this.cursor;
    }

    @Override
    public void step(float dt) {
        this.clock += dt;
        if (this.seenPresses != presses) {
            this.seenPresses = presses;
            this.clicked &= lastPressed.get() == this;
        }
        this.hover.to(this.isHovered() || this.isTyping() ? 1 : 0);
        this.hover.step(dt);
        this.down &= this.isHovered();
        this.clearShown.to(this.text.isEmpty() ? 0 : 1);
        this.clearShown.step(dt);
        this.clearHover.to(this.isHovered() && this.isOnClear(this.getPointerX(), this.getPointerY()) ? 1 : 0);
        this.clearHover.step(dt);
        this.caretX.step(dt);
        this.caretY.step(dt);
        this.caretWide.step(dt);
        this.caretTall.step(dt);
        this.selectFrom.step(dt);
        this.selectTo.step(dt);
        super.step(dt);
    }

    @Override
    protected boolean onClick(double px, double py, int button, int modifiers) {
        if (button == 0 && this.isOnClear(px, py)) {
            Clicks.play();
            this.setText("");
            this.onChange.accept("");
            return true;
        }
        this.down = button == 0;
        this.setHeld(this.down);
        if (this.down) {
            this.selecting = true;
            this.placeAt = px;
            this.placeExtends = (modifiers & SHIFT) != 0;
        }
        this.dragX = px;
        this.dragY = py;
        this.clock = 0;
        this.clicked = true;
        return true;
    }

    @Override
    public boolean onTyped(int codePoint) {
        if (Character.isISOControl(codePoint) || codePoint == 0xA7 || (this.clickToType && !this.clicked)) {
            return false;
        }
        if (!this.accepts.test(codePoint)) {
            return true;
        }

        if (!this.clicked) {
            this.clicked = true;
            this.clock = 0;
        }
        this.replace(new String(Character.toChars(codePoint)));
        return true;
    }

    @Override
    public boolean onKey(int key, int modifiers) {
        if (this.clickToType && !this.clicked) {
            return false;
        }

        if (this.typeToFocus && !this.clicked && key != ENTER && key != ESCAPE) {
            return false;
        }
        boolean shift = (modifiers & SHIFT) != 0;
        boolean control = (modifiers & SHORTCUT) != 0;
        this.clock = 0;
        switch (key) {
            case ENTER -> {
                this.clicked = false;
                this.onEnter.run();
            }
            case ESCAPE -> {
                this.clicked = false;
                this.onEscape.run();
            }
            case BACKSPACE -> this.erase(-1, control);
            case DELETE -> this.erase(1, control);
            case LEFT -> this.move(control ? this.findWordEdge(-1) : this.stepFrom(this.cursor, -1), shift);
            case RIGHT -> this.move(control ? this.findWordEdge(1) : this.stepFrom(this.cursor, 1), shift);
            case HOME -> this.move(0, shift);
            case END -> this.move(this.text.length(), shift);
            case KEY_A -> {
                if (!control) {
                    return false;
                }
                this.anchor = 0;
                this.cursor = this.text.length();
            }

            case KEY_C, KEY_X -> {
                if (!control) {
                    return false;
                }
                if (this.cursor != this.anchor) {
                    Games.getNow().copyToClipboard(this.findSelected());
                    if (key == KEY_X) {
                        this.replace("");
                    }
                }
            }
            case KEY_V -> {
                if (!control) {
                    return false;
                }
                this.insertPasted(Games.getNow().readClipboard());
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private void move(int to, boolean extend) {
        this.cursor = Math.max(0, Math.min(this.text.length(), to));
        if (!extend) {
            this.anchor = this.cursor;
        }
    }

    private int stepFrom(int from, int direction) {
        if (direction < 0) {
            return from > 0 ? this.text.offsetByCodePoints(from, -1) : 0;
        }
        return from < this.text.length() ? this.text.offsetByCodePoints(from, 1) : from;
    }

    private int findWordEdge(int direction) {
        int at = this.cursor;
        if (direction < 0) {
            while (at > 0 && this.text.charAt(at - 1) == ' ') {
                at--;
            }
            while (at > 0 && this.text.charAt(at - 1) != ' ') {
                at--;
            }
        } else {
            while (at < this.text.length() && this.text.charAt(at) == ' ') {
                at++;
            }
            while (at < this.text.length() && this.text.charAt(at) != ' ') {
                at++;
            }
        }
        return at;
    }

    private String findSelected() {
        return this.text.substring(Math.min(this.cursor, this.anchor), Math.max(this.cursor, this.anchor));
    }

    private void insertPasted(String clipboard) {
        StringBuilder typed = new StringBuilder();
        clipboard.codePoints().filter(point -> !Character.isISOControl(point) && point != 0xA7)
                .filter(this.accepts).forEach(typed::appendCodePoint);
        if (!typed.isEmpty()) {
            this.replace(typed.toString());
        }
    }

    private void erase(int direction, boolean wholeWord) {
        if (this.cursor == this.anchor) {
            this.anchor = wholeWord ? this.findWordEdge(direction) : this.stepFrom(this.cursor, direction);
        }
        this.replace("");
    }

    private void replace(String with) {
        int from = Math.min(this.cursor, this.anchor);
        int to = Math.max(this.cursor, this.anchor);
        String next = this.text.substring(0, from) + with + this.text.substring(to);
        this.cursor = from + with.length();
        this.anchor = this.cursor;
        if (!next.equals(this.text)) {
            this.text = next;
            this.onChange.accept(next);
        }
    }

    @Override
    public boolean onDrag(double px, double py, int button) {
        if (!this.selecting) {
            return false;
        }

        if (this.down) {
            this.dragWobble(px - this.dragX, py - this.dragY);
        }
        this.dragX = px;
        this.dragY = py;
        this.placeAt = px;
        this.placeExtends = true;
        return true;
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        int x = this.getX();
        int y = this.getY();
        int w = this.getWidth();
        int h = this.getHeight();
        Palette.outlinedFace(canvas, x, y, x + w, y + h, FILL, alpha);
        float in = this.getHeldGlow();
        int edge = Colors.mix(Palette.outline(), Palette.ACCENT, this.isTyping() ? 1 : this.hover.getValue() * 0.6f);
        Shapes.boxOutline(canvas, x + in, y + in, x + w - 1 - in, y + h - 1 - in, Colors.fade(edge, alpha));
        this.paintClear(canvas, alpha);
        this.cursor = Math.min(this.cursor, this.text.length());
        this.anchor = Math.min(this.anchor, this.text.length());
        this.scrolled = Math.min(this.scrolled, this.cursor);
        this.placeCaret(canvas);
        int textY = y + (h - 8) / 2;
        if (this.text.isEmpty() && !this.isTyping()) {
            String whole = this.shortHint != null && canvas.measureText(this.hint) > w - 8 ? this.shortHint
                    : this.hint;
            String words = canvas.clip(whole, Math.max(0, w - 8));
            int hintX = this.typeToFocus ? x + (w - canvas.measureText(words)) / 2 : x + 4;
            canvas.drawText(words, hintX, textY, Colors.fade(Palette.FAINT, alpha));
            return;
        }

        int room = w - 8 - (this.clearable ? CLEAR + 4 : 0);

        while (this.scrolled < this.cursor
                && canvas.measureText(this.text.substring(this.scrolled, this.cursor)) > room) {
            this.scrolled = this.stepFrom(this.scrolled, 1);
        }

        while (this.scrolled > 0 && canvas.measureText(this.text.substring(this.stepFrom(this.scrolled, -1))) <= room) {
            this.scrolled = this.stepFrom(this.scrolled, -1);
        }
        String shown = canvas.clip(this.text.substring(this.scrolled), room);
        int left = this.typeToFocus ? x + Math.max(4, (w - canvas.measureText(shown)) / 2) : x + 4;
        this.textLeft = left;
        canvas.drawText(shown, left, textY, Colors.fade(this.ink.applyAsInt(this.text), alpha));
        int end = this.scrolled + shown.length();
        int from = Math.max(this.scrolled, Math.min(Math.min(this.cursor, this.anchor), end));
        int to = Math.max(this.scrolled, Math.min(Math.max(this.cursor, this.anchor), end));
        this.paintSelection(canvas, left + this.measureWidthTo(canvas, from),
                left + this.measureWidthTo(canvas, to), textY, from < to, alpha);
        this.paintCaret(canvas, left + this.measureWidthTo(canvas, this.cursor), textY, alpha);
    }

    private void paintSelection(Canvas canvas, int from, int to, int textY, boolean any, float alpha) {
        if (!any) {
            this.selectionFresh = true;
            return;
        }
        this.selectFrom.to(from);
        this.selectTo.to(to);
        if (this.selectionFresh) {
            this.selectFrom.snap(from);
            this.selectTo.snap(to);
            this.selectionFresh = false;
        }
        float left = Math.min(this.selectFrom.getValue(), this.selectTo.getValue());
        float right = Math.max(this.selectFrom.getValue(), this.selectTo.getValue());
        canvas.fill(left, textY - 1, right, textY + 9, Colors.fade(SELECTION, alpha));
    }

    private void paintCaret(Canvas canvas, int at, int textY, float alpha) {
        if (!this.isTyping()) {
            this.caretFresh = true;
            return;
        }
        boolean bar = this.cursor < this.text.length();

        int placed = this.getX() * 31 + this.getY();
        if (placed != this.caretFor) {
            this.caretFor = placed;
            this.caretFresh = true;
        }
        this.caretX.to(at);
        this.caretY.to(bar ? textY - 1 : textY + 8);
        this.caretWide.to(bar ? 1 : 5);
        this.caretTall.to(bar ? 10 : 1);
        if (this.caretFresh) {
            this.caretX.snap(at);
            this.caretY.snap(bar ? textY - 1 : textY + 8);
            this.caretWide.snap(bar ? 1 : 5);
            this.caretTall.snap(bar ? 10 : 1);
            this.caretFresh = false;
        }

        if (Math.abs(this.caretX.getValue() - at) > 0.25f) {
            this.clock = 0;
        }
        if ((int) (this.clock / BLINK) % 2 == 0) {
            float left = this.caretX.getValue();
            float top = this.caretY.getValue();
            canvas.fill(left, top, left + this.caretWide.getValue(), top + this.caretTall.getValue(),
                    Colors.fade(Palette.ACCENT, alpha));
        }
    }

    private void paintClear(Canvas canvas, float alpha) {
        float shown = this.clearShown.getValue();
        if (!this.clearable || shown < 0.01f) {
            return;
        }
        int ink = Colors.fade(Colors.mix(Palette.FAINT, Palette.TEXT, this.clearHover.getValue()), alpha * shown);
        int shadow = (Colors.mix(0xFF000000, ink, 0.25f) & 0xFFFFFF) | (ink & 0xFF000000);
        int side = CLEAR - 2;
        int left = this.findClearLeft() + 1;
        int top = this.findClearTop() + 1;
        paintCross(canvas, left + 1, top + 1, side, shadow);
        paintCross(canvas, left, top, side, ink);
    }

    private static void paintCross(Canvas canvas, int left, int top, int side, int ink) {
        for (int i = 0; i < side; i++) {
            canvas.fill(left + i, top + i, left + i + 1, top + i + 1, ink);
            if (i != side - 1 - i) {
                canvas.fill(left + side - 1 - i, top + i, left + side - i, top + i + 1, ink);
            }
        }
    }

    @Override
    public boolean onRelease(double px, double py, int button) {
        this.down = false;
        this.selecting = false;
        this.setHeld(false);
        return false;
    }

    private void placeCaret(Canvas canvas) {
        if (Double.isNaN(this.placeAt)) {
            return;
        }
        double x = this.placeAt - this.getWobbleX();
        this.placeAt = Double.NaN;
        int best = this.scrolled;
        double bestGap = Double.MAX_VALUE;
        for (int at = this.scrolled; at <= this.text.length(); at = at < this.text.length() ? this.stepFrom(at, 1)
                : at + 1) {
            double gap = Math.abs(this.textLeft + this.measureWidthTo(canvas, at) - x);

            if (gap >= bestGap) {
                break;
            }
            bestGap = gap;
            best = at;
        }
        this.move(best, this.placeExtends);
        this.clock = 0;
    }

    private int measureWidthTo(Canvas canvas, int index) {
        return canvas.measureText(this.text.substring(this.scrolled, index));
    }
}
