package org.example.analysis;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.model.Finding;
import org.example.model.ScanResult;
import org.example.model.Severity;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Writes the executive summary. Uses an OpenAI-compatible chat API when OPENAI_API_KEY is set
 * (OPENAI_BASE_URL and OPENAI_MODEL are optional); otherwise builds a deterministic summary.
 * Only finding metadata is sent to the model, never response bodies.
 */
public final class AiSummarizer {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_FINDINGS_SENT = 40;

    private final HttpClient client;

    public AiSummarizer(HttpClient client) {
        this.client = client;
    }

    public boolean aiEnabled() {
        String k = System.getenv("OPENAI_API_KEY");
        return k != null && !k.isBlank();
    }

    public String summarize(ScanResult r, List<String> notes) {
        if (aiEnabled()) {
            try {
                return callModel(r);
            } catch (Exception e) {
                notes.add("AI summary failed (" + e.getClass().getSimpleName() + ": " + e.getMessage()
                        + "). Used the rule-based summary.");
            }
        }
        return ruleBased(r);
    }

    static String ruleBased(ScanResult r) {
        Map<Severity, Integer> counts = new EnumMap<>(Severity.class);
        for (Finding f : r.findings()) counts.merge(f.severity(), 1, Integer::sum);
        long brokenLinks = r.links().stream().filter(l -> l.broken()).count();
        StringBuilder sb = new StringBuilder();
        if (r.findings().isEmpty()) {
            return "No issues found. " + r.links().size() + " links and " + r.apiCalls().size()
                    + " API calls were checked across " + r.pagesScanned() + " page(s).";
        }
        sb.append("Scanned ").append(r.pagesScanned()).append(" page(s), ").append(r.links().size())
                .append(" links (").append(brokenLinks).append(" broken) and ").append(r.apiCalls().size())
                .append(" API calls. Found ").append(r.findings().size()).append(" issue(s): ");
        boolean first = true;
        for (Severity s : Severity.values()) {
            if (counts.containsKey(s)) {
                if (!first) sb.append(", ");
                sb.append(counts.get(s)).append(' ').append(s);
                first = false;
            }
        }
        sb.append(".\n\nFix first:\n");
        r.findings().stream().limit(3).forEach(f -> sb.append("- [").append(f.platform() == null ? "" : f.platform().label() + " / ").append(f.severity()).append("] ")
                .append(f.title()).append(" (").append(f.url()).append("): ").append(f.recommendation()).append('\n'));
        return sb.toString().trim();
    }

    private String callModel(ScanResult r) throws Exception {
        String base = System.getenv().getOrDefault("OPENAI_BASE_URL", "https://api.openai.com/v1");
        String model = System.getenv().getOrDefault("OPENAI_MODEL", "gpt-4o-mini");

        ArrayNode items = MAPPER.createArrayNode();
        r.findings().stream().limit(MAX_FINDINGS_SENT).forEach(f -> {
            ObjectNode o = items.addObject();
            o.put("platform", f.platform() == null ? "" : f.platform().name());
            o.put("severity", f.severity().name());
            o.put("category", f.category());
            o.put("title", f.title());
            o.put("url", f.url());
            o.put("evidence", f.evidence());
            o.put("rootCause", f.rootCause());
        });
        String prompt = "You are a site reliability engineer. Target: " + r.target() + ". Pages scanned: "
                + r.pagesScanned() + ", links: " + r.links().size() + ", API calls: " + r.apiCalls().size()
                + ".\nFindings JSON:\n" + MAPPER.writeValueAsString(items)
                + "\n\nWrite a concise Markdown executive summary: overall health in two sentences, "
                + "then a prioritized fix plan (max 5 bullets) that groups related failures by shared root cause. "
                + "Use only the facts given. Do not invent URLs or causes.";

        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", model);
        body.put("temperature", 0.2);
        ArrayNode msgs = body.putArray("messages");
        msgs.addObject().put("role", "user").put("content", prompt);

        HttpRequest req = HttpRequest.newBuilder(URI.create(base.replaceAll("/+$", "") + "/chat/completions"))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + System.getenv("OPENAI_API_KEY"))
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) throw new IllegalStateException("HTTP " + resp.statusCode());
        JsonNode text = MAPPER.readTree(resp.body()).at("/choices/0/message/content");
        if (text.isMissingNode() || text.asText().isBlank()) throw new IllegalStateException("empty model reply");
        return text.asText().trim();
    }
}
