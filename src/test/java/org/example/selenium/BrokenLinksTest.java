package org.example.selenium;

import org.example.analysis.FindingFactory;
import org.example.analysis.RootCauseAnalyzer;
import org.example.model.Finding;
import org.example.model.LinkResult;
import org.example.scan.AppDeepLinks;
import org.example.scan.HostScope;
import org.example.scan.LinkChecker;
import org.openqa.selenium.By;
import org.openqa.selenium.WebElement;
import org.testng.Assert;
import org.testng.Reporter;
import org.testng.SkipException;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One test per unique link on the page, so the TestNG report names every broken URL. */
public class BrokenLinksTest extends BaseTest {
    private static final String ELEMENTS = "a[href], link[href], img[src], script[src], iframe[src], source[src]";
    private LinkChecker checker;
    private String targetHost;

    @BeforeClass(dependsOnMethods = "bind")
    public void init() {
        checker = new LinkChecker(TestConfig.TIMEOUT_MS);
        targetHost = canonical(session.pageUrl);
    }

    /** Collects links with Selenium so each failure can say which element on the page holds it. */
    @DataProvider(name = "links", parallel = true)
    public Object[][] links() {
        Map<String, String> where = new LinkedHashMap<>();
        for (WebElement el : session.driver.findElements(By.cssSelector(ELEMENTS))) {
            try {
                String attr = el.getTagName().equals("a") || el.getTagName().equals("link") ? "href" : "src";
                String url = clean(el.getAttribute(attr));
                if (url == null || where.containsKey(url) || !HostScope.allows(url, platform(), TestConfig.TARGET_URL)) continue;
                String text = el.getText() == null ? "" : el.getText().strip();
                if (text.isEmpty()) text = String.valueOf(el.getAttribute("alt") == null ? "" : el.getAttribute("alt"));
                where.put(url, "<" + el.getTagName() + "> " + (text.isEmpty() ? "(no text)" : "\"" + trim(text) + "\"")
                        + " on " + session.pageUrl);
                if (where.size() >= TestConfig.MAX_LINKS) break;
            } catch (RuntimeException staleOrHidden) {
                // Element changed while reading: skip it.
            }
        }
        List<Object[]> rows = new ArrayList<>();
        where.forEach((u, w) -> rows.add(new Object[]{u, w}));
        return rows.toArray(new Object[0][]);
    }

    @Test(dataProvider = "links", description = "Link answers without an error")
    public void linkIsNotBroken(String url, String foundAt) {
        String host = URI.create(url).getHost() == null ? "" : URI.create(url).getHost();
        if (AppDeepLinks.isStoreOrDeepLinkHost(host)) {
            throw new SkipException("App store / deep-link URL, cannot be verified from web: " + url);
        }
        LinkResult r = checker.check(url, session.pageUrl, canonical(url).equals(targetHost));
        if (!r.broken()) return;

        if (r.errorType() == null && r.status() < 500 && AppDeepLinks.matches(session.deepLinks, url)) {
            throw new SkipException("Possibly app-only: web returns HTTP " + r.status() + " but the app build registers a deep link for " + url);
        }
        Finding f = FindingFactory.fromLink(r);
        String detail = f.severity() + ": " + f.title() + " | " + url + " | found at " + foundAt
                + " | evidence: " + f.evidence() + " | cause: " + RootCauseAnalyzer.forLink(r).cause();
        if (TestConfig.fails(f.severity())) Assert.fail(detail);
        Reporter.log(detail + " (not failing, fail.on=" + TestConfig.FAIL_ON + ")", true);
    }

    private org.example.model.Platform platform() {
        return session.mobile ? org.example.model.Platform.MOBILE_WEB : org.example.model.Platform.WEB;
    }

    private static String clean(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String u = raw.strip();
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        return u.startsWith("http://") || u.startsWith("https://") ? u : null;
    }

    private static String canonical(String url) {
        try {
            String h = URI.create(url).getHost();
            if (h == null) return "";
            h = h.toLowerCase();
            return h.startsWith("www.") ? h.substring(4) : h;
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String trim(String s) {
        return s.length() <= 60 ? s : s.substring(0, 60) + "...";
    }
}
