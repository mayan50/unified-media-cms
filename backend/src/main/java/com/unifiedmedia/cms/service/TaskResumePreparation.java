package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineTask;

/**
 * 任务恢复前的状态清理策略：按暂停原因（失败重试 / 等待确认 / 选源仲裁等）解耦，
 * 使 {@link RunResumeHandover} 不再硬编码具体业务审核类型。
 * 新增人工确认环节时，只要按约定写入 {@code organizationOutcome["waiting"]}
 * 或注册自定义 {@code @Component TaskResumePreparation}，即可自动接入恢复流程。
 */
public interface TaskResumePreparation {

    /**
     * 判断当前策略是否负责清理该任务在恢复前的状态。
     *
     * @param task           锁内的任务实体（尚未切回 PENDING）
     * @param previousStatus 恢复前的任务状态（如 FAILED / PENDING_ARBITRATION）
     * @param waitingKind    续跑凭据记录的等待阶段标识（可能为 null）
     */
    boolean supports(PipelineTask task, String previousStatus, String waitingKind);

    /**
     * 在锁内、凭据已消费且状态已切回 {@code PENDING} 后执行业务字段清理。
     */
    void prepare(PipelineTask task, String waitingKind);
}
