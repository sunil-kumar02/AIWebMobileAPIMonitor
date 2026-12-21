package org.example.analysis;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.model.ApiCall;
import org.example.model.Finding;
import org.example.model.Severity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Validates captured API calls: status, response time, JSON validity and optional schema rules.
 *
 * <p>Rules file format (JSON array):
 * <pre>[{"urlContains":"/api/users","method":"GET","expectedStatus":200,"maxResponseMs":800,
 *        "required":{"id":"number","name":"string"}}]</pre>
 * Types: string, number, boolean, object, array. For array responses the first element is checked.
 */
public final class ApiValidator {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Rule(String urlContains, String method, Integer expectedStatus, Long maxResponseMs,
                       Map<String, String> required) {
    }

    private final long slowMs;
    private final List<Rule> rules;

    public ApiValidator(long slowMs, List<Rule> rules) {
        this.slowMs = slowMs;
        this.rules = rules;
    }

    public static List<Rule> loadRules(Path file) throws IOException {
        if (file == null) return List.of();
        return List.of(MAPPER.readValue(Files.readAllBytes(file), Rule[].class));
    }

    public List<Finding> validate(ApiCall c, List<String> consoleErrors) {
        List<Finding> out = new ArrayList<>();
        String label = c.method() + " " + c.url();

        if (c.failure() != null) {
            var a = RootCauseAnalyzer.forApi(c, consoleErrors);
            out.add(finding(Severity.HIGH, "Request failed: " + c.failure(), c, "Browser reported: " + c.failure(), a));
            return out;
        }
        if (c.status() >= 400) {
            var a = RootCauseAnalyzer.forApi(c, consoleErrors);
            Severity sev = c.status() >= 500 ? Severity.HIGH : Severity.MEDIUM;
            out.add(finding(sev, "API returned HTTP " + c.status(), c, label + " -> " + c.status() + " in " + c.durationMs() + " ms", a));
        }

        Rule rule = matchingRule(c);
        long limit = rule != null && rule.maxResponseMs() != null ? rule.maxResponseMs() : slowMs;
        if (c.durationMs() > limit) {
            out.add(finding(Severity.MEDIUM, "Slow API response", c,
                    "Took " + c.durationMs() + " ms, limit " + limit + " ms",
                    new RootCauseAnalyzer.Analysis(
                            "The backend or a dependency (database, third-party call) is slow, or the payload is large.",
                            "Profile the endpoint, add caching or indexes, and paginate large responses.")));
        }
        if (rule != null && rule.expectedStatus() != null && c.status() != rule.expectedStatus() && c.status() < 400) {
            out.add(finding(Severity.MEDIUM, "Unexpected status code", c,
                    "Expected " + rule.expectedStatus() + " but got " + c.status(),
                    new RootCauseAnalyzer.Analysis("The endpoint contract changed or the rule is outdated.",
                            "Confirm the intended status with the API owner and align code or rule.")));
        }

        if (c.status() < 400 && c.body() != null && isJson(c)) {
            out.addAll(validateJson(c, rule));
        }
        return out;
    }

    private List<Finding> validateJson(ApiCall c, Rule rule) {
        List<Finding> out = new ArrayList<>();
        if (c.body().isBlank()) {
            if (c.status() != 204) {
                out.add(finding(Severity.MEDIUM, "Empty body with JSON content type", c,
                        "Status " + c.status() + " with empty body",
                        new RootCauseAnalyzer.Analysis("The handler returned nothing, so clients fail when parsing.",
                                "Return valid JSON, or use 204 No Content.")));
            }
            return out;
        }
        JsonNode json;
        try {
            json = MAPPER.readTree(c.body());
        } catch (IOException e) {
            out.add(finding(Severity.HIGH, "Malformed JSON response", c,
                    "Parse error: " + firstLine(e.getMessage()),
                    new RootCauseAnalyzer.Analysis("The server sent invalid JSON. Often an HTML error page or a truncated or double-encoded body.",
                            "Inspect the raw response and fix serialization or the proxy that rewrites the body.")));
            return out;
        }
        if (json.isObject() && (hasValue(json, "error") || hasValue(json, "errors"))) {
            out.add(finding(Severity.MEDIUM, "Error payload with success status", c,
                    "HTTP " + c.status() + " but body has an error field: " + truncate(c.body(), 200),
                    new RootCauseAnalyzer.Analysis("The API reports failures in the body while returning 2xx, which hides errors from clients and monitors.",
                            "Return a matching 4xx/5xx status for error responses.")));
        }
        if (rule != null && rule.required() != null) {
            JsonNode target = json.isArray() ? (json.isEmpty() ? null : json.get(0)) : json;
            if (target == null) {
                out.add(finding(Severity.LOW, "Schema not checked: empty array", c, "No element to validate", 
                        new RootCauseAnalyzer.Analysis("The endpoint returned no data.", "Verify test data exists.")));
            } else {
                for (Map.Entry<String, String> e : rule.required().entrySet()) {
                    JsonNode f = target.get(e.getKey());
                    if (f == null || f.isNull()) {
                        out.add(schemaFinding(c, "Missing field '" + e.getKey() + "'"));
                    } else if (!typeMatches(f, e.getValue())) {
                        out.add(schemaFinding(c, "Field '" + e.getKey() + "' is " + typeOf(f) + ", expected " + e.getValue()));
                    }
                }
            }
        }
        return out;
    }

    private Finding schemaFinding(ApiCall c, String evidence) {
        return finding(Severity.HIGH, "Schema violation", c, evidence,
                new RootCauseAnalyzer.Analysis("The response no longer matches the contract. A backend change, version mismatch or data issue is likely.",
                        "Compare with the API spec, check recent backend deployments, and update the client or server."));
    }

    private Rule matchingRule(ApiCall c) {
        for (Rule r : rules) {
            if (r.urlContains() != null && !c.url().contains(r.urlContains())) continue;
            if (r.method() != null && !r.method().equalsIgnoreCase(c.method())) continue;
            return r;
        }
        return null;
    }

    private static boolean isJson(ApiCall c) {
        String ct = c.contentType() == null ? "" : c.contentType().toLowerCase();
        return ct.contains("json");
    }

    private static boolean hasValue(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || v.isNull()) return false;
        if (v.isContainerNode()) return !v.isEmpty();
        if (v.isBoolean()) return v.asBoolean();
        return !v.asText().isEmpty();
    }

    static boolean typeMatches(JsonNode n, String type) {
        return switch (type.toLowerCase()) {
            case "string" -> n.isTextual();
            case "number" -> n.isNumber();
            case "boolean" -> n.isBoolean();
            case "object" -> n.isObject();
            case "array" -> n.isArray();
            default -> true;
        };
    }

    private static String typeOf(JsonNode n) {
        return n.getNodeType().toString().toLowerCase();
    }

    private static Finding finding(Severity s, String title, ApiCall c, String evidence, RootCauseAnalyzer.Analysis a) {
        return new Finding(s, "API", title, c.url(), c.pageUrl(), evidence, a.cause(), a.fix());
    }

    private static String firstLine(String s) {
        return s == null ? "" : s.lines().findFirst().orElse("");
    }

    static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
