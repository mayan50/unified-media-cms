package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.LibraryAssetScope;
import com.unifiedmedia.cms.service.AssetService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** A preview freezes exact works; cleanup suggestions never constrain explicit user deletion. */
@Service @RequiredArgsConstructor
public class WorkMaintenanceDeletion {
    private final JdbcTemplate jdbc;
    private final AssetRepository assets;
    private final AssetService assetService;
    private final WorkInspectionService inspection;
    private final PlatformTransactionManager transactions;
    public record Target(UUID assetId,String title,String token){}
    public record Result(UUID assetId,boolean removed,String message){}

    public List<Target> preview(List<UUID> ids,boolean cleanupAll){
        if(!cleanupAll&&(ids==null||ids.isEmpty()||ids.size()>1000||ids.stream().anyMatch(Objects::isNull)))throw new IllegalArgumentException("请选择作品");
        var selected=cleanupAll?jdbc.queryForList("SELECT q.asset_id FROM work_maintenance q WHERE q.asset_id IN ("+LibraryAssetScope.BOOK_IDS+") AND q.cleanup_eligible AND q.state='UNUSABLE' AND NOT q.requested AND q.lease_id IS NULL ORDER BY q.asset_id",UUID.class):ids.stream().distinct().sorted().toList();
        return selected.stream().map(this::target).filter(Objects::nonNull).toList();
    }
    public List<Result> delete(List<Target> selection,boolean cleanupOnly){
        if(selection==null||selection.isEmpty()||selection.size()>100||selection.stream().anyMatch(t->t==null||t.assetId()==null||t.token()==null))throw new IllegalArgumentException("删除范围无效");
        var results=new ArrayList<Result>();
        for(var expected:selection)try {
            if(cleanupOnly) {
                var fresh=inspection.inspect(expected.assetId(),true);
                if(!fresh.cleanupEligible()){
                    results.add(new Result(expected.assetId(),false,"作品可恢复或状态尚不能确认，已保留；仍可由你主动选择删除"));continue;
                }
            }
            new TransactionTemplate(transactions).executeWithoutResult(s->{
                assets.lockContentOwner(expected.assetId()).orElseThrow();
                var current=target(expected.assetId());
                if(current==null||!current.token().equals(expected.token()))throw new IllegalStateException("作品已变化");
                // Recheck while holding the owner lock; a source or edition may have
                // returned since the preview or the preceding recovery attempt.
                if(cleanupOnly && !inspection.confirmUnrecoverable(expected.assetId()))throw new IllegalStateException("恢复条件已变化");
                assetService.deleteAsset(expected.assetId());
            });
            results.add(new Result(expected.assetId(),true,"作品已移除；专属文件进入后台清理，离线或共享文件不会误报已删除"));
        }catch(RuntimeException unavailable){results.add(new Result(expected.assetId(),false,"本项未删除，作品可能已变化或正在处理，请刷新后重试"));}
        return List.copyOf(results);
    }
    private Target target(UUID id){
        var rows=jdbc.queryForList("""
            SELECT coalesce(m.title,a.title,'') title,a.updated_at,a.selected_content_version_id,
              (SELECT coalesce(string_agg(v.id::text||':'||v.row_version::text||':'||v.document_file_id::text,',' ORDER BY v.id),'') FROM asset_content_versions v WHERE v.asset_id=a.id) versions,
              (SELECT coalesce(string_agg(i.id::text||':'||coalesce(i.content_hash,''),',' ORDER BY i.id),'') FROM asset_attachments i WHERE i.asset_id=a.id) images,
              m.row_version metadata_revision
            FROM assets a LEFT JOIN book_work_metadata m ON m.asset_id=a.id WHERE a.id=? AND a.id IN (%s)
            """.formatted(LibraryAssetScope.BOOK_IDS),id);
        if(rows.isEmpty())return null;
        var row=rows.get(0);
        try {
            String input=id+":"+row.get("updated_at")+":"+row.get("selected_content_version_id")+":"+row.get("versions")+":"+row.get("images")+":"+row.get("metadata_revision");
            return new Target(id,Objects.toString(row.get("title"),""),HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))));
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
}
