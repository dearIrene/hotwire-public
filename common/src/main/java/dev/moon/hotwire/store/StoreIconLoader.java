package dev.moon.hotwire.store;

import dev.moon.hotwire.modrinth.StoreCache;
import dev.moon.hotwire.modrinth.StoreModel;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.ImageDecoder;
import dev.moon.hotwire.ui.widgets.StoreIcons;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class StoreIconLoader implements StoreIcons {
    private static final Logger LOGGER = LoggerFactory.getLogger(StoreIconLoader.class);
    private static final int MOST_LIVE = 160;

    private static final int FETCHERS = 6;

    private static final int MOST_PICTURES = 16;

    private final StoreModel model;
    private final StoreCache cache;

    private final Function<String, Canvas.@Nullable Image> local;
    @SuppressWarnings("ThreadPriorityCheck")
    private final ExecutorService fetchers = Executors.newFixedThreadPool(FETCHERS, Thread.ofPlatform()
            .name("hotwire-store-icons-", 0).daemon().priority(Thread.MIN_PRIORITY).factory());
    private final ImageDecoder decoder;
    private final Map<String, CompletableFuture<Optional<Canvas.Image>>> icons = new ConcurrentHashMap<>();

    private final LinkedHashMap<String, Long> seen = new LinkedHashMap<>(MOST_LIVE, 0.75f, true);
    private final Map<String, CompletableFuture<Optional<PagePicture>>> pictures = new ConcurrentHashMap<>();
    private final LinkedHashMap<String, Long> picturesSeen = new LinkedHashMap<>(MOST_PICTURES, 0.75f, true);

    private static final long UNDRAWN_NANOS = 2_000_000_000L;

    public StoreIconLoader(StoreModel model, StoreCache cache, Function<String, Canvas.@Nullable Image> local,
            ImageDecoder decoder) {
        this.decoder = decoder;
        this.model = model;
        this.cache = cache;
        this.local = local;

        this.fetchers.execute(cache::trim);
    }

    @Override
    @SuppressWarnings("FutureReturnValueIgnored")
    public Canvas.@Nullable Image find(String projectId, String url) {
        Canvas.Image own = this.local.apply(projectId);
        if (own != null) {
            return own;
        }
        if (!url.startsWith("https://cdn.modrinth.com/") && !url.startsWith(StoreModel.LOCAL_ICON)) {
            return null;
        }
        long now = System.nanoTime();
        this.seen.put(url, now);
        String oldest = findLetGo(this.seen, MOST_LIVE, now);
        if (oldest != null) {
            CompletableFuture<Optional<Canvas.Image>> gone = this.icons.remove(oldest);

            if (gone != null) {
                gone.thenAccept(found -> found.ifPresent(Canvas.Image::release));
            }
        }
        return this.icons.computeIfAbsent(url, this::load).getNow(Optional.empty()).orElse(null);
    }

    @Override
    @SuppressWarnings("FutureReturnValueIgnored")
    public @Nullable PagePicture findPicture(String url) {
        long now = System.nanoTime();
        this.picturesSeen.put(url, now);
        String oldest = findLetGo(this.picturesSeen, MOST_PICTURES, now);
        if (oldest != null) {
            CompletableFuture<Optional<PagePicture>> gone = this.pictures.remove(oldest);
            if (gone != null) {
                gone.thenAccept(found -> found.ifPresent(picture -> picture.image().release()));
            }
        }
        return this.pictures.computeIfAbsent(url, this::loadPicture).getNow(Optional.empty()).orElse(null);
    }

    static @Nullable String findLetGo(Map<String, Long> seen, int most, long now) {
        if (seen.size() <= most) {
            return null;
        }
        Map.Entry<String, Long> oldest = seen.entrySet().iterator().next();
        if (now - oldest.getValue() < UNDRAWN_NANOS) {
            return null;
        }
        seen.remove(oldest.getKey());
        return oldest.getKey();
    }

    interface Fetch {
        byte[] fetch(String url) throws IOException;
    }

    static byte[] readPicture(StoreCache cache, String url, Fetch fetch) throws IOException {
        Optional<StoreCache.Entry> kept = cache.find(StoreCache.Kind.PICTURE, url);
        if (kept.isPresent() && kept.get().fresh()) {
            return kept.get().bytes();
        }
        byte[] bytes;
        try {
            bytes = fetch.fetch(url);
        } catch (IOException e) {
            if (kept.isPresent()) {
                return kept.get().bytes();
            }
            throw e;
        }
        cache.save(StoreCache.Kind.PICTURE, url, bytes);
        return bytes;
    }

    private CompletableFuture<Optional<PagePicture>> loadPicture(String url) {
        CompletableFuture<Optional<PagePicture>> future = new CompletableFuture<>();
        this.fetchers.execute(() -> {
            try {
                byte[] bytes = readPicture(this.cache, url, this.model.getClient()::fetchPicture);
                future.complete(this.decoder.decodePicture("store-" + Integer.toHexString(url.hashCode()), url, bytes));
            } catch (IOException | RuntimeException e) {
                LOGGER.info("[Hotwire] the store could not get a picture: {}", e.toString());
                future.complete(Optional.empty());
            }
        });
        return future;
    }

    private CompletableFuture<Optional<Canvas.Image>> load(String url) {
        CompletableFuture<Optional<Canvas.Image>> future = new CompletableFuture<>();
        this.fetchers.execute(() -> {
            try {
                Optional<byte[]> bytes = url.startsWith(StoreModel.LOCAL_ICON)
                        ? Optional.ofNullable(this.model.getPacks().readIcon(url))
                        : this.cache.find(StoreCache.Kind.PICTURE, url).map(StoreCache.Entry::bytes);
                if (bytes.isEmpty() && !url.startsWith(StoreModel.LOCAL_ICON)) {
                    bytes = Optional.of(this.model.getClient().fetchFromCdn(url));
                    bytes.ifPresent(got -> this.cache.save(StoreCache.Kind.PICTURE, url, got));
                }
                String name = "store-" + Integer.toHexString(url.hashCode());
                future.complete(bytes.flatMap(got -> this.decoder.decodeIcon(name, url, got)));
            } catch (IOException | RuntimeException e) {
                Throwable root = e;
                while (root.getCause() != null) {
                    root = root.getCause();
                }
                LOGGER.info("[Hotwire] the store could not get an icon: {}{}", e.toString(),
                        e.getCause() == null ? "" : " (" + root + ")");
                future.complete(Optional.empty());
            }
        });
        return future;
    }
}
