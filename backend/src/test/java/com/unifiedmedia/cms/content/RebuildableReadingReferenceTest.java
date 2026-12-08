package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.payload.*;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** No real storage mutation: verifies the owning content boundary and queued locator identities. */
class RebuildableReadingReferenceTest {
    final UUID assetId=UUID.randomUUID(),versionId=UUID.randomUUID(),nodeId=UUID.randomUUID();
    final String rawHash="a".repeat(64),derivedHash="b".repeat(64);
    final String originalAddress="/library/作品/原书.txt",derivedAddress="/library/.umc/reading/body.bin";
    final AtomicInteger queueRows=new AtomicInteger(1);
    /** 受管发布记录（MANAGED_ARTIFACT RETAINED 行）的匹配数：0=历史/灾备手工登记，1=真实 COPY 发布。 */
    final AtomicInteger artifactQueueRows=new AtomicInteger(0);
    BookContentService service;
    AssetRepository assets; AssetContentVersionRepository versions; AssetFileRepository files;
    StorageNodeRepository nodes; JdbcTemplate jdbc; BookContentStorage storage; SourceDocumentRecovery recovery;
    BookVersionAttachmentService images; BookVersionMetadataService metadata;
    CollectionFileRepository collectionFiles;
    AssetContentVersion version;AssetFile body,original;StorageNode node;
    @BeforeEach void setup() {
        assets=mock(AssetRepository.class);versions=mock(AssetContentVersionRepository.class);files=mock(AssetFileRepository.class);nodes=mock(StorageNodeRepository.class);
        jdbc=mock(JdbcTemplate.class,inv->{String method=inv.getMethod().getName();
            if(method.equals("update")) {
                String sql=inv.getArgument(0,String.class);
                return sql.contains("MANAGED_ARTIFACT")?artifactQueueRows.get():queueRows.get();
            }
            if(method.equals("query")||method.equals("queryForList"))return List.of();return RETURNS_DEFAULTS.answer(inv);});
        storage=mock(BookContentStorage.class);recovery=mock(SourceDocumentRecovery.class);images=mock(BookVersionAttachmentService.class);metadata=mock(BookVersionMetadataService.class);
        collectionFiles=mock(CollectionFileRepository.class);when(collectionFiles.findByAssetFileId(any())).thenReturn(Optional.empty());
        service=mock(BookContentService.class,CALLS_REAL_METHODS);
        var dependencies=Map.<String,Object>of("assets",assets,"versions",versions,"files",files,"nodes",nodes,"jdbc",jdbc,"storage",storage,"sourceRecovery",recovery,"versionImages",images,"versionMetadata",metadata,"collectionFiles",collectionFiles);
        dependencies.forEach((name,value)->ReflectionTestUtils.setField(service,name,value));
        ReflectionTestUtils.setField(service,"tasks",mock(PipelineTaskRepository.class));
        var transactions=mock(PlatformTransactionManager.class);when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));ReflectionTestUtils.setField(service,"transactions",transactions);
        node=StorageNode.builder().id(nodeId).providerType("LOCAL").build();
        var owner=Asset.builder().id(assetId).build();when(assets.lockContentOwner(assetId)).thenReturn(Optional.of(owner));
        version=AssetContentVersion.builder().id(versionId).assetId(assetId).documentFileId(UUID.randomUUID()).sourceFormat("TXT")
                .registrationIdentity(Map.of("rawHash",rawHash)).chapterCatalog(ChapterCatalog.of("c".repeat(64),List.of(),false)).build();
        body=AssetFile.builder().id(version.getDocumentFileId()).assetId(assetId).contentVersionId(versionId).publicationPurpose("BOOK_DOCUMENT")
                .storageNodeId(nodeId).remotePath(derivedAddress).resourceRoot("/library/.umc/reading").contentHash(derivedHash).contentEncoding("GZIP").build();
        original=AssetFile.builder().id(UUID.randomUUID()).assetId(assetId).storageNodeId(nodeId).remotePath(originalAddress).resourceRoot("/library")
                .fileName("原书.txt").contentHash(rawHash).fileSize(123L).mimeType("text/plain").mediaDetails(Map.of("assetRole","ORIGINAL_SOURCE")).build();
        when(versions.findById(versionId)).thenReturn(Optional.of(version));when(files.findById(body.getId())).thenReturn(Optional.of(body));when(nodes.findById(nodeId)).thenReturn(Optional.of(node));
        when(files.findAllByRemotePathAndStorageNodeId(originalAddress,nodeId)).thenReturn(List.of(original));when(metadata.effectiveFields(version)).thenReturn(Map.of());
    }
    private List<Object[]> trashUpdates() {
        return mockingDetails(jdbc).getInvocations().stream().filter(i->i.getMethod().getName().equals("update")&&i.getArgument(0,String.class).startsWith("UPDATE trash_files"))
                .map(i->i.getArguments()).toList();
    }
    /** 桩出本版本实际拥有的 ORIGINAL_SOURCE 发布登记坐标（所有权来自发布行，非同址/同哈希）。 */
    private void stubOwnedArchiveRegistration() {
        when(jdbc.queryForList(contains("publication_owner_version_id"),eq(versionId)))
                .thenReturn(List.of(Map.of("storage_node_id",nodeId,"file_path",originalAddress)));
    }
    @Test void convertsOnlyRegisteredDerivedPathAndNeverQueuesOriginal() {
        service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);
        assertThat(body.getRemotePath()).isEqualTo(originalAddress);assertThat(body.getContentHash()).isEqualTo(rawHash);
        assertThat(body.getMediaDetails()).containsEntry("rebuildableReading",true);
        assertThat(trashUpdates()).hasSize(1);assertThat(Arrays.asList(trashUpdates().get(0))).contains(derivedAddress,derivedHash).doesNotContain(originalAddress);
        assertThat(original.getRemotePath()).isEqualTo(originalAddress);verify(files,never()).delete(original);verifyNoInteractions(storage);
    }
    /** 扫描PDF定案（2026-11-23）：.pdfbook 仍是本版本受管正文，归档原书只登记修复来源，不回收、不切换重建表示。 */
    @Test void scannedPdfPackageStaysManagedBodyWhenOriginalArchived() {
        version.setSourceFormat("PDF");
        body.setContentEncoding("PDF_PACKAGE_V1");body.setRemotePath("/library/.umc/reading/文档.pdfbook");
        service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);
        assertThat(body.getRemotePath()).isEqualTo("/library/.umc/reading/文档.pdfbook");
        assertThat(body.getContentHash()).isEqualTo(derivedHash);
        assertThat(body.getMediaDetails()).doesNotContainKey("rebuildableReading");
        assertThat(trashUpdates()).noneMatch(args->String.valueOf(args[0]).contains("PENDING"));
        verify(files,never()).delete(original);verify(files,never()).saveAndFlush(body);
        // 归档原书仍登记为修复来源（asset_source_bindings 一条），供正文包丢失后的重建修复使用。
        assertThat(mockingDetails(jdbc).getInvocations().stream().filter(i->i.getMethod().getName().equals("update"))
                .map(i->(String)i.getArgument(0)).toList())
                .anyMatch(sql->sql.contains("INSERT INTO asset_source_bindings")&&sql.contains("raw_content_hash"));
    }
    @Test void normalIndependentFormalContentIsNotConverted() {
        body.setResourceRoot("/library/formal");service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);
        assertThat(body.getRemotePath()).isEqualTo(derivedAddress);assertThat(body.getMediaDetails()).doesNotContainKey("rebuildableReading");assertThat(trashUpdates()).isEmpty();
        verify(files,never()).findAllByRemotePathAndStorageNodeId(any(),any());
    }
    @Test void missingVerifiedOriginalRejectsBeforeQueueOrMutation() {
        when(files.findAllByRemotePathAndStorageNodeId(originalAddress,nodeId)).thenReturn(List.of());
        assertThatThrownBy(()->service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress)).isInstanceOf(IllegalStateException.class).hasMessageContaining("原书");
        assertThat(body.getRemotePath()).isEqualTo(derivedAddress);assertThat(trashUpdates()).isEmpty();
    }
    @Test void unownedCleanupJournalCannotAuthorizeConversion() {
        queueRows.set(0);assertThatThrownBy(()->service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress)).isInstanceOf(IllegalStateException.class).hasMessageContaining("归属");
        assertThat(body.getRemotePath()).isEqualTo(derivedAddress);verify(files,never()).saveAndFlush(any());
    }
    @Test void repeatedConversionDoesNotQueueNowReferencedOriginal() {
        service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);
        assertThat(trashUpdates()).hasSize(1);assertThat(Arrays.asList(trashUpdates().get(0))).doesNotContain(originalAddress);
    }
    @Test void repeatedLoadsReadVerifiedSourceWithoutRepublishingBody() {
        service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);clearInvocations(storage,jdbc);
        var document=BookDocument.of(MediaFormat.TXT,"原书.txt",StandardCharsets.UTF_8,"第一段正文");
        when(recovery.read(node,originalAddress,rawHash,version)).thenReturn(Optional.of(document));
        assertThat(service.loadRecovering(assetId,versionId).document()).isSameAs(document);
        assertThat(service.loadRecovering(assetId,versionId).document()).isSameAs(document);
        verifyNoInteractions(storage);assertThat(trashUpdates()).isEmpty();verify(recovery,times(2)).read(node,originalAddress,rawHash,version);
    }
    /** 无受管发布记录的引用（历史/灾备手工登记）：匹配数为 0，不补标记、不删 ORIGINAL_SOURCE 行。 */
    @Test void deletingUnmanagedReferenceNeverQueuesSourceBytes() {
        service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);clearInvocations(jdbc);
        ReflectionTestUtils.invokeMethod(service,"releaseVersion",version);
        // 条件更新零匹配即跳过（mock 仍记录 SQL 文本，但没有任何行变更）：孤儿行保留、
        // 物理字节留给原保守口径，且永远不写物理回收队列。
        verify(files).delete(body);verify(files,never()).delete(original);verify(images).release(version);
        assertThat(trashUpdates()).noneMatch(args->String.valueOf(args[0]).contains("PENDING"));
    }

    /**
     * 真实 COPY 发布的受管归档：显式删版本只把本版本发布登记置 RELEASED（挡旧清单复活），
     * 绝不写 PENDING——物理回收与解除登记分开，原格式字节默认保留；无引用时才移除孤儿登记行。
     */
    @Test void releasingManagedCopyArchiveMarksRegistrationReleasedButNeverQueuesPhysicalDeletion() {
        artifactQueueRows.set(1);stubOwnedArchiveRegistration();
        service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);clearInvocations(jdbc);
        ReflectionTestUtils.invokeMethod(service,"releaseVersion",version);
        assertThat(trashUpdates()).anyMatch(args->String.valueOf(args[0]).contains("status='RELEASED'")
                && Arrays.asList(args).contains(originalAddress)
                && Arrays.asList(args).contains(versionId)
                && Arrays.stream(args).anyMatch(a->String.valueOf(a).contains("ORIGINAL_SOURCE")));
        // ORIGINAL_SOURCE 归档永远不进物理回收队列；BOOK_CONTENT 派生件的 PENDING 走另一条分支。
        assertThat(trashUpdates()).noneMatch(args->String.valueOf(args[0]).contains("MANAGED_ARTIFACT")
                && String.valueOf(args[0]).contains("PENDING"));
        verify(files).delete(body);verify(files).delete(original);verify(images).release(version);
    }

    /** 仍有在册收藏链接时只记 RELEASED 权威，不删 ORIGINAL_SOURCE 行，登记留给在册引用。 */
    @Test void managedArchiveStillLinkedKeepsItsRowWhileReleaseAuthorityIsRecorded() {
        artifactQueueRows.set(1);stubOwnedArchiveRegistration();
        when(collectionFiles.findByAssetFileId(original.getId())).thenReturn(Optional.of(mock(CollectionFile.class)));
        service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);clearInvocations(jdbc);
        ReflectionTestUtils.invokeMethod(service,"releaseVersion",version);
        assertThat(trashUpdates()).anyMatch(args->String.valueOf(args[0]).contains("status='RELEASED'")
                && Arrays.asList(args).contains(originalAddress));
        verify(files).delete(body);verify(files,never()).delete(original);
    }

    /** 同址存在其它在途发布者（共享归档）：只释放本版本登记，ORIGINAL_SOURCE 行必须留给在册所有者。 */
    @Test void sharedArchiveRegistrationSurvivesAnotherVersionRelease() {
        artifactQueueRows.set(1);stubOwnedArchiveRegistration();
        when(jdbc.queryForObject(contains("IS DISTINCT FROM"),eq(Long.class),any(),any(),any())).thenReturn(1L);
        service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);clearInvocations(jdbc);
        ReflectionTestUtils.invokeMethod(service,"releaseVersion",version);
        assertThat(trashUpdates()).anyMatch(args->String.valueOf(args[0]).contains("status='RELEASED'")
                && Arrays.asList(args).contains(versionId));
        verify(files).delete(body);verify(files,never()).delete(original);
    }

    /** MOVE 归档（用户唯一原件）同样只记 RELEASED 挡复活，绝不写 PENDING、不驱动物理回收。 */
    @Test void releasingMoveArchiveRecordsReleaseWithoutQueuingPhysicalDeletion() {
        artifactQueueRows.set(1);stubOwnedArchiveRegistration();
        original.setMediaDetails(Map.of("assetRole","ORIGINAL_SOURCE","requestedSourceFileAction","MOVE"));
        service.useArchivedOriginal(assetId,versionId,nodeId,originalAddress);clearInvocations(jdbc);
        ReflectionTestUtils.invokeMethod(service,"releaseVersion",version);
        assertThat(trashUpdates()).anyMatch(args->String.valueOf(args[0]).contains("status='RELEASED'")
                && Arrays.asList(args).contains(originalAddress));
        assertThat(trashUpdates()).noneMatch(args->String.valueOf(args[0]).contains("PENDING"));
        verify(files).delete(body);verify(images).release(version);
    }
}
