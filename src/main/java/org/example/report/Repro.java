package org.example.report;

import org.example.model.Finding;

import java.util.ArrayList;
import java.util.List;

/** Commands that let a person re-check a failing URL by hand: from a terminal and on an Android emulator or phone. */
public final class Repro {
    private Repro() {
    }

    public static List<String> commands(Finding f) {
        List<String> out = new ArrayList<>();
        String url = f.url();
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return out;
        String q = quote(url);
        out.add("Terminal: curl -sS -o /dev/null -L -w 'HTTP %{http_code} in %{time_total}s\\n' " + q);
        out.add("Terminal (headers): curl -sSI -L " + q);
        out.add("Open on emulator/phone: adb shell \"am start -W -a android.intent.action.VIEW -d '" + deviceSafe(url) + "'\"");
        return out;
    }

    /** The device shell parses the command again, so the URL sits in single quotes inside a double-quoted local argument. */
    private static String deviceSafe(String url) {
        return url.replace("'", "%27").replace("\\", "%5C").replace("\"", "%22").replace("$", "%24").replace("`", "%60");
    }

    /** Single-quotes a value for a POSIX shell. */
    private static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
