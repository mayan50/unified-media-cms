package com.unifiedmedia.cms.dto;

import java.util.UUID;

public record JobStatusResponse(UUID jobId, String status) {}