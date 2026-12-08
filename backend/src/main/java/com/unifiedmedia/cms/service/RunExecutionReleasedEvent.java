package com.unifiedmedia.cms.service;

import java.util.UUID;

/**
 * Run 释放执行权后的同步领域事件。
 * 由 {@link RunResumeHandover} 监听并接手同 Run 排队待续跑的任务，
 * 避免 {@link PipelineJobService} 与 {@link RunResumeHandover} 双向依赖成环。
 */
public record RunExecutionReleasedEvent(UUID runId) {}
