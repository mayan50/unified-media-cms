package com.unifiedmedia.cms.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PLUGIN-03A.1 七：安全错误摘要单元测试 —
 * 虚构 token URL、userinfo URL、绝对路径、secretRef 值在持久化摘要中绝不出现原值；
 * 普通业务错误保留可诊断主干（不全部退化为"执行失败"）。
 */
class SafeErrorSummariesTest {
    @Test
    void persistenceDiagnosticsNeverReachUsers() {
        String raw = "could not execute statement [ERROR: duplicate key value violates unique constraint "
                + "\"uk_node_attempt_sequence\" Key(task_id)=(private-record-id)] [insert into private_table values(secret-value)]";
        assertThat(SafeErrorSummaries.summarize(raw)).isEqualTo("保存处理记录失败，请重试；若仍失败，请查看服务诊断记录");
        assertThat(SafeErrorSummaries.summarize("资料字段不完整，请补充作者")).contains("补充作者");
    }

    @Test
    void historicalTaskAndRunMessagesAreSafeWithoutRewritingHistory() {
        String raw = "could not execute statement [insert into hidden values('private-value')]";
        var task = com.unifiedmedia.cms.entity.PipelineTask.builder().errorMessage(raw).build();
        var run = com.unifiedmedia.cms.entity.PipelineRun.builder().errorMessage(raw).statusMessage(raw).build();
        assertThat(task.getErrorMessage()).doesNotContain("private-value", "hidden");
        var summary = com.unifiedmedia.cms.pipeline.run.RunSummaryDTO.from(run, 1);
        var detail = com.unifiedmedia.cms.pipeline.run.RunDetailDTO.from(run, 1, java.util.Map.of());
        assertThat(summary.errorMessage()).isEqualTo(task.getErrorMessage());
        assertThat(detail.statusMessage()).isEqualTo(task.getErrorMessage());
        assertThat(run.getErrorMessage()).isEqualTo(raw); // read protection, not a destructive rewrite
    }

    @Test
    @DisplayName("token query 参数整段剥离（不回显参数名与值）")
    void tokenQueryStripped() {
        String out = SafeErrorSummaries.summarize(
                "调用失败: https://api.example.com/v1/fetch?token=supersecret123&x=1 返回 500");
        assertThat(out).doesNotContain("supersecret123").doesNotContain("token=");
        assertThat(out).doesNotContain("x=1").doesNotContain("?");
        assertThat(out).contains("api.example.com").contains("调用失败");
    }

    @Test
    @DisplayName("userinfo 凭证替换为占位符")
    void userInfoMasked() {
        String out = SafeErrorSummaries.summarize("连接失败: ftp://backup:hunter2@files.example.com/data");
        assertThat(out).doesNotContain("hunter2");
        assertThat(out).contains("files.example.com");
    }

    @Test
    @DisplayName("绝对本地路径只保留文件名（目录不外发）")
    void absolutePathStripped() {
        String out = SafeErrorSummaries.summarize("写入失败: /home/example/private/dir/report-final.pdf 已占用");
        assertThat(out).doesNotContain("/home/example/private").doesNotContain("private/dir");
        assertThat(out).contains("report-final.pdf");
    }

    @Test
    @DisplayName("Windows 盘符路径同样剥离目录")
    void windowsPathStripped() {
        String out = SafeErrorSummaries.summarize("read error: C:\\Users\\my\\secrets\\key.pem not found");
        assertThat(out).doesNotContain("C:\\Users").doesNotContain("secrets");
        assertThat(out).contains("key.pem");
    }

    @Test
    @DisplayName("secretRef 引用值替换为占位符")
    void secretRefMasked() {
        String out = SafeErrorSummaries.summarize(
                "解析失败: {\"$secretRef\": \"env:DB_PASS\"} 无法解析");
        assertThat(out).doesNotContain("env:DB_PASS");
    }

    @Test
    @DisplayName("普通业务错误保留可理解主干（不退化为通用'执行失败'）")
    void normalBusinessErrorPreserved() {
        String out = SafeErrorSummaries.summarize("章节解析失败：未识别到任何章节标题");
        assertThat(out).isEqualTo("章节解析失败：未识别到任何章节标题");
    }

    @Test
    @DisplayName("A.3 二组合：Bearer 前缀 + URL —— 前缀与 query 均被清洗，host 保留")
    void bearerPrefixBeforeUrlSanitized() {
        String out = SafeErrorSummaries.summarize(
                "Authorization: Bearer TOPSECRET https://api.example/path");
        assertThat(out).doesNotContain("TOPSECRET");
        assertThat(out).doesNotContain("Bearer TOPSECRET");
        assertThat(out).contains("api.example");
        assertThat(out).contains("Authorization");
    }

    @Test
    @DisplayName("A.3 二组合：token= 前缀 + URL query —— 键值与 query 均被清洗")
    void tokenPrefixBeforeUrlSanitized() {
        String out = SafeErrorSummaries.summarize(
                "token=TOPSECRET https://api.example/path?q=hidden");
        assertThat(out).doesNotContain("TOPSECRET");
        assertThat(out).doesNotContain("hidden");
        assertThat(out).doesNotContain("q=");
        assertThat(out).doesNotContain("?");
        assertThat(out).contains("api.example");
        assertThat(out).contains("token");
    }

    @Test
    @DisplayName("A.3 二组合：Cookie 前缀 + URL —— 头值被清洗、host 保留")
    void cookiePrefixBeforeUrlSanitized() {
        String out = SafeErrorSummaries.summarize(
                "Cookie: session=TOPSECRET https://api.example/path");
        assertThat(out).doesNotContain("TOPSECRET");
        assertThat(out).contains("api.example");
        assertThat(out).contains("Cookie");
    }

    @Test
    @DisplayName("A.3 二组合：userinfo URL + 前缀共存 —— userinfo 占位、前缀清洗、host 保留")
    void userInfoUrlWithPrefixSanitized() {
        String out = SafeErrorSummaries.summarize(
                "token=TOPSECRET https://user:pass@api.example/path");
        assertThat(out).doesNotContain("TOPSECRET").doesNotContain("user:pass").doesNotContain("pass@");
        assertThat(out).contains("api.example").contains("token");
    }

    @Test
    @DisplayName("null/空白输入 → null（保持既有无错误语义）")
    void nullSafe() {
        assertThat(SafeErrorSummaries.summarize(null)).isNull();
        assertThat(SafeErrorSummaries.summarize("  ")).isNull();
    }

    @Test
    @DisplayName("超长消息截断到 500 字符")
    void longMessageTruncated() {
        String longMsg = "x".repeat(800);
        String out = SafeErrorSummaries.summarize(longMsg);
        assertThat(out.length()).isLessThanOrEqualTo(500);
    }
}
