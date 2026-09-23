package com.unifiedmedia.cms.dto;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * 系统运维 Job DTO。
 */
@Data
@Builder
public class SysOpsJobDTO {

    private UUID id;
    private String jobType;
    private String status;
    private Integer totalCount;
    private Integer successCount;
    private Integer failedCount;
    private Map<String, Object> payload;
    private LocalDateTime createdAt;
    private LocalDateTime finishedAt;
}
