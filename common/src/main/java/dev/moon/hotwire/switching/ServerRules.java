package dev.moon.hotwire.switching;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.plan.SwitchPlan;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import org.jspecify.annotations.Nullable;

public final class ServerRules {
    public record Rule(String mod, String version) {
        public boolean matches(String id, @Nullable String has) {
            if (!this.mod.equals(id) || this.version.isEmpty()) {
                return this.mod.equals(id);
            }
            if (has == null || this.version.equals(has)) {
                return has != null;
            }
            try {
                return VersionPredicate.parse(this.version).test(Version.parse(has));
            } catch (VersionParsingException e) {
                return false;
            }
        }
    }

    public static final int MOST_BYTES = 8192;
    public static final int MOST = 128;

    private static final Pattern MOD = Pattern.compile("[a-z][a-z0-9_-]{1,63}");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9.+_<>=~^* -]{1,64}");

    private static volatile List<Rule> rules = List.of();

    private static volatile Set<String> held = Set.of();

    private ServerRules() {
    }

    public static @Nullable List<Rule> read(byte[] bytes) {
        if (bytes.length > MOST_BYTES) {
            return null;
        }
        List<Rule> read = new ArrayList<>();
        for (String line : new String(bytes, StandardCharsets.UTF_8).split("\n", -1)) {
            String rule = line.strip();
            if (rule.isEmpty()) {
                continue;
            }
            int at = rule.indexOf('@');
            String mod = at < 0 ? rule : rule.substring(0, at);
            String version = at < 0 ? "" : rule.substring(at + 1);
            if (!MOD.matcher(mod).matches() || (at >= 0 && !isRange(version)) || read.size() == MOST) {
                return null;
            }
            if (!GameNames.isHotwire(mod)) {
                read.add(new Rule(mod, version));
            }
        }
        return List.copyOf(read);
    }

    private static boolean isRange(String version) {
        try {
            return VERSION.matcher(version).matches() && VersionPredicate.parse(version) != null;
        } catch (VersionParsingException e) {
            return false;
        }
    }

    public static void set(List<Rule> told, Set<String> heldNow) {
        rules = List.copyOf(told);
        held = Set.copyOf(heldNow);
    }

    public static void clear() {
        rules = List.of();
        held = Set.of();
    }

    public static boolean isSet() {
        return !rules.isEmpty();
    }

    public static boolean isHeld(String id) {
        return held.contains(id);
    }

    public static boolean names(String id) {
        for (Rule rule : rules) {
            if (rule.mod().equals(id)) {
                return true;
            }
        }
        return false;
    }

    public static boolean matches(String id, @Nullable String version) {
        for (Rule rule : rules) {
            if (rule.matches(id, version)) {
                return true;
            }
        }
        return false;
    }

    static SwitchPlan check(SwitchPlan plan) {
        if (held.isEmpty() || plan.direction() != SwitchPlan.Direction.ON || plan.isRefused()) {
            return plan;
        }
        Set<String> named = new LinkedHashSet<>(plan.order());
        named.retainAll(held);
        if (named.isEmpty()) {
            return plan;
        }
        List<SwitchPlan.Refusal> refusals = new ArrayList<>();
        named.forEach(mod -> refusals.add(new SwitchPlan.Refusal.ServerHeld(mod)));
        return new SwitchPlan(SwitchPlan.Direction.ON, List.of(), java.util.Map.of(), List.of(), refusals);
    }
}
