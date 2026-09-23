package com.unifiedmedia.cms.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 资产更新响应 DTO — 类型安全替代 Map<String, Object>。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssetUpdateResponse {
    private boolean success;
}
