package dev.moon.hotwire.ui.notices;

import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.Colors;
import dev.moon.hotwire.ui.widgets.EasedValue;
import dev.moon.hotwire.ui.widgets.Element;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Part;
import dev.moon.hotwire.ui.widgets.Sparks;
import dev.moon.hotwire.ui.widgets.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;

public final class NoticeBar extends Element {
    private static final int WIDEST = 296;
    private static final int NARROWEST = 120;
    private static final int ONE_LINE = 26;
    private static final int TWO_LINES = 40;
    private static final int LINE = 11;
    private static final int TITLE_LINES = 2;
    private static final int DETAIL_LINES = 5;
    private static final int PAD = 10;
    private static final int GAP = 6;
    private static final int EDGE = 10;

    private int topInset;
    private boolean rising;
    private int bottomInset;
    private IntSupplier leftInset = () -> 0;

    private static final int DRIFT = 28;

    private static final int BACKING = 0xE80A0810;
    private static final String CROSS = "×";
    private static final String ELLIPSIS = "…";

    private static final class Card {
        private Notice notice;

        private final EasedValue slide = EasedValue.ofDuration(0.22f);
        private final EasedValue top = EasedValue.ofDuration(0.18f);
        private final EasedValue hover = EasedValue.ofSpeed(14);

        private final EasedValue fade = EasedValue.ofSpeed(6);

        private boolean placed;

        private @Nullable String forTitle;
        private @Nullable String forDetail;
        private @Nullable String forLabel;
        private int forWords;
        private boolean leaving;
        private boolean dismissed;

        private final Sparks sparks = new Sparks();

        private int width = WIDEST;
        private int height;

        private List<String> titleLines = List.of();
        private List<String> detailLines = List.of();

        private int actionX;
        private int actionY;
        private int actionWidth;

        Card(Notice notice, int topAt, boolean fresh) {
            this.notice = notice;
            this.placed = true;
            this.slide.snap(fresh ? 1 : 0);
            this.top.snap(topAt);
            this.fade.snap(1);
        }

        int getHeight() {
            return this.height > 0 ? this.height : this.notice.detail().isEmpty() ? ONE_LINE : TWO_LINES;
        }
    }

    private final List<Card> cards = new ArrayList<>();

    private final @Nullable Runnable onDownload;

    private @Nullable Notice lastSaid;

    private boolean actionsShown = true;

    public NoticeBar(@Nullable Runnable onDownload) {
        this.onDownload = onDownload;
    }

    void hideActions() {
        this.actionsShown = false;
    }

    public void dropOffer() {
        Notice said = this.lastSaid;
        if (said != null && said.action() != null) {
            if (Notices.getShowing().contains(said)) {
                Notices.drop(said);
            }
            this.lastSaid = null;
        }
    }

    boolean isEmpty() {
        return this.cards.isEmpty();
    }

    private boolean opensDownloads(Card card) {
        return this.onDownload != null && card.notice.job() > 0 && card.notice.isUnderWay();
    }

    @Override
    protected boolean takesPointer() {
        return false;
    }

    public void show(String message, boolean failure, String hint) {
        this.show(message, failure, hint, null);
    }

    public void show(String message, boolean failure, String hint, Notice.@Nullable Action action) {
        String flat = message.replaceAll("\\s+", " ").strip();

        if (flat.isEmpty()) {
            Notice said = this.lastSaid;
            if (said != null) {
                Notices.drop(said);
                this.lastSaid = null;
            }
            return;
        }
        String title = getFirstSentence(flat);
        String detail = hint.isEmpty() ? flat.substring(title.length()).strip() : hint;
        Notice notice = (failure ? Notice.ofBad(title, detail) : Notice.ofDone(title, detail)).withAction(action);
        this.lastSaid = notice;
        Notices.show(notice);
    }

    private static String getFirstSentence(String flat) {
        int end = flat.indexOf(". ");
        return end > 20 ? flat.substring(0, end + 1) : flat;
    }

    private static List<String> wrap(Canvas canvas, String text, int width, int most) {
        List<String> lines = new ArrayList<>();
        String line = "";
        for (String word : text.split(" ", -1)) {
            String longer = line.isEmpty() ? word : line + " " + word;
            if (!line.isEmpty() && measure(canvas, longer) > width) {
                lines.add(line);
                line = word;
            } else {
                line = longer;
            }
        }
        if (!line.isEmpty()) {
            lines.add(line);
        }
        if (lines.size() <= most) {
            return lines;
        }
        List<String> kept = new ArrayList<>(lines.subList(0, most));
        String last = kept.removeLast();
        kept.add(canvas.clip(last, width - canvas.measureText(ELLIPSIS)) + ELLIPSIS);
        return kept;
    }

    private static String fit(Canvas canvas, String line, int room) {
        return measure(canvas, line) <= room ? line
                : canvas.clip(line, room - canvas.measureText(ELLIPSIS)) + ELLIPSIS;
    }

    private static int measure(Canvas canvas, String line) {
        return canvas.measureText(line.replace("*", ""));
    }

    @Override
    public void step(float dt) {
        List<Notice> showing = Notices.getShowing();
        for (int i = showing.size() - 1; i >= 0; i--) {
            Notice notice = showing.get(i);
            Card same = this.findShowing(notice.key());
            if (same == null) {
                this.cards.add(0, new Card(notice, this.rising ? this.getHeight() : EDGE + this.topInset,
                        Notices.markSeen(notice.key())));
            } else if (!same.notice.equals(notice)) {
                same.notice = notice;
            }
        }
        for (Card card : this.cards) {
            if (!card.leaving && Notices.indexOf(showing, card.notice.key()) < 0) {
                card.leaving = true;
            }
            if (!card.leaving) {
                float rest = !this.isPointerOn(card) && !card.notice.isUnderWay()
                        ? Notices.drain(card.notice.key(), dt) : Notices.findRestLeft(card.notice.key());
                if (rest <= 0) {
                    card.leaving = true;
                    Notices.drop(card.notice);
                }
            }
        }
        this.stack();
        for (Card card : this.cards) {
            card.slide.to(card.leaving && !card.dismissed ? 1 : 0);
            card.fade.to(card.dismissed ? 0 : 1);
            card.hover.to(!card.leaving && this.isPointerOn(card) ? 1 : 0);
            card.slide.step(dt);
            card.top.step(dt);
            card.fade.step(dt);
            card.hover.step(dt);
        }
        this.cards.removeIf(card -> card.leaving && (card.dismissed ? card.fade.getValue() < 0.01f
                : card.slide.getValue() > 0.995f));
        super.step(dt);
    }

    private void stack() {
        int at = this.rising ? this.getHeight() - this.bottomInset : EDGE + this.topInset;
        for (Card card : this.cards) {
            if (card.leaving) {
                continue;
            }
            if (this.rising) {
                at -= card.getHeight();
                if (card.placed) {
                    card.top.snap(at);
                    card.placed = card.height == 0;
                } else {
                    card.top.to(at);
                }
                at -= GAP;
                continue;
            }
            if (card.placed) {
                card.top.snap(at);
                card.placed = card.height == 0;
            } else {
                card.top.to(at);
            }
            at += card.getHeight() + GAP;
        }
    }

    private @Nullable Card findShowing(String key) {
        for (Card card : this.cards) {
            if (!card.leaving && card.notice.key().equals(key)) {
                return card;
            }
        }
        return null;
    }

    @Override
    protected boolean onClick(double px, double py, int button) {
        for (Card card : this.cards) {
            Notice.Action action = card.notice.action();

            if (!card.leaving && action != null && card.actionWidth > 0 && px >= card.actionX - 2
                    && px < card.actionX + card.actionWidth + 2 && py >= card.actionY - 2
                    && py < card.actionY + LINE) {
                action.run().run();
                card.leaving = true;
                card.dismissed = true;
                Notices.drop(card.notice);
                return true;
            }
            if (!card.leaving && this.isOn(card, px, py) && this.opensDownloads(card)) {
                Objects.requireNonNull(this.onDownload).run();
                return true;
            }
            if (!card.leaving && this.isOn(card, px, py)) {
                card.leaving = true;
                card.dismissed = true;
                Notices.drop(card.notice);
                return true;
            }
        }
        return false;
    }

    private boolean isPointerOn(Card card) {
        return this.isOn(card, this.getPointerX(), this.getPointerY());
    }

    private boolean isOn(Card card, double px, double py) {
        int x = this.findX(card);

        int y = (int) Math.floor(card.top.getValue());
        return px >= x && px < x + card.width && py >= y && py < y + card.getHeight();
    }

    public void riseFromBottom(int inset, IntSupplier left) {
        this.rising = true;
        this.bottomInset = inset;
        this.leftInset = left;
    }

    void setTopInset(int inset) {
        this.topInset = Math.max(0, inset);
    }

    private int findX(Card card) {
        return (int) Math.floor(this.findSlidX(card));
    }

    private float findSlidX(Card card) {
        if (this.rising) {
            return this.leftInset.getAsInt() + EDGE - card.slide.getValue() * (card.width + EDGE)
                    - (1 - card.fade.getValue()) * DRIFT;
        }
        return this.getWidth() - EDGE - card.width + card.slide.getValue() * (card.width + EDGE)
                + (1 - card.fade.getValue()) * DRIFT;
    }

    private void measure(Canvas canvas, Card card) {
        Notice notice = card.notice;
        boolean detailed = !notice.detail().isEmpty();
        Notice.Action action = this.actionsShown ? notice.action() : null;

        String label = action == null ? null : action.label();
        int words = Part.findWordChanges();
        if (notice.title().equals(card.forTitle) && notice.detail().equals(card.forDetail)
                && Objects.equals(label, card.forLabel) && words == card.forWords) {
            return;
        }
        card.forTitle = notice.title();
        card.forDetail = notice.detail();
        card.forLabel = label;
        card.forWords = words;
        card.width = Math.max(NARROWEST, Math.min(WIDEST, 3 + PAD * 3 + Math.max(Math.max(
                measure(canvas, notice.title()), detailed ? measure(canvas, notice.detail()) : 0),
                action == null ? 0 : canvas.measureText(action.label()))));
        card.titleLines = wrap(canvas, notice.title(), card.width - 3 - PAD * 3, TITLE_LINES);
        card.detailLines = detailed ? wrap(canvas, notice.detail(), card.width - 3 - PAD * 3, DETAIL_LINES)
                : List.of();
        card.height = 15 + card.titleLines.size() * LINE + (detailed ? 3 + card.detailLines.size() * LINE : 0)
                + (action == null ? 0 : 3 + LINE);
    }

    @Override
    protected void paintOver(Canvas canvas, float alpha) {
        for (Card card : this.cards) {
            this.measure(canvas, card);
        }
        this.stack();
        for (int i = this.cards.size() - 1; i >= 0; i--) {
            Card card = this.cards.get(i);
            Notice notice = card.notice;
            boolean detailed = !notice.detail().isEmpty();
            Notice.Action action = this.actionsShown ? notice.action() : null;

            int w = card.width;
            int h = card.height;
            float slidX = this.findSlidX(card);
            int x = (int) Math.floor(slidX);
            int y = (int) Math.floor(card.top.getValue());
            if (x >= this.getWidth()) {
                continue;
            }
            canvas.pushShift(slidX - x, card.top.getValue() - y);
            int kind = notice.kind().getColor();
            float hover = card.hover.getValue();

            float a = alpha * card.fade.getValue() * (1 - card.slide.getValue());

            canvas.fill(x - 1, y - 1, x + w + 1, y + h + 1, Colors.fade(BACKING, a));
            Palette.box(canvas, x - 1, y - 1, x + w + 1, y + h + 1,
                    Colors.mix(Palette.PANEL, Palette.PANEL_EDGE, 0.5f * hover),
                    Colors.mix(Palette.outline(), kind, 0.7f * hover), a);
            canvas.fill(x, y, x + 3, y + h, Colors.fade(kind, a));
            int textX = x + 3 + PAD;
            int room = w - 3 - PAD * 3;
            if (hover > 0.01f && !this.opensDownloads(card)) {
                canvas.drawText(CROSS, x + w - PAD - canvas.measureText(CROSS), y + 9,
                        Colors.fade(Colors.mix(Palette.FAINT, Palette.TEXT, hover), a * hover));
            }
            int lineY = y + 9;
            for (String line : card.titleLines) {
                canvas.drawText(fit(canvas, line, room), textX, lineY, Colors.fade(kind, a));
                lineY += LINE;
            }
            lineY += 3;

            boolean red = false;

            boolean manage = hover > 0.5f && this.opensDownloads(card);
            for (int line = 0; line < card.detailLines.size(); line++) {
                String said = !manage ? card.detailLines.get(line)
                        : line == 0 ? Lang.get("hotwire.notice.download_manage") : "";
                int partX = textX;
                for (String part : fit(canvas, said, room).split("\\*", -1)) {
                    canvas.drawText(part, partX, lineY, Colors.fade(red ? Palette.OFF_TINT : Palette.DIM, a));
                    partX += canvas.measureText(part);
                    red = !red;
                }
                red = !red;
                lineY += LINE;
            }
            card.actionWidth = 0;
            if (action != null) {
                lineY += detailed ? 3 : 0;
                card.actionX = textX;
                card.actionY = lineY;
                card.actionWidth = canvas.measureText(action.label());
                int ink = Colors.fade(Palette.ACCENT, a);
                canvas.drawText(action.label(), textX, lineY, ink);
                canvas.fill(textX, lineY + Text.HEIGHT, textX + card.actionWidth, lineY + Text.HEIGHT + 1, ink);
            }
            if (notice.isUnderWay()) {
                canvas.fill(x + 3, y + h - 2, x + w, y + h, Colors.fade(Palette.TRACK, a));
                canvas.fill(x + 3, y + h - 2, x + 3 + (w - 3) * notice.progress(), y + h,
                        Colors.fade(kind, a));

                canvas.pushShift(x, y);
                card.sparks.paint(canvas, 3 + (w - 3) * notice.progress(), h - 2, h, a);
                canvas.popShift();
            } else {
                float drained = (w - 3) * Math.max(0, Math.min(1,
                        Notices.findRestLeft(notice.key()) / notice.findRest()));
                canvas.fill(x + 3, y + h - 1, x + 3 + drained, y + h,
                        Colors.fade(Colors.mix(Palette.PANEL, kind, 0.5f), a));
            }
            canvas.popShift();
        }
    }
}
