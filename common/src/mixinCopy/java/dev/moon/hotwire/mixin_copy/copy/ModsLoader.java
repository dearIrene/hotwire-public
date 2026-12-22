package dev.moon.hotwire.mixin_copy.copy;

import java.io.IOException;
import java.net.URL;
import java.util.Enumeration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

final class ModsLoader extends ClassLoader {
    static {
        registerAsParallelCapable();
    }

    private final Set<String> defined = ConcurrentHashMap.newKeySet();

    ModsLoader() {
        super(ModsLoader.class.getClassLoader());
    }

    Set<String> getDefined() {
        return Set.copyOf(this.defined);
    }

    static boolean isMods(Object made) {
        return made.getClass().getClassLoader() instanceof ModsLoader;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (this.getClassLoadingLock(name)) {
            if (CopyMixinService.isShared(name)) {
                return CopyMixinService.getLive().loadClass(name);
            }
            Class<?> loaded = this.findLoadedClass(name);
            if (loaded != null) {
                return loaded;
            }

            if (!CopyMixinService.isCopyOwn(name) && !CopyMixinService.JdkPackages.isJdks(name)) {
                byte[] bytes = CopyMixinService.findBytesOf(name.replace('.', '/'));
                if (bytes != null) {
                    return this.define(name, bytes);
                }
            }

            try {
                return super.loadClass(name, resolve);
            } catch (ClassNotFoundException absent) {
                byte[] bytes = CopyMixinService.findBytesOf(name.replace('.', '/'));
                if (bytes == null) {
                    throw absent;
                }
                return this.define(name, bytes);
            }
        }
    }

    private Class<?> define(String name, byte[] bytes) {
        this.defined.add(name.replace('.', '/'));
        byte[] turned = ModsView.turn(bytes);
        return this.defineClass(name, turned, 0, turned.length, CopyMixinService.findDomainOf(name));
    }

    @Override
    protected @Nullable URL findResource(String name) {
        return CopyMixinService.getLive().getResource(name);
    }

    @Override
    protected Enumeration<URL> findResources(String name) throws IOException {
        return CopyMixinService.getLive().getResources(name);
    }
}
