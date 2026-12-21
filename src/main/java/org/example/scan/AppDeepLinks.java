package org.example.scan;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Web URLs that the Android app claims through intent filters (app links). A web page that fails but matches one of
 * these may be an app-only product, not a broken page.
 */
public final class AppDeepLinks {
    /** One intent filter: any of the hosts combined with any of the path rules. */
    public record Rule(Set<String> hosts, List<String> exact, List<String> prefixes, List<Pattern> patterns) {
        boolean matches(String host, String path) {
            if (hosts.stream().noneMatch(h -> hostMatches(h, host))) return false;
            if (exact.contains(path)) return true;
            if (prefixes.stream().anyMatch(path::startsWith)) return true;
            return patterns.stream().anyMatch(p -> p.matcher(path).matches());
        }
    }

    private static final Pattern BLOCK = Pattern.compile("(?s)<intent-filter.*?</intent-filter>");
    private static final Pattern DATA = Pattern.compile("<data\\s([^>]*?)/?>");
    private static final Pattern ATTR = Pattern.compile("android:(scheme|host|path|pathPrefix|pathPattern|pathAdvancedPattern)=\"([^\"]*)\"");
    private static final List<String> STORE_SUFFIXES = List.of(".app.link", ".onelink.me", ".page.link", ".adj.st", ".app.goo.gl");
    private static final Set<String> STORE_HOSTS = Set.of("play.google.com", "market.android.com", "apps.apple.com",
            "itunes.apple.com", "app.adjust.com", "onelink.me", "app.link");

    private AppDeepLinks() {
    }

    /** Reads http(s) app-link rules from decoded AndroidManifest.xml text. Rules that match every path are skipped as too broad. */
    public static List<Rule> parse(String manifestXml) {
        List<Rule> rules = new ArrayList<>();
        Matcher b = BLOCK.matcher(manifestXml);
        while (b.find()) {
            Set<String> schemes = new HashSet<>(), hosts = new HashSet<>();
            List<String> exact = new ArrayList<>(), prefixes = new ArrayList<>();
            List<Pattern> patterns = new ArrayList<>();
            Matcher d = DATA.matcher(b.group());
            while (d.find()) {
                Matcher a = ATTR.matcher(d.group(1));
                while (a.find()) {
                    String v = a.group(2);
                    switch (a.group(1)) {
                        case "scheme" -> schemes.add(v.toLowerCase(Locale.ROOT));
                        case "host" -> hosts.add(v.toLowerCase(Locale.ROOT));
                        case "path" -> exact.add(v);
                        case "pathPrefix" -> {
                            if (v.length() > 1) prefixes.add(v);
                        }
                        default -> {
                            if (!v.isEmpty() && !v.equals(".*") && !v.equals("/.*")) patterns.add(toRegex(v));
                        }
                    }
                }
            }
            boolean web = schemes.contains("http") || schemes.contains("https");
            if (web && !hosts.isEmpty() && !(exact.isEmpty() && prefixes.isEmpty() && patterns.isEmpty())) {
                rules.add(new Rule(hosts, exact, prefixes, patterns));
            }
        }
        return rules;
    }

    public static boolean matches(List<Rule> rules, String url) {
        try {
            URI u = URI.create(url);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            String path = u.getPath() == null || u.getPath().isEmpty() ? "/" : u.getPath();
            return rules.stream().anyMatch(r -> r.matches(host, path));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** App store pages and deep-link services answer web clients unpredictably; their status says little about the product. */
    public static boolean isStoreOrDeepLinkHost(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return STORE_HOSTS.contains(h) || STORE_SUFFIXES.stream().anyMatch(h::endsWith);
    }

    private static boolean hostMatches(String ruleHost, String host) {
        if (ruleHost.startsWith("*.")) return host.endsWith(ruleHost.substring(1));
        return ruleHost.equals(host);
    }

    /** Android pathPattern: ".*" matches any sequence, everything else is literal here. */
    private static Pattern toRegex(String pattern) {
        StringBuilder sb = new StringBuilder();
        for (String part : pattern.split("\\.\\*", -1)) {
            if (sb.length() > 0 || pattern.startsWith(".*")) sb.append(".*");
            sb.append(Pattern.quote(part));
        }
        return Pattern.compile(sb.toString());
    }
}
