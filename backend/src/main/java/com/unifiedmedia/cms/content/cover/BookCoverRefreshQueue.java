package com.unifiedmedia.cms.content.cover;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.*;

/** Durable edit intent; execution and failures remain in the existing Run history. */
@Service @RequiredArgsConstructor
public class BookCoverRefreshQueue {
    private final JdbcTemplate jdbc;
    @Transactional(propagation=Propagation.MANDATORY)
    public void request(UUID version) {
        var owners=jdbc.queryForList("SELECT asset_id FROM asset_content_versions WHERE id=?",UUID.class,version);
        if(!owners.isEmpty())requestWork(owners.get(0));
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void requestWork(UUID assetId) {
        jdbc.update("""
            INSERT INTO book_cover_refresh(asset_id)
            SELECT m.asset_id FROM book_work_metadata m
            JOIN asset_attachments a ON a.id=m.cover_attachment_id
            WHERE m.asset_id=? AND a.generated_cover
            ON CONFLICT(asset_id) DO UPDATE SET requested=book_cover_refresh.requested+1,updated_at=CURRENT_TIMESTAMP
            """,assetId);
    }
    public record Intent(UUID assetId,long requested,long handled,UUID runId,Long generation){}
    public record View(String status,String failureCode,UUID jobId,UUID runId){}
    public View viewWork(UUID assetId) {
        var rows=jdbc.query("""
            SELECT CASE WHEN q.requested>q.handled AND q.failure_code='AUTOMATION_LOCKED' THEN 'PAUSED'
                WHEN q.requested>q.handled THEN 'PENDING' WHEN q.failure_code IS NOT NULL THEN 'FAILED' ELSE 'UPDATED' END,
                q.failure_code,r.job_id,q.run_id FROM book_cover_refresh q LEFT JOIN pipeline_runs r ON r.id=q.run_id
                WHERE q.asset_id=?
            """,(r,i)->new View(r.getString(1),r.getString(2),r.getObject(3,UUID.class),r.getObject(4,UUID.class)),assetId);
        return rows.isEmpty()?null:rows.get(0);
    }
    public View view(UUID version){
        var rows=jdbc.query("""
            SELECT CASE WHEN q.requested>q.handled AND q.failure_code='AUTOMATION_LOCKED' THEN 'PAUSED'
                WHEN q.requested>q.handled THEN 'PENDING' WHEN q.failure_code IS NOT NULL THEN 'FAILED' ELSE 'UPDATED' END,
                q.failure_code,r.job_id,q.run_id FROM book_cover_refresh q LEFT JOIN pipeline_runs r ON r.id=q.run_id
                JOIN asset_content_versions v ON v.asset_id=q.asset_id WHERE v.id=?
            """,(r,i)->new View(r.getString(1),r.getString(2),r.getObject(3,UUID.class),r.getObject(4,UUID.class)),version);
        return rows.isEmpty()?null:rows.get(0);
    }
    public List<Intent> pending(){return jdbc.query("""
        SELECT asset_id,requested,handled,run_id,run_generation FROM book_cover_refresh
        WHERE requested>handled ORDER BY updated_at,asset_id LIMIT 40
        """,(r,i)->new Intent(r.getObject(1,UUID.class),r.getLong(2),r.getLong(3),r.getObject(4,UUID.class),r.getObject(5,Long.class)));}
    public void follow(Intent intent,UUID run){jdbc.update("UPDATE book_cover_refresh SET run_id=?,run_generation=?,failure_code=NULL,updated_at=CURRENT_TIMESTAMP WHERE asset_id=?",run,intent.requested(),intent.assetId());}
    public void finish(Intent intent,long generation,String code){jdbc.update("UPDATE book_cover_refresh SET handled=GREATEST(handled,LEAST(?,requested)),failure_code=?,updated_at=CURRENT_TIMESTAMP WHERE asset_id=?",generation,code,intent.assetId());}
    public void paused(Intent intent){jdbc.update("UPDATE book_cover_refresh SET failure_code='AUTOMATION_LOCKED',updated_at=CURRENT_TIMESTAMP WHERE asset_id=? AND requested>handled",intent.assetId());}
}
