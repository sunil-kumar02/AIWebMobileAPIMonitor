package org.example.selenium;

import io.appium.java_client.android.AndroidDriver;
import org.openqa.selenium.MutableCapabilities;
import org.testng.ITestContext;
import org.testng.SkipException;
import org.testng.annotations.AfterTest;
import org.testng.annotations.BeforeTest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * Opens an Appium (UiAutomator2) session on an Android emulator or phone. Appium installs and starts the app and,
 * when the capabilities contain {@code appium:avd}, starts that emulator too (the Appium server needs ANDROID_HOME).
 */
public class AppiumSetup {
    static final String DRIVER = "appium-driver";
    static final String PACKAGE = "appium-package";

    @BeforeTest(alwaysRun = true)
    public void start(ITestContext ctx) throws Exception {
        requireServer();
        Map<String, Object> caps = AppiumConfig.capabilities();
        AndroidDriver driver = new AndroidDriver(URI.create(AppiumConfig.SERVER).toURL(), new MutableCapabilities(caps));
        ctx.setAttribute(DRIVER, driver);
        ctx.setAttribute(PACKAGE, AppiumConfig.appPackage(caps));
    }

    private static void requireServer() throws Exception {
        try {
            HttpResponse<String> r = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create(AppiumConfig.SERVER + "/status")).timeout(Duration.ofSeconds(4)).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 200) return;
        } catch (java.io.IOException e) {
            // Fall through to the skip below.
        }
        throw new SkipException("Appium server is not reachable at " + AppiumConfig.SERVER
                + ". Start it first (run `appium` in a terminal with ANDROID_HOME set), or pass -Dappium.url=...");
    }

    @AfterTest(alwaysRun = true)
    public void stop(ITestContext ctx) {
        Object d = ctx.getAttribute(DRIVER);
        if (d instanceof AndroidDriver a) a.quit();
    }
}
