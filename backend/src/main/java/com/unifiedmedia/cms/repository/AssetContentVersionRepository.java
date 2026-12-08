package com.unifiedmedia.cms.repository;

import com.unifiedmedia.cms.entity.AssetContentVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface AssetContentVersionRepository extends JpaRepository<AssetContentVersion, UUID> {
    /** Correction may retain identical registration evidence as distinct versions.
     * Owner locking serializes new registration; replay deterministically reuses
     * one existing version without overwriting or removing its siblings. */
    Optional<AssetContentVersion> findFirstByAssetIdAndRegistrationHashOrderByCreatedAtAscIdAsc(UUID assetId, String registrationHash);
    List<AssetContentVersion> findByAssetIdOrderByCreatedAtAsc(UUID assetId);
    List<AssetContentVersion> findByAssetIdAndContentHash(UUID assetId,String contentHash);
    boolean existsByAssetId(UUID assetId);
    @org.springframework.data.jpa.repository.Query(value="SELECT DISTINCT b.asset_id FROM asset_source_bindings b JOIN asset_content_versions v ON v.id=b.content_version_id AND v.asset_id=b.asset_id JOIN assets a ON a.id=b.asset_id WHERE b.raw_content_hash=:hash",nativeQuery=true)
    List<UUID> findOwnersBySourceHash(@org.springframework.data.repository.query.Param("hash") String hash);

    /** Work identity comes from an identified source record, not its file address. */
    @org.springframework.data.jpa.repository.Query(value="""
            SELECT DISTINCT m.asset_id FROM book_work_metadata m JOIN assets a ON a.id=m.asset_id
            WHERE lower(a.media_type)='book' AND EXISTS(SELECT 1 FROM jsonb_array_elements(m.external_identifiers) e
                WHERE e->>'source'=:source AND e->>'identifier'=:identifier)
            """,nativeQuery=true)
    List<UUID> findOwnersByIdentifier(@org.springframework.data.repository.query.Param("source") String source,
            @org.springframework.data.repository.query.Param("identifier") String identifier);
}
