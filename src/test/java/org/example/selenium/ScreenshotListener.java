package org.example.selenium;

import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.testng.ITestListener;
import org.testng.ITestResult;
import org.testng.Reporter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Saves one page screenshot per failing test class and device, to target/selenium-screenshots. */
public class ScreenshotListener implements ITestListener {
    private final Set<String> taken = ConcurrentHashMap.newKeySet();

    @Override
    public void onTestFailure(ITestResult result) {
        Object inst = result.getInstance();
        if (!(inst instanceof HasDriver t) || t.driver() == null) return;
        String key = t.shotKey();
        if (!taken.add(key)) return;
        try {
            Path dir = Path.of("target", "selenium-screenshots");
            Files.createDirectories(dir);
            byte[] png = ((TakesScreenshot) t.driver()).getScreenshotAs(OutputType.BYTES);
            Path file = dir.resolve(key + ".png");
            Files.write(file, png);
            Reporter.log("Screenshot: " + file.toAbsolutePath(), true);
        } catch (Exception e) {
            Reporter.log("Screenshot failed: " + e.getMessage(), true);
        }
    }
}
