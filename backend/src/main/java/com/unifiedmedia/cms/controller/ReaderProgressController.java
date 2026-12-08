package com.unifiedmedia.cms.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/reader-progress")
public class ReaderProgressController {
    private static final String CURRENT_FILES = """
            FROM reading_progress p JOIN asset_files f ON f.id=p.file_id
            WHERE f.publication_state='VALID'
              AND f.asset_id=p.asset_id
              AND f.content_version_id IS NOT DISTINCT FROM p.version_id
              AND p.rendition_fingerprint=COALESCE(f.content_hash, f.id::text || ':' || COALESCE(f.file_size::text, 'null'))
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;

    public record RecentReading(UUID assetId, UUID fileId, UUID versionId, String title, String format,
                                JsonNode location) {}

    @GetMapping
    public List<RecentReading> recent(@RequestParam(required = false) UUID library,
                                     @RequestParam(required = false) UUID assetId,
                                     @RequestParam(required = false) UUID versionId) {
        var params = new MapSqlParameterSource().addValue("library", library)
                .addValue("assetId", assetId).addValue("versionId", versionId);
        return jdbc.query("""
                SELECT last_read.*, COALESCE(NULLIF(m.title, ''), a.title) AS title
                FROM (
                    SELECT DISTINCT ON (f.asset_id) f.asset_id, p.file_id, p.version_id, f.media_format,
                           p.location::text, p.updated_at
                """ + CURRENT_FILES + """
                      AND (CAST(:assetId AS uuid) IS NULL OR f.asset_id=:assetId)
                      AND (CAST(:versionId AS uuid) IS NULL OR f.content_version_id=:versionId)
                      AND (CAST(:library AS uuid) IS NULL OR EXISTS (
                          SELECT 1 FROM collection_files cf JOIN collection_groups cg ON cg.id=cf.group_id
                          WHERE cf.asset_file_id=f.id AND cg.asset_id=f.asset_id AND cg.library_id=:library))
                    ORDER BY f.asset_id, p.updated_at DESC, f.id
                ) last_read
                JOIN assets a ON a.id=last_read.asset_id
                LEFT JOIN book_work_metadata m ON m.asset_id=a.id
                ORDER BY last_read.updated_at DESC, last_read.file_id
                LIMIT 12
                """, params, (rs, row) -> new RecentReading(rs.getObject("asset_id", UUID.class),
                rs.getObject("file_id", UUID.class), rs.getObject("version_id", UUID.class),
                rs.getString("title"), rs.getString("media_format"), parse(rs.getString("location"))));
    }

    @GetMapping("/{fileId}")
    public ResponseEntity<JsonNode> get(@PathVariable UUID fileId, @RequestParam UUID assetId,
                                        @RequestParam(required = false) UUID versionId) {
        return jdbc.query("SELECT p.location::text\n" + CURRENT_FILES + """
                        AND f.id=:fileId AND f.asset_id=:assetId
                        AND p.version_id IS NOT DISTINCT FROM CAST(:versionId AS uuid)
                        """, fileParams(fileId, assetId, versionId), (rs, row) -> parse(rs.getString(1)))
                .stream().findFirst().map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PutMapping("/{fileId}")
    public ResponseEntity<Void> save(@PathVariable UUID fileId, @RequestParam UUID assetId,
                                    @RequestParam(required = false) UUID versionId, @RequestBody JsonNode location) {
        JsonNode position = location.path("position");
        String format = switch (position.path("kind").asText()) {
            case "epub-cfi" -> text(position, "cfi", 4096) ? "EPUB" : null;
            case "pdf-page" -> integer(position, "page", 1) ? "PDF" : null;
            case "txt-offset" -> integer(position, "offset", 0) ? "TXT" : null;
            case "cbz-section" -> integer(position, "section", 0) && text(position, "href", 4096) ? "CBZ" : null;
            default -> null;
        };
        JsonNode fraction = location.path("fraction");
        if (format == null || !text(location, "renditionFingerprint", 128) || !text(location, "updatedAt", 40)
                || (!fraction.isMissingNode() && !fraction.isNull()
                    && (!fraction.isNumber() || fraction.doubleValue() < 0 || fraction.doubleValue() > 1))
                || location.toString().length() > 16_384) {
            throw invalidLocation();
        }
        Instant updatedAt;
        try {
            updatedAt = Instant.parse(location.path("updatedAt").textValue());
        } catch (DateTimeParseException e) {
            throw invalidLocation();
        }
        if (updatedAt.isAfter(Instant.now().plusSeconds(300))) throw invalidLocation();
        // Select the current owner and rendition in the write itself. A delayed save may arrive after a new one.
        jdbc.update("""
                INSERT INTO reading_progress(file_id, asset_id, version_id, rendition_fingerprint, location, updated_at)
                SELECT f.id, f.asset_id, f.content_version_id, :fingerprint, CAST(:location AS jsonb), :updatedAt
                FROM asset_files f
                WHERE f.id=:fileId AND f.asset_id=:assetId AND f.publication_state='VALID' AND f.media_format=:format
                  AND f.content_version_id IS NOT DISTINCT FROM CAST(:versionId AS uuid)
                  AND :fingerprint=COALESCE(f.content_hash, f.id::text || ':' || COALESCE(f.file_size::text, 'null'))
                ON CONFLICT (file_id) DO UPDATE SET asset_id=EXCLUDED.asset_id, version_id=EXCLUDED.version_id,
                    rendition_fingerprint=EXCLUDED.rendition_fingerprint, location=EXCLUDED.location,
                    updated_at=EXCLUDED.updated_at
                WHERE reading_progress.asset_id<>EXCLUDED.asset_id
                   OR reading_progress.version_id IS DISTINCT FROM EXCLUDED.version_id
                   OR reading_progress.rendition_fingerprint<>EXCLUDED.rendition_fingerprint
                   OR reading_progress.updated_at<EXCLUDED.updated_at
                """, fileParams(fileId, assetId, versionId).addValue("format", format)
                .addValue("fingerprint", location.path("renditionFingerprint").textValue())
                .addValue("location", location.toString()).addValue("updatedAt", OffsetDateTime.ofInstant(updatedAt, ZoneOffset.UTC)));
        return ResponseEntity.noContent().build();
    }

    private static MapSqlParameterSource fileParams(UUID fileId, UUID assetId, UUID versionId) {
        return new MapSqlParameterSource().addValue("fileId", fileId).addValue("assetId", assetId)
                .addValue("versionId", versionId);
    }

    private static boolean text(JsonNode object, String name, int maxLength) {
        String value = object.path(name).textValue();
        return value != null && !value.isBlank() && value.length() <= maxLength;
    }

    private static boolean integer(JsonNode object, String name, int minimum) {
        JsonNode value = object.path(name);
        return value.isIntegralNumber() && value.canConvertToInt() && value.intValue() >= minimum;
    }

    private static ResponseStatusException invalidLocation() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效的阅读位置");
    }

    private JsonNode parse(String value) {
        try {
            return json.readTree(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored reading progress", e);
        }
    }
}
