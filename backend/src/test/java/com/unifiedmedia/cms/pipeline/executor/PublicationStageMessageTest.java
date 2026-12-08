package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 2026-11-23 修复轮：失败阶段（源读取/上传/回读/登记）＋脱敏原因＋下一步提示的消息合同。
 * 限频带等待秒数；可确认读取超时带插件侧静态短语；未知原因只报稳定分类，绝不透出
 * 原始报文（可能嵌入签名 URL、Cookie 或沙盒路径）。
 */
class PublicationStageMessageTest {
    @Test void rateLimitCarriesStageAndWaitSeconds() {
        var failure=PublicationStageException.of(PublicationStageException.Stage.TARGET_UPLOAD,
                new StorageProviderException(StorageProviderException.Code.RATE_LIMITED,120));
        assertThat(failure.getMessage())
                .contains("目标上传失败").contains("限频").contains("120 秒")
                .contains("目标可能已写入").doesNotContain("本次未在目标写入新文件");
    }

    @Test void confirmedTimeoutUsesHostOwnedText() {
        var failure=PublicationStageException.of(PublicationStageException.Stage.READBACK_VERIFY,
                StorageProviderException.confirmedTimeout("https://private.example/?token=secret /tmp/input.pdf"));
        assertThat(failure.getMessage())
                .contains("回读校验失败").contains("数据传输超时").contains("重试会先核验原目标")
                .doesNotContain("http").doesNotContain("/tmp");
    }

    @Test void unknownCauseOnlyReportsTheStableClassification() {
        var failure=PublicationStageException.of(PublicationStageException.Stage.REGISTRATION,
                new RuntimeException("https://private.example/?token=secret /tmp/sandbox/x.epub UID=secret"));
        assertThat(failure.getMessage())
                .contains("登记失败").contains("原因未分类").contains("按发布证据补登记")
                .doesNotContain("token").doesNotContain("/tmp").doesNotContain("UID");
    }

    @Test void readbackMismatchReportsConflictInsteadOfRetryHint() {
        assertThat(PublicationStageException.readbackMismatch("发布目标内容与本次输入不一致（内容冲突，需人工确认）").getMessage())
                .contains("回读校验失败").contains("内容冲突").doesNotContain("稍后重试");
    }

    @Test void serviceRejectedUsesHostOwnedTextAndNeverMislabelsAsRateLimit() {
        var rejected403=PublicationStageException.of(PublicationStageException.Stage.TARGET_UPLOAD,
                StorageProviderException.serviceRejected(403));
        assertThat(rejected403.getMessage())
                .contains("目标上传失败").contains("HTTP 403").contains("原因待确认")
                .doesNotContain("请求过于频繁");
        var rejected405=PublicationStageException.of(PublicationStageException.Stage.SOURCE_READ,
                StorageProviderException.serviceRejected(405));
        assertThat(rejected405.getMessage())
                .contains("源读取失败").contains("HTTP 405").contains("原因待确认");
        var rawLeakGuard=PublicationStageException.of(PublicationStageException.Stage.TARGET_UPLOAD,
                new StorageProviderException(StorageProviderException.Code.SERVICE_REJECTED,"https://secret.example/?cookie=abc"));
        assertThat(rawLeakGuard.getMessage())
                .contains("原因待确认").doesNotContain("secret.example").doesNotContain("cookie");
    }
}
