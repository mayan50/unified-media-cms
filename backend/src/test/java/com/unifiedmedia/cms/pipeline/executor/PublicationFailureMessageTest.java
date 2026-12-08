package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.pipeline.core.AssetRole;
import com.unifiedmedia.cms.product.BookPublicationReceipt;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/** 发布失败不再只报“附件保存失败”：给出实际环节、已脱敏原因，且不泄露来源路径。容量阈值本身不改动。 */
class PublicationFailureMessageTest {
    @Test
    void failureSummaryAndReceiptNameTheFailingRoleAndActionableReason() {
        String reason = "所选存储剩余容量不足或低于配置阈值（可用 0.10 GiB），未写入文件";
        var result = new VfsSaveExecutor.ExecuteResult(List.of(),
                List.of(new VfsSaveExecutor.FailedCommand(AssetRole.COVER, "safe-source", reason)));

        assertThat(result.hasFailures()).isTrue();
        assertThat(result.failureSummary())
                .contains("封面").contains("发布落盘失败").contains("容量不足")
                .doesNotContain("safe-source");

        var receipt = BookPublicationReceipt.of(result);
        assertThat(receipt.get("failed")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        var failures = (List<Map<String, String>>) receipt.get("failures");
        assertThat(failures).singleElement().satisfies(item -> {
            assertThat(item.get("role")).isEqualTo("COVER");
            assertThat(item.get("reason")).isEqualTo(reason);
            assertThat(item).doesNotContainKey("source");
        });
    }
}
