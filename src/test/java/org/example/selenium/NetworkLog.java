package org.example.selenium;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.logging.LogEntry;
import org.openqa.selenium.logging.LogType;

import java.util.LinkedHashMap;
import java.util.Map;

/** Turns Chrome's "performance" log (DevTools Network events) into one record per request. */
final class NetworkLog {
    static final class Entry {
        String url;
        String method = "GET";
        String type = "";
        int status = -1;
        long timeMs = -1;
        String mime;
        String failure;
        String initiator;
        boolean failed;
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Map<String, Entry> byId = new LinkedHashMap<>();

    /** Reads new log lines. Returns how many events were new, so callers can wait until traffic settles. */
    int drain(WebDriver driver) {
        int n = 0;
        for (LogEntry le : driver.manage().logs().get(LogType.PERFORMANCE)) {
            try {
                JsonNode msg = MAPPER.readTree(le.getMessage()).path("message");
                String method = msg.path("method").asText();
                JsonNode p = msg.path("params");
                String id = p.path("requestId").asText(null);
                if (id == null) continue;
                switch (method) {
                    case "Network.requestWillBeSent" -> {
                        Entry e = byId.computeIfAbsent(id, k -> new Entry());
                        e.url = p.path("request").path("url").asText(e.url);
                        e.method = p.path("request").path("method").asText(e.method);
                        e.type = p.path("type").asText(e.type);
                        e.initiator = describeInitiator(p.path("initiator"));
                        n++;
                    }
                    case "Network.responseReceived" -> {
                        Entry e = byId.computeIfAbsent(id, k -> new Entry());
                        JsonNode r = p.path("response");
                        if (e.url == null) e.url = r.path("url").asText();
                        if (e.type.isEmpty()) e.type = p.path("type").asText("");
                        e.status = r.path("status").asInt(-1);
                        e.mime = r.path("mimeType").asText(null);
                        double end = r.path("timing").path("receiveHeadersEnd").asDouble(-1);
                        e.timeMs = end > 0 ? Math.round(end) : -1;
                        n++;
                    }
                    case "Network.loadingFailed" -> {
                        Entry e = byId.computeIfAbsent(id, k -> new Entry());
                        String err = p.path("errorText").asText("");
                        // ERR_ABORTED is also logged for responses the page chose not to read.
                        e.failed = true;
                        if (e.status < 0 && !err.contains("ERR_ABORTED")) e.failure = err;
                        n++;
                    }
                    default -> {
                    }
                }
            } catch (Exception ignored) {
                // A malformed log line is not worth failing a test for.
            }
        }
        return n;
    }

    /** Pages, XHR and fetch requests that have neither a response nor a failure yet. */
    long inFlight() {
        return byId.values().stream()
                .filter(e -> e.url != null && e.status < 0 && !e.failed)
                .filter(e -> e.type.equals("XHR") || e.type.equals("Fetch") || e.type.equals("Document"))
                .count();
    }

    Map<String, Entry> entries() {
        return byId;
    }

    private static String describeInitiator(JsonNode init) {
        JsonNode frames = init.path("stack").path("callFrames");
        if (frames.isArray() && frames.size() > 0) {
            JsonNode f = frames.get(0);
            String fn = f.path("functionName").asText("");
            return "script " + f.path("url").asText() + ":" + (f.path("lineNumber").asInt() + 1) + ":"
                    + (f.path("columnNumber").asInt() + 1) + (fn.isEmpty() ? "" : " in function " + fn);
        }
        if ("parser".equals(init.path("type").asText()) && init.has("url")) {
            return "HTML parser at " + init.path("url").asText();
        }
        return null;
    }
}
