package dev.moon.hotwire.ui;

import dev.moon.hotwire.ui.panels.DownloadsPanel;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.Element;
import dev.moon.hotwire.ui.widgets.FrameClock;
import dev.moon.hotwire.ui.widgets.FrameTime;
import dev.moon.hotwire.ui.widgets.Glide;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Scroll;
import dev.moon.hotwire.ui.widgets.Sheet;
import dev.moon.hotwire.ui.widgets.TextField;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class Root {
    private final Element base = new Element();
    private final Element menus = new Element();
    private final Element modal = new Element();
    private final FrameClock clock = new FrameClock();

    private final DownloadsPanel downloads = new DownloadsPanel(this::closeDownloads);

    public Root() {
        this.modal.add(this.downloads);
    }

    public void openDownloads() {
        this.downloads.present();
    }

    private void closeDownloads() {
        this.downloads.dismiss();
    }
    private List<Element> hoverPath = List.of();
    private @Nullable Element pressed;

    private static final int DRAG_SCROLL_START = 6;

    private static final boolean TOUCH = System.getenv("ANDROID_ROOT") != null;

    private static final long IN_USE_NANOS = 1_000_000_000L;
    private static volatile long usedAt;
    private double pressX;
    private double pressY;
    private double dragY;
    private boolean dragScrolling;
    private @Nullable Element focus;

    private @Nullable TextField typed;

    public Element getBase() {
        return this.base;
    }

    public Element getMenus() {
        return this.menus;
    }

    public Element getModal() {
        return this.modal;
    }

    public void resize(int width, int height) {
        Palette.noteScreen(width, height);
        this.base.setBounds(0, 0, width, height);
        this.menus.setBounds(0, 0, width, height);
        this.modal.setBounds(0, 0, width, height);
        this.downloads.setBounds(0, 0, width, height);
        this.menus.getChildren().stream().filter(Element::open).forEach(Element::dismiss);
    }

    public void drawFrame(Canvas canvas, long nowNanos, double mouseX, double mouseY) {
        this.hover(mouseX, mouseY);
        float dt = this.clock.tick(nowNanos);
        FrameTime.begin();
        try {
            this.base.step(dt);
            this.menus.step(dt);
            this.modal.step(dt);
            this.base.draw(canvas, 1);
            this.menus.draw(canvas, 1);
            this.modal.draw(canvas, 1);
        } finally {
            FrameTime.end();
        }
    }

    public void drawGlow(Canvas canvas) {
        Element.setGlowing(true);
        FrameTime.begin();
        try {
            this.base.draw(canvas, 1);
            this.menus.draw(canvas, 1);
            this.modal.draw(canvas, 1);
        } finally {
            FrameTime.end();
            Element.setGlowing(false);
        }
    }

    boolean isModalOpen() {
        return isAnyOpen(this.modal);
    }

    boolean isMenuOpen() {
        return isAnyOpen(this.menus);
    }

    void hover(double x, double y) {
        Element.noteScreenPointer(x, y);
        Palette.notePointer((float) (x / Math.max(1, this.base.getWidth())),
                (float) (y / Math.max(1, this.base.getHeight())));
        List<Element> path = new ArrayList<>();
        if (this.isModalOpen()) {
            this.modal.collectUnder(x, y, path);
        } else {
            this.menus.collectUnder(x, y, path);
            if (path.size() <= 1) {
                path.clear();
                this.base.collectUnder(x, y, path);
            }
        }
        this.hoverPath.forEach(element -> element.setHovered(false));
        path.forEach(element -> {
            element.setHovered(true);
            element.setPointer(x, y);
        });
        this.hoverPath = path;
    }

    public boolean click(double x, double y, int button) {
        return this.click(x, y, button, 0);
    }

    public boolean click(double x, double y, int button, int modifiers) {
        boolean taken = this.pressAt(x, y, button, modifiers);
        TextField.notePress(this.pressed);
        this.typed = this.pressed instanceof TextField field ? field : null;
        return taken;
    }

    private boolean pressAt(double x, double y, int button, int modifiers) {
        this.pressX = x;
        this.pressY = y;
        this.dragY = y;
        this.dragScrolling = false;
        if (this.isModalOpen()) {
            this.pressed = this.modal.press(x, y, button, modifiers);
            return true;
        }
        this.pressed = this.menus.press(x, y, button, modifiers);
        if (this.pressed != null) {
            return true;
        }
        List<Element> wereOpen = this.menus.getChildren().stream().filter(Element::open).toList();
        long began = System.nanoTime();
        this.pressed = this.base.press(x, y, button, modifiers);

        if (this.pressed == null || !this.pressed.keepsMenus()) {
            Element pressed = this.pressed;
            wereOpen.stream().filter(menu -> menu.open() && !menu.isOpenedSince(began) && !menu.isHungFrom(pressed))
                    .forEach(Element::dismiss);
        }
        return this.pressed != null;
    }

    public boolean drag(double x, double y, int button) {
        markUsed();
        if (!this.dragScrolling) {
            double down = Math.abs(y - this.pressY);
            boolean finger = TOUCH && down >= DRAG_SCROLL_START && down > Math.abs(x - this.pressX);
            if (!finger && this.pressed != null && this.pressed.onDrag(x, y, button)) {
                return true;
            }
            if (!finger && down < DRAG_SCROLL_START) {
                return false;
            }
        }
        this.dragScrolling = true;
        double moved = y - this.dragY;
        this.dragY = y;
        if (moved == 0) {
            return false;
        }
        boolean[] scrolled = new boolean[1];
        Glide.duringDrag(() -> scrolled[0] = this.scroll(this.pressX, this.pressY, moved / Scroll.STEP));
        return scrolled[0];
    }

    public boolean release(double x, double y, int button) {
        if (this.dragScrolling) {
            Glide.letGo();
        }
        Element released = this.pressed;
        this.pressed = null;
        return released != null && released.onRelease(x, y, button);
    }

    public boolean scroll(double x, double y, double amount) {
        markUsed();
        if (this.isModalOpen()) {
            return this.modal.scroll(x, y, amount);
        }
        if (this.menus.scroll(x, y, amount)) {
            return true;
        }

        this.menus.getChildren().stream().filter(Element::open).toList().forEach(Element::dismiss);
        return this.base.scroll(x, y, amount);
    }

    public void focus(@Nullable Element element) {
        if (this.focus != null) {
            this.focus.setFocused(false);
        }
        this.focus = element;
        this.typed = null;
        if (element != null) {
            element.setFocused(true);
        }
    }

    public boolean isTyping() {
        return this.findTyped() != null || (this.focus != null && this.focus.open());
    }

    private @Nullable TextField findTyped() {
        TextField field = this.typed;
        return field != null && field.open() && field.isTyping() ? field : null;
    }

    public boolean pressKey(int key, int modifiers) {
        markUsed();
        if (this.isModalOpen()) {
            return this.modal.pressKey(key, modifiers);
        }

        if (key == TextField.ESCAPE && this.isMenuOpen()) {
            this.menus.getChildren().stream().filter(Element::open).toList().forEach(Element::dismiss);
            this.typed = null;
            return true;
        }
        TextField field = this.findTyped();
        if (field != null && field.onKey(key, modifiers)) {
            return true;
        }
        if (this.focus != null && this.focus.open() && this.focus.onKey(key, modifiers)) {
            return true;
        }
        return this.menus.pressKey(key, modifiers) || this.base.pressKey(key, modifiers);
    }

    public boolean typeChar(int codePoint) {
        markUsed();
        if (this.isModalOpen()) {
            return this.modal.typeChar(codePoint);
        }
        TextField field = this.findTyped();
        if (field != null && field.onTyped(codePoint)) {
            return true;
        }
        if (this.focus != null && this.focus.open() && this.focus.onTyped(codePoint)) {
            return true;
        }
        return this.menus.typeChar(codePoint) || this.base.typeChar(codePoint);
    }

    private static void markUsed() {
        usedAt = System.nanoTime();
    }

    public static boolean isInUse() {
        long at = usedAt;
        return at != 0 && System.nanoTime() - at < IN_USE_NANOS;
    }

    private static boolean isAnyOpen(Element layer) {
        for (Element child : layer.getChildren()) {
            if (child.open()) {
                return true;
            }
        }
        return false;
    }

    public boolean hasPanelOpen() {
        return this.getModal().getChildren().stream().anyMatch(element -> element instanceof Sheet sheet
                && sheet.open() && !sheet.isReading());
    }

    public List<String> describePanels() {
        List<String> found = new ArrayList<>();
        for (Element element : this.getModal().getChildren()) {
            if (element instanceof Sheet sheet && sheet.isVisible()) {
                found.add(sheet.getClass().getSimpleName() + " open=" + sheet.open() + " reading=" + sheet.isReading());
            }
        }
        return found;
    }

    public boolean pressOpenPanel() {
        return this.getModal().getChildren().stream().anyMatch(element -> element instanceof Sheet sheet
                && sheet.pressPrimary());
    }
}
