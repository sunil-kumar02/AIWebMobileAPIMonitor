package org.example.selenium;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Appium session settings. Capabilities come from a JSON file in the same format Appium Inspector uses, so a
 * session saved there can be pasted straight in.
 *
 * <ul>
 *   <li>{@code -Dappium.url=http://127.0.0.1:4723} server address</li>
 *   <li>{@code -Dappium.caps=src/test/resources/appium/snapdeal-android.json} capabilities file</li>
 *   <li>{@code -Dcap.appium:avd=Pixel} overrides one capability (numbers and true/false are converted)</li>
 *   <li>{@code "${app.path}"} in the file becomes the first .apk found at {@code -Dapp.path}</li>
 * </ul>
 */
final class AppiumConfig {
    static final String SERVER = System.getProperty("appium.url", "http://127.0.0.1:4723");
    static final Path CAPS_FILE = Path.of(System.getProperty("appium.caps", "src/test/resources/appium/snapdeal-android.json"));
    static final List<String> TABS = List.of(System.getProperty("appium.tabs", "Home,Category,Hot Trends,My Cart,Profile").split("\\s*,\\s*"));

    private AppiumConfig() {
    }

    static Map<String, Object> capabilities() throws IOException {
        Map<String, Object> caps = new LinkedHashMap<>(new ObjectMapper().readValue(Files.readAllBytes(CAPS_FILE),
                new TypeReference<Map<String, Object>>() {
                }));
        for (Map.Entry<String, Object> e : caps.entrySet()) {
            if ("${app.path}".equals(e.getValue())) e.setValue(findApk().toAbsolutePath().toString());
        }
        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith("cap.")) caps.put(name.substring(4), convert(System.getProperty(name)));
        }
        return caps;
    }

    static String appPackage(Map<String, Object> caps) {
        return String.valueOf(caps.get("appium:appPackage"));
    }

    private static Path findApk() throws IOException {
        Path p = TestConfig.APP_PATH;
        if (Files.isRegularFile(p)) return p;
        if (Files.isDirectory(p)) {
            try (Stream<Path> s = Files.list(p)) {
                return s.filter(f -> f.getFileName().toString().toLowerCase().endsWith(".apk")).sorted().findFirst()
                        .orElseThrow(() -> new IOException("No .apk in " + p.toAbsolutePath()));
            }
        }
        throw new IOException("App build not found at " + p.toAbsolutePath() + " (set -Dapp.path=...)");
    }

    private static Object convert(String v) {
        if (v.equalsIgnoreCase("true") || v.equalsIgnoreCase("false")) return Boolean.parseBoolean(v);
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return v;
        }
    }
}
