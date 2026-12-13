package dev.moon.hotwire.ui.pages;

import java.nio.file.Path;

public record SessionReport(long at, String title, Path file) {
}
