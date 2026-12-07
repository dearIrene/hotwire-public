package dev.moon.hotwire.update;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
        Map<J, R> decisions = checkAll(jars, judging.apply(Set.copyOf(refusals.keySet())));
        decisions.putAll(refusals);
        return decisions;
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
