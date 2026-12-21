package org.example.model;

/** Severity levels, ordered from most to least urgent. The text here is the single source for every report. */
public enum Severity {
    CRITICAL("Fix now",
            "The site or a page cannot be opened at all, or the app crashes on launch, so everything behind it is down."),
    HIGH("Fix first",
            "A feature users rely on is broken right now: an internal page or asset returns 404/5xx, an API call fails or "
                    + "returns a server error, a response breaks its contract (invalid JSON or schema), one host fails across many URLs, "
                    + "or the app build is debuggable or contains an AWS or private key."),
    MEDIUM("Fix in the next release",
            "A real defect with smaller reach or less urgency: a broken external link, an API 4xx response, a slow API, "
                    + "an error hidden behind HTTP 200, cleartext http:// use, an embedded Google API key, a missing mobile viewport tag, "
                    + "or an app endpoint answering 4xx."),
    LOW("Review when time allows",
            "Minor, informational, or not provable from a scanner: access-restricted links (401/403/405/429, often bot protection), "
                    + "possible app-only or app-store links, JavaScript console errors, backups allowed, an old targetSdk, "
                    + "or sensitive permissions.");

    private final String action;
    private final String meaning;

    Severity(String action, String meaning) {
        this.action = action;
        this.meaning = meaning;
    }

    public String action() {
        return action;
    }

    public String meaning() {
        return meaning;
    }
}
