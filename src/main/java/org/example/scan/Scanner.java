package org.example.scan;

import org.example.analysis.AiSummarizer;
import org.example.device.DeviceRunner;
import org.example.analysis.ApiValidator;
import org.example.analysis.FindingFactory;
import org.example.model.ApiCall;
import org.example.model.Finding;
import org.example.model.LinkResult;
import org.example.model.Platform;
import org.example.model.SectionStats;
import org.example.model.PageSnapshot;
import org.example.model.ScanResult;
import org.example.model.Severity;

import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Orchestrates the scan: load pages, check links, validate API traffic, build findings. */
public final class Scanner {
    private final ScanConfig cfg;

    public Scanner(ScanConfig cfg) {
        this.cfg = cfg;
    }

    /** Result plus the executive summary text. */
    public record Output(ScanResult result, String summary, boolean aiUsed) {
    }

    /** Findings, links and API calls collected for one platform section. */
    private record Section(Platform platform, int pages, List<LinkResult> links, List<ApiCall> apiCalls, List<Finding> findings) {
    }

    public Output run() throws Exception {
        long t0 = System.currentTimeMillis();
        String started = Instant.now().toString();
        List<String> notes = new ArrayList<>();
        LinkChecker checker = new LinkChecker(cfg.timeoutMs());
        ApiValidator validator = new ApiValidator(cfg.slowMs(), ApiValidator.loadRules(cfg.rulesFile()));

        List<Section> sections = new ArrayList<>();
        List<String> appBuilds = new ArrayList<>();

        // The app build goes first: its deep-link rules tell us which "broken" web URLs may simply be app-only.
        Section appSection = null;
        List<AppDeepLinks.Rule> deepLinks = List.of();
        if (cfg.appDir() != null) {
            if (Files.isDirectory(cfg.appDir()) || Files.isRegularFile(cfg.appDir())) {
                if (cfg.runApp()) {
                    AppScanner.Output app = new AppScanner(checker, cfg).scan(cfg.appDir());
                    List<Finding> f = new ArrayList<>(app.findings());
                    f.addAll(correlate(f));
                    appSection = new Section(Platform.APP, app.builds().size(), app.links(), List.of(), f);
                    appBuilds.addAll(app.builds());
                    notes.addAll(app.notes());
                    deepLinks = app.deepLinks();
                } else if (cfg.runWeb() || cfg.runMobileWeb()) {
                    deepLinks = AppScanner.readDeepLinks(cfg.appDir());
                }
            } else if (cfg.runApp()) {
                notes.add("App section skipped: " + cfg.appDir().toAbsolutePath() + " does not exist.");
            }
        }
        Section deviceSection = null;
        if (cfg.device() != null) {
            if (cfg.appDir() != null && (Files.isDirectory(cfg.appDir()) || Files.isRegularFile(cfg.appDir()))) {
                DeviceRunner.Output d = DeviceRunner.run(cfg.appDir(), cfg.device(), cfg.outDir(), HostScope.root(cfg.url()));
                List<Finding> f = new ArrayList<>(d.findings());
                f.removeIf(x -> (x.category().equals("DEVICE_NET")) && !HostScope.allows(x.url(), Platform.DEVICE, cfg.url()));
                f.addAll(correlate(f));
                List<ApiCall> deviceCalls = d.apiCalls().stream()
                        .filter(c -> HostScope.allows(c.url(), Platform.DEVICE, cfg.url())).toList();
                if (!d.builds().isEmpty() || !f.isEmpty()) {
                    deviceSection = new Section(Platform.DEVICE, 1, List.of(), deviceCalls, f);
                }
                appBuilds.addAll(d.builds());
                notes.addAll(d.notes());
            } else {
                notes.add("Device section skipped: no app build at " + (cfg.appDir() == null ? "(none)" : cfg.appDir().toAbsolutePath()) + ".");
            }
        }
        if (cfg.runWeb()) sections.add(scanSite(Platform.WEB, Device.DESKTOP, checker, validator, notes, deepLinks));
        if (cfg.runMobileWeb()) sections.add(scanSite(Platform.MOBILE_WEB, Device.MOBILE, checker, validator, notes, deepLinks));
        if (appSection != null) sections.add(appSection);
        if (deviceSection != null) sections.add(deviceSection);
        if (deepLinks.isEmpty() && (cfg.runWeb() || cfg.runMobileWeb())
                && sections.stream().flatMap(x -> x.findings().stream()).anyMatch(f -> f.category().equals("BROKEN_LINK")
                && f.evidence().startsWith("HTTP 4"))) {
            notes.add("Some web links returned HTTP 4xx. Products that exist only in the app can look broken on web. "
                    + "Put the Android build in the app folder so the agent can cross-check them against the app's deep links.");
        }

        List<LinkResult> links = new ArrayList<>();
        List<ApiCall> apiCalls = new ArrayList<>();
        List<Finding> findings = new ArrayList<>();
        List<SectionStats> stats = new ArrayList<>();
        int pages = 0;
        for (Section sec : sections) {
            sec.links().forEach(l -> links.add(l.withPlatform(sec.platform())));
            sec.apiCalls().forEach(c -> apiCalls.add(c.withPlatform(sec.platform())));
            sec.findings().forEach(f -> findings.add(f.withPlatform(sec.platform())));
            stats.add(new SectionStats(sec.platform(), sec.pages(), sec.links().size(),
                    (int) sec.links().stream().filter(LinkResult::broken).count(), sec.apiCalls().size(), sec.findings().size()));
            if (sec.platform() == Platform.WEB || sec.platform() == Platform.MOBILE_WEB) pages += sec.pages();
        }
        findings.sort(Comparator.comparing(Finding::severity).thenComparing(Finding::category).thenComparing(Finding::url));
        if (cfg.device() != null) attachDeviceShots(findings, notes);

        ScanResult result = new ScanResult(cfg.url(), started, System.currentTimeMillis() - t0, pages,
                links, apiCalls, findings, notes, stats, appBuilds);
        AiSummarizer ai = new AiSummarizer(checker.client());
        String summary = ai.summarize(result, notes);
        return new Output(result, summary, ai.aiEnabled() && notes.stream().noneMatch(n -> n.startsWith("AI summary failed")));
    }

    private static final int MAX_LINK_SHOTS = 25;
    private static final int MAX_DEVICE_SHOTS = 20;

    /** Opens the most severe failing URLs on the running emulator/phone and attaches what the device shows. */
    private void attachDeviceShots(List<Finding> findings, List<String> notes) {
        Set<String> urls = new java.util.LinkedHashSet<>();
        for (Finding f : findings) {
            boolean failing = switch (f.category()) {
                case "BROKEN_LINK", "APP_ONLY", "APP_LINK", "API" -> true;
                default -> f.title().startsWith("App endpoint unhealthy");
            };
            if (failing && f.url() != null && f.url().startsWith("http") && urls.size() < MAX_DEVICE_SHOTS) urls.add(f.url());
        }
        Map<String, String> shots = DeviceRunner.openUrls(cfg.device(), cfg.outDir(), new ArrayList<>(urls), notes);
        findings.replaceAll(f -> shots.containsKey(f.url()) ? f.withDeviceScreenshot(shots.get(f.url())) : f);
    }

    private Section scanSite(Platform platform, Device device, LinkChecker checker, ApiValidator validator,
                             List<String> notes, List<AppDeepLinks.Rule> deepLinks) throws Exception {
        List<Finding> findings = new ArrayList<>();
        Map<String, List<LinkExtractor.Occurrence>> linkSources = new LinkedHashMap<>();
        List<ApiCall> apiCalls = new ArrayList<>();
        Set<String> apiSeen = new HashSet<>();
        Map<String, List<String>> consoleByPage = new HashMap<>();
        Map<String, String> pageShots = new HashMap<>();

        String key = platform.name().toLowerCase();
        int pages = 0;
        List<LinkResult> links;

        try (PageLoader loader = openLoader(checker, device, platform, notes)) {
            Deque<String> queue = new ArrayDeque<>(List.of(HostScope.start(cfg.url(), platform)));
            Set<String> visited = new HashSet<>();
            while (!queue.isEmpty() && pages < cfg.maxPages()) {
                String url = queue.poll();
                if (!visited.add(url)) continue;
                PageSnapshot snap = loader.load(url);
                pages++;
                if (snap.screenshot() != null) pageShots.put(url, snap.screenshot());

                boolean first = pages == 1;
                if (snap.error() != null || snap.status() >= 400) {
                    String ev = snap.error() != null ? snap.error() : "HTTP " + snap.status();
                    findings.add(new Finding(first ? Severity.CRITICAL : Severity.HIGH, "PAGE", "Page failed to load",
                            url, url, ev, "The page could not be opened, so nothing on it can work.",
                            "Check that the site is up, the URL is correct and the server returns 200.")
                            .withDetails(List.of("Page: " + url), snap.screenshot()));
                }
                if (platform == Platform.MOBILE_WEB && snap.error() == null && !hasViewportMeta(snap.html())) {
                    findings.add(new Finding(Severity.MEDIUM, "MOBILE", "Missing viewport meta tag", url, url,
                            "No <meta name=\"viewport\"> in the rendered page",
                            "Without it mobile browsers render the desktop layout zoomed out.",
                            "Add <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">.")
                            .withDetails(List.of("Page <head>: " + url), snap.screenshot()));
                }
                consoleByPage.put(url, snap.consoleErrors());
                for (String e : snap.consoleErrors()) {
                    findings.add(new Finding(Severity.LOW, "CONSOLE", "JavaScript console error", url, url,
                            ApiTrim.trim(e), "A script on the page threw an error or logged one. It can break features silently.",
                            "Open DevTools on this page, reproduce, and fix the failing script.")
                            .withDetails(List.of("Page: " + url), snap.screenshot()));
                }
                for (ApiCall c : snap.apiCalls()) {
                    if (!HostScope.allows(c.url(), platform, cfg.url())) continue;
                    if (apiSeen.add(c.method() + " " + c.url() + " " + c.status() + " " + c.failure())) apiCalls.add(c);
                }
                LinkExtractor.occurrences(snap.html(), snap.url(), url).forEach((link, occ) -> {
                    List<LinkExtractor.Occurrence> list = linkSources.computeIfAbsent(link, k -> new ArrayList<>());
                    for (LinkExtractor.Occurrence o : occ) if (list.size() < 5) list.add(o);
                });
                for (String a : LinkExtractor.anchors(snap.html(), snap.url())) {
                    if (HostScope.allows(a, platform, cfg.url()) && !visited.contains(a)) queue.add(a);
                }
            }

            linkSources.keySet().removeIf(u -> !HostScope.allows(u, platform, cfg.url()));
            links = checkLinks(checker, linkSources);

            // Highlighted screenshots of the elements that point at broken links, so the caller is easy to find.
            List<PageLoader.Shot> shots = new ArrayList<>();
            Map<String, PageLoader.Shot> shotByLink = new HashMap<>();
            int n = 0;
            for (LinkResult l : links) {
                if (!l.broken() || n >= MAX_LINK_SHOTS) continue;
                LinkExtractor.Occurrence o = linkSources.get(l.url()).get(0);
                n++;
                PageLoader.Shot shot = new PageLoader.Shot(o.page(), o,
                        cfg.outDir().resolve("screenshots").resolve(key).resolve("link-" + n + ".png"),
                        "screenshots/" + key + "/link-" + n + ".png");
                shots.add(shot);
                shotByLink.put(l.url(), shot);
            }
            loader.screenshots(shots);

            for (LinkResult l : links) {
                if (!l.broken()) continue;
                PageLoader.Shot shot = shotByLink.get(l.url());
                List<String> where = linkSources.get(l.url()).stream().map(LinkExtractor.Occurrence::describe).toList();
                findings.add(appAware(FindingFactory.fromLink(l), l, deepLinks)
                        .withDetails(where, shot != null && shot.taken ? shot.relativePath : null));
            }
        }

        for (ApiCall c : apiCalls) {
            String shot = pageShots.get(c.pageUrl());
            List<String> where = new ArrayList<>();
            where.add("Page: " + c.pageUrl());
            if (c.initiator() != null) where.add("Called from " + c.initiator());
            for (Finding f : validator.validate(c, consoleByPage.getOrDefault(c.pageUrl(), List.of()))) {
                findings.add(f.withDetails(where, shot));
            }
        }
        findings.addAll(correlate(findings));
        return new Section(platform, pages, links, apiCalls, findings);
    }

    /** Re-labels failures that are probably not web bugs: store/deep-link service URLs and products the app claims. */
    private static Finding appAware(Finding f, LinkResult l, List<AppDeepLinks.Rule> deepLinks) {
        if (AppDeepLinks.isStoreOrDeepLinkHost(LinkExtractor.host(l.url()))) {
            return new Finding(Severity.LOW, "APP_LINK", "App store / deep-link URL cannot be verified from web", f.url(), f.sourcePage(),
                    f.evidence(), "App stores and deep-link services (Play Store, App Store, onelink, branch) answer non-app clients with errors, blocks or redirects, so the status says little about the link.",
                    "Open the link on a phone, with and without the app installed, to confirm it lands in the right place.");
        }
        if (l.errorType() == null && l.status() >= 400 && l.status() < 500 && AppDeepLinks.matches(deepLinks, l.url())) {
            return new Finding(Severity.LOW, "APP_ONLY", "Possibly app-only: web returns HTTP " + l.status(), f.url(), f.sourcePage(),
                    f.evidence(), "The Android build registers a deep link for this path, so this product or page may be meant to open in the app only.",
                    "Confirm in the app. If it is app-only, show a web fallback (\"Open in app\" page or smart banner) instead of an error. If it should work on web, restore the page.");
        }
        return f;
    }

    private static boolean hasViewportMeta(String html) {
        return !org.jsoup.Jsoup.parse(html).select("meta[name=viewport]").isEmpty();
    }

    private PageLoader openLoader(LinkChecker checker, Device device, Platform platform, List<String> notes) {
        if (cfg.useBrowser()) {
            try {
                return new BrowserPageLoader(cfg.timeoutMs(), device, cfg.outDir(), platform.name().toLowerCase());
            } catch (Throwable t) {
                notes.add(platform.label() + ": browser unavailable (" + ApiTrim.trim(String.valueOf(t.getMessage()).lines().findFirst().orElse(t.toString()))
                        + "). Ran without network capture. Install Chromium as described in the README.");
            }
        } else {
            notes.add(platform.label() + ": browser disabled (--no-browser). API calls were not captured.");
        }
        return new HttpPageLoader(checker.client(), cfg.timeoutMs(), device);
    }

    private List<LinkResult> checkLinks(LinkChecker checker, Map<String, List<LinkExtractor.Occurrence>> sources) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(cfg.threads());
        try {
            List<Future<LinkResult>> futures = new ArrayList<>();
            for (Map.Entry<String, List<LinkExtractor.Occurrence>> e : sources.entrySet()) {
                // Only site hosts get here (see HostScope), so every link counts as internal.
                futures.add(pool.submit(() -> checker.check(e.getKey(), e.getValue().get(0).page(), true)));
            }
            List<LinkResult> out = new ArrayList<>();
            for (Future<LinkResult> f : futures) out.add(f.get());
            return out;
        } finally {
            pool.shutdown();
        }
    }

    /** Adds a finding when many failures share one host, which points to a host-level problem. */
    private static List<Finding> correlate(List<Finding> findings) {
        Map<String, List<Finding>> byHost = new LinkedHashMap<>();
        for (Finding f : findings) {
            if (f.category().equals("BROKEN_LINK") || f.category().equals("API")) {
                byHost.computeIfAbsent(LinkExtractor.host(f.url()), k -> new ArrayList<>()).add(f);
            }
        }
        List<Finding> out = new ArrayList<>();
        byHost.forEach((host, list) -> {
            if (!host.isEmpty() && list.size() >= 3) {
                out.add(new Finding(Severity.HIGH, "CORRELATION", "Multiple failures on one host: " + host, "https://" + host,
                        list.get(0).sourcePage(), list.size() + " separate failures target " + host,
                        "Several unrelated URLs failing on the same host usually means the host, its proxy, or its DNS/certificate is the problem, not the individual URLs.",
                        "Check the health of " + host + " first. Fixing it may clear all " + list.size() + " findings."));
            }
        });
        return out;
    }
}
