package org.example.selenium;

import org.testng.ITestContext;
import org.testng.SkipException;
import org.testng.annotations.BeforeClass;

/** Gives test classes access to the browser session opened by {@link SessionSetup}. */
public abstract class BaseTest implements HasDriver {
    protected BrowserSession session;

    @Override
    public org.openqa.selenium.WebDriver driver() {
        return session == null ? null : session.driver;
    }

    @Override
    public String shotKey() {
        return getClass().getSimpleName() + "-" + (session != null && session.mobile ? "mobile" : "desktop");
    }

    @BeforeClass(alwaysRun = true)
    public void bind(ITestContext ctx) {
        session = (BrowserSession) ctx.getAttribute(SessionKey.NAME);
        if (session == null) throw new SkipException("Browser session was not started (see SessionSetup errors)");
    }
}
