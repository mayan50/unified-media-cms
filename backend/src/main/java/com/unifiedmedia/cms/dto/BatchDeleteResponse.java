package com.unifiedmedia.cms.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 批量删除响应 DTO — 类型安全替代 Map<String, Object>。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BatchDeleteResponse {
    private int deleted;
}
