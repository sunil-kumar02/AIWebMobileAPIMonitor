package org.example.selenium;

import org.example.device.DeviceOptions;
import org.example.device.DeviceRunner;
import org.example.model.Finding;
import org.testng.Assert;
import org.testng.Reporter;
import org.testng.SkipException;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Installs the .apk on an Android emulator or phone, launches it, sends random UI events and fails on crashes,
 * ANRs, unreachable backends and the like. Uses a running device if there is one, otherwise starts an AVD.
 * Choose with -Ddevice.serial=emulator-5554 or -Ddevice.avd=Pixel.
 */
public class DeviceRunTest {
    private DeviceRunner.Output output;

    @BeforeClass
    public void runOnDevice() {
        String brand = org.example.scan.LinkExtractor.host(TestConfig.TARGET_URL).replaceFirst("^www\\.", "");
        DeviceOptions opts = new DeviceOptions(System.getProperty("device.serial"), System.getProperty("device.avd"),
                Integer.getInteger("device.monkey", 100), Integer.getInteger("device.settle.sec", 15), !TestConfig.HEADLESS);
        output = DeviceRunner.run(TestConfig.APP_PATH, opts, Path.of("target", "device-run"), brand);
        output.notes().forEach(n -> Reporter.log("Note: " + n, true));
        output.builds().forEach(b -> Reporter.log(b, true));
        if (output.builds().isEmpty()) throw new SkipException(String.join(" ", output.notes()));
    }

    @DataProvider(name = "deviceFindings")
    public Object[][] deviceFindings() {
        List<Object[]> rows = new ArrayList<>();
        if (output == null) return new Object[0][];
        for (Finding f : output.findings()) rows.add(new Object[]{f.title() + " | " + f.url(), f});
        return rows.toArray(new Object[0][]);
    }

    @Test(description = "App installed, launched and stayed up")
    public void appRunsOnDevice() {
        if (output == null) throw new SkipException("No device run");
        boolean failed = output.findings().stream().anyMatch(f ->
                f.severity() == org.example.model.Severity.CRITICAL || f.title().startsWith("Build cannot be installed"));
        Assert.assertFalse(failed, "The app did not install and start cleanly. See the findings below.");
    }

    @Test(dataProvider = "deviceFindings", description = "Device finding is below the failure threshold")
    public void deviceFinding(String label, Finding f) {
        String detail = f.severity() + ": " + label + " | evidence: " + f.evidence() + " | cause: " + f.rootCause()
                + " | fix: " + f.recommendation() + (f.screenshot() == null ? "" : " | screenshot: target/device-run/" + f.screenshot());
        if (TestConfig.fails(f.severity())) Assert.fail(detail);
        Reporter.log(detail + " (not failing, fail.on=" + TestConfig.FAIL_ON + ")", true);
    }
}
