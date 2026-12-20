package dev.moon.hotwire.ui.pages;

import dev.moon.hotwire.modrinth.ModrinthClient;
import dev.moon.hotwire.modrinth.StoreCategories;
import dev.moon.hotwire.modrinth.StoreModel;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.Root;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.Clicks;
import dev.moon.hotwire.ui.widgets.DoubleClick;
import dev.moon.hotwire.ui.widgets.Drawer;
import dev.moon.hotwire.ui.widgets.EasedValue;
import dev.moon.hotwire.ui.widgets.Flip;
import dev.moon.hotwire.ui.widgets.Flow;
import dev.moon.hotwire.ui.widgets.HoverMark;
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
import dev.moon.hotwire.ui.widgets.StoreIcons;
import dev.moon.hotwire.ui.widgets.Text;
import dev.moon.hotwire.ui.widgets.TextField;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

public final class StorePage {
    public interface Game {
        void addFromStore(String projectId, String versionId, String title);

        void queueFromStore(String projectId, String versionId, String title);

        void saveFromStore(String projectId, String versionId, String title);

        void openLink(String link);

        default void addManyFromStore(List<ModrinthClient.Hit> hits) {
            hits.forEach(hit -> this.addFromStore(hit.projectId(), "", hit.title()));
        }
    }

    private static final List<String> LOADERS = List.of("fabric", "quilt", "forge", "neoforge", "legacy-fabric",
            "ornithe", "babric", "liteloader", "rift", "modloader", "nilloader", "paper", "purpur", "spigot",
            "bukkit", "folia", "sponge", "velocity", "bungeecord", "waterfall");
    private static final List<ModrinthClient.Kind> KINDS = List.of(ModrinthClient.Kind.values());
    private static final int SIDEBAR = 132;
    private static final int ROW = 34;
    private static final int ICON = 24;

    private static final int COLUMNS = 2;
    private static final int CARD_GAP = 8;
    private static final int ROW_GAP = 4;

    public static final int MOST_PICKED = 5;

    private static final int SMALL = 470;

    private static final int NEAR = 2;

    public final Part part;
    public final StoreModel model;
    public final TextField search;
    public final StoreDetail detail;

    public final FewDownloadsSheet few = new FewDownloadsSheet();

    private final Game game;
    private final StoreIcons icons;
    public final Popup popup;
    private final String loader;
    private final String gameVersion;
    private final Line sideBody = Kit.column().pad(10, 10).gap(3);
    private final Drawer side;
    private final Line order = Kit.row();
    private final Line chips = Kit.row().gap(4);
    private final Text note = Kit.dim("");

    private final Line pages = Kit.row().gap(2);
    private final Line top;

    private final Push localPush;
    private final Push filtersPush;
    private String localLabel = "";
    private @Nullable String versionsOf;
    private String versionsTitle = "";

    private String wordsBefore = "";
    private boolean hidBefore;
    private int pageShown = -1;
    private int pagesCounted = -1;
    private boolean pagesLoading;
    private boolean pagesFailed;

    private boolean endless = true;
    private static final int MORE_WITHIN = 200;
    private final Rows<StoreModel.Card> rows;

    private final Rows<GridRow> grid;
    private final HoverMark rowsMark;
    private final HoverMark gridMark;
    private boolean detailsOnHover;
    private Consumer<Boolean> columnsPicked;
    private int columns = 1;
    private List<StoreModel.Card> gridOf = List.of();

    private final Set<String> shut = new HashSet<>();

    private final Map<String, ModrinthClient.Hit> picked = new LinkedHashMap<>();

    private @Nullable String swept;
    private boolean sweeping;

    private final Map<String, Part> columnCards = new HashMap<>();
    private final Text pickedNote = Kit.text("");
    private final Push addPicked = Kit.lead("", this::addPicked);
    private final Drawer pickBar;

    private final DoubleClick clicks = new DoubleClick();
    private final BiConsumer<String, Boolean> say;
    private final Part main;

    private boolean sidebarAsked = true;
    private boolean sidebarUnderDetail;

    private boolean sidebarSized;
    private boolean detailWasOpen;

    private volatile List<String> releases;
    private List<StoreModel.Card> shown = List.of();

    private String filtersMadeFor = "";

    public StorePage(StoreModel model, Game game, StoreIcons icons, String loader, String gameVersion, Root root,
            Runnable onEscape, Part tools, BiConsumer<String, Boolean> say) {
        this.model = model;
        this.say = say;
        this.game = game;
        this.icons = icons;
        this.loader = loader;
        this.gameVersion = gameVersion;
        this.releases = List.of(gameVersion);
        model.findGameVersions(found -> this.releases = List.copyOf(found));
        this.popup = root.getMenus().add(new Popup());
        this.detail = new StoreDetail(model, icons, game, this.popup, this.few, this::getPart);

        this.search = new TextField(Lang.get("hotwire.store.search"), model::setWords, () -> { }, () -> {
            if (this.detail.isOpen()) {
                this.detail.dismiss();
            } else {
                onEscape.run();
            }
        }).clearable().typeToFocus().shortHint(Lang.get("hotwire.screen.search"));
        this.search.setText(model.getWords());
        this.rows = new Rows<StoreModel.Card>(card -> card.hit().projectId(), this::makeRow, ROW, ROW_GAP)
                .hideMark().across();
        this.grid = new Rows<GridRow>(row -> row.cards().get(0).hit().projectId() + "/" + row.columns(),
                this::makeGridRow, ROW, ROW_GAP).hideMark().across();
        this.rowsMark = new HoverMark(this.rows);
        this.gridMark = new HoverMark(this.grid);
        this.rows.under(this.rowsMark);
        this.grid.under(this.gridMark);
        this.columnsPicked = model::setGrid;

        this.pickBar = Kit.drawer(false, Kit.row(new Part().width(2), this.pickedNote,
                Kit.push(Lang.get("hotwire.screen.unpick_all"), this::unpickAll), this.addPicked).gap(6)
                .cross(Line.Cross.CENTER), 0).hug().plain();
        Scroll sideScroll = Kit.scroll(this.sideBody).fade();
        this.side = Kit.drawer(false, Kit.row(sideScroll.grow(1), Kit.rule().width(1)).cross(Line.Cross.STRETCH),
                SIDEBAR);
        this.side.open(false);

        this.localPush = Kit.push(Lang.get("hotwire.store.local"), () -> model.setLocal(!model.isLocal()));
        this.filtersPush = Kit.push(Lang.get("hotwire.store.filters"), this::flipSidebar);
        this.top = Kit.row(Kit.balanced(Kit.row(Kit.text(Lang.get("hotwire.screen.store")).big().spare(),
                        this.filtersPush, this.localPush,
                        Kit.space()).gap(8),
                Kit.fit(this.search).width(80).height(20).most(160),
                Kit.row(Kit.space(), tools, this.order).gap(4), 4).grow(1), new Part().width(Scroll.GUTTER));
        this.rows.glowTo(() -> this.top.getY() + this.top.getHeight());
        this.grid.glowTo(() -> this.top.getY() + this.top.getHeight());

        Line footer = Kit.row(Kit.centered(Kit.row(this.pages, this.pickBar).cross(Line.Cross.CENTER).pad(4, 2)
                .shaded(), this.pages, this.pickBar)).pad(10, 3);
        this.rows.endRoom(6);
        this.grid.endRoom(6);
        this.main = new Overlay(Kit.column(new Part().height(4), this.top, this.chips, this.note, this.rows,
                this.grid).pad(10, 0).gap(6).grow(1), footer);
        this.part = new Layers(Kit.row(this.side, this.main, this.detail.part).cross(Line.Cross.STRETCH),
                this.detail.over).grow(1);
        this.showFilters();
    }

    private void flipSidebar() {
        this.sidebarAsked = !this.side.isOpen();
        this.sidebarUnderDetail = false;
        if (this.sidebarAsked && this.detail.isOpen()) {
            this.detail.dismiss();
        }
    }

    private Part getPart() {
        return this.part;
    }

    private static String nameTag(String tag) {
        return Lang.get(tag.isEmpty() ? "hotwire.store.category.all" : "hotwire.store.category." + tag);
    }

    private static List<String> splitTags(String category) {
        return category.isEmpty() ? List.of() : List.of(category.split(",", -1));
    }

    private String findFiltersState() {
        ModrinthClient client = this.model.getClient();
        return this.model.getKind() + "|" + this.model.getCategory() + "|" + this.model.getHiddenCategories() + "|"
                + client.getSide() + "|" + client.getOrder() + "|" + client.getBrowseLoader() + "|"
                + client.getBrowseVersion() + "|" + this.model.isHidingInstalled() + "|" + this.releases.size();
    }

    private void showFilters() {
        String now = this.findFiltersState();
        if (now.equals(this.filtersMadeFor)) {
            return;
        }
        this.filtersMadeFor = now;
        this.showSidebar();
        this.order.clear().with(this.makeOrder());
        this.showChips();
    }

    private void showSidebar() {
        ModrinthClient client = this.model.getClient();
        ModrinthClient.Kind kind = this.model.getKind();
        this.sideBody.clear();
        if (this.openSection("hotwire.store.browse")) {
            for (ModrinthClient.Kind each : KINDS) {
                this.sideBody.with(this.makeChoice(Lang.get("hotwire.store.kind." + each.getProjectType()),
                        each == kind, () -> this.model.setKind(each)));
            }
        }
        if (!this.openSection("hotwire.store.game")) {
        } else if (kind == ModrinthClient.Kind.DATA_PACK) {
            this.sideBody.with(Kit.text(this.gameVersion, Palette.FAINT));
        } else {
            boolean packs = kind != ModrinthClient.Kind.MOD;
            List<String> versions = new ArrayList<>(this.releases);
            if (packs) {
                versions.addFirst(ModrinthClient.ANY_VERSION);
            }
            String browsed = client.getBrowseVersion();
            this.sideBody.with(this.makeBrowse(!packs && browsed.equals(ModrinthClient.ANY_VERSION)
                    ? this.gameVersion : browsed, this.gameVersion, versions, false));
            if (kind == ModrinthClient.Kind.MOD) {
                this.sideBody.with(this.makeBrowse(client.getBrowseLoader(), this.loader, LOADERS, true));
            } else if (kind == ModrinthClient.Kind.SHADER) {
                this.sideBody.with(Kit.text("Iris", Palette.FAINT));
            }
        }
        if (kind == ModrinthClient.Kind.MOD && this.openSection("hotwire.store.runs_on")) {
            for (ModrinthClient.Side each : ModrinthClient.Side.values()) {
                this.sideBody.with(this.makeChoice(Lang.get("hotwire.store.side." + each.name().toLowerCase(
                        Locale.ROOT)), each == client.getSide(), () -> this.model.setFilters(client.getOrder(), each)));
            }
        }
        Runnable hide = () -> this.model.setHideInstalled(!this.model.isHidingInstalled());
        this.sideBody.with(Kit.row(Kit.check(this.model::isHidingInstalled, hide),
                Kit.text(Lang.get("hotwire.store.hide_installed"))).gap(5).cross(Line.Cross.CENTER).pad(0, 3)
                .press((button, modifiers) -> hide.run()));
        List<StoreCategories.Group> groups = StoreCategories.of(kind);
        List<String> alone = groups.stream().filter(group -> group.parts().isEmpty() && !group.name().isEmpty())
                .map(StoreCategories.Group::name).toList();
        if (!alone.isEmpty() && this.openSection("hotwire.store.tags")) {
            alone.forEach(tag -> this.sideBody.with(this.makeTag(tag)));
        }
        for (StoreCategories.Group group : groups) {
            if (!group.parts().isEmpty() && this.openSection("hotwire.store.section." + group.name())) {
                group.parts().forEach(tag -> this.sideBody.with(this.makeTag(tag)));
            }
        }
    }

    private boolean openSection(String key) {
        boolean open = !this.shut.contains(key);
        this.sideBody.with(Kit.row(Kit.text(Lang.get(key) + (open ? "  ▾" : "  ▸"), Palette.DIM)).pad(0, 4)
                .press((button, modifiers) -> {
                    if (!this.shut.remove(key)) {
                        this.shut.add(key);
                    }
                    this.filtersMadeFor = "";
                }));
        return open;
    }

    private Part makeChoice(String label, boolean chosen, Runnable pick) {
        return Kit.row(Kit.text((chosen ? "▸ " : "  ") + label, chosen ? Palette.ON : Palette.TEXT))
                .pad(0, 3).press((button, modifiers) -> pick.run());
    }

    private Part makeTag(String tag) {
        boolean chosen = splitTags(this.model.getCategory()).contains(tag);
        boolean hidden = this.model.getHiddenCategories().contains(tag);
        Part.Press step = (button, modifiers) -> {
            if (button == 1) {
                Clicks.play();
            }
            this.stepTag(tag, button == 1);
        };
        int ink = chosen ? Palette.ON : Palette.TEXT;
        return Kit.row(Kit.check(() -> splitTags(this.model.getCategory()).contains(tag), () -> { }).press(step),
                Kit.text(nameTag(tag) + (hidden ? "  ✕" : ""), hidden ? Palette.BAD : ink))
                .gap(5).cross(Line.Cross.CENTER).pad(0, 2)
                .press(step);
    }

    public void stepTag(String tag, boolean back) {
        if (back) {
            this.flipTagBack(tag);
        } else {
            this.flipTag(tag);
        }
    }

    private void flipTagBack(String tag) {
        List<String> chosen = new ArrayList<>(splitTags(this.model.getCategory()));
        if (this.model.getHiddenCategories().contains(tag)) {
            this.model.toggleHidden(tag);
            chosen.add(tag);
            this.model.setCategory(String.join(",", chosen));
        } else if (chosen.remove(tag)) {
            this.model.setCategory(String.join(",", chosen));
        } else {
            this.model.toggleHidden(tag);
        }
    }

    private void flipTag(String tag) {
        List<String> chosen = new ArrayList<>(splitTags(this.model.getCategory()));
        if (this.model.getHiddenCategories().contains(tag)) {
            this.model.toggleHidden(tag);
        } else if (chosen.remove(tag)) {
            this.model.setCategory(String.join(",", chosen));
            this.model.toggleHidden(tag);
        } else {
            chosen.add(tag);
            this.model.setCategory(String.join(",", chosen));
        }
    }

    private void dropTag(String tag) {
        List<String> chosen = new ArrayList<>(splitTags(this.model.getCategory()));
        chosen.remove(tag);
        this.model.setCategory(String.join(",", chosen));
    }

    private void showChips() {
        ModrinthClient client = this.model.getClient();
        List<Part> made = new ArrayList<>();
        splitTags(this.model.getCategory()).forEach(tag -> made.add(this.makeChip(nameTag(tag),
                () -> this.dropTag(tag))));
        this.model.getHiddenCategories().forEach(tag -> made.add(this.makeChip(Lang.get("hotwire.store.not_tag",
                nameTag(tag)), () -> this.model.toggleHidden(tag))));
        if (client.getSide() != ModrinthClient.Side.ANY) {
            made.add(this.makeChip(Lang.get("hotwire.store.side." + client.getSide().name().toLowerCase(Locale.ROOT)),
                    () -> this.model.setFilters(client.getOrder(), ModrinthClient.Side.ANY)));
        }
        boolean any = client.getBrowseVersion().equals(ModrinthClient.ANY_VERSION);
        if (any && this.model.getKind() != ModrinthClient.Kind.MOD) {
            made.add(this.makeChip(Lang.get("hotwire.store.any_version"),
                    () -> this.model.setBrowsing(this.loader, this.gameVersion)));
        } else if ((!any && !client.getBrowseVersion().equals(this.gameVersion))
                || !client.getBrowseLoader().equals(this.loader)) {
            made.add(this.makeChip((any ? this.gameVersion : client.getBrowseVersion()) + " "
                    + client.getBrowseLoader(), () -> this.model.setBrowsing(this.loader, this.gameVersion)));
        }
        if (made.size() > 1) {
            made.add(Kit.push(Lang.get("hotwire.store.clear_filters"), this::clearFilters));
        }
        this.chips.clear();
        if (!made.isEmpty()) {
            this.chips.with(new Flow(made.toArray(Part[]::new)).gap(4).grow(1));
        }
        this.chips.show(!made.isEmpty());
    }

    private Push makeChip(String label, Runnable drop) {
        return Kit.push(label + "  ×", drop).lead(true);
    }

    private void clearFilters() {
        ModrinthClient client = this.model.getClient();
        List.copyOf(this.model.getHiddenCategories()).forEach(this.model::toggleHidden);
        this.model.setCategory("");
        this.model.setFilters(client.getOrder(), ModrinthClient.Side.ANY);
        this.model.setBrowsing(this.loader, this.gameVersion);
    }

    private Push makeOrder() {
        Push[] button = new Push[1];
        button[0] = Kit.push(Lang.get("hotwire.store.order.default") + " ▾",
                () -> {
                    this.popup.whole();
                    this.openMenu(button[0], this.makeViewItems());
                });
        return button[0];
    }

    private List<Popup.Item> makeViewItems() {
        ModrinthClient client = this.model.getClient();
        ModrinthClient.Order now = client.getOrder();
        List<Popup.Item> items = new ArrayList<>();

        for (ModrinthClient.Order choice : ModrinthClient.Order.values()) {
            if (choice != ModrinthClient.Order.DEFAULT) {
                items.add(Popup.tick(Lang.get("hotwire.store.order." + choice.name().toLowerCase(Locale.ROOT)),

                        choice == now || (choice == ModrinthClient.Order.RELEVANCE
                                && now == ModrinthClient.Order.DEFAULT),
                        () -> this.model.setFilters(choice, client.getSide())));
            }
        }
        items.add(Popup.SEPARATOR);

        items.add(Popup.tick(Lang.get("hotwire.screen.layout_list"), !this.model.isGrid(),
                () -> this.columnsPicked.accept(false)).icon("layout_list"));
        items.add(Popup.tick(Lang.get("hotwire.screen.layout_columns"), this.model.isGrid(),
                () -> this.columnsPicked.accept(true)).icon("layout_columns"));
        return items;
    }

    private Push makeBrowse(String now, String yours, List<String> options, boolean ofLoader) {
        Push[] button = new Push[1];
        String any = Lang.get("hotwire.store.any_version");
        button[0] = Kit.push((now.equals(ModrinthClient.ANY_VERSION) ? any : now) + " ▾",
                () -> this.openMenu(button[0], options.stream().map(option ->
                new Popup.Item(option.equals(ModrinthClient.ANY_VERSION) ? any
                        : option.equals(yours) ? option + "  " + Lang.get("hotwire.store.this_game") : option,
                        option.equals(yours) ? Palette.ON : Palette.TEXT, () -> {
                            ModrinthClient client = this.model.getClient();
                            this.model.setBrowsing(ofLoader ? option : client.getBrowseLoader(),
                                    ofLoader ? client.getBrowseVersion() : option);
                        })).toList()));
        return button[0].lead(!now.equals(yours));
    }

    private void openMenu(Part by, List<Popup.Item> items) {
        this.popup.openBelow(by, this.part.getX() + this.part.getWidth(),
                this.part.getY() + this.part.getHeight(), items);
    }

    @SuppressWarnings("ReferenceEquality")
    public void refresh() {
        this.model.tick();
        this.openAskedVersions();
        this.showFilters();
        int wide = this.part.getWidth();
        if (!this.sidebarSized && wide > 0) {
            this.sidebarSized = true;
            this.sidebarAsked = wide >= SMALL;
        }
        boolean open = this.detail.isBeside();
        boolean detailOpen = this.detail.isOpen();
        if (detailOpen && !this.detailWasOpen) {
            this.sidebarUnderDetail = this.sidebarAsked;
            this.sidebarAsked = false;
        } else if (!detailOpen && this.detailWasOpen && this.sidebarUnderDetail) {
            this.sidebarAsked = true;
        }
        this.detailWasOpen = detailOpen;
        this.side.open(this.sidebarAsked);
        boolean whole = open && wide < SMALL;
        this.detail.part.setSize(whole ? Math.max(StoreDetail.WIDTH, wide) : StoreDetail.WIDTH);
        this.main.show(!whole);
        List<StoreModel.Card> cards = this.model.getCards();
        if (cards != this.shown) {
            this.shown = cards;
            this.rows.set(cards);
        }
        boolean tiled = this.model.isGrid();

        this.rows.setRowClock(-1);
        this.grid.setRowClock(-1);

        if (this.detail.isOpen() && tiled != this.detail.isPopped()) {
            this.detail.dismiss();
        }
        this.rows.show(!tiled);
        this.grid.show(tiled);
        int across = COLUMNS;
        if (tiled && (cards != this.gridOf || across != this.columns)) {
            this.gridOf = cards;
            this.columns = across;
            List<GridRow> lines = new ArrayList<>();
            for (int at = 0; at < cards.size(); at += across) {
                lines.add(new GridRow(cards.subList(at, Math.min(cards.size(), at + across)), across));
            }
            this.grid.set(lines);

            Set<String> ids = new HashSet<>();
            cards.forEach(card -> ids.add(card.hit().projectId()));
            this.columnCards.keySet().retainAll(ids);
        }
        boolean local = this.model.isLocal();
        this.localPush.show(this.model.canShowLocal());

        this.filtersPush.show(!local);
        this.order.show(!local);
        String label = Lang.get(local ? "hotwire.store.local_back" : "hotwire.store.local");
        if (!label.equals(this.localLabel)) {
            this.localLabel = label;
            this.localPush.label(label);
        }
        String failure = this.model.getFailure();
        String words = "";
        if (local && cards.isEmpty() && !this.model.isLoading()) {
            words = Lang.get("hotwire.store.local.empty");
        } else if (cards.isEmpty() && failure != null) {
            words = Lang.get("hotwire.store.failed", failure);
        } else if (this.model.isLoading() && cards.isEmpty()) {
            words = Lang.get("hotwire.store.loading");
        } else if (cards.isEmpty()) {
            words = Lang.get("hotwire.store.nothing");
        }
        this.note.set(words).ink(failure != null && cards.isEmpty() ? Palette.BAD : Palette.DIM)
                .show(!words.isEmpty());
        if (this.endless && (tiled ? this.grid : this.rows).findLeftBelow() < MORE_WITHIN) {
            this.model.showMore();
        }
        this.showPages(!cards.isEmpty());
    }

    public void whenColumnsPicked(Consumer<Boolean> picked) {
        this.columnsPicked = picked;
    }

    public void syncColumns(boolean columns) {
        if (columns != this.model.isGrid()) {
            this.model.setGrid(columns);
            (columns ? this.grid : this.rows).scrollToTop();

            (columns ? this.grid : this.rows).replay();
        }
    }

    public void setDetailsOnHover(boolean onHover) {
        if (onHover != this.detailsOnHover) {
            this.detailsOnHover = onHover;
            this.rows.setTall(ROW, ROW_GAP);
            this.grid.setTall(ROW, ROW_GAP);
            this.shown = List.of();
            this.gridOf = List.of();
            this.columns = 0;
        }
    }

    public void setEndless(boolean endless) {
        if (endless != this.endless) {
            this.endless = endless;
            this.pageShown = -1;

            this.model.showPage(0);
            this.rows.scrollToTop();
            this.grid.scrollToTop();
        }
    }

    private void showPages(boolean any) {
        int page = this.model.getPage();
        int count = this.model.countPages();
        boolean loading = this.endless && any && this.model.isLoading();

        boolean failed = this.endless && any && this.model.getFailure() != null;
        if (page == this.pageShown && count == this.pagesCounted && loading == this.pagesLoading
                && failed == this.pagesFailed) {
            return;
        }
        this.pageShown = page;
        this.pagesCounted = count;
        this.pagesLoading = loading;
        this.pagesFailed = failed;
        this.pages.clear();
        if (loading) {
            this.pages.with(Kit.dim(Lang.get("hotwire.store.loading")));
        }
        if (failed) {
            this.pages.with(Kit.push(Lang.get("hotwire.store.more_failed"), this.model::retryMore).compact());
        }
        if (count < 2 || this.endless) {
            return;
        }
        this.pages.with(this.makePage("‹", page - 1).active(page > 0));
        int last = -1;
        for (int at = 0; at < count; at++) {
            if (at == 0 || at == count - 1 || Math.abs(at - page) <= NEAR) {
                if (last >= 0 && at > last + 1) {
                    this.pages.with(Kit.dim("…"));
                }
                this.pages.with(this.makePage(Integer.toString(at + 1), at).lead(at == page));
                last = at;
            }
        }
        this.pages.with(this.makePage("›", page + 1).active(page < count - 1));
    }

    private Push makePage(String label, int page) {
        return Kit.push(label, () -> {
            this.model.showPage(page);
            this.pageShown = -1;
            this.rows.scrollToTop();
            this.grid.scrollToTop();
        }).compact().solid();
    }

    private Part makeRow(StoreModel.Card card) {
        return new Result(card, false);
    }

    record GridRow(List<StoreModel.Card> cards, int columns) {
    }

    private Part makeGridRow(GridRow row) {
        Line line = Kit.row().gap(CARD_GAP).cross(Line.Cross.STRETCH);
        for (StoreModel.Card card : row.cards()) {
            Part shown = new Result(card, true).grow(1);
            this.columnCards.put(card.hit().projectId(), shown);
            line.with(shown);
        }
        for (int more = row.cards().size(); more < row.columns(); more++) {
            line.with(Kit.space());
        }
        return line;
    }

    private boolean isLit(String projectId) {
        return this.picked.containsKey(projectId) || this.detail.isShowing(projectId);
    }

    private boolean canPick(StoreModel.Card card) {
        return this.model.canAdd() && !this.model.isShowingPacks() && !card.installed() && card.update() == null
                && !this.model.isQueuedProject(card.hit().projectId());
    }

    private void pressResult(StoreModel.Card card, int button) {
        ModrinthClient.Hit hit = card.hit();
        String id = hit.projectId();
        this.swept = null;

        if (id.startsWith(StoreModel.FILE)) {
            return;
        }
        if (button == 1 || !this.canPick(card)) {
            if (this.detail.isShowing(id)) {
                this.detail.dismiss();
            } else {
                this.detail.open(hit);
            }
            return;
        }
        if (button != 0) {
            return;
        }
        boolean again = this.clicks.isDouble(id);
        if (this.picked.remove(id) == null) {
            if (this.picked.size() >= MOST_PICKED) {
                if (again) {
                    this.detail.open(hit);
                } else {
                    this.say.accept(Lang.get("hotwire.store.picked_most", MOST_PICKED), true);
                }
                return;
            }
            this.picked.put(id, hit);
        }
        this.swept = id;
        this.sweeping = this.picked.containsKey(id);
        if (again) {
            this.detail.open(hit);
        }
        this.showPicked();
    }

    private final class ResultPress implements Part.Press {
        private final StoreModel.Card card;

        ResultPress(StoreModel.Card card) {
            this.card = card;
        }

        @Override
        public void press(int button, int modifiers) {
            StorePage.this.pressResult(this.card, button);
        }

        private boolean moved;

        @Override
        public void release() {
            if (this.moved) {
                this.moved = false;
                StorePage.this.model.applyPackOrder();
            }
        }

        @Override
        public void drag(double x, double y) {
            StorePage page = StorePage.this;
            StoreModel.Card under = page.findCardAt(x, y);
            if (under != null && page.model.movePackTo(this.card.hit().projectId(), under.hit().projectId())) {
                this.moved = true;
                return;
            }
            if (page.swept == null || under == null || under.hit().projectId().equals(page.swept)) {
                return;
            }
            String id = under.hit().projectId();
            page.swept = id;
            if (!page.canPick(under) || page.picked.containsKey(id) == page.sweeping) {
                return;
            }
            if (page.sweeping && page.picked.size() < MOST_PICKED) {
                page.picked.put(id, under.hit());
            } else if (!page.sweeping) {
                page.picked.remove(id);
            }
            page.showPicked();
        }
    }

    private StoreModel.@Nullable Card findCardAt(double x, double y) {
        if (!this.model.isGrid()) {
            return this.rows.findAt(y);
        }
        GridRow line = this.grid.findAt(y);
        if (line == null) {
            return null;
        }
        for (StoreModel.Card card : line.cards()) {
            Part shown = this.columnCards.get(card.hit().projectId());
            if (shown != null && x >= shown.getX() && x < shown.getX() + shown.getWidth()) {
                return card;
            }
        }
        return null;
    }

    public void showVersions(String projectId, String title) {
        this.wordsBefore = this.search.getText();
        this.hidBefore = this.model.isHidingInstalled();

        if (this.hidBefore) {
            this.model.setHideInstalled(false);
        }
        this.model.setWords(title);
        this.search.setText(title);
        this.versionsOf = projectId;
        this.versionsTitle = title;
    }

    private void openAskedVersions() {
        String asked = this.versionsOf;
        if (asked == null || this.model.isSearching()) {
            return;
        }
        this.versionsOf = null;
        StoreModel.Card card = this.model.getCardsByProject().get(asked);
        this.detail.openVersions(card != null ? card.hit()
                : new ModrinthClient.Hit(asked, "", this.versionsTitle, "", "", 0, "", List.of(), ""));
        if (this.hidBefore) {
            this.model.setHideInstalled(true);
        }
        this.model.setWords(this.wordsBefore);
        this.search.setText(this.wordsBefore);
    }

    public void pressResult(String projectId) {
        StoreModel.Card card = this.model.getCardsByProject().get(projectId);
        if (card != null) {
            this.pressResult(card, 0);
        }
    }

    public List<String> getPicked() {
        return List.copyOf(this.picked.keySet());
    }

    private void unpickAll() {
        this.picked.clear();
        this.showPicked();
    }

    private void showPicked() {
        int count = this.picked.size();
        this.pickedNote.set(Lang.get(count == MOST_PICKED ? "hotwire.store.picked_most" : "hotwire.screen.picked",
                count));
        this.addPicked.label(Lang.get("hotwire.store.add_count", count));
        this.pickBar.open(count > 0);
    }

    public void addPicked() {
        List<ModrinthClient.Hit> hits = this.picked.values().stream().filter(hit -> !this.model.isInstalledProject(
                hit.projectId()) && !this.model.isQueuedProject(hit.projectId())).toList();
        this.unpickAll();
        this.askFew(hits, 0);
    }

    private void askFew(List<ModrinthClient.Hit> hits, int at) {
        if (at < hits.size()) {
            this.few.run(hits.get(at), () -> this.askFew(hits, at + 1));
        } else if (!hits.isEmpty()) {
            this.game.addManyFromStore(hits);
        }
    }

    public boolean openPage(String projectId) {
        StoreModel.Card card = this.model.getCardsByProject().get(projectId);
        if (card != null) {
            this.detail.open(card.hit());
        }
        return card != null;
    }

    public void queueFromStoreNow(String projectId, String versionId) {
        this.game.queueFromStore(projectId, versionId, projectId);
    }

    private String findUpdateOf(StoreModel.Card card) {
        ModrinthClient.Version update = card.update();
        return update == null ? "" : update.id();
    }

    static List<Popup.Item> makeDownloads(StoreModel model, Game game, ModrinthClient.Hit hit, String versionId,
            FewDownloadsSheet few) {
        String id = hit.projectId();
        StoreModel.Card card = model.getCardsByProject().get(id);
        boolean installed = model.isInstalledProject(id) || (card != null && card.installed());
        List<Popup.Item> items = new ArrayList<>();
        if (model.canAdd() && !installed && !model.isQueuedProject(id)) {
            items.add(new Popup.Item(Lang.get("hotwire.store.download.next_start"), Palette.TEXT,
                    () -> few.run(hit, () -> game.queueFromStore(id, versionId, hit.title()))).icon("download"));
        }
        items.add(new Popup.Item(Lang.get("hotwire.store.download.to_folder"), Palette.TEXT,
                () -> few.run(hit, () -> game.saveFromStore(id, versionId, hit.title()))).icon("folder"));
        return items;
    }

    static Part makeDownloadCount(long downloads) {
        if (downloads < 0) {
            return new Part();
        }

        return Kit.text("↓ " + describeDownloads(downloads),
                downloads < FewDownloadsSheet.FEW ? Palette.WARN : Palette.DIM);
    }

    static String describeDownloads(long downloads) {
        if (downloads >= 1_000_000) {
            return String.format(Locale.ROOT, "%.1fM", downloads / 1_000_000d).replace(".0M", "M");
        }
        return downloads >= 1_000 ? downloads / 1_000 + "K" : String.valueOf(downloads);
    }

    private static final class Layers extends Part {
        private final Part under;
        private final Part top;

        Layers(Part under, Part top) {
            this.under = this.add(under);
            this.top = this.add(top);
        }

        @Override
        public void measure(Canvas canvas, int room) {
            this.under.measure(canvas, room);
            this.top.measure(canvas, room);
            this.hugWidth = this.under.findWidth();
            this.hugHeight = this.under.findHeight();
        }

        @Override
        protected void place(Canvas canvas) {
            this.under.lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
            this.top.lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
        }
    }

    private static final class StateWord extends Part {
        private final Part word;

        StateWord(boolean on) {
            this.word = this.add(Kit.dim(Lang.get(on ? "hotwire.store.pack.on" : "hotwire.store.pack.off")));
        }

        @Override
        public void measure(Canvas canvas, int room) {
            this.word.measure(canvas, room);
            this.hugWidth = Math.max(canvas.measureText(Lang.get("hotwire.store.pack.on")),
                    canvas.measureText(Lang.get("hotwire.store.pack.off")));
            this.hugHeight = this.word.findHeight();
        }

        @Override
        protected void place(Canvas canvas) {
            int wide = this.word.findWidth();
            this.word.lay(canvas, this.getX() + this.getWidth() - wide, this.getY(), wide, this.getHeight());
        }
    }

    private final class Result extends Part {
        private final EasedValue hot = EasedValue.ofSpeed(14);
        private final EasedValue lit = EasedValue.ofSpeed(16);
        private final Line inner;
        private final String id;
        private final boolean tile;

        Result(StoreModel.Card card, boolean tile) {
            ModrinthClient.Hit hit = card.hit();
            this.id = hit.projectId();
            this.tile = tile;
            Part picture = Kit.picture(() -> hit.iconUrl().isEmpty() ? null
                    : StorePage.this.icons.find(hit.projectId(), hit.iconUrl()), hit.title(), ICON);

            Part author = Kit.text(hit.author(), Palette.FAINT).lines(1);
            Part middle;
            if (tile) {
                middle = StorePage.this.detailsOnHover
                        ? new Reveal(Kit.text(hit.title()).lines(1),
                                Kit.row(makeDownloadCount(hit.downloads()), author.grow(1)).gap(6), 4,
                                this::isHovered).grow(1)
                        : Kit.column(Kit.row(Kit.text(hit.title()).lines(1),
                                makeDownloadCount(hit.downloads()).spare()).gap(6), author).gap(4).grow(1);
            } else {
                Part description = Kit.dim(hit.description()).lines(1);
                middle = StorePage.this.detailsOnHover
                        ? new Reveal(Kit.text(hit.title()).lines(1), Kit.row(makeDownloadCount(hit.downloads()),
                                author.spare(), description.grow(1)).gap(6), 4, this::isHovered).grow(1)
                        : Kit.column(Kit.row(Kit.text(hit.title()).lines(1),
                                makeDownloadCount(hit.downloads()).spare(), author.spare()).gap(6), description)
                                .gap(4).grow(1);
            }
            this.inner = this.add(Kit.row(picture, middle, new Action(card)).gap(8).pad(8, 5)
                    .cross(Line.Cross.CENTER));
            this.press(new ResultPress(card));
        }

        @Override
        public void step(float dt) {
            this.hot.to(this.isHovered() ? 1 : 0);
            this.hot.step(dt);
            this.lit.to(StorePage.this.isLit(this.id) ? 1 : 0);
            this.lit.step(dt);
            (this.tile ? StorePage.this.gridMark : StorePage.this.rowsMark).note(this);
            super.step(dt);
        }

        @Override
        public void measure(Canvas canvas, int room) {
            this.inner.measure(canvas, room);

            this.hugWidth = this.tile ? 0 : this.inner.findWidth();
            this.hugHeight = ROW;
        }

        @Override
        protected void place(Canvas canvas) {
            this.inner.lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
        }

        @Override
        protected void paint(Canvas canvas, float alpha) {
            float hot = this.hot.getValue();
            int x = this.getX();
            int y = this.getY();

            if (Palette.textured) {
                Palette.card(canvas, x, y, x + this.getWidth(), y + this.getHeight(),
                        Math.max(hot, this.lit.getValue()), this.getHeldGlow(), alpha);
            }

            float lit = alpha * this.lit.getValue();
            if (lit > 0.01f) {
                Palette.picked(canvas, x, y, x + this.getWidth(), y + this.getHeight(), lit);
            }
        }
    }

    private final class Action extends Part {
        private static final String UPDATE_AND = "update ";
        private final StoreModel.Card card;
        private String state = "";
        private @Nullable Part shown;

        Action(StoreModel.Card card) {
            this.card = card;
            this.height(Push.HEIGHT);
        }

        private String findState() {
            StoreModel model = StorePage.this.model;
            String id = this.card.hit().projectId();
            if (model.isShowingPacks()) {
                StoreModel.PackState pack = model.findPackState(id);
                boolean newer = id.startsWith(StoreModel.FILE) && this.card.update() != null
                        && pack != StoreModel.PackState.DOWNLOADING;
                return (newer ? UPDATE_AND : "") + pack.name();
            }
            if (!model.canAdd()) {
                return "";
            }
            if (model.isQueuedProject(id)) {
                return "queued";
            }
            return this.card.update() != null ? "update" : this.card.installed() ? "installed" : "add";
        }

        private Part make(String state) {
            StoreModel model = StorePage.this.model;
            ModrinthClient.Hit hit = this.card.hit();

            ModrinthClient.Version newer = this.card.update();
            if (state.startsWith(UPDATE_AND) && newer != null) {
                return Kit.row(Kit.lead(Lang.get("hotwire.store.update"),
                        () -> model.updatePack(hit.projectId(), newer)),
                        this.make(state.substring(UPDATE_AND.length()))).gap(6).cross(Line.Cross.CENTER);
            }
            Runnable add = () -> StorePage.this.few.run(hit, () -> StorePage.this.game.addFromStore(
                    hit.projectId(), StorePage.this.findUpdateOf(this.card), hit.title()));
            return switch (state) {
                case "add" -> Kit.lead(Lang.get("hotwire.store.add"), add);
                case "update" -> Kit.lead(Lang.get("hotwire.store.update"), add);
                case "MISSING" -> Kit.lead(Lang.get("hotwire.store.download"), add);
                case "ON", "OFF" -> {
                    Part flip = Kit.row(new StateWord(state.equals("ON")), new Flip(() -> state.equals("ON"),
                            () -> model.togglePack(hit.projectId()))).gap(6).cross(Line.Cross.CENTER);

                    yield hit.projectId().startsWith(StoreModel.FILE)
                            && model.getKind() == ModrinthClient.Kind.RESOURCE_PACK
                            ? Kit.row(Kit.row(Kit.push("\u2191", () -> model.movePack(hit.projectId(), -1)),
                                    Kit.push("\u2193", () -> model.movePack(hit.projectId(), 1))).gap(6), flip)
                                    .gap(12).cross(Line.Cross.CENTER)
                            : flip;
                }
                case "" -> new Part();
                default -> Kit.text(Lang.get(switch (state) {
                    case "queued" -> "hotwire.store.queued";
                    case "DOWNLOADING" -> "hotwire.store.pack.downloading";
                    case "NEEDS_WORLD" -> "hotwire.store.pack.needs_world";
                    default -> "hotwire.store.installed";
                }), Palette.FAINT);
            };
        }

        @Override
        public void step(float dt) {
            String now = this.findState();
            if (this.shown == null || !now.equals(this.state)) {
                if (this.shown != null) {
                    this.remove(this.shown);
                }
                this.state = now;
                this.shown = this.add(this.make(now));
                markChanged();
            }
            super.step(dt);
        }

        @Override
        public void measure(Canvas canvas, int room) {
            Part inner = this.shown;
            if (inner != null) {
                inner.measure(canvas, room);
                this.hugWidth = inner.findWidth();
            }
        }

        @Override
        protected void place(Canvas canvas) {
            Part inner = this.shown;
            if (inner != null) {
                inner.lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
            }
        }
    }
}
