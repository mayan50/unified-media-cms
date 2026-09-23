package com.unifiedmedia.cms.dto;

import java.time.LocalDateTime;
import java.util.UUID;

public record TaskListItem(
        UUID id,
        UUID jobId,
        String filePath,
        UUID assetId,
        String assetTitle,
        String status,
        String lastCompletedNode,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {}
