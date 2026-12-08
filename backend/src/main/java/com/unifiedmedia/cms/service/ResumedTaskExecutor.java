package com.unifiedmedia.cms.service;

import java.util.UUID;

/** 单任务恢复执行入口，解耦 {@link RunResumeHandover} 与具体作业执行服务。 */
@FunctionalInterface
public interface ResumedTaskExecutor {
    void executeResumedTask(UUID taskId, UUID runId);
}
