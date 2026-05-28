package com.unifiedmedia.cms.dto;

import java.util.UUID;

public record TaskStatusResponse(UUID taskId, String status) {}