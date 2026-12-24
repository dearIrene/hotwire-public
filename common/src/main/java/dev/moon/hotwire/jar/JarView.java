package dev.moon.hotwire.jar;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.jspecify.annotations.Nullable;

public final class JarView implements ModJarReader.EntryReader {
    private static final int MOST_KEPT = 1 << 18;

    private final int depth;
    private final ZipBudget budget;
    private final Map<String, byte[]> kept = new HashMap<>();
    private final Map<String, JarView> inside = new LinkedHashMap<>();
    private Set<String> names = Set.of();
    private boolean opened;

    private @Nullable IOException broken;
    private @Nullable Path file;

    private byte @Nullable [] packed;
    private @Nullable ModJar jar;
    private ContentScan.@Nullable Classes classes;
    private ContentScan.@Nullable Classes ownClasses;

    public JarView(Path file) {
        this.depth = 0;
        this.budget = new ZipBudget();
        this.file = file;
    }

    private JarView(byte[] packed, int depth, ZipBudget budget) {
        this.depth = depth;
        this.budget = budget;
        this.packed = packed;
    }

    public synchronized Set<String> getNames() throws IOException {
        this.open();
        if (this.broken != null) {
            throw this.broken;
        }
        return this.names;
    }

    public synchronized @Nullable JarView getInside(String path) {
        this.open();
        return this.inside.get(path);
    }

    public synchronized ContentScan.Classes getClasses() throws IOException {
        if (this.classes == null) {
            this.classes = ContentScan.readClasses(this, true);
        }
        return this.classes;
    }

    public synchronized ContentScan.Classes getOwnClasses() throws IOException {
        if (this.ownClasses == null) {
            this.ownClasses = ContentScan.readClasses(this, false);
        }
        return this.ownClasses;
    }

    public synchronized ModJar getJar(String name) throws ModJarException {
        if (this.jar == null) {
            this.jar = ModJarReader.read(this, name, 0, new ZipBudget(), new Scratch()).jar();
        }
        return this.jar.withName(name);
    }

    @Override
    public synchronized byte @Nullable [] read(String entry) throws IOException {
        Set<String> all = this.getNames();
        byte[] known = this.kept.get(entry);
        JarView jarInside = this.inside.get(entry);
        if (known == null && jarInside != null) {
            known = jarInside.packed;
        }

        return known != null || !(all.contains(entry) || all.contains(entry + "/")) ? known : this.readAgain(entry);
    }

    @Override
    public synchronized JarScans.Scan scanInside(String path, byte[] bytes, String name, int at, ZipBudget counted,
            Scratch scratch) throws ModJarException {
        JarView jarInside = this.inside.get(path);
        if (jarInside == null) {
            return ModJarReader.EntryReader.super.scanInside(path, bytes, name, at, counted, scratch);
        }
        JarScans.Scan scan = ModJarReader.read(jarInside, name, at, counted, scratch);
        jarInside.jar = scan.jar();
        return scan;
    }

    public synchronized @Nullable Path getFile() {
        return this.file;
    }

    public synchronized void onWritten(Path written) {
        this.open();
        this.file = written;
        this.packed = null;
    }

    private void open() {
        if (this.opened) {
            return;
        }
        this.opened = true;
        try {
            if (this.packed == null) {
                this.openFile();
            } else {
                this.openPacked(this.packed);
            }
        } catch (IOException e) {
            this.broken = e;
        } catch (RuntimeException e) {
            this.broken = new IOException("it could not be read as a jar", e);
        }
    }

    private void openFile() throws IOException {
        try (ZipFile zip = this.openZip()) {
            Map<String, ZipEntry> entries = new LinkedHashMap<>();
            zip.stream().forEach(entry -> entries.put(entry.getName(), entry));
            this.names = new LinkedHashSet<>(entries.keySet());
            for (ZipEntry entry : entries.values()) {
                if (this.isKept(entry.getName(), entry.getSize())) {
                    this.keep(entry.getName(), () -> read(zip, entry, this.budget));
                }
            }
        }
    }

    private void openPacked(byte[] bytes) throws IOException {
        ZipBytes zip;
        try {
            zip = new ZipBytes(bytes);
        } catch (ZipBytes.Zip64Exception tooLarge) {
            this.openStream(bytes);
            return;
        }
        this.names = new LinkedHashSet<>(zip.getNames());
        for (String name : this.names) {
            if (this.isKept(name, zip.getSize(name))) {
                this.keep(name, () -> zip.read(name, this.budget));
            }
        }
    }

    private void openStream(byte[] bytes) throws IOException {
        Set<String> seen = new LinkedHashSet<>();
        this.names = seen;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                seen.add(entry.getName());
                if (entry.getName().endsWith(".json") || this.isKept(entry.getName(), 0)) {
                    byte[] read = this.budget.read(zip);
                    this.keep(entry.getName(), () -> read);
                }
            }
        }
    }

    private boolean isKept(String name, long size) {
        return name.endsWith(".class") || (name.endsWith(".jar") && this.depth < ModJarReader.MAX_DEPTH)
                || (size >= 0 && size <= MOST_KEPT && !name.endsWith("/") && !name.startsWith("assets/")
                && !name.startsWith("data/"));
    }

    private void keep(String name, Entry entry) {
        try {
            byte[] bytes = entry.read();
            if (bytes != null && name.endsWith(".jar") && this.depth < ModJarReader.MAX_DEPTH) {
                this.inside.put(name, new JarView(bytes, this.depth + 1, this.budget));
            } else if (bytes != null) {
                this.kept.put(name, bytes);
            }
        } catch (IOException e) {
        }
    }

    private byte @Nullable [] readAgain(String entry) throws IOException {
        if (this.packed != null) {
            return new ZipBytes(this.packed).read(entry, this.countFor(entry));
        }
        try (ZipFile zip = this.openZip()) {
            ZipEntry found = zip.getEntry(entry);
            return found == null ? null : read(zip, found, this.countFor(entry));
        }
    }

    private ZipFile openZip() throws IOException {
        if (this.file == null) {
            throw new IOException("neither a file nor its bytes are held");
        }
        return new ZipFile(this.file.toFile());
    }

    private ZipBudget countFor(String entry) {
        return entry.endsWith(".class") || entry.endsWith(".jar") ? this.budget : new ZipBudget();
    }

    private static byte[] read(ZipFile zip, ZipEntry entry, ZipBudget budget) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return budget.read(in, entry.getSize());
        }
    }

    @FunctionalInterface
    private interface Entry {
        byte @Nullable [] read() throws IOException;
    }
}
