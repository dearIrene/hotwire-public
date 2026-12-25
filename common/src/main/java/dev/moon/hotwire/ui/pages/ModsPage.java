package dev.moon.hotwire.ui.pages;

import dev.moon.hotwire.config.HotwireSettings;
import dev.moon.hotwire.config.ProfileStore;
import dev.moon.hotwire.switching.BestTimes;
import dev.moon.hotwire.ui.CacheFill;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.ModScreen;
import dev.moon.hotwire.ui.ModScreenGame;
import dev.moon.hotwire.ui.Root;
import dev.moon.hotwire.ui.list.ModCatalog;
import dev.moon.hotwire.ui.list.ModListModel;
import dev.moon.hotwire.ui.list.ModListModel.Show;
import dev.moon.hotwire.ui.list.ModStatus;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.Colors;
import dev.moon.hotwire.ui.widgets.DoubleClick;
import dev.moon.hotwire.ui.widgets.Drawer;
import dev.moon.hotwire.ui.widgets.EasedValue;
import dev.moon.hotwire.ui.widgets.Flip;
import dev.moon.hotwire.ui.widgets.GlowTitle;
import dev.moon.hotwire.ui.widgets.HoverMark;
import dev.moon.hotwire.ui.widgets.IconPixels;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Line;
import dev.moon.hotwire.ui.widgets.Overlay;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Part;
import dev.moon.hotwire.ui.widgets.Popup;
import dev.moon.hotwire.ui.widgets.Push;
import dev.moon.hotwire.ui.widgets.Reveal;
import dev.moon.hotwire.ui.widgets.Rows;
import dev.moon.hotwire.ui.widgets.Scroll;
import dev.moon.hotwire.ui.widgets.Shapes;
import dev.moon.hotwire.ui.widgets.SidePane;
import dev.moon.hotwire.ui.widgets.Tag;
import dev.moon.hotwire.ui.widgets.Text;
import dev.moon.hotwire.ui.widgets.TextField;
import dev.moon.hotwire.update.UpdateOffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

public final class ModsPage implements ProfileMenu.Screen {
    private static final List<Show> SHOWS = List.of(Show.ALL, Show.ON, Show.OFF, Show.SELECTED);
    public static final String AUTHOR = "Moonshee";

    private static final int ROW = 36;

    private static final float OFF_DARKER = 0.3f;
    private static final float OFF_ICON = 0.5f;
    private static final int SMALL_ROW = 26;
    private static final int ROW_INSET = 8;

    private static final int ICON_INSET = 2;
    private static final int GAP = 1;

    private static final int SMALL_GAP = 3;

    private static final int COLUMNS = 2;
    private static final int COLUMN_GAP = 6;
    private static final int DETAILS = 190;

    private static final int SMALL = 470;
    private static final int SHIFT = 1;

    record ModRow(ModStatus mod, boolean child, String note, boolean deleted) {
    }

    record ModTiles(List<ModRow> mods, int columns, int at) {
    }

    public final ModListModel model;
    public final TextField search;
    private @Nullable String found;
    public final ProfileMenu profiles;
    public final Rows<ModRow> rows;
    public final Rows<ModTiles> grid;
    private final Map<String, Part> tiles = new HashMap<>();
    private final Map<String, EasedValue> tileLit = new HashMap<>();

    private final Map<String, float[]> tileAt = new HashMap<>();
    private static final float TILE_GLIDE = 14;
    private static final int TILE_RISE = 6;

    private static final long TILES_COME_NANOS = 150_000_000L;
    private long tilesChangedAt;

    private String soughtLast = "";
    private boolean gridFromTop;

    private boolean tilesSearched;

    private final HoverMark tileMark;
    private boolean tiled;

    private boolean configurableOnly;
    private boolean small;
    private boolean detailsOnHover;

    private boolean sliders;

    private final Part titleInset = new Part();
    private int columns;

    private int filled;
    private int tiledOf = -1;
    public final Part part;
    private final ModScreen screen;
    private final ModScreenGame game;
    private final ModCatalog catalog;
    private final AheadRequests ahead;

    private final Push show = Kit.push(Lang.get("hotwire.screen.view"), this::openShowMenu).menu();

    private final Text[] findTitles = new Text[2];

    private final Part[] findRows = new Part[2];

    private final Text[] updateNotes = new Text[2];
    private String updateNote = Lang.get("hotwire.updates.check");
    private final Text counts = Kit.dim("");
    private final Text empty = Kit.dim("");
    private final Text pickedNote = Kit.dim("");
    private final Push turnOff = Kit.push("", () -> this.switchPicked(false));
    private final Push turnOn = Kit.lead("", () -> this.switchPicked(true));
    private final Drawer pickBar;

    private final Line detailsBody = Kit.column().pad(10, 10).gap(6).face(Palette.PANEL).backed();
    private final Drawer details;
    private final Part main;

    private final Line topButtons;

    private final Map<String, Boolean> wishes = new HashMap<>();
    private List<ModRow> shown = List.of();
    private Set<String> withSettings;
    private float onPart;
    private @Nullable String detailed;

    private @Nullable String anchor;
    public final Popup popup = new Popup();

    private final DoubleClick clicks = new DoubleClick();
    private @Nullable String swept;
    private boolean sweeping;

    public ModsPage(ModScreen screen, ModScreenGame game, ProfileStore store, Root root) {
        this.screen = screen;
        this.game = game;
        this.catalog = game.getCatalog();
        this.model = new ModListModel(this.catalog);
        this.ahead = new AheadRequests(game);
        this.withSettings = game.getModsWithSettings();
        this.search = new TextField(Lang.get("hotwire.screen.search_typing"), this::onSearched, this::switchPicked,
                screen::leave).clearable().typeToFocus().shortHint(Lang.get("hotwire.screen.search"));
        this.profiles = new ProfileMenu(store, this, root, this.search, this.show, this.popup,
                screen::openProfiles);
        this.small = game.isSmallRows();
        this.detailsOnHover = game.isDetailsOnHover();
        this.sliders = Palette.isSliders();
        this.titleInset.width(this.findIconInset());

        this.grid = new Rows<ModTiles>(line -> line.at() + "/" + line.columns(),
                this::makeTiles, this.findRowTall(), this.findRowGap()).hideMark().across();
        this.tileMark = new HoverMark(this.grid);
        this.grid.under(this.tileMark);
        this.grid.show(false);
        this.rows = new Rows<ModRow>(shown -> shown.mod().id(), this::makeRow, this.findRowTall(), this.findRowGap())
                .across().mark(shown -> this.isMarked(shown.mod().id()));
        root.getMenus().add(this.popup);

        this.pickBar = Kit.drawer(false, Kit.row(new Part().width(2), this.pickedNote, this.turnOff,
                Kit.push(Lang.get("hotwire.screen.unpick_all"), this::unpickAll), this.turnOn).gap(6)
                .cross(Line.Cross.CENTER), 0).hug().plain();
        this.detailsBody.grow(1);
        this.details = Kit.drawer(false, Kit.row(Kit.rule().width(1), this.detailsBody)
                .cross(Line.Cross.STRETCH), DETAILS);

        String version = game.getHotwireVersion().split("[+-]", 2)[0];
        Line name = Kit.row(new GlowTitle("Hotwire").sparking('i')).gap(3).cross(Line.Cross.END);
        if (!version.isEmpty()) {
            name.with(Kit.dim("v" + version).spare());
        }
        Line title = Kit.column(name, Kit.row(Kit.dim(Lang.get("hotwire.header.credit",
                AUTHOR)), Kit.text("❤", Palette.ACCENT)).gap(3)).gap(3).cross(Line.Cross.CENTER);

        this.topButtons = Kit.row(Kit.fitHugging(70, 170, this.profiles.menu, this.profiles.naming)
                .height(Push.HEIGHT), this.show).gap(4);

        Line header = Kit.row(Kit.balanced(Kit.row(this.titleInset, title, Kit.space()),
                Kit.fit(this.search).width(80).height(20).most(180),
                Kit.row(Kit.space(), Kit.gate(this.topButtons, () -> !this.details.isOpen())), 4).grow(1),
                new Part().width(Scroll.GUTTER)).pad(12, 0);
        this.rows.glowTo(() -> header.getY() + header.getHeight());
        this.grid.glowTo(() -> header.getY() + header.getHeight());
        this.main = Kit.column(this.empty, this.rows, this.grid).pad(12, 0).gap(8).grow(1);

        Line footer = Kit.column(Kit.row(Kit.row(Kit.centered(Kit.row(this.counts, this.pickBar)
                .cross(Line.Cross.CENTER).pad(6, 2).shaded(), this.counts, this.pickBar, this.details))
                .pad(12, 1).grow(1), SidePane.room(this.details)),
                Kit.meter(() -> this.onPart)).cross(Line.Cross.STRETCH);

        Part page = new SidePane(Kit.column(new Part().height(2), header, Kit.row(this.main,
                SidePane.room(this.details)).cross(Line.Cross.STRETCH).grow(1)).gap(8).cross(Line.Cross.STRETCH),
                this.details);

        this.rows.endRoom(24);
        this.grid.endRoom(24);
        this.part = new Overlay(page, footer);
        this.headFindRows();
        this.refilter();
        if (game.isModsInColumns()) {
            this.setTiled(true, false);
        }
    }

    private Part makeTiles(ModTiles line) {
        Line tiles = Kit.row().gap(COLUMN_GAP).cross(Line.Cross.STRETCH);
        line.mods().forEach(shown -> tiles.with(this.makeTile(shown).width(0).grow(1)));
        for (int more = line.mods().size(); more < line.columns(); more++) {
            tiles.with(Kit.space().width(0).grow(1));
        }
        return tiles;
    }

    private Part makeTile(ModRow shown) {
        ModStatus mod = shown.mod();
        String id = mod.id();

        Part tile = new Tile(id, this.makeRow(shown));
        this.tiles.put(id, tile);
        return tile;
    }

    private final class Tile extends Part {
        private final String id;
        private final Part inner;
        private final EasedValue lit;
        private final float[] at;

        Tile(String id, Part inner) {
            this.id = id;
            this.inner = this.add(inner);
            this.lit = ModsPage.this.tileLit.computeIfAbsent(id, made -> EasedValue.ofSpeed(16));
            this.at = ModsPage.this.tileAt.computeIfAbsent(id, made -> new float[] {Float.NaN, 0, 0, 0, 1});
        }

        @Override
        public void measure(Canvas canvas, int room) {
            this.inner.measure(canvas, room);
            this.hugWidth = this.inner.findWidth();
            this.hugHeight = this.inner.findHeight();
        }

        @Override
        protected void place(Canvas canvas) {
            this.inner.lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
        }

        @Override
        public void step(float dt) {
            this.lit.to(ModsPage.this.isMarked(this.id) ? 1 : 0);
            this.lit.step(dt);
            ModsPage.this.tileMark.note(this);

            if (this.isNewest() && !Float.isNaN(this.at[0])) {
                float k = EasedValue.computeFactor(TILE_GLIDE, dt);
                this.at[0] += (this.at[2] - this.at[0]) * k;
                this.at[1] += (this.at[3] - this.at[1]) * k;
                this.at[4] += (1 - this.at[4]) * k;
                this.inner.setAlpha(this.at[4]);
            }
            super.step(dt);
        }

        @Override
        protected void paint(Canvas canvas, float alpha) {
            int x = this.getX();
            int y = this.getY();
            int right = x + this.getWidth();
            int bottom = y + this.getHeight();
            float lit = this.lit.getValue();
            float goingX = x;
            float goingY = y + ModsPage.this.grid.getScrolledRounded();

            boolean newest = this.isNewest();
            if (newest && (Float.isNaN(this.at[0]) || Math.abs(goingX - this.at[2]) > 1
                    || Math.abs(goingY - this.at[3]) > 1)) {
                this.arrive(goingX, goingY);
            }
            if (newest) {
                this.at[2] = goingX;
                this.at[3] = goingY;
            }

            canvas.pushShift(newest ? this.at[0] - goingX : 0,
                    newest ? this.at[1] - goingY + (1 - this.at[4]) * TILE_RISE : 0);
            float in = newest ? alpha * this.at[4] : alpha;

            canvas.pushShift(this.inner.getWobbleX(), this.inner.getWobbleY());
            if (Palette.textured) {
                Palette.card(canvas, x, y, right, bottom, Math.max(lit, this.getHoverGlow()), this.inner.getHeldGlow(),
                        in);
            }
            if (lit > 0.01f) {
                Palette.picked(canvas, x, y, right, bottom, in * lit);
            }
            canvas.popShift();
        }

        private boolean isNewest() {
            return ModsPage.this.tiles.get(this.id) == this;
        }

        private void arrive(float goingX, float goingY) {
            boolean changed = System.nanoTime() - ModsPage.this.tilesChangedAt < TILES_COME_NANOS;
            float across = Math.abs(this.at[0] - goingX);
            float down = Math.abs(this.at[1] - goingY);
            boolean near = Math.min(across, down) < 1
                    && down < this.getHeight() * (ModsPage.this.tilesSearched ? 0.6f : 1.5f);
            if (!changed || !near) {
                this.at[4] = changed ? 0 : Float.isNaN(this.at[0]) ? 1 : this.at[4];
                this.at[0] = goingX;
                this.at[1] = goingY;
                this.inner.setAlpha(this.at[4]);
            }
        }

        @Override
        protected void paintOver(Canvas canvas, float alpha) {
            canvas.popShift();
        }
    }

    private int findRowTall() {
        return this.small ? SMALL_ROW : ROW;
    }

    private int findIconInset() {
        return this.small ? ROW_INSET : ICON_INSET;
    }

    private int findRowGap() {
        return this.small ? SMALL_GAP : GAP;
    }

    private void resizeRows() {
        boolean onHover = this.game.isDetailsOnHover();
        if (this.small == this.game.isSmallRows() && onHover == this.detailsOnHover
                && this.sliders == Palette.isSliders()) {
            return;
        }
        this.sliders = Palette.isSliders();
        this.small = this.game.isSmallRows();
        this.detailsOnHover = onHover;
        this.titleInset.width(this.findIconInset());
        this.tileAt.clear();
        this.rows.setTall(this.findRowTall(), this.findRowGap());
        this.grid.setTall(this.findRowTall(), this.findRowGap());
        this.headFindRows();
        this.tiledOf = -1;
        this.rows.set(this.shown);
        this.retile();

        (this.tiled ? this.grid : this.rows).replay();
    }

    private boolean isMarked(String id) {
        return this.model.getPicked().contains(id);
    }

    private void setTiled(boolean tiled) {
        this.setTiled(tiled, true);
    }

    private void setTiled(boolean tiled, boolean replay) {
        if (tiled == this.tiled) {
            return;
        }
        this.tiled = tiled;
        this.tileAt.clear();
        this.game.setModsInColumns(tiled);
        this.rows.show(!tiled);
        this.grid.show(tiled);
        this.columns = 0;
        this.refilter();
        this.retile();
        this.grid.scrollToTop();
        this.rows.scrollToTop();

        if (replay) {
            (tiled ? this.grid : this.rows).replay();
        }
    }

    private void retile() {
        int across = COLUMNS;
        if (!this.tiled || (this.filled == this.tiledOf && across == this.columns)) {
            return;
        }
        this.tiledOf = this.filled;
        this.columns = across;
        List<ModTiles> lines = new ArrayList<>();
        for (int at = 0; at < this.shown.size(); at += across) {
            lines.add(new ModTiles(this.shown.subList(at, Math.min(this.shown.size(), at + across)), across,
                    lines.size()));
        }

        this.tilesChangedAt = this.tileAt.isEmpty() ? 0 : System.nanoTime();
        this.grid.set(lines, this.gridFromTop);
        this.tilesSearched = this.gridFromTop;
        this.gridFromTop = false;
    }

    private void headFindRows() {
        BooleanSupplier wanted = () -> this.search.getText().isEmpty();
        this.rows.head(this.makeFindRow(0), wanted);
        this.grid.head(this.makeFindRow(1), wanted);
    }

    private Part makeFindRow(int at) {
        int side = this.small ? IconPixels.SMALL_LIST_BOX : IconPixels.LIST_BOX;
        Text title = Kit.text(Lang.get("hotwire.find.title"));
        this.findTitles[at] = title;
        int gap = this.small ? 2 : 3;
        Part find = Kit.row(new IconTile("report", Palette.ON).width(side).height(side),
                Kit.column(title, Kit.dim(Lang.get("hotwire.find.sub"))).gap(gap).grow(1)).gap(8)
                .cross(Line.Cross.CENTER).width(0).grow(1).press((button, modifiers) -> {
                    if (button == 0 && this.screen.isIdle()) {
                        this.screen.openFindBroken();
                    }
                });
        Text note = Kit.dim(this.updateNote);
        this.updateNotes[at] = note;
        Part updates = Kit.row(new IconTile("updates", Palette.PINK).width(side).height(side),
                Kit.column(Kit.text(Lang.get("hotwire.screen.updates")), note).gap(gap).grow(1)).gap(8)
                .cross(Line.Cross.CENTER).width(0).grow(1).press((button, modifiers) -> {
                    if (button == 0) {
                        this.screen.openUpdates();
                    }
                });

        Part row = Kit.row(find, updates).gap(8).pad(this.findIconInset(), 0).cross(Line.Cross.CENTER);
        this.findRows[at] = row;
        return row;
    }

    public void setUpdates(List<UpdateOffer> offers) {
        this.updateNote = offers.isEmpty() ? Lang.get("hotwire.updates.check") : CacheFill.describeUpdates(
                offers.size(), offers.stream().mapToLong(UpdateOffer::size).sum());
        for (Text note : this.updateNotes) {
            if (note != null) {
                note.set(this.updateNote);
            }
        }
    }

    private static final class IconTile extends Part {
        private static final int BUG = 16;
        private final String sign;
        private final int tint;

        IconTile(String sign, int tint) {
            this.sign = sign;
            this.tint = tint;
        }

        @Override
        protected void paint(Canvas canvas, float alpha) {
            int x = this.getX();
            int y = this.getY();
            int side = this.getWidth();
            int top = Colors.fade(Colors.mix(this.tint, 0xFF000000, 0.55f), alpha);
            int bottom = Colors.fade(Colors.mix(this.tint, 0xFF000000, 0.7f), alpha);
            Shapes.fill(canvas, x, y, x + side, y + side, top, bottom, bottom, top);
            int bug = Math.min(BUG, side - 4);
            canvas.drawIcon(this.sign, x + (side - bug) / 2, y + (side - bug) / 2, bug,
                    Colors.fade(Palette.TEXT, alpha));
        }

        @Override
        protected boolean takesPointer() {
            return false;
        }
    }

    private Part makeRow(ModRow shown) {
        ModStatus mod = shown.mod();
        String id = mod.id();
        if (shown.deleted()) {
            Line gone = Kit.row(Kit.picture(() -> this.game.findIcon(id), mod.name(), 16),
                    Kit.column(Kit.text(mod.name(), Palette.FAINT), Kit.text(mod.version(), Palette.FAINT)).gap(3)
                            .grow(1), Kit.text(shown.note(), Palette.FAINT).spare()).gap(8).cross(Line.Cross.CENTER);
            gone.setAlpha(0.45F);
            return Kit.row(gone.grow(1)).pad(6, 0).cross(Line.Cross.CENTER);
        }
        Line row = Kit.row().gap(8).pad(this.findIconInset(), 0).cross(Line.Cross.CENTER);
        if (shown.child()) {
            row.with(new Part().width(10));
        }

        int gap = this.small ? 2 : 3;
        Part picture = Kit.picture(() -> this.game.findIcon(id), mod.name(),
                this.small ? IconPixels.SMALL_LIST_BOX : IconPixels.LIST_BOX);
        if (!mod.on()) {
            picture.setAlpha(OFF_ICON);
        }

        boolean kept = this.catalog.isProtected(id);
        List<Part> buttons = new ArrayList<>();
        if (this.hasSettings(id)) {
            buttons.add(new Glyph("settings", Palette.TEXT, row::isHovered).kept()
                    .press((button, modifiers) -> this.openSettings(id)));
        } else if (!mod.on() && this.game.canDelete(id)) {
            buttons.add(new Glyph("trash", Palette.BAD, row::isHovered)
                    .press((button, modifiers) -> this.screen.confirmDelete(id, mod.name())));
        }
        buttons.add(new Star(id, row::isHovered).press((button, modifiers) -> this.toggleFavorite(id)));
        buttons.add(new Flip(() -> this.findShownState(mod), () -> this.toggle(mod)).power()
                .struck(() -> this.findShownState(mod) && (kept
                        || this.game.findRestartOnly().contains(id)))
                .pending(() -> this.wishes.containsKey(id)).active(() -> !kept && !this.catalog.isLocked(id)));

        Part aside = Kit.row(kept ? Tag.ofAlwaysOn() : Kit.text(shown.note(), Palette.FAINT),
                this.makeTags(mod, false)).gap(8).cross(Line.Cross.CENTER);
        row.with(picture, this.describe(mod, gap, row::isHovered),
                aside.spare());
        buttons.forEach(row::with);
        if (!this.small) {
            row.with(new Part());
        }
        return row.press(new RowPress(mod));
    }

    private Part describe(ModStatus mod, int gap, BooleanSupplier hovered) {
        String version = shortenVersion(mod.version());
        String authors = this.catalog.getAuthors(mod.id());
        Part by = Kit.text(Lang.get("hotwire.row.by", authors), darkenIfOff(Palette.FAINT, mod));
        Line title = Kit.row(Kit.text(mod.name(), darkenIfOff(Palette.TEXT, mod))).gap(6);
        if (mod.library()) {
            title.with(Kit.text(Lang.get("hotwire.row.library"), darkenIfOff(Palette.PATH, mod)).spare());
        }
        int versionInk = darkenIfOff(Palette.DIM, mod);
        if (this.detailsOnHover) {
            Part under = Kit.text(version, versionInk);
            Line details = Kit.row(under).gap(6);
            if (authors.isBlank()) {
                return new Reveal(title, details, gap, hovered).grow(1);
            }
            details.with(by.grow(1));

            Part beside = Kit.text(version, versionInk).spare();
            title.with(beside);
            String byText = Lang.get("hotwire.row.by", authors);
            return new Reveal(title, details, gap, hovered).fading(beside).beforeMeasure((canvas, room) -> {
                boolean fits = canvas.measureText(version) + 6 + canvas.measureText(byText) <= room;
                under.setVisible(fits);
                beside.setVisible(!fits);
            }).grow(1);
        }
        title.with(Kit.text(version, versionInk).spare());
        return (authors.isBlank() ? Kit.column(title) : Kit.column(title, by)).gap(gap).grow(1);
    }

    private static int darkenIfOff(int ink, ModStatus mod) {
        return mod.on() ? ink : Colors.mix(ink, 0xFF000000, OFF_DARKER);
    }

    private static String shortenVersion(String version) {
        int plus = version.indexOf('+');
        return plus < 0 ? version : version.substring(0, plus);
    }

    private abstract static class CardIcon extends Part {
        static final int SIDE = 11;

        static final float SCALE = 1.25f;

        private static final float RESTING = 0.35f;
        final EasedValue hot = EasedValue.ofSpeed(18);
        private final EasedValue shown = EasedValue.ofSpeed(12);
        private final BooleanSupplier cardHovered;

        CardIcon(BooleanSupplier cardHovered) {
            this.cardHovered = cardHovered;
            this.width(SIDE).height(SIDE);
        }

        boolean isKept() {
            return false;
        }

        @Override
        public void step(float dt) {
            this.hot.to(this.isHovered() ? 1 : 0);
            this.hot.step(dt);
            this.shown.to(this.cardHovered.getAsBoolean() || this.isKept() ? 1 : RESTING);
            this.shown.step(dt);
        }

        final float findAlpha(float alpha) {
            return alpha * this.shown.getValue();
        }

        final int findGrey() {
            return Palette.textured ? Colors.mix(Palette.DIM, Palette.TEXT, this.hot.getValue())
                    : Colors.mix(Palette.PANEL_EDGE, Palette.DIM, this.hot.getValue());
        }
    }

    private static final class Glyph extends CardIcon {
        private static final int ICON = 7;
        private static final int KEPT_ICON = 9;
        private static final float KEPT_SCALE = 1.6f;

        private static final float TURN = (float) Math.PI;
        private static final float TURN_SPEED = 5.5f;

        private final EasedValue turn = EasedValue.ofSpeed(TURN_SPEED);
        private final String icon;
        private final int ink;
        private boolean kept;

        Glyph kept() {
            this.kept = true;
            return this;
        }

        @Override
        boolean isKept() {
            return this.kept;
        }

        Glyph(String icon, int ink, BooleanSupplier cardHovered) {
            super(cardHovered);
            this.icon = icon;
            this.ink = ink;
        }

        @Override
        public void step(float dt) {
            super.step(dt);
            if (this.kept) {
                this.turn.to(this.isHovered() ? 1 : 0);
                this.turn.step(dt);
            }
        }

        @Override
        protected void paint(Canvas canvas, float alpha) {
            float shown = this.findAlpha(alpha);
            if (shown <= 0.01f) {
                return;
            }

            int icon = this.kept ? KEPT_ICON : ICON;
            int middle = (SIDE - icon) / 2;
            canvas.pushScale((this.kept ? KEPT_SCALE : SCALE) + 0.25f * this.hot.getValue(), this.getX() + SIDE / 2f,
                    this.getY() + SIDE / 2f);

            float turned = this.turn.getValue();
            boolean turning = turned > 0.001f && turned < 0.999f;
            if (turning) {
                canvas.pushTurn(turned * TURN, this.getX() + SIDE / 2f, this.getY() + SIDE / 2f);
            }
            canvas.drawIcon(this.icon, this.getX() + middle, this.getY() + middle, icon,
                    Colors.fade(this.kept ? Colors.mix(Palette.DIM, this.ink, 0.35f + 0.65f * this.hot.getValue())
                            : Colors.mix(this.findGrey(), this.ink, this.hot.getValue() * 0.5f), shown));
            if (turning) {
                canvas.popScale();
            }
            canvas.popScale();
        }
    }

    private final class Star extends CardIcon {
        private final String id;

        private final EasedValue love = EasedValue.ofSpeed(10);
        private final EasedValue pop = EasedValue.ofSpeed(9);
        private boolean liked;

        Star(String id, BooleanSupplier cardHovered) {
            super(cardHovered);
            this.id = id;
            this.liked = ModsPage.this.catalog.isFavorite(id);
            this.love.snap(this.liked ? 1 : 0);
        }

        @Override
        boolean isKept() {
            return this.liked;
        }

        @Override
        public void step(float dt) {
            super.step(dt);
            boolean now = ModsPage.this.catalog.isFavorite(this.id);
            if (now && !this.liked) {
                this.pop.snap(1);
            }
            this.liked = now;
            this.love.to(now ? 1 : 0);
            this.love.step(dt);
            this.pop.to(0);
            this.pop.step(dt);
        }

        @Override
        protected void paint(Canvas canvas, float alpha) {
            float shown = this.findAlpha(alpha);
            if (shown <= 0.01f) {
                return;
            }
            float hot = this.hot.getValue();
            int pink = Colors.mix(Palette.PINK, Palette.TEXT, hot * 0.3f);

            canvas.pushScale(SCALE + 0.25f * hot + 0.35f * this.pop.getValue(), this.getX() + 5.5f, this.getY() + 6);
            canvas.drawTextFlat("\u2764", this.getX() + 1, this.getY() + 2,
                    Colors.fade(Colors.mix(this.findGrey(), pink, this.love.getValue()), shown));
            canvas.popScale();
        }
    }

    private Line makeTags(ModStatus mod, boolean library) {
        Line tags = Kit.row().gap(4);
        if (library && mod.library()) {
            tags.with(Tag.ofLibrary());
        }
        return tags.with(Kit.when(this.game::isShowingSides, Tag.ofSide(this.game.getBadges()
                .getEnvironmentOf(mod.id()))));
    }

    private boolean canSwitch(String id) {
        return !this.catalog.isProtected(id) && !this.catalog.isLocked(id);
    }

    private String describe(ModStatus mod) {
        String container = mod.container();
        if (this.catalog.isProtected(mod.id())) {
            return Lang.get("hotwire.row.always_on");
        } else if (this.catalog.isLocked(mod.id())) {
            return Lang.get("hotwire.row.locked");
        } else if (mod.on() && this.game.findRestartOnly().contains(mod.id())) {
            return Lang.get("hotwire.row.restart_only");
        } else if (container != null) {
            return Lang.get("hotwire.row.carried", container);
        } else if (this.model.getPickedForYou().contains(mod.id())) {
            return Lang.get("hotwire.row.needed");
        }
        return mod.disabled() ? Lang.get("hotwire.row.kept_off") : "";
    }

    private final class RowPress implements Part.Press {
        private final ModStatus mod;

        RowPress(ModStatus mod) {
            this.mod = mod;
        }

        @Override
        public void press(int button, int modifiers) {
            String id = this.mod.id();
            if (button == 1) {
                ModsPage.this.openMenu(this.mod);
            }
            if (button != 0) {
                return;
            }

            boolean again = ModsPage.this.clicks.isDouble(id);
            ModsPage.this.swept = id;
            ModsPage.this.pick(id, modifiers);
            ModsPage.this.sweeping = ModsPage.this.model.getPicked().contains(id);
            if (again) {
                ModsPage.this.showDetails(id.equals(ModsPage.this.detailed) ? null : id);
            }
        }

        @Override
        public void drag(double x, double y) {
            ModRow under = ModsPage.this.findRowAt(x, y);
            if (under != null && under.deleted()) {
                under = null;
            }
            String id = under == null ? ModsPage.this.swept : under.mod().id();
            if (!Objects.equals(id, ModsPage.this.swept)) {
                ModsPage.this.swept = id;
                if (ModsPage.this.model.getPicked().contains(id) != ModsPage.this.sweeping) {
                    ModsPage.this.pick(Objects.requireNonNull(id), 0);
                }
            }
        }
    }

    private @Nullable ModRow findRowAt(double x, double y) {
        if (!this.tiled) {
            return this.rows.findAt(y);
        }
        ModTiles line = this.grid.findAt(y);
        if (line == null) {
            return null;
        }
        for (ModRow shown : line.mods()) {
            Part tile = this.tiles.get(shown.mod().id());
            if (tile != null && x >= tile.getX() && x < tile.getX() + tile.getWidth()) {
                return shown;
            }
        }
        return null;
    }

    private void openMenu(ModStatus mod) {
        String id = mod.id();
        boolean idle = this.screen.isIdle();
        List<Popup.Item> items = new ArrayList<>();
        if (this.model.getPicked().contains(id) && this.model.getPicked().size() > 1) {
            int off = this.findPicked(true).size();
            int on = this.findPicked(false).size();
            if (off > 0) {
                items.add(new Popup.Item(Lang.get("hotwire.screen.turn_off_count", off), Palette.TEXT,
                        idle ? () -> this.switchPicked(false) : null).icon("power"));
            }
            if (on > 0) {
                items.add(new Popup.Item(Lang.get("hotwire.screen.turn_on_count", on), Palette.TEXT,
                        idle ? () -> this.switchPicked(true) : null).icon("power"));
            }
            items.add(new Popup.Item(Lang.get("hotwire.screen.unpick_all"), Palette.DIM, this::unpickAll)
                    .icon("dev_close"));
        } else {
            items.add(new Popup.Item(Lang.get(mod.on() ? "hotwire.screen.turn_off" : "hotwire.screen.turn_on"),
                    Palette.TEXT, idle && this.canSwitch(id) ? () -> this.toggle(mod) : null).icon("power"));
        }
        if (!id.equals(this.detailed)) {
            items.add(new Popup.Item(Lang.get("hotwire.row.details"), Palette.DIM, () -> this.showDetails(id))
                    .icon("about"));
        }
        if (this.hasSettings(id)) {
            items.add(new Popup.Item(Lang.get("hotwire.row.settings"), Palette.DIM, () -> this.openSettings(id))
                    .icon("settings"));
        }

        if (!mod.on() && this.game.canDelete(id)) {
            items.add(new Popup.Item(Lang.get("hotwire.row.delete"), Palette.BAD,
                    () -> this.screen.confirmDelete(id, mod.name())).icon("trash"));
        }
        items.add(new Popup.Item(Lang.get(this.catalog.isFavorite(id) ? "hotwire.row.unfavorite"
                : "hotwire.row.favorite"), Palette.DIM, () -> this.toggleFavorite(id)).icon("heart"));
        String project = this.game.findProjectOf(id);
        if (project != null) {
            items.add(new Popup.Item(Lang.get("hotwire.row.versions"), Palette.DIM,
                    () -> this.screen.runAfterWarning(() -> this.game.openVersions(project, mod.name())))
                    .icon("updates"));
        }
        items.add(new Popup.Item(Lang.get("hotwire.find.with"), Palette.DIM,
                idle && mod.on() ? () -> this.screen.openFindBroken(Set.of(id)) : null).icon("report"));
        Part row = Objects.requireNonNull(this.tiled ? this.tiles.get(id) : this.rows.find(id));

        this.popup.openAt(row.getPointerX() + 6, row.getPointerY() - 8, this.part.getX() + this.part.getWidth(),
                this.part.getY() + this.part.getHeight(), items);
    }

    private void unpickAll() {
        this.model.clear();
        this.refilter();
    }

    private void toggleFavorite(String id) {
        this.catalog.setFavorite(id, !this.catalog.isFavorite(id));
        this.refilter();
    }

    private void switchPicked() {
        this.switchPicked(this.findPicked(true).isEmpty());
    }

    public void refresh(long nowNanos) {
        Part find = this.findRows[1];
        if (find != null) {
            this.tileMark.note(find);
        }

        if (this.game.isModsInColumns() != this.tiled) {
            this.setTiled(!this.tiled);
        }
        boolean idle = this.screen.isIdle();
        int wide = this.part.getWidth();
        boolean whole = this.details.isOpen() && wide > 0 && wide < SMALL;
        this.details.setSize(whole ? Math.max(DETAILS, wide) : DETAILS);
        this.main.show(!whole);
        this.turnOff.active(idle);
        this.turnOn.active(idle);
        for (Text title : this.findTitles) {
            title.ink(idle ? Palette.TEXT : Palette.FAINT);
        }
        this.resizeRows();
        this.retile();
        ModRow pointed = this.tiled ? null : this.rows.findPointed();
        this.ahead.askForPointer(pointed == null || pointed.deleted() ? null : pointed.mod().id(), nowNanos, idle);
    }

    private boolean findShownState(ModStatus mod) {
        return this.wishes.getOrDefault(mod.id(), mod.on());
    }

    private void toggle(ModStatus mod) {
        if (!this.screen.isIdle()) {
            this.screen.showMessage(Lang.get("hotwire.screen.still_switching"), false);
            return;
        }
        this.wishes.put(mod.id(), !mod.on());
        List<String> containers = List.copyOf(this.catalog.getContainersOf(mod.id()));
        if (!mod.on()) {
            this.screen.turnOnAsking(List.of(mod.id()));
        } else if (containers.isEmpty()) {
            this.screen.turnOffAsking(List.of(mod.id()));
        } else {
            this.screen.offerCarried(mod.id(), containers);
        }
    }

    private int findSlot(@Nullable String id) {
        return this.shown.stream().map(row -> row.mod().id()).toList().indexOf(id);
    }

    private void pick(String id, int modifiers) {
        int from = this.findSlot(this.anchor);
        int to = this.findSlot(id);
        if ((modifiers & SHIFT) != 0 && from >= 0) {
            for (int at = Math.min(from, to); at <= Math.max(from, to); at++) {
                if (this.model.isFull()) {
                    this.screen.showMessage(Lang.get("hotwire.screen.pick_limit_stopped",
                            ModListModel.MOST_CHOSEN), true);
                    break;
                }
                this.model.pick(this.shown.get(at).mod().id());
            }
        } else if (this.model.getPicked().contains(id)) {
            if (this.model.unpick(id) instanceof ModListModel.Unpick.NeededBy needed) {
                this.screen.showMessage(Lang.get("hotwire.list.stays_ticked", this.catalog.name(id),
                        this.catalog.name(needed.owner())), false);
                return;
            }
        } else if (this.model.isFull()) {
            this.screen.showMessage(Lang.get("hotwire.screen.pick_limit", ModListModel.MOST_CHOSEN), true);
            return;
        } else if (!this.model.pick(id)) {
            return;
        }
        this.anchor = id;
        this.refilter();
        this.ahead.askForPicks(this.findPicked(true), this.findPicked(false), this.screen.isIdle());
    }

    List<String> findPicked(boolean on) {
        return this.model.getPicked().stream().filter(id -> this.catalog.isOn(id) == on).toList();
    }

    void switchPicked(boolean on) {
        List<String> ids = this.findPicked(!on);
        if (ids.isEmpty()) {
            return;
        }
        if (!this.screen.isIdle()) {
            this.screen.showMessage(Lang.get("hotwire.screen.still_switching"), false);
            return;
        }
        ids.forEach(id -> this.wishes.put(id, on));
        this.model.clear();
        this.refilter();
        if (on) {
            this.screen.turnOnAsking(ids);
        } else {
            this.screen.turnOffAsking(ids);
        }
    }

    public void clearWishes() {
        this.wishes.clear();
    }

    public void onSwitched() {
        this.wishes.clear();
        this.model.onCatalogChanged();
        this.withSettings = this.game.getModsWithSettings();
        this.refilter();
    }

    public boolean hasSettings(String id) {
        return this.withSettings.contains(id);
    }

    public void openSettings(String id) {
        if (this.screen.isIdle() && !this.game.openSettings(id)) {
            this.withSettings = this.game.getModsWithSettings();
            this.fillDetails(false);
        }
    }

    public void find(String words) {
        this.found = words;
        this.search.setText(words);
        this.onSearched(words);
    }

    public float getScrolled() {
        return (this.tiled ? this.grid : this.rows).getScrolled();
    }

    public void resumeAt(float at) {
        this.rows.resumeAt(at);
        this.grid.resumeAt(at);
    }

    public String findTyped() {
        String typed = this.search.getText();
        return typed.equals(this.found) ? "" : typed;
    }

    public void resumeSearch(String typed) {
        if (!typed.isEmpty()) {
            this.search.setText(typed);
            this.onSearched(typed);
        }
    }

    public void dropFound() {
        if (this.found != null && this.found.equals(this.search.getText())) {
            this.search.setText("");
            this.onSearched("");
        }
        this.found = null;
    }

    private void onSearched(String text) {
        if (this.model.setFilter(text)) {
            this.refilter();
        }
    }

    private void showPicked(Show choice) {
        this.model.setShowing(choice);
        this.grid.scrollToTop();
        this.rows.scrollToTop();
        this.refilter();
    }

    private String findShowLabel(Show choice) {
        int picked = this.model.getPicked().size();
        return choice == Show.SELECTED && picked > 0 ? choice.getLabel() + " (" + picked + ")" : choice.getLabel();
    }

    private void openShowMenu() {
        List<Popup.Item> items = new ArrayList<>();
        for (Show choice : SHOWS) {
            boolean now = choice == this.model.getShowing();
            items.add(Popup.tick(this.findShowLabel(choice), now, () -> this.showPicked(choice)));
        }
        items.add(Popup.SEPARATOR);
        items.add(Popup.tick(Lang.get("hotwire.screen.show_libraries"), this.model.isShowingLibraries(),
                this::toggleLibraries));
        items.add(Popup.tick(Lang.get("hotwire.screen.configurable_only"), this.configurableOnly, () -> {
            this.configurableOnly = !this.configurableOnly;
            this.grid.scrollToTop();
            this.rows.scrollToTop();
            this.refilter();
        }));
        items.add(Popup.SEPARATOR);
        items.add(Popup.tick(Lang.get("hotwire.screen.layout_list"), !this.tiled, () -> this.setTiled(false))
                .icon("layout_list"));
        items.add(Popup.tick(Lang.get("hotwire.screen.layout_columns"), this.tiled, () -> this.setTiled(true))
                .icon("layout_columns"));
        items.add(Popup.SEPARATOR);

        items.add(Popup.tick(Lang.get("hotwire.screen.cards_large"), !this.small,
                () -> this.screen.chooseSetting(HotwireSettings.ROW_SIZE, 0)));
        items.add(Popup.tick(Lang.get("hotwire.screen.cards_small"), this.small,
                () -> this.screen.chooseSetting(HotwireSettings.ROW_SIZE, 1)));
        this.popup.whole().openBelow(this.show, this.part.getX() + this.part.getWidth(),
                this.part.getY() + this.part.getHeight(), items);
    }

    private void toggleLibraries() {
        this.model.setShowingLibraries(!this.model.isShowingLibraries());
        this.refilter();
    }

    private void showDetails(@Nullable String id) {
        this.detailed = id;
        this.fillDetails(true);
    }

    private void fillDetails(boolean anew) {
        int slot = this.findSlot(this.detailed);
        this.details.open(slot >= 0);
        if (slot < 0) {
            return;
        }
        ModStatus mod = this.shown.get(slot).mod();
        String id = mod.id();
        boolean on = this.wishes.getOrDefault(id, mod.on());
        this.detailsBody.clear().with(
                Kit.row(Kit.picture(() -> this.game.findIcon(id), mod.name(), 32),
                        Kit.column(Kit.text(mod.name()).wrap(), Kit.dim(mod.version())).gap(3).grow(1)).gap(8),
                this.makeTags(mod, true).cross(Line.Cross.START), Kit.dim(mod.authors()).wrap(),
                Kit.text(id, Palette.FAINT));
        String about = this.game.findDescription(id);
        if (!about.isEmpty()) {
            this.detailsBody.with(Kit.rule(), Kit.text(about).wrap());
        }
        int needing = this.model.countDependants(id);
        if (needing > 0) {
            this.detailsBody.with(Kit.dim(needing == 1 ? Lang.get("hotwire.row.needed_by_one")
                    : Lang.get("hotwire.row.needed_by", needing)));
        }
        if (this.catalog.isProtected(id)) {
            this.detailsBody.with(Kit.text(Lang.get("hotwire.api.never"), Palette.WARN).wrap());
        } else if (this.catalog.isLocked(id)) {
            this.detailsBody.with(Kit.text(Lang.get("hotwire.row.world_locked"), Palette.WARN).wrap());
        } else if (!this.shown.get(slot).note().isEmpty()) {
            this.detailsBody.with(Kit.dim(this.shown.get(slot).note()).wrap());
        }
        HistoryLines.fillBest(this.detailsBody, BestTimes.get().find(id, true), BestTimes.get().find(id, false));
        HistoryLines.fill(this.detailsBody, this.game.findHistory(id));
        this.detailsBody.with(Kit.space(),
                Kit.push(Lang.get("hotwire.row.settings"), () -> this.openSettings(id)).show(this.hasSettings(id)),
                Kit.push(Lang.get(this.catalog.isFavorite(id) ? "hotwire.row.unfavorite" : "hotwire.row.favorite"),
                        () -> this.toggleFavorite(id)),
                Kit.lead(Lang.get(on ? "hotwire.screen.turn_off" : "hotwire.screen.turn_on"),
                        () -> this.toggle(mod)).active(this.canSwitch(id)),
                Kit.push(Lang.get("hotwire.button.close"), () -> this.showDetails(null)));
        if (anew) {
            this.detailsBody.rise();
        }
    }

    @Override
    public List<String> getRelevantIds() {
        return this.model.filterRelevant(this.game.getMods().stream().map(ModStatus::id).toList());
    }

    @Override
    public boolean isOn(String id) {
        return this.catalog.isOn(id);
    }

    @Override
    public String nameOf(String id) {
        return this.catalog.name(id);
    }

    @Override
    public void showMessage(String text, boolean bad) {
        this.screen.showMessage(text, bad);
    }

    @Override
    public void applyProfile(String name, ProfileStore.ProfilePlan plan) {
        this.game.applyProfile(name, plan);
    }

    @Override
    public void refilter() {
        Map<String, ModStatus> byId = new HashMap<>();
        List<String> all = new ArrayList<>();
        for (ModStatus mod : this.game.getMods()) {
            byId.put(mod.id(), mod);
            all.add(mod.id());
        }
        List<String> relevant = this.model.filterRelevant(all);
        int on = (int) relevant.stream().filter(this.catalog::isOn).count();
        this.counts.set(Lang.get("hotwire.header.mods_on", on, relevant.size()));
        this.onPart = relevant.isEmpty() ? 0 : on / (float) relevant.size();
        List<ModRow> now = new ArrayList<>();

        List<String> listed = this.configurableOnly ? relevant.stream().filter(this::hasSettings).toList() : relevant;
        List<String> filtered = this.model.applyFilter(listed);

        for (String id : this.tiled ? filtered : this.model.group(filtered)) {
            ModStatus mod = Objects.requireNonNull(byId.get(id));
            now.add(new ModRow(mod, !this.tiled && this.model.findGroupedUnder(id) != null, this.describe(mod), false));
        }

        String sought = this.search.getText().toLowerCase(java.util.Locale.ROOT);
        for (ModStatus gone : this.game.getDeletedMods()) {
            if (this.model.getShowing() != Show.ALL || byId.containsKey(gone.id())
                    || !gone.name().toLowerCase(java.util.Locale.ROOT).contains(sought)
                    || (gone.library() && !this.model.isShowingLibraries())) {
                continue;
            }
            int at = 0;
            for (int slot = 0; slot < now.size(); slot++) {
                ModRow row = now.get(slot);
                if (row.child() || row.mod().name().compareToIgnoreCase(gone.name()) <= 0) {
                    at = slot + 1;
                }
            }
            now.add(at, new ModRow(gone, false, Lang.get("hotwire.row.deleted"), true));
        }
        this.shown = now;
        this.filled++;
        String filter = this.search.getText();

        boolean searched = !filter.equals(this.soughtLast);
        this.soughtLast = filter;
        this.gridFromTop |= searched;
        this.rows.set(now, searched);
        this.empty.set(filter.isEmpty() ? Lang.get("hotwire.list.nothing") : Lang.get("hotwire.list.no_match", filter))
                .show(now.isEmpty());
        this.profiles.refresh(relevant, this.catalog::isOn);
        int picked = this.model.getPicked().size();
        int forYou = this.model.getPickedForYou().size();
        this.pickedNote.set(forYou == 0 ? Lang.get("hotwire.screen.picked", picked)
                : Lang.get("hotwire.screen.picked_with", picked - forYou, forYou));
        int off = this.findPicked(true).size();
        int ons = this.findPicked(false).size();
        this.turnOff.label(Lang.get("hotwire.screen.turn_off_count", off)).show(off > 0);
        this.turnOn.label(Lang.get("hotwire.screen.turn_on_count", ons)).show(ons > 0);
        this.pickBar.open(picked > 0);
        this.fillDetails(false);
    }
}
