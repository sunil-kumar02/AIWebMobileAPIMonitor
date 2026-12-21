package org.example.selenium;

import org.example.model.Platform;
import org.example.scan.AppScanner;
import org.example.scan.HostScope;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.logging.LogEntry;
import org.openqa.selenium.logging.LogType;
import org.openqa.selenium.logging.LoggingPreferences;
import org.testng.ITestContext;
import org.testng.annotations.AfterTest;
import org.testng.annotations.BeforeTest;
import org.testng.annotations.Optional;
import org.testng.annotations.Parameters;

import java.nio.file.Files;
import java.time.Duration;
import java.util.Map;
import java.util.logging.Level;

/**
 * Starts Chrome once per <test> in the suite (desktop or mobile emulation), opens the target page and records
 * network traffic and console errors. Test classes then assert on what was captured.
 */
public class SessionSetup {
    private static final String MOBILE_UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";

    @BeforeTest(alwaysRun = true)
    @Parameters({"device"})
    public void start(ITestContext ctx, @Optional("desktop") String device) {
        boolean mobile = device.equalsIgnoreCase("mobile");
        ChromeOptions o = new ChromeOptions();
        if (TestConfig.HEADLESS) o.addArguments("--headless=new");
        o.addArguments("--disable-gpu", "--no-sandbox", "--disable-dev-shm-usage", "--window-size=1280,800");
        LoggingPreferences logs = new LoggingPreferences();
        logs.enable(LogType.PERFORMANCE, Level.ALL);
        logs.enable(LogType.BROWSER, Level.ALL);
        o.setCapability("goog:loggingPrefs", logs);
        o.setExperimentalOption("perfLoggingPrefs", Map.of("enableNetwork", true, "enablePage", false));
        if (mobile) {
            o.setExperimentalOption("mobileEmulation", Map.of(
                    "deviceMetrics", Map.of("width", 412, "height", 915, "pixelRatio", 2.625, "touch", true, "mobile", true),
                    "userAgent", MOBILE_UA));
        }

        WebDriver driver = new ChromeDriver(o);
        driver.manage().timeouts().pageLoadTimeout(Duration.ofMillis(TestConfig.TIMEOUT_MS * 3L));
        BrowserSession s = new BrowserSession(driver, mobile);
        ctx.setAttribute(SessionKey.NAME, s);

        // App deep links let the link tests treat "404 on web" as "maybe app-only" instead of broken.
        if (Files.exists(TestConfig.APP_PATH)) s.deepLinks = AppScanner.readDeepLinks(TestConfig.APP_PATH);

        driver.get(mobile ? HostScope.start(TestConfig.TARGET_URL, Platform.MOBILE_WEB) : TestConfig.TARGET_URL);
        s.pageUrl = driver.getCurrentUrl();
        s.title = driver.getTitle();
        settle(s);
        for (NetworkLog.Entry e : s.network.entries().values()) {
            if (e.type.equals("Document") && e.status > 0) {
                s.mainStatus = e.status;
                break;
            }
        }
    }

    /** Waits until the page reports complete and no new network events arrive and no API call is still in flight for ~1.5 s (max ~12 s). */
    private static void settle(BrowserSession s) {
        WebDriver d = s.driver;
        long deadline = System.currentTimeMillis() + 12_000;
        int quiet = 0;
        while (System.currentTimeMillis() < deadline && quiet < 3) {
            boolean ready = "complete".equals(((JavascriptExecutor) d).executeScript("return document.readyState"));
            int n = s.network.drain(d);
            quiet = ready && n == 0 && s.network.inFlight() == 0 ? quiet + 1 : 0;
            sleep(500);
        }
        for (LogEntry le : d.manage().logs().get(LogType.BROWSER)) {
            if (le.getLevel().intValue() >= Level.SEVERE.intValue()) s.consoleErrors.add(le.getMessage());
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @AfterTest(alwaysRun = true)
    public void stop(ITestContext ctx) {
        Object s = ctx.getAttribute(SessionKey.NAME);
        if (s instanceof BrowserSession b) b.driver.quit();
    }
}
