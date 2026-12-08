package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import com.unifiedmedia.cms.storage.spi.StorageProviderException.Code;
import com.unifiedmedia.cms.storage.spi.StorageProviderException.ConnectionFailure;

/** Product-facing messages shared by direct operations and background book tasks. */
public final class StorageFailureMessages {
    private StorageFailureMessages() {}

    public static String message(StorageProviderException failure) {
        // 2026-11-23 修复轮：区分「可确认的网络读取超时」「连接建立失败」「限频且带等待时间」，
        // 不再把三类暂时失败压成同一句「请检查来源可访问性」。
        if (failure.code() == Code.UNAVAILABLE) {
            if (failure.confirmedTimeout()) return "存储数据传输超时，请检查网络或稍后重试";
            if (failure.connectionFailure() == ConnectionFailure.CONNECT_TIMEOUT)
                return "连接存储服务超时，请检查网络后重试";
            if (failure.connectionFailure() != ConnectionFailure.NONE)
                return "无法连接存储服务（连接建立失败），请检查网络后重试";
        }
        return switch(failure.code()) {
            case AUTH_REQUIRED -> "存储授权已失效，请重新授权";
            case NOT_FOUND -> "存储文件或目录不存在";
            case RATE_LIMITED -> failure.retryAfterSeconds() > 0
                    ? "存储服务限频，请约 " + failure.retryAfterSeconds() + " 秒后重试"
                    : "存储服务请求过于频繁，请稍后重试";
            case SERVICE_REJECTED -> failure.httpStatus() == 403
                    ? "存储服务拒绝请求（HTTP 403，原因待确认，不一定是限频）"
                    : failure.httpStatus() == 405
                    ? "存储服务拒绝该请求方式（HTTP 405，原因待确认）"
                    : "存储服务拒绝当前请求（原因待确认），请检查权限或稍后重试";
            case CONFLICT -> "存储文件已变化，请刷新后重试";
            case INVALID_RESPONSE -> "存储插件返回的数据无效";
            case UNAVAILABLE -> "存储服务暂不可用，请检查连接或稍后重试";
            case FILE_TOO_LARGE -> "文件超过当前存储读取方式的大小限制";
            case DIRECTORY_TOO_LARGE -> "目录项数超过单次浏览上限，未加载文件列表";
        };
    }
}
