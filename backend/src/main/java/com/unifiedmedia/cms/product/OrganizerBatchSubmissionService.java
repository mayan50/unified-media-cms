package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.RunTriggerType;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Callers hold connection -> rule locks and supply the stable, revalidated slice.
 * The batch and every input's dedup receipt commit or roll back together. */
@Service @RequiredArgsConstructor
public class OrganizerBatchSubmissionService {
    private final ProductService products;
    private final PipelineRunRepository runs;
    private final JdbcTemplate jdbc;

    @Transactional(propagation=Propagation.MANDATORY)
    public ProductService.Submission submit(UUID ruleId,StorageNode node,String directory,List<VfsFile> files,RunTriggerType trigger) {
        if(files.isEmpty())throw new IllegalArgumentException("整理批次不能为空");
        var paths=files.stream().map(VfsFile::getRemotePath).toList();
        ProductJobRequest.StoragePath output=null;
        String sourceAction="NONE";
        var targetLibs=jdbc.queryForList("SELECT target_library_id FROM organizer_directory_watches WHERE id=?",UUID.class,ruleId);
        UUID targetLibraryId=targetLibs.isEmpty()?null:targetLibs.get(0);
        if(targetLibraryId!=null) {
            var targetDirs=jdbc.queryForList("""
                    SELECT storage_node_id, root_path FROM media_library_directories
                    WHERE library_id = ? AND role = 'MEDIA_FORMAL'
                    ORDER BY id ASC LIMIT 1
                    """,targetLibraryId);
            if(targetDirs.isEmpty())throw new IllegalStateException("自动整理规则指定的目标资源库缺少正式存储目录");
            output=new ProductJobRequest.StoragePath(
                    (UUID)targetDirs.get(0).get("storage_node_id"),
                    String.valueOf(targetDirs.get(0).get("root_path")));
            sourceAction="COPY";
        }
        var request=output==null
                ?new ProductJobRequest(null,new ProductJobRequest.StoragePath(node.getId(),directory),Map.of(),Map.of(),paths)
                :new ProductJobRequest(null,new ProductJobRequest.StoragePath(node.getId(),directory),Map.of(),Map.of(),paths,Map.of(),null,null,output,sourceAction);
        var result=products.submit("novel-organizer",request,trigger);
        runs.flush();
        for(var file:files)jdbc.update("""
            INSERT INTO organizer_directory_observations(watch_id,path_hash,path,size_bytes,modified_millis,state,job_id,run_id)
            VALUES(?,?,?,?,?,'SUBMITTED',?,?) ON CONFLICT(watch_id,path_hash) DO UPDATE SET
            state='SUBMITTED',size_bytes=EXCLUDED.size_bytes,modified_millis=EXCLUDED.modified_millis,job_id=EXCLUDED.job_id,run_id=EXCLUDED.run_id
            """,ruleId,OrganizerDirectoryWatchService.pathHash(node.getId(),file.getRemotePath()),file.getRemotePath(),
                file.getSize(),file.getLastModifiedTime(),result.jobId(),result.runId());
        return result;
    }
}
