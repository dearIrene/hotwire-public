package hotswap.mod;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import hotswap.agent.HotswapAgent;
import hotswap.modrinth.ModDownloader;
import hotswap.modrinth.ModrinthClient;
import hotswap.modrinth.Settings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The Hotswap menu, opened with H. Two tabs:
 *
 *   Store      search Modrinth; press the green Get button to add a mod to your mods folder
 *   Installed  every mod Forge has loaded, with an Off/On switch; plus mods turned off earlier
 *
 * Both lists scroll: use the mouse wheel, or click on the scrollbar on the right.
 * Downloads and searches run on background threads, so the game never waits for the network.
 *
 * This class extends Minecraft's Screen, so it exists only on the game client. It is loaded
 * by ClientMenu, which is loaded only on the client. Servers never load it.
 */
final class HotswapScreen extends Screen {

    private static final int STORE = 0;
    private static final int INSTALLED = 1;
    private static final int ROW_HEIGHT = 12;
    private static final int LIST_TOP = 84;
    private static final int BOTTOM_RESERVED = 90;   // space kept free at the bottom for status + Done
    private static final int GLFW_KEY_ENTER = 257;
    private static final int STATUS_SHOWN = 4;
    private static final int STATUS_KEEP = 60;
    private static final int BAR_WIDTH = 4;
    private static final int BAR_MARGIN = 6;         // gap between the list and the scrollbar
    private static final int BTN_W = 40;             // the buttons at the right of each row
    private static final int BTN_H = 10;

    /** One line of the Installed tab. jarName is null when there is no switch for the row. */
    private static final class InstalledRow {
        final String text;
        final String jarName;
        final boolean disabled;       // in hotswap/disabled: shows an On button
        final boolean pendingOff;     // marked Off, applies when the game closes
        String modId = "";

        InstalledRow(String text, String jarName, boolean disabled, boolean pendingOff) {
            this.text = text;
            this.jarName = jarName;
            this.disabled = disabled;
            this.pendingOff = pendingOff;
        }
    }

    private final Object lock = new Object();
    private final List<ModrinthClient.Hit> hits = new ArrayList<>();
    private final List<InstalledRow> installed = new ArrayList<>();
    private final List<String> status = new ArrayList<>();
    private volatile boolean busy;
    private int tab = STORE;
    private int scroll;                               // index of the first visible row

    private EditBox search;
    private Button searchButton;

    HotswapScreen() {
        super(Component.m_237113_("Hotswap"));  // literal (m_237113_)
    }

    private static Path gameDir() {
        return Paths.get(System.getProperty("user.dir"));
    }

    // ------------------------------------------------------------------
    // Layout (everything is worked out from the current window size)
    // ------------------------------------------------------------------

    private int listWidth() {
        return Math.min(340, this.f_96543_ - 20);  // width (inferred) (f_96543_)
    }

    private int listLeft() {
        return (this.f_96543_ - listWidth()) / 2;  // width (inferred) (f_96543_)
    }

    private int visibleRows() {
        return Math.max(1, (this.f_96544_ - BOTTOM_RESERVED - LIST_TOP) / ROW_HEIGHT);  // height (inferred) (f_96544_)
    }

    private int listHeight() {
        return visibleRows() * ROW_HEIGHT;
    }

    private int barLeft() {
        return listLeft() + listWidth() - BAR_MARGIN - BAR_WIDTH;
    }

    private int buttonLeft() {
        return barLeft() - 4 - BTN_W;
    }

    private int rowCount() {
        synchronized (lock) {
            return tab == STORE ? hits.size() : installed.size();
        }
    }

    private int maxScroll() {
        return Math.max(0, rowCount() - visibleRows());
    }

    private void clampScroll() {
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
    }

    // ------------------------------------------------------------------
    // Setup
    // ------------------------------------------------------------------

    @Override
    protected void m_7856_() {  // init (m_7856_)
        int cx = this.f_96543_ / 2;  // width (inferred) (f_96543_)
        int h = this.f_96544_;  // height (inferred) (f_96544_)

        addButton("Store", cx - 104, 24, 100, 20, b -> showTab(STORE));
        addButton("Installed", cx + 4, 24, 100, 20, b -> showTab(INSTALLED));

        search = new EditBox(this.f_96547_, cx - 150, 56, 240, 20, Component.m_237113_("Search Modrinth"));  // font (f_96547_)
        this.m_142416_(search);  // addRenderableWidget (m_142416_)
        searchButton = addButton("Search", cx + 96, 56, 54, 20, b -> startSearch());

        addButton("Done", cx - 50, h - 26, 100, 20, b -> this.m_7379_());  // onClose (m_7379_)

        showTab(tab);
    }

    private Button addButton(String text, int x, int y, int width, int height, Button.OnPress press) {
        Button button = Button.m_253074_(Component.m_237113_(text), press)  // builder (m_253074_)
                .m_252987_(x, y, width, height)  // bounds (m_252987_)
                .m_253136_();  // build (m_253136_)
        return this.m_142416_(button);  // addRenderableWidget (m_142416_)
    }

    private void showTab(int newTab) {
        tab = newTab;
        scroll = 0;
        boolean store = newTab == STORE;
        search.f_93624_ = store;  // visible (f_93624_)
        searchButton.f_93624_ = store;  // visible (f_93624_)
        if (!store) {
            refreshInstalled();
        }
    }

    @Override
    public void m_7379_() {  // onClose (m_7379_)
        Minecraft.m_91087_().m_91152_(null);  // getInstance (m_91087_)
    }

    @Override
    public boolean m_7043_() {  // isPauseScreen (m_7043_)
        return false;   // the game keeps running behind the menu
    }

    // ------------------------------------------------------------------
    // Drawing
    // ------------------------------------------------------------------

    @Override
    public void m_88315_(GuiGraphics g, int mouseX, int mouseY, float partialTick) {  // render (m_88315_)
        super.m_88315_(g, mouseX, mouseY, partialTick);   // draws the buttons and the search box

        int w = this.f_96543_;  // width (inferred) (f_96543_)
        int h = this.f_96544_;  // height (inferred) (f_96544_)
        int left = listLeft();
        int listWidth = listWidth();
        int visible = visibleRows();
        clampScroll();

        centered(g, "Hotswap", 8, 0xFFFFFF);
        g.m_280509_(left - 4, LIST_TOP - 4, left + listWidth + 4, h - BOTTOM_RESERVED + 4, 0x90000000);  // fill (m_280509_)

        int count;
        if (tab == STORE) {
            List<ModrinthClient.Hit> shown;
            synchronized (lock) {
                shown = new ArrayList<>(hits);
            }
            count = shown.size();
            if (shown.isEmpty()) {
                g.m_280488_(this.f_96547_, "Type a mod name above and press Search.", left, LIST_TOP, 0xAAAAAA);  // drawString (m_280488_)
            }
            for (int i = 0; i < visible && scroll + i < count; i++) {
                ModrinthClient.Hit hit = shown.get(scroll + i);
                String line = hit.title + "  [" + hit.slug + "]  " + formatCount(hit.downloads) + " downloads";
                int rowY = LIST_TOP + i * ROW_HEIGHT;
                g.m_280488_(this.f_96547_, fit(line, listWidth - 16 - BTN_W - 8), left + 4, rowY, 0xFFFFFF);  // drawString (m_280488_)
                drawButton(g, rowY, mouseX, mouseY, "Get", 0xFF2E7D32, 0xFF4CAF50);
            }
        } else {
            List<InstalledRow> shown;
            synchronized (lock) {
                shown = new ArrayList<>(installed);
            }
            count = shown.size();
            g.m_280488_(this.f_96547_, loadedCount(shown) + " mods loaded in Forge", left, 56, 0xAAAAAA);  // drawString (m_280488_)
            for (int i = 0; i < visible && scroll + i < count; i++) {
                InstalledRow row = shown.get(scroll + i);
                int rowY = LIST_TOP + i * ROW_HEIGHT;
                g.m_280488_(this.f_96547_, fit(row.text, listWidth - 16 - BTN_W - 8), left + 4, rowY,  // drawString (m_280488_)
                        row.disabled ? 0xAAAAAA : 0xFFFFFF);
                if (row.disabled) {
                    drawButton(g, rowY, mouseX, mouseY, "On", 0xFF2E7D32, 0xFF4CAF50);
                } else if (row.jarName != null) {
                        drawButton(g, rowY, mouseX, mouseY, "Off", 0xFFB71C1C, 0xFFE53935);
                }
            }
        }

        drawScrollbar(g, count, visible);

        // Status lines (most recent last) just above the Done button.
        List<String> lines;
        synchronized (lock) {
            int from = Math.max(0, status.size() - STATUS_SHOWN);
            lines = new ArrayList<>(status.subList(from, status.size()));
        }
        int y = h - 74;
        for (String line : lines) {
            g.m_280488_(this.f_96547_, fit(line, listWidth), left, y, 0xBBBBBB);  // drawString (m_280488_)
            y += 10;
        }
    }

    private static int loadedCount(List<InstalledRow> rows) {
        int n = 0;
        for (InstalledRow row : rows) {
            if (!row.disabled) {
                n++;
            }
        }
        return n;
    }

    /** A small button at the right of a row. */
    private void drawButton(GuiGraphics g, int rowY, int mouseX, int mouseY, String label, int color, int hoverColor) {
        int x = buttonLeft();
        int y = rowY + 1;
        boolean hover = mouseX >= x && mouseX < x + BTN_W && mouseY >= y && mouseY < y + BTN_H;
        g.m_280509_(x, y, x + BTN_W, y + BTN_H, hover ? hoverColor : color);  // fill (m_280509_)
        g.m_280137_(this.f_96547_, label, x + BTN_W / 2, y + 1, 0xFFFFFF);  // drawCenteredString (m_280137_)
    }

    /** A thin bar on the right of the list. Only drawn when the list is longer than the screen. */
    private void drawScrollbar(GuiGraphics g, int count, int visible) {
        if (count <= visible) {
            return;
        }
        int x = barLeft();
        int top = LIST_TOP;
        int track = visible * ROW_HEIGHT;
        int thumb = Math.max(8, track * visible / count);
        int max = maxScroll();
        int thumbTop = top + (track - thumb) * scroll / max;
        g.m_280509_(x, top, x + BAR_WIDTH, top + track, 0x66FFFFFF);          // track
        g.m_280509_(x, thumbTop, x + BAR_WIDTH, thumbTop + thumb, 0xFFDDDDDD); // thumb
    }

    private void centered(GuiGraphics g, String text, int y, int color) {
        g.m_280137_(this.f_96547_, text, this.f_96543_ / 2, y, color);  // drawCenteredString (m_280137_)
    }

    /** Shortens text with "..." so it fits in maxPixels. */
    private String fit(String text, int maxPixels) {
        if (this.f_96547_.m_92895_(text) <= maxPixels) {  // font (f_96547_)
            return text;
        }
        String shorter = text;
        while (shorter.length() > 1 && this.f_96547_.m_92895_(shorter + "...") > maxPixels) {  // font (f_96547_)
            shorter = shorter.substring(0, shorter.length() - 1);
        }
        return shorter + "...";
    }

    private static String formatCount(long n) {
        if (n >= 1_000_000) {
            return String.format("%.1fM", n / 1_000_000.0);
        }
        if (n >= 1_000) {
            return String.format("%.1fK", n / 1_000.0);
        }
        return String.valueOf(n);
    }

    // ------------------------------------------------------------------
    // Mouse wheel, clicks and keys
    // ------------------------------------------------------------------

    private boolean inList(double mouseX, double mouseY) {
        return mouseX >= listLeft() && mouseX <= listLeft() + listWidth()
                && mouseY >= LIST_TOP && mouseY < LIST_TOP + listHeight();
    }

    @Override
    public boolean m_6050_(double mouseX, double mouseY, double delta) {  // mouseScrolled (m_6050_)
        if (!inList(mouseX, mouseY)) {
            return super.m_6050_(mouseX, mouseY, delta);  // mouseScrolled (m_6050_)
        }
        scroll -= (int) Math.signum(delta) * 3;   // three rows per notch
        clampScroll();
        return true;
    }

    @Override
    public boolean m_6375_(double mouseX, double mouseY, int button) {  // mouseClicked (m_6375_)
        if (super.m_6375_(mouseX, mouseY, button)) {  // mouseClicked (m_6375_)
            return true;
        }
        if (button != 0 || mouseY < LIST_TOP) {
            return false;
        }

        // Clicking the scrollbar jumps to that part of the list.
        if (rowCount() > visibleRows() && mouseX >= barLeft() - 2 && mouseX <= barLeft() + BAR_WIDTH + 2
                && mouseY < LIST_TOP + listHeight()) {
            double fraction = (mouseY - LIST_TOP) / listHeight();
            scroll = (int) Math.round(fraction * maxScroll());
            clampScroll();
            return true;
        }

        if (!inList(mouseX, mouseY)) {
            return false;
        }
        // Only the small button at the right of a row does anything.
        int rowInView = (int) ((mouseY - LIST_TOP) / ROW_HEIGHT);
        double rowTop = LIST_TOP + rowInView * ROW_HEIGHT + 1;
        int x = buttonLeft();
        if (mouseX < x || mouseX >= x + BTN_W || mouseY < rowTop || mouseY >= rowTop + BTN_H) {
            return false;
        }
        int row = scroll + rowInView;

        if (tab == STORE) {
            ModrinthClient.Hit hit;
            synchronized (lock) {
                if (row < 0 || row >= hits.size()) {
                    return false;
                }
                hit = hits.get(row);
            }
            startDownload(hit);
            return true;
        }
        InstalledRow installedRow;
        synchronized (lock) {
            if (row < 0 || row >= installed.size()) {
                return false;
            }
            installedRow = installed.get(row);
        }
        toggle(installedRow);
        return true;
    }

    @Override
    public boolean m_7933_(int key, int scan, int modifiers) {  // keyPressed (m_7933_)
        if (key == GLFW_KEY_ENTER && tab == STORE) {
            startSearch();
            return true;
        }
        return super.m_7933_(key, scan, modifiers);  // keyPressed (m_7933_)
    }

    // ------------------------------------------------------------------
    // Off / On switches (quick file work, done straight away)
    // ------------------------------------------------------------------

    private void toggle(InstalledRow row) {
        Path gameDir = gameDir();
        try {
            if (row.disabled) {
                ModToggles.enable(gameDir, row.jarName);
                Path jar = ModToggles.modsDir(gameDir).resolve(row.jarName);
                addStatus("Turned on " + row.jarName + ". Loading it now.");
                run(() -> {
                    loadLive(jar);
                    refreshInstalled();
                });
            } else {
                addStatus("Turning off " + row.jarName + ".");
                run(() -> {
                    unloadLive(row.modId);
                    try {
                        ModToggles.disable(gameDir, row.jarName);
                        addStatus("Moved " + row.jarName + " to hotswap/disabled.");
                    } catch (java.io.IOException e) {
                        addStatus("Unloaded it, but could not move " + row.jarName + " (" + e.getMessage()
                                + "). Restart the game, then press Off again.");
                    }
                    refreshInstalled();
                });
            }
        } catch (Exception e) {
            addStatus("Could not change " + row.jarName + ": " + e.getMessage());
        }
        refreshInstalled();
    }

    /** Loads one jar into the running game, unless it needs a restart. Runs on the background thread. */
    private void loadLive(Path jar) {
        String name = jar.getFileName().toString();
        try {
            if (LiveSafety.hasMixins(jar)) {
                addStatus(name + " uses mixins, so it needs a restart to load.");
                return;
            }
            LiveLoader.scan(jar);
            addStatus("Tried to load " + name + " live. Check hotswap-agent.log to confirm.");
        } catch (Throwable t) {
            addStatus("Could not load " + name + " live: " + t);
        }
    }

    /** Unloads a mod from the running game. Runs on the background thread. */
    private void unloadLive(String modId) {
        if (modId == null || modId.isEmpty()) {
            addStatus("Could not find its mod ID, so it stays loaded until you restart.");
            return;
        }
        try {
            LiveRegister.unload(modId);
            addStatus("Unloaded " + modId + ".");
        } catch (Throwable t) {
            addStatus("Could not unload " + modId + ": " + t);
        }
    }

    /** The names of the .jar files in a folder. */
    private static java.util.Set<String> jarNames(Path dir) {
        java.util.Set<String> names = new java.util.HashSet<>();
        try (java.util.stream.Stream<Path> files = java.nio.file.Files.list(dir)) {
            files.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".jar"))
                    .forEach(names::add);
        } catch (java.io.IOException e) {
            // Nothing to list; the caller treats the folder as empty.
        }
        return names;
    }

    // ------------------------------------------------------------------
    // Work done in the background
    // ------------------------------------------------------------------

    private void startSearch() {
        final String query = search.m_94155_().trim();  // getValue (m_94155_)
        if (query.isEmpty()) {
            addStatus("Type a mod name first.");
            return;
        }
        if (!beginWork("Searching Modrinth for \"" + query + "\" ...")) {
            return;
        }
        run(() -> {
            Settings s = settings();
            ModrinthClient client = ModrinthClient.create(s.userAgent(HotswapAgent.VERSION));
            List<ModrinthClient.Hit> found = client.search(query, s.gameVersion, s.loader, 20);
            synchronized (lock) {
                hits.clear();
                hits.addAll(found);
            }
            scroll = 0;
            addStatus("Found " + found.size() + " mods. Press Get on one to add it to your mods folder.");
        });
    }

    private void startDownload(ModrinthClient.Hit hit) {
        if (!beginWork("Downloading " + hit.title + " ...")) {
            return;
        }
        run(() -> {
            Settings s = settings();
            ModrinthClient client = ModrinthClient.create(s.userAgent(HotswapAgent.VERSION));
            // Straight into the mods folder. Forge loads it the next time the game starts.
            ModDownloader downloader = new ModDownloader(client, s.gameVersion, s.loader,
                    s.modsDir, s.modsDir);
            java.util.Set<String> before = jarNames(s.modsDir);
            boolean ok = downloader.get(hit.slug, this::addStatus);
            if (!ok) {
                addStatus("The download did not finish. See the lines above.");
                return;
            }
            addStatus("Done. It is in your mods folder. Loading it now.");
            for (String name : jarNames(s.modsDir)) {
                if (!before.contains(name)) {
                    loadLive(s.modsDir.resolve(name));
                }
            }
            refreshInstalled();
        });
    }

    private Settings settings() {
        return Settings.load(gameDir());
    }

    /** Returns false if another job is still running. */
    private boolean beginWork(String message) {
        synchronized (lock) {
            if (busy) {
                status.add("Please wait, something is still running.");
                trimStatus();
                return false;
            }
            busy = true;
        }
        addStatus(message);
        return true;
    }

    private interface Work {
        void run() throws Exception;
    }

    private void run(Work work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (Exception e) {
                addStatus("Problem: " + e.getMessage());
            } finally {
                busy = false;
            }
        }, "Hotswap-Modrinth");
        thread.setDaemon(true);
        thread.start();
    }

    private void addStatus(String text) {
        synchronized (lock) {
            status.add(text);
            trimStatus();
        }
    }

    private void trimStatus() {
        while (status.size() > STATUS_KEEP) {
            status.remove(0);
        }
    }

    /**
     * Builds the Installed tab: every loaded mod (with an Off/On switch if its jar is in mods/),
     * then the mods that were turned off earlier (with an On button).
     * Forge's own mod list is read through reflection, so no Forge jar is needed to compile.
     */
    private void refreshInstalled() {
        List<InstalledRow> rows = new ArrayList<>();
        Path gameDir = gameDir();
        Path modsDir = ModToggles.modsDir(gameDir).toAbsolutePath().normalize();
        try {
            ClassLoader loader = HotswapScreen.class.getClassLoader();
            Class<?> modListClass = Class.forName("net.minecraftforge.fml.ModList", true, loader);
            Class<?> infoClass = Class.forName("net.minecraftforge.forgespi.language.IModInfo", true, loader);
            Class<?> fileInfoClass = Class.forName("net.minecraftforge.forgespi.language.IModFileInfo", true, loader);
            Class<?> modFileClass = Class.forName("net.minecraftforge.forgespi.locating.IModFile", true, loader);
            Object modList = modListClass.getMethod("get").invoke(null);
            List<?> mods = (List<?>) modListClass.getMethod("getMods").invoke(modList);

            Method displayName = infoClass.getMethod("getDisplayName");
            Method modId = infoClass.getMethod("getModId");
            Method version = infoClass.getMethod("getVersion");
            Method owningFile = infoClass.getMethod("getOwningFile");
            Method getFile = fileInfoClass.getMethod("getFile");
            Method getFilePath = modFileClass.getMethod("getFilePath");

            for (Object mod : mods) {
                String id = String.valueOf(modId.invoke(mod));
                String text = displayName.invoke(mod) + "  (" + id + ")  " + version.invoke(mod);

                String jarName = null;
                try {
                    Path jar = (Path) getFilePath.invoke(getFile.invoke(owningFile.invoke(mod)));
                    Path abs = jar.toAbsolutePath().normalize();
                    if (abs.getParent() != null && abs.getParent().equals(modsDir)) {
                        jarName = abs.getFileName().toString();
                    }
                } catch (Throwable ignored) {
                    // Some mods come from the game itself: no switch for those.
                }
                if ("hotswap".equals(id)) {
                    jarName = null;                       // this mod cannot turn itself off
                    text += "  (this mod)";
                }
                InstalledRow loadedRow = new InstalledRow(text, jarName, false, false);
                loadedRow.modId = id;
                rows.add(loadedRow);
            }
            Collections.sort(rows, (a, b) -> a.text.compareToIgnoreCase(b.text));
        } catch (Throwable t) {
            rows.add(new InstalledRow("Could not read the mod list: " + t, null, false, false));
        }

        for (String jar : ModToggles.disabledJars(gameDir)) {
            rows.add(new InstalledRow(jar + "  (turned off)", jar, true, false));
        }

        synchronized (lock) {
            installed.clear();
            installed.addAll(rows);
        }
    }
}
