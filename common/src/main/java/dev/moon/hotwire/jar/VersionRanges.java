package dev.moon.hotwire.jar;

import java.util.List;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;

public final class VersionRanges {
    private VersionRanges() {
    }

    public static boolean satisfies(String version, List<String> ranges) {
        return holds(version, ranges, true);
    }

    public static boolean isNamedBy(String version, List<String> ranges) {
        return holds(version, ranges, false);
    }

    private static boolean holds(String version, List<String> ranges, boolean unread) {
        try {
            Version parsed = Version.parse(version);
            for (String range : ranges) {
                if (VersionPredicate.parse(range).test(parsed)) {
                    return true;
                }
            }
            return ranges.isEmpty();
        } catch (VersionParsingException e) {
            return unread;
        }
    }
}
