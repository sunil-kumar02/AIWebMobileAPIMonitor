package org.example.scan;

import org.example.model.Platform;

import java.util.Locale;

/**
 * Which hosts a scan is allowed to check. Only the production hosts of the site: snapdeal.com and www.snapdeal.com for
 * the desktop web, m.snapdeal.com for the mobile web, and any of the three for the app. Everything else is out of scope,
 * including other snapdeal.com subdomains (brandapp, push, stage, preprod) and third-party hosts.
 */
public final class HostScope {
    private HostScope() {
    }

    /** "snapdeal.com" for any of https://www.snapdeal.com, https://m.snapdeal.com or https://snapdeal.com. */
    public static String root(String siteUrl) {
        String h = LinkExtractor.host(siteUrl);
        if (h.startsWith("www.")) return h.substring(4);
        if (h.startsWith("m.")) return h.substring(2);
        return h;
    }

    /** Page a section starts from: the mobile site for mobile web, the given URL for the desktop web. */
    public static String start(String siteUrl, Platform p) {
        String root = root(siteUrl);
        if (p == Platform.MOBILE_WEB) return "https://m." + root + "/";
        return allows(siteUrl, Platform.WEB, siteUrl) ? siteUrl : "https://www." + root + "/";
    }

    public static boolean allows(String url, Platform p, String siteUrl) {
        return allowsHost(LinkExtractor.host(url), p, root(siteUrl));
    }

    public static boolean allowsHost(String host, Platform p, String root) {
        if (root.isEmpty()) return false;
        String h = host.toLowerCase(Locale.ROOT);
        boolean desktop = h.equals(root) || h.equals("www." + root);
        boolean mobile = h.equals("m." + root);
        return switch (p) {
            case WEB -> desktop;
            case MOBILE_WEB -> mobile;
            default -> desktop || mobile;
        };
    }
}
