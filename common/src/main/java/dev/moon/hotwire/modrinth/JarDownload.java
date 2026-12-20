package dev.moon.hotwire.modrinth;

import dev.moon.hotwire.config.AtomicFiles;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class JarDownload {
    private static final Logger LOGGER = LoggerFactory.getLogger(JarDownload.class);

    private static final int TRIES = 7;
    private static final Duration STALL = Duration.ofSeconds(15);

    private static volatile long stallMillis = STALL.toMillis();
    private static volatile long retryMillis = 1_000;

    private static final long LOOK_MILLIS = 200;

    static final Semaphore CONNECTIONS = new Semaphore(8);

    private final HttpClient http;
    private final String agent;

    private final @Nullable DeltaDownload deltas;

    static void setWaitsForTest(long stall, long retry) {
        stallMillis = stall;
        retryMillis = retry;
    }

    JarDownload(HttpClient http, String agent) {
        this(http, agent, null);
    }

    JarDownload(HttpClient http, String agent, @Nullable DeltaDownload deltas) {
        this.http = http;
        this.agent = agent;
        this.deltas = deltas;
    }

    static final class WrongFile extends IOException {
        private static final long serialVersionUID = 1L;

        WrongFile(String why) {
            super(why);
        }
    }

    private static final byte[] ZIP_START = {'P', 'K', 3, 4};

    static void markCounted(Path part) {
        try (FileChannel channel = FileChannel.open(part, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            markCounted(channel);
        } catch (IOException e) {
            LOGGER.info("[Hotwire] {} could not be marked as counted: {}", part.getFileName(), e.getMessage());
        }
    }

    private static void markCounted(FileChannel part) {
        try {
            if (part.size() == 0) {
                part.write(ByteBuffer.wrap(ZIP_START), 0);
            }
        } catch (IOException e) {
        }
    }

    void fetch(String url, long size, String sha512, @Nullable UpdateFrom from, Path into, LongConsumer onBytes)
            throws IOException {
        DeltaDownload delta = this.deltas;
        Path built = into.resolveSibling(into.getFileName() + ".delta");
        if (from != null) {
            detachInstalled(into, from.jar());
            detachInstalled(built, from.jar());
        }
        if (from != null && delta != null && (Files.notExists(into) || Files.size(into) == 0)) {
            DeltaDownload.Result result;
            try {
                result = delta.fetch(url, size, sha512, from, built, into, onBytes);

                if (result != DeltaDownload.Result.WHOLE) {
                    AtomicFiles.moveInto(built, into);
                }
                if (result == DeltaDownload.Result.DONE) {
                    return;
                }
            } finally {
                try {
                    AtomicFiles.deleteIfExists(built);
                } catch (IOException e) {
                    LOGGER.info("[Hotwire] {} stays until the next start: {}", built.getFileName(), e.getMessage());
                }
            }

            this.fetch(url, size, sha512, into, onBytes, result == DeltaDownload.Result.COUNTED);
            return;
        }
        this.fetch(url, size, sha512, into, onBytes);
    }

    private static void detachInstalled(Path file, Path installed) throws IOException {
        if (Files.exists(file) && Files.isSameFile(file, installed)) {
            if (file.toAbsolutePath().normalize().equals(installed.toAbsolutePath().normalize())) {
                throw new IOException(file.getFileName() + " is the installed jar itself");
            }
            Files.delete(file);
        }
    }

    void fetch(String url, long size, String sha512, Path into, LongConsumer onBytes) throws IOException {
        this.fetch(url, size, sha512, into, onBytes, false);
    }

    private void fetch(String url, long size, String sha512, Path into, LongConsumer onBytes, boolean counted)
            throws IOException {
        AtomicBoolean answered = new AtomicBoolean(counted);
        boolean whole;
        try (FileChannel part = FileChannel.open(into, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            boolean mine;
            try {
                FileLock writer = part.tryLock(Long.MAX_VALUE - 1, 1, false);
                mine = writer != null;
            } catch (OverlappingFileLockException e) {
                mine = false;
            } catch (IOException e) {
                mine = true;
            }
            if (!mine) {
                throw new IOException(into.getFileName() + " is being downloaded by another game");
            }
            long left = part.size();
            if (left > size) {
                part.truncate(0);
                left = 0;
            }
            this.fetchFrom(url, size, part, left, onBytes, answered);
            whole = ModrinthClient.hashOf(into).equalsIgnoreCase(sha512);

            if (!whole) {
                LOGGER.info("[Hotwire] {} came out wrong{}; starting it over", url,
                        left > 0 ? " with what an earlier try left" : "");
                part.truncate(0);
                answered.set(true);
                markCounted(part);
                this.fetchFrom(url, size, part, 0, onBytes, answered);
                whole = ModrinthClient.hashOf(into).equalsIgnoreCase(sha512);
            }

            part.force(true);
        }
        if (!whole) {
            Files.deleteIfExists(into);
            throw new IOException("the download of " + url + " does not match Modrinth's hash");
        }
    }

    private void fetchFrom(String url, long size, FileChannel part, long from, LongConsumer onBytes,
            AtomicBoolean answered) throws IOException {
        AtomicLong at = new AtomicLong(from);
        onBytes.accept(from);
        IOException last = null;
        long reached = from;
        for (int tried = 0; tried < TRIES && at.get() < size; tried++) {
            if (at.get() > reached) {
                reached = at.get();
                tried = 0;
            }

            do {
                awaitGo(onBytes);
                if (this.deltas != null) {
                    this.deltas.awaitOpen(onBytes);
                }
            } while (isPaused(onBytes));
            try {
                if (tried > 0) {
                    Thread.sleep(retryMillis << (tried - 1));
                }
                CONNECTIONS.acquire();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
            try {
                this.request(url, size, part, at, onBytes, answered);
                last = new IOException(url + " stopped at byte " + at.get() + " of " + size);
            } catch (WrongFile e) {
                throw e;
            } catch (IOException e) {
                last = e;

                if (isPaused(onBytes)) {
                    tried = -1;
                }
            } finally {
                CONNECTIONS.release();
            }
        }
        if (at.get() < size) {
            throw Objects.requireNonNull(last);
        }
    }

    private void request(String url, long size, FileChannel part, AtomicLong at, LongConsumer onBytes,
            AtomicBoolean answered) throws IOException {
        long from = at.get();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).header("User-Agent", this.agent)
                .GET();
        boolean ranged = from > 0 || answered.get();
        if (ranged) {
            request.header("Range", "bytes=" + from + "-");
        }
        AtomicLong heard = new AtomicLong(System.nanoTime());
        CompletableFuture<HttpResponse<Long>> pending = this.http.sendAsync(request.build(), info -> {
            long length = info.headers().firstValueAsLong("Content-Length").orElse(size);
            boolean jar = info.statusCode() == 200 && length == size;
            if (info.statusCode() == 200 && !jar) {
                return new DeltaDownload.AnswerDrop(new WrongFile(url + " came as " + length + " bytes, not " + size));
            }
            if (jar && from > 0) {
                at.set(0);
            }
            if (jar && !ranged) {
                answered.set(true);
                markCounted(part);
            }
            if ((info.statusCode() == 429 || info.statusCode() == 503) && this.deltas != null) {
                this.deltas.close(info.headers());
            }
            return info.statusCode() == 206 || jar
                    ? new IntoFile(part, at, size, onBytes, heard)
                    : HttpResponse.BodySubscribers.replacing(-1L);
        });
        try {
            while (true) {
                try {
                    HttpResponse<Long> response = pending.get(LOOK_MILLIS, TimeUnit.MILLISECONDS);
                    if (response.body() < 0) {
                        throw new IOException("Modrinth answered " + response.statusCode() + " for " + url);
                    }
                    return;
                } catch (TimeoutException e) {
                    if (isPaused(onBytes)) {
                        pending.cancel(true);
                        throw new IOException("held at byte " + at.get(), e);
                    }
                    if (System.nanoTime() - heard.get() > stallMillis * 1_000_000) {
                        pending.cancel(true);
                        throw new IOException("nothing of " + url + " arrived for " + stallMillis / 1_000
                                + " s, at byte " + at.get());
                    }
                }
            }
        } catch (ExecutionException e) {
            IOException failed = e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
                throw Unreachable.describe(failed);
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    private static void awaitGo(LongConsumer onBytes) throws IOException {
        if (onBytes instanceof Downloads.Feed feed) {
            feed.awaitGo();
        }
    }

    private static boolean isPaused(LongConsumer onBytes) {
        return onBytes instanceof Downloads.Feed feed && feed.isPaused();
    }

    private static final class IntoFile implements HttpResponse.BodySubscriber<Long> {
        private final FileChannel part;
        private final AtomicLong at;

        private final long size;
        private final LongConsumer onBytes;
        private final AtomicLong heard;
        private final CompletableFuture<Long> done = new CompletableFuture<>();
        private Flow.@Nullable Subscription subscription;

        IntoFile(FileChannel part, AtomicLong at, long size, LongConsumer onBytes, AtomicLong heard) {
            this.part = part;
            this.at = at;
            this.size = size;
            this.onBytes = onBytes;
            this.heard = heard;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            Flow.Subscription asking = Objects.requireNonNull(this.subscription);
            try {
                for (ByteBuffer buffer : buffers) {
                    long position = this.at.get();
                    if (position + buffer.remaining() > this.size) {
                        throw new IOException("the download went on past its " + this.size + " bytes");
                    }
                    while (buffer.hasRemaining()) {
                        position += this.part.write(buffer, position);
                    }
                    this.at.set(position);
                    this.onBytes.accept(position);
                }
                this.heard.set(System.nanoTime());
                asking.request(1);
            } catch (IOException e) {
                asking.cancel();
                this.done.completeExceptionally(e);
            }
        }

        @Override
        public void onError(Throwable thrown) {
            this.done.completeExceptionally(thrown);
        }

        @Override
        public void onComplete() {
            this.done.complete(this.at.get());
        }

        @Override
        public CompletionStage<Long> getBody() {
            return this.done;
        }
    }
}
