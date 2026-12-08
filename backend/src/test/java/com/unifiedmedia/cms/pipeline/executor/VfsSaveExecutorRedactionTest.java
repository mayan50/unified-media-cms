package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.AssetRole;
import com.unifiedmedia.cms.pipeline.core.MediaCategory;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.TargetEntityType;
import com.unifiedmedia.cms.pipeline.core.VfsSaveCommand;
import com.unifiedmedia.cms.pipeline.core.VfsTransferStrategy;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.StorageRoutingService;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class VfsSaveExecutorRedactionTest {
    @Test
    void capacityProbeFailureReportsTheActualStepBeforeWritingCover() {
        UUID nodeId = UUID.randomUUID();
        var nodes = mock(StorageNodeRepository.class);
        when(nodes.findById(nodeId)).thenReturn(Optional.of(StorageNode.builder()
                .id(nodeId).name("115 云盘").providerType("CLOUD115").build()));
        var registry = mock(StorageAdapterRegistry.class);
        var adapter = mock(StorageAdapter.class);
        when(registry.getAdapter("CLOUD115")).thenReturn(adapter);
        when(adapter.getStorageMetrics(any(), anyString())).thenThrow(
                new StorageProviderException(StorageProviderException.Code.UNAVAILABLE, "https://private/?token=secret"));
        var routing = new StorageRoutingService(null, null, nodes, null, null, registry, null, null);
        var publication = mock(VerifiedFilePublication.class);
        var executor = new VfsSaveExecutor(List.of(), routing, mock(SourceMovePublication.class), publication);
        var logs = new java.util.ArrayList<String>();
        var batch = new PublicationBatch(UUID.randomUUID(),
                new PublicationOwner(UUID.randomUUID(), UUID.randomUUID(), null, null, java.util.Set.of()),
                new AssetDraft(), null, nodeId.toString(), "/test", (level, message) -> logs.add(message), () -> {});
        var cover = VfsSaveCommand.fromUri("sandbox://cover.png", MediaCategory.IMAGE, AssetRole.COVER,
                TargetEntityType.ASSET_ATTACHMENT, "cover.png").withTargetRelativePath("book/cover.png");

        assertThat(executor.execute(List.of(cover), batch, target -> mock(PublicationRecordWriter.class)).failures())
                .singleElement().satisfies(failure -> {
                    assertThat(failure.stage()).isEqualTo("CHECK_CAPACITY");
                    assertThat(failure.errorMessage()).contains("查询目标存储容量失败", "本次未写入该文件")
                            .doesNotContain("token=", "cover.png");
                });
        assertThat(logs).anySatisfy(log -> assertThat(log).contains("查询目标存储容量失败"));
        assertThat(logs).allSatisfy(log -> assertThat(log).doesNotContain("token="));
        verifyNoInteractions(publication);
    }

    @Test void directPublicationCancellationStopsRemainingCommandsWithoutLeakingCause() {
        var publication=mock(VerifiedFilePublication.class);
        org.mockito.Mockito.doThrow(new java.util.concurrent.CancellationException("https://private/?token=secret"))
                .when(publication).publishFile(any(),any(),anyString(),any(),any());
        var routing=mock(StorageRoutingService.class);
        when(routing.resolveWithOverflow(anyString(),anyString(),any(),anyLong()))
                .thenReturn(new StorageRoutingService.RoutingResult(StorageNode.builder().providerType("LOCAL").build(),"cover.png"));
        var executor=new VfsSaveExecutor(List.of(),routing,mock(SourceMovePublication.class),publication);
        var batch=new PublicationBatch(UUID.randomUUID(),new PublicationOwner(UUID.randomUUID(),UUID.randomUUID(),null,null,java.util.Set.of()),
                new AssetDraft(),null,null,null,(level,message)->{throw new AssertionError("Cancellation must not become a failure log");},()->{});
        var command=VfsSaveCommand.fromUri("https://example.test/cover.png",MediaCategory.IMAGE,AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,"cover.png");
        org.assertj.core.api.Assertions.assertThatThrownBy(()->executor.execute(List.of(command,command),batch,target->mock(PublicationRecordWriter.class)))
                .isInstanceOf(java.util.concurrent.CancellationException.class).hasMessage("文件保存已取消").hasNoCause();
        org.mockito.Mockito.verify(publication,org.mockito.Mockito.times(1)).publishFile(any(),any(),anyString(),any(),any());
    }

    @Test void verifiedPublicationFailureStillCannotLeakSourceOrCause() {
        String source="https://images.example.test/cover.png?token=do-not-store";
        VerifiedFilePublication publication=mock(VerifiedFilePublication.class);
        org.mockito.Mockito.doThrow(new IllegalStateException(source+" /tmp/private-cover"))
                .when(publication).publishFile(any(),any(),anyString(),any(),any());
        StorageRoutingService routing=mock(StorageRoutingService.class);
        when(routing.resolveWithOverflow(anyString(),anyString(),any(),anyLong()))
                .thenReturn(new StorageRoutingService.RoutingResult(StorageNode.builder().providerType("LOCAL").build(),"legacy/path.png"));
        var executor=new VfsSaveExecutor(List.of(),routing,mock(SourceMovePublication.class),publication);
        var logs=new java.util.ArrayList<String>();
        var command=VfsSaveCommand.fromUri(source,MediaCategory.IMAGE,AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,"cover.png");
        assertThat(executor.execute(List.of(command),batch(logs),target->mock(PublicationRecordWriter.class)).failures()).singleElement().satisfies(failure->
                assertThat(failure.toString()).doesNotContain("token=","private-cover"));
        assertThat(logs).allSatisfy(log->assertThat(log).doesNotContain("token=","private-cover"));
        org.mockito.Mockito.verify(publication).publishFile(any(),any(),anyString(),any(),any());
    }

    @Test
    void failurePayloadAndTaskLogNeverExposeRemoteQueryOrSandboxPath() {
        String source = "https://images.example.test/cover.png?token=do-not-store";
        String poisonedCause = source + " /tmp/unified-media-cms/sandbox/private-cover.png";
        VfsTransferStrategy failingStrategy = mock(VfsTransferStrategy.class);
        when(failingStrategy.supports(source)).thenReturn(true);
        when(failingStrategy.transfer(any(), any(), anyString()))
                .thenThrow(new IllegalStateException(poisonedCause));
        StorageRoutingService routing = mock(StorageRoutingService.class);
        when(routing.resolveWithOverflow(anyString(), anyString(), any(), anyLong()))
                .thenReturn(new StorageRoutingService.RoutingResult(
                        StorageNode.builder().name("target").providerType("LOCAL").build(), "legacy/path.png"));
        VfsSaveExecutor executor = new VfsSaveExecutor(List.of(failingStrategy), routing,
                mock(SourceMovePublication.class), mock(VerifiedFilePublication.class));
        var logs=new java.util.ArrayList<String>();
        var command=VfsSaveCommand.fromUri(source, MediaCategory.IMAGE, AssetRole.COVER,
                TargetEntityType.NO_DB_REQUIRED, "cover.png");

        VfsSaveExecutor.ExecuteResult result = executor.execute(List.of(command),batch(logs),target->mock(PublicationRecordWriter.class));

        assertThat(result.failures()).hasSize(1);
        String failure = result.failures().get(0).toString();
        assertThat(failure).contains("https://images.example.test/…")
                .doesNotContain("token=do-not-store")
                .doesNotContain("/tmp/unified-media-cms");
        assertThat(logs).allSatisfy(log -> assertThat(log)
                .doesNotContain("token=do-not-store")
                .doesNotContain("/tmp/unified-media-cms"));
    }
    @Test void publicationStageFailuresCarryStageAndSafeReasonToTheTaskPage() {
        var publication=mock(VerifiedFilePublication.class);
        org.mockito.Mockito.doThrow(PublicationStageException.of(PublicationStageException.Stage.READBACK_VERIFY,
                        com.unifiedmedia.cms.storage.spi.StorageProviderException.confirmedTimeout("回读数据传输超时（网络中断或延迟），可稍后重试")))
                .when(publication).publishFile(any(),any(),anyString(),any(),any());
        var routing=mock(StorageRoutingService.class);
        when(routing.resolveWithOverflow(anyString(),anyString(),any(),anyLong()))
                .thenReturn(new StorageRoutingService.RoutingResult(StorageNode.builder().name("目标").providerType("LOCAL").build(),"legacy/path"));
        var executor=new VfsSaveExecutor(List.of(),routing,mock(SourceMovePublication.class),publication);
        var logs=new java.util.ArrayList<String>();
        var command=VfsSaveCommand.fromUri("https://example.test/cover.png",MediaCategory.IMAGE,AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,"cover.png");
        // 阶段化失败出现在失败载荷与 Task 日志：真实阶段＋脱敏原因＋下一步，无来源/报文泄露。
        assertThat(executor.execute(List.of(command),batch(logs),target->mock(PublicationRecordWriter.class)).failures())
                .singleElement().satisfies(failure->{
                    assertThat(failure.errorMessage()).contains("回读校验失败").contains("数据传输超时").contains("重试会先核验原目标")
                            .doesNotContain("cover.png").doesNotContain("example.test").doesNotContain("https://");
                    // 载荷里的来源展示走既有脱敏合同（safeSourceDescription），阶段原因与其隔离。
                    assertThat(failure.toString()).contains("回读校验失败");
                });
        assertThat(logs).anySatisfy(log->assertThat(log).contains("回读校验失败"));
        assertThat(logs).allSatisfy(log->assertThat(log).doesNotContain("https://","/tmp"));
    }

    private PublicationBatch batch(List<String> logs) {
        return new PublicationBatch(UUID.randomUUID(),new PublicationOwner(UUID.randomUUID(),null,null,null,java.util.Set.of()),
                new AssetDraft(),null,null,null,(level,message)->logs.add(message),()->{});
    }
}
