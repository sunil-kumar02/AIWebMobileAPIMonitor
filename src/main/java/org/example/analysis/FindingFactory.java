package org.example.analysis;

import org.example.model.Finding;
import org.example.model.LinkResult;
import org.example.model.Severity;

/** Turns a broken link into a finding with severity and root cause. */
public final class FindingFactory {
    private FindingFactory() {
    }

    public static Finding fromLink(LinkResult l) {
        var a = RootCauseAnalyzer.forLink(l);
        String evidence = l.errorType() != null
                ? l.errorType() + " (" + l.errorMessage() + ") after " + l.durationMs() + " ms"
                : "HTTP " + l.status() + " after " + l.durationMs() + " ms";
        String title = l.errorType() != null ? "Link unreachable: " + l.errorType() : "Broken link: HTTP " + l.status();
        return new Finding(severity(l), "BROKEN_LINK", title, l.url(), l.sourcePage(), evidence,
                a.cause(), a.fix());
    }

    static Severity severity(LinkResult l) {
        int s = l.status();
        if (l.errorType() == null && (s == 401 || s == 403 || s == 405 || s == 429 || s == 999)) return Severity.LOW;
        if (l.internal()) return Severity.HIGH;
        return Severity.MEDIUM;
    }
}
