package dev.moon.hotwire.telemetry;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.IntPredicate;
import org.jspecify.annotations.Nullable;

public final class ProblemSender {
    static final String ENDPOINT = "https://o4512571047084032.ingest.de.sentry.io/api/4512571060518992/envelope/";
    private static final String AUTH = "Sentry sentry_version=7, sentry_client=hotwire/1, "
            + "sentry_key=bda6566c3f22a934169b7c2b7d476d07";

    private static volatile @Nullable ProblemSender current;

    public static final int WORDING = 1;
    private static final int HELD = 5;
    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final int FINE = 200;

    private final BooleanSupplier on;
    private final IntPredicate asked;
    private final BiConsumer<Integer, Boolean> answer;
    private final String endpoint;
    private final boolean testGame;
    private final List<String> held = new ArrayList<>();
    private @Nullable ExecutorService sending;
    private volatile boolean stopped;
    private volatile boolean askedInTests;

    private volatile BooleanSupplier outdated = () -> false;

    public ProblemSender(BooleanSupplier on, IntPredicate asked, BiConsumer<Integer, Boolean> answer,
            boolean testGame) {
        this(on, asked, answer, testGame, ENDPOINT);
    }

    ProblemSender(BooleanSupplier on, IntPredicate asked, BiConsumer<Integer, Boolean> answer, boolean testGame,
            String endpoint) {
        this.on = on;
        this.asked = asked;
        this.answer = answer;
        current = this;
        this.testGame = testGame;
        this.endpoint = endpoint;
    }

    public static @Nullable ProblemSender get() {
        return current;
    }

    public boolean canSend() {
        return !this.endpoint.isEmpty() && !this.testGame;
    }

    public static boolean isOffered() {
        ProblemSender sender = current;
        return sender != null && (sender.canSend() || sender.askedInTests);
    }

    public void askInTests() {
        this.askedInTests = true;
    }

    public void setOutdated(BooleanSupplier known) {
        this.outdated = known;
    }

    public synchronized void accept(String event) {
        if (this.endpoint.isEmpty() || this.testGame || this.stopped || this.outdated.getAsBoolean()) {
            return;
        }
        if (this.on.getAsBoolean()) {
            this.send(event);
        } else if (!this.asked.test(WORDING) && this.held.size() < HELD) {
            this.held.add(event);
        }
    }

    public synchronized List<String> getHeld() {
        return this.asked.test(WORDING) ? List.of() : List.copyOf(this.held);
    }

    public synchronized void answer(boolean yes) {
        this.answer.accept(WORDING, yes);
        if (yes) {
            this.held.forEach(this::send);
        }
        this.held.clear();
    }

    private void send(String event) {
        if (this.sending == null) {
            this.sending = Executors.newSingleThreadExecutor(work -> {
                Thread thread = new Thread(work, "hotwire-problems");
                thread.setDaemon(true);
                return thread;
            });
        }
        this.sending.execute(() -> this.post(event));
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    private void post(String event) {
        if (this.stopped) {
            return;
        }
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(WAIT)
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            HttpResponse<Void> response = http.send(HttpRequest.newBuilder(URI.create(this.endpoint)).timeout(WAIT)
                    .header("Content-Type", "application/x-sentry-envelope").header("X-Sentry-Auth", AUTH)

                    .POST(HttpRequest.BodyPublishers.ofString("{}\n{\"type\":\"event\"}\n" + event + "\n")).build(),
                    HttpResponse.BodyHandlers.discarding());

            if (response.statusCode() != FINE) {
                this.stopped = true;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            this.stopped = true;
        }
    }
}
