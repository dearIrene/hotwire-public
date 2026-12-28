package dev.moon.hotwire.ui.widgets;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

public final class Rows<T> extends Part {
    private static final int MARGIN = Scroll.GUTTER;
    private static final int UNPLACED = Integer.MIN_VALUE;

    private static final float GLIDES = 1.01f;
    private static final float HELD_BACK = 0.5f;

    private static final class Entry<T> {
        private final EasedValue slot = EasedValue.ofSpeed(14);
        private final EasedValue shown = EasedValue.ofSpeed(12);
        private final EasedValue lit = EasedValue.ofSpeed(16);
        private final EasedValue hot = EasedValue.ofSpeed(16);
        private T item;

        private @Nullable Part part;
        private boolean leaving;
        private int placedY = UNPLACED;

        Entry(T item) {
            this.item = item;
        }
    }

    private final Function<T, String> key;
    private final Function<T, Part> make;
    private int tall;
    private int pitch;

    private IntSupplier glowTop = () -> Integer.MAX_VALUE;
    private final Map<String, Entry<T>> live = new HashMap<>();

    private List<Entry<T>> entries = List.of();
    private final EasedValue scroll = EasedValue.ofSpeed(22);
    private final HoverMark mark = new HoverMark(this);
    private static final int ROW_RISE = 6;

    private float rowClock = -1;

    private int endRoom;

    private boolean across;
    private final EasedValue cut = EasedValue.ofSpeed(12);

    private float ownClock = -1;
    private static final float OWN_FOR = 2;

    private static final float OWN_MOST_FRAME = 1 / 30f;
    private long ownAt;
    private final Glide glide = new Glide();

    private float resumeAt = -1;
    private int count;
    private boolean filled;
    private final Bar bar = new Bar();

    private @Nullable T pointed;
    private Predicate<T> lit = item -> false;
    private boolean pointing = true;
    private @Nullable Under under;

    private @Nullable Part head;
    private BooleanSupplier headWanted = () -> false;
    private final EasedValue headIn = EasedValue.ofSpeed(14);
    private final EasedValue headHot = EasedValue.ofSpeed(16);
    private int headPlacedY = UNPLACED;

    public interface Under {
        void paint(Canvas canvas, float alpha, float scrolled);
    }

    public int getScrolledRounded() {
        return this.scroll.getRounded();
    }

    public Rows<T> under(Under under) {
        this.under = under;
        return this;
    }

    public Rows(Function<T, String> key, Function<T, Part> make, int tall, int gap) {
        this.key = key;
        this.make = make;
        this.tall = tall;
        this.pitch = tall + gap;
        this.grow(1);
    }

    public void set(List<T> items) {
        this.set(items, false);
    }

    public void set(List<T> items, boolean fromTop) {
        float scrolled = this.scroll.getValue();

        boolean first = !this.filled;
        this.filled |= !items.isEmpty();
        Map<String, Entry<T>> gone = new HashMap<>(this.live);
        List<Entry<T>> now = new ArrayList<>();
        this.live.clear();
        for (T item : items) {
            String name = this.key.apply(item);
            Entry<T> entry = gone.remove(name);
            if (entry == null) {
                entry = new Entry<>(item);
                entry.slot.snap(now.size());
                entry.shown.snap(first ? 1 : 0);
                entry.shown.to(1);
            } else if (!entry.item.equals(item)) {
                this.drop(entry);
                entry.item = item;
                entry.placedY = UNPLACED;
            }
            this.live.put(name, entry);
            now.add(entry);
        }
        this.count = now.size();
        gone.values().forEach(entry -> entry.leaving = true);
        for (Entry<T> entry : this.entries) {
            if (entry.leaving) {
                entry.shown.to(0);
                now.add(entry);
            }
        }
        this.entries = now;
        float at = this.glide.get();
        this.glide.limit(this.findMost());
        if (fromTop) {
            this.scrollToTop();
        } else if (this.glide.get() != at) {
            this.scroll.snap(this.glide.get());
        }
        float jumped = (this.scroll.getValue() - scrolled) / this.pitch;
        for (int slot = 0; slot < now.size(); slot++) {
            Entry<T> entry = now.get(slot);
            if (entry.leaving) {
                entry.slot.shift(jumped);
            } else {
                move(entry, slot, jumped, fromTop ? 0.5f : GLIDES);
            }
        }
    }

    private static void move(Entry<?> entry, int slot, float jumped, float glides) {
        float off = entry.slot.getValue() + jumped - slot;
        if (Math.abs(off) > glides) {
            entry.slot.snap(slot);
            entry.shown.snap(0);
        } else {
            entry.slot.snap(slot + off);
            entry.slot.to(slot);
        }
        entry.shown.to(1);
    }

    private static float findAlpha(Entry<?> entry) {
        float shown = entry.shown.getValue();
        return entry.leaving ? shown * shown * shown : Math.max(0, (shown - HELD_BACK) / (1 - HELD_BACK));
    }

    public Rows<T> head(Part part, BooleanSupplier wanted) {
        if (this.head != null) {
            this.remove(this.head);
        }
        this.head = this.add(makeStill(part));
        this.headPlacedY = UNPLACED;
        this.headWanted = wanted;
        this.headIn.snap(wanted.getAsBoolean() ? 1 : 0);
        return this;
    }

    private float findHeadRoom() {
        return this.head == null ? 0 : this.headIn.getValue() * this.pitch;
    }

    public void setRowClock(float seconds) {
        this.rowClock = this.ownClock >= 0 ? this.ownClock : seconds;
    }

    public Rows<T> glowTo(IntSupplier top) {
        this.glowTop = top;
        return this;
    }

    public void setTall(int tall, int gap) {
        this.tall = tall;
        this.pitch = tall + gap;
        this.entries.forEach(this::drop);
        this.entries = List.of();
        this.live.clear();
        this.count = 0;
        this.filled = false;
        markChanged();
    }

    public Rows<T> across() {
        this.across = true;
        return this;
    }

    public Rows<T> endRoom(int room) {
        this.endRoom = room;
        return this;
    }

    public void replay() {
        this.ownClock = 0;
        this.ownAt = 0;
        this.rowClock = 0;
    }

    public float getScrolled() {
        return this.glide.get();
    }

    public void resumeAt(float at) {
        this.resumeAt = at;
    }

    public void scrollToTop() {
        this.resumeAt = -1;
        this.glide.set(0);
        this.scroll.snap(0);
    }

    public @Nullable T findPointed() {
        return this.pointed;
    }

    public Rows<T> mark(Predicate<T> lit) {
        this.lit = lit;
        return this;
    }

    public Rows<T> hideMark() {
        this.pointing = false;
        return this;
    }

    private Part partOf(Entry<T> entry) {
        Part part = entry.part;
        if (part == null) {
            int changes = findChanges();
            part = this.add(makeStill(this.make.apply(entry.item)));
            forgetChangesSince(changes);
            entry.part = part;
        }
        return part;
    }

    private void drop(Entry<T> entry) {
        Part part = entry.part;
        if (part != null) {
            this.remove(part);
            entry.part = null;
        }
    }

    public @Nullable T findAt(double y) {
        for (Entry<T> entry : this.entries) {
            Part part = entry.part;
            if (!entry.leaving && part != null && part.isVisible() && y >= entry.placedY
                    && y < entry.placedY + this.pitch) {
                return entry.item;
            }
        }
        return null;
    }

    public @Nullable Part find(String name) {
        Entry<T> entry = this.live.get(name);
        return entry == null ? null : this.partOf(entry);
    }

    @Override
    protected boolean isPressable(Element child) {
        return this.entries.stream().noneMatch(entry -> entry.leaving && child.equals(entry.part));
    }

    private static Part makeStill(Part part) {
        stillAll(part);
        return part;
    }

    private static void stillAll(Element element) {
        if (element instanceof Push push) {
            push.still();
        }
        element.getChildren().forEach(Rows::stillAll);
    }

    public float findLeftBelow() {
        return this.findMost() - this.glide.get();
    }

    private int findMost() {
        int rows = this.count * this.pitch + Math.round(this.findHeadRoom());
        return rows <= this.getHeight() ? 0 : rows + this.endRoom - this.getHeight();
    }

    @Override
    protected void place(Canvas canvas) {
        this.entries.forEach(entry -> entry.placedY = UNPLACED);
        this.headPlacedY = UNPLACED;
        this.glide.limit(this.findMost());
    }

    @Override
    public void step(float dt) {
        this.bar.step(dt, this.isHovered() && this.isOnBar(this.getPointerX()));
        if (this.ownClock >= 0) {
            long now = System.nanoTime();
            float frame = this.ownAt == 0 ? 0 : Math.min(OWN_MOST_FRAME, (now - this.ownAt) / 1e9f);
            this.ownAt = now;
            this.ownClock = this.ownClock + frame > OWN_FOR ? -1 : this.ownClock + frame;
        }
        if (this.resumeAt > 0 && this.findMost() > 0) {
            float at = Math.min(this.resumeAt, this.findMost());
            this.resumeAt = -1;
            this.glide.set(at);
            this.scroll.snap(at);
        }
        this.glide.step(dt, this.findMost());
        float was = this.scroll.getValue();
        this.scroll.to(this.glide.get());
        this.scroll.step(dt);
        this.cut.to(Scroll.findCut(this.scroll.getValue()));
        this.cut.step(dt);

        Starfield.drift(was - this.scroll.getValue());
        Part top = this.head;
        if (top != null) {
            this.headIn.to(this.headWanted.getAsBoolean() ? 1 : 0);
            this.headIn.step(dt);
            this.headHot.to(top.isHovered() ? 1 : 0);
            this.headHot.step(dt);
            if (top.isVisible()) {
                top.step(dt);
            }
        }
        boolean left = false;
        for (Entry<T> entry : this.entries) {
            entry.slot.step(dt);
            entry.shown.step(dt);
            entry.lit.step(dt);
            entry.hot.to(this.pointing && !entry.leaving && entry.item.equals(this.pointed) ? 1 : 0);
            entry.hot.step(dt);
            Part part = entry.part;
            if (part != null && part.isVisible()) {
                part.step(dt);
            }
            if (entry.leaving && entry.shown.getValue() < 0.02f) {
                this.drop(entry);
                left = true;
            }
        }
        if (left) {
            this.entries = this.entries.stream().filter(entry -> !entry.leaving || entry.shown.getValue() >= 0.02f)
                    .toList();
        }
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        int x = this.getX();
        int y = this.getY();
        int width = this.getWidth() - MARGIN;
        int bottom = Math.max(y + this.getHeight(), Element.findRestingBottom(canvas));

        int top = Element.isGlowing() ? Math.min(y, this.glowTop.getAsInt()) : y;
        canvas.pushClip(x, top, x + this.getWidth(), bottom);
        if (this.under != null) {
            this.under.paint(canvas, alpha, this.scroll.getValue());
        }

        if (this.pointing) {
            this.mark.paint(canvas, alpha, this.scroll.getValue());
        }
        Entry<T> under = null;
        int row = 0;
        float headRoom = this.findHeadRoom();
        Part first = this.head;
        boolean headUnder = false;
        if (first != null) {
            float exact = y - this.scroll.getValue() - (1 - this.headIn.getValue()) * this.pitch;
            int at = Math.round(exact);
            boolean seen = this.headIn.getValue() > 0.01f && at < bottom && at + this.tall > top;
            first.setVisible(seen);
            if (seen) {
                float in = this.rowClock < 0 ? 1 : Entrance.ease(this.rowClock / Entrance.ROW_IN);
                float shown = this.headIn.getValue() * in;
                float lift = (this.rowClock >= 0 ? (1 - in) * ROW_RISE : 0) + exact - at;
                first.setAlpha(shown);
                first.setLift(lift);
                canvas.pushShift(first.getWobbleX(), lift + first.getWobbleY());

                if (Palette.textured) {
                    Palette.card(canvas, x, at, x + width, at + this.tall, this.headHot.getValue(),
                            first.getHeldGlow(), alpha * shown);
                }
                canvas.popShift();
                headUnder = this.isHovered() && this.getPointerY() >= at && this.getPointerY() < at + this.pitch
                        && this.getPointerX() < x + width;
                if (this.headPlacedY != at) {
                    this.headPlacedY = at;
                    first.measure(canvas, width);
                    first.lay(canvas, x, at, width, this.tall);
                }
            }
            row++;
        }
        for (Entry<T> entry : this.entries) {
            float exact = y + headRoom + entry.slot.getValue() * this.pitch - this.scroll.getValue();
            int at = Math.round(exact);
            boolean seen = at < bottom && at + this.tall > top;
            Part made = entry.part;
            if (!seen) {
                if (made != null) {
                    made.setVisible(false);
                }
                continue;
            }
            Part part = made != null ? made : this.partOf(entry);
            part.setVisible(true);

            float in = this.rowClock < 0 ? 1 : Entrance.ease((this.rowClock - row * Entrance.ROW_GAP)
                    / Entrance.ROW_IN);
            row++;
            float shown = findAlpha(entry) * in;
            part.setAlpha(shown);
            float lift = (entry.leaving ? 0 : (1 - shown) * ROW_RISE) + exact - at;
            part.setLift(lift);
            entry.lit.to(!entry.leaving && this.lit.test(entry.item) ? 1 : 0);

            canvas.pushShift(part.getWobbleX(), lift + part.getWobbleY());
            if (Palette.textured && this.pointing) {
                Palette.card(canvas, x, at, x + width, at + this.tall,
                        Math.max(entry.hot.getValue(), entry.lit.getValue()), part.getHeldGlow(),
                        alpha * shown);
            }
            float tint = alpha * shown * entry.lit.getValue();
            if (tint > 0.01f) {
                Palette.picked(canvas, x, at, x + width, at + this.tall, tint);
            }
            canvas.popShift();
            if (entry.placedY != at) {
                if (entry.placedY == UNPLACED) {
                    part.measure(canvas, width);
                }
                entry.placedY = at;
                part.lay(canvas, x, at, width, this.tall);
            }

            if (this.isHovered() && !entry.leaving && this.getPointerY() >= at
                    && this.getPointerY() < at + this.pitch && this.getPointerX() < x + width) {
                under = entry;
            }
        }
        this.pointed = under == null ? null : under.item;
        this.mark.point(under != null ? under.part : headUnder ? first : null);
    }

    @Override
    protected void paintOver(Canvas canvas, float alpha) {
        int most = this.findMost();
        if (most > 0) {
            int thumb = this.findThumb();
            Scroll.paintBar(canvas, this.getX() + this.getWidth() - Scroll.BAR, this.getY(), this.getHeight(), thumb,
                    this.scroll.getValue(), most, this.bar.findInk(alpha));
        }
        canvas.popClip();
        Scroll.paintCut(canvas, this.getX(), this.getX() + this.getWidth() - MARGIN, this.getY(),
                this.cut.getValue(), alpha, this.across);
    }

    private int findThumb() {
        int track = this.getHeight();
        return Math.max(12, track * track / Math.max(1, this.count * this.pitch + Math.round(this.findHeadRoom())));
    }

    private float findThumbTop() {
        int most = this.findMost();
        return this.getY() + (this.getHeight() - this.findThumb()) * Math.clamp(this.glide.get() / most, 0, 1);
    }

    private boolean isOnBar(double px) {
        return px >= this.getX() + this.getWidth() - MARGIN && this.findMost() > 0;
    }

    private void holdBarAt(double py) {
        int thumb = this.findThumb();
        this.glide.set(this.bar.findPart(py, this.getY(), this.getHeight(), thumb) * this.findMost());
    }

    @Override
    protected boolean onClick(double px, double py, int button, int modifiers) {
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
            this.glide.scroll(-(float) amount * Scroll.STEP, this.findMost());
        }
        return true;
    }
}
