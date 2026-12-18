package dev.moon.hotwire.ui.widgets;

public final class Clicks {
    private static volatile Runnable sound = () -> { };

    private Clicks() {
    }

    public static void use(Runnable click) {
        sound = click;
    }

    public static void play() {
        sound.run();
    }
}
