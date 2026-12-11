package dev.moon.hotwire.config;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OptionLines {
    private static final Logger LOGGER = LoggerFactory.getLogger(OptionLines.class);

    private static final Set<String> LEFT_OUT_ON_PURPOSE = Set.of("fullscreenResolution");

    private static @Nullable Map<String, String> kept;

    private static final Map<String, String> OFF = new LinkedHashMap<>();

    private OptionLines() {
    }

    public static synchronized void seed(Map<String, String> lines) {
        kept = new LinkedHashMap<>(lines);
    }

    public static void seedIfNeeded(Path file) {
        synchronized (OptionLines.class) {
            if (kept != null) {
                return;
            }
        }
        Map<String, String> lines = new LinkedHashMap<>();
        try {
            if (Files.exists(file)) {
                for (String line : AtomicFiles.readAllLines(file)) {
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        lines.put(line.substring(0, colon), line.substring(colon + 1));
                    }
                }
            }
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] options.txt could not be read, so this save may not keep the options of mods that "
                    + "are off: {}", e.toString());
            return;
        }
        synchronized (OptionLines.class) {
            if (kept == null) {
                kept = lines;
            }
        }
    }

    public static synchronized void keep(String name, String value) {
        OFF.put(name, value);
        if (kept != null) {
            kept.put(name, value);
        }
    }

    public static synchronized @Nullable String find(String name) {
        return kept == null ? null : kept.get(name);
    }

    public static Writer carry(Writer out) {
        return new SaveWriter(out);
    }

    private static synchronized List<String> finish(Map<String, String> written) {
        Map<String, String> now = kept;
        if (now == null) {
            List<String> off = new ArrayList<>();
            OFF.forEach((name, value) -> {
                if (!written.containsKey(name)) {
                    off.add(name + ":" + value);
                }
            });
            return off;
        }
        List<String> left = new ArrayList<>();
        now.forEach((name, value) -> {
            if (!written.containsKey(name) && !LEFT_OUT_ON_PURPOSE.contains(name)) {
                left.add(name + ":" + value);
            }
        });
        now.keySet().removeIf(name -> LEFT_OUT_ON_PURPOSE.contains(name) && !written.containsKey(name));
        now.putAll(written);
        return left;
    }

    static synchronized void forgetForTest() {
        kept = null;
        OFF.clear();
    }

    private static final class SaveWriter extends Writer {
        private final Writer out;
        private final StringBuilder line = new StringBuilder();
        private final Map<String, String> written = new LinkedHashMap<>();
        private boolean finished;

        SaveWriter(Writer out) {
            this.out = out;
        }

        @Override
        public void write(char[] chars, int from, int length) throws IOException {
            this.out.write(chars, from, length);
            for (int i = from; i < from + length; i++) {
                char c = chars[i];
                if (c == '\n') {
                    this.note();
                } else if (c != '\r') {
                    this.line.append(c);
                }
            }
        }

        private void note() {
            int colon = this.line.indexOf(":");
            if (colon > 0) {
                this.written.put(this.line.substring(0, colon), this.line.substring(colon + 1));
            }
            this.line.setLength(0);
        }

        @Override
        public void flush() throws IOException {
            this.out.flush();
        }

        @Override
        public void close() throws IOException {
            try {
                if (!this.finished) {
                    this.finished = true;

                    if (this.line.length() > 0) {
                        this.note();
                        this.out.write(System.lineSeparator());
                    }
                    for (String left : finish(this.written)) {
                        this.out.write(left + System.lineSeparator());
                    }
                }
            } finally {
                this.out.close();
            }
        }
    }
}
