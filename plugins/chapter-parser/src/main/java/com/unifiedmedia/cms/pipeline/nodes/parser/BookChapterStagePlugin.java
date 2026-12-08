package com.unifiedmedia.cms.pipeline.nodes.parser;

import com.unifiedmedia.cms.organizer.spi.BookChapterPlugin;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.payload.ChapterCatalog;
import org.pf4j.Extension;

@Extension
public final class BookChapterStagePlugin implements BookChapterPlugin {
    public ChapterCatalog extract(BookDocument document, ChapterCatalog nativeChapters, String customPattern) {
        return new BookChapterExtractor().extract(document,nativeChapters,customPattern);
    }
}
