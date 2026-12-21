package org.example.model;

/** Outcome of checking one link. {@code errorType} is null when the server answered. */
public record LinkResult(String url, String sourcePage, boolean internal, int status,
                         long durationMs, String errorType, String errorMessage, Platform platform) {

    public LinkResult(String url, String sourcePage, boolean internal, int status,
                      long durationMs, String errorType, String errorMessage) {
        this(url, sourcePage, internal, status, durationMs, errorType, errorMessage, null);
    }

    public boolean broken() {
        return errorType != null || status >= 400;
    }

    public LinkResult withPlatform(Platform p) {
        return new LinkResult(url, sourcePage, internal, status, durationMs, errorType, errorMessage, p);
    }
}
