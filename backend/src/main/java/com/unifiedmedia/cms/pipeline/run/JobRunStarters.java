package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.library.service.LibraryScanRunStarter;
import com.unifiedmedia.cms.product.BookOperationRunStarter;

import java.util.List;

/**
 * 供非 Spring 容器直接构造 {@link PipelineRunService} 的单测使用的无状态默认启动策略集合。
 * Spring 运行时由容器按 {@code @Order} 自动注入全部 {@link JobRunStarter} Bean。
 */
final class JobRunStarters {
    private JobRunStarters() {}

    static List<JobRunStarter> statelessDefaults() {
        return List.of(
                new BookOperationRunStarter(),
                new LibraryScanRunStarter()
        );
    }
}
