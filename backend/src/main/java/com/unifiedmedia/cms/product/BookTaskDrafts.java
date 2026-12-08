package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.BookVersionDraftService;
import com.unifiedmedia.cms.content.TaskInputEvidenceService;
import com.unifiedmedia.cms.content.TaskMetadataStagingService;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.BookDetailDraft;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.run.PipelineCancellationException;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;

/** Short task transactions for the fixed workflow; no plugin calls or external IO under these locks. */
@Service
@RequiredArgsConstructor
public class BookTaskDrafts {
    private final PipelineRunRepository runs;
    private final PipelineTaskRepository tasks;
    private final AssetRepository assets;
    private final TaskInputEvidenceService evidence;
    private final BookInputOwnership ownership;
    private final TaskMetadataStagingService staging;
    private final BookVersionDraftService registered;
    @org.springframework.beans.factory.annotation.Autowired
    private BookFragmentOwnership fragments;

    public record State(UUID runId, UUID taskId, UUID assetId, UUID versionId,
                        String inputHash, AssetDraft asset, BookDetailDraft book) {
        public State {
            Objects.requireNonNull(runId); Objects.requireNonNull(taskId); Objects.requireNonNull(assetId);
            Objects.requireNonNull(inputHash); Objects.requireNonNull(asset); Objects.requireNonNull(book);
        }
    }

    /** Called only after the current source bytes have been read and hashed. */
    @Transactional
    public State prepare(UUID runId, UUID taskId, VfsFile input) {
        return prepare(runId,taskId,input,null);
    }

    @Transactional
    public State prepare(UUID runId,UUID taskId,VfsFile input,ConfirmedFragments.Part fragment) {
        Objects.requireNonNull(input);
        if(input.getContentHash()==null || !input.getContentHash().matches("[0-9a-f]{64}"))
            throw new IllegalStateException("无法核实本次来源内容，请重试读取文件");
        var locked=lock(runId,taskId);
        var task=locked.task();
        if(!Objects.equals(task.getFilePath(),input.getRemotePath())
                || !Objects.equals(locked.run().getInputStorageNodeIdSnapshot(),input.getStorageNodeId()))
            throw new IllegalStateException("输入文件不属于本次任务");
        evidence.prepare(taskId,input);
        if(fragment!=null&&(!fragment.path().equals(input.getRemotePath())||!fragment.sha256().equals(input.getContentHash())))
            throw new IllegalStateException("分段内容已变化，请重新检查并确认分段关系");
        if(task.getContentVersionSnapshot()!=null && task.getContentVersionId()==null)
            throw new IllegalStateException("本次记录对应的正文版本已删除");
        if(task.getAssetId()==null) {
            var configs=locked.run().getJobConfigsSnapshot();
            var owner=configs!=null && configs.containsKey(BookArchiveCorrection.KEY)
                    ? ownership.createProvisional(input)
                    : fragment==null?ownership.resolve(input):fragments.resolve(input,fragment);
            task.setAssetId(owner.getId());
            tasks.saveAndFlush(task);
        }
        if(fragment!=null) {
            var snapshots=new java.util.LinkedHashMap<String,Object>(task.getOrganizationOutcome()==null?java.util.Map.of():task.getOrganizationOutcome());
            var info=java.util.Map.<String,Object>of("cohort",fragment.cohort(),"title",fragment.title(),"ordinal",fragment.ordinal(),"kind",fragment.kind(),"sha256",fragment.sha256());
            if(snapshots.containsKey("fragment")&&!snapshots.get("fragment").equals(info))throw new IllegalStateException("任务分段声明已变化，请新建整理任务");
            snapshots.put("fragment",info);task.setOrganizationOutcome(snapshots);tasks.saveAndFlush(task);
        }
        var owner=assets.lockContentOwner(task.getAssetId()).orElseThrow(()->new IllegalStateException("作品不存在"));
        if(task.getContentVersionId()!=null) {
            var values=registered.readRegistered(owner.getId(),task.getContentVersionId());
            TaskResultSummary.captureCommitted(task,input,values.asset(),values.detail());
            return state(task,values.asset(),values.detail());
        }
        var values=staging.read(task,owner,input.getFileName());
        // Pending identity belongs to this input, not the work's currently selected edition.
        values=staging.commit(taskId,runId,owner.getId(),input.getFileName(),values);
        TaskResultSummary.captureCommitted(task,input,values.asset(),values.book());
        return state(task,values.asset(),values.book());
    }

    /** Reject stale stage output after input replacement, owner changes or body registration. */
    @Transactional
    public State commit(State incoming) {
        Objects.requireNonNull(incoming);
        var task=lock(incoming.runId(),incoming.taskId()).task();
        if(!Objects.equals(task.getAssetId(),incoming.assetId())
                || !Objects.equals(task.getContentVersionId(),incoming.versionId())
                || !Objects.equals(task.getInputContentHash(),incoming.inputHash()))
            throw new IllegalStateException("任务输入或资料归属已变化，请重新读取");
        if(task.getContentVersionSnapshot()!=null && task.getContentVersionId()==null)
            throw new IllegalStateException("本次记录对应的正文版本已删除");
        if(incoming.versionId()!=null) {
            var values=registered.commitRegistered(incoming.assetId(),incoming.versionId(),incoming.asset(),incoming.book());
            TaskResultSummary.captureCommitted(task,null,values.asset(),values.detail());
            return state(task,values.asset(),values.detail());
        }
        var values=staging.commit(task.getId(),task.getRunId(),task.getAssetId(),null,
                new TaskMetadataStagingService.Drafts(incoming.asset(),incoming.book()));
        TaskResultSummary.captureCommitted(task,null,values.asset(),values.book());
        return state(task,values.asset(),values.book());
    }

    private record Locked(PipelineRun run,PipelineTask task) {}
    private Locked lock(UUID runId,UUID taskId) {
        // Same order as run cancellation and result reuse: run -> task -> work.
        var run=runs.lockById(Objects.requireNonNull(runId)).orElseThrow(()->new IllegalStateException("运行不存在"));
        if(run.getStatus()==PipelineRunStatus.CANCELLING || run.getStatus()==PipelineRunStatus.CANCELLED)
            throw new PipelineCancellationException(runId,run.getStatus(),"运行已请求取消");
        if(run.getStatus()!=PipelineRunStatus.RUNNING)
            throw new IllegalStateException("运行尚未执行或已经结束");
        var task=tasks.lockById(Objects.requireNonNull(taskId)).orElseThrow(()->new IllegalStateException("任务不存在"));
        if(!runId.equals(task.getRunId()) || !Objects.equals(run.getJobId(),task.getJobId()))
            throw new IllegalStateException("任务不属于本次运行");
        return new Locked(run,task);
    }

    private static State state(PipelineTask task,AssetDraft asset,BookDetailDraft book) {
        return new State(task.getRunId(),task.getId(),task.getAssetId(),task.getContentVersionId(),
                task.getInputContentHash(),asset,book);
    }
}
