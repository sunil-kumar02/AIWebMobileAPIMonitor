package org.example.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * A network request captured from the browser. The body is used for validation only and is never written to reports.
 * {@code failure} is set when no response arrived. {@code initiator} says which script or HTML started the request.
 */
public record ApiCall(String method, String url, String pageUrl, String resourceType, int status,
                      long durationMs, String contentType, @JsonIgnore String body, String failure, Platform platform,
                      String initiator) {

    public ApiCall(String method, String url, String pageUrl, String resourceType, int status,
                   long durationMs, String contentType, String body, String failure) {
        this(method, url, pageUrl, resourceType, status, durationMs, contentType, body, failure, null, null);
    }

    public ApiCall withPlatform(Platform p) {
        return new ApiCall(method, url, pageUrl, resourceType, status, durationMs, contentType, body, failure, p, initiator);
    }

    public ApiCall withInitiator(String i) {
        return new ApiCall(method, url, pageUrl, resourceType, status, durationMs, contentType, body, failure, platform, i);
    }
}
