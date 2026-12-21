package org.example.device;

import org.example.analysis.FindingFactory;
import org.example.model.ApiCall;
import org.example.model.Finding;
import org.example.model.Platform;
import org.example.model.LinkResult;
import org.example.model.Severity;
import org.example.scan.AppDeepLinks;
import org.example.scan.AppScanner;
import org.example.scan.HostScope;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Installs the Android build on an emulator or phone, launches it, exercises it with random UI events, and reports
 * crashes, ANRs, slow start-up, error dialogs and failed network connections. Network use is observed through a
 * recording proxy, so HTTPS content is never decrypted.
 *
 * <p>Safety: an app is only uninstalled when this runner started the emulator itself. On devices and emulators you
 * already had running, the app stays installed and the previous proxy setting is restored.
 */
public final class DeviceRunner {
    public record Output(List<Finding> findings, List<String> builds, List<String> notes, List<ApiCall> apiCalls) {
    }

    private static final Pattern PROCESS_LINE = Pattern.compile("Process: ([\\w.]+)");
    private static final long SLOW_START_MS = 5000;
    private static final List<String> CRASH_DIALOG = List.of("keeps stopping", "isn't responding", "has stopped", "Unfortunately");
    private static final List<String> ERROR_SCREEN = List.of("Something went wrong", "Oops");

    private final Adb adb;
    private final DeviceOptions opts;
    private final Path outDir;
    private final String brandHost;
    private final List<Finding> findings = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();
    private final List<String> builds = new ArrayList<>();
    private final List<ApiCall> apiCalls = new ArrayList<>();
    private String serial;
    private String pkg;
    private int shots;

    private DeviceRunner(Adb adb, DeviceOptions opts, Path outDir, String brandHost) {
        this.adb = adb;
        this.opts = opts;
        this.outDir = outDir;
        this.brandHost = brandHost;
    }

    /** @param brandHost registrable host of the product (e.g. snapdeal.com), used to rate failed connections */
    public static Output run(Path apkOrDir, DeviceOptions opts, Path outDir, String brandHost) {
        var adb = Adb.locate();
        if (adb.isEmpty()) {
            return new Output(List.of(), List.of(), List.of("Device section skipped: Android SDK not found. Set ANDROID_HOME to the folder that contains platform-tools."), List.of());
        }
        DeviceRunner r = new DeviceRunner(adb.get(), opts, outDir, brandHost);
        try {
            r.execute(apkOrDir);
        } catch (Exception e) {
            r.notes.add("Device run stopped: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        return new Output(r.findings, r.builds, r.notes, r.apiCalls);
    }

    /**
     * Opens each URL on an already running emulator or phone and screenshots what appears, so a failing link can be seen
     * the way a user would see it. Nothing is installed and no emulator is started. Returns report-relative screenshot
     * paths by URL; URLs that could not be shot are left out.
     */
    public static Map<String, String> openUrls(DeviceOptions opts, Path outDir, List<String> urls, List<String> notes) {
        Map<String, String> shots = new LinkedHashMap<>();
        if (urls.isEmpty()) return shots;
        var adb = Adb.locate();
        if (adb.isEmpty()) return shots;
        DeviceRunner r = new DeviceRunner(adb.get(), opts, outDir, "");
        r.serial = opts.serial() != null ? opts.serial() : r.firstOnlineDevice();
        if (r.serial == null) {
            notes.add("Device screenshots of failing URLs skipped: no emulator or phone is running.");
            return shots;
        }
        for (String url : urls) {
            if (!(url.startsWith("http://") || url.startsWith("https://"))) continue;
            // The device shell parses the command again, so keep the URL inside single quotes.
            String quoted = "'" + url.replace("'", "%27") + "'";
            Adb.Result res = adb.get().run(r.serial, 30, "shell", "am start -W -a android.intent.action.VIEW -d " + quoted);
            if (!res.ok()) continue;
            try {
                Thread.sleep(9000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            String shot = r.screenshot("url");
            if (shot != null) shots.put(url, shot);
            adb.get().run(r.serial, 10, "shell", "input keyevent KEYCODE_HOME");
        }
        notes.add("Opened " + shots.size() + " failing URL(s) on " + r.serial + " and saved screenshots (the device shows what a user sees, so a 404 page or a redirect is visible).");
        return shots;
    }

    private void execute(Path apkOrDir) throws Exception {
        Path apk = findApk(apkOrDir);
        if (apk == null) {
            notes.add("Device section skipped: no .apk in " + apkOrDir.toAbsolutePath() + " (iOS builds cannot run on Android emulators).");
            return;
        }
        AppScanner.ApkInfo info = AppScanner.apkInfo(apk);
        pkg = info.packageName();
        if (!pkg.matches("[A-Za-z0-9_.]+")) throw new IllegalStateException("Unexpected package name in manifest: " + pkg);
        String name = apk.getFileName().toString();

        Process emulatorProcess = null;
        boolean startedByUs = false;
        String previousProxy = null;
        RecordingProxy proxy = null;
        try {
            serial = opts.serial() != null ? opts.serial() : firstOnlineDevice();
            if (serial == null) {
                emulatorProcess = startEmulator();
                startedByUs = true;
            }
            String model = prop("ro.product.model"), sdk = prop("ro.build.version.sdk"), abis = prop("ro.product.cpu.abilist");
            boolean emulator = serial.startsWith("emulator-");
            StringBuilder line = new StringBuilder("**Device run** ").append(name).append(" on ").append(model).append(" (")
                    .append(serial).append(", API ").append(sdk).append(", ").append(abis).append(")");

            if (!install(apk, name, info, sdk, abis)) {
                builds.add(line.append("; install failed").toString());
                return;
            }

            if (emulator) {
                proxy = new RecordingProxy();
                previousProxy = sh("settings get global http_proxy").strip();
                sh("settings put global http_proxy 10.0.2.2:" + proxy.port());
            } else {
                notes.add("Network capture needs an emulator (it reaches the host at 10.0.2.2). Connected phone: crash, ANR and start-up checks only.");
            }

            sh("logcat -c");
            long startMs = launch(name);
            sleep(opts.settleSec() * 1000L);
            String alive = sh("pidof " + pkg).strip();
            String launchShot = screenshot("launch");
            if (alive.isEmpty()) {
                add(Severity.CRITICAL, "App is not running after launch", name,
                        "No process for " + pkg + " " + opts.settleSec() + " s after launch",
                        "The app crashed or exited right after start.",
                        "Read the crash details below or run `adb logcat` while launching.", launchShot, List.of());
            }
            analyzeLogcat(name, "during launch", Severity.CRITICAL, launchShot);
            analyzeScreen(name, launchShot);

            String monkeyNote = "";
            if (opts.monkeyEvents() > 0 && !alive.isEmpty()) {
                sh("logcat -c");
                Adb.Result m = adb.run(serial, 60 + opts.monkeyEvents() / 2,
                        "shell", "monkey", "-p", pkg, "--throttle", "250", "--pct-syskeys", "0", "-s", "7", "-v", String.valueOf(opts.monkeyEvents()));
                monkeyNote = ", " + opts.monkeyEvents() + " random UI events";
                String after = screenshot("after-monkey");
                analyzeLogcat(name, "while using the app (random UI events)", Severity.HIGH, after);
                if (m.out().contains("** Monkey aborted") && !hasFinding("crash")) {
                    add(Severity.HIGH, "Random UI test aborted", name, firstLines(m.out(), "** Monkey aborted", 2),
                            "The app crashed or hung while handling input.", "Reproduce by tapping through the app and read logcat.", after, List.of());
                }
            }

            String pagesNote = "";
            if (!alive.isEmpty()) {
                if (opts.tourTaps() > 0) pagesNote += ", " + tour(name, opts.tourTaps());
                if (opts.deepLinks() > 0) pagesNote += ", " + checkDeepLinks(name, apk, opts.deepLinks());
            }

            if (startMs > SLOW_START_MS) {
                add(Severity.MEDIUM, "Slow cold start", name, "Launch took " + startMs + " ms (limit " + SLOW_START_MS + " ms)"
                                + (serial.startsWith("emulator-") ? ". Measured on an emulator, which is slower than a phone (ARM translation makes it slower still): confirm on a real device" : ""),
                        "Heavy work on the main thread, large initial network calls or splash screens that wait for them.",
                        "Profile start-up, defer non-essential initialisation and load the first screen from cache.", launchShot, List.of());
            }
            line.append("; started in ").append(startMs).append(" ms").append(monkeyNote).append(pagesNote);
            if (launchShot != null) line.append("; screenshot ").append(launchShot);
            if (proxy != null) line.append("; ").append(networkFindings(name, proxy));
            builds.add(line.toString());
        } finally {
            if (proxy != null) {
                String restore = previousProxy == null || previousProxy.equals("null") || previousProxy.isBlank() ? ":0" : previousProxy;
                sh("settings put global http_proxy " + restore);
                if (restore.equals(":0")) sh("settings delete global http_proxy");
                proxy.close();
            }
            if (startedByUs) {
                if (pkg != null) sh("pm uninstall " + pkg);
                adb.run(serial, 20, "emu", "kill");
                if (emulatorProcess != null && !emulatorProcess.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) {
                    emulatorProcess.destroyForcibly();
                }
            } else if (serial != null) {
                notes.add("The app was left installed on " + serial + ".");
            }
        }
    }

    // ---- device selection ------------------------------------------------------------------------------------

    private String firstOnlineDevice() {
        for (String l : adb.run(null, 15, "devices").out().split("\\R")) {
            String[] p = l.split("\\s+");
            if (p.length == 2 && p[1].equals("device")) return p[0];
        }
        return null;
    }

    private Process startEmulator() throws Exception {
        if (!adb.hasEmulator()) throw new IllegalStateException("No device is connected and the emulator binary was not found");
        String avd = opts.avd();
        if (avd == null) {
            String list = new String(new ProcessBuilder(adb.emulatorBinary().toString(), "-list-avds").start().getInputStream().readAllBytes());
            avd = list.lines().map(String::strip).filter(s -> !s.isEmpty() && !s.contains("|") && !s.contains(" ")).findFirst().orElse(null);
        }
        if (avd == null) throw new IllegalStateException("No device is connected and no emulator image (AVD) exists. Create one in Android Studio.");
        List<String> cmd = new ArrayList<>(List.of(adb.emulatorBinary().toString(), "-avd", avd, "-no-audio", "-no-boot-anim", "-no-snapshot-save"));
        if (!opts.showWindow()) {
            cmd.add("-no-window");
            cmd.addAll(List.of("-gpu", "swiftshader_indirect"));
        }
        notes.add("Started emulator '" + avd + "' for this run" + (opts.showWindow() ? "" : " (headless)") + ". It is shut down afterwards.");
        Process p = adb.startDetached(cmd);
        long deadline = System.currentTimeMillis() + 300_000;
        while (System.currentTimeMillis() < deadline) {
            sleep(4000);
            if (!p.isAlive()) throw new IllegalStateException("Emulator '" + avd + "' exited while starting");
            String s = firstOnlineDevice();
            if (s != null && s.startsWith("emulator-")) {
                serial = s;
                if (prop("sys.boot_completed").equals("1")) return p;
            }
        }
        p.destroyForcibly();
        throw new IllegalStateException("Emulator '" + avd + "' did not finish booting in 5 minutes");
    }

    // ---- install / launch ---------------------------------------------------------------------------------------

    private boolean install(Path apk, String name, AppScanner.ApkInfo info, String sdk, String abis) {
        Adb.Result r = adb.run(serial, 180, "install", "-r", "-g", apk.toString());
        if (r.out().contains("Success")) return true;
        Matcher m = Pattern.compile("(INSTALL_[A-Z_]+|INSTALL_FAILED[A-Z_]*)").matcher(r.out());
        String code = m.find() ? m.group(1) : "UNKNOWN";
        String cause, fix;
        switch (code) {
            case "INSTALL_FAILED_NO_MATCHING_ABIS" -> {
                cause = "The build ships native code for " + info.abis() + " but the device runs " + abis + ".";
                fix = "Use an emulator image or phone with a matching CPU (arm64 builds need an arm64 device, or an Android 11+ x86 image with ARM translation), or ship an x86_64/universal build.";
            }
            case "INSTALL_FAILED_OLDER_SDK" -> {
                cause = "The build needs Android API " + info.minSdk() + " or newer, but the device is on API " + sdk + ".";
                fix = "Start an emulator with a newer system image or lower minSdkVersion.";
            }
            case "INSTALL_FAILED_VERSION_DOWNGRADE" -> {
                cause = "A newer version of the app is already installed.";
                fix = "Uninstall it first: adb uninstall " + pkg;
            }
            case "INSTALL_FAILED_UPDATE_INCOMPATIBLE", "INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES" -> {
                cause = "The installed copy was signed with a different key than this build.";
                fix = "Uninstall the existing app first: adb uninstall " + pkg;
            }
            case "INSTALL_FAILED_INSUFFICIENT_STORAGE" -> {
                cause = "The device has no free storage.";
                fix = "Wipe or enlarge the emulator's data partition.";
            }
            case "INSTALL_FAILED_DEPRECATED_SDK_VERSION" -> {
                cause = "The build targets an API level that this Android version no longer accepts.";
                fix = "Raise targetSdkVersion and rebuild.";
            }
            default -> {
                cause = "The package manager refused the build.";
                fix = "Run `adb install -r -g <apk>` and read the full error.";
            }
        }
        add(Severity.HIGH, "Build cannot be installed: " + code, name, firstLines(r.out(), "Failure", 2), cause, fix, null, List.of());
        return false;
    }

    private long launch(String name) {
        String comp = "";
        for (String l : sh("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER " + pkg).split("\\R")) {
            if (l.contains("/")) comp = l.strip();
        }
        if (comp.isEmpty()) {
            add(Severity.HIGH, "No launcher activity", name, "The package declares no activity the launcher can start",
                    "The manifest has no MAIN/LAUNCHER intent filter, so the app cannot be opened from the home screen.",
                    "Add an activity with the MAIN action and LAUNCHER category.", null, List.of());
            return 0;
        }
        String out = sh("am start -W -n " + comp);
        Matcher m = Pattern.compile("TotalTime: (\\d+)").matcher(out);
        if (!m.find()) {
            add(Severity.CRITICAL, "App could not be started", name, firstLines(out, "Error", 2),
                    "The launcher activity failed to start.", "Check logcat for the exception thrown in the activity's startup.", null, List.of());
            return 0;
        }
        return Long.parseLong(m.group(1));
    }


    /** One request the app made, as seen by the proxy. HTTPS is tunnelled, so only its connection result is known. */
    private ApiCall toApiCall(RecordingProxy.Hit h) {
        String failure = h.ok() ? null : h.errorType() + (h.error() == null ? "" : ": " + h.error());
        if (h.tunnel() || h.url() == null || !h.url().contains(" ")) {
            String url = "https://" + h.host() + (h.port() == 443 ? "" : ":" + h.port());
            return new ApiCall("CONNECT", url, pkg, "HTTPS tunnel (status not visible)", 0, h.connectMs(), null, null, failure, Platform.DEVICE, "App " + pkg);
        }
        String method = h.url().substring(0, h.url().indexOf(' '));
        return new ApiCall(method, h.url().substring(h.url().indexOf(' ') + 1), pkg, "HTTP", h.status(), h.connectMs(), null, null, failure,
                Platform.DEVICE, "App " + pkg);
    }

    // ---- deep links and screens --------------------------------------------------------------------------------

    private static final List<String> ERROR_TEXT = List.of("something went wrong", "oops", "not found", "404", "couldn't load",
            "could not load", "no internet", "try again", "unable to load", "page you are looking for");
    private static final Pattern SAFE_URL = Pattern.compile("https?://[A-Za-z0-9._~:/?#@!$&()*+,;=%-]+");
    private static final List<String> DO_NOT_TAP = List.of("buy", "pay", "place order", "logout", "log out", "sign out", "delete",
            "remove", "clear", "call", "share", "install", "update", "rate", "uninstall");

    /** Sample URLs for the app links in the manifest, limited to the production hosts in scope. */
    private List<String> deepLinkUrls(Path apk, int limit) {
        java.util.Set<String> urls = new java.util.LinkedHashSet<>();
        for (AppDeepLinks.Rule r : AppScanner.readDeepLinks(apk)) {
            List<String> hosts = r.hosts().stream().filter(x -> HostScope.allowsHost(x, Platform.APP, brandHost)).sorted().toList();
            if (hosts.isEmpty()) continue;
            String host = hosts.contains("www." + brandHost) ? "www." + brandHost : hosts.get(0);
            for (String path : r.exact()) urls.add("https://" + host + path);
            for (String path : r.prefixes()) urls.add("https://" + host + path);
        }
        return urls.stream().filter(u -> SAFE_URL.matcher(u).matches()).limit(limit).toList();
    }

    /** Opens each deep link on the device and checks the app took it, did not crash and did not show an error. */
    private String checkDeepLinks(String name, Path apk, int limit) {
        List<String> urls = deepLinkUrls(apk, limit);
        int bad = 0;
        for (String url : urls) {
            sh("input keyevent KEYCODE_HOME");
            sh("logcat -c");
            String out = sh("am start -W -a android.intent.action.VIEW -p " + pkg + " -d '" + url + "'");
            String where = "Deep link from the app manifest, opened on " + serial;
            if (out.contains("Error") || out.contains("unable to resolve") || !out.contains("Status: ok")) {
                deepFinding(Severity.HIGH, "Deep link is not handled by the app", url, firstLines(out, "Error", 2).isBlank() ? out.strip() : firstLines(out, "Error", 2),
                        "The manifest declares this link, but Android could not start an activity for it.",
                        "Check the intent filter (host, path, autoVerify) and the activity that should receive it.", screenshot("deeplink"), where);
                bad++;
                continue;
            }
            sleep(5000);
            String shot = screenshot("deeplink");
            String top = sh("dumpsys activity activities").lines().filter(l -> l.contains("topResumedActivity")).findFirst().orElse("").strip();
            if (!top.contains(pkg)) {
                deepFinding(Severity.HIGH, "Deep link did not stay in the app", url, "Foreground after opening: " + (top.isEmpty() ? "unknown" : top),
                        "The app crashed, exited, or the link was handed to another app such as the browser.",
                        "Check logcat for a crash and confirm autoVerify and assetlinks.json for this host.", shot, where);
                bad++;
            }
            int before = findings.size();
            analyzeLogcat(name, "after opening deep link " + url, Severity.HIGH, shot);
            boolean crashed = findings.size() > before;
            String hit = screenTexts().stream().filter(t -> ERROR_TEXT.stream().anyMatch(k -> t.toLowerCase(Locale.ROOT).contains(k))).findFirst().orElse(null);
            if (hit != null) {
                deepFinding(Severity.MEDIUM, "Deep link opens an error screen", url, "Screen text: \"" + hit + "\"",
                        "The app received the link but could not show the page, often because its backend call failed or the id does not exist.",
                        "Open the link by hand (see the command below), read logcat and fix the failing API call or add an empty/error state.", shot, where);
                bad++;
            } else if (crashed) {
                bad++;
            }
        }
        sh("input keyevent KEYCODE_HOME");
        return "deep links opened " + urls.size() + " (" + bad + " with problems)";
    }

    private void deepFinding(Severity s, String title, String url, String evidence, String cause, String fix, String shot, String where) {
        findings.add(new Finding(s, "DEEPLINK", title, url, url, evidence, cause, fix).withDetails(List.of(where), shot));
    }

    private List<String> screenTexts() {
        sh("uiautomator dump /sdcard/wh-ui.xml");
        String xml = sh("cat /sdcard/wh-ui.xml");
        sh("rm /sdcard/wh-ui.xml");
        Matcher m = Pattern.compile("text=\"([^\"]*)\"").matcher(xml);
        List<String> texts = new ArrayList<>();
        while (m.find()) if (!m.group(1).isBlank()) texts.add(m.group(1));
        return texts;
    }

    /** Taps the clickable elements of the app's first screen one by one and checks each resulting page. */
    private String tour(String name, int taps) {
        sh("input keyevent KEYCODE_HOME");
        launch(name);
        sleep(4000);
        sh("uiautomator dump /sdcard/wh-ui.xml");
        String xml = sh("cat /sdcard/wh-ui.xml");
        sh("rm /sdcard/wh-ui.xml");
        List<int[]> targets = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        Matcher n = Pattern.compile("<node [^>]*>").matcher(xml);
        while (n.find() && targets.size() < taps) {
            String node = n.group();
            if (!node.contains("clickable=\"true\"")) continue;
            Matcher b = Pattern.compile("bounds=\"\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]\"").matcher(node);
            if (!b.find()) continue;
            int x1 = Integer.parseInt(b.group(1)), y1 = Integer.parseInt(b.group(2)), x2 = Integer.parseInt(b.group(3)), y2 = Integer.parseInt(b.group(4));
            if (x2 - x1 < 40 || y2 - y1 < 40 || y1 < 100) continue;
            String label = attr(node, "text");
            if (label.isBlank()) label = attr(node, "content-desc");
            if (label.isBlank()) label = attr(node, "resource-id");
            String low = label.toLowerCase(Locale.ROOT);
            if (DO_NOT_TAP.stream().anyMatch(low::contains) || labels.contains(label)) continue;
            labels.add(label);
            targets.add(new int[]{(x1 + x2) / 2, (y1 + y2) / 2});
        }
        int bad = 0;
        for (int i = 0; i < targets.size(); i++) {
            String label = labels.get(i).isBlank() ? "(unlabelled element)" : labels.get(i);
            sh("logcat -c");
            sh("input tap " + targets.get(i)[0] + " " + targets.get(i)[1]);
            sleep(3500);
            String shot = screenshot("tour");
            String top = sh("dumpsys activity activities").lines().filter(l -> l.contains("topResumedActivity")).findFirst().orElse("");
            String where = "Tapped \"" + label + "\" on the app's first screen";
            int before = findings.size();
            analyzeLogcat(name, "after tapping \"" + label + "\"", Severity.HIGH, shot);
            String hit = screenTexts().stream().filter(t -> ERROR_TEXT.stream().anyMatch(k -> t.toLowerCase(Locale.ROOT).contains(k))).findFirst().orElse(null);
            if (findings.size() > before) {
                bad++;
            } else if (!top.contains(pkg)) {
                deepFinding(Severity.MEDIUM, "Tapping an element left the app", name, "Tapped \"" + label + "\"; foreground became " + top.strip(),
                        "The element opens another app or the app closed.", "Check whether leaving the app is intended for this element.", shot, where);
                bad++;
            } else if (hit != null) {
                deepFinding(Severity.MEDIUM, "Page opened from the app shows an error", name, "Tapped \"" + label + "\"; screen text: \"" + hit + "\"",
                        "The page could not load its data, often because a backend call failed.", "Check the API calls for this page and add an error/retry state.", shot, where);
                bad++;
            }
            sh("input keyevent KEYCODE_BACK");
            sleep(1200);
            if (!sh("dumpsys activity activities").lines().filter(l -> l.contains("topResumedActivity")).findFirst().orElse("").contains(pkg)) {
                launch(name);
                sleep(3000);
            }
        }
        return "tapped " + targets.size() + " element(s) on the first screen (" + bad + " with problems)";
    }

    private static String attr(String node, String name) {
        Matcher m = Pattern.compile(" " + Pattern.quote(name) + "=\"([^\"]*)\"").matcher(node);
        return m.find() ? m.group(1) : "";
    }

    // ---- analysis ---------------------------------------------------------------------------------------------

    private void analyzeLogcat(String name, String phase, Severity crashSeverity, String shot) {
        String log = sh("logcat -d -v threadtime");
        String[] lines = log.split("\\R");
        Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (l.contains("FATAL EXCEPTION")) {
                StringBuilder block = new StringBuilder();
                boolean ours = false;
                for (int j = i + 1; j < Math.min(lines.length, i + 14); j++) {
                    String body = lines[j].replaceFirst("^.*AndroidRuntime\\s*:\\s?", "");
                    block.append(body).append('\n');
                    Matcher pm = PROCESS_LINE.matcher(body);
                    if (pm.find() && pm.group(1).equals(pkg)) ours = true;
                }
                if (ours && seen.add(block.toString().lines().skip(1).findFirst().orElse(""))) {
                    List<String> stack = block.toString().lines().skip(1).limit(8).toList();
                    add(crashSeverity, "App crashed " + phase, name, stack.isEmpty() ? "FATAL EXCEPTION" : stack.get(0).strip(),
                            "An unhandled exception killed the app process.",
                            "Fix the exception shown in the stack trace. The top frame inside the app's own package is the place to start.",
                            shot, stack);
                }
            } else if (l.contains("ANR in " + pkg)) {
                add(Severity.HIGH, "App not responding (ANR) " + phase, name, l.strip().replaceFirst("^.*ActivityManager\\s*:\\s?", ""),
                        "The main thread was blocked for more than 5 seconds.",
                        "Move disk, network and heavy computation off the main thread. The ANR trace lists what it was doing.", shot, List.of());
            } else if (l.contains("Fatal signal") && l.contains(pkg)) {
                add(crashSeverity, "Native crash " + phase, name, l.strip().replaceFirst("^.*DEBUG\\s*:\\s?", ""),
                        "A native library (C/C++) crashed the process.",
                        "Symbolicate the tombstone with ndk-stack and fix the native code or the library version.", shot, List.of());
            }
        }
    }

    private void analyzeScreen(String name, String shot) {
        sh("uiautomator dump /sdcard/wh-ui.xml");
        String xml = sh("cat /sdcard/wh-ui.xml");
        sh("rm /sdcard/wh-ui.xml");
        Matcher m = Pattern.compile("text=\"([^\"]*)\"").matcher(xml);
        List<String> texts = new ArrayList<>();
        while (m.find()) texts.add(m.group(1));
        for (String t : texts) {
            String lower = t.toLowerCase(Locale.ROOT);
            if (CRASH_DIALOG.stream().anyMatch(k -> lower.contains(k.toLowerCase(Locale.ROOT)))) {
                add(Severity.HIGH, "System error dialog on screen", name, "\"" + t + "\"",
                        "Android is showing a crash or not-responding dialog for the app.", "Read the crash details in logcat.", shot, List.of());
                return;
            }
        }
        for (String t : texts) {
            if (ERROR_SCREEN.stream().anyMatch(k -> t.toLowerCase(Locale.ROOT).contains(k.toLowerCase(Locale.ROOT)))) {
                add(Severity.MEDIUM, "Error message on the first screen", name, "\"" + t + "\"",
                        "The first screen failed to load its data, often because a backend call failed.",
                        "Check the failed hosts reported for this run, then fix or add a retry state.", shot, List.of());
                return;
            }
        }
    }

    /** Turns the proxy log into findings. Returns a one-line summary for the build info. */
    private String networkFindings(String name, RecordingProxy proxy) {
        Map<String, RecordingProxy.Hit> failures = new LinkedHashMap<>();
        Set<String> hosts = new java.util.TreeSet<>();
        int cleartext = 0;
        Set<String> callSeen = new java.util.HashSet<>();
        for (RecordingProxy.Hit h : proxy.hits()) {
            hosts.add(h.host());
            ApiCall call = toApiCall(h);
            if (callSeen.add(call.method() + " " + call.url() + " " + call.status() + " " + call.failure())) apiCalls.add(call);
            boolean first = isFirstParty(h.host());
            if (!h.ok()) {
                failures.putIfAbsent(h.host() + ":" + h.port(), h);
            } else if (!h.tunnel()) {
                cleartext++;
                LinkResult lr = new LinkResult(h.url().substring(h.url().indexOf(' ') + 1), pkg, first, h.status(), h.connectMs(), null, null);
                if (lr.broken()) {
                    findings.add(retag(FindingFactory.fromLink(lr), "App request failed: HTTP " + h.status(), name));
                }
                if (first) {
                    add(Severity.MEDIUM, "App sent a cleartext HTTP request", name, h.url() + " -> " + h.status(),
                            "The app talks to its own backend without TLS, so the traffic can be read or changed on the network.",
                            "Use https:// and block cleartext traffic in the network security config.", null, List.of("Device run: " + pkg + " on " + serial));
                }
            }
        }
        for (RecordingProxy.Hit h : failures.values()) {
            LinkResult lr = new LinkResult("https://" + h.host() + (h.port() == 443 ? "" : ":" + h.port()), pkg,
                    isFirstParty(h.host()), -1, h.connectMs(), h.errorType(), h.error());
            findings.add(retag(FindingFactory.fromLink(lr), "App could not reach " + h.host() + ": " + h.errorType(), name));
        }
        long firstParty = hosts.stream().filter(this::isFirstParty).count();
        return "contacted " + hosts.size() + " host(s), " + firstParty + " first-party, " + failures.size() + " unreachable, "
                + cleartext + " cleartext request(s)";
    }

    private Finding retag(Finding f, String title, String file) {
        return new Finding(f.severity(), "DEVICE_NET", title, f.url(), file, f.evidence() + " (seen from the emulator's host network)",
                f.rootCause(), f.recommendation()).withDetails(List.of("Seen while running " + pkg + " on " + serial), null);
    }

    private boolean isFirstParty(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return org.example.scan.HostScope.allowsHost(h, org.example.model.Platform.DEVICE, brandHost);
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private boolean hasFinding(String word) {
        return findings.stream().anyMatch(f -> f.title().toLowerCase(Locale.ROOT).contains(word));
    }

    private void add(Severity s, String title, String file, String evidence, String cause, String fix, String shot, List<String> where) {
        findings.add(new Finding(s, "DEVICE", title, file, file, evidence, cause, fix).withDetails(where, shot));
    }

    private String screenshot(String label) {
        byte[] png = adb.bytes(serial, 30, "exec-out", "screencap", "-p");
        if (png == null || png.length < 100) return null;
        try {
            Path dir = outDir.resolve("screenshots").resolve("device");
            Files.createDirectories(dir);
            String file = "device-" + (++shots) + "-" + label + ".png";
            Files.write(dir.resolve(file), png);
            return "screenshots/device/" + file;
        } catch (IOException e) {
            return null;
        }
    }

    private String sh(String command) {
        return adb.run(serial, 60, "shell", command).out();
    }

    private String prop(String key) {
        return adb.run(serial, 15, "shell", "getprop", key).out().strip();
    }

    private static String firstLines(String text, String marker, int n) {
        List<String> lines = text.lines().map(String::strip).filter(s -> !s.isEmpty()).toList();
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(marker)) return String.join(" ", lines.subList(i, Math.min(lines.size(), i + n)));
        }
        return lines.isEmpty() ? text.strip() : lines.get(lines.size() - 1);
    }

    private static Path findApk(Path p) throws IOException {
        if (Files.isRegularFile(p)) return p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".apk") ? p : null;
        if (!Files.isDirectory(p)) return null;
        try (Stream<Path> s = Files.list(p)) {
            return s.filter(f -> f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".apk")).sorted().findFirst().orElse(null);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
