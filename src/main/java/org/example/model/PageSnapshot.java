package org.example.model;

import java.util.List;

/** @param screenshot path relative to the report folder, or null */
public record PageSnapshot(String url, int status, String html, List<ApiCall> apiCalls,
                           List<String> consoleErrors, String error, String screenshot) {

    public PageSnapshot(String url, int status, String html, List<ApiCall> apiCalls,
                        List<String> consoleErrors, String error) {
        this(url, status, html, apiCalls, consoleErrors, error, null);
    }
}
