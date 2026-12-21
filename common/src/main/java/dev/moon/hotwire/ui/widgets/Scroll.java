package dev.moon.hotwire.ui.widgets;

import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;

public final class Scroll extends Part {
    public static final int STEP = 36;
    static final int BAR = 3;

    public static final int GUTTER = BAR + 3;

    private static final float CUT_ALPHA = 0.12f;
    private static final float CUT_FADE = 8;

    private static final float THUMB_TINT = 0.45f;
    private static final float TRACK_DARK = 0.15f;

    private static int pageLeft;
    private static int pageRight;
    private static final int FADE = 22;

    private final Part inner;
    private final EasedValue shown = EasedValue.ofSpeed(22);
    private final Glide glide = new Glide();
    private int most = Integer.MAX_VALUE;
    private int placedAt = Integer.MIN_VALUE;
    private boolean fading;

    private final EasedValue cut = EasedValue.ofSpeed(12);

    private final Bar bar = new Bar();
    private boolean runsOn;

    private IntSupplier glowTop = () -> Integer.MAX_VALUE;

    private @Nullable Element outerPage;
    private int outerTop;
    private int outerBottom;

    Scroll(Part inner) {
        this.inner = this.add(inner);
        this.grow(1);
    }

    public Scroll capAt(int most) {
        this.most = most;
        this.grow(0);
        return this;
    }

    public Scroll runOn() {
        this.runsOn = true;
        return this;
    }

    public Scroll glowTo(IntSupplier top) {
        this.glowTop = top;
        return this;
    }

    public Scroll fade() {
        this.fading = true;
        return this;
    }

    private void fadeEnds() {
        float at = this.shown.getValue();
        float above = Math.clamp(at / FADE, 0, 1);
        float below = Math.clamp((this.findMost() - at) / FADE, 0, 1);
        for (Element part : this.inner.getChildren()) {
            float middle = part.getY() + part.getHeight() / 2f;
            float top = Math.clamp((middle - this.getY()) / FADE, 0, 1);
            float bottom = Math.clamp((this.getY() + this.getHeight() - middle) / FADE, 0, 1);
            part.setAlpha(Math.min(1 - (1 - top) * above, 1 - (1 - bottom) * below));
        }
    }

    private int findMost() {
        return Math.max(0, this.inner.findHeight() - this.getHeight());
    }

    public void scrollToEnd() {
        this.glide.set(Float.MAX_VALUE);
    }

    public float getScrolled() {
        return this.glide.get();
    }

    public void scrollTo(float scrolled) {
        this.glide.set(scrolled);
        this.shown.snap(scrolled);
    }

    public void reset() {
        this.glide.set(0);
        this.shown.snap(0);
    }

    @Override
    public void measure(Canvas canvas, int room) {
        this.inner.measure(canvas, room - GUTTER);
        this.hugWidth = this.inner.findWidth() + GUTTER;
        this.hugHeight = Math.min(this.inner.findHeight(), this.most);
    }

    @Override
    protected void place(Canvas canvas) {
        this.glide.limit(this.findMost());
        this.placedAt = Integer.MIN_VALUE;
        this.placeInner(canvas);
    }

    private void placeInner(Canvas canvas) {
        int at = this.shown.getRounded();
        if (at != this.placedAt) {
            this.placedAt = at;
            this.inner.lay(canvas, this.getX(), this.getY() - at, this.getWidth() - GUTTER, this.inner.findHeight());
        }

        this.inner.setLift(at - this.shown.getValue());
    }

    @Override
    public void step(float dt) {
        this.bar.step(dt, this.isHovered() && this.isOnBar(this.getPointerX()));
        this.glide.limit(this.findMost());
        this.glide.step(dt, this.findMost());
        float was = this.shown.getValue();
        this.shown.to(this.glide.get());
        this.shown.step(dt);
        this.cut.to(findCut(this.shown.getValue()));
        this.cut.step(dt);

        Starfield.drift(was - this.shown.getValue());
        super.step(dt);
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        this.placeInner(canvas);
        if (this.fading) {
            this.fadeEnds();
        }
        int bottom = this.getY() + this.getHeight();
        int top = Element.isGlowing() ? Math.min(this.getY(), this.glowTop.getAsInt()) : this.getY();
        int clipBottom = this.runsOn ? Math.max(bottom, Element.findRestingBottom(canvas)) : bottom;
        canvas.pushClip(this.getX(), top, this.getX() + this.getWidth(), clipBottom);
        this.outerPage = Element.getPage();
        this.outerTop = Element.getPageTop();
        this.outerBottom = Element.getPageBottom();
        Element.setPage(this.inner, top, clipBottom);
    }

    @Override
    protected void paintOver(Canvas canvas, float alpha) {
        Element.setPage(this.outerPage, this.outerTop, this.outerBottom);
        this.outerPage = null;
        canvas.popClip();
        if (!this.fading) {
            paintCut(canvas, this.getX(), this.getX() + this.getWidth() - GUTTER, this.getY(), this.cut.getValue(),
                    alpha, this.runsOn);
        }
        int most = this.findMost();
        if (most > 0) {
            int track = this.getHeight();
            int thumb = this.findThumb();
            paintBar(canvas, this.getX() + this.getWidth() - BAR, this.getY(), track, thumb, this.shown.getValue(),
                    most, this.bar.findInk(alpha));
        }
    }

    static float findCut(float scrolled) {
        return Math.clamp(scrolled / CUT_FADE, 0, 1);
    }

    static void paintCut(Canvas canvas, int x0, int x1, int y, float cut, float alpha, boolean across) {
        float shown = alpha * CUT_ALPHA * cut;
        if (shown > 0.005f && !Element.isGlowing()) {
            boolean page = across && pageRight > pageLeft;
            canvas.fill(page ? pageLeft : x0, y - 1, page ? pageRight : x1, y, Colors.fade(0xFFFFFFFF, shown));
        }
    }

    public static void notePage(int left, int right) {
        pageLeft = left;
        pageRight = right;
    }

    static void paintBar(Canvas canvas, int x, int top, int track, int thumb, float shown, int most, int ink) {
        float at = top + (track - thumb) * Math.clamp(shown / most, 0, 1);
        float bottom = at + thumb;
        float over = shown < 0 ? -shown : Math.max(0, shown - most);
        float squash = Math.min(over / 2, thumb - 2);
        if (shown < 0) {
            bottom -= squash;
        } else {
            at += squash;
        }
        if (!Palette.textured) {
            canvas.fill(x, at, x + BAR, bottom, ink);
            return;
        }

        float alpha = (ink >>> 24) / 255f;
        int face = Colors.mix(ink | 0xFF000000, Colors.mix(Palette.ON, Palette.ACCENT, Palette.waveAt(x, at)),
                THUMB_TINT);
        canvas.fill(x, top, x + BAR, top + track, Colors.fade(0xFF000000, alpha * TRACK_DARK));
        canvas.fill(x, at, x + BAR, bottom, Colors.fade(Colors.mix(face, 0xFF000000, 0.5f), alpha));
        canvas.fill(x, at, x + BAR - 1, bottom - 1, Colors.fade(Colors.mix(face, 0xFFFFFFFF, 0.5f), alpha));
        canvas.fill(x + 1, at + 1, x + BAR - 1, bottom - 1, Colors.fade(face, alpha));
    }

    private int findThumb() {
        int track = this.getHeight();
        return Math.max(12, track * track / Math.max(1, this.inner.findHeight()));
    }

    private float findThumbTop() {
        int most = this.findMost();
        return this.getY() + (this.getHeight() - this.findThumb()) * Math.clamp(this.glide.get() / most, 0, 1);
    }

    private boolean isOnBar(double px) {
        return px >= this.getX() + this.getWidth() - GUTTER && this.findMost() > 0;
    }

    private void holdBarAt(double py) {
        int thumb = this.findThumb();
        this.glide.set(this.bar.findPart(py, this.getY(), this.getHeight(), thumb) * this.findMost());
    }

    @Override
    protected boolean onClick(double px, double py, int button) {
        if (button != 0 || !this.isOnBar(px)) {
            return false;
        }
        this.bar.hold(py, this.findThumbTop(), this.findThumb());
        this.holdBarAt(py);
        return true;
    }

    @Override
    public boolean onDrag(double px, double py, int button) {
        if (this.bar.isHeld()) {
            this.holdBarAt(py);
        }
        return this.bar.isHeld();
    }

    @Override
    public boolean onRelease(double px, double py, int button) {
        this.bar.letGo();
        return false;
    }

    @Override
    protected boolean onScroll(double amount) {
        if (this.findMost() > 0) {
            this.glide.scroll(-(float) amount * STEP, this.findMost());
        }

        return this.most == Integer.MAX_VALUE || this.findMost() > 0;
    }
}
