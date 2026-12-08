package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.LibraryScanJob;
import com.unifiedmedia.cms.entity.MediaLibrary;
import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.library.model.LibraryEnums;
import com.unifiedmedia.cms.repository.LibraryScanJobRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.MediaLibraryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * 资源库扫描请求校验与检查点作业落账（LIBRARY-01 作业整合后职责收窄）。
 * 独立调度、取消、重试已退役——提交统一走原任务体系（PipelineJobService.submitLibraryScanJob），
 * 本类只负责 S4 校验并创建 pipeline 承载的检查点作业（pipelineJobId 非空）；
 * 发现与逐项处理在 {@link LibraryScanExecutor} / {@link LibraryScanItemProcessor} 中按检查点推进。
 * <ul>
 *   <li>S4：来源/目标目录必须归属于声明的资源库；跨库整理必须显式声明 CROSS_LIBRARY 与来源库，
 *       作业持久化 scopeMode/sourceLibraryId/targetLibraryId，来源可追溯，不接受任意目录 ID；</li>
 *   <li>R3：库内幂等下沉到发现阶段（同字节在别库登记不构成本库跳过理由）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LibraryScanService {

    private final MediaLibraryRepository libraries;
    private final MediaLibraryDirectoryRepository directories;
    private final LibraryScanJobRepository jobs;
    private final LibraryScanExecutor executor;
    private final com.unifiedmedia.cms.service.StorageRoutingService routing;
    private final TransactionTemplate transactionTemplate;

    public record ScanRequest(UUID libraryId, UUID sourceDirectoryId, UUID targetDirectoryId,
                              String ingestMode, String triggerKind) {}

    /**
     * LIBRARY-01 作业整合：由原任务体系（PipelineJob/Run/Task）承载的扫描——
     * 沿用同一套 S4 校验与作业落账，本行仅作为逐项处理检查点存储（pipelineJobId 非空），
     * 调度、进度、取消、重试由原任务记录执行；本类不再提供独立取消/重试入口。
     */
    public LibraryScanJob createInternalJob(LibraryScanRequest request, UUID pipelineJobId) {
        LibraryScanJob job = createJob(new ScanRequest(request.libraryId(), request.sourceDirectoryId(),
                        request.targetDirectoryId(), request.ingestMode(), request.triggerKind()),
                request.scopeMode(), request.sourceLibraryId());
        job.setPipelineJobId(pipelineJobId);
        job.setPathRules(routing.snapshotRules(request.libraryId()));
        return jobs.save(job);
    }

    // ------------------------------------------------------------------ 作业记账与 S4 校验

    private LibraryScanJob createJob(ScanRequest request, String scopeMode, UUID sourceLibraryId) {
        if (request == null || request.libraryId() == null || request.sourceDirectoryId() == null) {
            throw new IllegalArgumentException("资源库与来源目录不能为空");
        }
        MediaLibrary targetLibrary = libraries.findById(request.libraryId())
                .orElseThrow(() -> new IllegalArgumentException("资源库不存在: " + request.libraryId()));
        MediaLibraryDirectory source = directories.findById(request.sourceDirectoryId())
                .orElseThrow(() -> new IllegalArgumentException("来源目录不存在: " + request.sourceDirectoryId()));
        if (!LibraryEnums.DirectoryRole.SOURCE.equals(source.getRole())) {
            throw new IllegalArgumentException("扫描来源必须是 SOURCE 目录");
        }

        UUID effectiveSourceLibraryId;
        if (LibraryEnums.ScanScope.CROSS_LIBRARY.equals(scopeMode)) {
            if (sourceLibraryId == null) {
                throw new IllegalArgumentException("跨库整理必须显式提供来源资源库 ID");
            }
            if (sourceLibraryId.equals(targetLibrary.getId())) {
                throw new IllegalArgumentException("跨库整理的来源库不能与目标库相同；库内任务请使用 LIBRARY 范围");
            }
            libraries.findById(sourceLibraryId)
                    .orElseThrow(() -> new IllegalArgumentException("来源资源库不存在: " + sourceLibraryId));
            if (!sourceLibraryId.equals(source.getLibraryId())) {
                throw new IllegalArgumentException("来源目录不属于声明的来源资源库，拒绝跨库整理");
            }
            effectiveSourceLibraryId = sourceLibraryId;
        } else if (LibraryEnums.ScanScope.LIBRARY.equals(scopeMode)) {
            if (!targetLibrary.getId().equals(source.getLibraryId())) {
                // S4：不接受外来目录 ID 直接扫描（MOVE 风险）；确需跨库整理必须显式声明来源库。
                throw new IllegalArgumentException("来源目录不属于该资源库；跨库整理必须显式声明 CROSS_LIBRARY 范围");
            }
            effectiveSourceLibraryId = targetLibrary.getId();
        } else {
            throw new IllegalArgumentException("未知扫描范围: " + scopeMode);
        }

        String mode = request.ingestMode() == null ? LibraryEnums.IngestMode.IN_PLACE : request.ingestMode();
        if (!LibraryEnums.IngestMode.IN_PLACE.equals(mode)
                && !LibraryEnums.IngestMode.COPY.equals(mode)
                && !LibraryEnums.IngestMode.MOVE.equals(mode)) {
            throw new IllegalArgumentException("未知入库模式: " + mode);
        }
        MediaLibraryDirectory target = null;
        if (!LibraryEnums.IngestMode.IN_PLACE.equals(mode)) {
            if (request.targetDirectoryId() == null) {
                throw new IllegalArgumentException(mode + " 入库必须显式指定 TARGET 目录；未配置不得隐式写入");
            }
            target = directories.findById(request.targetDirectoryId())
                    .orElseThrow(() -> new IllegalArgumentException("目标目录不存在: " + request.targetDirectoryId()));
            if (!LibraryEnums.DirectoryRole.TARGET.equals(target.getRole())) {
                throw new IllegalArgumentException("整理目标必须是 TARGET 目录");
            }
            // 目标永远归属本次登记的资源库，即使来源属于另一个库。
            if (!targetLibrary.getId().equals(target.getLibraryId())) {
                throw new IllegalArgumentException("目标目录不属于该资源库，拒绝写入");
            }
        }
        String trigger = request.triggerKind() == null ? LibraryEnums.ScanTrigger.MANUAL : request.triggerKind();
        final String finalMode = mode;
        final MediaLibraryDirectory finalTarget = target;
        final UUID finalSourceLibraryId = effectiveSourceLibraryId;
        return transactionTemplate.execute(status -> jobs.save(LibraryScanJob.builder()
                .libraryId(targetLibrary.getId()).triggerKind(trigger).ingestMode(finalMode)
                .status(LibraryEnums.ScanStatus.PENDING)
                .sourceNodeId(source.getStorageNodeId()).sourceRoot(source.getRootPath())
                .targetNodeId(finalTarget == null ? null : finalTarget.getStorageNodeId())
                .targetRoot(finalTarget == null ? null : finalTarget.getRootPath())
                .scopeMode(scopeMode).sourceLibraryId(finalSourceLibraryId)
                .targetLibraryId(targetLibrary.getId())
                .build()));
    }

}
