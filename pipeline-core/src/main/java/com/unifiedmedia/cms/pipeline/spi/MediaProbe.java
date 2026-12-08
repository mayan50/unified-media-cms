package com.unifiedmedia.cms.pipeline.spi;

import java.nio.file.Path;
import java.util.List;

/** Reads technical information and embedded labels from a readable local input without changing it. */
public interface MediaProbe {
    Result inspect(Path input, String originalName);

    record Metadata(String artist, String albumArtist, String album, String author, String narrator, String description) {}

    record Chapter(String title, long startMillis, Long endMillis) {}

    record Result(String title, Metadata metadata, Long durationMillis, Integer discNumber, Integer trackNumber,
                  List<Chapter> chapters) {
        public Result {
            chapters = List.copyOf(chapters);
        }
    }
}
