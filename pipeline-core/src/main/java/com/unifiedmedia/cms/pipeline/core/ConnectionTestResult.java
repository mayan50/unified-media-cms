package com.unifiedmedia.cms.pipeline.core;

/**
 * 存储节点连通性测试结果。
 */
public record ConnectionTestResult(
        boolean success,
        String message,
        boolean bucketExists
) {
    public static ConnectionTestResult ok(String message) {
        return new ConnectionTestResult(true, message, true);
    }

    public static ConnectionTestResult ok(String message, boolean bucketExists) {
        return new ConnectionTestResult(true, message, bucketExists);
    }

    public static ConnectionTestResult fail(String message) {
        return new ConnectionTestResult(false, message, false);
    }

    public static ConnectionTestResult fail(String message, boolean bucketExists) {
        return new ConnectionTestResult(false, message, bucketExists);
    }
}
