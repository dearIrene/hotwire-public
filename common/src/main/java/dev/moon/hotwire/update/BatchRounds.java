package dev.moon.hotwire.update;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

final class BatchRounds {
    static final int MOST = 4;

    private BatchRounds() {
    }

    static <J, R> Map<J, R> decide(List<J> jars, Function<Set<J>, Function<J, R>> judging, Predicate<R> refused) {
        Set<J> without = Set.of();
        Map<J, R> refusals = new HashMap<>();
        for (int round = 0; round < MOST; round++) {
            Map<J, R> decisions = checkAll(jars, judging.apply(without));
            Set<J> refusedNow = new HashSet<>();
            decisions.forEach((jar, decision) -> {
                if (refused.test(decision)) {
                    refusedNow.add(jar);
                    refusals.put(jar, decision);
                }
            });
            if (refusedNow.equals(without)) {
                return decisions;
            }
            without = refusedNow;
        }
        return dropOneByOne(jars, judging, refused, refusals);
    }

    private static <J, R> Map<J, R> dropOneByOne(List<J> jars, Function<Set<J>, Function<J, R>> judging,
            Predicate<R> refused, Map<J, R> refusals) {
        Set<J> without = new LinkedHashSet<>();
        while (true) {
            Map<J, R> decisions = checkAll(jars, judging.apply(Set.copyOf(without)));
            List<J> refusedIn = jars.stream().filter(jar -> !without.contains(jar) && decisions.containsKey(jar)
                    && refused.test(decisions.get(jar))).toList();
            if (refusedIn.isEmpty()) {
                without.forEach(jar -> {
                    R said = decisions.get(jar);
                    if (said == null || !refused.test(said)) {
                        decisions.put(jar, refusals.get(jar));
                    }
                });
                return decisions;
            }
            J leaves = refusedIn.getFirst();
            long fewest = Long.MAX_VALUE;
            for (J tried : refusedIn) {
                Set<J> trial = new HashSet<>(without);
                trial.add(tried);
                Map<J, R> then = checkAll(jars, judging.apply(trial));
                long count = jars.stream().filter(jar -> !trial.contains(jar) && then.containsKey(jar)
                        && refused.test(then.get(jar))).count();
                if (count < fewest) {
                    fewest = count;
                    leaves = tried;
                }
            }
            refusals.put(leaves, decisions.get(leaves));
            without.add(leaves);
        }
    }

    private static <J, R> Map<J, R> checkAll(List<J> jars, Function<J, R> judge) {
        Map<J, R> decisions = new LinkedHashMap<>();
        for (J jar : jars) {
            try {
                decisions.put(jar, judge.apply(jar));
            } catch (RuntimeException e) {
            }
        }
        return decisions;
    }
}
