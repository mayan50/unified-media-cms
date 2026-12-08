package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Conservative preflight for the ordinary product, never a graph-wide execution shortcut. */
@Service @RequiredArgsConstructor
public class BookInputReuseService {
    private final JdbcTemplate jdbc;
    private final PipelineTaskRepository tasks;
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final BookContentService content;
    private final SourceDocumentRecovery recovery;
    private final ResourceHealthService health;
    private final BookConversionRefreshQueue conversions;
    private final com.unifiedmedia.cms.content.cover.BookCoverRefreshQueue covers;

    @Transactional
    public Optional<UUID> reuse(UUID taskId,UUID runId,VfsFile input) {
        if(runId==null || input==null || input.getContentHash()==null) return Optional.empty();
        // Serialize the final reuse decision with cancellation; no parent writes or new execution engine.
        var run=jdbc.query("SELECT status,job_configs_snapshot->>'product.id',job_configs_snapshot->>'product.fullReprocess' FROM pipeline_runs WHERE id=? FOR UPDATE",
                (r,i)->List.of(r.getString(1),Objects.toString(r.getString(2),""),Objects.toString(r.getString(3),"")),runId);
        if(run.size()!=1 || !"novel-organizer".equals(run.get(0).get(1)) || "true".equals(run.get(0).get(2))) return Optional.empty();
        if(List.of("CANCELLING","CANCELLED").contains(run.get(0).get(0)))
            throw new com.unifiedmedia.cms.pipeline.run.PipelineCancellationException(runId,
                com.unifiedmedia.cms.entity.PipelineRunStatus.valueOf(run.get(0).get(0)),"运行已请求取消");
        var task=tasks.lockById(taskId).orElseThrow();
        // Retries and manual arbitration must follow their existing bound execution, not bypass it.
        if(task.getAssetId()!=null || task.getContentVersionSnapshot()!=null || task.getWorkingMetadata()!=null)
            return Optional.empty();
        var candidates=jdbc.query("""
            SELECT DISTINCT v.id FROM asset_content_versions v
            JOIN asset_source_bindings b ON b.content_version_id=v.id AND b.asset_id=v.asset_id
            WHERE b.raw_content_hash=? AND EXISTS (
                SELECT 1 FROM pipeline_tasks t JOIN pipeline_runs old ON old.id=t.run_id
                JOIN pipeline_runs current ON current.id=?
                WHERE t.content_version_id=v.id AND t.asset_id=v.asset_id AND t.status='SUCCESS'
                AND t.input_content_hash=? AND old.job_configs_snapshot->>'product.id'='novel-organizer'
                AND old.book_plan IS NOT NULL AND old.book_plan=current.book_plan)
            ORDER BY v.id LIMIT 2
            """,(r,i)->r.getObject(1,UUID.class),input.getContentHash(),runId,input.getContentHash());
        if(candidates.size()!=1) return Optional.empty(); // ambiguity, including already duplicated works, is never merged
        var version=versions.findById(candidates.get(0)).orElseThrow();
        assets.lockContentOwner(version.getAssetId()).orElseThrow();
        // Actual frozen interpretation must agree, not just the raw bytes or filename.
        var document=input.getLocalPath()==null ? Optional.<com.unifiedmedia.cms.pipeline.payload.BookDocument>empty()
                : recovery.readSnapshot(java.nio.file.Path.of(input.getLocalPath()),input.getContentHash(),version);
        if(document.isEmpty()) return Optional.empty();
        if(document.get().packageReference()!=null)document.get().packageReference().close();
        content.bindVerifiedInput(version.getAssetId(),version.getId(),input);
        if(content.checkAndRepair(version.getAssetId(),version.getId())!=ContentResourceException.State.AVAILABLE) return Optional.empty();
        boolean complete=health.allNonBodyResourcesAvailable(version.getAssetId(),version.getId());
        task.setAssetId(version.getAssetId());task.setContentVersionId(version.getId());task.setInputContentHash(input.getContentHash());
        task.setContentVersionSnapshot(Map.of("versionId",version.getId().toString(),"contentHash",version.getContentHash(),"reused",complete,"requiresResourceRepair",!complete));
        tasks.saveAndFlush(task);
        if(!complete) {
            // Preserve the proven edition while the fixed stages repair missing resources.
            // A new alias is not another edition just because an auxiliary file disappeared.
            input.setFileName(version.getLogicalName());
            return Optional.empty();
        }
        return Optional.of(version.getId());
    }

    /** After normal publication, retain a visible warning and repair intent for remaining auxiliary resources. */
    @Transactional
    public boolean finishRecovery(UUID taskId) {
        var task=tasks.lockById(taskId).orElseThrow();
        if(task.getContentVersionSnapshot()==null || !Boolean.TRUE.equals(task.getContentVersionSnapshot().get("requiresResourceRepair"))) return false;
        var version=versions.findById(task.getContentVersionId()).orElseThrow();
        assets.lockContentOwner(version.getAssetId()).orElseThrow();
        var resources=jdbc.query("""
            SELECT id,'GENERATED' FROM asset_files WHERE content_version_id=? AND publication_purpose='CONVERSION'
            UNION ALL SELECT a.id,'IMAGE' FROM version_attachments va JOIN asset_attachments a ON a.id=va.attachment_id WHERE va.version_id=?
            """,(r,i)->new ResourceHealthService.Ref(version.getAssetId(),version.getId(),r.getObject(1,UUID.class),r.getString(2)),version.getId(),version.getId());
        boolean incomplete=false;
        for(var ref:resources) {
            var result=health.check(ref,false);
            if(!"AVAILABLE".equals(result.state())) incomplete=true;
            if(!"MISSING".equals(result.state())) continue;
            if("GENERATED".equals(ref.kind()) && health.canRegenerate(ref)) conversions.request(version.getId());
            if("IMAGE".equals(ref.kind()) && ref.resourceId().equals(version.getCoverAttachmentId())
                    && Boolean.TRUE.equals(jdbc.queryForObject("SELECT generated_cover FROM asset_attachments WHERE id=?",Boolean.class,ref.resourceId()))) covers.request(version.getId());
        }
        if(incomplete) {task.setErrorMessage("已有正文和资料保留；部分图片或生成文件仍待补救，请查看资源检查与处理记录");tasks.saveAndFlush(task);}
        return incomplete;
    }
}
