package dev.moon.hotwire.ui.panels;

import dev.moon.hotwire.api.BrokenModPlan;
import dev.moon.hotwire.api.BrokenModSearchRun;
import dev.moon.hotwire.plan.BrokenModSearch;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.ModScreenGame;
import dev.moon.hotwire.ui.list.ModCatalog;
import dev.moon.hotwire.ui.list.ModStatus;
import dev.moon.hotwire.ui.notices.Notice;
import dev.moon.hotwire.ui.notices.Notices;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

public final class BrokenModRun implements BrokenModSearchRun {
    public enum Tone { TEXT, DIM, FAINT, WARN, BAD }

    public record Line(String text, Tone tone) {
    }

    public record End(String title, List<Line> lines) {
    }

    private static final int TRIES = 64;

    private static final int MOST_NAMED = 6;
    private static @Nullable BrokenModRun current;

    private static Runnable onChange = () -> { };

    private final ModScreenGame game;
    private final ModCatalog catalog;
    private final List<String> mods;
    private final BrokenModSearch search;
    private Phase phase = Phase.SWITCHING;
    private int tries;
    private boolean stopped;
    private boolean failed;
    private String refusal = "";

    private List<String> leftOff = List.of();

    private final Set<String> stuck = new LinkedHashSet<>();

    private final Deque<List<String>> offParts = new ArrayDeque<>();

    private List<String> asked = List.of();
    private boolean askedOff;

    private boolean worldInTheWay;
    private boolean askedWithReopen;

    private boolean reopens;
    private boolean waitsForReopen;

    private boolean questionCameUp;

    private boolean askedEnded;

    private BrokenModRun(ModScreenGame game, List<String> mods) {
        this.game = game;
        this.catalog = game.getCatalog();
        this.mods = List.copyOf(mods);
        this.search = new BrokenModSearch(mods, findGoingWith(this.catalog));
    }

    public static @Nullable BrokenModRun getCurrent() {
        return current;
    }

    public static void end() {
        BrokenModRun run = current;
        current = null;
        if (run != null) {
            run.game.holdCacheFill(false);
        }
        onChange.run();
    }

    public static boolean isUnderWay() {
        BrokenModRun run = current;
        return run != null && run.phase != Phase.DONE;
    }

    public static void noteEnded(boolean off, List<String> ids) {
        BrokenModRun run = current;
        if (run != null && run.isAsked(off, ids)) {
            run.askedEnded = true;
        }
    }

    public static void noteThrew(boolean off, List<String> ids, String why) {
        BrokenModRun run = current;
        if (run == null || !run.isAsked(off, ids) || run.askedEnded) {
            return;
        }
        if (run.phase == Phase.SWITCHING) {
            run.failed = true;
            run.refusal = why;
            run.restore();
        } else if (run.phase == Phase.RESTORING) {
            run.arrive();
        }
        onChange.run();
    }

    private boolean isAsked(boolean off, List<String> ids) {
        return off == this.askedOff && !ids.isEmpty() && this.asked.containsAll(ids);
    }

    public static boolean refuseWithNoScreen(String why) {
        BrokenModRun run = current;
        return run != null && run.refuse(why);
    }

    public static void setOnChange(Runnable told) {
        onChange = told;
    }

    public static void checkWithNoScreen(ModScreenGame game) {
        BrokenModRun run = current;
        if (run == null) {
            forgetCutOff(game);
        } else {
            run.checkSwitch();
            if (run.waitsForReopen) {
                Notices.show(new Notice(Notice.Kind.ASK, Lang.get("hotwire.find.reopen.title"),
                        Lang.get("hotwire.find.card_detail"), FindBrokenPanel.CARD));
            }
        }
    }

    private static Function<String, Set<String>> findGoingWith(ModCatalog catalog) {
        Map<String, Set<String>> known = new HashMap<>();
        return id -> {
            Set<String> going = known.get(id);
            if (going == null) {
                going = new LinkedHashSet<>(catalog.getNeededBy(id));
                going.addAll(catalog.getContainersOf(id));
                known.put(id, going);
            }
            return going;
        };
    }

    public static BrokenModPlan plan(ModScreenGame game, Collection<String> pinned) {
        return plan(game, pinned, List.of());
    }

    public static BrokenModPlan plan(ModScreenGame game, Collection<String> pinned, Collection<String> askers) {
        ModCatalog catalog = game.getCatalog();
        Set<String> restartOnly = game.findRestartOnly();

        Set<String> content = game.findWithWorldContent();
        Function<String, Set<String>> goingWith = findGoingWith(catalog);
        List<String> mods = new ArrayList<>();
        List<BrokenModPlan.Skip> skipped = new ArrayList<>();
        for (ModStatus mod : game.getMods()) {
            String id = mod.id();
            if (catalog.isHidden(id) || !catalog.isOn(id)) {
                continue;
            }
            String why = null;
            for (String other : BrokenModSearch.findAllGoing(id, goingWith)) {
                if (restartOnly.contains(other)) {
                    why = Lang.get("hotwire.find.skip.restart");
                    break;
                }
                if (content.contains(other)) {
                    why = Lang.get("hotwire.find.skip.content");
                    break;
                }
                if (pinned.contains(other)) {
                    why = Lang.get("hotwire.find.skip.kept");
                    break;
                }
                if (askers.contains(other)) {
                    why = other.equals(id) ? Lang.get("hotwire.find.skip.asker")
                            : Lang.get("hotwire.find.skip.needed", catalog.name(other));
                    break;
                }
                if (catalog.isProtected(other) || catalog.isLocked(other)) {
                    why = describeSkip(catalog, id, other);
                    break;
                }
            }
            if (why == null) {
                mods.add(id);
            } else {
                skipped.add(new BrokenModPlan.Skip(id, why));
            }
        }
        return new BrokenModPlan(mods, skipped, BrokenModSearch.countRounds(mods.size()));
    }

    static List<String> findFirstOff(ModScreenGame game, BrokenModPlan plan) {
        ModCatalog catalog = game.getCatalog();
        return plan.tested().size() < 2 ? plan.tested()
                : new BrokenModSearch(plan.tested(), findGoingWith(catalog)).getOff();
    }

    private static String describeSkip(ModCatalog catalog, String id, String other) {
        if (!other.equals(id)) {
            return Lang.get("hotwire.find.skip.needed", catalog.name(other));
        }
        return Lang.get(catalog.isProtected(id) ? "hotwire.find.skip.never" : "hotwire.find.skip.locked");
    }

    public static BrokenModRun start(ModScreenGame game, BrokenModPlan plan) {
        BrokenModRun run = new BrokenModRun(game, plan.tested());
        current = run;
        game.setSearchSetup(run.mods);
        game.holdCacheFill(true);
        run.switchTo(Phase.SWITCHING);
        onChange.run();
        return run;
    }

    public static List<String> findCutOff(ModScreenGame game) {
        Set<String> installed = new HashSet<>();
        game.getMods().forEach(mod -> installed.add(mod.id()));
        return game.getSearchSetup().stream().filter(installed::contains).filter(id -> !game.getCatalog().isOn(id))
                .toList();
    }

    public static void turnCutOffOn(ModScreenGame game) {
        List<String> off = findCutOff(game);
        if (off.isEmpty()) {
            game.setSearchSetup(List.of());
        } else {
            game.turnOn(off);
        }
    }

    static void forgetCutOff(ModScreenGame game) {
        List<String> off = findCutOff(game);
        if (off.size() < game.getSearchSetup().size()) {
            game.setSearchSetup(off);
        }
    }

    static String joinNames(ModCatalog catalog, List<String> ids) {
        List<String> names = new ArrayList<>(ids.stream().limit(MOST_NAMED).map(catalog::name).toList());
        if (ids.size() > MOST_NAMED) {
            names.add(Lang.get("hotwire.find.more", ids.size() - MOST_NAMED));
        }
        return String.join(", ", names);
    }

    @Override
    public Phase getPhase() {
        return this.phase;
    }

    BrokenModSearch getSearch() {
        return this.search;
    }

    List<String> getLeftOff() {
        return this.leftOff;
    }

    Set<String> getStuck() {
        return this.stuck;
    }

    boolean isStopped() {
        return this.stopped;
    }

    boolean isFailed() {
        return this.failed;
    }

    String getRefusal() {
        return this.refusal;
    }

    @Override
    public int getRound() {
        return this.search.getRound();
    }

    @Override
    public int getRounds() {
        return this.search.getRound() - 1 + this.search.countRoundsLeft();
    }

    @Override
    public List<String> getTested() {
        return this.search.getOrder();
    }

    @Override
    public List<String> getOffNow() {
        return List.copyOf(this.search.getOff());
    }

    @Override
    public List<String> getQuestion() {
        if (this.phase != Phase.ASKING) {
            return List.of();
        }
        int off = this.search.getOff().size();
        int suspects = this.search.getSuspects().size();
        int suspectsOff = (int) this.search.getSuspects().stream().filter(this.search.getOff()::contains).count();
        String why;
        if (this.search.isLastCheck()) {
            why = Lang.get("hotwire.find.reason.last");
        } else if (this.search.getRound() == 1) {
            why = Lang.get("hotwire.find.reason.first", suspectsOff, suspects);
        } else if (this.search.isFurtherOn()) {
            why = Lang.get("hotwire.find.reason.further", suspects, suspectsOff);
        } else {
            why = Lang.get("hotwire.find.reason.back", suspects, suspects - suspectsOff);
        }
        return List.of(why, off == 1 ? Lang.get("hotwire.find.question_one") : Lang.get("hotwire.find.question", off));
    }

    @Override
    public @Nullable Outcome getOutcome() {
        if (this.phase != Phase.DONE) {
            return null;
        }
        BrokenModSearch.Result result = this.search.getResult();
        if (this.failed) {
            return Outcome.FAILED;
        }
        return switch (result) {
            case null -> Outcome.STOPPED;
            case BrokenModSearch.Result.Found found when !this.stopped -> Outcome.FOUND;
            case BrokenModSearch.Result.Tied tied when !this.stopped -> Outcome.TIED;
            case BrokenModSearch.Result.NotAmong none when !this.stopped -> Outcome.NONE;
            default -> Outcome.STOPPED;
        };
    }

    @Override
    public List<String> getNamed() {
        Outcome outcome = this.getOutcome();
        return outcome == Outcome.FOUND || outcome == Outcome.TIED ? this.findNamed() : List.of();
    }

    private List<String> findNamed() {
        return switch (this.search.getResult()) {
            case BrokenModSearch.Result.Found found -> List.of(found.id());
            case BrokenModSearch.Result.Tied tied -> tied.ids();
            case null, default -> List.of();
        };
    }

    @Override
    public List<String> getEndLines() {
        if (this.phase != Phase.DONE) {
            return List.of();
        }
        End end = this.findEnd();
        List<String> lines = new ArrayList<>(List.of(end.title()));
        end.lines().forEach(line -> lines.add(line.text()));
        return lines;
    }

    End findEnd() {
        Outcome outcome = this.getOutcome();
        List<Line> lines = new ArrayList<>();
        String title;
        if (outcome == Outcome.FAILED) {
            title = Lang.get("hotwire.find.failed.title");
            lines.add(new Line(Lang.get("hotwire.find.failed.line"), Tone.TEXT));
            if (!this.refusal.isEmpty()) {
                lines.add(new Line(this.refusal, Tone.DIM));
            }
        } else if (outcome == Outcome.NONE) {
            title = Lang.get("hotwire.find.none.title");
            lines.add(new Line(Lang.get("hotwire.find.none.line", this.search.getOrder().size()), Tone.TEXT));
            lines.add(new Line(Lang.get("hotwire.find.none.could_be"), Tone.DIM));
        } else if (outcome == Outcome.FOUND || outcome == Outcome.TIED) {
            title = this.findNamedLines(outcome, lines);
        } else {
            title = Lang.get("hotwire.find.stopped.title");
        }
        if (!this.stuck.isEmpty()) {
            lines.add(new Line(Lang.get("hotwire.find.stuck", joinNames(this.catalog, List.copyOf(this.stuck))),
                    Tone.WARN));
        }
        List<String> unrestored = this.findUnrestored();
        if (unrestored.isEmpty()) {
            lines.add(new Line(Lang.get(this.leftOff.isEmpty() ? "hotwire.find.all_back" : "hotwire.find.rest_back"),
                    Tone.DIM));
        } else {
            lines.add(new Line(Lang.get("hotwire.find.not_back", joinNames(this.catalog, unrestored)), Tone.BAD));
        }
        return new End(title, lines);
    }

    private String findNamedLines(Outcome outcome, List<Line> lines) {
        List<String> named = this.findNamed();
        String title;
        if (outcome == Outcome.FOUND) {
            String name = this.catalog.name(named.getFirst());
            title = Lang.get("hotwire.find.found.title", name);
            lines.add(new Line(Lang.get("hotwire.find.found.line", name), Tone.TEXT));
            if (this.leftOff.size() > 1) {
                List<String> along = this.leftOff.stream().filter(id -> !named.contains(id)).toList();
                lines.add(new Line(Lang.get("hotwire.find.found.along", name, joinNames(this.catalog, along)),
                        Tone.DIM));
            }
        } else {
            title = Lang.get("hotwire.find.tied.title", named.size());
            lines.add(new Line(Lang.get("hotwire.find.tied.line", joinNames(this.catalog, named)), Tone.TEXT));
        }
        if (this.isNamedOff()) {
            lines.add(new Line(Lang.get(this.leftOff.size() == 1 ? "hotwire.find.off_now"
                    : "hotwire.find.off_now_many"), Tone.TEXT));
        }
        lines.add(new Line(Lang.get("hotwire.find.again"), Tone.FAINT));
        return title;
    }

    String findNamedName() {
        List<String> named = this.findNamed();
        return named.size() == 1 ? this.catalog.name(named.getFirst()) : joinNames(this.catalog, named);
    }

    @Override
    public boolean needsWorldReopen() {
        return this.waitsForReopen;
    }

    @Override
    public void allowWorldReopen() {
        if (!this.waitsForReopen) {
            return;
        }
        this.waitsForReopen = false;
        this.reopens = true;
        this.askedWithReopen = true;
        this.askedEnded = false;
        this.game.switchWithReopen(this.askedOff, this.asked);
        onChange.run();
    }

    @Override
    public void leaveWorldClosed() {
        if (this.waitsForReopen && this.phase == Phase.RESTORING) {
            this.waitsForReopen = false;
            this.arrive();
            onChange.run();
        }
    }

    @Override
    public void turnBackOn() {
        if (this.phase != Phase.DONE || current != this) {
            return;
        }
        List<String> off = this.leftOff.stream().filter(id -> !this.catalog.isOn(id)).toList();
        List<String> saved = new ArrayList<>(this.findUnrestored());
        saved.addAll(off);
        this.game.setSearchSetup(saved);
        end();
        if (!off.isEmpty()) {
            this.game.turnOn(off);
        }
    }

    @Override
    public void leaveOff() {
        if (this.phase == Phase.DONE && current == this) {
            List<String> off = this.leftOff.stream().filter(id -> !this.catalog.isOn(id)).toList();
            end();
            this.game.keepOff(off);
        }
    }

    @Override
    public String writeReport() {
        return this.game.report();
    }

    @Override
    public CompletableFuture<Path> writeReport(String why) {
        List<String> said = new ArrayList<>(List.of(why));
        said.addAll(this.getEndLines());
        return this.game.writeReportZip(Lang.get("hotwire.report.file.search"), String.join("\n", said));
    }

    boolean refuse(String why) {
        if (this.phase != Phase.SWITCHING && this.phase != Phase.RESTORING) {
            return false;
        }

        if (!this.failed) {
            this.refusal = why;
        }
        this.worldInTheWay = true;
        return true;
    }

    private Set<String> findWantedOff() {
        return new HashSet<>(this.phase == Phase.SWITCHING || this.phase == Phase.ASKING ? this.search.getOff()
                : this.leftOff);
    }

    private List<String> findToSwitch(boolean on) {
        Set<String> off = this.findWantedOff();
        return this.mods.stream().filter(id -> !this.stuck.contains(id) && off.contains(id) != on
                && this.catalog.isOn(id) != on).toList();
    }

    private void switchTo(Phase waiting) {
        this.phase = waiting;
        this.tries = 0;
        this.questionCameUp = false;
        this.offParts.clear();
        this.switchOn();
    }

    private void switchOn() {
        List<String> toOn = this.findToSwitch(true);
        if (!toOn.isEmpty()) {
            this.ask(false, toOn);
            return;
        }
        if (this.offParts.isEmpty()) {
            this.offParts.add(this.findToSwitch(false));
        }
        while (!this.offParts.isEmpty()) {
            List<String> part = this.offParts.peek().stream()
                    .filter(id -> !this.stuck.contains(id) && this.catalog.isOn(id)).toList();
            if (!part.isEmpty()) {
                this.ask(true, part);
                return;
            }
            this.offParts.poll();
        }
        this.arrive();
    }

    private void ask(boolean off, List<String> ids) {
        this.tries++;
        this.asked = ids;
        this.askedOff = off;
        this.worldInTheWay = false;
        this.askedWithReopen = false;
        this.askedEnded = false;
        if (off) {
            this.game.turnOff(ids);
        } else {
            this.game.turnOn(ids);
        }
    }

    private void arrive() {
        if (this.phase == Phase.SWITCHING) {
            this.phase = Phase.ASKING;
            this.questionCameUp = true;
        } else {
            this.phase = Phase.DONE;
            this.game.setSearchSetup(this.findUnrestored());
            this.game.holdCacheFill(false);
        }
    }

    boolean checkSwitch() {
        if ((this.phase != Phase.SWITCHING && this.phase != Phase.RESTORING) || this.waitsForReopen
                || !this.askedEnded) {
            return false;
        }
        this.askedEnded = false;
        boolean round = this.phase == Phase.SWITCHING;
        this.game.getStayedOn().stream().filter(this.mods::contains).forEach(this.stuck::add);
        List<String> left = this.asked.stream()
                .filter(id -> this.catalog.isOn(id) == this.askedOff && !this.stuck.contains(id)).toList();
        if (left.isEmpty() || left.size() < this.asked.size()) {
            this.goOn(round);
        } else if (this.worldInTheWay && !this.askedWithReopen) {
            if (this.reopens) {
                this.askedWithReopen = true;
                this.askedEnded = false;
                this.game.switchWithReopen(this.askedOff, this.asked);
            } else {
                this.waitsForReopen = true;
            }
        } else if (this.askedOff && this.asked.size() > 1) {
            this.offParts.poll();
            int half = this.asked.size() / 2;
            this.offParts.addFirst(this.asked.subList(half, this.asked.size()));
            this.offParts.addFirst(this.asked.subList(0, half));
            this.goOn(round);
        } else if (this.askedOff) {
            this.stuck.add(this.asked.getFirst());
            this.offParts.poll();
            this.goOn(round);
        } else if (round) {
            this.failed = true;
            this.restore();
        } else {
            this.arrive();
        }
        onChange.run();

        boolean asks = this.questionCameUp;
        this.questionCameUp = false;
        return asks;
    }

    private void goOn(boolean round) {
        if (this.tries < TRIES) {
            this.switchOn();
        } else if (round) {
            this.failed = true;
            this.restore();
        } else {
            this.arrive();
        }
    }

    @Override
    public boolean answer(boolean stillThere) {
        if (this.phase != Phase.ASKING) {
            return false;
        }
        this.search.answer(stillThere);
        if (!this.search.isDone()) {
            this.switchTo(Phase.SWITCHING);
            onChange.run();
            return true;
        }

        Set<String> off = new LinkedHashSet<>();
        this.findNamed().forEach(id -> off.addAll(BrokenModSearch.findAllGoing(id,
                findGoingWith(this.catalog))));
        this.leftOff = this.mods.stream().filter(off::contains).toList();
        this.restore();
        onChange.run();
        return true;
    }

    @Override
    public boolean stop() {
        if ((this.phase != Phase.ASKING && this.phase != Phase.SWITCHING) || this.game.getProgress().isBusy()) {
            return false;
        }
        this.stopped = true;
        this.restore();
        onChange.run();
        return true;
    }

    private void restore() {
        this.waitsForReopen = false;
        this.switchTo(Phase.RESTORING);
    }

    boolean isNamedOff() {
        return this.leftOff.stream().noneMatch(this.catalog::isOn);
    }

    List<String> findUnrestored() {
        return this.mods.stream().filter(id -> !this.leftOff.contains(id) && !this.catalog.isOn(id)).toList();
    }
}
