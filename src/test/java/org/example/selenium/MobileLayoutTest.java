package org.example.selenium;

import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.testng.Assert;
import org.testng.SkipException;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

public class MobileLayoutTest extends BaseTest {

    @BeforeClass(dependsOnMethods = "bind")
    public void onlyOnMobile() {
        if (!session.mobile) throw new SkipException("Mobile layout checks run only in the mobile-web <test>");
    }

    @Test(description = "Page declares a viewport so phones do not render the desktop layout")
    public void viewportMetaPresent() {
        Assert.assertFalse(session.driver.findElements(By.cssSelector("meta[name=viewport]")).isEmpty(),
                "MEDIUM: no <meta name=\"viewport\"> on " + session.pageUrl);
    }

    @Test(description = "Page does not scroll sideways on a phone")
    public void noHorizontalScroll() {
        Object r = ((JavascriptExecutor) session.driver).executeScript(
                "return [document.documentElement.scrollWidth, window.innerWidth];");
        java.util.List<?> v = (java.util.List<?>) r;
        long scrollWidth = ((Number) v.get(0)).longValue(), width = ((Number) v.get(1)).longValue();
        Assert.assertTrue(scrollWidth <= width + 1,
                "Content is " + scrollWidth + "px wide in a " + width + "px viewport: something overflows horizontally");
    }
}
