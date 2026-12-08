package com.unifiedmedia.cms.content;

import lombok.RequiredArgsConstructor;
import com.unifiedmedia.cms.repository.LibraryAssetScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.*;

@Service @RequiredArgsConstructor
public class WorkMaintenanceQueue {
    private static final String BOOK_SCOPE="a.id IN ("+LibraryAssetScope.BOOK_IDS+")";
    private final JdbcTemplate jdbc;
    public record Claim(UUID assetId,UUID lease,boolean repair){}
    public record Work(UUID assetId,String title,String state,String message,boolean cleanupEligible,LocalDateTime checkedAt,boolean pending){}
    public record Page(List<Work> items,long total,long pending,long unconfirmed,long libraryIssues,long libraryUnconfirmed,long libraryCleanup,int page,int size){}
    public void discover(){jdbc.update("INSERT INTO work_maintenance(asset_id) SELECT a.id FROM assets a WHERE "+BOOK_SCOPE
        +" AND NOT EXISTS(SELECT 1 FROM work_maintenance q WHERE q.asset_id=a.id) ORDER BY a.id LIMIT 100 ON CONFLICT DO NOTHING");}
    @Transactional
    public int request(List<UUID> ids,boolean all,boolean repair) {
        if(!all&&(ids==null||ids.isEmpty()||ids.size()>1000||ids.stream().anyMatch(Objects::isNull)))throw new IllegalArgumentException("请选择作品");
        String scope=all?"":" AND a.id IN ("+String.join(",",Collections.nCopies(ids.size(),"?"))+")";
        Object[] args=all?new Object[0]:ids.toArray();
        jdbc.update("INSERT INTO work_maintenance(asset_id) SELECT a.id FROM assets a WHERE "+BOOK_SCOPE+scope+" ON CONFLICT DO NOTHING",args);
        var params=new ArrayList<Object>();params.add(repair);Collections.addAll(params,args);
        return jdbc.update("UPDATE work_maintenance q SET requested=true,repair_requested=repair_requested OR ?,next_check_at=CURRENT_TIMESTAMP FROM assets a WHERE a.id=q.asset_id AND "+BOOK_SCOPE
                +scope+" AND (NOT q.requested OR NOT q.repair_requested)",params.toArray());
    }
    @Transactional
    public Claim claim() {
        UUID token=UUID.randomUUID();
        var rows=jdbc.query("""
            UPDATE work_maintenance q SET lease_id=?,lease_until=CURRENT_TIMESTAMP+interval '10 minutes',requested=false,repair_requested=false
            FROM (SELECT asset_id,repair_requested OR repair_after IS NULL OR repair_after<=CURRENT_TIMESTAMP repair
              FROM work_maintenance WHERE next_check_at<=CURRENT_TIMESTAMP
                AND asset_id IN (%s)
                AND (lease_id IS NULL OR lease_until<CURRENT_TIMESTAMP)
              ORDER BY requested DESC,next_check_at,asset_id FOR UPDATE SKIP LOCKED LIMIT 1) due
            WHERE q.asset_id=due.asset_id RETURNING q.asset_id,due.repair
            """.formatted(LibraryAssetScope.BOOK_IDS),(r,i)->new Claim(r.getObject(1,UUID.class),token,r.getBoolean(2)),token);
        return rows.isEmpty()?null:rows.get(0);
    }
    public void finish(Claim claim,WorkHealthPolicy.Outcome outcome){
        jdbc.update("""
            UPDATE work_maintenance SET state=?,message=?,cleanup_eligible=?,checked_at=CURRENT_TIMESTAMP,
              next_check_at=CURRENT_TIMESTAMP+CASE WHEN requested THEN interval '0 seconds' WHEN ? THEN interval '1 minute' WHEN ?='UNCONFIRMED' THEN interval '30 minutes' ELSE interval '24 hours' END,
              repair_after=CASE WHEN ? THEN CURRENT_TIMESTAMP+interval '6 hours' ELSE repair_after END,
              lease_id=NULL,lease_until=NULL WHERE asset_id=? AND lease_id=?
            """,outcome.state(),outcome.message(),outcome.cleanupEligible(),outcome.pending(),outcome.state(),claim.repair(),claim.assetId(),claim.lease());
    }
    public Page list(String search,int page,int size){
        if(search==null||search.length()>1024||page<0||size<1||size>100)throw new IllegalArgumentException("查询范围不合法");
        String where=" FROM work_maintenance q JOIN assets a ON a.id=q.asset_id LEFT JOIN book_work_metadata m ON m.asset_id=a.id WHERE "+BOOK_SCOPE+" AND q.state IN ('INCOMPLETE','UNUSABLE','UNCONFIRMED') AND position(lower(?) in lower(coalesce(m.title,a.title,'')))>0";
        long total=jdbc.queryForObject("SELECT count(*)"+where,Long.class,search.strip());
        var rows=jdbc.query("SELECT a.id,coalesce(m.title,a.title,''),q.state,q.message,q.cleanup_eligible,q.checked_at,(q.requested OR q.lease_id IS NOT NULL)"+where
                +" ORDER BY CASE q.state WHEN 'UNUSABLE' THEN 0 WHEN 'INCOMPLETE' THEN 1 ELSE 2 END,coalesce(m.title,a.title,''),a.id LIMIT ? OFFSET ?",
                (r,i)->new Work(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getString(4),r.getBoolean(5),r.getObject(6,LocalDateTime.class),r.getBoolean(7)),search.strip(),size,(long)page*size);
        long pending=jdbc.queryForObject("SELECT count(*) FROM work_maintenance q JOIN assets a ON a.id=q.asset_id WHERE "+BOOK_SCOPE+" AND (q.requested OR q.lease_id IS NOT NULL)",Long.class);
        long unknown=jdbc.queryForObject("SELECT count(*) FROM assets a LEFT JOIN work_maintenance q ON q.asset_id=a.id WHERE "+BOOK_SCOPE+" AND q.state IS NULL",Long.class);
        // 全库问题计数不受 search 影响：已检查出问题的作品在搜索零命中时仍要能触发全库修复与清理。
        // UNCONFIRMED 是「已检查但暂时无法确认」（离线、权限、连接问题），若不计入则只剩这类作品时
        // 三个数全为零、全库重试被误禁用，用户只能先清搜索才能重试。它是否可清理仍由 cleanup_eligible
        // 单独判断（不随这里放宽），所以纳入重试范围不会把暂时无法确认的作品列进清理建议。
        long[] checked=jdbc.queryForObject("SELECT count(*) FILTER (WHERE q.state IN ('INCOMPLETE','UNUSABLE')),"
                +" count(*) FILTER (WHERE q.state='UNCONFIRMED') FROM work_maintenance q JOIN assets a ON a.id=q.asset_id WHERE "+BOOK_SCOPE,
                (r,i)->new long[]{r.getLong(1),r.getLong(2)});
        // 清理入口按「真的能清」判断，条件与 WorkMaintenanceDeletion.preview(all) 完全一致：
        // 只有已确认不可恢复、未被排队或占用的作品才计入，避免点进去才发现没有目标。
        long cleanup=jdbc.queryForObject("SELECT count(*) FROM work_maintenance q JOIN assets a ON a.id=q.asset_id WHERE "+BOOK_SCOPE
                +" AND q.cleanup_eligible AND q.state='UNUSABLE' AND NOT q.requested AND q.lease_id IS NULL",Long.class);
        return new Page(rows,total,pending,unknown,checked[0]+checked[1],checked[1],cleanup,page,size);
    }
}
