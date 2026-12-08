package com.unifiedmedia.cms.pipeline.run;

import java.util.UUID;

/**
 * POST /api/pipeline/jobs/{jobId}/start 的响应 — 返回真实 runId。
 */
public record StartRunResponse(UUID jobId, UUID runId, String status) {}
