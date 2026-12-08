package com.unifiedmedia.cms.content;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;
import org.springframework.scheduling.annotation.Scheduled;

/** Ownership recovery, not cache eviction: failed/pending tasks retain their accepted image. */
@Component @RequiredArgsConstructor @Slf4j
public class TaskImageLifecycle {
    private final TaskImageStagingService images;
    @EventListener(ApplicationReadyEvent.class) @Order(Ordered.LOWEST_PRECEDENCE)
    public void recoverAfterTasks() {images.validateSchema();recover();}
    @Scheduled(fixedDelayString="${cms.resources.task-image-recovery-ms:60000}")
    public void recover() {
        try { int count=images.recover(); if(count>0) log.info("来源暂存图片释放数量={}",count); }
        catch(RuntimeException failure) { log.warn("来源暂存图片恢复未完成，保留记录，异常类型={}",failure.getClass().getSimpleName()); }
    }
}
