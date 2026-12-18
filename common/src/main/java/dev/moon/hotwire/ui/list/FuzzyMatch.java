package dev.moon.hotwire.ui.list;

import java.util.Arrays;

final class FuzzyMatch {
    private FuzzyMatch() {
    }

    static int ratio(String a, String b) {
        return ratio(a, 0, a.length(), b, new int[b.length() + 1], new int[b.length() + 1]);
    }

    static int partialRatio(String a, String b) {
        String shorter = a.length() <= b.length() ? a : b;
        String longer = shorter.equals(a) ? b : a;
        if (shorter.isEmpty()) {
            return 0;
        }
        int[] previous = new int[shorter.length() + 1];
        int[] current = new int[shorter.length() + 1];
        int best = 0;
        for (int from = 0; from + shorter.length() <= longer.length() && best < 100; from++) {
            best = Math.max(best, ratio(longer, from, shorter.length(), shorter, previous, current));
        }
        return best;
    }

    static int weightedRatio(String a, String b) {
        int plain = ratio(a, b);
        if (a.indexOf(' ') >= 0 && b.indexOf(' ') >= 0) {
            plain = Math.max(plain, (int) Math.round(ratio(sortWords(a), sortWords(b)) * 0.95));
        }
        int shorter = Math.min(a.length(), b.length());
        if (shorter == 0 || Math.max(a.length(), b.length()) < shorter * 1.5) {
            return plain;
        }
        return Math.max(plain, (int) Math.round(partialRatio(a, b) * 0.9));
    }

    static int scoreName(String name, String query) {
        if (name.isEmpty()) {
            return 0;
        }
        if (name.contains(query)) {
            return 100;
        }

        if (query.length() > 2 * name.length()) {
            return 0;
        }
        if (query.length() > name.length()) {
            return ratio(query, name);
        }
        int partial = query.length() >= 3 ? partialRatio(query, name) : 0;
        return Math.max(partial, weightedRatio(query, name));
    }

    private static String sortWords(String text) {
        String[] words = text.strip().split("\\s+");
        Arrays.sort(words);
        return String.join(" ", words);
    }

    private static int ratio(String a, int from, int length, String b, int[] previousRow, int[] currentRow) {
        if (length == 0 || b.isEmpty()) {
            return 0;
        }
        int[] previous = previousRow;
        int[] current = currentRow;
        Arrays.fill(previous, 0);
        for (int i = 0; i < length; i++) {
            char c = a.charAt(from + i);
            current[0] = 0;
            for (int j = 1; j <= b.length(); j++) {
                current[j] = c == b.charAt(j - 1) ? previous[j - 1] + 1 : Math.max(previous[j], current[j - 1]);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return (int) Math.round(200.0 * previous[b.length()] / (length + b.length()));
    }
}
