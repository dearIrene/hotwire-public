package dev.moon.hotwire.modrinth;

import dev.moon.hotwire.config.AtomicFiles;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class DeltaDownload {
    private static final Logger LOGGER = LoggerFactory.getLogger(DeltaDownload.class);
    private static final Duration STALL = Duration.ofSeconds(15);
    private static final long LOOK_MILLIS = 200;
    private static final long DEFAULT_WAIT_SECONDS = 10;
    private static final long MOST_WAIT_SECONDS = 60;

    private static final long COUNTED_READ = 64 << 10;

    private static final long READ_THROUGH = 256 << 10;
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d{1,18})-(\\d{1,18})/(\\d{1,18})");

    enum Result {
        DONE,

        WHOLE,

        COUNTED
    }

    private final Supplier<HttpClient> http;
    private final String agent;

    private final AtomicBoolean off = new AtomicBoolean();

    private final AtomicInteger faultsInARow = new AtomicInteger();

    private static volatile long openAgainAt = System.nanoTime();

    DeltaDownload(Supplier<HttpClient> http, String agent) {
        this.http = http;
        this.agent = agent;
    }

    boolean isOff() {
        return this.off.get();
    }

    void close(HttpHeaders headers) {
        long seconds = DEFAULT_WAIT_SECONDS;
        String said = headers.firstValue("Retry-After").orElse("").trim();
        try {
            seconds = said.chars().allMatch(Character::isDigit) && !said.isEmpty() ? Long.parseLong(said)
                    : Duration.between(Instant.now(), ZonedDateTime.parse(said,
                            DateTimeFormatter.RFC_1123_DATE_TIME)).toSeconds() + 1;
        } catch (RuntimeException e) {
        }
        long wait = TimeUnit.SECONDS.toNanos(Math.clamp(seconds, 1, MOST_WAIT_SECONDS));
        synchronized (DeltaDownload.class) {
            long until = System.nanoTime() + wait;
            if (until - openAgainAt > 0) {
                openAgainAt = until;
            }
        }
    }

    void awaitOpen(LongConsumer onBytes) throws IOException {
        try {
            while (System.nanoTime() - openAgainAt < 0 && !isPaused(onBytes)) {
                Thread.sleep(LOOK_MILLIS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    Result fetch(String url, long size, String sha512, UpdateFrom from, Path into, Path whole, LongConsumer onBytes)
            throws IOException {
        if (this.off.get() || size < JarDelta.SMALLEST_JAR || sha512.isBlank() || !Files.isRegularFile(from.jar())) {
            return Result.WHOLE;
        }

        String path = URI.create(url).getPath();
        String newFile = path.substring(path.lastIndexOf('/') + 1);
        List<byte[][]> swaps = JarDelta.findSwaps(from.version(), from.newVersion(),
                from.jar().getFileName().toString(), newFile);
        try {
            AtomicFiles.deleteIfExists(into);
        } catch (IOException e) {
            return Result.WHOLE;
        }
        AtomicBoolean counted = new AtomicBoolean();
        try (FileChannel old = FileChannel.open(from.jar(), StandardOpenOption.READ);
                FileChannel part = FileChannel.open(into, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
                        StandardOpenOption.WRITE)) {
            return this.fetch(url, size, sha512, old, swaps, part, into, new Answers(url, size, part, onBytes, counted,
                    whole));
        } catch (Downloads.DownloadStop e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            this.countFault();
            LOGGER.info("[Hotwire] {}: {}; it comes whole", newFile, e.getMessage());
            return counted.get() ? Result.COUNTED : Result.WHOLE;
        }
    }

    private @Nullable Plan plan(FileChannel old, List<byte[][]> swaps, FileChannel part, Answers answers, long size)
            throws IOException {
        List<JarDelta.Entry> oldEntries = JarDelta.readEntries(old);
        if (oldEntries == null) {
            return null;
        }
        long tailFrom = size - JarDelta.findTailSize(oldEntries, size);

        byte[] bytes = answers.read(tailFrom, size);
        long listedAt = JarDelta.findListedAt(bytes).orElse(0);
        List<JarDelta.Entry> entries = listedAt < tailFrom ? null : JarDelta.parseEntries(bytes, size);
        if (entries == null) {
            return null;
        }
        List<JarDelta.Hole> holes = JarDelta.findHoles(oldEntries, entries, listedAt, size, tailFrom, old, swaps);
        if (holes.isEmpty()) {
            return null;
        }

        List<JarDelta.Hole> filled = new ArrayList<>(JarDelta.copy(old, part,
                holes.stream().filter(hole -> hole.from() < tailFrom).toList()));
        long copied = filled.stream().mapToLong(hole -> hole.to() - hole.from()).sum();
        holes.stream().filter(hole -> hole.from() >= tailFrom).forEach(filled::add);
        if (copied < JarDelta.SMALLEST_RUN) {
            this.countFault();
            return null;
        }
        List<long[]> ranges = new ArrayList<>();
        for (long[] range : JarDelta.findRanges(filled, size)) {
            long to = Math.min(range[1], tailFrom);
            if (range[0] < to) {
                ranges.add(new long[] {range[0], to});
            }
        }
        return new Plan(copied, ranges, tailFrom, ByteBuffer.wrap(bytes));
    }

    private record Plan(long copied, List<long[]> ranges, long tailFrom, ByteBuffer tail) {
    }

    private void countFault() {
        if (this.faultsInARow.incrementAndGet() >= 3) {
            this.off.set(true);
        }
    }

    private Result fetch(String url, long size, String sha512, FileChannel old, List<byte[][]> swaps,
            FileChannel part, Path into, Answers answers) throws IOException {
        Plan plan = this.plan(old, swaps, part, answers, size);
        if (plan == null) {
            return Result.WHOLE;
        }
        long tailFrom = plan.tailFrom();
        ByteBuffer tail = plan.tail();
        long copied = plan.copied();
        List<long[]> ranges = plan.ranges();
        answers.add(copied);

        long countedTo = Math.min(COUNTED_READ, tailFrom);
        while (!ranges.isEmpty() && ranges.getFirst()[0] - countedTo < READ_THROUGH) {
            countedTo = Math.max(countedTo, ranges.removeFirst()[1]);
        }
        for (long[] range : ranges) {
            long from = Math.max(range[0], countedTo);
            if (from < range[1]) {
                answers.get(from, range[1], false);
            }
        }

        JarDelta.write(part, tail, tailFrom);
        answers.get(0, countedTo, true);
        if (part.size() > size) {
            part.truncate(size);
        }
        part.force(true);
        if (!ModrinthClient.hashOf(into).equalsIgnoreCase(sha512)) {
            this.countFault();
            LOGGER.info("[Hotwire] {} did not come out whole from its old jar; it comes whole", url);
            return Result.COUNTED;
        }
        this.faultsInARow.set(0);
        answers.tellGot(copied);
        LOGGER.info("[Hotwire] {} KB of {} KB came from the old jar, the rest in {} requests", copied / 1024,
                size / 1024, answers.requests);
        return Result.DONE;
    }

    private static final class WrongAnswer extends IOException {
        private static final long serialVersionUID = 1L;

        WrongAnswer(String why) {
            super(why);
        }
    }

    private final class Answers {
        private final String url;
        private final long size;
        private final FileChannel part;
        private final LongConsumer onBytes;
        private final AtomicLong here = new AtomicLong();

        private final AtomicBoolean counted;
        private @Nullable String etag;
        private int requests;

        private int resumes = 1;

        private final Path whole;

        Answers(String url, long size, FileChannel part, LongConsumer onBytes, AtomicBoolean counted, Path whole) {
            this.whole = whole;
            this.url = url;
            this.size = size;
            this.part = part;
            this.onBytes = onBytes;
            this.counted = counted;
        }

        void add(long bytes) {
            this.onBytes.accept(Math.min(this.size, this.here.addAndGet(bytes)));
        }

        void tellGot(long copied) {
            if (this.onBytes instanceof Downloads.Feed feed) {
                feed.tellGot(this.here.get() - copied);
            }
        }

        void get(long from, long to, boolean counted) throws IOException {
            this.get(from, to, counted, null);
        }

        byte[] read(long from, long to) throws IOException {
            ByteBuffer memory = ByteBuffer.allocate((int) (to - from));
            this.get(from, to, false, memory);
            return memory.array();
        }

        private void get(long from, long to, boolean counted, @Nullable ByteBuffer memory) throws IOException {
            AtomicLong reached = new AtomicLong(from);
            while (true) {
                do {
                    if (this.onBytes instanceof Downloads.Feed feed) {
                        feed.awaitGo();
                    }
                    DeltaDownload.this.awaitOpen(this.onBytes);
                } while (isPaused(this.onBytes));
                try {
                    JarDownload.CONNECTIONS.acquire();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                }

                boolean plain = counted && !this.counted.get();
                try {
                    if (this.request(plain ? from : reached.get(), to, plain, memory, from, reached)) {
                        return;
                    }
                } catch (WrongAnswer e) {
                    throw e;
                } catch (IOException e) {
                    if (Thread.currentThread().isInterrupted() || this.resumes-- <= 0) {
                        throw e;
                    }
                    LOGGER.info("[Hotwire] {}: {}; going on from byte {}", this.url, e.getMessage(), reached.get());
                } finally {
                    JarDownload.CONNECTIONS.release();
                }
            }
        }

        private boolean request(long from, long to, boolean counted, @Nullable ByteBuffer memory, long memoryFrom,
                AtomicLong reached) throws IOException {
            this.requests++;
            HttpRequest.Builder asking = HttpRequest.newBuilder(URI.create(this.url))
                    .header("User-Agent", DeltaDownload.this.agent).header("Accept-Encoding", "identity");
            if (!counted) {
                asking.header("Range", "bytes=" + from + "-" + (to - 1));
            }

            HttpRequest request = asking.GET().build();
            AtomicLong heard = new AtomicLong(System.nanoTime());
            AtomicBoolean abandoned = new AtomicBoolean();
            CompletableFuture<HttpResponse<Long>> pending = DeltaDownload.this.http.get().sendAsync(request, info -> {
                String wrong = this.findWrong(info, from, to, counted);
                return wrong == null ? new AtPlace(this.part, memory, memoryFrom, from, to, counted, heard, abandoned,
                        this::add, reached) : new AnswerDrop(new WrongAnswer(wrong));
            });
            try {
                while (true) {
                    try {
                        pending.get(LOOK_MILLIS, TimeUnit.MILLISECONDS);
                        if (reached.get() != to) {
                            throw new IOException("the CDN sent " + (reached.get() - from) + " of " + (to - from)
                                    + " bytes");
                        }
                        return true;
                    } catch (TimeoutException e) {
                        if (isPaused(this.onBytes)) {
                            abandoned.set(true);
                            pending.cancel(true);
                            return false;
                        }
                        if (System.nanoTime() - heard.get() > STALL.toNanos()) {
                            abandoned.set(true);
                            pending.cancel(true);
                            throw new IOException("nothing arrived for " + STALL.toSeconds() + " s");
                        }
                    }
                }
            } catch (ExecutionException e) {
                throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
            } catch (InterruptedException e) {
                abandoned.set(true);
                pending.cancel(true);
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }

        private @Nullable String findWrong(HttpResponse.ResponseInfo info, long from, long to, boolean counted) {
            int status = info.statusCode();

            long length = info.headers().firstValueAsLong("Content-Length").orElse(this.size);
            if (counted && status == 200 && length == this.size && !this.counted.getAndSet(true)) {
                JarDownload.markCounted(this.whole);
            }
            if (status == 429 || status == 503) {
                DeltaDownload.this.close(info.headers());
                DeltaDownload.this.off.set(true);
                return "the CDN answered " + status + ", slow down";
            }
            String wrong = counted ? this.findWrongWhole(info) : this.findWrongRange(info, from, to);
            if (wrong != null) {
                return wrong;
            }
            String encoding = info.headers().firstValue("Content-Encoding").orElse("identity");
            if (!encoding.equalsIgnoreCase("identity")) {
                DeltaDownload.this.off.set(true);
                return "the CDN sent the file as " + encoding;
            }
            long asked = counted ? this.size : to - from;
            long sent = info.headers().firstValueAsLong("Content-Length").orElse(asked);
            if (sent != asked) {
                DeltaDownload.this.off.set(true);
                return "the CDN sent " + sent + " bytes for " + asked;
            }
            String tag = info.headers().firstValue("ETag").orElse(null);
            if (tag != null) {
                if (this.etag == null) {
                    this.etag = tag;
                } else if (!this.etag.equals(tag)) {
                    return "the file changed on the CDN (" + this.etag + ", now " + tag + ")";
                }
            }
            return null;
        }

        private @Nullable String findWrongRange(HttpResponse.ResponseInfo info, long from, long to) {
            int status = info.statusCode();
            if (status != 206) {
                if (status == 200 || status == 416 || status == 501) {
                    DeltaDownload.this.off.set(true);
                }
                return "the CDN answered " + status + " to a range";
            }
            String said = info.headers().firstValue("Content-Range").orElse("");
            Matcher range = CONTENT_RANGE.matcher(said);
            if (!range.matches() || Long.parseLong(range.group(1)) != from || Long.parseLong(range.group(2)) != to - 1
                    || Long.parseLong(range.group(3)) != this.size) {
                DeltaDownload.this.off.set(true);
                return "the CDN sent \"" + said + "\" for bytes " + from + "-" + (to - 1) + " of " + this.size;
            }
            return null;
        }

        private @Nullable String findWrongWhole(HttpResponse.ResponseInfo info) {
            if (info.statusCode() != 200) {
                return "the CDN answered " + info.statusCode() + " to the download";
            }
            if (info.headers().firstValue("Content-Range").isPresent()) {
                DeltaDownload.this.off.set(true);
                return "the CDN sent part of the file to a plain download";
            }
            return null;
        }
    }

    private static boolean isPaused(LongConsumer onBytes) {
        return onBytes instanceof Downloads.Feed feed && feed.isPaused();
    }

    private static final class AtPlace implements HttpResponse.BodySubscriber<Long> {
        private final FileChannel part;

        private final @Nullable ByteBuffer memory;
        private final long to;
        private final boolean cut;
        private final AtomicLong heard;
        private final AtomicBoolean abandoned;
        private final LongConsumer counted;
        private final CompletableFuture<Long> done = new CompletableFuture<>();
        private final long from;
        private final long memoryFrom;

        private final AtomicLong reached;
        private long position;
        private Flow.@Nullable Subscription subscription;

        AtPlace(FileChannel part, @Nullable ByteBuffer memory, long memoryFrom, long from, long to, boolean cut,
                AtomicLong heard, AtomicBoolean abandoned, LongConsumer counted, AtomicLong reached) {
            this.part = part;
            this.memory = memory;
            this.memoryFrom = memoryFrom;
            this.reached = reached;
            this.from = from;
            this.position = from;
            this.to = to;
            this.cut = cut;
            this.heard = heard;
            this.abandoned = abandoned;
            this.counted = counted;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            Flow.Subscription asking = Objects.requireNonNull(this.subscription);
            if (this.done.isDone()) {
                return;
            }
            try {
                if (this.abandoned.get()) {
                    throw new IOException("given up");
                }
                for (ByteBuffer buffer : buffers) {
                    if (this.position + buffer.remaining() > this.to) {
                        if (!this.cut) {
                            throw new WrongAnswer("the CDN sent more than the range asked");
                        }
                        buffer.limit(buffer.position() + (int) (this.to - this.position));
                    }
                    int length = buffer.remaining();
                    if (this.memory != null) {
                        this.memory.put((int) (this.position - this.memoryFrom), buffer, buffer.position(), length);
                        this.position += length;
                    } else {
                        while (buffer.hasRemaining()) {
                            this.position += this.part.write(buffer, this.position);
                        }
                    }
                    this.reached.set(this.position);
                    this.counted.accept(length);
                    if (this.cut && this.position == this.to) {
                        asking.cancel();
                        this.done.complete(this.position - this.from);
                        return;
                    }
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
            this.done.complete(this.position - this.from);
        }

        @Override
        public CompletionStage<Long> getBody() {
            return this.done;
        }
    }

    static final class AnswerDrop implements HttpResponse.BodySubscriber<Long> {
        private final CompletableFuture<Long> done = new CompletableFuture<>();
        private final IOException why;

        AnswerDrop(IOException why) {
            this.why = why;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            subscription.cancel();
            this.done.completeExceptionally(this.why);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
        }

        @Override
        public void onError(Throwable thrown) {
            this.done.completeExceptionally(this.why);
        }

        @Override
        public void onComplete() {
            this.done.completeExceptionally(this.why);
        }

        @Override
        public CompletionStage<Long> getBody() {
            return this.done;
        }
    }
}
