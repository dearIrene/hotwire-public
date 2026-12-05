package dev.moon.hotwire.registration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;

public final class ModNames {
    private static final int WORD_LENGTH = 5;

    private final Map<String, Integer> places = new HashMap<>();

    private final Map<String, List<Word>> byFirstWord = new HashMap<>();
    private final List<String> mods;

    private final int[] nameHashes;
    private final int[] wordHashes;

    private record Word(String bounded, int place) {
    }

    public ModNames(List<String> mods) {
        this(mods, mod -> Set.of());
    }

    public ModNames(List<String> mods, Function<String, Set<String>> standsFor) {
        this.mods = List.copyOf(mods);
        Set<String> stoodFor = new HashSet<>();
        this.mods.forEach(mod -> stoodFor.addAll(standsFor.apply(mod)));
        for (int place = 0; place < this.mods.size(); place++) {
            String mod = this.mods.get(place);
            if (!stoodFor.contains(mod)) {
                this.learn(mod, place);
            }
            for (String other : standsFor.apply(mod)) {
                this.learn(other, place);
            }
        }
        this.nameHashes = this.places.keySet().stream().mapToInt(String::hashCode).sorted().toArray();
        this.wordHashes = this.byFirstWord.keySet().stream().mapToInt(String::hashCode).sorted().toArray();
    }

    private void learn(String name, int place) {
        this.places.putIfAbsent(name, place);
        String id = toWords(name);
        if (id.length() >= WORD_LENGTH) {
            int end = id.indexOf('_');
            String first = end < 0 ? id : id.substring(0, end);
            this.byFirstWord.computeIfAbsent(first, any -> new ArrayList<>()).add(new Word("_" + id + "_", place));
        }
    }

    public @Nullable String find(String key) {
        if (!this.mayName(key)) {
            return null;
        }
        int best = this.findPlaces(key).min().orElse(Integer.MAX_VALUE);
        return best == Integer.MAX_VALUE ? null : this.mods.get(best);
    }

    public Set<String> findAll(String key) {
        if (!this.mayName(key)) {
            return Set.of();
        }
        return this.findPlaces(key).mapToObj(this.mods::get).collect(Collectors.toSet());
    }

    private IntStream findPlaces(String key) {
        IntStream.Builder found = IntStream.builder();
        Integer whole = this.places.get(key);
        if (whole != null) {
            found.add(whole);
        }
        for (int dot = key.indexOf('.'); dot >= 0; dot = key.indexOf('.', dot + 1)) {
            Integer named = this.places.get(key.substring(0, dot));
            if (named != null) {
                found.add(named);
            }
        }
        if (!this.byFirstWord.isEmpty()) {
            String words = "_" + toWords(key) + "_";
            int start = 1;
            while (start < words.length()) {
                int end = words.indexOf('_', start);
                for (Word word : this.byFirstWord.getOrDefault(words.substring(start, end), List.of())) {
                    if (words.contains(word.bounded())) {
                        found.add(word.place());
                    }
                }
                start = end + 1;
            }
        }
        return found.build();
    }

    private boolean mayName(String key) {
        if (Arrays.binarySearch(this.nameHashes, key.hashCode()) >= 0) {
            return true;
        }

        if ((key.isEmpty() || !isWordChar(key.charAt(0)) || !isWordChar(key.charAt(key.length() - 1)))
                && Arrays.binarySearch(this.wordHashes, 0) >= 0) {
            return true;
        }
        int whole = 0;
        int word = 0;
        boolean inWord = false;
        for (int at = 0; at < key.length(); at++) {
            char one = key.charAt(at);
            if (one >= 0x80) {
                return true;
            }
            if (one == '.' && Arrays.binarySearch(this.nameHashes, whole) >= 0) {
                return true;
            }
            whole = 31 * whole + one;
            char lower = one >= 'A' && one <= 'Z' ? (char) (one + ('a' - 'A')) : one;
            if ((lower >= 'a' && lower <= 'z') || (lower >= '0' && lower <= '9')) {
                word = inWord ? 31 * word + lower : lower;
                inWord = true;
            } else if (inWord) {
                if (Arrays.binarySearch(this.wordHashes, word) >= 0) {
                    return true;
                }
                inWord = false;
            }
        }
        return inWord && Arrays.binarySearch(this.wordHashes, word) >= 0;
    }

    private static boolean isWordChar(char one) {
        return (one >= 'a' && one <= 'z') || (one >= 'A' && one <= 'Z') || (one >= '0' && one <= '9');
    }

    static String toWords(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(lower.length());
        boolean gap = false;
        for (int at = 0; at < lower.length(); at++) {
            char one = lower.charAt(at);
            if ((one >= 'a' && one <= 'z') || (one >= '0' && one <= '9')) {
                out.append(one);
                gap = false;
            } else if (!gap) {
                out.append('_');
                gap = true;
            }
        }
        return out.toString();
    }
}
