package dev.moon.hotwire.ui.widgets;

import dev.moon.hotwire.seam.Games;

final class Clicks {
    private Clicks() {
    }

    static void play() {
        if (Games.isStarted()) {
            Games.getNow().playClick();
        }
    }
}
