package org.example.scan;

import org.example.model.PageSnapshot;

import java.nio.file.Path;
import java.util.List;

public interface PageLoader extends AutoCloseable {
    PageSnapshot load(String url);

    /** A request to screenshot one link element, highlighted, on its page. */
    final class Shot {
        final String pageUrl;
        final LinkExtractor.Occurrence occurrence;
        final Path file;
        final String relativePath;
        boolean taken;

        Shot(String pageUrl, LinkExtractor.Occurrence occurrence, Path file, String relativePath) {
            this.pageUrl = pageUrl;
            this.occurrence = occurrence;
            this.file = file;
            this.relativePath = relativePath;
        }
    }

    /** Takes highlighted element screenshots. Loaders without a browser do nothing. */
    default void screenshots(List<Shot> shots) {
    }

    @Override
    void close();
}
