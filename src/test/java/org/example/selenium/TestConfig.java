package org.example.selenium;

import org.example.model.Severity;

import java.nio.file.Path;

/** Settings for the Selenium suite. Override with -D flags (see pom.xml properties). */
final class TestConfig {
    static final String TARGET_URL = prop("target.url", "https://www.snapdeal.com");
    static final Path APP_PATH = Path.of(prop("app.path", "app"));
    static final long SLOW_MS = Long.parseLong(prop("slow.ms", "1500"));
    static final int MAX_LINKS = Integer.parseInt(prop("max.links", "300"));
    static final int TIMEOUT_MS = Integer.parseInt(prop("timeout.ms", "10000"));
    static final boolean HEADLESS = Boolean.parseBoolean(prop("headless", "true"));
    /** Tests fail for findings at this severity or worse. Lower ones pass and are only logged. */
    static final Severity FAIL_ON = Severity.valueOf(prop("fail.on", "MEDIUM").toUpperCase());

    private TestConfig() {
    }

    static boolean fails(Severity s) {
        return s.ordinal() <= FAIL_ON.ordinal();
    }

    private static String prop(String key, String def) {
        String v = System.getProperty(key);
        // Maven passes unset ${...} placeholders through literally; treat them as unset.
        return v == null || v.isBlank() || v.startsWith("${") ? def : v;
    }
}
