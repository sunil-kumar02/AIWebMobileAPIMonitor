package org.example.model;

import java.util.List;

/**
 * @param locations where the problem comes from: link elements on pages, calling scripts, or files inside an app build
 * @param screenshot path relative to the report folder, or null
 * @param deviceScreenshot path relative to the report folder of the URL opened on the emulator/phone, or null
 */
public record Finding(Severity severity, String category, String title, String url, String sourcePage,
                      String evidence, String rootCause, String recommendation, Platform platform,
                      List<String> locations, String screenshot, String deviceScreenshot) {

    public Finding(Severity severity, String category, String title, String url, String sourcePage,
                   String evidence, String rootCause, String recommendation, Platform platform,
                   List<String> locations, String screenshot) {
        this(severity, category, title, url, sourcePage, evidence, rootCause, recommendation, platform, locations, screenshot, null);
    }

    public Finding(Severity severity, String category, String title, String url, String sourcePage,
                   String evidence, String rootCause, String recommendation) {
        this(severity, category, title, url, sourcePage, evidence, rootCause, recommendation, null, List.of(), null, null);
    }

    public Finding withPlatform(Platform p) {
        return new Finding(severity, category, title, url, sourcePage, evidence, rootCause, recommendation, p, locations, screenshot, deviceScreenshot);
    }

    public Finding withDetails(List<String> newLocations, String newScreenshot) {
        return new Finding(severity, category, title, url, sourcePage, evidence, rootCause, recommendation, platform,
                newLocations == null ? List.of() : newLocations, newScreenshot, deviceScreenshot);
    }

    public Finding withDeviceScreenshot(String path) {
        return new Finding(severity, category, title, url, sourcePage, evidence, rootCause, recommendation, platform, locations, screenshot, path);
    }
}
