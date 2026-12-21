package org.example.scan;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Extracts absolute http(s) URLs from HTML. */
public final class LinkExtractor {
    private LinkExtractor() {
    }

    /** Navigational links only (anchors), used for crawling. */
    public static Set<String> anchors(String html, String baseUrl) {
        return collect(Jsoup.parse(html, baseUrl), "a[href]", "abs:href");
    }

    /** Anchors plus assets (stylesheets, scripts, images, frames, media). */
    public static Set<String> all(String html, String baseUrl) {
        Document doc = Jsoup.parse(html, baseUrl);
        Set<String> out = new LinkedHashSet<>(collect(doc, "a[href], link[href]", "abs:href"));
        out.addAll(collect(doc, "img[src], script[src], iframe[src], source[src], video[src], audio[src]", "abs:src"));
        return out;
    }

    /** Where a link sits in a page: element type, visible text, CSS selector and HTML snippet. */
    public record Occurrence(String page, String tag, String attr, String raw, String text, String selector, String snippet) {
        public String describe() {
            return "<" + tag + "> " + (text.isEmpty() ? "(no text)" : "\"" + text + "\"") + " on " + page
                    + "\n    selector: " + selector + "\n    html: " + snippet;
        }
    }

    private static final int MAX_OCCURRENCES = 5;

    /** Every link-bearing element grouped by normalized URL (first few occurrences each). */
    public static Map<String, List<Occurrence>> occurrences(String html, String baseUrl, String page) {
        Document doc = Jsoup.parse(html, baseUrl);
        Map<String, List<Occurrence>> out = new LinkedHashMap<>();
        for (Element e : doc.select("a[href], link[href], img[src], script[src], iframe[src], source[src], video[src], audio[src]")) {
            String attr = e.hasAttr("href") ? "href" : "src";
            String n = normalize(e.attr("abs:" + attr));
            if (n == null) continue;
            List<Occurrence> list = out.computeIfAbsent(n, k -> new ArrayList<>());
            if (list.size() >= MAX_OCCURRENCES) continue;
            String text = e.text();
            if (text.isBlank()) text = firstNonBlank(e.attr("alt"), e.attr("title"), e.attr("aria-label"));
            list.add(new Occurrence(page, e.tagName(), attr, e.attr(attr), clip(text, 60), clip(e.cssSelector(), 200),
                    clip(e.outerHtml().replaceAll("\\s+", " "), 200)));
        }
        return out;
    }

    private static String firstNonBlank(String... v) {
        for (String s : v) if (s != null && !s.isBlank()) return s;
        return "";
    }

    private static String clip(String s, int max) {
        String t = s == null ? "" : s.strip();
        return t.length() <= max ? t : t.substring(0, max) + "...";
    }

    private static Set<String> collect(Document doc, String selector, String attr) {
        Set<String> out = new LinkedHashSet<>();
        for (Element e : doc.select(selector)) {
            String n = normalize(e.attr(attr));
            if (n != null) out.add(n);
        }
        return out;
    }

    /** Returns the URL without fragment, or null if it is not a valid http(s) URL. */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            URI u = new URI(raw.trim());
            String scheme = u.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
            if (u.getHost() == null) return null;
            return new URI(scheme.toLowerCase(), u.getUserInfo(), u.getHost().toLowerCase(), u.getPort(),
                    u.getPath().isEmpty() ? "/" : u.getPath(), u.getQuery(), null).toString();
        } catch (Exception e) {
            return null;
        }
    }

    public static String host(String url) {
        try {
            String h = URI.create(url).getHost();
            return h == null ? "" : h.toLowerCase();
        } catch (Exception e) {
            return "";
        }
    }
}
