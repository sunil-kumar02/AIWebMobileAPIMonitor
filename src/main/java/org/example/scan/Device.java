package org.example.scan;

/** Browser emulation profile. */
public enum Device {
    DESKTOP("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
            1280, 800, 1.0, false),
    MOBILE("Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36",
            412, 915, 2.625, true);

    final String userAgent;
    final int width;
    final int height;
    final double scale;
    final boolean mobile;

    Device(String userAgent, int width, int height, double scale, boolean mobile) {
        this.userAgent = userAgent;
        this.width = width;
        this.height = height;
        this.scale = scale;
        this.mobile = mobile;
    }
}
