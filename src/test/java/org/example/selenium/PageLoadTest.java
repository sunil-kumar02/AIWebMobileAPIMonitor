package org.example.selenium;

import org.example.model.Severity;
import org.testng.Assert;
import org.testng.Reporter;
import org.testng.annotations.Test;

import java.util.List;
import java.util.stream.Collectors;

public class PageLoadTest extends BaseTest {

    @Test(description = "Main document answers with a success status")
    public void pageOpensWithSuccessStatus() {
        Assert.assertTrue(session.mainStatus > 0, "No main document response was captured for " + TestConfig.TARGET_URL);
        Assert.assertTrue(session.mainStatus < 400, "Page " + session.pageUrl + " returned HTTP " + session.mainStatus
                + " (CRITICAL: the page cannot be used)");
    }

    @Test(description = "Page has a title")
    public void pageHasTitle() {
        Assert.assertFalse(session.title == null || session.title.isBlank(), "Page has no <title>: " + session.pageUrl);
    }

    @Test(description = "No JavaScript errors in the browser console")
    public void noJavaScriptErrors() {
        // "Failed to load resource" lines are network failures; the link and API tests report those with more detail.
        List<String> errors = session.consoleErrors.stream()
                .filter(m -> !m.contains("Failed to load resource")).collect(Collectors.toList());
        if (errors.isEmpty()) return;
        String text = errors.size() + " console error(s), first: " + errors.get(0);
        if (TestConfig.fails(Severity.LOW)) Assert.fail("LOW: " + text);
        Reporter.log("LOW (not failing, fail.on=" + TestConfig.FAIL_ON + "): " + text, true);
    }
}
