package org.example.scan;

import net.dongliu.apk.parser.ApkFile;
import net.dongliu.apk.parser.bean.ApkMeta;
import org.example.analysis.FindingFactory;
import org.example.model.Finding;
import org.example.model.LinkResult;
import org.example.model.Severity;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Static analysis of mobile builds placed in the app directory (.apk fully, .ipa for embedded strings only).
 * Nothing is executed or installed. The build is unpacked in memory, its manifest is checked for risky flags,
 * and first-party URLs found inside it are probed over the network.
 */
public final class AppScanner {
    public record Output(List<Finding> findings, List<LinkResult> links, List<String> builds, List<String> notes,
                         List<AppDeepLinks.Rule> deepLinks) {
    }

    private static final Pattern URL = Pattern.compile("https?://[A-Za-z0-9._~:/?#@!$&'()*+,;=%\\-]{4,300}");
    private static final Pattern GOOGLE_KEY = Pattern.compile("AIza[0-9A-Za-z_\\-]{35}");
    private static final Pattern AWS_KEY = Pattern.compile("AKIA[0-9A-Z]{16}");
    private static final Pattern PRIVATE_KEY = Pattern.compile("-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----");
    private static final Set<String> SKIP_EXT = Set.of("png", "jpg", "jpeg", "gif", "webp", "mp3", "mp4", "ogg", "wav",
            "ttf", "otf", "woff", "woff2", "car", "mov", "webm", "svg");
    private static final Set<String> NOISE_HOSTS = Set.of("schemas.android.com", "www.w3.org", "xmlpull.org",
            "www.apache.org", "apache.org", "ns.adobe.com", "java.sun.com", "localhost", "www.example.com");
    private static final Set<String> DANGEROUS_PERMS = Set.of("android.permission.READ_SMS", "android.permission.RECEIVE_SMS",
            "android.permission.SEND_SMS", "android.permission.READ_CALL_LOG", "android.permission.RECORD_AUDIO",
            "android.permission.READ_CONTACTS", "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.MANAGE_EXTERNAL_STORAGE", "android.permission.SYSTEM_ALERT_WINDOW");
    private static final long MAX_ENTRY_BYTES = 30L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 400L * 1024 * 1024;
    private static final int MAX_ENDPOINTS = 200;
    private static final int MIN_TARGET_SDK = 33;

    private final LinkChecker checker;
    private final ScanConfig cfg;
    private final String brandHost;

    public AppScanner(LinkChecker checker, ScanConfig cfg) {
        this.checker = checker;
        this.cfg = cfg;
        this.brandHost = HostScope.root(cfg.url());
    }

    /** @param dir a folder holding .apk/.ipa files, or a single build file */
    public Output scan(Path dir) throws Exception {
        List<Finding> findings = new ArrayList<>();
        List<LinkResult> links = new ArrayList<>();
        List<String> builds = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        List<AppDeepLinks.Rule> deepLinks = new ArrayList<>();

        List<Path> files;
        if (Files.isRegularFile(dir)) {
            files = List.of(dir);
        } else {
            try (Stream<Path> s = Files.list(dir)) {
                files = s.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).matches(".*\\.(apk|ipa)"))
                        .sorted().toList();
            }
        }
        if (files.isEmpty()) {
            notes.add("App section skipped: no .apk or .ipa file in " + dir.toAbsolutePath());
            return new Output(findings, links, builds, notes, deepLinks);
        }
        for (Path f : files) {
            try {
                scanBuild(f, findings, links, builds, notes, deepLinks);
            } catch (Exception e) {
                findings.add(new Finding(Severity.HIGH, "APP", "Build could not be analyzed", f.getFileName().toString(),
                        f.getFileName().toString(), e.getClass().getSimpleName() + ": " + e.getMessage(),
                        "The file is corrupt, truncated, or not a valid package.",
                        "Re-export the build and upload it again."));
            }
        }
        return new Output(findings, links, builds, notes, deepLinks);
    }

    private void scanBuild(Path file, List<Finding> findings, List<LinkResult> links,
                           List<String> builds, List<String> notes, List<AppDeepLinks.Rule> deepLinks) throws Exception {
        String name = file.getFileName().toString();
        boolean apk = name.toLowerCase(Locale.ROOT).endsWith(".apk");
        StringBuilder info = new StringBuilder("**").append(name).append("** (")
                .append(Files.size(file) / 1024).append(" KB, sha256 ").append(sha256(file), 0, 16).append("...)");

        if (apk) inspectManifest(file, name, info, findings, deepLinks);
        else info.append(" - IPA metadata (Info.plist) is not parsed; only embedded URLs and secrets are checked.");

        Map<String, Set<String>> urlFiles = new TreeMap<>();
        Map<String, String[]> secrets = new TreeMap<>();
        extractStrings(file, urlFiles, secrets);
        Set<String> urls = urlFiles.keySet();

        Set<String> firstParty = new TreeSet<>();
        Set<String> thirdPartyHosts = new TreeSet<>();
        for (String u : urls) {
            String host = LinkExtractor.host(u);
            if (host.isEmpty() || !host.contains(".") || NOISE_HOSTS.contains(host)) continue;
            if (isFirstParty(host)) firstParty.add(u);
            else thirdPartyHosts.add(host);
        }

        for (String u : firstParty) {
            if (u.startsWith("http://")) {
                findings.add(new Finding(Severity.MEDIUM, "APP", "Cleartext HTTP endpoint hardcoded in build", u, name,
                        "Found in app resources/code", "Traffic to this URL is unencrypted and can be read or altered on the network.",
                        "Use https:// and, on Android, keep usesCleartextTraffic disabled.")
                        .withDetails(whereFound(name, urlFiles.get(u)), null));
            }
        }
        secrets.forEach((kind, hit) -> findings.add(new Finding(
                kind.startsWith("AWS") || kind.startsWith("Private") ? Severity.HIGH : Severity.MEDIUM, "APP",
                "Embedded secret: " + kind, name, name, "Value " + hit[0],
                "A credential is compiled into the build, so anyone can extract it from the package.",
                "Revoke and rotate it, move it server-side, and for Google keys restrict by package name and SHA-1.")
                .withDetails(whereFound(name, Set.of(hit[1])), null)));

        List<String> toCheck = firstParty.stream().filter(u -> !u.contains("%s") && !u.contains("%d") && !u.contains("%1$")).toList();
        if (cfg.device() != null) {
            notes.add(name + ": " + toCheck.size() + " first-party URL(s) found in the build were not probed from this computer. "
                    + "API traffic is taken from the emulator run instead.");
            toCheck = List.of();
        }
        if (toCheck.size() > MAX_ENDPOINTS) {
            notes.add(name + ": " + toCheck.size() + " first-party URLs found, probed the first " + MAX_ENDPOINTS + ".");
            toCheck = toCheck.subList(0, MAX_ENDPOINTS);
        }
        ExecutorService pool = Executors.newFixedThreadPool(cfg.threads());
        try {
            List<Future<LinkResult>> fs = new ArrayList<>();
            for (String u : toCheck) fs.add(pool.submit(() -> checker.check(u, name, true)));
            for (Future<LinkResult> f : fs) {
                LinkResult r = f.get();
                links.add(r);
                if (r.broken()) findings.add(adjust(FindingFactory.fromLink(r), r, name)
                        .withDetails(whereFound(name, urlFiles.get(r.url())), null));
            }
        } finally {
            pool.shutdown();
        }

        info.append("; first-party endpoints probed: ").append(toCheck.size())
                .append("; third-party hosts referenced (not probed): ").append(thirdPartyHosts.size());
        builds.add(info.toString());
    }

    /** URLs taken from strings may be prefixes that the app extends at runtime, so 4xx is capped at MEDIUM. */
    private static Finding adjust(Finding f, LinkResult r, String file) {
        String evidence = f.evidence() + " (URL taken from app strings; the app may append a path at runtime)";
        Severity sev = f.severity();
        if (r.errorType() == null && r.status() >= 400 && r.status() < 500 && sev == Severity.HIGH) sev = Severity.MEDIUM;
        return new Finding(sev, "APP", "App endpoint unhealthy: " + f.title().replaceFirst("^[^:]*: ", ""),
                f.url(), file, evidence, f.rootCause(), f.recommendation());
    }

    /** Package, minSdk and native ABIs of an APK. */
    public record ApkInfo(String packageName, String minSdk, Set<String> abis) {
    }

    public static ApkInfo apkInfo(Path apkFile) throws Exception {
        Set<String> abis = new TreeSet<>();
        try (ZipFile zip = new ZipFile(apkFile.toFile())) {
            zip.stream().map(ZipEntry::getName).filter(n -> n.startsWith("lib/") && n.indexOf('/', 4) > 0)
                    .forEach(n -> abis.add(n.substring(4, n.indexOf('/', 4))));
        }
        try (ApkFile apk = new ApkFile(apkFile.toFile())) {
            ApkMeta m = apk.getApkMeta();
            return new ApkInfo(m.getPackageName(), m.getMinSdkVersion(), abis);
        }
    }

    /** Reads only the web deep-link rules of every APK in a file or folder, without probing anything. */
    public static List<AppDeepLinks.Rule> readDeepLinks(Path fileOrDir) {
        List<AppDeepLinks.Rule> out = new ArrayList<>();
        List<Path> files;
        try {
            if (Files.isRegularFile(fileOrDir)) files = List.of(fileOrDir);
            else try (Stream<Path> s = Files.list(fileOrDir)) {
                files = s.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".apk")).sorted().toList();
            }
        } catch (IOException e) {
            return out;
        }
        for (Path f : files) {
            if (!f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
            try (ApkFile apk = new ApkFile(f.toFile())) {
                out.addAll(AppDeepLinks.parse(apk.getManifestXml()));
            } catch (Exception ignored) {
                // Unreadable build: web results simply get no app cross-check.
            }
        }
        return out;
    }

    /** Describes entries inside the package, with a hint about what kind of file each one is. */
    private static List<String> whereFound(String build, Set<String> entries) {
        List<String> out = new ArrayList<>();
        if (entries == null) return out;
        for (String e : entries) {
            String lower = e.toLowerCase(Locale.ROOT);
            String kind = lower.endsWith(".dex") ? "compiled app code (string constant in a class)"
                    : lower.endsWith(".arsc") ? "compiled resources (strings.xml / config values)"
                    : lower.endsWith(".so") ? "native library"
                    : lower.startsWith("assets/") ? "bundled asset file"
                    : lower.startsWith("res/") ? "resource file"
                    : lower.endsWith(".plist") ? "iOS property list"
                    : "package file";
            out.add(build + " > " + e + " (" + kind + ")");
        }
        return out;
    }

    private boolean isFirstParty(String host) {
        return HostScope.allowsHost(host, org.example.model.Platform.APP, brandHost);
    }

    private void inspectManifest(Path file, String name, StringBuilder info, List<Finding> findings,
                                 List<AppDeepLinks.Rule> deepLinks) {
        try (ApkFile apk = new ApkFile(file.toFile())) {
            ApkMeta m = apk.getApkMeta();
            String xml = apk.getManifestXml();
            info.append("; package `").append(m.getPackageName()).append("`, version ").append(m.getVersionName())
                    .append(" (").append(m.getVersionCode()).append("), minSdk ").append(m.getMinSdkVersion())
                    .append(", targetSdk ").append(m.getTargetSdkVersion())
                    .append(", ").append(m.getUsesPermissions().size()).append(" permissions");
            List<AppDeepLinks.Rule> found = AppDeepLinks.parse(xml);
            deepLinks.addAll(found);
            info.append(", ").append(found.size()).append(" web deep-link rule(s)");

            if (xml.contains("debuggable=\"true\"")) {
                findings.add(app(Severity.HIGH, "Build is debuggable", name, "android:debuggable=\"true\" in manifest",
                        "A debug build was uploaded. It lets anyone attach a debugger and read app data.",
                        "Build the release variant for distribution."));
            }
            if (xml.contains("usesCleartextTraffic=\"true\"")) {
                findings.add(app(Severity.MEDIUM, "Cleartext traffic allowed", name, "android:usesCleartextTraffic=\"true\"",
                        "The app may send data over plain HTTP.", "Remove the flag or limit it with a network security config."));
            }
            if (xml.contains("allowBackup=\"true\"")) {
                findings.add(app(Severity.LOW, "Backups allowed", name, "android:allowBackup=\"true\"",
                        "App data can be extracted through adb backup or cloud backup.",
                        "Set allowBackup=false or define backup rules that exclude sensitive data."));
            }
            try {
                int target = Integer.parseInt(m.getTargetSdkVersion());
                if (target < MIN_TARGET_SDK) {
                    findings.add(app(Severity.LOW, "Outdated targetSdkVersion", name, "targetSdk " + target,
                            "Old target SDKs miss newer platform security behaviour and can be rejected by Play Store.",
                            "Raise targetSdkVersion and retest."));
                }
            } catch (NumberFormatException ignored) {
                // Codename or missing value: nothing to compare.
            }
            List<String> risky = m.getUsesPermissions().stream().filter(DANGEROUS_PERMS::contains).toList();
            if (!risky.isEmpty()) {
                findings.add(app(Severity.LOW, "Sensitive permissions requested", name, String.join(", ", risky),
                        "These permissions expose private user data and draw store review attention.",
                        "Keep only the permissions the app needs and justify the rest."));
            }
        } catch (Exception e) {
            findings.add(app(Severity.MEDIUM, "APK manifest could not be parsed", name, e.getClass().getSimpleName() + ": " + e.getMessage(),
                    "The manifest is malformed or uses an unsupported format.", "Rebuild the APK and verify with aapt2 dump badging."));
        }
    }

    private static Finding app(Severity s, String title, String file, String evidence, String cause, String fix) {
        return new Finding(s, "APP", title, file, file, evidence, cause, fix);
    }

    private void extractStrings(Path file, Map<String, Set<String>> urls, Map<String, String[]> secrets) throws IOException {
        long total = 0;
        try (ZipFile zip = new ZipFile(file.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (e.isDirectory() || skip(e.getName())) continue;
                if (total >= MAX_TOTAL_BYTES) break;
                byte[] data;
                try (InputStream in = zip.getInputStream(e)) {
                    data = in.readNBytes((int) MAX_ENTRY_BYTES);
                }
                total += data.length;
                String text = new String(data, StandardCharsets.ISO_8859_1);
                Matcher m = URL.matcher(text);
                while (m.find()) {
                    String n = LinkExtractor.normalize(trimTail(m.group()));
                    if (n != null) {
                        Set<String> where = urls.computeIfAbsent(n, k -> new TreeSet<>());
                        if (where.size() < 3) where.add(e.getName());
                    }
                }
                find(GOOGLE_KEY, text, "Google API key", secrets, e.getName());
                find(AWS_KEY, text, "AWS access key id", secrets, e.getName());
                find(PRIVATE_KEY, text, "Private key block", secrets, e.getName());
            }
        }
    }

    private static void find(Pattern p, String text, String kind, Map<String, String[]> out, String entry) {
        Matcher m = p.matcher(text);
        if (m.find() && !out.containsKey(kind)) {
            String v = m.group();
            out.put(kind, new String[]{v.substring(0, Math.min(6, v.length())) + "***", entry});
        }
    }

    private static boolean skip(String entry) {
        int dot = entry.lastIndexOf('.');
        return dot > 0 && SKIP_EXT.contains(entry.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    private static String trimTail(String u) {
        int end = u.length();
        while (end > 0 && ".,;:)('!*".indexOf(u.charAt(end - 1)) >= 0) end--;
        return u.substring(0, end);
    }

    private static String sha256(Path f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(md.digest());
    }
}
