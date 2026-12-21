package org.example.selenium;

import io.appium.java_client.AppiumBy;
import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.appmanagement.ApplicationState;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.logging.LogEntry;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.testng.Assert;
import org.testng.ITestContext;
import org.testng.SkipException;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/** Smoke test of the app running on the emulator through Appium: it starts, shows its tabs, opens them, does not crash. */
public class AppiumAppTest implements HasDriver {
    private AndroidDriver driver;
    private String pkg;
    private static final List<String> DIALOG_TEXT = List.of("keeps stopping", "isn't responding", "has stopped");
    /** Apps whose error dialogs come from the test tooling or the emulator, not from the app under test. */
    private static final List<String> HELPER_APPS = List.of("Appium", "UiAutomator", "io.appium", "System UI", "Pixel Launcher");

    @BeforeClass(alwaysRun = true)
    public void bind(ITestContext ctx) {
        driver = (AndroidDriver) ctx.getAttribute(AppiumSetup.DRIVER);
        pkg = (String) ctx.getAttribute(AppiumSetup.PACKAGE);
        if (driver == null) throw new SkipException("No Appium session (see AppiumSetup)");
    }

    @Override
    public org.openqa.selenium.WebDriver driver() {
        return driver;
    }

    @Override
    public String shotKey() {
        return "AppiumAppTest-android";
    }

    @DataProvider(name = "tabs")
    public Object[][] tabs() {
        return AppiumConfig.TABS.stream().map(t -> new Object[]{t}).toArray(Object[][]::new);
    }

    @Test(priority = 1, description = "App is running in the foreground after launch")
    public void appIsInForeground() {
        assertNoDialog();
        ApplicationState state = driver.queryAppState(pkg);
        Assert.assertEquals(state, ApplicationState.RUNNING_IN_FOREGROUND, "CRITICAL: " + pkg + " is " + state + " after launch");
        screenshot("launch");
    }

    @Test(priority = 2, description = "No crash or not-responding dialog is showing")
    public void noCrashDialog() {
        assertNoDialog();
    }

    @Test(priority = 3, dataProvider = "tabs", description = "Expected tab is visible on the home screen")
    public void tabIsVisible(String tab) {
        assertNoDialog();
        Assert.assertFalse(find(tab, 20).isEmpty(), "MEDIUM: tab \"" + tab + "\" is not visible on the home screen");
    }

    @Test(priority = 4, dataProvider = "tabs", description = "Tab opens without crashing the app")
    public void tabOpens(String tab) throws Exception {
        List<WebElement> els = find(tab, 5);
        if (els.isEmpty()) throw new SkipException("Tab \"" + tab + "\" not found");
        els.get(0).click();
        Thread.sleep(2500);
        assertNoDialog();
        Assert.assertEquals(driver.queryAppState(pkg), ApplicationState.RUNNING_IN_FOREGROUND,
                "HIGH: app left the foreground after opening \"" + tab + "\" (crash or exit)");
        screenshot("tab-" + tab.replaceAll("[^A-Za-z0-9]+", "-"));
    }

    @Test(priority = 5, description = "No crash in logcat")
    public void noCrashInLogcat() {
        List<LogEntry> entries;
        try {
            entries = driver.manage().logs().get("logcat").getAll();
        } catch (RuntimeException e) {
            throw new SkipException("logcat not available through this Appium session: " + e.getMessage());
        }
        for (int i = 0; i < entries.size(); i++) {
            if (!entries.get(i).getMessage().contains("FATAL EXCEPTION")) continue;
            StringBuilder block = new StringBuilder();
            for (int j = i; j < Math.min(entries.size(), i + 8); j++) block.append(entries.get(j).getMessage()).append('\n');
            if (block.toString().contains(pkg)) Assert.fail("HIGH: app crashed:\n" + block);
        }
    }

    /**
     * Fails if a crash or not-responding dialog is shown for the app under test. Dialogs from the test tooling
     * (for example "Appium Settings isn't responding" on a slow emulator) are dismissed with "Wait" and logged.
     */
    private void assertNoDialog() {
        for (int attempt = 0; attempt < 3; attempt++) {
            String title = dialogTitle();
            if (title == null) return;
            if (HELPER_APPS.stream().noneMatch(title::contains)) {
                Assert.fail("HIGH: Android is showing an error dialog for the app: \"" + title + "\"");
            }
            org.testng.Reporter.log("Dismissed a tooling dialog (not the app under test): \"" + title + "\"", true);
            List<WebElement> wait = driver.findElements(AppiumBy.androidUIAutomator("new UiSelector().text(\"Wait\")"));
            if (wait.isEmpty()) return;
            wait.get(0).click();
            sleep(2000);
        }
    }

    private String dialogTitle() {
        for (String t : DIALOG_TEXT) {
            String q = "new UiSelector().textContains(\"" + t.replace("\"", "\\\"") + "\")";
            List<WebElement> els = driver.findElements(AppiumBy.androidUIAutomator(q));
            if (!els.isEmpty()) return els.get(0).getText();
        }
        return null;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private List<WebElement> find(String text, int waitSec) {
        String t = text.replace("\\", "\\\\").replace("\"", "\\\"");
        String selector = "new UiSelector().textContains(\"" + t + "\")";
        String byDesc = "new UiSelector().descriptionContains(\"" + t + "\")";
        try {
            return new WebDriverWait(driver, Duration.ofSeconds(waitSec)).until(d -> {
                List<WebElement> a = d.findElements(AppiumBy.androidUIAutomator(selector));
                return !a.isEmpty() ? a : (d.findElements(AppiumBy.androidUIAutomator(byDesc)).isEmpty() ? null
                        : d.findElements(AppiumBy.androidUIAutomator(byDesc)));
            });
        } catch (org.openqa.selenium.TimeoutException e) {
            return List.of();
        }
    }

    private void screenshot(String name) {
        try {
            Path dir = Path.of("target", "appium-screenshots");
            Files.createDirectories(dir);
            Files.write(dir.resolve(name + ".png"), driver.getScreenshotAs(org.openqa.selenium.OutputType.BYTES));
        } catch (Exception ignored) {
            // A missing screenshot should not fail a test.
        }
    }
}
