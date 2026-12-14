package hotswap.modrinth;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Talks to the public Modrinth API (https://docs.modrinth.com/api/).
 *
 * Rules this class follows:
 *   - Every request carries a User-Agent that identifies this mod, as Modrinth requires.
 *   - Only the documented endpoints are used: search, list a project's versions, get a version,
 *     get a project. The limit is 300 requests per minute; HTTP 429 is reported, never retried.
 *   - Downloads only come from Modrinth's own file host, only over https, and are checked
 *     against the size and the SHA-512 hash that Modrinth publishes for the file. A download
 *     that does not match is deleted, never kept.
 *   - Nothing that is downloaded is ever executed or loaded here.
 *
 * All failures are reported as ModrinthException with a message meant for the player.
 */
public final class ModrinthClient {

    public static final String API_BASE = "https://api.modrinth.com/v2";

    /** Largest file we will download. */
    static final long MAX_DOWNLOAD_BYTES = 256L * 1024 * 1024;

    private static final int MAX_JSON_BYTES = 4 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._+-]{1,32}");
    private static final Pattern SHA512 = Pattern.compile("[0-9a-fA-F]{128}");

    private final String apiBase;
    private final Set<String> downloadHosts;
    private final String userAgent;
    private final boolean allowHttp;

    /** The real thing: Modrinth's API and Modrinth's file hosts, https only. */
    public static ModrinthClient create(String userAgent) {
        return new ModrinthClient(API_BASE,
                new HashSet<>(Arrays.asList("cdn.modrinth.com", "cdn-raw.modrinth.com")), userAgent, false);
    }

    /** Package-private so only the tests can point the client somewhere else. */
    ModrinthClient(String apiBase, Set<String> downloadHosts, String userAgent, boolean allowHttp) {
        this.apiBase = apiBase;
        this.downloadHosts = downloadHosts;
        this.userAgent = userAgent;
        this.allowHttp = allowHttp;
    }

    // ------------------------------------------------------------------
    // What the API gives back
    // ------------------------------------------------------------------

    public static final class Hit {
        public String projectId;
        public String slug;
        public String title;
        public String description;
        public String author;
        public long downloads;
    }

    public static final class Project {
        public String id;
        public String slug;
        public String title;
    }

    public static final class FileInfo {
        public String url;
        public String filename;
        public String sha512;
        public String fileType;
        public boolean primary;
        public long size;
    }

    public static final class Dependency {
        public String projectId;
        public String versionId;
        public String type;
    }

    public static final class Version {
        public String id;
        public String projectId;
        public String name;
        public String versionNumber;
        public String versionType;
        public String status;
        public String datePublished;
        public List<String> gameVersions = new ArrayList<>();
        public List<String> loaders = new ArrayList<>();
        public List<FileInfo> files = new ArrayList<>();
        public List<Dependency> dependencies = new ArrayList<>();
    }

    public static final class ModrinthException extends Exception {
        private static final long serialVersionUID = 1L;
        public final int httpStatus;

        ModrinthException(String message) {
            this(message, 0);
        }

        ModrinthException(String message, int httpStatus) {
            super(message);
            this.httpStatus = httpStatus;
        }
    }

    // ------------------------------------------------------------------
    // Endpoints
    // ------------------------------------------------------------------

    /** GET /search, restricted to mods for one loader and one game version. */
    public List<Hit> search(String query, String gameVersion, String loader, int limit) throws ModrinthException {
        requireToken(gameVersion, "game version");
        requireToken(loader, "loader");
        String cleanQuery = query == null ? "" : query.replaceAll("[\\p{Cntrl}]", " ").trim();
        if (cleanQuery.length() > 100) {
            cleanQuery = cleanQuery.substring(0, 100);
        }
        int cappedLimit = Math.max(1, Math.min(limit, 20));

        // Inner lists are OR, outer lists are AND (see the Modrinth docs on facets).
        String facets = "[[\"project_type:mod\"],[\"categories:" + loader + "\"],[\"versions:" + gameVersion + "\"]]";
        String path = "/search?query=" + enc(cleanQuery) + "&facets=" + enc(facets)
                + "&limit=" + cappedLimit + "&index=relevance";

        Object root = getJson(path);
        List<Hit> hits = new ArrayList<>();
        for (Object o : Json.objects(root, "hits")) {
            Hit h = new Hit();
            h.projectId = Json.str(o, "project_id");
            h.slug = Json.str(o, "slug");
            h.title = Json.str(o, "title");
            h.description = Json.str(o, "description");
            h.author = Json.str(o, "author");
            h.downloads = Json.num(o, "downloads", 0);
            if (h.slug != null && h.title != null) {
                hits.add(h);
            }
        }
        return hits;
    }

    /** GET /project/{id|slug}/version, filtered by loader and game version. */
    public List<Version> versions(String projectIdOrSlug, String gameVersion, String loader)
            throws ModrinthException {
        requireId(projectIdOrSlug);
        requireToken(gameVersion, "game version");
        requireToken(loader, "loader");
        String path = "/project/" + enc(projectIdOrSlug) + "/version?loaders=" + enc("[\"" + loader + "\"]")
                + "&game_versions=" + enc("[\"" + gameVersion + "\"]") + "&include_changelog=false";
        List<Version> result = new ArrayList<>();
        List<Object> list = Json.list(getJson(path));
        if (list != null) {
            for (Object o : list) {
                if (Json.map(o) != null) {
                    result.add(parseVersion(o));
                }
            }
        }
        return result;
    }

    /** GET /version/{id}. */
    public Version version(String versionId) throws ModrinthException {
        requireId(versionId);
        return parseVersion(getJson("/version/" + enc(versionId)));
    }

    /** GET /project/{id|slug}. */
    public Project project(String projectIdOrSlug) throws ModrinthException {
        requireId(projectIdOrSlug);
        Object o = getJson("/project/" + enc(projectIdOrSlug));
        Project p = new Project();
        p.id = Json.str(o, "id");
        p.slug = Json.str(o, "slug");
        p.title = Json.str(o, "title");
        return p;
    }

    private static Version parseVersion(Object o) {
        Version v = new Version();
        v.id = Json.str(o, "id");
        v.projectId = Json.str(o, "project_id");
        v.name = Json.str(o, "name");
        v.versionNumber = Json.str(o, "version_number");
        v.versionType = Json.str(o, "version_type");
        v.status = Json.str(o, "status");
        v.datePublished = Json.str(o, "date_published");
        v.gameVersions = Json.strings(o, "game_versions");
        v.loaders = Json.strings(o, "loaders");
        for (Object f : Json.objects(o, "files")) {
            FileInfo fi = new FileInfo();
            fi.url = Json.str(f, "url");
            fi.filename = Json.str(f, "filename");
            fi.fileType = Json.str(f, "file_type");
            fi.primary = Json.bool(f, "primary", false);
            fi.size = Json.num(f, "size", -1);
            Object hashes = Json.map(f) == null ? null : Json.map(f).get("hashes");
            fi.sha512 = Json.str(hashes, "sha512");
            v.files.add(fi);
        }
        for (Object d : Json.objects(o, "dependencies")) {
            Dependency dep = new Dependency();
            dep.projectId = Json.str(d, "project_id");
            dep.versionId = Json.str(d, "version_id");
            dep.type = Json.str(d, "dependency_type");
            v.dependencies.add(dep);
        }
        return v;
    }

    // ------------------------------------------------------------------
    // Downloading
    // ------------------------------------------------------------------

    /**
     * Downloads one file to target. The data goes to a temporary file next to the target and is
     * only moved into place once its size and SHA-512 hash match what Modrinth published.
     */
    public void download(FileInfo file, Path target) throws ModrinthException {
        if (file.url == null || file.url.isEmpty()) {
            throw new ModrinthException("Modrinth gave no download link for this file.");
        }
        if (file.size <= 0 || file.size > MAX_DOWNLOAD_BYTES) {
            throw new ModrinthException("Refusing a file of " + file.size + " bytes (the limit is "
                    + (MAX_DOWNLOAD_BYTES / 1024 / 1024) + " MB).");
        }
        if (file.sha512 == null || !SHA512.matcher(file.sha512).matches()) {
            throw new ModrinthException("Modrinth gave no usable checksum for this file, so I will not download it.");
        }

        Path dir = target.toAbsolutePath().getParent();
        Path part = null;
        boolean ok = false;
        HttpURLConnection connection = null;
        try {
            Files.createDirectories(dir);
            connection = openDownload(file.url);
            part = Files.createTempFile(dir, ".hotswap-", ".part");

            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            long total = 0;
            try (InputStream in = connection.getInputStream();
                    java.io.OutputStream out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[16 * 1024];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    total += n;
                    if (total > file.size) {
                        throw new ModrinthException("The server sent more data than Modrinth said the file has.");
                    }
                    digest.update(buffer, 0, n);
                    out.write(buffer, 0, n);
                }
            }
            if (total != file.size) {
                throw new ModrinthException("The download was incomplete (" + total + " of " + file.size + " bytes).");
            }
            String actual = hex(digest.digest());
            if (!actual.equalsIgnoreCase(file.sha512)) {
                throw new ModrinthException("The downloaded file does not match Modrinth's checksum, so I deleted it.");
            }
            try {
                Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException | java.nio.file.FileAlreadyExistsException e) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            }
            ok = true;
        } catch (IOException e) {
            throw new ModrinthException("Download failed: " + e.getMessage());
        } catch (NoSuchAlgorithmException e) {
            throw new ModrinthException("This Java cannot compute SHA-512, so I cannot verify downloads.");
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
            if (!ok && part != null) {
                try {
                    Files.deleteIfExists(part);
                } catch (IOException ignored) {
                    // A leftover .part file is harmless.
                }
            }
        }
    }

    /** SHA-512 of a file on disk, lower case hex. */
    static String sha512Of(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[16 * 1024];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, n);
                }
            }
            return hex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-512 not available");
        }
    }

    /** Opens the download, following redirects by hand so every hop is checked against the allowed hosts. */
    private HttpURLConnection openDownload(String firstUrl) throws IOException, ModrinthException {
        URL url = checkDownloadUrl(new URL(firstUrl));
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpURLConnection c = open(url);
            int code = c.getResponseCode();
            if (code == 200) {
                return c;
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = c.getHeaderField("Location");
                c.disconnect();
                if (location == null) {
                    throw new ModrinthException("The download link redirected nowhere.");
                }
                url = checkDownloadUrl(new URL(url, location));
                continue;
            }
            c.disconnect();
            if (code == 404) {
                throw new ModrinthException("Modrinth no longer has this file (HTTP 404).", 404);
            }
            if (code == 429) {
                throw new ModrinthException("Modrinth says slow down (rate limit). Try again in a minute.", 429);
            }
            throw new ModrinthException("The file server answered with HTTP " + code + ".");
        }
        throw new ModrinthException("Too many redirects while downloading.");
    }

    private URL checkDownloadUrl(URL url) throws ModrinthException {
        String protocol = url.getProtocol().toLowerCase(Locale.ROOT);
        boolean secure = protocol.equals("https");
        if (!secure && !(allowHttp && protocol.equals("http"))) {
            throw new ModrinthException("Refusing a download link that is not https.");
        }
        if (url.getUserInfo() != null) {
            throw new ModrinthException("Refusing a download link with a user name in it.");
        }
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        if (!downloadHosts.contains(host)) {
            throw new ModrinthException("Refusing to download from '" + host
                    + "' because it is not one of Modrinth's file servers.");
        }
        if (!allowHttp && url.getPort() != -1 && url.getPort() != 443) {
            throw new ModrinthException("Refusing a download link with an unusual port.");
        }
        return url;
    }

    // ------------------------------------------------------------------
    // HTTP plumbing
    // ------------------------------------------------------------------

    private Object getJson(String pathAndQuery) throws ModrinthException {
        HttpURLConnection c = null;
        try {
            c = open(new URL(apiBase + pathAndQuery));
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            if (code == 200) {
                String body = readLimited(c.getInputStream(), MAX_JSON_BYTES);
                return Json.parse(body);
            }
            if (code == 404) {
                throw new ModrinthException("Modrinth has nothing with that name.", 404);
            }
            if (code == 429) {
                String reset = c.getHeaderField("X-Ratelimit-Reset");
                throw new ModrinthException("Modrinth says slow down (rate limit). Try again in "
                        + (reset != null && reset.matches("\\d{1,4}") ? reset + " seconds." : "a minute."), 429);
            }
            throw new ModrinthException("Modrinth answered with HTTP " + code + ".", code);
        } catch (IOException e) {
            throw new ModrinthException("Could not reach Modrinth: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new ModrinthException("Modrinth sent an answer I could not read (" + e.getMessage() + ").");
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private HttpURLConnection open(URL url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(READ_TIMEOUT_MS);
        c.setRequestProperty("User-Agent", userAgent);
        return c;
    }

    private static String readLimited(InputStream in, int max) throws IOException {
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = stream.read(buffer)) > 0) {
                if (out.size() + n > max) {
                    throw new IOException("the answer is unreasonably large");
                }
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private static void requireId(String id) throws ModrinthException {
        if (id == null || !ID.matcher(id).matches()) {
            throw new ModrinthException("That is not a valid Modrinth project name. Use the short name from the"
                    + " project's address (letters, digits, - and _).");
        }
    }

    private static void requireToken(String value, String what) throws ModrinthException {
        if (value == null || !TOKEN.matcher(value).matches()) {
            throw new ModrinthException("The " + what + " in your settings is not valid: '" + value + "'.");
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
