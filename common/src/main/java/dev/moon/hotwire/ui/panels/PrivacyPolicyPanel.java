package dev.moon.hotwire.ui.panels;

import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Markdown;
import dev.moon.hotwire.ui.widgets.Scroll;
import dev.moon.hotwire.ui.widgets.Sheet;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

public final class PrivacyPolicyPanel extends Sheet {
    private static final String FILE = "/assets/hotwire/privacy.md";
    private static final int TALL = 220;
    private static final String NEWEST =
            "https://raw.githubusercontent.com/dearIrene/hotwire-public/main/PRIVACY.md";
    private static final Duration WAIT = Duration.ofSeconds(5);

    private static final int MOST_BYTES = 64 * 1024;
    private static final int FINE = 200;

    private final Consumer<Runnable> later;

    private volatile @Nullable String newest;
    private volatile boolean asked;

    private final Markdown words = new Markdown();
    private final Scroll scroll = Kit.scroll(this.words);

    @SuppressWarnings("this-escape")

    public PrivacyPolicyPanel(Runnable onBack, Consumer<String> openLink, Consumer<Runnable> later) {
        super(480, onBack);
        this.later = later;
        this.title.set(Lang.get("hotwire.problems.policy"));
        this.words.within(this.scroll).onLink(openLink);
        this.scroll.capAt(TALL);
        this.body.with(this.scroll);
        this.buttons.with(Kit.space(), this.setLead(Kit.lead(Lang.get("hotwire.problems.policy.back"), () -> {
            this.dismiss();
            onBack.run();
        })));
    }

    public void present() {
        String had = this.newest;
        this.words.set(had != null ? had : read());
        this.show();
        if (!this.asked) {
            this.asked = true;
            Thread fetch = new Thread(() -> {
                String text = fetch(NEWEST);
                if (text != null) {
                    this.newest = text;
                    this.later.accept(() -> this.words.set(text));
                }
            }, "hotwire-policy");
            fetch.setDaemon(true);
            fetch.start();
        }
    }

    static @Nullable String fetch(String address) {
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(WAIT)
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            HttpResponse<InputStream> response = http.send(HttpRequest.newBuilder(URI.create(address)).timeout(WAIT)
                    .build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                byte[] bytes = in.readNBytes(MOST_BYTES + 1);
                String text = new String(bytes, StandardCharsets.UTF_8);
                return response.statusCode() == FINE && bytes.length <= MOST_BYTES && text.startsWith("# ") ? text
                        : null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static String read() {
        try (InputStream in = PrivacyPolicyPanel.class.getResourceAsStream(FILE)) {
            return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
