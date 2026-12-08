package com.unifiedmedia.cms.pipeline.nodes.io;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BookMetadataResolutionRegressionTest {
    @Test void acceptedTitleReplacesOnlyExplicitFilenamePlaceholder() throws Exception {
        var ctx=new State();
        ctx.asset.setTitleDirect("书名_作者");ctx.asset.setTitleProvisional(true);
        ctx.patches = List.of(patch("identity",Map.of("title",FieldValue.of("书名",Confidence.MEDIUM))));
        ctx.resolve();
        assertThat(ctx.asset.getTitle()).isEqualTo("书名");
        assertThat(ctx.asset.isTitleProvisional()).isFalse();
        var metadata=ctx.metadata;
        assertThat(metadata.title()).isEqualTo("书名");
        assertThat(metadata.fields().get("title").confidence()).isEqualTo(Confidence.MEDIUM);
    }

    @Test void matchingFilenameTextDoesNotProveExistingTitleIsPlaceholder() throws Exception {
        var ctx=new State();
        ctx.asset.setTitleDirect("书名_作者");
        ctx.patches = List.of(patch("identity",Map.of("title",FieldValue.of("书名",Confidence.MEDIUM))));
        ctx.resolve();
        assertThat(ctx.asset.getTitle()).isEqualTo("书名_作者");
        assertThat((ctx.metadata).title()).isEqualTo("书名_作者");
    }

    @Test void lockedOrLowConfidenceCandidateCannotReplaceFilenamePlaceholder() throws Exception {
        var ctx=new State();
        ctx.asset.setTitleLock("人工标题");ctx.asset.setTitleProvisional(true);
        ctx.patches = List.of(patch("identity",Map.of("title",FieldValue.of("候选标题",Confidence.MEDIUM))));
        ctx.resolve();assertThat(ctx.asset.getTitle()).isEqualTo("人工标题");
        var low=new State();
        low.asset.setTitleDirect("占位标题");low.asset.setTitleProvisional(true);
        low.patches = List.of(patch("identity",Map.of("title",FieldValue.of("低可信标题",Confidence.LOW))));
        low.resolve();assertThat(low.asset.getTitle()).isEqualTo("占位标题");
        assertThat(low.asset.isTitleProvisional()).isTrue();
    }

    private static final class State {
        AssetDraft asset=new AssetDraft();
        BookDetailDraft detail=new BookDetailDraft();
        List<EnrichmentResult> patches=List.of();
        ResolvedMetadata metadata;
        void resolve() {
            metadata=com.unifiedmedia.cms.product.BookMetadataResolution.resolve(patches,asset,detail,List.of(),false).metadata();
        }
    }

    private static EnrichmentResult patch(String source, Map<String, FieldValue> fields) {
        return new EnrichmentResult(source, fields);
    }

    @Test
    @DisplayName("多补丁统一合并：HIGH 胜出；输出与 Draft 应用一致")
    void mergesPatchesAndAppliesToDraft() throws Exception {
        State ctx = new State();
        ctx.asset = new AssetDraft();
        ctx.patches = List.of(
                patch("book_identity", Map.of("title", FieldValue.of("文件名标题", Confidence.MEDIUM))),
                patch("jjwxc", Map.of("title", FieldValue.of("晋江标题", Confidence.HIGH))),
                patch("douban", Map.of("summary", FieldValue.of("豆瓣简介", Confidence.HIGH))));

        ctx.resolve();

        ResolvedMetadata resolved = ctx.metadata;
        assertThat(resolved).isNotNull();
        assertThat(resolved.title()).isEqualTo("晋江标题");
        assertThat(resolved.summary()).isEqualTo("豆瓣简介");
        assertThat(resolved.fields().get("title").confidence()).isEqualTo(Confidence.HIGH);

        assertThat(ctx.asset.getTitle()).isEqualTo("晋江标题");
        assertThat(ctx.asset.getSummary()).isEqualTo("豆瓣简介");
    }

    @Test
    @DisplayName("同优先级与置信度按来源 ID 排序，不按到达顺序")
    void inputOrderStable() throws Exception {
        State ctx = new State();
        ctx.asset = new AssetDraft();
        ctx.patches = List.of(
                patch("second", Map.of("title", FieldValue.of("先到", Confidence.HIGH))),
                patch("first", Map.of("title", FieldValue.of("后到", Confidence.HIGH))));

        ctx.resolve();
        ResolvedMetadata resolved = ctx.metadata;
        assertThat(resolved.title()).isEqualTo("后到");
    }

    @Test
    @DisplayName("默认阈值接纳 MEDIUM、过滤 LOW")
    void defaultThresholdAcceptsMediumAndRejectsLow() throws Exception {
        State ctx = new State();
        ctx.asset = new AssetDraft();
        ctx.patches = List.of(
                patch("identity", Map.of(
                        "title", FieldValue.of("规则提取标题", Confidence.MEDIUM),
                        "summary", FieldValue.of("低可信简介", Confidence.LOW))));

        ctx.resolve();

        ResolvedMetadata resolved = ctx.metadata;
        assertThat(resolved.title()).isEqualTo("规则提取标题");
        assertThat(resolved.summary()).isNull();
        assertThat(ctx.asset.getTitle()).isEqualTo("规则提取标题");
    }

    @Test
    @DisplayName("resolved metadata 不泄漏值（toString）")
    void noValueLeak() {
        ResolvedMetadata resolved = ResolvedMetadata.of(Map.of(
                "title", FieldValue.of("绝密书名", Confidence.HIGH)));
        assertThat(resolved.toString()).doesNotContain("绝密书名");
        assertThat(resolved.toString()).contains("title");
    }

    @Test
    @DisplayName("空补丁输入 → 空 ResolvedMetadata 合法产出")
    void emptyPatchesProduceEmptyResult() throws Exception {
        State ctx = new State();
        // PLUGIN-03C：构造器会自动创建空 Draft —— 显式置空模拟纯结构任务
        // （无资产承载时不做必需字段检查），断言空补丁合法产出。
        ctx.asset = null;
        ctx.resolve();
        ResolvedMetadata resolved = ctx.metadata;
        assertThat(resolved).isNotNull();
        assertThat(resolved.fields()).isEmpty();
    }

    @Test
    @DisplayName("完整性检查读取最终草稿：已有人工标题时空来源不误触发裁决")
    void existingDraftValueSatisfiesCompleteness() throws Exception {
        State ctx = new State();
        AssetDraft draft = new AssetDraft();
        draft.setTitleLock("已有人工标题");
        ctx.asset = draft;

        ctx.resolve();

        ResolvedMetadata resolved = ctx.metadata;
        assertThat(resolved).isNotNull();
        assertThat(resolved.title()).isEqualTo("已有人工标题");
        assertThat(resolved.fields().get("title").locked()).isTrue();
        assertThat(ctx.asset.getTitle()).isEqualTo("已有人工标题");
    }

    @Test
    void downstreamGetsLockedEffectiveValuesNotRejectedSourceCandidates() throws Exception {
        State ctx = new State();
        ctx.asset.setTitleLock("人工书名");
        BookDetailDraft detail = new BookDetailDraft();
        detail.setPublisherLock("人工出版社");
        ctx.detail = detail;
        ctx.patches = List.of(patch("source", Map.of(
                "title", FieldValue.of("来源书名", Confidence.HIGH, "https://example.com/candidate"),
                "publisher", FieldValue.of("来源出版社", Confidence.HIGH),
                "summary", FieldValue.of("采用简介", Confidence.HIGH))));
        ctx.resolve();
        ResolvedMetadata result = ctx.metadata;
        assertThat(result.title()).isEqualTo("人工书名");
        assertThat(result.fields().get("publisher").value()).isEqualTo("人工出版社");
        assertThat(result.fields().get("title").sourceUrl()).isNull();
        assertThat(result.summary()).isEqualTo(ctx.asset.getSummary()).isEqualTo("采用简介");
    }

    @Test
    void automationLockDoesNotLeakBlockedCandidatesIntoOutput() throws Exception {
        State ctx = new State();
        ctx.asset.setTitleLock("已有书名");
        ctx.asset.setAutomationLocked(true);
        ctx.patches = List.of(patch("source", Map.of(
                "title", FieldValue.of("被拒书名", Confidence.HIGH),
                "summary", FieldValue.of("被拒简介", Confidence.HIGH))));
        ctx.resolve();
        ResolvedMetadata result = ctx.metadata;
        assertThat(result.title()).isEqualTo("已有书名");
        assertThat(result.summary()).isNull();
    }

    @Test
    void identicalCandidateCannotClaimManualValueProvenance() throws Exception {
        State ctx = new State();
        ctx.asset.setTitleLock("人工书名");
        ctx.patches = List.of(patch("source", Map.of(
                "title", FieldValue.of("人工书名", Confidence.MEDIUM, "https://example.com/candidate"))));
        ctx.resolve();
        ResolvedMetadata result = ctx.metadata;
        assertThat(result.fields().get("title").locked()).isTrue();
        assertThat(result.fields().get("title").sourceUrl()).isNull();
        assertThat(result.fields().get("title").confidence()).isEqualTo(Confidence.HIGH);
    }

}
