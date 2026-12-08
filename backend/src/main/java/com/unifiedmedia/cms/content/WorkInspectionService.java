package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.content.cover.BookCoverRefreshService;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.util.*;

/** Books currently have a defined core-content contract. Other media are not guessed. */
@Service @RequiredArgsConstructor
public class WorkInspectionService {
    private final JdbcTemplate jdbc;
    private final BookContentService content;
    private final ResourceHealthService health;
    private final AttachmentFileRecovery imageRecovery;
    private final BookCoverRefreshService generatedCovers;
    private final PipelineRunExecutor executor;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;

    public WorkHealthPolicy.Outcome inspect(UUID work,boolean repair) {
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM ("+LibraryAssetScope.BOOK_IDS+") works WHERE id=?)",Boolean.class,work)))
            throw new IllegalArgumentException("该记录尚未成为库内作品");
        var versions=jdbc.queryForList("SELECT id FROM asset_content_versions WHERE asset_id=? ORDER BY created_at,id",UUID.class,work);
        var states=new ArrayList<String>();boolean exhausted=repair;
        for(var version:versions) {
            String state;
            try {state=(repair?content.checkAndRepair(work,version):content.check(work,version)).name();}
            catch(RuntimeException unavailable){state="UNAVAILABLE";}
            states.add(state);
        }
        // Do not call an unsupported conversion/registered original a dead end.
        if(!states.contains("AVAILABLE") && repair)exhausted=noUsableRecoverySourceConfirmed(work);
        var metadata=jdbc.queryForList("SELECT title,cover_attachment_id FROM book_work_metadata WHERE asset_id=?",work);
        if(metadata.isEmpty()) {
            var outcome=WorkHealthPolicy.book(states,"MISSING",false,exhausted,false);
            return "INCOMPLETE".equals(outcome.state())
                    ?new WorkHealthPolicy.Outcome("INCOMPLETE","作品资料缺失，正文可正常使用；可到作品页补充资料",false)
                    :outcome;
        }
        String title=Objects.toString(metadata.get(0).get("title"),"");
        UUID cover=(UUID)metadata.get(0).get("cover_attachment_id");
        String coverState=cover==null?"MISSING":"UNAVAILABLE";boolean pending=false;
        String repairMessage=repair&&cover==null?"正文可用，尚未登记封面；可到作品页补充封面":null;
        if(cover!=null) {
            UUID version=jdbc.queryForList("SELECT version_id FROM version_attachments WHERE attachment_id=? ORDER BY version_id LIMIT 1",UUID.class,cover).stream().findFirst().orElse(null);
            var ref=new ResourceHealthService.Ref(work,version,cover,"IMAGE");
            try {
                coverState=health.check(ref,false).state();
                if(repair && states.contains("AVAILABLE") && "MISSING".equals(coverState)) {
                    boolean generated=Boolean.TRUE.equals(jdbc.queryForObject("SELECT generated_cover FROM asset_attachments WHERE id=?",Boolean.class,cover));
                    if(generated) {
                        var submission=generatedCovers.prepareRepair(work,version,cover);
                        if(submission!=null)pending=executor.dispatch("start",submission.runId(),submission.taskId(),()->executor.executeRun(submission.runId()));
                    }else {
                        imageRecovery.restore(work,cover);coverState=health.check(ref,false).state();
                        if(!"AVAILABLE".equals(coverState))repairMessage="未能恢复原封面，正文可正常使用；可到作品页补充封面";
                    }
                }
            }catch(BookCoverRefreshService.RefreshActiveException active){pending=true;}
            catch(BookCoverRefreshService.RefreshLockedException locked){repairMessage="封面已锁定，未自动重新生成；正文可正常使用";}
            catch(RuntimeException unavailable){if(repair)repairMessage="本次未能恢复封面，正文可正常使用；稍后可重试";}
        }
        if(!"AVAILABLE".equals(coverState))pending=pending||Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM pipeline_tasks t JOIN pipeline_runs r ON r.id=t.run_id
            WHERE t.asset_id=? AND r.job_configs_snapshot->>'product.id'='book-cover-refresh'
              AND r.status IN ('QUEUED','RUNNING','PENDING_ARBITRATION','CANCELLING')
              AND t.status NOT IN ('SUCCESS','WARN','FAILED','CANCELLED','SKIPPED'))
            """,Boolean.class,work));
        var outcome=WorkHealthPolicy.book(states,coverState,!title.isBlank(),exhausted,false);
        if(pending && "INCOMPLETE".equals(outcome.state()))return new WorkHealthPolicy.Outcome("INCOMPLETE","正文可用，封面正在重新生成",false,true);
        if(repairMessage!=null&&"INCOMPLETE".equals(outcome.state())&&!title.isBlank())return new WorkHealthPolicy.Outcome("INCOMPLETE",repairMessage,false);
        return outcome;
    }

    /** Conservative, fresh proof. A readable, inaccessible or unsupported source is NOT exhausted. */
    public boolean confirmUnrecoverable(UUID work) {
        var versions=jdbc.queryForList("SELECT id FROM asset_content_versions WHERE asset_id=?",UUID.class,work);
        for(var version:versions) {
            var state=content.check(work,version).name();
            if(!"MISSING".equals(state)&&!"CORRUPT".equals(state))return false;
        }
        return noUsableRecoverySourceConfirmed(work);
    }

    public boolean noUsableRecoverySourceConfirmed(UUID work) {
        var locators=jdbc.queryForList("""
            SELECT storage_node_id,resource_address address,raw_content_hash expected_hash FROM asset_source_bindings WHERE asset_id=?
            UNION SELECT storage_node_id,remote_path,content_hash FROM asset_files WHERE asset_id=? AND publication_purpose IS DISTINCT FROM 'BOOK_DOCUMENT'
            """,work,work);
        for(var row:locators) {
            var node=nodes.findById((UUID)row.get("storage_node_id")).orElse(null);
            if(node==null||Boolean.TRUE.equals(node.getIsMaintaining()))return false;
            String address=(String)row.get("address");if(address==null)return false;
            try {
                var adapter=adapters.getAdapter(node.getProviderType());
                if("LOCAL".equals(node.getProviderType())) {
                    Path file=Path.of(address);
                    if(!Files.isDirectory(file.getParent())||!Files.isReadable(file.getParent()))return false;
                    try {
                        var attributes=Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes.class);
                        String expected=Objects.toString(row.get("expected_hash"),"");
                        if(!attributes.isRegularFile()||!Files.isReadable(file)||attributes.size()>256L*1024*1024
                                ||!expected.matches("[0-9a-f]{64}"))return false;
                        if(expected.equals(com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(file)))return false;
                        // Changed bytes no longer represent this edition. Never remove that source.
                    }
                    catch(NoSuchFileException absent){/* parent remains reachable */}
                }else if(!adapter.testConnection(node).success()||adapter.exists(node,address))return false;
            }catch(Exception uncertain){return false;}
        }
        return true;
    }
}
