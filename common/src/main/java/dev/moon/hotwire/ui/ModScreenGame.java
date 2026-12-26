package dev.moon.hotwire.ui;

import dev.moon.hotwire.config.ProfileStore;
import dev.moon.hotwire.config.SettingsSection;
import dev.moon.hotwire.modrinth.Downloads;
import dev.moon.hotwire.seam.PlayerMods;
import dev.moon.hotwire.seam.SharedChange;
import dev.moon.hotwire.seam.SharedMod;
import dev.moon.hotwire.switching.Progress;
import dev.moon.hotwire.switching.SwitchHistory;
import dev.moon.hotwire.ui.list.Badges;
import dev.moon.hotwire.ui.list.ModCatalog;
import dev.moon.hotwire.ui.list.ModStatus;
import dev.moon.hotwire.ui.pages.SessionReport;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.update.PendingChange;
import dev.moon.hotwire.update.UpdateMethod;
import dev.moon.hotwire.update.UpdateOffer;
import dev.moon.hotwire.update.UpdatePreview;
import dev.moon.hotwire.update.UrgentUpdate;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

public interface ModScreenGame {
    List<ModStatus> getMods();

    default List<ModStatus> getDeletedMods() {
        return List.of();
    }

    ModCatalog getCatalog();

    Badges getBadges();

    Canvas.@Nullable Image findIcon(String id);

    default List<Downloads.Job> findUpdateDownloads() {
        return List.of();
    }

    Progress getProgress();

    default List<SwitchHistory.Entry> findHistory(String id) {
        return List.of();
    }

    void turnOff(List<String> ids);

    default List<Progress.Entry> previewOff(List<String> ids) {
        return List.of();
    }

    void turnOn(List<String> ids);

    default String findOnWarning(List<String> ids) {
        return "";
    }

    default String findCrashedOnWarning(List<String> ids) {
        return "";
    }

    default void prepareAhead(List<String> ids, boolean off) {
    }

    default Set<String> getModsWithSettings() {
        return Set.of();
    }

    default void openStore() {
    }

    default String getHotwireVersion() {
        return "";
    }

    default boolean isModsInColumns() {
        return false;
    }

    default void setModsInColumns(boolean inColumns) {
    }

    default boolean isSmallRows() {
        return false;
    }

    default boolean isDetailsOnHover() {
        return false;
    }

    default boolean isStoreEndless() {
        return true;
    }

    default boolean isShowingSides() {
        return false;
    }

    default @Nullable String findProjectOf(String id) {
        return null;
    }

    default void openVersions(String projectId, String title) {
    }

    default boolean openSettings(String id) {
        return false;
    }

    void applyProfile(String name, ProfileStore.ProfilePlan plan);

    default @Nullable String findJoinedAddress() {
        return null;
    }

    String report();

    default CompletableFuture<Path> writeReportZip(String title, String why) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException());
    }

    default void openLink(String link) {
    }

    default void showReportFile() {
    }

    default @Nullable Path findReportFile() {
        return null;
    }

    default List<SessionReport> listSessionReports() {
        return List.of();
    }

    default void revealReport(Path file) {
    }

    default void copyText(String text) {
    }

    void addMod();

    default boolean addPackFile(Path file) {
        return false;
    }

    boolean canAdd();

    void updateMod();

    boolean canUpdate();

    void onDone();

    default void onClosed() {
    }

    default String describeOthers() {
        return "";
    }

    default String describeWorldBackups() {
        return "";
    }

    default void openWorldBackups() {
    }

    default List<SharedChange> findHostChanges() {
        return List.of();
    }

    default List<PlayerMods> findPlayers() {
        return List.of();
    }

    default boolean isHostingShared() {
        return false;
    }

    default List<SharedMod> findOwnMods() {
        return List.of();
    }

    default boolean isSharingMods() {
        return true;
    }

    default boolean isWorldLeftOnly() {
        return false;
    }

    default void setSharingMods(boolean share) {
    }

    default void matchPlayer(List<SharedMod> chosen) {
    }

    default void matchHost(List<SharedChange> shown) {
    }

    default void dropHostChanges() {
    }

    default void cancelReopen() {
    }

    default void updateFromStore(UpdateOffer offer) {
    }

    default List<String> getIgnoredUpdates() {
        return List.of();
    }

    default void setIgnoredUpdates(List<String> ignored) {
    }

    default void checkForUpdates() {
    }

    default void updateAllFromStore(List<UpdateOffer> offers) {
        offers.forEach(this::updateFromStore);
    }

    default CompletableFuture<AddPreview> dryRunAdd(Path jar) {
        return CompletableFuture.completedFuture(AddPreview.ofRefusal(String.valueOf(jar.getFileName()),
                Lang.get("hotwire.add.not_here")));
    }

    default void add(Path jar, AddMode mode) {
    }

    default void skipOffered() {
    }

    default CompletableFuture<UpdatePreview> dryRunUpdate(Path jar) {
        return CompletableFuture.completedFuture(new UpdatePreview.Unreadable(String.valueOf(jar.getFileName())));
    }

    default void update(Path jar, UpdateMethod method) {
    }

    default boolean canUpdate(Path jar) {
        return false;
    }

    default List<SettingsSection> getSettingsSections() {
        return List.of();
    }

    default void chooseSetting(String option, int choice) {
    }

    default CacheHost getCaches() {
        return CacheHost.NONE;
    }

    default List<PendingChange> getPendingChanges() {
        return List.of();
    }

    default void cancelPending(String id) throws IOException {
    }

    default boolean canDelete(String id) {
        return false;
    }

    default void deleteMod(String id) {
    }

    default void removeCopy(String id) throws IOException {
    }

    default void cleanUpEarlier(String modId) throws IOException {
    }

    default void revertAtNextStart(String id) throws IOException {
    }

    default void turnOffAtNextStart(List<String> ids) {
    }

    default void cancelOffAtNextStart(String id) {
    }

    default void backUpBeforeReopen(boolean backup) {
    }

    default void switchWithReopen(boolean off, List<String> ids) {
    }

    default void holdCacheFill(boolean held) {
    }

    default void keepOff(List<String> ids) {
    }

    default boolean isFirstOpenAccepted() {
        return true;
    }

    default void acceptFirstOpen() {
    }

    default boolean isChoicesMade() {
        return true;
    }

    default void markChoicesMade() {
    }

    default boolean isSendProblemsDue() {
        return false;
    }

    default void answerSendProblems(boolean yes) {
    }

    default String findDescription(String id) {
        return "";
    }

    default Set<String> findRestartOnly() {
        return Set.of();
    }

    default Set<String> findWithWorldContent() {
        return Set.of();
    }

    default List<String> getStayedOn() {
        return List.of();
    }

    default void playSound(LoadingScreen.Cue cue, float pitch) {
    }

    default boolean isAddAsked(Path jar) {
        return true;
    }

    default boolean isTourSeen() {
        return true;
    }

    default void markTourSeen() {
    }

    default boolean isDownloadsWarned() {
        return true;
    }

    default void markDownloadsWarned() {
    }

    default String findQueuedHotwire() {
        return "";
    }

    default String findNewerHotwire() {
        return "";
    }

    default String findHotwireChanges() {
        return "";
    }

    default void updateHotwireAtNextStart() {
    }

    default @Nullable UrgentUpdate findUrgentHotwire() {
        return null;
    }

    default List<String> getSearchPins() {
        return List.of();
    }

    default void setSearchPins(List<String> ids) {
    }

    default List<String> getSearchSetup() {
        return List.of();
    }

    default void setSearchSetup(List<String> ids) {
    }

    default void closeGame() {
    }

    default void runSoon(Runnable work) {
    }
}
