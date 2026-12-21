package org.example.report;

import org.example.model.ApiCall;
import org.example.model.Finding;
import org.example.model.Platform;
import org.example.model.ScanResult;
import org.example.model.SectionStats;
import org.example.model.Severity;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Static, self-styled HTML report (no JavaScript). Every value from the scan is HTML-escaped.
 * Screenshots are referenced by relative path, so keep report.html next to the screenshots folder.
 */
final class HtmlReport {
    private static final Pattern SHOT_PATH = Pattern.compile("^screenshots/[a-z_]+/[\\w.-]+\\.png$");

    private HtmlReport() {
    }

    static String render(ScanResult r, String summary, boolean aiUsed) {
        StringBuilder h = new StringBuilder(64 * 1024);
        long broken = r.links().stream().filter(l -> l.broken()).count();
        h.append("<!DOCTYPE html>\n<html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>Website Health Report - ").append(e(r.target())).append("</title><style>")
                .append(CSS).append("</style></head><body>\n");

        // Title page
        h.append("<header class=\"cover\"><div class=\"wrap\"><p class=\"eyebrow\">Website &amp; App Health Report</p>")
                .append("<h1>").append(e(r.target())).append("</h1>")
                .append("<p class=\"meta\">Scanned ").append(e(r.startedAt())).append(" &middot; ")
                .append(String.format("%.1f", r.durationMs() / 1000.0)).append(" s</p>")
                .append("<div class=\"kpis\">");
        kpi(h, "Pages", String.valueOf(r.pagesScanned()), "");
        kpi(h, "Links checked", String.valueOf(r.links().size()), "");
        kpi(h, "Broken links", String.valueOf(broken), broken > 0 ? "bad" : "good");
        kpi(h, "API calls", String.valueOf(r.apiCalls().size()), "");
        kpi(h, "Findings", String.valueOf(r.findings().size()), r.findings().isEmpty() ? "good" : "bad");
        h.append("</div></div></header>\n<main class=\"wrap\">\n");

        // Severity strip
        h.append("<div class=\"sevstrip\">");
        for (Severity s : Severity.values()) {
            long n = r.findings().stream().filter(f -> f.severity() == s).count();
            h.append("<div class=\"sev ").append(s).append("\"><b>").append(n).append("</b><span>").append(s).append("</span></div>");
        }
        h.append("</div>\n");

        h.append("<section class=\"guide\"><h2>What do the severities mean?</h2><div class=\"guidegrid\">");
        for (Severity s : Severity.values()) {
            h.append("<div class=\"gitem ").append(s).append("\"><b>").append(s).append("</b><i>").append(e(s.action()))
                    .append("</i><p>").append(e(s.meaning())).append("</p></div>");
        }
        h.append("</div><p class=\"hint\">A failing web link that matches a deep link registered by the Android build is labelled "
                + "APP_ONLY and rated LOW, because the product may open only in the app.</p></section>\n");

        h.append("<section><h2>Summary").append(aiUsed ? " <small>AI-generated</small>" : "").append("</h2><pre class=\"summary\">")
                .append(e(summary)).append("</pre></section>\n");

        if (!r.notes().isEmpty()) {
            h.append("<section class=\"notes\"><h2>Notes</h2><ul>");
            r.notes().forEach(n -> h.append("<li>").append(e(n)).append("</li>"));
            h.append("</ul></section>\n");
        }

        h.append("<section><h2>Coverage</h2><table><thead><tr><th>Section</th><th>Pages / builds</th><th>Links</th>")
                .append("<th>Broken</th><th>API calls</th><th>Findings</th></tr></thead><tbody>");
        for (SectionStats st : r.sections()) {
            h.append("<tr><td><span class=\"dot ").append(st.platform()).append("\"></span>").append(e(st.platform().label()))
                    .append("</td><td>").append(st.pages()).append("</td><td>").append(st.links()).append("</td><td>")
                    .append(st.brokenLinks()).append("</td><td>").append(st.apiCalls()).append("</td><td>")
                    .append(st.findings()).append("</td></tr>");
        }
        h.append("</tbody></table></section>\n");

        if (!r.appBuilds().isEmpty()) {
            h.append("<section class=\"APP-box\"><h2>App builds and device runs</h2><ul>");
            r.appBuilds().forEach(b -> {
                h.append("<li>").append(e(b.replace("**", "")));
                java.util.regex.Matcher m = Pattern.compile("screenshots/device/[\\w.-]+\\.png").matcher(b);
                while (m.find()) {
                    h.append("<div><a href=\"").append(e(m.group())).append("\" target=\"_blank\" rel=\"noopener\"><img class=\"devshot\" src=\"")
                            .append(e(m.group())).append("\" alt=\"Device screenshot\"></a></div>");
                }
                h.append("</li>");
            });
            h.append("</ul></section>\n");
        }

        // Findings, one coloured section per platform
        h.append("<h2 class=\"part\">Findings</h2>\n");
        if (r.findings().isEmpty()) h.append("<p class=\"empty\">No issues found.</p>");
        for (Platform p : Platform.values()) {
            List<Finding> forP = r.findings().stream().filter(f -> f.platform() == p).toList();
            if (forP.isEmpty()) continue;
            h.append("<section class=\"platform ").append(p).append("\"><h2 class=\"ptitle\">").append(e(p.label()))
                    .append(" <small>").append(forP.size()).append(" finding(s)</small></h2>");
            for (Severity s : Severity.values()) {
                List<Finding> list = forP.stream().filter(f -> f.severity() == s).toList();
                if (list.isEmpty()) continue;
                h.append("<h3 class=\"stitle ").append(s).append("\">").append(s).append(" <small>").append(list.size()).append("</small></h3>");
                for (Finding f : list) finding(h, f);
            }
            h.append("</section>\n");
        }

        if (!r.apiCalls().isEmpty()) {
            h.append("<section><h2>Captured API calls</h2><table><thead><tr><th>Section</th><th>Method</th><th>URL</th>")
                    .append("<th>Status</th><th>Time (ms)</th><th>Called from</th></tr></thead><tbody>");
            for (ApiCall c : r.apiCalls()) {
                boolean bad = c.failure() != null || c.status() >= 400;
                h.append("<tr><td>").append(c.platform() == null ? "-" : e(c.platform().label())).append("</td><td>")
                        .append(e(c.method())).append("</td><td class=\"url\">").append(e(c.url())).append("</td><td><span class=\"pill ")
                        .append(bad ? "bad" : "good").append("\">").append(c.failure() != null ? "FAILED" : c.status() > 0 ? String.valueOf(c.status()) : "HTTPS")
                        .append("</span></td><td>").append(c.durationMs() < 0 ? "-" : String.valueOf(c.durationMs()))
                        .append("</td><td class=\"url\">").append(c.initiator() == null ? "-" : e(c.initiator())).append("</td></tr>");
            }
            h.append("</tbody></table></section>\n");
        }
        h.append("</main><footer class=\"wrap\">Generated by AI Website Health &amp; API Monitoring Agent</footer></body></html>\n");
        return h.toString();
    }

    private static void kpi(StringBuilder h, String label, String value, String cls) {
        h.append("<div class=\"kpi ").append(cls).append("\"><b>").append(e(value)).append("</b><span>")
                .append(e(label)).append("</span></div>");
    }

    private static void finding(StringBuilder h, Finding f) {
        h.append("<article class=\"finding ").append(f.severity()).append("\"><div class=\"fhead\"><span class=\"badge ")
                .append(f.severity()).append("\">").append(f.severity()).append("</span><h4>").append(e(f.title()))
                .append("</h4><span class=\"tag\">").append(e(f.category())).append("</span></div><dl>");
        row(h, "URL", "<span class=\"url\">" + e(f.url()) + "</span>");
        if (f.sourcePage() != null && !f.sourcePage().equals(f.url())) {
            row(h, "Found on page", "<span class=\"url\">" + e(f.sourcePage()) + "</span>");
        }
        row(h, "Evidence", e(f.evidence()));
        if (f.locations() != null && !f.locations().isEmpty()) {
            StringBuilder l = new StringBuilder();
            f.locations().forEach(x -> l.append("<div class=\"loc\">").append(e(x)).append("</div>"));
            row(h, "Where it comes from", l.toString());
        }
        row(h, "Root cause", e(f.rootCause()));
        row(h, "Fix", "<div class=\"fix\">" + e(f.recommendation()) + "</div>");
        if (f.screenshot() != null && SHOT_PATH.matcher(f.screenshot()).matches()) {
            row(h, "Screenshot", "<a href=\"" + e(f.screenshot()) + "\" target=\"_blank\" rel=\"noopener\"><img src=\""
                    + e(f.screenshot()) + "\" alt=\"Screenshot\"></a><div class=\"hint\">Problem element is outlined in red and highlighted in yellow.</div>");
        }
        if (f.deviceScreenshot() != null && SHOT_PATH.matcher(f.deviceScreenshot()).matches()) {
            row(h, "Opened on device", "<a href=\"" + e(f.deviceScreenshot()) + "\" target=\"_blank\" rel=\"noopener\"><img src=\""
                    + e(f.deviceScreenshot()) + "\" alt=\"Device screenshot\"></a><div class=\"hint\">What the emulator/phone showed when this URL was opened. snapdeal.com links open in the Snapdeal app (it claims them); other links open in Chrome. A blank Chrome page usually means an empty response.</div>");
        }
        List<String> repro = Repro.commands(f);
        if (!repro.isEmpty()) {
            StringBuilder c = new StringBuilder();
            repro.forEach(x -> c.append("<div class=\"loc\"><code>").append(e(x)).append("</code></div>"));
            row(h, "Check it yourself", c.toString());
        }
        h.append("</dl></article>");
    }

    private static void row(StringBuilder h, String k, String htmlValue) {
        h.append("<dt>").append(k).append("</dt><dd>").append(htmlValue).append("</dd>");
    }

    static String e(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> b.append(c);
            }
        }
        return b.toString();
    }

    private static final String CSS = """
            :root{--CRITICAL:#b3123b;--HIGH:#ef4444;--MEDIUM:#f59e0b;--LOW:#3b82f6;--good:#10b981;--bad:#ef4444;
            --WEB:#4f46e5;--MOBILE_WEB:#9333ea;--APP:#0d9488;--DEVICE:#e11d73;--text:#1b2236;--muted:#6b7590;--line:#e3e7f2;--bg:#f3f5fb}
            *{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--text);font:15px/1.55 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
            .wrap{max-width:1100px;margin:0 auto;padding:0 24px}
            .cover{background:linear-gradient(120deg,#4f46e5,#06b6d4);color:#fff;padding:44px 0 36px}
            .eyebrow{text-transform:uppercase;letter-spacing:2px;font-size:12px;opacity:.85;margin:0}
            .cover h1{font-size:30px;margin:6px 0 4px;word-break:break-all}.meta{margin:0 0 22px;opacity:.9}
            .kpis{display:flex;gap:12px;flex-wrap:wrap}
            .kpi{background:rgba(255,255,255,.16);border:1px solid rgba(255,255,255,.3);border-radius:12px;padding:10px 18px;min-width:120px}
            .kpi b{display:block;font-size:26px;line-height:1.2}.kpi span{font-size:12px;opacity:.9}
            .kpi.bad{background:rgba(239,68,68,.35)}.kpi.good{background:rgba(16,185,129,.35)}
            main.wrap{padding-top:22px;padding-bottom:40px}
            .sevstrip{display:grid;grid-template-columns:repeat(4,1fr);gap:12px;margin-bottom:20px}
            .sev{background:#fff;border-radius:12px;border-top:6px solid;padding:10px 16px;box-shadow:0 3px 14px rgba(30,40,90,.08)}
            .sev b{display:block;font-size:30px}.sev span{color:var(--muted);font-size:12px;letter-spacing:1px}
            .sev.CRITICAL{border-color:var(--CRITICAL)}.sev.CRITICAL b{color:var(--CRITICAL)}
            .sev.HIGH{border-color:var(--HIGH)}.sev.HIGH b{color:var(--HIGH)}
            .sev.MEDIUM{border-color:var(--MEDIUM)}.sev.MEDIUM b{color:var(--MEDIUM)}
            .sev.LOW{border-color:var(--LOW)}.sev.LOW b{color:var(--LOW)}
            .guidegrid{display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:12px}
            .gitem{border-radius:10px;border-top:5px solid;padding:10px 14px;background:#fafbff}
            .gitem b{font-size:15px;letter-spacing:1px}.gitem i{display:block;color:var(--muted);font-size:12.5px;margin-bottom:4px}
            .gitem p{margin:0;font-size:13px}
            .gitem.CRITICAL{border-color:var(--CRITICAL)}.gitem.CRITICAL b{color:var(--CRITICAL)}
            .gitem.HIGH{border-color:var(--HIGH)}.gitem.HIGH b{color:var(--HIGH)}
            .gitem.MEDIUM{border-color:var(--MEDIUM)}.gitem.MEDIUM b{color:var(--MEDIUM)}
            .gitem.LOW{border-color:var(--LOW)}.gitem.LOW b{color:var(--LOW)}
            section{background:#fff;border-radius:14px;padding:18px 22px;margin-bottom:18px;box-shadow:0 3px 14px rgba(30,40,90,.08)}
            h2{margin:0 0 10px;font-size:19px;border-left:6px solid #4f46e5;padding-left:10px}
            h2 small,h3 small{font-size:12px;color:var(--muted);font-weight:500;margin-left:6px}
            h2.part{background:none;box-shadow:none;border-left-color:#06b6d4;margin:26px 0 12px}
            .summary{white-space:pre-wrap;overflow-wrap:anywhere;margin:0;font:inherit}
            .notes{border-left:6px solid var(--MEDIUM);background:#fffbeb}.notes h2{border-color:var(--MEDIUM)}
            .APP-box{border-left:6px solid var(--APP)}.APP-box h2{border-color:var(--APP)}
            table{width:100%;border-collapse:collapse;font-size:13.5px}
            th{background:#eef1fb;text-align:left;padding:8px 10px;color:#38426a}
            td{padding:7px 10px;border-bottom:1px solid var(--line);vertical-align:top;word-break:break-word}
            tbody tr:nth-child(even){background:#f8f9fe}
            .dot{display:inline-block;width:10px;height:10px;border-radius:50%;margin-right:8px;background:var(--WEB)}
            .dot.MOBILE_WEB{background:var(--MOBILE_WEB)}.dot.APP{background:var(--APP)}.dot.DEVICE{background:var(--DEVICE)}
            .platform{border-top:8px solid var(--WEB)}.platform.MOBILE_WEB{border-top-color:var(--MOBILE_WEB)}.platform.APP{border-top-color:var(--APP)}.platform.DEVICE{border-top-color:var(--DEVICE)}
            .platform .ptitle{border-color:var(--WEB);font-size:22px}
            .platform.MOBILE_WEB .ptitle{border-color:var(--MOBILE_WEB)}.platform.APP .ptitle{border-color:var(--APP)}.platform.DEVICE .ptitle{border-color:var(--DEVICE)}
            .stitle{margin:18px 0 8px;padding:5px 12px;border-radius:8px;color:#fff;font-size:14px;letter-spacing:1px;display:inline-block}
            .stitle small{color:#fff;opacity:.85}
            .stitle.CRITICAL{background:var(--CRITICAL)}.stitle.HIGH{background:var(--HIGH)}.stitle.MEDIUM{background:var(--MEDIUM)}.stitle.LOW{background:var(--LOW)}
            .finding{border:1px solid var(--line);border-left:6px solid;border-radius:10px;padding:10px 16px;margin-bottom:10px;break-inside:avoid;background:#fff}
            .finding.CRITICAL{border-left-color:var(--CRITICAL);background:#fff5f7}.finding.HIGH{border-left-color:var(--HIGH);background:#fff6f6}
            .finding.MEDIUM{border-left-color:var(--MEDIUM);background:#fffcf3}.finding.LOW{border-left-color:var(--LOW);background:#f5f9ff}
            .fhead{display:flex;gap:10px;align-items:center;flex-wrap:wrap}.fhead h4{margin:0;font-size:15.5px;flex:1}
            .badge{color:#fff;font-size:11px;font-weight:700;border-radius:5px;padding:2px 9px;letter-spacing:.5px}
            .badge.CRITICAL{background:var(--CRITICAL)}.badge.HIGH{background:var(--HIGH)}.badge.MEDIUM{background:var(--MEDIUM)}.badge.LOW{background:var(--LOW)}
            .tag{font-size:11px;color:var(--muted);background:#eef1fb;border-radius:5px;padding:2px 8px}
            dl{display:grid;grid-template-columns:140px 1fr;gap:5px 14px;margin:10px 0 4px}
            dt{color:var(--muted);font-size:12.5px;padding-top:2px}dd{margin:0;word-break:break-word}
            .url{font:12.5px ui-monospace,Menlo,Consolas,monospace}
            .loc{background:#eef6ff;border-left:3px solid #06b6d4;padding:5px 9px;border-radius:4px;margin:3px 0;font:12px ui-monospace,Menlo,Consolas,monospace;white-space:pre-wrap;word-break:break-all}
            .fix{background:#ecfdf5;border-left:3px solid var(--good);padding:5px 9px;border-radius:4px}
            .devshot{max-width:260px;border:1px solid var(--line);border-radius:12px;margin-top:6px}
            dd img{max-width:100%;width:520px;border:1px solid var(--line);border-radius:8px}.hint{font-size:12px;color:var(--muted)}
            .pill{color:#fff;border-radius:999px;padding:1px 10px;font-size:12px;font-weight:700}.pill.good{background:var(--good)}.pill.bad{background:var(--bad)}
            .empty{background:#ecfdf5;color:#047857;padding:16px;border-radius:10px;text-align:center;font-weight:600}
            footer{color:var(--muted);font-size:12px;padding-bottom:30px;text-align:center}
            @media(max-width:700px){.sevstrip{grid-template-columns:repeat(2,1fr)}dl{grid-template-columns:1fr}}
            @media print{body{background:#fff}.cover,.stitle,.badge,.pill,.kpi{-webkit-print-color-adjust:exact;print-color-adjust:exact}section{box-shadow:none;break-inside:auto}}
            """;
}
