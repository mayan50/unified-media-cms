package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.PipelineAssetDecision;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.run.PipelineRunService;
import com.unifiedmedia.cms.repository.PipelineAssetDecisionRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 通用资产裁决服务（PLUGIN-01C.2）— 裁决批次的持久化与批量解决。
 *
 * <p><b>服务端不变量（不信任前端）：</b>
 * <ul>
 *   <li>ONE/OPTIONAL_ONE 最多选择一个；NON_EMPTY_MANY 至少一个；MANY 任意；</li>
 *   <li>required 槽位禁止 dismiss；optional 允许；</li>
 *   <li>selectedCandidateIds 去重后仍与候选集匹配、不得重复；</li>
 *   <li>一个批量请求不得重复包含同一 decisionId；</li>
 *   <li>decision 必须属于当前 Task 与 Run；Task/Run 必须处于 PENDING_ARBITRATION；</li>
 *   <li>CANCELLING/CANCELLED → 409；其他终态不得复活 → 409；</li>
 *   <li>任一请求非法 → 整批回滚（事务内全部校验先行，零部分落库）；</li>
 *   <li>全部必要裁决解决 → 复用正式 Run 状态机
 *       {@link PipelineRunService#activateRunForResume}（Job→Task 行锁 + 活跃 Run
 *       检查 + CANCELLED 拒绝 + attemptNo 分配）原子激活；提交后由调用方派发 resume。
 *       不在裁决服务中复制第二套激活状态机（PLUGIN-01C.2 六）。</li>
 * </ul>
 * <p>候选摘要只存脱敏类型化 DTO；JSON 解析失败 fail closed。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssetDecisionService {

    private final PipelineAssetDecisionRepository decisionRepository;
    private final PipelineTaskRepository taskRepository;
    private final PipelineRunRepository runRepository;
    private final ObjectMapper objectMapper;
    /** 正式 Run 恢复状态机；直接依赖，Spring 启动时即验证，不使用 ObjectProvider 掩盖环。 */
    private final PipelineRunService resumeActivator;

    // ==================== 创建（幂等） ====================

    /**
     * 批量记录待裁决请求（AssemblerNode 挂起时调用）。幂等：已存在同 decisionId → 跳过。
     */
    @Transactional
    public List<PipelineAssetDecision> recordPending(UUID runId, PipelineTask task,
                                                     List<ManualDecisionPayload> requests) {
        Objects.requireNonNull(runId, "runId 不能为 null");
        Objects.requireNonNull(task, "task 不能为 null");
        List<PipelineAssetDecision> result = new ArrayList<>();
        for (ManualDecisionPayload req : requests) {
            var existing = decisionRepository.findByTaskIdAndDecisionId(task.getId(), req.decisionId());
            if (existing.isPresent()) {
                result.add(existing.get());
                continue;
            }
            try {
                String summariesJson = writeJson(req.safeSummaries());
                PipelineAssetDecision entity = PipelineAssetDecision.builder()
                        .taskId(task.getId())
                        .runId(runId)
                        .decisionId(req.decisionId())
                        .slotKey(req.slotKey())
                        .roleName(req.roleName())
                        .roleKind(req.roleKind())
                        .slotCardinality(req.slotCardinality())
                        .status(PipelineAssetDecision.DecisionStatus.PENDING)
                        .safeSummariesJson(summariesJson)
                        .requiredSlot(req.requiredSlot())
                        .recommendedCandidateId(req.recommendedCandidateId())
                        .build();
                result.add(decisionRepository.saveAndFlush(entity));
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                result.add(decisionRepository.findByTaskIdAndDecisionId(task.getId(), req.decisionId())
                        .orElseThrow(() -> e));
            }
        }
        return result;
    }

    // ==================== 查询 ====================

    @Transactional(readOnly = true)
    public List<PipelineAssetDecision> listByTask(UUID taskId) {
        return decisionRepository.findByTaskIdOrderByCreatedAtAsc(taskId);
    }

    @Transactional(readOnly = true)
    public long pendingCount(UUID taskId) {
        return decisionRepository.countByTaskIdAndStatus(taskId, PipelineAssetDecision.DecisionStatus.PENDING);
    }

    @Transactional(readOnly = true)
    public long pendingCountByRun(UUID runId) {
        return decisionRepository.countByRunIdAndStatus(runId, PipelineAssetDecision.DecisionStatus.PENDING);
    }

    /**
     * 读取 Task 的已解决人工锁定（类型化）：slotKey → 锁定。
     * DISMISS 决议产出 {@code dismissed=true} 锁定；MANUAL_SELECT 产出候选 ID 列表。
     */
    @Transactional(readOnly = true)
    public Map<String, ManualLock> resolvedLocksForTask(UUID taskId) {
        Map<String, ManualLock> locks = new java.util.LinkedHashMap<>();
        for (PipelineAssetDecision d : decisionRepository.findByTaskIdOrderByCreatedAtAsc(taskId)) {
            if (d.getStatus() == PipelineAssetDecision.DecisionStatus.PENDING
                    || d.getStatus() == PipelineAssetDecision.DecisionStatus.CANCELLED) continue;
            if (d.getStatus() == PipelineAssetDecision.DecisionStatus.DISMISSED) {
                locks.put(d.getSlotKey(), ManualLock.dismissed(d.getSlotKey(), d.getSlotCardinality()));
            } else {
                locks.put(d.getSlotKey(), ManualLock.select(d.getSlotKey(), d.getSlotCardinality(),
                        readStringList(d.getSelectedCandidateIdsJson())));
            }
        }
        return Map.copyOf(locks);
    }

    /** 类型化人工锁定（不使用裸 Map 强转）。 */
    public record ManualLock(String slotKey, PipelineAssetDecision.SlotCardinality cardinality,
                             List<String> selectedCandidateIds, boolean dismissed) {
        public ManualLock {
            Objects.requireNonNull(slotKey, "slotKey 不能为 null");
            Objects.requireNonNull(cardinality, "cardinality 不能为 null");
            selectedCandidateIds = selectedCandidateIds == null ? List.of() : List.copyOf(selectedCandidateIds);
        }

        static ManualLock select(String slotKey, PipelineAssetDecision.SlotCardinality c, List<String> ids) {
            return new ManualLock(slotKey, c, ids, false);
        }

        static ManualLock dismissed(String slotKey, PipelineAssetDecision.SlotCardinality c) {
            return new ManualLock(slotKey, c, List.of(), true);
        }
    }

    // ==================== 批量 resolve（全有或全无 + 激活） ====================

    /**
     * 批量解决：全部校验先行（任一非法整批回滚），校验通过后统一落库；
     * 全部必要裁决解决时在<b>同一事务</b>内原子激活 Run/Task（幂等：已激活则跳过）。
     *
     * @return 本批生效决议数 + 剩余待决数 + 是否发生激活（调用方据此派发一次 resume）
     */
    @Transactional
    public BatchResolveResult resolveBatch(UUID taskId, List<ResolveRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            throw new InvalidDecisionRequestException("resolve 请求不能为空");
        }
        // 无锁阶段只读取标量定位 ID；绝不提前水合会被修改的 Task/Run/Decision 实体。
        PipelineTaskRepository.RunJobLocator locator = taskRepository.findRunJobLocatorById(taskId)
                .orElseThrow(() -> new DecisionNotFoundException("任务不存在"));
        if (locator.getRunId() == null || locator.getJobId() == null) {
            throw new DecisionConflictException("任务缺少 Run/Job 归属，不能裁决");
        }
        // 统一全局锁序：Job → Run → Task → Decision。
        runRepository.lockJobForUpdate(locator.getJobId())
                .orElseThrow(() -> new DecisionNotFoundException("Job 不存在"));
        PipelineRun run = runRepository.lockById(locator.getRunId())
                .orElseThrow(() -> new DecisionNotFoundException("Run 不存在"));
        PipelineTask task = taskRepository.lockById(taskId)
                .orElseThrow(() -> new DecisionNotFoundException("任务不存在"));
        if (!locator.getJobId().equals(task.getJobId()) || !run.getId().equals(task.getRunId())
                || !run.getJobId().equals(task.getJobId())) {
            throw new DecisionConflictException("任务、Run 与 Job 归属不一致");
        }

        // 取消优先：Run 已取消/取消中 → 409（不进入恢复）
        if (run.getStatus() == PipelineRunStatus.CANCELLED
                || run.getStatus() == PipelineRunStatus.CANCELLING) {
            throw new DecisionConflictException("Run 已取消或取消中，裁决不再受理");
        }
        // 其他终态不得复活；Task 不得处于 PENDING 之外的非可裁决状态
        if (run.getStatus() != PipelineRunStatus.PENDING_ARBITRATION
                && run.getStatus() != PipelineRunStatus.QUEUED
                && run.getStatus() != PipelineRunStatus.RUNNING) {
            throw new DecisionConflictException("Run 状态不允许裁决（终态不可复活）");
        }
        // ---- 请求级结构校验（整批原子：先全量校验，后统一落库） ----
        Set<String> seenDecisionIds = new LinkedHashSet<>();
        for (ResolveRequest req : requests) {
            if (!seenDecisionIds.add(req.decisionId())) {
                throw new InvalidDecisionRequestException("同一决定在请求中重复出现");
            }
        }

        // Task 已锁后按 decisionId 稳定排序加锁；不使用普通 findById 冒充并发保护。
        List<String> requestedIds = requests.stream().map(ResolveRequest::decisionId).sorted().toList();
        Map<String, PipelineAssetDecision> lockedByDecisionId = decisionRepository
                .lockByTaskIdAndDecisionIdInOrderByDecisionId(taskId, requestedIds).stream()
                .collect(java.util.stream.Collectors.toMap(PipelineAssetDecision::getDecisionId,
                        d -> d, (a, b) -> a, java.util.LinkedHashMap::new));
        if (lockedByDecisionId.size() != requestedIds.size()) {
            throw new DecisionNotFoundException("裁决不存在");
        }

        // Task 状态守卫：非可裁决状态整批拒绝（幂等重放除外 —— no-op 放行）。
        List<Resolution> resolutions = new ArrayList<>();
        boolean allIdempotentReplay = true;
        for (ResolveRequest req : requests) {
            PipelineAssetDecision decision = lockedByDecisionId.get(req.decisionId());
            try {
                com.unifiedmedia.cms.content.TaskInputEvidenceService.requireCurrentDecision(
                        task, decision.getId(), req.expectedDecisionId());
            } catch (IllegalStateException stale) {
                throw new DecisionConflictException("本次输入或待处理事项已变化，请刷新后重新确认");
            }
            // decision 必须属于当前 Task 与 Run
            if (!decision.getTaskId().equals(taskId) || !decision.getRunId().equals(task.getRunId())) {
                throw new InvalidDecisionRequestException("裁决不属于当前任务");
            }
            if (decision.getStatus() == PipelineAssetDecision.DecisionStatus.CANCELLED) {
                throw new DecisionConflictException("裁决已取消，不能解决");
            }
            if (decision.getStatus() != PipelineAssetDecision.DecisionStatus.PENDING) {
                if (isSameResolution(decision, req)) {
                    continue; // 幂等
                }
                throw new DecisionConflictException("裁决已决议且决定冲突");
            }
            allIdempotentReplay = false;
            validateAgainstCardinality(decision, req);
            resolutions.add(new Resolution(decision, req));
        }
        if (!"PENDING_ARBITRATION".equals(task.getStatus())
                && !"SUCCESS".equals(task.getStatus())
                && !(allIdempotentReplay && "PENDING".equals(task.getStatus()))) {
            throw new DecisionConflictException("任务状态不允许裁决（须处于待裁决）");
        }

        // ---- 统一落库（校验已全部通过） ----
        List<PipelineAssetDecision> affected = new ArrayList<>();
        for (Resolution r : resolutions) {
            PipelineAssetDecision decision = r.decision();
            ResolveRequest req = r.request();
            decision.setStatus(req.dismiss()
                    ? PipelineAssetDecision.DecisionStatus.DISMISSED
                    : PipelineAssetDecision.DecisionStatus.RESOLVED);
            decision.setSelectedCandidateIdsJson(writeJson(req.selectedCandidateIds()));
            decision.setResolutionType(req.dismiss()
                    ? PipelineAssetDecision.ResolutionType.DISMISS
                    : PipelineAssetDecision.ResolutionType.MANUAL_SELECT);
            decision.setResolvedAt(LocalDateTime.now());
            affected.add(decision);
        }
        decisionRepository.saveAll(affected);
        // flush 后再计数，确保同事务的 pending 视图是权威的。
        decisionRepository.flush();

        long remaining = decisionRepository.countByTaskIdAndStatus(taskId,
                PipelineAssetDecision.DecisionStatus.PENDING);
        boolean activated = false;
        if (remaining == 0 && !resolutions.isEmpty()) {
            // 用户确认了本轮全部槽位 = 对"封面等待"这一阶段的裁决，先发出续跑凭据。
            // 能立刻激活时，激活回调当场消费它（本事务内落库，不会被第二次领取）；
            // 若 Run 正被同作业其他任务占用，凭据留在任务行上，由持权 worker
            // 释放执行权后接手 —— 未确认的封面阶段不存在凭据，不会被自动续跑。
            // 旧请求的同结果幂等重放（resolutions 为空，本次没有写入任何新决策）
            // 保持 no-op：不新发凭据、不替换已存在的合法凭据，更不能替用户确认
            // 任务随后进入的资料等待等后续阶段。
            ResumeCredential.grant(task);
            taskRepository.save(task);
            if (run.getStatus() == PipelineRunStatus.PENDING_ARBITRATION) {
                // 同一锁事务内的唯一状态转换；不会重新获取逆序锁。
                resumeActivator.activateLockedForResume(run, task, t -> {
                    t.setStatus(com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus.PENDING.name());
                    ResumeCredential.consume(t);
                });
                activated = true;
            }
        }
        log.info("[AssetDecision] Resolved {} decision(s) for task {}, remaining: {}, activated: {}",
                affected.size(), taskId, remaining, activated);
        return new BatchResolveResult(List.copyOf(affected), remaining, activated);
    }

    private record Resolution(PipelineAssetDecision decision, ResolveRequest request) {
    }

    /** 基数不变量（服务端强制，不信任前端）。 */
    private void validateAgainstCardinality(PipelineAssetDecision decision, ResolveRequest req) {
        List<String> ids = req.selectedCandidateIds() == null
                ? List.of() : req.selectedCandidateIds();
        Set<String> distinct = new LinkedHashSet<>(ids);
        if (distinct.size() != ids.size()) {
            throw new InvalidDecisionRequestException("候选 ID 重复");
        }
        if (req.dismiss()) {
            if (decision.isRequiredSlot()) {
                throw new InvalidDecisionRequestException("必需槽位不允许不采用");
            }
            return;
        }
        if (ids.isEmpty()) {
            throw new InvalidDecisionRequestException("必须至少选择一个候选或不采用");
        }
        var summaries = readSummaries(decision.getSafeSummariesJson());
        Set<String> validIds = summaries.stream()
                .map(PipelineAssetDecision.CandidateSummaryDto::candidateId)
                .collect(java.util.stream.Collectors.toSet());
        for (String id : ids) {
            if (!validIds.contains(id)) {
                throw new InvalidDecisionRequestException("无效候选 ID（候选可能已消失）");
            }
        }
        switch (decision.getSlotCardinality()) {
            case ONE, OPTIONAL_ONE -> {
                if (ids.size() > 1) {
                    throw new InvalidDecisionRequestException("单值槽位最多选择一个候选");
                }
            }
            case NON_EMPTY_MANY -> {
                if (ids.isEmpty()) {
                    throw new InvalidDecisionRequestException("多值必需槽位至少选择一个候选");
                }
            }
            case MANY -> { /* 零或多 */ }
        }
    }

    private boolean isSameResolution(PipelineAssetDecision decision, ResolveRequest req) {
        boolean dismissSame = req.dismiss()
                == (decision.getStatus() == PipelineAssetDecision.DecisionStatus.DISMISSED);
        if (!dismissSame) return false;
        if (req.dismiss()) return true;
        List<String> existing = readStringList(decision.getSelectedCandidateIdsJson());
        return existing.equals(req.selectedCandidateIds());
    }

    // ==================== JSON 辅助（fail closed） ====================

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("裁决摘要序列化失败", e);
        }
    }

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalStateException("已决议裁决缺少候选列表（数据损坏，fail closed）");
        }
        try {
            return objectMapper.readValue(json,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
        } catch (Exception e) {
            throw new IllegalStateException("候选列表解析失败（fail closed）", e);
        }
    }

    /** 类型化摘要反序列化（fail closed —— 解析失败抛异常，绝不返回空列表冒充正常）。 */
    public List<PipelineAssetDecision.CandidateSummaryDto> readSummaries(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalStateException("裁决缺少候选摘要（数据损坏，fail closed）");
        }
        try {
            return objectMapper.readValue(json, objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, PipelineAssetDecision.CandidateSummaryDto.class));
        } catch (Exception e) {
            throw new IllegalStateException("候选摘要解析失败（fail closed）", e);
        }
    }

    // ==================== DTO（不暴露 JPA 实体） ====================

    /** 裁决请求载荷（执行层创建时使用；候选摘要必须已脱敏）。 */
    public record ManualDecisionPayload(
            String decisionId,
            String slotKey,
            String roleName,
            PipelineAssetDecision.RoleKind roleKind,
            PipelineAssetDecision.SlotCardinality slotCardinality,
            boolean requiredSlot,
            /** 后端推荐候选（adjustedScore 排序第一；前端预选唯一权威来源，可空）。 */
            String recommendedCandidateId,
            List<PipelineAssetDecision.CandidateSummaryDto> safeSummaries
    ) {
    }

    /** resolve 请求载荷（API 层）。 */
    public record ResolveRequest(
            String decisionId,
            List<String> selectedCandidateIds,
            boolean dismiss,
            UUID expectedDecisionId
    ) {
        public ResolveRequest(String decisionId, List<String> selectedCandidateIds, boolean dismiss) {
            this(decisionId, selectedCandidateIds, dismiss, null);
        }
    }

    /** 批量 resolve 结果。 */
    public record BatchResolveResult(
            List<PipelineAssetDecision> affected,
            long remainingPending,
            /** true = 全部必要裁决已解决且 Run/Task 已原子激活 —— 调用方应派发一次 resume。 */
            boolean activated
    ) {
        public boolean allResolved() {
            return remainingPending == 0;
        }
    }

    /** 裁决 DTO（API 输出；cardinality 位于顶层）。 */
    public record AssetDecisionDto(
            UUID id,
            UUID taskId,
            UUID runId,
            String decisionId,
            String slotKey,
            String roleName,
            String roleKind,
            /** 顶层基数（前端单选/多选权威来源）。 */
            String slotCardinality,
            String status,
            /** 后端推荐候选（adjustedScore 排序第一；前端预选唯一权威来源，可空）。 */
            String recommendedCandidateId,
            List<PipelineAssetDecision.CandidateSummaryDto> candidateSummaries,
            List<String> selectedCandidateIds,
            String resolutionType,
            boolean requiredSlot,
            LocalDateTime createdAt,
            LocalDateTime resolvedAt
    ) {
        public static AssetDecisionDto from(PipelineAssetDecision entity, ObjectMapper mapper) {
            List<PipelineAssetDecision.CandidateSummaryDto> summaries = List.of();
            if (entity.getSafeSummariesJson() != null) {
                try {
                    summaries = mapper.readValue(entity.getSafeSummariesJson(), mapper.getTypeFactory()
                            .constructCollectionType(List.class, PipelineAssetDecision.CandidateSummaryDto.class));
                } catch (Exception e) {
                    throw new IllegalStateException("候选摘要读取失败（fail closed）", e);
                }
            }
            List<String> selected = List.of();
            if (entity.getSelectedCandidateIdsJson() != null) {
                try {
                    selected = mapper.readValue(entity.getSelectedCandidateIdsJson(),
                            mapper.getTypeFactory().constructCollectionType(List.class, String.class));
                } catch (Exception e) {
                    throw new IllegalStateException("候选列表读取失败（fail closed）", e);
                }
            }
            return new AssetDecisionDto(entity.getId(), entity.getTaskId(), entity.getRunId(),
                    entity.getDecisionId(), entity.getSlotKey(), entity.getRoleName(),
                    entity.getRoleKind().name(), entity.getSlotCardinality().name(),
                    entity.getStatus().name(), entity.getRecommendedCandidateId(), summaries, selected,
                    entity.getResolutionType() == null ? null : entity.getResolutionType().name(),
                    entity.isRequiredSlot(), entity.getCreatedAt(), entity.getResolvedAt());
        }
    }

    // ==================== 受控异常（API 映射 400/409/404） ====================

    /** 无效请求（400）。 */
    public static final class InvalidDecisionRequestException extends RuntimeException {
        public InvalidDecisionRequestException(String message) {
            super(message);
        }
    }

    /** 冲突（409）。 */
    public static final class DecisionConflictException extends RuntimeException {
        public DecisionConflictException(String message) {
            super(message);
        }
    }

    /** 不存在（404）。 */
    public static final class DecisionNotFoundException extends RuntimeException {
        public DecisionNotFoundException(String message) {
            super(message);
        }
    }
}
