package com.unifiedmedia.cms.resources;

import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.Set;

@Component
public class ResourceCacheLifecycle {
    private static final Logger log = LoggerFactory.getLogger(ResourceCacheLifecycle.class);
    private static final Set<String> RELEASABLE = Set.of("SUCCESS", "WARN", "SKIPPED", "CANCELLED");
    private final FileResourceManagement resources;
    private final FileCacheSettingsService settings;
    private final PipelineTaskRepository tasks;
    private final LocalWriteStagingService writes;
    private final com.unifiedmedia.cms.library.store.LibraryMetadataCacheMaintenance libraryCache;
    public ResourceCacheLifecycle(FileResourceManagement resources, FileCacheSettingsService settings,
                                  PipelineTaskRepository tasks, LocalWriteStagingService writes,
                                  com.unifiedmedia.cms.library.store.LibraryMetadataCacheMaintenance libraryCache) {
        this.resources = resources; this.settings = settings; this.tasks = tasks; this.writes=writes;
        this.libraryCache=libraryCache;
    }
    @EventListener(ApplicationReadyEvent.class)
    @Order(Ordered.LOWEST_PRECEDENCE)
    public void recoverAfterTaskRecovery() {
        resources.configure(settings.get());
        var result = resources.recover(taskId -> tasks.findStatusById(taskId).map(RELEASABLE::contains).orElse(false));
        log.info("临时资源恢复：删除={}，失败={}，保留={}", result.deleted(), result.failed(), result.ignored());
        var local=writes.recover();
        log.info("本地写入暂存恢复：完成={}，保留={}",local.deleted(),local.retained());
    }
    /**
     * 资源库可重建副本的系统回收（REQ-LIBRARY-01 2026-11-19）：默认每天一次，按系统缓存策略的
     * 容量与过期条件执行；开关与容量都在系统缓存设置里，不在资源库上单独配置。
     * 保护判断复用各库释放流程（使用中、待同步、缺少可验证正式副本一律保留）。
     */
    @Scheduled(cron = "${cms.library.cache.cleanup-cron:0 30 3 * * *}")
    public void cleanLibraryCache() {
        try {
            var report = libraryCache.sweep();
            if (!"DONE".equals(report.state())) return;
            log.info("资源库资料缓存回收：库={}，组={}，文件={}，字节={}，受保护组={}",
                    report.libraries(), report.evictedGroups(), report.evictedFiles(),
                    report.evictedBytes(), report.protectedGroups());
        } catch (RuntimeException e) { log.warn("资源库资料缓存回收失败，保留既有副本"); }
    }

    /** 默认每周一次；设置中的开关决定是否执行，不叠加 24h 闲置清理。 */
    @Scheduled(cron = "${cms.resources.file-cache.cleanup-cron:0 0 3 * * MON}")
    public void cleanWeekly() {
        if (!resources.policy().weeklyCleanupEnabled()) return;
        try {
            var result = resources.clearCache(null);
            resources.retryCleanup(taskId -> tasks.findStatusById(taskId).map(RELEASABLE::contains).orElse(false));
            writes.recover();
            log.info("文件缓存清理：删除={}，失败={}，使用中={}", result.deleted(), result.failed(), result.ignored());
        } catch (RuntimeException e) { log.warn("文件缓存清理失败，保留资源登记"); }
    }
}
