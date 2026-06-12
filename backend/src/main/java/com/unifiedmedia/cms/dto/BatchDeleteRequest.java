package com.unifiedmedia.cms.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 批量删除请求 DTO — 类型安全替代 Map<String, Object>。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class BatchDeleteRequest {
    @NotEmpty(message = "ids 不能为空")
    private List<String> ids;
}
