package org.example.scan;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.CDPSession;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Request;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.LoadState;
import com.microsoft.playwright.options.WaitUntilState;
import org.example.model.ApiCall;
import org.example.model.PageSnapshot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/** Loads pages in headless Chromium and captures XHR/fetch traffic and failed requests. */
public final class BrowserPageLoader implements PageLoader {
    private static final Set<String> API_TYPES = Set.of("xhr", "fetch");
    private static final int MAX_BODY = 500_000;

    private final Playwright playwright;
    private final Browser browser;
    private final int timeoutMs;
    private final Device device;
    private final Path shotDir;
    private final String shotRelDir;
    private final AtomicInteger pageShots = new AtomicInteger();

    /** @param key folder name under outDir/screenshots for this section's page screenshots */
    public BrowserPageLoader(int timeoutMs, Device device, Path outDir, String key) {
        this.timeoutMs = timeoutMs;
        this.device = device;
        this.shotDir = outDir.resolve("screenshots").resolve(key);
        this.shotRelDir = "screenshots/" + key;
        // Skip the default download of every browser; only Chromium is needed (see README).
        this.playwright = Playwright.create(new Playwright.CreateOptions()
                .setEnv(java.util.Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
        try {
            this.browser = playwright.chromium().launch();
        } catch (RuntimeException e) {
            playwright.close();
            throw e;
        }
    }

    @Override
    public PageSnapshot load(String url) {
        List<ApiCall> calls = new CopyOnWriteArrayList<>();
        List<Response> apiResponses = new CopyOnWriteArrayList<>();
        List<String> consoleErrors = new CopyOnWriteArrayList<>();
        Map<String, String> initiators = new ConcurrentHashMap<>();
        try (BrowserContext ctx = newContext();
             Page page = ctx.newPage()) {
            page.setDefaultTimeout(timeoutMs);
            recordInitiators(ctx, page, initiators);
            page.onResponse(r -> {
                if (API_TYPES.contains(r.request().resourceType())) apiResponses.add(r);
            });
            List<Request> failed = new CopyOnWriteArrayList<>();
            page.onRequestFailed(failed::add);
            page.onConsoleMessage(m -> {
                if ("error".equals(m.type())) consoleErrors.add(m.text());
            });
            page.onPageError(e -> consoleErrors.add("Uncaught: " + e));

            Response main = page.navigate(url, new Page.NavigateOptions()
                    .setTimeout(timeoutMs).setWaitUntil(WaitUntilState.LOAD));
            try {
                page.waitForLoadState(LoadState.NETWORKIDLE, new Page.WaitForLoadStateOptions().setTimeout(5000));
            } catch (RuntimeException ignored) {
                // Pages with long-polling never go idle; use what was captured so far.
            }
            Set<Request> answered = new java.util.HashSet<>();
            for (Response r : apiResponses) {
                answered.add(r.request());
                calls.add(toCall(r, url).withInitiator(initiators.get(r.request().url())));
            }
            // Chromium also reports ERR_ABORTED for requests that got a response the page never read; skip those.
            for (Request r : failed) {
                if (answered.contains(r)) continue;
                calls.add(new ApiCall(r.method(), r.url(), url, r.resourceType(), -1, -1, null, null,
                        String.valueOf(r.failure())).withInitiator(initiators.get(r.url())));
            }
            return new PageSnapshot(page.url(), main == null ? -1 : main.status(), page.content(),
                    new ArrayList<>(calls), new ArrayList<>(consoleErrors), null, pageScreenshot(page));
        } catch (RuntimeException e) {
            return new PageSnapshot(url, -1, "", new ArrayList<>(calls), new ArrayList<>(consoleErrors),
                    String.valueOf(e.getMessage()).lines().findFirst().orElse(e.toString()));
        }
    }

    private BrowserContext newContext() {
        return browser.newContext(new Browser.NewContextOptions()
                .setUserAgent(device.userAgent)
                .setViewportSize(device.width, device.height)
                .setDeviceScaleFactor(device.scale)
                .setIsMobile(device.mobile)
                .setHasTouch(device.mobile));
    }

    /** Viewport screenshot of the loaded page. Returns the report-relative path, or null on failure. */
    private String pageScreenshot(Page page) {
        try {
            Files.createDirectories(shotDir);
            String name = "page-" + pageShots.incrementAndGet() + ".png";
            page.screenshot(new Page.ScreenshotOptions().setPath(shotDir.resolve(name)));
            return shotRelDir + "/" + name;
        } catch (Exception e) {
            return null;
        }
    }

    /** Uses the DevTools protocol to learn which script or HTML element started each request. */
    private static void recordInitiators(BrowserContext ctx, Page page, Map<String, String> out) {
        try {
            CDPSession cdp = ctx.newCDPSession(page);
            cdp.on("Network.requestWillBeSent", params -> {
                try {
                    String url = params.getAsJsonObject("request").get("url").getAsString();
                    out.putIfAbsent(url, describeInitiator(params.getAsJsonObject("initiator")));
                } catch (RuntimeException ignored) {
                    // Unexpected event shape: skip this request.
                }
            });
            cdp.send("Network.enable");
        } catch (RuntimeException ignored) {
            // Not fatal: reports just lack the "called from" detail.
        }
    }

    private static String describeInitiator(JsonObject init) {
        if (init == null) return null;
        String type = init.has("type") ? init.get("type").getAsString() : "other";
        if (init.has("stack")) {
            JsonArray frames = init.getAsJsonObject("stack").getAsJsonArray("callFrames");
            if (frames != null && frames.size() > 0) {
                JsonObject f = frames.get(0).getAsJsonObject();
                String fn = f.has("functionName") && !f.get("functionName").getAsString().isEmpty()
                        ? " in function " + f.get("functionName").getAsString() : "";
                return "script " + f.get("url").getAsString() + ":" + (f.get("lineNumber").getAsInt() + 1)
                        + ":" + (f.get("columnNumber").getAsInt() + 1) + fn;
            }
        }
        JsonElement url = init.get("url");
        if (url != null && type.equals("parser")) {
            JsonElement line = init.get("lineNumber");
            return "HTML parser at " + url.getAsString() + (line == null ? "" : ":" + (line.getAsInt() + 1));
        }
        return type.equals("other") ? null : type;
    }

    @Override
    public void screenshots(List<Shot> shots) {
        Map<String, List<Shot>> byPage = new java.util.LinkedHashMap<>();
        for (Shot s : shots) byPage.computeIfAbsent(s.pageUrl, k -> new ArrayList<>()).add(s);
        for (Map.Entry<String, List<Shot>> e : byPage.entrySet()) {
            try (BrowserContext ctx = newContext(); Page page = ctx.newPage()) {
                page.setDefaultTimeout(timeoutMs);
                page.navigate(e.getKey(), new Page.NavigateOptions().setTimeout(timeoutMs).setWaitUntil(WaitUntilState.LOAD));
                try {
                    page.waitForLoadState(LoadState.NETWORKIDLE, new Page.WaitForLoadStateOptions().setTimeout(3000));
                } catch (RuntimeException ignored) {
                    // Keep going with whatever has rendered.
                }
                for (Shot s : e.getValue()) shoot(page, s);
            } catch (RuntimeException ex) {
                // Page no longer loads; its shots stay untaken.
            }
        }
    }

    private static void shoot(Page page, Shot s) {
        try {
            String raw = s.occurrence.raw().replace("\\", "\\\\").replace("\"", "\\\"");
            Locator el = page.locator(s.occurrence.tag() + "[" + s.occurrence.attr() + "=\"" + raw + "\"]").first();
            if (!el.isVisible()) return;
            el.evaluate("e => { e.scrollIntoView({block: 'center', inline: 'center'});"
                    + " e.dataset.whOutline = e.style.outline; e.dataset.whBg = e.style.backgroundColor;"
                    + " e.style.outline = '4px solid #ff0033'; e.style.outlineOffset = '3px';"
                    + " e.style.backgroundColor = 'rgba(255,235,0,0.5)'; }");
            Files.createDirectories(s.file.getParent());
            page.screenshot(new Page.ScreenshotOptions().setPath(s.file));
            el.evaluate("e => { e.style.outline = e.dataset.whOutline; e.style.backgroundColor = e.dataset.whBg; }");
            s.taken = true;
        } catch (Exception ignored) {
            // Element moved, detached or hidden: no screenshot for this one.
        }
    }

    private static ApiCall toCall(Response r, String pageUrl) {
        Request req = r.request();
        String body = null;
        try {
            String text = new String(r.body(), java.nio.charset.StandardCharsets.UTF_8);
            body = text.length() > MAX_BODY ? null : text;
        } catch (RuntimeException ignored) {
            // Body not available (e.g. redirect or evicted); status and timing are still valid.
        }
        double end = req.timing().responseEnd;
        return new ApiCall(req.method(), req.url(), pageUrl, req.resourceType(), r.status(),
                end > 0 ? Math.round(end) : -1, r.headers().get("content-type"), body, null);
    }

    @Override
    public void close() {
        try {
            browser.close();
        } finally {
            playwright.close();
        }
    }
}
