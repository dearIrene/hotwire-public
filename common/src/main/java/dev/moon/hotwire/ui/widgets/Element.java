package dev.moon.hotwire.ui.widgets;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;

public class Element {
    private final List<Element> children = new ArrayList<>();
    private int x;
    private int y;
    private int width;
    private int height;
    private boolean visible = true;
    private float alpha = 1;
    private float lift;
    private boolean hovered;

    private final EasedValue hoverGlow = EasedValue.ofSpeed(16);
    private long glowAt;

    private boolean held;
    private final EasedValue heldGlow = EasedValue.ofSpeed(25);

    private final Shapes.Wobble wobble = new Shapes.Wobble();
    private boolean focused;
    private double pointerX;
    private double pointerY;

    private static double screenPointerX = -1;
    private static double screenPointerY = -1;

    private static boolean glowing;

    private static @Nullable Element page;
    private static int pageTop;
    private static int pageBottom;

    private static boolean pageRows;

    private static final int PAGE_MARGIN = 32;

    static @Nullable Element getPage() {
        return page;
    }

    static int getPageTop() {
        return pageTop;
    }

    static int getPageBottom() {
        return pageBottom;
    }

    static void setPage(@Nullable Element inner, int top, int bottom) {
        pageRows = false;
        page = inner;
        pageTop = top;
        pageBottom = bottom;
    }

    static boolean isOffPage(int y, int height) {
        return page != null && (y + height < pageTop - PAGE_MARGIN || y > pageBottom + PAGE_MARGIN);
    }

    public final <T extends Element> T add(T child) {
        this.children.add(child);
        return child;
    }

    public void remove(Element child) {
        this.children.remove(child);
    }

    public List<Element> getChildren() {
        return Collections.unmodifiableList(this.children);
    }

    public final void setBounds(int x, int y, int width, int height) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.layOut();
    }

    protected void layOut() {
    }

    public int getX() {
        return this.x;
    }

    public int getY() {
        return this.y;
    }

    public int getWidth() {
        return this.width;
    }

    public int getHeight() {
        return this.height;
    }

    public boolean isVisible() {
        return this.visible;
    }

    public final void setVisible(boolean visible) {
        this.visible = visible;
    }

    public boolean open() {
        return this.visible;
    }

    public void dismiss() {
        this.visible = false;
    }

    public boolean isOpenedSince(long nanos) {
        return false;
    }

    public boolean isHungFrom(@Nullable Element button) {
        return false;
    }

    public void setAlpha(float alpha) {
        this.alpha = alpha;
    }

    public boolean isHovered() {
        return this.hovered;
    }

    public void setHovered(boolean hovered) {
        this.hovered = hovered;
    }

    protected final float getHoverGlow() {
        return this.hoverGlow.getValue();
    }

    final void setHeld(boolean held) {
        this.held = held;
    }

    public final float getHeldGlow() {
        return this.heldGlow.getValue();
    }

    final void dragWobble(double dx, double dy) {
        this.wobble.drag(dx, dy);
    }

    public final float getWobbleX() {
        return this.wobble.getX();
    }

    public final float getWobbleY() {
        return this.wobble.getY();
    }

    public void setPointer(double x, double y) {
        this.pointerX = x;
        this.pointerY = y;
    }

    public void setFocused(boolean focused) {
        this.focused = focused;
    }

    public static void noteScreenPointer(double x, double y) {
        screenPointerX = x;
        screenPointerY = y;
    }

    public static void setGlowing(boolean now) {
        glowing = now;
    }

    static boolean isGlowing() {
        return glowing;
    }

    static double getScreenPointerX() {
        return screenPointerX;
    }

    static double getScreenPointerY() {
        return screenPointerY;
    }

    public final double getPointerX() {
        return this.pointerX;
    }

    public final double getPointerY() {
        return this.pointerY;
    }

    public boolean isFocused() {
        return this.focused;
    }

    public boolean contains(double px, double py) {
        return px >= this.x && px < this.x + this.width && py >= this.y && py < this.y + this.height;
    }

    public void step(float dt) {
        for (Element child : this.children) {
            child.step(dt);
        }
    }

    private static float lifted;

    public static int findRestingBottom(Canvas canvas) {
        return canvas.getBottom() + (int) Math.ceil(lifted);
    }

    @SuppressWarnings("ReferenceEquality")
    public final void draw(Canvas canvas, float parentAlpha) {
        float shown = parentAlpha * this.alpha;
        if (!this.visible || shown <= 0) {
            return;
        }
        float lift = this.lift;
        if (lift != 0) {
            canvas.pushShift(0, lift);
            lifted += lift;
        }
        long now = FrameTime.now();

        float dt = this.glowAt == 0 ? 0 : Math.min(0.1f, (now - this.glowAt) / 1e9f);
        this.glowAt = now;
        this.hoverGlow.to(this.hovered ? 1 : 0);
        this.hoverGlow.step(dt);

        this.held &= this.hovered;
        this.heldGlow.to(this.held ? 1 : 0);
        this.heldGlow.step(dt);
        if (!this.held) {
            this.wobble.springBack(dt);
        }
        boolean wobbling = this.wobble.getX() != 0 || this.wobble.getY() != 0;
        if (wobbling) {
            canvas.pushShift(this.wobble.getX(), this.wobble.getY());
        }
        this.paint(canvas, shown);

        boolean paged = this == page || (pageRows && this instanceof Line);
        boolean outer = pageRows;
        pageRows = paged;
        for (Element child : this.children) {
            if (paged && isOffPage(child.getY(), child.getHeight())) {
                continue;
            }
            child.draw(canvas, shown);
        }
        pageRows = outer;
        this.paintOver(canvas, shown);
        if (wobbling) {
            canvas.popShift();
        }
        if (lift != 0) {
            canvas.popShift();
            lifted -= lift;
        }
    }

    public void setLift(float lift) {
        this.lift = lift;
    }

    protected void paint(Canvas canvas, float alpha) {
    }

    protected void paintOver(Canvas canvas, float alpha) {
    }

    protected boolean onClick(double px, double py, int button, int modifiers) {
        return this.onClick(px, py, button);
    }

    protected boolean onClick(double px, double py, int button) {
        return false;
    }

    public boolean onDrag(double px, double py, int button) {
        return false;
    }

    public boolean onRelease(double px, double py, int button) {
        return false;
    }

    protected boolean onScroll(double amount) {
        return false;
    }

    public boolean onKey(int key, int modifiers) {
        return false;
    }

    public boolean onTyped(int codePoint) {
        return false;
    }

    public final @Nullable Element press(double px, double py, int button, int modifiers) {
        if (!this.open() || !this.contains(px, py)) {
            return null;
        }
        for (int i = this.children.size() - 1; i >= 0; i--) {
            Element child = this.children.get(i);
            Element hit = this.isPressable(child) ? child.press(px, py, button, modifiers) : null;
            if (hit != null) {
                return hit;
            }
        }
        return this.onClick(px, py, button, modifiers) ? this : null;
    }

    public final boolean scroll(double px, double py, double amount) {
        if (!this.open() || !this.contains(px, py)) {
            return false;
        }
        for (int i = this.children.size() - 1; i >= 0; i--) {
            if (this.children.get(i).scroll(px, py, amount)) {
                return true;
            }
        }
        this.pointerX = px;
        this.pointerY = py;
        return this.onScroll(amount);
    }

    public final boolean pressKey(int key, int modifiers) {
        if (!this.open()) {
            return false;
        }
        for (int i = this.children.size() - 1; i >= 0; i--) {
            if (this.children.get(i).pressKey(key, modifiers)) {
                return true;
            }
        }
        return this.onKey(key, modifiers);
    }

    public final boolean typeChar(int codePoint) {
        if (!this.open()) {
            return false;
        }
        for (int i = this.children.size() - 1; i >= 0; i--) {
            if (this.children.get(i).typeChar(codePoint)) {
                return true;
            }
        }
        return this.onTyped(codePoint);
    }

    public boolean keepsMenus() {
        return false;
    }

    protected boolean takesPointer() {
        return true;
    }

    protected boolean isPressable(Element child) {
        return true;
    }

    protected boolean isSeeThrough() {
        return false;
    }

    public final void collectUnder(double px, double py, List<Element> path) {
        if (!this.open() || !this.takesPointer() || !this.contains(px, py)) {
            return;
        }
        int self = path.size();
        path.add(this);
        for (int i = this.children.size() - 1; i >= 0; i--) {
            int before = path.size();
            this.children.get(i).collectUnder(px, py, path);
            if (path.size() > before) {
                return;
            }
        }
        if (this.isSeeThrough()) {
            path.remove(self);
        }
    }
}
