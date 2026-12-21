package org.example.selenium;

import org.example.analysis.ApiValidator;
import org.example.model.ApiCall;
import org.example.model.Finding;
import org.example.model.Platform;
import org.example.scan.HostScope;
import org.testng.Assert;
import org.testng.Reporter;
import org.testng.SkipException;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.List;
import java.util.stream.Collectors;

/** Validates every XHR/fetch request the page made: status, failures and response time. */
public class ApiTrafficTest extends BaseTest {
    private final ApiValidator validator = new ApiValidator(TestConfig.SLOW_MS, List.of());

    @DataProvider(name = "apiCalls")
    public Object[][] apiCalls() {
        return session.network.entries().values().stream()
                .filter(e -> e.url != null && (e.type.equals("XHR") || e.type.equals("Fetch")))
                .filter(e -> HostScope.allows(e.url, session.mobile ? Platform.MOBILE_WEB : Platform.WEB, TestConfig.TARGET_URL))
                .map(e -> new Object[]{e.method + " " + e.url + " (" + (e.timeMs < 0 ? "no timing" : e.timeMs + " ms") + ")", e})
                .toArray(Object[][]::new);
    }

    @Test(description = "Browser mode captured API traffic")
    public void apiTrafficWasCaptured() {
        Object[][] calls = apiCalls();
        if (calls.length == 0) throw new SkipException("The page made no XHR/fetch calls");
        for (Object[] row : calls) {
            NetworkLog.Entry e = (NetworkLog.Entry) row[1];
            Reporter.log("Captured " + row[0] + " -> " + (e.failure != null ? "FAILED " + e.failure : e.status) + " " + e.mime, true);
        }
    }

    @Test(dataProvider = "apiCalls", description = "API call succeeds quickly")
    public void apiCallIsHealthy(String label, NetworkLog.Entry e) {
        ApiCall call = new ApiCall(e.method, e.url, session.pageUrl, e.type, e.status, e.timeMs, e.mime, null, e.failure);
        List<Finding> findings = validator.validate(call, session.consoleErrors);
        List<Finding> blocking = findings.stream().filter(f -> TestConfig.fails(f.severity())).collect(Collectors.toList());
        findings.stream().filter(f -> !blocking.contains(f)).forEach(f ->
                Reporter.log(f.severity() + ": " + f.title() + " | " + label + " (not failing, fail.on=" + TestConfig.FAIL_ON + ")", true));
        if (blocking.isEmpty()) return;
        Assert.fail(blocking.stream().map(f -> f.severity() + ": " + f.title() + " | " + label
                + " | evidence: " + f.evidence() + " | called from: " + (e.initiator == null ? "unknown" : e.initiator)
                + " | cause: " + f.rootCause()).collect(Collectors.joining("\n")));
    }
}
