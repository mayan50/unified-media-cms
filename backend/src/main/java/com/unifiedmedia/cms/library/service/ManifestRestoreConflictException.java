package com.unifiedmedia.cms.library.service;

/**
 * 四轮返工（Spec P1）：恢复时本库正式副本与来源清单存在不可调和的冲突
 * （损坏、库身份不匹配、组键不一致或封面校验失败）。
 * <p>
 * 抛出后由恢复主循环落分项 FAILED 并计入 RestoreReport.errors——显式失败，
 * 严禁静默回退到来源旧资料混用建组，也不靠目录枚举顺序决定谁胜出。
 */
public class ManifestRestoreConflictException extends IllegalStateException {

    public ManifestRestoreConflictException(String message) {
        super(message);
    }

    public ManifestRestoreConflictException(String message, Throwable cause) {
        super(message, cause);
    }
}
