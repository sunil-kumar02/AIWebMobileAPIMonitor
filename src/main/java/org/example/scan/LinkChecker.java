package org.example.scan;

import org.example.model.LinkResult;

import javax.net.ssl.SSLException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Set;

/** Checks a URL with HEAD, falling back to GET when the server rejects HEAD. */
public final class LinkChecker {
    static final String USER_AGENT = "Mozilla/5.0 (compatible; WebHealthAgent/1.0)";
    private static final Set<Integer> RETRY_WITH_GET = Set.of(400, 403, 404, 405, 501);

    private final HttpClient client;
    private final Duration timeout;

    public LinkChecker(int timeoutMs) {
        this.timeout = Duration.ofMillis(timeoutMs);
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(timeout)
                .build();
    }

    public HttpClient client() {
        return client;
    }

    public LinkResult check(String url, String sourcePage, boolean internal) {
        long start = System.nanoTime();
        try {
            int status = send(url, "HEAD");
            if (RETRY_WITH_GET.contains(status)) status = send(url, "GET");
            return new LinkResult(url, sourcePage, internal, status, ms(start), null, null);
        } catch (Exception e) {
            return new LinkResult(url, sourcePage, internal, -1, ms(start), classify(e), rootMessage(e));
        }
    }

    private int send(String url, String method) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("User-Agent", USER_AGENT)
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        return client.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    static String classify(Throwable t) {
        // DNS must win over ConnectException, which the JDK uses to wrap resolution failures.
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof UnknownHostException || c instanceof java.nio.channels.UnresolvedAddressException) return "DNS_FAILURE";
        }
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof HttpTimeoutException) return "TIMEOUT";
            if (c instanceof SSLException) return "TLS_ERROR";
            if (c instanceof ConnectException) return "CONNECTION_REFUSED";
            String m = c.getMessage();
            if (m != null && m.toLowerCase().contains("too many redirects")) return "REDIRECT_LOOP";
        }
        return "NETWORK_ERROR";
    }

    static String rootMessage(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) c = c.getCause();
        return c.getClass().getSimpleName() + (c.getMessage() == null ? "" : ": " + c.getMessage());
    }
}
