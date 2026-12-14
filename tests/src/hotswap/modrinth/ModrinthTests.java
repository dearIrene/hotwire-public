package hotswap.modrinth;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import hotswap.modrinth.ModrinthClient.FileInfo;
import hotswap.modrinth.ModrinthClient.Hit;
import hotswap.modrinth.ModrinthClient.ModrinthException;
import hotswap.modrinth.ModrinthClient.Project;
import hotswap.modrinth.ModrinthClient.Version;

/**
 * Tests for the Modrinth code, run against a fake Modrinth server on 127.0.0.1.
 * The fake server answers in the shapes the official API documentation describes.
 *
 * No test framework: a failed check prints FAIL and the program exits with code 1.
 */
public final class ModrinthTests {

    private static int passed;
    private static int failed;

    // ---- fake server state ----
    private static HttpServer server;
    private static String base;                                   // http://127.0.0.1:port
    private static final List<String> requests = new CopyOnWriteArrayList<>();
    private static final List<String> userAgents = new CopyOnWriteArrayList<>();
    private static final Map<String, byte[]> served = new HashMap<>();     // /files/<name> -> bytes
    private static final Map<String, String> versionsBySlug = new HashMap<>();
    private static final Map<String, String> versionById = new HashMap<>();
    private static final Map<String, String> projectById = new HashMap<>();
    private static final Map<String, Integer> forcedStatus = new HashMap<>();
    private static final Map<String, String> forcedBody = new HashMap<>();

    public static void main(String[] args) throws Exception {
        startServer();
        try {
            jsonTests();
            selectionTests();
            clientTests();
            downloadTests();
            downloaderTests();
            commandTests();
        } finally {
            server.stop(0);
        }
        System.out.println();
        System.out.println(passed + " checks passed, " + failed + " failed.");
        System.exit(failed == 0 ? 0 : 1);
    }

    // ==================================================================
    // JSON
    // ==================================================================

    private static void jsonTests() {
        section("Json");
        Object doc = Json.parse("{\"a\":[1,2.5,\"x\",true,null,{\"b\":-3e2}],\"c\":\"\\u00e9\\ud83d\\ude00\\n\\\"q\\\"\"}");
        List<Object> a = Json.list(Json.map(doc).get("a"));
        check(a.size() == 6, "array length");
        check(Long.valueOf(1).equals(a.get(0)), "whole number is a Long");
        check(Double.valueOf(2.5).equals(a.get(1)), "decimal is a Double");
        check(Boolean.TRUE.equals(a.get(3)) && a.get(4) == null, "true and null");
        check(Double.valueOf(-300).equals(Json.map(a.get(5)).get("b")), "exponent number");
        check("\u00e9\ud83d\ude00\n\"q\"".equals(Json.str(doc, "c")), "string escapes and surrogate pair");

        for (String bad : new String[] {"{\"a\":}", "[1,2", "\"abc", "{\"a\":1} x", "nul", "{\"a\" 1}", "[1,]x", "\"\\q\"", ""}) {
            check(throwsIllegalArgument(bad), "rejects invalid JSON: " + bad);
        }
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            deep.append('[');
        }
        check(throwsIllegalArgument(deep.toString()), "deeply nested JSON is refused, no stack overflow");
    }

    private static boolean throwsIllegalArgument(String json) {
        try {
            Json.parse(json);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ==================================================================
    // Choosing versions and files, and file name safety
    // ==================================================================

    private static void selectionTests() throws Exception {
        section("Choosing versions and files");
        Version release1 = ver("r1", "release", "2024-01-01T00:00:00Z", "listed");
        Version release2 = ver("r2", "release", "2024-03-01T00:00:00Z", "listed");
        Version betaNewer = ver("b1", "beta", "2024-06-01T00:00:00Z", "listed");
        Version unlistedRelease = ver("u1", "release", "2025-01-01T00:00:00Z", "unlisted");
        check("r2".equals(ModDownloader.choose(Arrays.asList(release1, betaNewer, release2, unlistedRelease)).id),
                "newest listed release wins over a newer beta and an unlisted release");
        check("b1".equals(ModDownloader.choose(Arrays.asList(betaNewer, ver("b0", "beta", "2024-02-01T00:00:00Z", "listed"))).id),
                "with only betas, the newest beta");
        check("u1".equals(ModDownloader.choose(Collections.singletonList(unlistedRelease)).id),
                "an unlisted version is used only when nothing else exists");
        check(ModDownloader.choose(new ArrayList<Version>()) == null, "no versions gives null");

        Version withSources = new Version();
        withSources.files.add(fileInfo("mod-sources.jar", false, "sources-jar"));
        withSources.files.add(fileInfo("mod-1.0.jar", true, null));
        check("mod-1.0.jar".equals(ModDownloader.chooseFile(withSources).filename), "primary jar chosen, sources skipped");

        Version noPrimary = new Version();
        noPrimary.files.add(fileInfo("readme.txt", false, null));
        noPrimary.files.add(fileInfo("dev.jar", false, "dev-jar"));
        noPrimary.files.add(fileInfo("real.jar", false, null));
        check("real.jar".equals(ModDownloader.chooseFile(noPrimary).filename), "falls back to the first real jar");

        Version onlySources = new Version();
        onlySources.files.add(fileInfo("a-sources.jar", true, "sources-jar"));
        check(throwsModrinth(() -> ModDownloader.chooseFile(onlySources)), "a version with only a sources jar is refused");

        for (String ok : new String[] {"jei-1.20.1-forge-15.20.0.112.jar", "Some Mod (1.20.1).jar", "a_b+c.jar"}) {
            check(ok.equals(ModDownloader.safeFileName(ok)), "accepts file name: " + ok);
        }
        for (String bad : new String[] {"../evil.jar", "a/b.jar", "a\\b.jar", "CON.jar", "nul.jar", "evil.exe", ".hidden.jar",
                "x..y.jar", "C:evil.jar", "name\u0000.jar", "\u30e2\u30c3\u30c9.jar", "", repeat("a", 200) + ".jar"}) {
            check(throwsModrinth(() -> ModDownloader.safeFileName(bad)), "refuses file name: " + printable(bad));
        }
        check(throwsModrinth(() -> ModDownloader.safeFileName(null)), "refuses a missing file name");
    }

    // ==================================================================
    // The client: requests, parsing, validation, errors
    // ==================================================================

    private static void clientTests() throws Exception {
        section("Client requests and errors");
        ModrinthClient client = testClient("hotswap-test/1.0");

        requests.clear();
        userAgents.clear();
        List<Hit> hits = client.search("map", "1.20.1", "forge", 5);
        String req = requests.get(0);
        Map<String, String> q = queryOf(req);
        check(req.startsWith("/v2/search?"), "search uses GET /v2/search");
        check("map".equals(q.get("query")), "search sends the query");
        check("[[\"project_type:mod\"],[\"categories:forge\"],[\"versions:1.20.1\"]]".equals(q.get("facets")),
                "search sends the facets exactly as documented: " + q.get("facets"));
        check("5".equals(q.get("limit")), "search sends the limit");
        check("hotswap-test/1.0".equals(userAgents.get(0)), "the User-Agent is sent");
        check(hits.size() == 2 && "xaero".equals(hits.get(0).slug) && hits.get(0).downloads == 12345678L, "search hits are parsed");

        requests.clear();
        client.search("a & b=c \"quoted\" \u00e9", "1.20.1", "forge", 3);
        check("a & b=c \"quoted\" \u00e9".equals(queryOf(requests.get(0)).get("query")), "special characters in a query survive encoding");

        requests.clear();
        List<Version> versions = client.versions("alpha", "1.20.1", "forge");
        Map<String, String> vq = queryOf(requests.get(0));
        check(requests.get(0).startsWith("/v2/project/alpha/version?"), "versions uses GET /v2/project/{slug}/version");
        check("[\"forge\"]".equals(vq.get("loaders")) && "[\"1.20.1\"]".equals(vq.get("game_versions")),
                "loaders and game_versions are JSON arrays: " + vq);
        check("false".equals(vq.get("include_changelog")), "the changelog is not requested");
        check(versions.size() == 4, "versions are parsed (" + versions.size() + ")");
        Version release3 = versions.get(1);
        check("3.0".equals(release3.versionNumber) && release3.files.size() == 2 && release3.dependencies.size() >= 3,
                "files and dependencies are parsed");

        Project p = client.project("BBBB0002");
        check("beta-lib".equals(p.slug) && "Beta Lib".equals(p.title), "project is parsed");

        // Validation happens before any request.
        requests.clear();
        check(throwsModrinth(() -> client.search("x", "1.20.1", "fo\"rge", 5)), "a loader with a quote is refused");
        check(throwsModrinth(() -> client.search("x", "1.20.1\"]],[[\"a", "forge", 5)), "a game version that tries to inject facets is refused");
        check(throwsModrinth(() -> client.versions("../etc/passwd", "1.20.1", "forge")), "a slug with .. and / is refused");
        check(throwsModrinth(() -> client.versions("a b", "1.20.1", "forge")), "a slug with a space is refused");
        check(throwsModrinth(() -> client.version("x?y=1")), "a version id with ? is refused");
        check(requests.isEmpty(), "none of the invalid input caused a request");

        forcedStatus.put("missing", 404);
        forcedStatus.put("ratelimited", 429);
        forcedStatus.put("broken", 500);
        forcedBody.put("garbage", "{not json");
        forcedBody.put("hugenest", repeat("[", 3000));
        check(messageOf(() -> client.versions("missing", "1.20.1", "forge")).contains("nothing with that name"), "404 gives a friendly message");
        String limited = messageOf(() -> client.versions("ratelimited", "1.20.1", "forge"));
        check(limited.contains("slow down") && limited.contains("42 seconds"), "429 mentions the wait: " + limited);
        check(messageOf(() -> client.versions("broken", "1.20.1", "forge")).contains("HTTP 500"), "500 is reported with its code");
        check(messageOf(() -> client.versions("garbage", "1.20.1", "forge")).contains("could not read"), "unreadable JSON gives a friendly message");
        check(messageOf(() -> client.versions("hugenest", "1.20.1", "forge")).contains("could not read"), "hostile JSON gives a friendly message");

        ModrinthClient dead = new ModrinthClient("http://127.0.0.1:1/v2", Collections.singleton("127.0.0.1"), "x", true);
        check(messageOf(() -> dead.versions("alpha", "1.20.1", "forge")).contains("Could not reach Modrinth"), "an unreachable server is reported");
    }

    // ==================================================================
    // Downloads: hashes, sizes, hosts, redirects
    // ==================================================================

    private static void downloadTests() throws Exception {
        section("Download safety");
        Path dir = Files.createTempDirectory("hotswap-dl");
        ModrinthClient client = testClient("t");

        FileInfo good = fileFor("good.jar", "GOOD-BYTES".getBytes(StandardCharsets.UTF_8));
        client.download(good, dir.resolve("good.jar"));
        check(Arrays.equals(Files.readAllBytes(dir.resolve("good.jar")), served.get("/files/good.jar")), "a good file is saved intact");
        check(noPartFiles(dir), "no temporary files are left after a good download");

        FileInfo badHash = fileFor("badhash.jar", "EVIL".getBytes(StandardCharsets.UTF_8));
        badHash.sha512 = sha512("something else".getBytes(StandardCharsets.UTF_8));
        check(messageOf(() -> client.download(badHash, dir.resolve("badhash.jar"))).contains("checksum"), "a wrong hash is refused");
        check(!Files.exists(dir.resolve("badhash.jar")) && noPartFiles(dir), "a wrong hash leaves no file behind");

        FileInfo shortFile = fileFor("short.jar", "0123456789".getBytes(StandardCharsets.UTF_8));
        shortFile.size = 50;
        check(messageOf(() -> client.download(shortFile, dir.resolve("short.jar"))).contains("incomplete"), "a truncated download is refused");
        check(!Files.exists(dir.resolve("short.jar")) && noPartFiles(dir), "a truncated download leaves nothing behind");

        FileInfo longFile = fileFor("long.jar", "0123456789-0123456789".getBytes(StandardCharsets.UTF_8));
        longFile.size = 5;
        check(messageOf(() -> client.download(longFile, dir.resolve("long.jar"))).contains("more data"), "a download bigger than declared is refused");
        check(!Files.exists(dir.resolve("long.jar")) && noPartFiles(dir), "an oversize download leaves nothing behind");

        FileInfo huge = fileFor("huge.jar", "x".getBytes(StandardCharsets.UTF_8));
        huge.size = ModrinthClient.MAX_DOWNLOAD_BYTES + 1;
        requests.clear();
        check(messageOf(() -> client.download(huge, dir.resolve("huge.jar"))).contains("Refusing a file of"), "a file over the size limit is refused");
        check(requests.isEmpty(), "...without asking the server for it");

        FileInfo noHash = fileFor("nohash.jar", "abc".getBytes(StandardCharsets.UTF_8));
        noHash.sha512 = null;
        check(messageOf(() -> client.download(noHash, dir.resolve("nohash.jar"))).contains("checksum"), "a file without a checksum is refused");
        FileInfo weirdHash = fileFor("weirdhash.jar", "abc".getBytes(StandardCharsets.UTF_8));
        weirdHash.sha512 = "nothex";
        check(messageOf(() -> client.download(weirdHash, dir.resolve("weirdhash.jar"))).contains("checksum"), "a malformed checksum is refused");

        // Hosts and schemes.
        ModrinthClient onlyCdn = new ModrinthClient(base + "/v2", Collections.singleton("cdn.modrinth.com"), "t", true);
        requests.clear();
        check(messageOf(() -> onlyCdn.download(good, dir.resolve("g2.jar"))).contains("not one of Modrinth's file servers"),
                "a download from a host that is not allowed is refused");
        check(requests.isEmpty(), "...before any request was made");

        ModrinthClient noHttp = new ModrinthClient(base + "/v2", Collections.singleton("127.0.0.1"), "t", false);
        requests.clear();
        check(messageOf(() -> noHttp.download(good, dir.resolve("g3.jar"))).contains("not https"), "plain http is refused in production mode");
        check(requests.isEmpty(), "...before any request was made");

        FileInfo userinfo = fileFor("good.jar", "GOOD-BYTES".getBytes(StandardCharsets.UTF_8));
        userinfo.url = base.replace("http://", "http://user:pw@") + "/files/good.jar";
        check(messageOf(() -> client.download(userinfo, dir.resolve("g4.jar"))).contains("user name"), "a link with a user name is refused");

        // Redirects are checked at every hop.
        FileInfo viaRedirect = fileFor("good.jar", "GOOD-BYTES".getBytes(StandardCharsets.UTF_8));
        viaRedirect.url = base + "/redir-ok";
        client.download(viaRedirect, dir.resolve("redirected.jar"));
        check(Files.exists(dir.resolve("redirected.jar")), "a redirect to an allowed host is followed");

        FileInfo toEvil = fileFor("good.jar", "GOOD-BYTES".getBytes(StandardCharsets.UTF_8));
        toEvil.url = base + "/redir-evil";
        check(messageOf(() -> client.download(toEvil, dir.resolve("evil.jar"))).contains("not one of Modrinth's file servers"),
                "a redirect to another host is refused");
        check(!Files.exists(dir.resolve("evil.jar")), "...and nothing was saved");

        FileInfo loop = fileFor("good.jar", "GOOD-BYTES".getBytes(StandardCharsets.UTF_8));
        loop.url = base + "/redir-loop";
        check(messageOf(() -> client.download(loop, dir.resolve("loop.jar"))).contains("Too many redirects"), "a redirect loop is stopped");

        FileInfo gone = fileFor("good.jar", "GOOD-BYTES".getBytes(StandardCharsets.UTF_8));
        gone.url = base + "/files/does-not-exist.jar";
        check(messageOf(() -> client.download(gone, dir.resolve("gone.jar"))).contains("404"), "a missing file is reported");
        check(noPartFiles(dir), "no temporary files are left after any failure");
    }

    // ==================================================================
    // The downloader: versions, dependencies, safety against hostile metadata
    // ==================================================================

    private static void downloaderTests() throws Exception {
        section("Downloader (versions and dependencies)");
        Path root = Files.createTempDirectory("hotswap-game");
        Path downloads = root.resolve("hotswap/downloads");
        Path mods = root.resolve("mods");
        Files.createDirectories(mods);
        ModDownloader dl = new ModDownloader(testClient("t"), "1.20.1", "forge", downloads, mods);

        List<String> out = new ArrayList<>();
        boolean ok = dl.get("alpha", out::add);
        String all = String.join("\n", out);
        check(ok, "get(alpha) succeeds:\n" + all);
        check(Files.exists(downloads.resolve("alpha-3.0.jar")), "the newest release of the main mod was downloaded");
        check(!Files.exists(downloads.resolve("alpha-4.0-beta.jar")), "the newer beta was not used");
        check(!Files.exists(downloads.resolve("alpha-3.0-sources.jar")), "the sources jar was not downloaded");
        check(Files.exists(downloads.resolve("beta-lib-1.0.jar")), "a required dependency (by project) was downloaded");
        check(Files.exists(downloads.resolve("lib-e-2.0.jar")), "a required dependency (by exact version) was downloaded");
        check(!Files.exists(downloads.resolve("opt-lib-1.0.jar")), "an optional dependency was not downloaded");
        check(all.contains("1 optional add-on not downloaded"), "optional add-ons are mentioned");
        check(all.contains("does not work together with Bad Mod"), "an incompatible mod is warned about by name");
        check(countFileHits("alpha-3.0.jar") == 1, "the main mod was fetched exactly once despite the dependency loop");

        out.clear();
        int hitsBefore = totalFileHits();
        dl.get("alpha", out::add);
        check(String.join("\n", out).contains("Already downloaded: alpha-3.0.jar"), "a second run says it is already downloaded");
        check(totalFileHits() == hitsBefore, "...and downloads nothing again");

        Files.write(mods.resolve("beta-lib-1.0.jar"), new byte[] {1});
        Files.delete(downloads.resolve("beta-lib-1.0.jar"));
        out.clear();
        dl.get("alpha", out::add);
        check(String.join("\n", out).contains("Already in your mods folder: beta-lib-1.0.jar"), "a file already in mods is not downloaded again");
        check(!Files.exists(downloads.resolve("beta-lib-1.0.jar")), "...and not copied into downloads");

        // Depth limit: chain1 -> chain2 -> chain3 -> chain4 -> chain5
        out.clear();
        dl.get("chain1", out::add);
        all = String.join("\n", out);
        check(Files.exists(downloads.resolve("chain4-1.0.jar")) && !Files.exists(downloads.resolve("chain5-1.0.jar")),
                "dependencies are followed three levels deep, no further");
        check(all.contains("Stopped following dependencies"), "hitting the depth limit is reported");

        out.clear();
        check(!dl.get("nover", out::add), "a project with no compatible version fails");
        check(String.join("\n", out).contains("has no forge version for Minecraft 1.20.1"), "...with a clear message");

        out.clear();
        check(dl.get("betaonly", out::add), "a beta-only project still downloads");
        check(String.join("\n", out).contains("no full release, so I used a beta"), "...and says it used a beta");

        out.clear();
        check(dl.get("depfails", out::add), "the main mod downloads even if a dependency fails");
        all = String.join("\n", out);
        check(Files.exists(downloads.resolve("depfails-1.0.jar")), "...and is on disk");
        check(all.contains("Dependency problem") && all.contains("1 required dependency could not be downloaded"), "...and the problem is reported:\n" + all);

        out.clear();
        check(!dl.get("evilname", out::add), "a hostile file name (../../evil.jar) is refused");
        check(String.join("\n", out).contains("suspicious file name"), "...with a clear message");
        check(!Files.exists(root.resolve("evil.jar")) && !Files.exists(root.resolve("hotswap/evil.jar")), "...and nothing was written outside the folder");

        out.clear();
        check(!dl.get("evilhost", out::add), "a file on a foreign host is refused");
        check(String.join("\n", out).contains("not one of Modrinth's file servers"), "...with a clear message");

        out.clear();
        check(!dl.get("wrongloader", out::add), "a version that does not match the loader is refused even if the server sends it");
        check(String.join("\n", out).contains("does not match"), "...with a clear message");

        check(noPartFiles(downloads), "no temporary files remain in downloads");
    }

    // ==================================================================
    // The chat commands
    // ==================================================================

    private static void commandTests() throws Exception {
        section("Chat commands");
        check(Commands.isCommand("!mr") && Commands.isCommand("  !MR search x ") && Commands.isCommand("!mr get a"),
                "!mr is recognised in any case, with spaces around");
        check(!Commands.isCommand("!mrx") && !Commands.isCommand("hello !mr") && !Commands.isCommand("!m") && !Commands.isCommand(null),
                "other messages are left alone");

        Path game = Files.createTempDirectory("hotswap-cmd");
        List<String> logs = new ArrayList<>();
        Commands cmd = new Commands(game, "0.4.0", ua -> new ModrinthClient(base + "/v2", Collections.singleton("127.0.0.1"), ua, true), logs::add);

        requests.clear();
        List<String> out = new ArrayList<>();
        cmd.handle("!mr help", out::add);
        check(out.size() >= 3 && out.get(0).startsWith("\u00a7b[Modrinth]\u00a7r Commands:"), "help prints the commands with a prefix");
        check(requests.isEmpty() && !Files.exists(game.resolve("hotswap")), "help touches neither the network nor the disk");

        out.clear();
        cmd.handle("!mr", out::add);
        check(out.size() >= 3, "a bare !mr shows help");

        out.clear();
        cmd.handle("!mr frobnicate", out::add);
        check(out.get(0).contains("do not know 'frobnicate'"), "an unknown command is explained");
        check(Files.isRegularFile(game.resolve("hotswap/config.properties")), "the settings file is created on first real use");
        String cfg = new String(Files.readAllBytes(game.resolve("hotswap/config.properties")), StandardCharsets.UTF_8);
        check(cfg.contains("game_version=1.20.1") && cfg.contains("loader=forge"), "...with the defaults");

        out.clear();
        userAgents.clear();
        cmd.handle("!mr search map", out::add);
        String joined = String.join("\n", out);
        check(joined.contains("Xaero's Minimap [xaero]") && joined.contains("12.3M downloads"), "search shows title, slug and downloads:\n" + joined);
        check(!stripPrefixes(out).contains("\u00a7"), "section signs from the internet cannot reach the chat");
        check(!stripPrefixes(out).matches("(?s).*[\\p{Cntrl}&&[^\\n]].*"), "control characters from the internet cannot reach the chat");
        check("hotswap-mod/0.4.0".equals(userAgents.get(0)), "the default User-Agent has no contact: " + userAgents.get(0));

        out.clear();
        cmd.handle("!mr search", out::add);
        check(out.get(0).contains("Say what to look for"), "search without words explains itself");

        // Settings
        Files.write(game.resolve("hotswap/config.properties"),
                "game_version=1.20.1\nloader=forge\ncontact=me@example.com\n".getBytes(StandardCharsets.UTF_8));
        userAgents.clear();
        cmd.handle("!mr search map", out::add);
        check("hotswap-mod/0.4.0 (me@example.com)".equals(userAgents.get(0)), "the contact setting goes into the User-Agent: " + userAgents.get(0));

        Files.write(game.resolve("hotswap/config.properties"),
                "contact=a\\r\\nX-Evil: 1\nloader=forge\n".getBytes(StandardCharsets.UTF_8));
        userAgents.clear();
        out.clear();
        cmd.handle("!mr search map", out::add);
        check("hotswap-mod/0.4.0".equals(userAgents.get(0)), "a contact with a line break cannot add HTTP headers: " + userAgents.get(0));
        check(String.join("\n", out).contains("'contact' setting has characters I do not allow"), "...and the player is told");

        Files.write(game.resolve("hotswap/config.properties"),
                "game_version=1.20.1\"]],[[\"x\nloader=forge\n".getBytes(StandardCharsets.UTF_8));
        out.clear();
        requests.clear();
        cmd.handle("!mr search map", out::add);
        check(String.join("\n", out).contains("'game_version' setting is not valid"), "an invalid game_version is reported");
        check(queryOf(requests.get(0)).get("facets").contains("versions:1.20.1\"]"), "...and the default is used instead");

        Files.write(game.resolve("hotswap/config.properties"), "game_version=1.20.1\nloader=forge\n".getBytes(StandardCharsets.UTF_8));

        // get
        out.clear();
        cmd.handle("!mr get https://modrinth.com/mod/beta-lib/versions", out::add);
        joined = String.join("\n", out);
        check(Files.exists(game.resolve("hotswap/downloads/beta-lib-1.0.jar")), "a modrinth.com link works as a name:\n" + joined);
        check(joined.contains("Saved in hotswap/downloads"), "the player is told where the file went");

        out.clear();
        cmd.handle("!mr get", out::add);
        check(String.join("\n", out).contains("Give one mod name"), "get without a name explains itself");
        out.clear();
        cmd.handle("!mr get two names", out::add);
        check(String.join("\n", out).contains("Give one mod name"), "get with two words explains itself");
        out.clear();
        requests.clear();
        cmd.handle("!mr get ../../etc/passwd", out::add);
        check(requests.isEmpty() && String.join("\n", out).contains("not a valid Modrinth project name"), "a path-like name is refused without a request");

        out.clear();
        cmd.handle("!mr get missing", out::add);
        check(String.join("\n", out).contains("nothing with that name"), "a project that does not exist is reported");

        out.clear();
        for (int i = 0; i < 3; i++) {
            cmd.handleAsync("!mr help", out::add);
        }
        long end = System.currentTimeMillis() + 3000;
        while (out.size() < 9 && System.currentTimeMillis() < end) {
            Thread.sleep(20);
        }
        check(out.size() >= 9, "handleAsync runs commands on a background thread");
        check(logs.isEmpty(), "no unexpected errors were logged: " + logs);
    }

    // ==================================================================
    // Fake Modrinth server
    // ==================================================================

    private static void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(java.net.InetAddress.getByName("127.0.0.1"), 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", ModrinthTests::handle);
        server.start();
        buildData();
    }

    private static void buildData() throws Exception {
        // alpha: newest release is 3.0; a newer beta 4.0 exists; deps cover every type.
        String alphaFiles = fileJson("alpha-3.0-sources.jar", false, "sources-jar") + "," + fileJson("alpha-3.0.jar", true, null);
        String alphaDeps = dep("BBBB0002", null, "required") + "," + dep("CCCC0003", null, "optional") + ","
                + dep("DDDD0004", null, "incompatible") + "," + dep(null, "EEEEv001", "required") + "," + dep("PPPP0099", null, "embedded");
        versionsBySlug.put("alpha", "[" + versionJson("AAAAv004", "AAAA0001", "4.0-beta", "beta", "2024-09-01T00:00:00Z", "listed",
                "1.20.1", "forge", fileJson("alpha-4.0-beta.jar", true, null), "") + ","
                + versionJson("AAAAv003", "AAAA0001", "3.0", "release", "2024-06-01T00:00:00Z", "listed", "1.20.1", "forge", alphaFiles, alphaDeps) + ","
                + versionJson("AAAAv002", "AAAA0001", "2.0", "release", "2024-03-01T00:00:00Z", "listed", "1.20.1", "forge", fileJson("alpha-2.0.jar", true, null), "") + ","
                + versionJson("AAAAv001", "AAAA0001", "1.0", "release", "2024-01-01T00:00:00Z", "listed", "1.20.1", "forge", fileJson("alpha-1.0.jar", true, null), "")
                + "]");
        // beta-lib requires alpha again: a dependency loop.
        versionsBySlug.put("BBBB0002", "[" + versionJson("BBBBv001", "BBBB0002", "1.0", "release", "2024-01-01T00:00:00Z", "listed", "1.20.1", "forge",
                fileJson("beta-lib-1.0.jar", true, null), dep("AAAA0001", null, "required")) + "]");
        projectById.put("BBBB0002", "{\"id\":\"BBBB0002\",\"slug\":\"beta-lib\",\"title\":\"Beta Lib\"}");
        projectById.put("DDDD0004", "{\"id\":\"DDDD0004\",\"slug\":\"bad-mod\",\"title\":\"Bad Mod\"}");
        versionsBySlug.put("beta-lib", versionsBySlug.get("BBBB0002"));
        versionsBySlug.put("AAAA0001", versionsBySlug.get("alpha"));
        versionById.put("EEEEv001", versionJson("EEEEv001", "EEEE0005", "2.0", "release", "2024-01-01T00:00:00Z", "listed", "1.20.1", "forge",
                fileJson("lib-e-2.0.jar", true, null), ""));

        // A chain to test the depth limit.
        for (int i = 1; i <= 5; i++) {
            String next = i < 5 ? dep("CHAIN000" + (i + 1), null, "required") : "";
            versionsBySlug.put(i == 1 ? "chain1" : "CHAIN000" + i, "[" + versionJson("CHAINv00" + i, "CHAIN000" + i, "1.0", "release",
                    "2024-01-01T00:00:00Z", "listed", "1.20.1", "forge", fileJson("chain" + i + "-1.0.jar", true, null), next) + "]");
        }
        versionsBySlug.put("nover", "[]");
        versionsBySlug.put("betaonly", "[" + versionJson("BOv1", "BO000001", "0.1-beta", "beta", "2024-01-01T00:00:00Z", "listed", "1.20.1", "forge",
                fileJson("betaonly-0.1.jar", true, null), "") + "]");
        versionsBySlug.put("depfails", "[" + versionJson("DFv1", "DF000001", "1.0", "release", "2024-01-01T00:00:00Z", "listed", "1.20.1", "forge",
                fileJson("depfails-1.0.jar", true, null), dep("GONE0001", null, "required")) + "]");
        forcedStatus.put("GONE0001", 404);
        versionsBySlug.put("evilname", "[" + versionJson("ENv1", "EN000001", "1.0", "release", "2024-01-01T00:00:00Z", "listed", "1.20.1", "forge",
                fileJson("../../evil.jar", true, null), "") + "]");
        versionsBySlug.put("evilhost", "[" + versionJson("EHv1", "EH000001", "1.0", "release", "2024-01-01T00:00:00Z", "listed", "1.20.1", "forge",
                fileJson("evilhost-1.0.jar", true, null).replace(base + "/files/", "http://evil.example.invalid/files/"), "") + "]");
        versionsBySlug.put("wrongloader", "[" + versionJson("WLv1", "WL000001", "1.0", "release", "2024-01-01T00:00:00Z", "listed", "1.20.1", "fabric",
                fileJson("wrongloader-1.0.jar", true, null), "") + "]");
    }

    private static void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getRawPath();
        String raw = ex.getRequestURI().getRawQuery();
        requests.add(path + (raw == null ? "" : "?" + raw));
        String ua = ex.getRequestHeaders().getFirst("User-Agent");
        userAgents.add(ua == null ? "" : ua);

        try {
            if (path.startsWith("/files/")) {
                byte[] data = served.get(path);
                if (data == null) {
                    reply(ex, 404, "text/plain", "nope".getBytes(StandardCharsets.UTF_8));
                } else {
                    reply(ex, 200, "application/java-archive", data);
                }
            } else if (path.equals("/redir-ok")) {
                redirect(ex, base + "/files/good.jar");
            } else if (path.equals("/redir-evil")) {
                redirect(ex, "http://evil.example.invalid/steal.jar");
            } else if (path.equals("/redir-loop")) {
                redirect(ex, base + "/redir-loop");
            } else if (path.equals("/v2/search")) {
                reply(ex, 200, "application/json", searchJson().getBytes(StandardCharsets.UTF_8));
            } else if (path.startsWith("/v2/project/") && path.endsWith("/version")) {
                String slug = path.substring("/v2/project/".length(), path.length() - "/version".length());
                json(ex, slug, versionsBySlug.get(slug));
            } else if (path.startsWith("/v2/project/")) {
                String id = path.substring("/v2/project/".length());
                json(ex, id, projectById.get(id));
            } else if (path.startsWith("/v2/version/")) {
                String id = path.substring("/v2/version/".length());
                json(ex, id, versionById.get(id));
            } else {
                reply(ex, 404, "text/plain", "unknown".getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            ex.close();
        }
    }

    private static void json(HttpExchange ex, String key, String body) throws IOException {
        Integer status = forcedStatus.get(key);
        if (status != null) {
            if (status == 429) {
                ex.getResponseHeaders().add("X-Ratelimit-Reset", "42");
            }
            reply(ex, status, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (forcedBody.containsKey(key)) {
            reply(ex, 200, "application/json", forcedBody.get(key).getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (body == null) {
            reply(ex, 404, "application/json", "{\"error\":\"not_found\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        reply(ex, 200, "application/json", body.getBytes(StandardCharsets.UTF_8));
    }

    private static String searchJson() {
        return "{\"hits\":["
                + "{\"project_id\":\"XXXX0001\",\"slug\":\"xaero\",\"title\":\"Xaero's Minimap\",\"description\":\"Shows a map.\\nSecond line \\u00a7cRED \\u0007bell\","
                + "\"author\":\"xaero\",\"downloads\":12345678,\"project_type\":\"mod\"},"
                + "{\"project_id\":\"XXXX0002\",\"slug\":\"evil\",\"title\":\"\\u00a74Evil \\u00a7kTitle\",\"description\":\"\",\"author\":\"e\",\"downloads\":5,\"project_type\":\"mod\"}"
                + "],\"offset\":0,\"limit\":5,\"total_hits\":2}";
    }

    private static void redirect(HttpExchange ex, String location) throws IOException {
        ex.getResponseHeaders().add("Location", location);
        ex.sendResponseHeaders(302, -1);
    }

    private static void reply(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        }
    }

    // ---- JSON builders for the fake data ----

    private static String versionJson(String id, String projectId, String number, String type, String date, String status,
            String gameVersion, String loader, String files, String deps) {
        return "{\"id\":\"" + id + "\",\"project_id\":\"" + projectId + "\",\"name\":\"" + number + "\",\"version_number\":\"" + number
                + "\",\"version_type\":\"" + type + "\",\"status\":\"" + status + "\",\"date_published\":\"" + date
                + "\",\"game_versions\":[\"" + gameVersion + "\"],\"loaders\":[\"" + loader + "\"],\"files\":[" + files
                + "],\"dependencies\":[" + deps + "]}";
    }

    private static String fileJson(String name, boolean primary, String fileType) throws IOException {
        byte[] content = ("content-of-" + name).getBytes(StandardCharsets.UTF_8);
        String urlName = name.replace("../", "");
        served.put("/files/" + urlName, content);
        return "{\"hashes\":{\"sha1\":\"0\",\"sha512\":\"" + sha512(content) + "\"},\"url\":\"" + base + "/files/" + urlName
                + "\",\"filename\":\"" + name + "\",\"primary\":" + primary + ",\"size\":" + content.length
                + ",\"file_type\":" + (fileType == null ? "null" : "\"" + fileType + "\"") + "}";
    }

    private static String dep(String projectId, String versionId, String type) {
        return "{\"version_id\":" + (versionId == null ? "null" : "\"" + versionId + "\"") + ",\"project_id\":"
                + (projectId == null ? "null" : "\"" + projectId + "\"") + ",\"file_name\":null,\"dependency_type\":\"" + type + "\"}";
    }

    // ==================================================================
    // Helpers
    // ==================================================================

    private static ModrinthClient testClient(String userAgent) {
        return new ModrinthClient(base + "/v2", Collections.singleton("127.0.0.1"), userAgent, true);
    }

    private static FileInfo fileFor(String name, byte[] content) throws Exception {
        served.put("/files/" + name, content);
        FileInfo f = new FileInfo();
        f.url = base + "/files/" + name;
        f.filename = name;
        f.size = content.length;
        f.sha512 = sha512(content);
        f.primary = true;
        return f;
    }

    private static FileInfo fileInfo(String name, boolean primary, String type) {
        FileInfo f = new FileInfo();
        f.filename = name;
        f.primary = primary;
        f.fileType = type;
        return f;
    }

    private static Version ver(String id, String type, String date, String status) {
        Version v = new Version();
        v.id = id;
        v.versionType = type;
        v.datePublished = date;
        v.status = status;
        return v;
    }

    private static String sha512(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-512").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, String> queryOf(String requestLine) throws Exception {
        Map<String, String> map = new HashMap<>();
        int q = requestLine.indexOf('?');
        if (q < 0) {
            return map;
        }
        for (String pair : requestLine.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            map.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"), URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
        }
        return map;
    }

    private static boolean noPartFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return true;
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.noneMatch(p -> p.getFileName().toString().endsWith(".part"));
        }
    }

    private static int countFileHits(String name) {
        int n = 0;
        for (String r : requests) {
            if (r.equals("/files/" + name)) {
                n++;
            }
        }
        return n;
    }

    private static int totalFileHits() {
        int n = 0;
        for (String r : requests) {
            if (r.startsWith("/files/")) {
                n++;
            }
        }
        return n;
    }

    private static String stripPrefixes(List<String> lines) {
        return lines.stream().map(l -> l.replace("\u00a7b[Modrinth]\u00a7r ", "")).collect(Collectors.joining("\n"));
    }

    private interface Action {
        void run() throws Exception;
    }

    private static boolean throwsModrinth(Action a) {
        try {
            a.run();
            return false;
        } catch (ModrinthException e) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String messageOf(Action a) {
        try {
            a.run();
            return "(no error)";
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        }
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(s);
        }
        return sb.toString();
    }

    private static String printable(String s) {
        String t = s.replaceAll("[^\\x20-\\x7E]", "?");
        return t.length() > 40 ? t.substring(0, 40) + "..." : t;
    }

    private static void section(String name) {
        System.out.println();
        System.out.println("== " + name);
    }

    private static void check(boolean condition, String what) {
        if (condition) {
            passed++;
            System.out.println("  PASS  " + firstLine(what));
        } else {
            failed++;
            System.out.println("  FAIL  " + what);
        }
    }

    private static String firstLine(String s) {
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }

    @SuppressWarnings("unused")
    private static Set<String> unused() {
        return new HashSet<>();
    }
}
