package org.example;

import org.example.model.ScanResult;
import org.example.model.Severity;
import org.example.report.ReportGenerator;
import org.example.scan.LinkExtractor;
import org.example.scan.ScanConfig;
import org.example.scan.Scanner;

import java.nio.file.Path;

public class Main {
    private static final String DEFAULT_URL = "https://www.snapdeal.com";
    private static final String USAGE = """
            Usage: java -jar agent.jar [url] [options]   (url defaults to https://www.snapdeal.com)
              --max-pages N     internal pages to crawl (default 1)
              --timeout-ms N    per-request timeout (default 10000)
              --slow-ms N       API response time threshold (default 1500)
              --threads N       parallel link checks (default 10)
              --out DIR         report directory (default ./reports)
              --rules FILE      JSON file with API validation rules
              --no-browser      skip headless browser (no API capture)
              --app PATH        .apk/.ipa file, or a folder of them (default ./app). Alias: --app-dir
              --only LIST       run only these sections: web, mobile, app, device (comma separated), e.g. --only app
              --no-web          skip desktop web scan
              --no-mobile       skip mobile web scan (emulated phone)
              --no-app          skip app build scan
              --device          also install and run the .apk on an emulator or phone (uses a running one, else starts an AVD)
              --avd NAME        emulator image to start (default: first one found)
              --serial ID       adb serial of the emulator/phone to use
              --monkey N        random UI events to send on the device (default 100, 0 = off)
              --settle-sec N    seconds to let the app run after launch (default 15)
              --deeplinks N     deep links from the app manifest to open on the device (default 30, 0 = off)
              --tour N          elements on the app's first screen to tap and check (default 12, 0 = off)
              --emu-window      show the emulator window (default: headless)
            Env: OPENAI_API_KEY (optional, enables AI summary), OPENAI_BASE_URL, OPENAI_MODEL
            Exit code: 0 clean, 1 findings of severity HIGH or above, 2 usage error.
            """;

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && (args[0].equals("-h") || args[0].equals("--help"))) {
            System.out.print(USAGE);
            return;
        }
        // Running without a URL (e.g. the IDE's Run button) scans the default site.
        if (args.length == 0 || args[0].startsWith("-")) {
            String[] withUrl = new String[args.length + 1];
            withUrl[0] = DEFAULT_URL;
            System.arraycopy(args, 0, withUrl, 1, args.length);
            args = withUrl;
            System.out.println("No URL given, using default " + DEFAULT_URL);
        }
        String url = LinkExtractor.normalize(args[0].contains("://") ? args[0] : "https://" + args[0]);
        if (url == null) {
            System.err.println("Invalid URL: " + args[0]);
            System.exit(2);
        }
        int maxPages = 1, timeout = 10_000, threads = 10;
        long slow = 1500;
        Path out = Path.of("reports"), rules = null;
        boolean browser = true, web = true, mobile = true, app = true;
        String only = null;
        boolean device = false, emuWindow = false;
        String avd = null, serial = null;
        int monkey = 100, settle = 15, deepLinks = 30, tour = 12;
        Path appDir = Path.of("app");
        try {
            for (int i = 1; i < args.length; i++) {
                switch (args[i]) {
                    case "--max-pages" -> maxPages = Math.max(1, Integer.parseInt(args[++i]));
                    case "--timeout-ms" -> timeout = Integer.parseInt(args[++i]);
                    case "--slow-ms" -> slow = Long.parseLong(args[++i]);
                    case "--threads" -> threads = Math.max(1, Integer.parseInt(args[++i]));
                    case "--out" -> out = Path.of(args[++i]);
                    case "--rules" -> rules = Path.of(args[++i]);
                    case "--no-browser" -> browser = false;
                    case "--app", "--app-dir" -> appDir = Path.of(args[++i]);
                    case "--only" -> only = args[++i];
                    case "--no-web" -> web = false;
                    case "--no-mobile" -> mobile = false;
                    case "--no-app" -> app = false;
                    case "--device" -> device = true;
                    case "--avd" -> avd = args[++i];
                    case "--serial" -> serial = args[++i];
                    case "--monkey" -> monkey = Math.max(0, Integer.parseInt(args[++i]));
                    case "--settle-sec" -> settle = Math.max(1, Integer.parseInt(args[++i]));
                    case "--deeplinks" -> deepLinks = Math.max(0, Integer.parseInt(args[++i]));
                    case "--tour" -> tour = Math.max(0, Integer.parseInt(args[++i]));
                    case "--emu-window" -> emuWindow = true;
                    default -> throw new IllegalArgumentException("Unknown option " + args[i]);
                }
            }
            if (only != null) {
                web = mobile = app = device = false;
                for (String part : only.split(",")) {
                    switch (part.trim().toLowerCase()) {
                        case "web" -> web = true;
                        case "mobile", "mobile-web" -> mobile = true;
                        case "app" -> app = true;
                        case "device" -> device = true;
                        default -> throw new IllegalArgumentException("--only accepts web, mobile, app, device (got '" + part + "')");
                    }
                }
            }
        } catch (RuntimeException e) {
            System.err.println("Bad arguments: " + e.getMessage());
            System.err.print(USAGE);
            System.exit(2);
        }

        if (!web && !mobile && !app && !device) {
            System.err.println("Nothing to scan: all sections are disabled.");
            System.exit(2);
        }
        System.out.println("Scanning " + url + " ...");
        Scanner.Output o = new Scanner(new ScanConfig(url, maxPages, timeout, slow, threads, out, browser, rules,
                web, mobile, appDir, app,
                device ? new org.example.device.DeviceOptions(serial, avd, monkey, settle, emuWindow, deepLinks, tour) : null)).run();
        ScanResult r = o.result();
        Path[] files = ReportGenerator.write(out, r, o.summary(), o.aiUsed());

        System.out.println(o.summary());
        r.notes().forEach(n -> System.out.println("Note: " + n));
        System.out.println("HTML report: " + files[2].toAbsolutePath());
        System.out.println("Dashboard:   " + files[0].resolveSibling("index.html").toAbsolutePath());
        System.out.println("Also: " + files[0].toAbsolutePath() + " , " + files[1].toAbsolutePath());
        boolean bad = r.findings().stream().anyMatch(f -> f.severity() == Severity.CRITICAL || f.severity() == Severity.HIGH);
        System.exit(bad ? 1 : 0);
    }
}

// run for perticular
/* ./scan.sh app        # sirf app build (./app ka .apk)
./scan.sh web        # sirf desktop website
./scan.sh mobile     # sirf mobile website
./scan.sh all        # teeno

 */
