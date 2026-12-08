package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PLUGIN-01C：显式资产组装闭环业务测试（十三.1-13.6 领域层部分）。
 * <p>
 * 覆盖：核心模型不变量、自动封面四态、多插图批量接收、多裁决一次汇总、
 * 100-Task 批量隔离（90 自动 / 10 裁决）、发布屏障、PublicationPlan 路径冲突。
 */
class AssetAssemblyWorkflowTest {

    private static final MediaSourceReference REF =
            MediaSourceReference.parse("https://img.example.com/c/1.jpg");
    private static final UUID RUN = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();

    private static AssetDecisionEngine.AssetSlot coverSlot(boolean required) {
        return new AssetDecisionEngine.AssetSlot("cover",
                AssetRoleRef.standard(AssetRole.COVER), PortCardinality.OPTIONAL_ONE, required);
    }

    private static AssetDecisionEngine.AssetSlot illustrationSlot() {
        return new AssetDecisionEngine.AssetSlot("illustration",
                AssetRoleRef.standard(AssetRole.ILLUSTRATION), PortCardinality.MANY, false);
    }

    private static MediaArtifactCandidate cand(String id, String source, double score,
                                               AssetDecisionEngine.AssetSlot slot) {
        return MediaArtifactCandidate.valid(id, MediaCategory.IMAGE, MediaFormat.JPG,
                slot.role(), slot.slotKey(), source, REF, score);
    }

    private static AssetAssembler.AssemblyInput input(
            Map<String, AssetDecisionEngine.AssetSlot> slots,
            List<MediaArtifactCandidate> candidates,
            Map<String, AssetDecisionEngine.AssetSelectionPolicy> policies) {
        return input("t1", slots, candidates, policies);
    }

    private static AssetAssembler.AssemblyInput input(String taskKey,
            Map<String, AssetDecisionEngine.AssetSlot> slots,
            List<MediaArtifactCandidate> candidates,
            Map<String, AssetDecisionEngine.AssetSelectionPolicy> policies) {
        return new AssetAssembler.AssemblyInput(taskKey, Map.of("title", "书名"),
                candidates, slots, policies, Map.of(), "cover");
    }

    // ==================== 13.2 自动封面 ====================

    @Test
    @DisplayName("封面: 单个高置信可靠候选 → 自动选择（经阈值判定，非无条件）")
    void autoCoverSingleHighConfidence() {
        var slot = coverSlot(false);
        var outcome = AssetAssembler.assemble(input(
                Map.of("cover", slot),
                List.of(cand("c1", "jjwxc", 0.9, slot)),
                Map.of()), RUN, TASK);
        assertEquals(AssetAssemblyOutcome.AssemblyStatus.RESOLVED, outcome.status());
        assertEquals("c1", outcome.manifest().entries().get(0).candidateIds().get(0));
        assertEquals(ResolvedAssetEntry.SelectionReason.AUTO_SINGLE_CANDIDATE,
                outcome.manifest().entries().get(0).selectionReason());
    }

    @Test
    @DisplayName("封面: 单候选低于调整后阈值 → 人工裁决（单候选也过阈值）")
    void autoCoverBelowThresholdManual() {
        var slot = coverSlot(false);
        var policy = Map.of("cover", new AssetDecisionEngine.AssetSelectionPolicy(
                0.95, 0.2, AssetDecisionEngine.MissingPolicy.WARN,
                AssetDecisionEngine.InvalidCandidatePolicy.DISCARD, Map.of()));
        var outcome = AssetAssembler.assemble(input(
                Map.of("cover", slot),
                List.of(cand("c1", "jjwxc", 0.9, slot)), policy), RUN, TASK);
        assertEquals(AssetAssemblyOutcome.AssemblyStatus.PENDING_ARBITRATION, outcome.status());
        assertEquals(1, outcome.batch().requests().size());
        assertTrue(outcome.batch().requests().get(0).allowNone(), "可选封面允许不采用");
    }

    @Test
    @DisplayName("封面: 两个相近候选 → 人工裁决（一次汇总，不逐个询问）")
    void autoCoverTwoSimilarManual() {
        var slot = coverSlot(false);
        var outcome = AssetAssembler.assemble(input(
                Map.of("cover", slot),
                List.of(cand("c1", "jjwxc", 0.9, slot), cand("c2", "douban", 0.88, slot)),
                Map.of()), RUN, TASK);
        assertEquals(AssetAssemblyOutcome.AssemblyStatus.PENDING_ARBITRATION, outcome.status());
        assertEquals(1, outcome.batch().requests().size());
        assertEquals(2, outcome.batch().requests().get(0).candidateSummaries().size());
        // 推荐候选 = adjustedScore 排序第一
        assertEquals("c1", outcome.batch().requests().get(0).recommendedCandidateId());
    }

    @Test
    @DisplayName("封面: 明显领先候选 → 自动选择")
    void autoCoverClearLeader() {
        var slot = coverSlot(false);
        var outcome = AssetAssembler.assemble(input(
                Map.of("cover", slot),
                List.of(cand("c1", "jjwxc", 0.95, slot), cand("c2", "douban", 0.40, slot)),
                Map.of()), RUN, TASK);
        assertEquals(AssetAssemblyOutcome.AssemblyStatus.RESOLVED, outcome.status());
        assertEquals("c1", outcome.manifest().entries().get(0).candidateIds().get(0));
        assertEquals(ResolvedAssetEntry.SelectionReason.AUTO_THRESHOLD_MARGIN,
                outcome.manifest().entries().get(0).selectionReason());
    }

    // ==================== 13.3 多图片 ====================

    @Test
    @DisplayName("插图: 30 个明确候选 → 自动接受，0 个裁决请求")
    void thirtyIllustrationsAutoAccepted() {
        var slot = illustrationSlot();
        List<MediaArtifactCandidate> cands = new java.util.ArrayList<>();
        for (int i = 0; i < 30; i++) {
            cands.add(new MediaArtifactCandidate(String.format("ill-%02d", i), MediaCategory.IMAGE,
                    MediaFormat.JPG, slot.role(), slot.slotKey(), "epub-parser", null,
                    MediaSourceReference.parse("sandbox://t1/" + i + ".jpg"), 0.9, List.of(),
                    String.format("%08x", i + 1), "ill-" + i + ".jpg", i, Map.of(), false, null));
        }
        var outcome = AssetAssembler.assemble(input(
                Map.of("illustration", slot), cands, Map.of()), RUN, TASK);
        assertEquals(AssetAssemblyOutcome.AssemblyStatus.RESOLVED, outcome.status());
        assertEquals(30, outcome.manifest().entries().get(0).candidateIds().size());
    }

    @Test
    @DisplayName("插图: 去重且顺序稳定（order 升序）；封面与插图互不串位")
    void illustrationsDedupStableOrder() {
        var illSlot = illustrationSlot();
        var coverSlot = coverSlot(false);
        List<MediaArtifactCandidate> cands = new java.util.ArrayList<>();
        cands.add(cand("cover-a", "jjwxc", 0.9, coverSlot));
        cands.add(new MediaArtifactCandidate("ill-dup", MediaCategory.IMAGE, MediaFormat.JPG,
                illSlot.role(), illSlot.slotKey(), "epub-parser", null,
                MediaSourceReference.parse("sandbox://t1/dup.jpg"), 0.9, List.of(),
                "aaaa1111", "dup.jpg", 2, Map.of(), false, null));
        cands.add(new MediaArtifactCandidate("ill-first", MediaCategory.IMAGE, MediaFormat.JPG,
                illSlot.role(), illSlot.slotKey(), "epub-parser", null,
                MediaSourceReference.parse("sandbox://t1/first.jpg"), 0.9, List.of(),
                "aaaa1111", "first.jpg", 1, Map.of(), false, null));
        var outcome = AssetAssembler.assemble(input(
                Map.of("cover", coverSlot, "illustration", illSlot), cands, Map.of()), RUN, TASK);
        assertEquals(AssetAssemblyOutcome.AssemblyStatus.RESOLVED, outcome.status());
        var entries = outcome.manifest().entries();
        assertEquals(2, entries.size());
        var coverEntry = entries.stream().filter(e -> e.slotKey().equals("cover")).findFirst().orElseThrow();
        var illEntry = entries.stream().filter(e -> e.slotKey().equals("illustration")).findFirst().orElseThrow();
        assertEquals(List.of("cover-a"), coverEntry.candidateIds());
        assertEquals(List.of("ill-first"), illEntry.candidateIds(), "同 hash 去重保留 order 靠前者");
    }

    @Test
    @DisplayName("未知扩展角色不被硬编码丢弃（自定义角色槽位可配置并自动决策）")
    void customRoleSlotSupported() {
        var slot = new AssetDecisionEngine.AssetSlot("author-portrait",
                AssetRoleRef.custom("author-portrait"), PortCardinality.OPTIONAL_ONE, false);
        var candidate = MediaArtifactCandidate.valid("p1", MediaCategory.IMAGE, MediaFormat.JPG,
                slot.role(), slot.slotKey(), "scraper-x", REF, 0.9);
        var outcome = AssetAssembler.assemble(input(
                Map.of("author-portrait", slot), List.of(candidate), Map.of()), RUN, TASK);
        assertEquals(AssetAssemblyOutcome.AssemblyStatus.RESOLVED, outcome.status());
        assertEquals("author-portrait", outcome.manifest().entries().get(0).slotKey());
        assertEquals("author-portrait", outcome.manifest().entries().get(0).role().getName());
    }

    // ==================== 13.4 多裁决一次汇总 ====================

    @Test
    @DisplayName("多裁决: 封面+封底两个槽位同时待裁决 → 一个批次全部请求")
    void multiSlotArbitrationBatched() {
        var cover = coverSlot(false);
        var backdrop = new AssetDecisionEngine.AssetSlot("backdrop",
                AssetRoleRef.standard(AssetRole.BACKDROP), PortCardinality.OPTIONAL_ONE, false);
        var outcome = AssetAssembler.assemble(input(
                Map.of("cover", cover, "backdrop", backdrop),
                List.of(cand("c1", "jjwxc", 0.8, cover), cand("c2", "douban", 0.8, cover),
                        cand("b1", "jjwxc", 0.7, backdrop), cand("b2", "douban", 0.7, backdrop)),
                Map.of()), RUN, TASK);
        assertEquals(AssetAssemblyOutcome.AssemblyStatus.PENDING_ARBITRATION, outcome.status());
        assertEquals(2, outcome.batch().requests().size(), "一次展示全部待裁决槽位");
        var ids = outcome.batch().requests().stream()
                .map(AssetDecisionEngine.ManualDecisionRequest::decisionId).toList();
        assertEquals(2, ids.stream().distinct().count(), "同 Task 不同 slot → 不同 decisionId");
    }

    // ==================== 13.5 批量 100 Task ====================

    @Test
    @DisplayName("批量: 100 Task → 90 自动 10 裁决，互不阻塞，decisionId 全唯一")
    void hundredTasksNinetyAuto() {
        var slot = coverSlot(false);
        List<AssetAssembler.AssemblyInput> auto = new java.util.ArrayList<>();
        List<AssetAssembler.AssemblyInput> ambiguous = new java.util.ArrayList<>();
        for (int i = 0; i < 90; i++) {
            auto.add(input("task-" + i, Map.of("cover", slot),
                    List.of(cand("c-" + i, "s", 0.95, slot)), Map.of()));
        }
        for (int i = 0; i < 10; i++) {
            ambiguous.add(input("task-conflict-" + i, Map.of("cover", slot),
                    List.of(cand("x-" + i, "s", 0.8, slot), cand("y-" + i, "t", 0.8, slot)), Map.of()));
        }
        int autoCount = 0;
        var decisionIds = new java.util.LinkedHashSet<String>();
        for (var in : auto) {
            var o = AssetAssembler.assemble(in, RUN, TASK);
            assertEquals(AssetAssemblyOutcome.AssemblyStatus.RESOLVED, o.status());
            autoCount++;
        }
        for (var in : ambiguous) {
            var o = AssetAssembler.assemble(in, RUN, TASK);
            assertEquals(AssetAssemblyOutcome.AssemblyStatus.PENDING_ARBITRATION, o.status());
            decisionIds.add(o.batch().requests().get(0).decisionId());
        }
        assertEquals(90, autoCount);
        assertEquals(10, decisionIds.size(), "10 个裁决 ID 全唯一（Task 隔离）");
    }

    // ==================== 13.1 核心模型不变量 ====================

    @Test
    @DisplayName("模型: ONE 槽位多候选条目 / NON_EMPTY_MANY 空列表 / RESOLVED 含待决 全部拒绝")
    void manifestInvariants() {
        assertThrows(IllegalArgumentException.class, () -> new ResolvedAssetEntry("cover",
                AssetRoleRef.standard(AssetRole.COVER), PortCardinality.ONE,
                List.of("a", "b"), REF.toDisplayString(), "s", MediaFormat.JPG, null,
                ResolvedAssetEntry.SelectionReason.AUTO_SINGLE_CANDIDATE, false));
        assertThrows(IllegalArgumentException.class, () -> new ResolvedAssetEntry("ill",
                AssetRoleRef.standard(AssetRole.ILLUSTRATION), PortCardinality.NON_EMPTY_MANY,
                List.of(), REF.toDisplayString(), "s", MediaFormat.JPG, null,
                ResolvedAssetEntry.SelectionReason.AUTO_MULTI_ACCEPTED, false));
        // RESOLVED manifest 不得含待裁决项
        var manifest = ResolvedAssetManifest.builder(RUN, TASK, "t").addPendingDecision("dec-1").build();
        assertThrows(IllegalArgumentException.class, () -> AssetAssemblyOutcome.resolved(manifest));
    }

    @Test
    @DisplayName("模型: 同一 ONE 槽位两个条目拒绝；toString 不含引用")
    void manifestSlotUniquenessAndToStringSafety() {
        var entry1 = new ResolvedAssetEntry("cover", AssetRoleRef.standard(AssetRole.COVER),
                PortCardinality.OPTIONAL_ONE, List.of("a"), REF.toDisplayString(), "s",
                MediaFormat.JPG, null, ResolvedAssetEntry.SelectionReason.AUTO_SINGLE_CANDIDATE, false);
        var entry2 = new ResolvedAssetEntry("cover", AssetRoleRef.standard(AssetRole.COVER),
                PortCardinality.OPTIONAL_ONE, List.of("b"), REF.toDisplayString(), "s",
                MediaFormat.JPG, null, ResolvedAssetEntry.SelectionReason.MANUAL_ARBITRATION, false);
        var b = ResolvedAssetManifest.builder(RUN, TASK, "t").addEntry(entry1).addEntry(entry2);
        assertThrows(IllegalArgumentException.class, b::build);

        var secretRef = MediaSourceReference.parse("https://img.example.com/p?token=TOPSECRET");
        var safe = new ResolvedAssetEntry("cover", AssetRoleRef.standard(AssetRole.COVER),
                PortCardinality.OPTIONAL_ONE, List.of("a"),
                secretRef.toDisplayString(), "s", MediaFormat.JPG, null,
                ResolvedAssetEntry.SelectionReason.AUTO_SINGLE_CANDIDATE, false);
        assertFalse(safe.toString().contains("TOPSECRET"));
    }

    // ==================== 13.6 发布屏障（领域层） ====================

    @Test
    @DisplayName("发布屏障: 有未决裁决的 manifest → PublicationPlanner 拒绝规划")
    void publishBarrierBlocksPlanning() {
        var manifest = ResolvedAssetManifest.builder(RUN, TASK, "t")
                .addPendingDecision("dec-1").build();
        assertThrows(IllegalStateException.class,
                () -> PublicationPlanner.plan(manifest, PublicationPolicy.defaultPolicy(), (template,vars)->vars.get("logicalBase").toString()));
    }

    @Test
    @DisplayName("发布计划: 路径冲突拒绝；相对路径强制")
    void publicationPlanPathConflicts() {
        var entry = new ResolvedAssetEntry("cover", AssetRoleRef.standard(AssetRole.COVER),
                PortCardinality.OPTIONAL_ONE, List.of("a"), REF.toDisplayString(), "s",
                MediaFormat.JPG, "cover.jpg", ResolvedAssetEntry.SelectionReason.AUTO_SINGLE_CANDIDATE, false);
        var manifest = ResolvedAssetManifest.builder(RUN, TASK, "t")
                .primaryArtifactSlot("cover").addEntry(entry)
                .metadata("title", "书名").build();
        var plan = PublicationPlanner.plan(manifest, PublicationPolicy.defaultPolicy(), (template,vars)->vars.get("logicalBase").toString());
        assertEquals(1, plan.entries().size());
        assertFalse(plan.entries().get(0).targetPath().startsWith("/"));

        // 绝对路径注入拒绝
        assertThrows(IllegalArgumentException.class, () -> new PublicationPlan.PlannedArtifact(
                "cand-a", "cover", AssetRoleRef.standard(AssetRole.COVER), true, "/abs/path",
                MediaCategory.BOOK, SourceFileAction.NONE));
    }

    @Test
    @DisplayName("发布计划: 确定性 —— 相同 manifest + 策略 → 相同计划")
    void publicationPlanDeterministic() {
        var entry = new ResolvedAssetEntry("cover", AssetRoleRef.standard(AssetRole.COVER),
                PortCardinality.OPTIONAL_ONE, List.of("a"), REF.toDisplayString(), "s",
                MediaFormat.JPG, "cover.jpg", ResolvedAssetEntry.SelectionReason.AUTO_SINGLE_CANDIDATE, false);
        var manifest = ResolvedAssetManifest.builder(RUN, TASK, "t")
                .primaryArtifactSlot("cover").addEntry(entry).build();
        var p1 = PublicationPlanner.plan(manifest, PublicationPolicy.defaultPolicy(), (template,vars)->vars.get("logicalBase").toString());
        var p2 = PublicationPlanner.plan(manifest, PublicationPolicy.defaultPolicy(), (template,vars)->vars.get("logicalBase").toString());
        assertEquals(p1, p2);
    }

    @Test
    @DisplayName("来源注册表: 冲突拒绝 / 幂等注册 / 缺失查询失败")
    void artifactSourceRegistryInvariants() {
        var registry = new ArtifactSourceRegistry();
        var fileA = new java.io.File("/tmp/a.epub");
        var fileB = new java.io.File("/tmp/b.epub");

        registry.registerSandbox("cand-1", fileA);
        // 相同来源幂等
        registry.registerSandbox("cand-1", fileA);
        assertEquals(1, registry.size());
        // 同 candidateId 不同来源 → 受控失败
        assertThrows(ArtifactSourceRegistry.ArtifactSourceConflictException.class,
                () -> registry.registerSandbox("cand-1", fileB));
        // 未注册 candidateId → 受控失败（候选消失）
        assertThrows(ArtifactSourceRegistry.ArtifactSourceMissingException.class,
                () -> registry.resolve("ghost-candidate"));
        // 注册后可解析
        assertEquals(fileA, ((ArtifactSourceRegistry.SandboxSource) registry.resolve("cand-1")).sandboxFile());
    }

    @Test
    @DisplayName("远程来源: 仅 HTTP(S)，完整引用可执行但展示和冲突消息不泄漏 query")
    void remoteArtifactSourceIsRuntimeOnlyAndSafe() {
        var registry = new ArtifactSourceRegistry();
        var remote = MediaSourceReference.parse("https://images.example.test/private/cover.png?token=never-log-me");
        registry.registerRemote("cover-1", remote);
        assertInstanceOf(ArtifactSourceRegistry.RemoteSource.class, registry.resolve("cover-1"));
        assertFalse(registry.resolve("cover-1").toString().contains("never-log-me"));
        assertEquals("https://images.example.test/…", remote.toDisplayString());
        assertThrows(IllegalArgumentException.class, () -> registry.registerRemote("bad",
                MediaSourceReference.parse("vfs://local/00000000-0000-0000-0000-000000000001/path")));
    }

    @Test
    @DisplayName("显式发布路径: 严格相对路径且安全来源描述不泄漏 URL/沙盒路径")
    void explicitPublishPathAndSafeSourceDescription() {
        var cmd = VfsSaveCommand.fromUri("https://img.example.test/a/cover?signature=private",
                MediaCategory.IMAGE, AssetRole.COVER, TargetEntityType.ASSET_ATTACHMENT, "cover.png")
                .withTargetRelativePath("books/cover.png");
        assertEquals("books/cover.png", cmd.targetRelativePath());
        assertEquals("https://img.example.test/…", cmd.safeSourceDescription());
        assertThrows(IllegalArgumentException.class, () -> cmd.withTargetRelativePath("../outside.png"));
        assertThrows(IllegalArgumentException.class, () -> cmd.withTargetRelativePath("dir//file.png"));
        assertThrows(IllegalArgumentException.class, () -> cmd.withTargetRelativePath("dir/%2e%2e/file.png"));
    }

    @Test
    @DisplayName("未定义槽位: 候选引用未定义槽位 → 组装受控失败（绝不静默忽略）")
    void undefinedSlotCandidateFails() {
        var defined = AssetSlots.defaultSlots();
        // 生产候选槽位名与默认槽位严格一致（PLUGIN-01C.2）
        assertTrue(defined.containsKey(AssetSlots.ORIGINAL_SOURCE));
        assertTrue(defined.containsKey(AssetSlots.CONVERTED_BOOK));
        assertTrue(defined.containsKey(AssetSlots.COVER));
        assertTrue(defined.containsKey(AssetSlots.ILLUSTRATION));

        // 旧槽位名（如 "primary-source"）不在默认槽位中 → 候选必须失败而非消失
        var ghost = MediaArtifactCandidate.valid("ghost-1", MediaCategory.IMAGE, MediaFormat.JPG,
                AssetRoleRef.standard(AssetRole.COVER), "primary-source", "s", REF, 1.0);
        var ex = assertThrows(AssetDecisionEngine.AssetDecisionInputException.class,
                () -> AssetAssembler.assemble(input(defined, List.of(ghost), Map.of())));
        assertTrue(ex.getMessage().contains("未定义槽位"));
    }
}
