package org.example.scan;

import org.example.model.PageSnapshot;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/** Fallback loader without a browser: fetches static HTML only, so no network capture. */
public final class HttpPageLoader implements PageLoader {
    private final HttpClient client;
    private final Duration timeout;
    private final String userAgent;

    public HttpPageLoader(HttpClient client, int timeoutMs, Device device) {
        this.userAgent = device.userAgent;
        this.client = client;
        this.timeout = Duration.ofMillis(timeoutMs);
    }

    @Override
    public PageSnapshot load(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                    .header("User-Agent", userAgent).GET().build();
            HttpResponse<String> r = client.send(req, HttpResponse.BodyHandlers.ofString());
            return new PageSnapshot(r.uri().toString(), r.statusCode(), r.body(), List.of(), List.of(), null);
        } catch (Exception e) {
            return new PageSnapshot(url, -1, "", List.of(), List.of(),
                    LinkChecker.classify(e) + ": " + LinkChecker.rootMessage(e));
        }
    }

    @Override
    public void close() {
    }
}
