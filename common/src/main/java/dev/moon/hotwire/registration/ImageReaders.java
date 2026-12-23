package dev.moon.hotwire.registration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;
import javax.imageio.spi.IIORegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ImageReaders {
    private static final Logger LOGGER = LoggerFactory.getLogger(ImageReaders.class);

    private record Removal(Object provider, Class<?> category) implements RegistrationJournal.Take {
        @Override
        public void restore() {
            putInto(IIORegistry.getDefaultInstance(), this.provider, this.category);
        }

        @Override
        public String describe() {
            return this.provider.getClass().getName() + " in Java's image registry";
        }
    }

    private ImageReaders() {
    }

    public static void takeOut(Collection<String> mods) {
        takeOut(mods, IIORegistry::getDefaultInstance);
    }

    static void takeOut(Collection<String> mods, Supplier<IIORegistry> readers) {
        IIORegistry registry;
        try {
            registry = readers.get();
        } catch (LinkageError e) {
            LOGGER.debug("[Hotwire] this Java's image registry would not start: {}", e.toString());
            return;
        }
        for (Iterator<Class<?>> categories = registry.getCategories(); categories.hasNext(); ) {
            Class<?> category = categories.next();
            List<Object> providers = new ArrayList<>();
            registry.getServiceProviders(category, false).forEachRemaining(providers::add);
            for (Object provider : providers) {
                String mod = Owners.findCodeMod(provider.getClass());
                if (mod != null && mods.contains(mod)) {
                    takeOutOf(registry, provider, category);
                    GameRegistrations.getJournal().addTake(mod, new Removal(provider, category));
                    LOGGER.info("[Hotwire] {}'s {} is taken out of Java's image registry", mod,
                            provider.getClass().getSimpleName());
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> void takeOutOf(IIORegistry registry, Object provider, Class<T> category) {
        registry.deregisterServiceProvider((T) provider, category);
    }

    @SuppressWarnings("unchecked")
    private static <T> void putInto(IIORegistry registry, Object provider, Class<T> category) {
        registry.registerServiceProvider((T) provider, category);
    }
}
