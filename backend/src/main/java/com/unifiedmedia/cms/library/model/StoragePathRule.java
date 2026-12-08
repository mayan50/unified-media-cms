package com.unifiedmedia.cms.library.model;

import java.util.UUID;

/** 任务冻结的路径规则，不携带输出节点或目录。 */
public record StoragePathRule(UUID id, UUID libraryId, String mediaCategory, int priority, String template) {}
