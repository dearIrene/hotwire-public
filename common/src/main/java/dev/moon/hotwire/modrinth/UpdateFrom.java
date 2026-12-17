package dev.moon.hotwire.modrinth;

import java.nio.file.Path;

public record UpdateFrom(Path jar, String version, String newVersion) {
}
