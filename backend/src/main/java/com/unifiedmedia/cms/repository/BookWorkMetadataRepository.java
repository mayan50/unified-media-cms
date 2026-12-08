package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.BookWorkMetadata;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface BookWorkMetadataRepository extends JpaRepository<BookWorkMetadata,UUID> {
    @org.springframework.data.jpa.repository.Query(value="""
        SELECT p::text FROM book_work_metadata w
        CROSS JOIN LATERAL jsonb_array_elements(CASE WHEN jsonb_typeof(w.extra_data->'authorProfiles')='array'
          THEN w.extra_data->'authorProfiles' ELSE '[]'::jsonb END) p
        WHERE p->>'source'=:source AND p->>'sourceId'=:sourceId
          AND w.authors @> jsonb_build_array(p->>'name')
        ORDER BY jsonb_exists(p,'profileVersion') DESC, jsonb_exists(p,'biography') DESC, w.asset_id LIMIT 16
        """,nativeQuery=true)
    java.util.List<String> findSavedAuthorProfiles(@org.springframework.data.repository.query.Param("source") String source,
                                                  @org.springframework.data.repository.query.Param("sourceId") String sourceId);
}
