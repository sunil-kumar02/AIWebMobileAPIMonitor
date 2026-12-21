package org.example.scan;

import java.nio.file.Path;

/**
 * @param appDir directory (or file) with .apk / .ipa builds. Always used to learn which web URLs the app claims.
 * @param runApp whether the app build itself is analyzed and its endpoints probed
 */
public record ScanConfig(String url, int maxPages, int timeoutMs, long slowMs, int threads,
                         Path outDir, boolean useBrowser, Path rulesFile,
                         boolean runWeb, boolean runMobileWeb, Path appDir, boolean runApp) {
}
