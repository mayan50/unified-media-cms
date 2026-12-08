package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.payload.ChapterCatalog;
import org.pf4j.ExtensionPoint;

/** Chapter extraction within the fixed information stage, not a schedulable node. */
public interface BookChapterPlugin extends ExtensionPoint {
    ChapterCatalog extract(BookDocument document, ChapterCatalog nativeChapters, String customPattern);
}
