package dev.moon.hotwire.modrinth;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

final class PictureHosts {
    private static final Set<String> KNOWN = Set.of("imgur.com", "i.imgur.com", "cdn.modrinth.com",
            "staging-cdn.modrinth.com", "github.com", "raw.githubusercontent.com", "user-images.githubusercontent.com",
            "img.shields.io", "i.postimg.cc", "i.ibb.co", "wsrv.nl", "cf.way2muchnoise.eu", "bstats.org",
            "cdn.serilum.com", "workflow.serilum.com", "modfolio.creeperkatze.dev", "badges.crowdin.net", "moddex.gg");
    private static final String PAGES = ".github.io";
    private static final String THROUGH = "https://wsrv.nl/?n=-1&url=";

    private PictureHosts() {
    }

    static String findAddress(String url) {
        try {
            String host = new URI(url).getHost();
            if (host != null && isKnown(host.toLowerCase(Locale.ROOT))) {
                return url;
            }
        } catch (URISyntaxException e) {
        }
        return THROUGH + URLEncoder.encode(url, StandardCharsets.UTF_8);
    }

    private static boolean isKnown(String host) {
        return KNOWN.contains(host) || host.endsWith(PAGES);
    }
}
