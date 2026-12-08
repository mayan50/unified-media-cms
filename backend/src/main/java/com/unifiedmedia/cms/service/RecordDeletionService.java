package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.content.*;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.run.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Explicit, freshly confirmed deletion scopes. Published bytes use the managed cleanup queue. */
@Service @RequiredArgsConstructor
public class RecordDeletionService {
    private final PipelineRunRepository runs;
    private final PipelineTaskRepository tasks;
    private final PipelineTaskNodeLogRepository logs;
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final AssetFileRepository managedFiles;
    private final StorageNodeRepository nodes;
    private final AssetService assetService;
    private final BookContentService content;
    private final TaskImageStagingService images;
    private final BookWorkGroupService workGroups;
    private final RunHistoryDeletionService history;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;

    public record Preview(String token,int taskCount,int workCount,int versionCount,boolean currentVersionAvailable,
                          String currentVersionName,List<String> workNames,List<String> originalNames,
                          UUID runId,String runStatus,boolean runActive,int unstartedTaskCount,
                          int runningTaskCount,int arbitrationTaskCount) {}
    public record Selection(String token,boolean history,String content,boolean originals) {}
    public record Result(boolean completed,List<String> originalFailures,int originalsDeleted) {}
    private record Target(PipelineRun run,List<PipelineTask> tasks) {}

    @Transactional(readOnly=true)
    public Preview preview(String kind,UUID id) { return describe(target(kind,id,false)); }

    @Transactional
    public Result delete(String kind,UUID id,Selection selection) {
        if(selection==null || selection.token()==null || !Set.of("NONE","VERSION","WORK").contains(selection.content()))
            throw bad("删除选择无效，请重新打开确认");
        if(!selection.history() && "NONE".equals(selection.content()) && !selection.originals())throw bad("请选择删除范围");
        var target=target(kind,id,true);
        var preview=describe(target);
        if(!preview.token().equals(selection.token()))throw conflict("关联记录或成果已变化，请重新打开确认");
        if(target.run().getStatus()==null || PipelineRunStatus.isActive(target.run().getStatus().name())
                || target.tasks().stream().anyMatch(t->Set.of("PENDING","RUNNING","QUEUED","PENDING_ARBITRATION").contains(t.getStatus())))
            throw conflict("当前处理尚未结束，不能删除");
        if(!selection.history()&&(selection.originals()||!"NONE".equals(selection.content()))
                && target.tasks().stream().anyMatch(t->"PENDING_ARBITRATION".equals(t.getStatus())))
            throw conflict("任务仍待人工处理，请先结束任务或同时删除对应记录");
        if("VERSION".equals(selection.content()) && (!"task".equals(kind)||!preview.currentVersionAvailable()||preview.versionCount()<2))
            throw bad("当前正文范围不可用，请重新确认");
        if("WORK".equals(selection.content()) && preview.workCount()==0)throw bad("没有关联作品可删除");
        if(!"NONE".equals(selection.content())) {
            var removedTaskIds=selection.history()?target.tasks().stream().map(PipelineTask::getId).collect(java.util.stream.Collectors.toSet()):Set.<UUID>of();
            for(var ownerId:target.tasks().stream().map(PipelineTask::getAssetId).filter(Objects::nonNull).distinct().toList()) {
                UUID chosen="VERSION".equals(selection.content())?target.tasks().get(0).getContentVersionId():null;
                if(tasks.findByAssetId(ownerId).stream().filter(t->chosen==null||chosen.equals(t.getContentVersionId()))
                    .anyMatch(t->!removedTaskIds.contains(t.getId())&&Set.of("PENDING","QUEUED","RUNNING","PENDING_ARBITRATION").contains(t.getStatus())))
                    throw conflict("关联成果仍被未结束的任务使用，未删除记录或原件");
                for(var version:versions.findByAssetIdOrderByCreatedAtAsc(ownerId))
                    if(chosen==null||chosen.equals(version.getId()))content.requireNoActivePublication(version.getId());
            }
        }

        var originalFailures=new ArrayList<String>(); int originalsDeleted=0;
        if(selection.originals()) {
            // Preflight every exact input before any destructive I/O; no directory scan or name search.
            var addresses=new LinkedHashMap<String,PipelineTask>();
            for(var task:target.tasks()) addresses.putIfAbsent(task.getFilePath(),task);
            var node=target.run().getInputStorageNodeIdSnapshot()==null?null:
                nodes.findById(target.run().getInputStorageNodeIdSnapshot()).orElse(null);
            for(var task:addresses.values())try { verifyOriginal(node,task); }
                catch(Exception failure){originalFailures.add(fileName(task.getFilePath())+"：无法核对原件，可能已移动、不可访问或内容已变化");}
            if(!originalFailures.isEmpty())return new Result(false,originalFailures,0);
            for(var task:addresses.values())try {
                adapters.getAdapter(node.getProviderType()).delete(node,task.getFilePath()); originalsDeleted++;
            }catch(Exception failure){originalFailures.add(fileName(task.getFilePath())+"：原件未能删除");}
            if(!originalFailures.isEmpty())return new Result(false,originalFailures,originalsDeleted);
        }

        // Capture ownership before deleting history; task FKs may be cleared by content cleanup.
        var workIds=target.tasks().stream().map(PipelineTask::getAssetId).filter(Objects::nonNull).distinct().sorted().toList();
        UUID versionId="task".equals(kind)?target.tasks().get(0).getContentVersionId():null;
        UUID ownerId="task".equals(kind)?target.tasks().get(0).getAssetId():null;
        if(selection.history()) {
            if("run".equals(kind))history.delete(id);
            else {
                logs.deleteByTaskId(id); images.release(id);
                tasks.delete(target.tasks().get(0));tasks.flush();
            }
        }
        if("VERSION".equals(selection.content())) content.removeVersion(ownerId,versionId);
        if("WORK".equals(selection.content())) for(var workId:workIds)assetService.deleteAsset(workId);
        return new Result(true,List.of(),originalsDeleted);
    }

    private Target target(String kind,UUID id,boolean lock) {
        if(!Set.of("task","run").contains(kind))throw bad("记录类型无效");
        boolean single="task".equals(kind);
        UUID runId=single?tasks.findRunJobLocatorById(id).orElseThrow(()->missing("任务记录不存在")).getRunId():id;
        UUID jobId=runs.findJobIdById(runId).orElseThrow(()->missing("运行记录不存在"));
        if(lock)runs.lockJobForUpdate(jobId).orElseThrow(()->missing("处理配置不存在"));
        var run=(lock?runs.lockById(runId):runs.findById(runId)).orElseThrow(()->missing("运行记录不存在"));
        if(!jobId.equals(run.getJobId()))throw conflict("运行归属已变化");
        var children=lock?tasks.lockByRunIdOrderById(runId):tasks.findByRunIdOrderByCreatedAtAsc(runId);
        if(single)children=children.stream().filter(t->id.equals(t.getId())).toList();
        if(single && children.size()!=1)throw conflict("任务归属已变化");
        if(lock) {
            var bookIds=new TreeSet<UUID>();
            var otherIds=new TreeSet<UUID>();
            for(var workId:children.stream().map(PipelineTask::getAssetId).filter(Objects::nonNull).distinct().sorted().toList())
                assets.findMediaTypeById(workId).ifPresent(type->{if("BOOK".equals(type))bookIds.add(workId);else otherIds.add(workId);});
            if(!bookIds.isEmpty())workGroups.lockRelatedWorks(bookIds);
            otherIds.forEach(assets::lockContentOwner);
        }
        return new Target(run,children);
    }

    private Preview describe(Target target) {
        var rows=target.tasks().stream().sorted(Comparator.comparing(PipelineTask::getId)).toList();
        var identity=new StringBuilder(target.run().getId()+":"+target.run().getStatus()+":"+target.run().getInputStorageNodeIdSnapshot());
        var workNames=new ArrayList<String>();var originalNames=new ArrayList<String>();int count=0;
        for(var row:rows) {
            identity.append('|').append(row.getId()).append(':').append(row.getStatus()).append(':').append(row.getAssetId())
                .append(':').append(row.getContentVersionId()).append(':').append(row.getFilePath()).append(':').append(row.getInputContentHash());
            originalNames.add(fileName(row.getFilePath()));
        }
        var owners=rows.stream().map(PipelineTask::getAssetId).filter(Objects::nonNull).distinct().sorted().toList();
        for(var ownerId:owners) {
            var owner=assets.findById(ownerId).orElse(null);if(owner==null)continue;
            workNames.add(owner.getTitle()); identity.append('|').append(ownerId).append(':').append(owner.getSelectedContentVersionId());
            for(var version:versions.findByAssetIdOrderByCreatedAtAsc(ownerId)) {
                count++;identity.append('|').append(version.getId()).append(':').append(version.getRowVersion());
            }
        }
        var current=rows.size()==1&&rows.get(0).getContentVersionId()!=null?versions.findById(rows.get(0).getContentVersionId())
            .filter(v->v.getAssetId().equals(rows.get(0).getAssetId())).orElse(null):null;
        int unstarted=0,running=0,arbitration=0;
        for(var row:rows) {
            if(Set.of("PENDING","QUEUED").contains(row.getStatus()))unstarted++;
            else if("RUNNING".equals(row.getStatus()))running++;
            else if("PENDING_ARBITRATION".equals(row.getStatus()))arbitration++;
        }
        boolean runActive=target.run().getStatus()!=null
            && PipelineRunStatus.isActive(target.run().getStatus().name());
        try {
            var token=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.toString().getBytes(StandardCharsets.UTF_8)));
            return new Preview(token,rows.size(),workNames.size(),count,current!=null,current==null?null:current.getLogicalName(),
                workNames,originalNames,target.run().getId(),
                target.run().getStatus()==null?null:target.run().getStatus().name(),
                runActive,unstarted,running,arbitration);
        }catch(java.security.NoSuchAlgorithmException failure){throw new IllegalStateException(failure);}
    }

    private void verifyOriginal(StorageNode node,PipelineTask task) throws Exception {
        if(node==null || Boolean.TRUE.equals(node.getIsReadonly()) || Boolean.TRUE.equals(node.getIsMaintaining())
                || task.getFilePath()==null || task.getInputContentHash()==null)throw bad("原件身份不可验证");
        if(!managedFiles.findAllByRemotePathAndStorageNodeId(task.getFilePath(),node.getId()).isEmpty())
            throw bad("输入仍是受管成果，不能作为原件删除");
        var adapter=adapters.getAdapter(node.getProviderType());
        if(!adapter.exists(node,task.getFilePath()))throw bad("原件不存在");
        var file=VfsFile.builder().remotePath(task.getFilePath()).fileName(fileName(task.getFilePath()))
            .storageNodeId(node.getId()).providerType(node.getProviderType()).build();
        Path borrowed=adapter.downloadToSandbox(node,file,"delete-check-"+UUID.randomUUID());
        try {
            if(!Files.isRegularFile(borrowed,LinkOption.NOFOLLOW_LINKS)
                    || !task.getInputContentHash().equals(DigestUtil.computeContentHash(borrowed)))throw bad("原件内容已变化");
        }finally{if(!adapter.isLocalZeroCopy())temporary.releaseFile(borrowed);}
    }
    private static String fileName(String path){if(path==null)return "未知原件";return path.substring(Math.max(path.lastIndexOf('/'),path.lastIndexOf('\\'))+1);}
    private static ResponseStatusException bad(String text){return new ResponseStatusException(HttpStatus.BAD_REQUEST,text);}
    private static ResponseStatusException conflict(String text){return new ResponseStatusException(HttpStatus.CONFLICT,text);}
    private static ResponseStatusException missing(String text){return new ResponseStatusException(HttpStatus.NOT_FOUND,text);}
}
