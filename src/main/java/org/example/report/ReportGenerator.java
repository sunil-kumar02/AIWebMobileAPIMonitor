package org.example.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.example.model.ApiCall;
import org.example.model.Finding;
import org.example.model.Platform;
import org.example.model.SectionStats;
import org.example.model.ScanResult;
import org.example.model.Severity;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Writes report.md (human) and report.json (machine) to the output directory. */
public final class ReportGenerator {
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private ReportGenerator() {
    }

    public static Path[] write(Path dir, ScanResult r, String summary, boolean aiUsed) throws IOException {
        Files.createDirectories(dir);
        Path md = dir.resolve("report.md");
        Path json = dir.resolve("report.json");
        Files.writeString(md, markdown(r, summary, aiUsed));

        ObjectNode node = MAPPER.valueToTree(r);
        var fNodes = node.withArray("findings");
        for (int i = 0; i < r.findings().size() && i < fNodes.size(); i++) {
            var arr = ((ObjectNode) fNodes.get(i)).putArray("reproduce");
            Repro.commands(r.findings().get(i)).forEach(arr::add);
        }
        node.put("summary", summary);
        node.put("aiUsed", aiUsed);
        ObjectNode guide = node.putObject("severityGuide");
        for (Severity sv : Severity.values()) guide.put(sv.name(), sv.action() + ". " + sv.meaning());
        String text = MAPPER.writeValueAsString(node);
        Files.writeString(json, text);
        // Dashboard data as a script so index.html also works when opened straight from disk (file://).
        Files.writeString(dir.resolve("report-data.js"), "window.REPORT = " + text + ";\n");
        try (InputStream in = ReportGenerator.class.getResourceAsStream("/dashboard/index.html")) {
            if (in == null) throw new IOException("dashboard/index.html missing from the build");
            Files.write(dir.resolve("index.html"), in.readAllBytes());
        }
        Path html = dir.resolve("report.html");
        Files.writeString(html, HtmlReport.render(r, summary, aiUsed));
        return new Path[]{md, json, html};
    }

    static String markdown(ScanResult r, String summary, boolean aiUsed) {
        StringBuilder sb = new StringBuilder();
        long broken = r.links().stream().filter(l -> l.broken()).count();
        sb.append("# Website Health Report\n\n");
        sb.append("- **Target:** ").append(r.target()).append('\n');
        sb.append("- **Scanned at:** ").append(r.startedAt()).append(" (").append(r.durationMs()).append(" ms)\n");
        sb.append("- **Pages:** ").append(r.pagesScanned()).append(" | **Links:** ").append(r.links().size())
                .append(" (").append(broken).append(" broken) | **API calls:** ").append(r.apiCalls().size()).append("\n\n");

        sb.append("## Summary").append(aiUsed ? " (AI-generated)" : "").append("\n\n").append(summary).append("\n\n");

        if (!r.notes().isEmpty()) {
            sb.append("## Notes\n\n");
            r.notes().forEach(n -> sb.append("- ").append(n).append('\n'));
            sb.append('\n');
        }

        sb.append("## Coverage\n\n| Section | Pages / builds | Links | Broken | API calls | Findings |\n|---|---|---|---|---|---|\n");
        for (SectionStats st : r.sections()) {
            sb.append("| ").append(st.platform().label()).append(" | ").append(st.pages()).append(" | ").append(st.links())
                    .append(" | ").append(st.brokenLinks()).append(" | ").append(st.apiCalls()).append(" | ")
                    .append(st.findings()).append(" |\n");
        }
        sb.append('\n');

        if (!r.appBuilds().isEmpty()) {
            sb.append("## App builds\n\n");
            r.appBuilds().forEach(b -> sb.append("- ").append(b).append('\n'));
            sb.append('\n');
        }

        sb.append("## How severity is decided\n\n");
        for (Severity sv : Severity.values()) {
            sb.append("- ").append(icon(sv)).append(" **").append(sv).append("** (").append(sv.action()).append("): ")
                    .append(sv.meaning()).append('\n');
        }
        sb.append("\nA failing web link that matches a deep link registered by the Android build is labelled APP_ONLY and rated LOW, ")
                .append("because the product may open only in the app.\n\n");

        sb.append("## Findings\n\n");
        if (r.findings().isEmpty()) sb.append("No issues found.\n\n");
        for (Platform p : Platform.values()) {
            List<Finding> forPlatform = r.findings().stream().filter(f -> f.platform() == p).toList();
            if (forPlatform.isEmpty()) continue;
            sb.append("### ").append(p.label()).append("\n\n");
            for (Severity s : Severity.values()) {
                List<Finding> list = forPlatform.stream().filter(f -> f.severity() == s).toList();
                if (list.isEmpty()) continue;
                sb.append("#### ").append(icon(s)).append(' ').append(s).append(" (").append(list.size()).append(")\n\n");
                int i = 1;
                for (Finding f : list) {
                    sb.append(i++).append(". **").append(esc(f.title())).append("** [").append(f.category()).append("]\n");
                    sb.append("   - ").append(p == Platform.APP && f.category().equals("APP") && f.url().equals(f.sourcePage()) ? "Build" : "URL")
                            .append(": `").append(f.url()).append("`\n");
                    if (f.sourcePage() != null && !f.sourcePage().equals(f.url())) {
                        sb.append("   - Found in: ").append(f.sourcePage()).append('\n');
                    }
                    sb.append("   - Evidence: ").append(esc(f.evidence())).append('\n');
                    if (f.locations() != null && !f.locations().isEmpty()) {
                        sb.append("   - Where it comes from:\n");
                        for (String loc : f.locations()) {
                            sb.append("     - ").append(esc(loc).replaceAll("\\s{2,}", " | ")).append('\n');
                        }
                    }
                    if (f.screenshot() != null) {
                        sb.append("   - Screenshot: [").append(f.screenshot()).append("](").append(f.screenshot()).append(")\n");
                    }
                    if (f.deviceScreenshot() != null) {
                        sb.append("   - Opened on device: [").append(f.deviceScreenshot()).append("](").append(f.deviceScreenshot()).append(")\n");
                    }
                    List<String> repro = Repro.commands(f);
                    if (!repro.isEmpty()) {
                        sb.append("   - Check it yourself:\n");
                        repro.forEach(c -> sb.append("     - `").append(c).append("`\n"));
                    }
                    sb.append("   - Root cause: ").append(esc(f.rootCause())).append('\n');
                    sb.append("   - Fix: ").append(esc(f.recommendation())).append("\n\n");
                }
            }
        }

        if (!r.apiCalls().isEmpty()) {
            sb.append("## Captured API calls\n\n| Platform | Method | URL | Status | Time (ms) | Content-Type |\n|---|---|---|---|---|---|\n");
            for (ApiCall c : r.apiCalls()) {
                sb.append("| ").append(c.platform() == null ? "-" : c.platform().label()).append(" | ").append(c.method()).append(" | `").append(c.url()).append("` | ")
                        .append(c.failure() != null ? "FAILED" : c.status() > 0 ? String.valueOf(c.status()) : "HTTPS (status not visible)").append(" | ")
                        .append(c.durationMs() < 0 ? "-" : String.valueOf(c.durationMs())).append(" | ")
                        .append(c.contentType() == null ? "-" : esc(c.contentType())).append(" |\n");
            }
        }
        return sb.toString();
    }

    private static String icon(Severity s) {
        return switch (s) {
            case CRITICAL -> "\uD83D\uDFE5";
            case HIGH -> "\uD83D\uDD34";
            case MEDIUM -> "\uD83D\uDFE0";
            case LOW -> "\uD83D\uDD35";
        };
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\r", " ").replace("\n", " ");
    }
}
