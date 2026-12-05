package dev.moon.hotwire.jvm;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import org.jspecify.annotations.Nullable;

final class ZipNames {
    private static final int END = 0x06054b50;
    private static final int LOCAL = 0x04034b50;
    private static final int LOCAL_SIZE = 30;
    private static final String MANIFEST = "META-INF/MANIFEST.MF";

    private static final String CLASS_PATH = "class-path";
    private static final String MULTI_RELEASE = "multi-release";

    static final int NAMES_MORE = 1;
    static final int HAS_VERSIONS = 2;
    static final int UNREAD = -2;
    static final int UNKNOWN = -1;
    private static final int FOUND = 0xFF;
    private static final int STORED = 0;
    private static final int DEFLATED = 8;
    private static final int PIECE = 1 << 16;
    private static final int ZIP64_LOCATOR = 0x07064b50;
    private static final int CENTRAL = 0x02014b50;
    private static final int END_SIZE = 22;
    private static final int LOCATOR_SIZE = 20;
    private static final int HEADER = 46;
    private static final int MOST = 0xFFFF;

    private static final int BUFFER = HEADER + 3 * MOST;

    interface Names {
        void accept(byte[] bytes, int start, int length);
    }

    private final byte[] buffer = new byte[BUFFER];
    private int at;
    private int filled;
    private long left;

    private long manifestAt;
    private int manifestMethod;
    private long manifestSize;
    private int manifestSays;
    private @Nullable Inflater inflater;

    boolean read(Path jar, Names names) throws IOException {
        return this.read(jar, names, false);
    }

    boolean read(Path jar, Names names, boolean manifest) throws IOException {
        this.manifestAt = -1;
        this.manifestSays = UNREAD;
        try (RandomAccessFile file = new RandomAccessFile(jar.toFile(), "r")) {
            long end = this.findEnd(file, file.length());
            if (end < 0) {
                return false;
            }
            int total = readShort(this.buffer, 10);
            long size = readInt(this.buffer, 12) & 0xFFFFFFFFL;
            long offset = readInt(this.buffer, 16) & 0xFFFFFFFFL;
            if (readShort(this.buffer, 4) != 0 || readShort(this.buffer, 6) != 0 || readShort(this.buffer, 8) != total
                    || total == MOST || size == 0xFFFFFFFFL || offset == 0xFFFFFFFFL || size > end
                    || end - size - offset < 0 || this.isZip64(file, end)) {
                return false;
            }
            long base = end - size - offset;
            file.seek(end - size);
            this.left = size;
            this.filled = 0;
            this.at = 0;
            for (int entry = 0; entry < total; entry++) {
                if (!this.has(file, HEADER) || readInt(this.buffer, this.at) != CENTRAL) {
                    return false;
                }
                int name = readShort(this.buffer, this.at + 28);
                int length = HEADER + name + readShort(this.buffer, this.at + 30)
                        + readShort(this.buffer, this.at + 32);
                if (!this.has(file, length)) {
                    return false;
                }
                if (manifest && name == MANIFEST.length() && matches(this.buffer, this.at + HEADER, MANIFEST)) {
                    this.manifestMethod = (readShort(this.buffer, this.at + 8) & 1) != 0 ? -1
                            : readShort(this.buffer, this.at + 10);
                    this.manifestSize = readInt(this.buffer, this.at + 20) & 0xFFFFFFFFL;
                    this.manifestAt = base + (readInt(this.buffer, this.at + 42) & 0xFFFFFFFFL);
                }
                names.accept(this.buffer, this.at + HEADER, name);
                this.at += length;
            }
            if (this.left != 0 || this.at != this.filled) {
                return false;
            }
            if (manifest) {
                this.manifestSays = this.readManifest(file);
            }
            return true;
        }
    }

    int getManifestSays() {
        return this.manifestSays;
    }

    private int readManifest(RandomAccessFile file) throws IOException {
        if (this.manifestAt < 0 || (this.manifestMethod != STORED && this.manifestMethod != DEFLATED)) {
            return UNKNOWN;
        }
        file.seek(this.manifestAt);
        file.readFully(this.buffer, 0, LOCAL_SIZE);
        if (readInt(this.buffer, 0) != LOCAL) {
            return UNKNOWN;
        }
        file.seek(this.manifestAt + LOCAL_SIZE + readShort(this.buffer, 26) + readShort(this.buffer, 28));
        Inflater inflating = null;
        if (this.manifestMethod == DEFLATED) {
            inflating = this.inflater != null ? this.inflater : new Inflater(true);
            this.inflater = inflating;
            inflating.reset();
        }
        long rest = this.manifestSize;
        int classPath = 0;
        int versions = 0;
        try {
            while (rest > 0 && (classPath != FOUND || versions != FOUND)) {
                int piece = (int) Math.min(PIECE, rest);
                file.readFully(this.buffer, 0, piece);
                rest -= piece;
                if (inflating == null) {
                    classPath = scan(this.buffer, 0, piece, CLASS_PATH, classPath);
                    versions = scan(this.buffer, 0, piece, MULTI_RELEASE, versions);
                    continue;
                }
                inflating.setInput(this.buffer, 0, piece);
                while (!inflating.needsInput() && !inflating.finished()) {
                    int made = inflating.inflate(this.buffer, PIECE, PIECE);
                    if (made == 0 && (inflating.needsDictionary() || !inflating.needsInput())) {
                        return UNKNOWN;
                    }
                    classPath = scan(this.buffer, PIECE, PIECE + made, CLASS_PATH, classPath);
                    versions = scan(this.buffer, PIECE, PIECE + made, MULTI_RELEASE, versions);
                }
            }
        } catch (DataFormatException e) {
            return UNKNOWN;
        }
        boolean whole = (classPath == FOUND && versions == FOUND) || inflating == null || inflating.finished();
        return !whole ? UNKNOWN : (classPath == FOUND ? NAMES_MORE : 0) + (versions == FOUND ? HAS_VERSIONS : 0);
    }

    void close() {
        Inflater was = this.inflater;
        this.inflater = null;
        if (was != null) {
            was.end();
        }
    }

    static int scanForClassPath(byte[] bytes, int from, int to, int matched) {
        int now = scan(bytes, from, to, CLASS_PATH, matched);
        return now == FOUND ? -1 : now;
    }

    private static int scan(byte[] bytes, int from, int to, String word, int matched) {
        if (matched == FOUND) {
            return FOUND;
        }
        int now = matched;
        for (int at = from; at < to; at++) {
            int letter = bytes[at] & 0xFF;
            if (letter >= 'A' && letter <= 'Z') {
                letter += 'a' - 'A';
            }
            if (letter != word.charAt(now)) {
                now = 0;
            }
            if (letter == word.charAt(now) && ++now == word.length()) {
                return FOUND;
            }
        }
        return now;
    }

    private static boolean matches(byte[] bytes, int start, String text) {
        for (int at = 0; at < text.length(); at++) {
            if (bytes[start + at] != text.charAt(at)) {
                return false;
            }
        }
        return true;
    }

    private long findEnd(RandomAccessFile file, long size) throws IOException {
        if (size < END_SIZE) {
            return -1;
        }
        int tail = (int) Math.min(size, END_SIZE + MOST);
        long from = size - tail;
        file.seek(from);
        file.readFully(this.buffer, 0, tail);
        for (int place = tail - END_SIZE; place >= 0; place--) {
            if (readInt(this.buffer, place) == END) {
                if (place + END_SIZE + readShort(this.buffer, place + 20) != tail) {
                    return -1;
                }
                System.arraycopy(this.buffer, place, this.buffer, 0, END_SIZE);
                return from + place;
            }
        }
        return -1;
    }

    private boolean isZip64(RandomAccessFile file, long end) throws IOException {
        if (end < LOCATOR_SIZE) {
            return false;
        }
        file.seek(end - LOCATOR_SIZE);
        file.readFully(this.buffer, END_SIZE, 4);
        return readInt(this.buffer, END_SIZE) == ZIP64_LOCATOR;
    }

    private boolean has(RandomAccessFile file, int count) throws IOException {
        if (this.filled - this.at >= count) {
            return true;
        }
        int kept = this.filled - this.at;
        System.arraycopy(this.buffer, this.at, this.buffer, 0, kept);
        int more = (int) Math.min(this.buffer.length - kept, this.left);
        file.readFully(this.buffer, kept, more);
        this.left -= more;
        this.filled = kept + more;
        this.at = 0;
        return this.filled >= count;
    }

    private static int readShort(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) | ((bytes[at + 1] & 0xFF) << 8);
    }

    private static int readInt(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) | ((bytes[at + 1] & 0xFF) << 8) | ((bytes[at + 2] & 0xFF) << 16)
                | ((bytes[at + 3] & 0xFF) << 24);
    }
}
