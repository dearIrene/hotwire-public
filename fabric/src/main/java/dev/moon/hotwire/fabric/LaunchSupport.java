package dev.moon.hotwire.fabric;

public final class LaunchSupport {
    private static final boolean LUNAR = hasClass("com.moonsworth.lunar.genesis.Genesis",
            ClassLoader.getSystemClassLoader());
    private static final boolean FABRIC_OWN = !LUNAR && hasClass("net.fabricmc.loader.impl.launch.knot.Knot",
            LaunchSupport.class.getClassLoader());

    private LaunchSupport() {
    }

    public static boolean isFabricOwn() {
        return FABRIC_OWN;
    }

    static boolean isLunar() {
        return LUNAR;
    }

    private static boolean hasClass(String name, ClassLoader loader) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
