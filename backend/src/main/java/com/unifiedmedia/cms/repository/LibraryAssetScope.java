package com.unifiedmedia.cms.repository;

/** Shared library membership; resource health must not turn working placeholders into works. */
public final class LibraryAssetScope {
    private LibraryAssetScope() {}
    // Alias a is deliberately fixed for repository queries and maintenance subqueries.
    public static final String PREDICATE = """
        (NOT a.title_provisional
          OR EXISTS(SELECT 1 FROM asset_content_versions v WHERE v.asset_id=a.id)
          OR EXISTS(SELECT 1 FROM asset_files f WHERE f.asset_id=a.id)
          OR EXISTS(SELECT 1 FROM asset_attachments p WHERE p.asset_id=a.id
              AND NOT EXISTS(SELECT 1 FROM task_image_staging s WHERE s.attachment_id=p.id)))
        """;
    public static final String IDS = "SELECT a.id FROM assets a WHERE " + PREDICATE;
    public static final String BOOK_IDS = IDS + " AND a.media_type='BOOK'";
}
