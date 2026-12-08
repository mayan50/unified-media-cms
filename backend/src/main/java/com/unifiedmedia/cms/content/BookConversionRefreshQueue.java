package com.unifiedmedia.cms.content;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.UUID;

/** Durable edit intents, not another execution state machine. No body/config values are stored. */
@Service
@RequiredArgsConstructor
public class BookConversionRefreshQueue {
    private final JdbcTemplate jdbc;

    /** Must commit/roll back with the edit. Never creates a format the edition did not have. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void request(UUID versionId) {
        jdbc.update("""
                INSERT INTO book_conversion_refresh(version_id)
                SELECT ? WHERE EXISTS(SELECT 1 FROM asset_files WHERE content_version_id=?
                    AND publication_purpose='CONVERSION')
                ON CONFLICT(version_id) DO UPDATE SET requested=book_conversion_refresh.requested+1,
                    updated_at=CURRENT_TIMESTAMP
                """,versionId,versionId);
    }

    public record Intent(UUID versionId,UUID assetId,long requested,long handled,UUID runId,Long runGeneration) { }
    public record View(String status,String failureCode,UUID jobId,UUID runId) { }

    /** Only fixed status/codes and existing history locators; never resource paths or exception text. */
    public View view(UUID versionId) {
        var results=jdbc.query("""
                SELECT CASE WHEN q.handled<q.requested THEN 'PENDING'
                    WHEN q.failure_code IS NOT NULL THEN 'FAILED' ELSE 'UPDATED' END,
                    q.failure_code,
                    CASE WHEN q.handled<q.requested AND (q.run_generation IS NULL OR q.run_generation<=q.handled) THEN NULL ELSE r.job_id END,
                    CASE WHEN q.handled<q.requested AND (q.run_generation IS NULL OR q.run_generation<=q.handled) THEN NULL ELSE q.run_id END
                FROM book_conversion_refresh q LEFT JOIN pipeline_runs r ON r.id=q.run_id WHERE q.version_id=?
                    AND EXISTS(SELECT 1 FROM asset_files f WHERE f.content_version_id=q.version_id
                        AND f.publication_purpose='CONVERSION')
                """,(r,i)->new View(r.getString(1),r.getString(2),r.getObject(3,UUID.class),r.getObject(4,UUID.class)),versionId);
        return results.isEmpty()?null:results.get(0);
    }

    public List<Intent> pending() {
        return jdbc.query("""
                SELECT q.version_id,v.asset_id,q.requested,q.handled,q.run_id,q.run_generation
                FROM book_conversion_refresh q JOIN asset_content_versions v ON v.id=q.version_id
                WHERE q.handled<q.requested ORDER BY q.updated_at,q.version_id LIMIT 40
                """,(r,i)->new Intent(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getLong(3),
                    r.getLong(4),r.getObject(5,UUID.class),r.getObject(6,Long.class)));
    }

    public void follow(Intent intent,UUID runId) {
        jdbc.update("""
                UPDATE book_conversion_refresh SET run_id=?,run_generation=?,failure_code=NULL,
                    updated_at=CURRENT_TIMESTAMP WHERE version_id=? AND handled<?
                """,runId,intent.requested(),intent.versionId(),intent.requested());
    }

    public void finish(Intent intent,long generation,String failureCode) {
        jdbc.update("""
                UPDATE book_conversion_refresh SET handled=GREATEST(handled,LEAST(?,requested)),
                    failure_code=?,updated_at=CURRENT_TIMESTAMP WHERE version_id=?
                """,generation,failureCode,intent.versionId());
    }

    public void clearRun(Intent intent) {
        jdbc.update("UPDATE book_conversion_refresh SET run_id=NULL,run_generation=NULL WHERE version_id=? AND run_id=?",
                intent.versionId(),intent.runId());
    }

    public void defer(Intent intent) {
        jdbc.update("UPDATE book_conversion_refresh SET updated_at=CURRENT_TIMESTAMP WHERE version_id=?",intent.versionId());
    }

    public List<String> existingFormats(UUID versionId) {
        return jdbc.queryForList("SELECT DISTINCT media_format FROM asset_files WHERE content_version_id=? AND publication_purpose='CONVERSION' ORDER BY media_format",String.class,versionId);
    }

    public UUID activeRun(UUID versionId) {
        var runs=jdbc.queryForList("""
                SELECT DISTINCT r.id FROM pipeline_runs r JOIN pipeline_tasks t ON t.run_id=r.id
                WHERE t.content_version_id=? AND r.job_configs_snapshot->>'product.id'='book-conversion'
                AND r.status IN ('QUEUED','RUNNING','PENDING_ARBITRATION','CANCELLING')
                AND t.status NOT IN ('SUCCESS','WARN','FAILED','CANCELLED','SKIPPED') LIMIT 1
                """,UUID.class,versionId);
        return runs.isEmpty()?null:runs.get(0);
    }

    /** A separately retried publication may repair a failed refresh. Verify its
     * current input fingerprint on the next poll, not by assuming publication is fresh. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void published(UUID versionId) {
        jdbc.update("""
                UPDATE book_conversion_refresh SET requested=requested+1,updated_at=CURRENT_TIMESTAMP
                WHERE version_id=? AND failure_code IS NOT NULL AND handled=requested
                """,versionId);
    }

    public void verifiedAvailable(UUID versionId) {
        // A newer edit must not be acknowledged by a read that started earlier.
        jdbc.update("""
                UPDATE book_conversion_refresh q SET
                    requested=CASE WHEN (SELECT count(DISTINCT f.media_format) FROM asset_files f WHERE f.content_version_id=q.version_id AND f.publication_purpose='CONVERSION')>1 THEN q.requested+1 ELSE q.requested END,
                    failure_code=CASE WHEN (SELECT count(DISTINCT f.media_format) FROM asset_files f WHERE f.content_version_id=q.version_id AND f.publication_purpose='CONVERSION')>1 THEN q.failure_code ELSE NULL END,
                    updated_at=CURRENT_TIMESTAMP
                WHERE q.version_id=? AND q.handled=q.requested AND q.failure_code IS NOT NULL
                """,versionId);
    }
}
