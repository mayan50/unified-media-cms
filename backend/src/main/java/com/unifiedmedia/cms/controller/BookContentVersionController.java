package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.content.BookContentService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

/** Version operations belong to the existing work, not to a separate library or job model. */
@RestController
@RequestMapping("/api/assets/{assetId}/content-versions")
@RequiredArgsConstructor
public class BookContentVersionController {
    private final BookContentService content;
    private final com.unifiedmedia.cms.content.BookVersionCorrectionService corrections;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final com.unifiedmedia.cms.product.BookConversionWorkflow conversion;

    @GetMapping("/formats")
    public java.util.List<String> conversionFormats(@PathVariable UUID assetId) {
        return conversion.formats();
    }
    @GetMapping("/{versionId}/formats")
    public java.util.List<String> conversionFormats(@PathVariable UUID assetId,@PathVariable UUID versionId) {
        return conversion.formats(assetId,versionId);
    }

    public record CorrectionTarget(UUID id, String title, String authors, int versionCount) {}
    public record CorrectionTargets(java.util.List<CorrectionTarget> items, boolean hasMore, int page) {}

    /** Bounded library lookup, not title-based automatic identity matching. */
    @GetMapping("/correction-targets")
    public ResponseEntity<?> correctionTargets(@PathVariable UUID assetId,
            @RequestParam(defaultValue="") String search, @RequestParam(defaultValue="0") int page) {
        if (page<0 || page>100000 || search.length()>8192) return error(400,"搜索条件不合法");
        if (!jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM assets WHERE id=? AND media_type='BOOK')",Boolean.class,assetId))
            return error(404,"图书作品不存在");
        String query=search.strip();
        var rows=jdbc.query("""
                WITH targets AS (
                    SELECT a.id,CASE WHEN m.asset_id IS NULL THEN a.title ELSE m.title END AS title,
                        CASE WHEN m.asset_id IS NULL THEN
                            (SELECT string_agg(c.name,'、' ORDER BY c.name) FROM asset_creators ac JOIN creators c ON c.id=ac.creator_id
                             WHERE ac.asset_id=a.id AND ac.role='AUTHOR')
                        ELSE (SELECT string_agg(name,'、' ORDER BY name) FROM jsonb_array_elements_text(m.authors) name) END AS authors,
                        (SELECT count(*) FROM asset_content_versions cv WHERE cv.asset_id=a.id) AS version_count
                    FROM assets a LEFT JOIN asset_content_versions v ON v.id=a.selected_content_version_id AND v.asset_id=a.id LEFT JOIN book_work_metadata m ON m.asset_id=a.id
                    WHERE a.media_type='BOOK' AND a.id<>?
                )
                SELECT * FROM targets WHERE ?='' OR position(lower(?) in lower(title))>0
                    OR position(lower(?) in lower(authors))>0
                ORDER BY lower(title),id LIMIT 21 OFFSET ?
                """,(row,index)->new CorrectionTarget(row.getObject("id",UUID.class),row.getString("title"),
                    row.getString("authors"),row.getInt("version_count")),assetId,query,query,query,page*20);
        return ResponseEntity.ok(new CorrectionTargets(java.util.List.copyOf(rows.subList(0,Math.min(20,rows.size()))),rows.size()>20,page));
    }

    public record CorrectionRequest(UUID targetAssetId, Long expectedRowVersion) {}

    /** Explicit human correction, distinct from editing fields or merging whole works. */
    @PostMapping("/{versionId}/correction")
    public ResponseEntity<?> correct(@PathVariable UUID assetId, @PathVariable UUID versionId,
            @RequestBody CorrectionRequest request) {
        if (request==null || request.expectedRowVersion()==null)
            return error(400,"缺少有效的版本修订，请刷新后重试");
        try {
            return ResponseEntity.ok(corrections.moveToExistingWork(assetId,versionId,
                    request.targetAssetId(),request.expectedRowVersion()));
        } catch (IllegalArgumentException invalid) { return error(400,invalid.getMessage()); }
        catch (IllegalStateException conflict) { return error(409,conflict.getMessage()); }
        catch (org.springframework.dao.DataAccessException conflict) {
            return error(409,"纠错保存失败，资料与文件归属未改变，请刷新后重试");
        }
    }

    @GetMapping
    public ResponseEntity<?> list(@PathVariable UUID assetId) {
        try { return ResponseEntity.ok(content.listVersions(assetId)); }
        catch (IllegalArgumentException missing) { return error(404,"作品不存在"); }
    }

    @PutMapping("/{versionId}/selection")
    public ResponseEntity<?> select(@PathVariable UUID assetId,@PathVariable UUID versionId) {
        try {
            content.select(assetId,versionId);
            return ResponseEntity.ok(content.listVersions(assetId));
        } catch (IllegalArgumentException invalid) {
            return error(404,"作品或正文版本不存在，或版本不属于此作品");
        } catch (IllegalStateException unavailable) {
            return error(409,"正文版本当前不可用，未改变选用版本；请检查正文存储与处理记录");
        }
    }

    @PutMapping("/{versionId}/metadata")
    public ResponseEntity<?> updateMetadata(@PathVariable UUID assetId, @PathVariable UUID versionId,
            @RequestBody BookContentService.VersionMetadataUpdate update) {
        try {
            content.updateVersionMetadata(assetId, versionId, update);
            return ResponseEntity.ok(content.listVersions(assetId));
        } catch (IllegalArgumentException invalid) {
            return error(400, invalid.getMessage());
        } catch (IllegalStateException conflict) {
            return error(409, "版本资料已变化，请刷新后重新确认");
        }
    }

    private static ResponseEntity<Map<String,String>> error(int status,String message) {
        return ResponseEntity.status(status).body(Map.of("code","CONTENT_VERSION_UNAVAILABLE","message",message));
    }
}
