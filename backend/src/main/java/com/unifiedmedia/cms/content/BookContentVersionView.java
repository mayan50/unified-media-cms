package com.unifiedmedia.cms.content;

import java.time.LocalDateTime;
import java.util.UUID;

/** User-facing version summary: no body, storage address, source identity or credentials. */
public record BookContentVersionView(UUID id, String logicalName, String title,
        String publisher, String language, String translator, String isbn,
        int characterCount, int chapterCount, boolean selected, LocalDateTime createdAt,
        String titleOverride, String summaryOverride, UUID coverAttachmentId, long rowVersion,
        BookConversionRefreshQueue.View conversionRefresh,GeneratedCover generatedCover,String bodyState,String sourceFormat) {
    public record GeneratedCover(String layout,String palette,com.unifiedmedia.cms.content.cover.BookCoverRefreshQueue.View refresh,com.unifiedmedia.cms.content.cover.CoverStyleSettings options){
        public GeneratedCover(String layout,String palette,com.unifiedmedia.cms.content.cover.BookCoverRefreshQueue.View refresh){this(layout,palette,refresh,null);}
    }
}
