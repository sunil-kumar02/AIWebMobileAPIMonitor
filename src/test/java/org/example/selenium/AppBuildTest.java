package org.example.selenium;

import org.example.model.Finding;
import org.example.scan.AppScanner;
import org.example.scan.LinkChecker;
import org.example.scan.ScanConfig;
import org.testng.Assert;
import org.testng.Reporter;
import org.testng.SkipException;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Static checks of the .apk/.ipa in the app folder. One test per finding. No Selenium browser is needed. */
public class AppBuildTest {
    private AppScanner.Output output;

    @BeforeClass
    public void scanBuild() throws Exception {
        if (!Files.exists(TestConfig.APP_PATH)) {
            throw new SkipException("No app build at " + TestConfig.APP_PATH.toAbsolutePath() + " (set -Dapp.path=...)");
        }
        ScanConfig cfg = new ScanConfig(TestConfig.TARGET_URL, 1, TestConfig.TIMEOUT_MS, TestConfig.SLOW_MS, 10,
                java.nio.file.Path.of("target/selenium-app"), false, null, false, false, TestConfig.APP_PATH, true, null);
        output = new AppScanner(new LinkChecker(TestConfig.TIMEOUT_MS), cfg).scan(TestConfig.APP_PATH);
        output.builds().forEach(b -> Reporter.log("Build: " + b, true));
        if (output.builds().isEmpty()) throw new SkipException("No .apk or .ipa found in " + TestConfig.APP_PATH);
    }

    @DataProvider(name = "appFindings")
    public Object[][] appFindings() {
        List<Object[]> rows = new ArrayList<>();
        if (output == null) return new Object[0][];
        for (Finding f : output.findings()) rows.add(new Object[]{f.title() + " | " + f.url(), f});
        return rows.toArray(new Object[0][]);
    }

    @Test(description = "Build was analysed")
    public void buildIsReadable() {
        if (output == null) throw new SkipException("No app build to analyse");
        Assert.assertFalse(output.builds().isEmpty(), "No build could be analysed");
    }

    @Test(dataProvider = "appFindings", description = "App finding is below the failure threshold")
    public void appFinding(String label, Finding f) {
        String detail = f.severity() + ": " + label + " | evidence: " + f.evidence() + " | where: " + f.locations()
                + " | cause: " + f.rootCause() + " | fix: " + f.recommendation();
        if (TestConfig.fails(f.severity())) Assert.fail(detail);
        Reporter.log(detail + " (not failing, fail.on=" + TestConfig.FAIL_ON + ")", true);
    }
}
