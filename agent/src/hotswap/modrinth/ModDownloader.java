package hotswap.modrinth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import hotswap.modrinth.ModrinthClient.Dependency;
import hotswap.modrinth.ModrinthClient.FileInfo;
import hotswap.modrinth.ModrinthClient.ModrinthException;
import hotswap.modrinth.ModrinthClient.Version;

/**
 * Decides what to download for a mod name, and puts the files on disk.
 *
 * It picks the newest full release for the configured game version and loader (falling back to
 * a beta or alpha only if there is no release, and saying so), downloads the main .jar, and
 * follows REQUIRED dependencies a few levels deep. Optional and embedded dependencies are
 * skipped. Files go into the downloads folder, never straight into mods: nothing is installed or
 * run by this class.
 */
public final class ModDownloader {

    private static final int MAX_DEPTH = 3;
    private static final int MAX_FILES = 12;

    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+() -]{0,120}\\.jar");
    private static final Pattern WINDOWS_RESERVED = Pattern.compile("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?");

    private final ModrinthClient client;
    private final String gameVersion;
    private final String loader;
    private final Path downloadDir;
    private final Path modsDir;

    public ModDownloader(ModrinthClient client, String gameVersion, String loader, Path downloadDir, Path modsDir) {
        this.client = client;
        this.gameVersion = gameVersion;
        this.loader = loader;
        this.downloadDir = downloadDir.toAbsolutePath().normalize();
        this.modsDir = modsDir.toAbsolutePath().normalize();
    }

    /** Downloads the mod and its required dependencies. Returns true if the mod itself is now on disk. */
    public boolean get(String slug, Reporter out) {
        Run run = new Run(out);
        try {
            run.fetch(slug, null, 0);
            if (run.problems > 0) {
                out.line(run.problems + " required dependenc" + (run.problems == 1 ? "y" : "ies")
                        + " could not be downloaded, so this mod may not start without them.");
            }
            return true;
        } catch (ModrinthException e) {
            out.line(e.getMessage());
            return false;
        }
    }

    private final class Run {
        private final Reporter out;
        private final Set<String> seen = new HashSet<>();
        private int files;
        private int problems;

        Run(Reporter out) {
            this.out = out;
        }

        void fetch(String idOrSlug, String exactVersionId, int depth) throws ModrinthException {
            Version v = null;
            if (exactVersionId != null) {
                Version exact = client.version(exactVersionId);
                if (isCompatible(exact)) {
                    v = exact;
                } else if (idOrSlug == null) {
                    idOrSlug = exact.projectId;
                }
            }
            if (v == null) {
                if (idOrSlug == null) {
                    throw new ModrinthException("A dependency has no project to look up.");
                }
                v = choose(client.versions(idOrSlug, gameVersion, loader));
                if (v == null) {
                    throw new ModrinthException("'" + idOrSlug + "' has no " + loader + " version for Minecraft "
                            + gameVersion + " on Modrinth.");
                }
            }
            if (!isCompatible(v)) {
                throw new ModrinthException("Modrinth returned a version that does not match " + loader + " "
                        + gameVersion + ", so I skipped it.");
            }

            String key = v.projectId != null ? v.projectId : idOrSlug;
            if (!seen.add(key)) {
                return; // already handled (a duplicate, or a dependency loop)
            }
            if (!"release".equals(v.versionType)) {
                out.line("There is no full release, so I used a " + v.versionType + " version (" + v.versionNumber + ").");
            }

            FileInfo file = chooseFile(v);
            String name = safeFileName(file.filename);
            Path target = downloadDir.resolve(name).normalize();
            if (!target.startsWith(downloadDir)) {
                throw new ModrinthException("Refusing a file name that points outside the downloads folder.");
            }

            if (Files.exists(modsDir.resolve(name))) {
                out.line("Already in your mods folder: " + name);
            } else if (alreadyDownloaded(target, file)) {
                out.line("Already downloaded: " + name);
            } else {
                if (files >= MAX_FILES) {
                    throw new ModrinthException("That is more than " + MAX_FILES + " files, so I stopped.");
                }
                client.download(file, target);
                files++;
                out.line("Downloaded " + name + " (" + formatBytes(file.size) + ")");
            }

            followDependencies(v, depth);
        }

        private void followDependencies(Version v, int depth) {
            int optional = 0;
            for (Dependency dep : v.dependencies) {
                String type = dep.type == null ? "" : dep.type;
                if (type.equals("optional")) {
                    optional++;
                } else if (type.equals("incompatible")) {
                    warnIncompatible(dep);
                } else if (type.equals("required")) {
                    if (dep.projectId == null && dep.versionId == null) {
                        continue; // nothing we can look up
                    }
                    if (depth >= MAX_DEPTH) {
                        out.line("Stopped following dependencies (too many levels deep).");
                        problems++;
                        return;
                    }
                    try {
                        fetch(dep.projectId, dep.versionId, depth + 1);
                    } catch (ModrinthException e) {
                        problems++;
                        out.line("Dependency problem: " + e.getMessage());
                    }
                }
            }
            if (optional > 0) {
                out.line(optional + " optional add-on" + (optional == 1 ? "" : "s") + " not downloaded.");
            }
        }

        private void warnIncompatible(Dependency dep) {
            String label = dep.projectId != null ? dep.projectId : "another mod";
            try {
                if (dep.projectId != null) {
                    String title = client.project(dep.projectId).title;
                    if (title != null) {
                        label = title;
                    }
                }
            } catch (ModrinthException ignored) {
                // The warning is still useful without the name.
            }
            out.line("Warning: this mod says it does not work together with " + label + ".");
        }
    }

    private boolean isCompatible(Version v) {
        return v.gameVersions.contains(gameVersion) && containsIgnoreCase(v.loaders, loader);
    }

    private static boolean containsIgnoreCase(List<String> list, String wanted) {
        for (String s : list) {
            if (s.equalsIgnoreCase(wanted)) {
                return true;
            }
        }
        return false;
    }

    private static boolean alreadyDownloaded(Path target, FileInfo file) {
        try {
            return Files.isRegularFile(target) && file.sha512 != null
                    && ModrinthClient.sha512Of(target).equalsIgnoreCase(file.sha512);
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Choosing (static and package-private so the tests can call them)
    // ------------------------------------------------------------------

    /** Newest full release; failing that the newest beta, then alpha. Unlisted/draft versions only if nothing else. */
    static Version choose(List<Version> versions) {
        if (versions == null || versions.isEmpty()) {
            return null;
        }
        List<Version> pool = new ArrayList<>();
        for (Version v : versions) {
            if (v.status == null || v.status.equals("listed")) {
                pool.add(v);
            }
        }
        if (pool.isEmpty()) {
            pool.addAll(versions);
        }
        Collections.sort(pool, new Comparator<Version>() {
            @Override
            public int compare(Version a, Version b) {
                String da = a.datePublished == null ? "" : a.datePublished;
                String db = b.datePublished == null ? "" : b.datePublished;
                return db.compareTo(da); // ISO-8601 dates sort correctly as text; newest first
            }
        });
        for (String type : new String[] {"release", "beta", "alpha"}) {
            for (Version v : pool) {
                if (type.equals(v.versionType)) {
                    return v;
                }
            }
        }
        return pool.get(0);
    }

    /** The primary .jar, or failing that the first .jar that is not a sources/dev/javadoc/resource-pack file. */
    static FileInfo chooseFile(Version v) throws ModrinthException {
        FileInfo fallback = null;
        for (FileInfo f : v.files) {
            if (f.filename == null || !f.filename.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                continue;
            }
            String type = f.fileType == null ? "" : f.fileType;
            if (type.equals("sources-jar") || type.equals("dev-jar") || type.equals("javadoc-jar")
                    || type.equals("signature") || type.endsWith("resource-pack")) {
                continue;
            }
            if (f.primary) {
                return f;
            }
            if (fallback == null) {
                fallback = f;
            }
        }
        if (fallback == null) {
            throw new ModrinthException("That version has no .jar file to download.");
        }
        return fallback;
    }

    /** The file name only if it is a plain, harmless .jar name; anything else is refused, not "cleaned up". */
    static String safeFileName(String name) throws ModrinthException {
        if (name == null || !SAFE_NAME.matcher(name).matches() || name.contains("..")
                || WINDOWS_RESERVED.matcher(name).matches()) {
            throw new ModrinthException("Refusing a suspicious file name from Modrinth: '"
                    + (name == null ? "" : name.replaceAll("[^\\x20-\\x7E]", "?")) + "'.");
        }
        return name;
    }

    static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0);
    }
}
