package org.example.model;

import java.util.List;

/** Aggregated result of all sections. Every link, API call and finding carries its platform. */
public record ScanResult(String target, String startedAt, long durationMs, int pagesScanned,
                         List<LinkResult> links, List<ApiCall> apiCalls, List<Finding> findings,
                         List<String> notes, List<SectionStats> sections, List<String> appBuilds) {
}
