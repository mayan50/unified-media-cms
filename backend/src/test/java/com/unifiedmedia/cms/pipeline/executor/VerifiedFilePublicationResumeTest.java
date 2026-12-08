package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.TrashFile;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.service.VfsUriResolverImpl;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 2026-11-23 修复轮：单独复现「文件落下、回读失败、原件尚未登记」。
 * ORIGINAL_SOURCE 跨节点 COPY 上传成功、回读校验超时后，回收证据行是 PENDING；
 * 既有重试入口却先撞上归属保护（ExistingTargetProtectedException），无法按发布
 * 记录补登记。修复后重试必须先核验原目标（内容与本次输入一致），凭回收证据补登记：
 * 不重复上传、不重复登记，也绝不把他人同名文件认领进来。
 */
class VerifiedFilePublicationResumeTest {
    static final byte[] TEXT="第一章 上传已落地。\n第二章 回读校验失败场景。".getBytes(StandardCharsets.UTF_8);
    static final String HASH=DigestUtil.computeBytesHash(TEXT);
    static final String DESTINATION="/作品/余生为期/原始.epub";
    @TempDir Path work;

    /** 目标端受控提供方：计数上传/回读/凭据核对，可注入一次回读传输超时。 */
    static final class TargetAdapter implements StorageAdapter {
        final Map<String,byte[]> store=new HashMap<>();
        final Map<String,byte[]> stagedByToken=new HashMap<>();
        final AtomicInteger uploads=new AtomicInteger(), downloads=new AtomicInteger(), verifies=new AtomicInteger();
        final AtomicLong readbackBytes=new AtomicLong();
        volatile StorageProviderException failNextDownload;
        /** false＝无法出具实时凭据（执行器保留全量回读）；true＝verifyContent 实时核对。 */
        volatile boolean receiptCapable;
        Boolean overrideLiveEvidence;
        boolean canonicalizesNewFile;
        boolean failAfterWriting;
        static final String OBJECT_ID = "/12345";
        public String canonicalPath(StorageConnection node, String path) {
            return canonicalizesNewFile && store.containsKey(OBJECT_ID) ? OBJECT_ID : path;
        }
        public String supports(){return "FAKE";}
        public ListingSample listFiles(StorageConnection node,String path,long maxEntries){return ListingSample.complete(List.of());}
        public Path downloadToSandbox(StorageConnection node,VfsFile file,String taskId){
            if(failNextDownload!=null){var failure=failNextDownload;failNextDownload=null;throw failure;}
            downloads.incrementAndGet();
            var bytes=store.get(file.getRemotePath());
            readbackBytes.addAndGet(bytes==null?0:bytes.length);
            try{Path copy=Files.createTempFile("resume-readback-",".tmp");Files.write(copy,bytes);return copy;}
            catch(Exception e){throw new IllegalStateException(e);}
        }
        @Override public java.util.Optional<Boolean> verifyContent(StorageConnection node,String address,java.nio.file.Path sameInput){
            if(!receiptCapable)return java.util.Optional.empty();
            verifies.incrementAndGet();
            if(overrideLiveEvidence!=null)return Optional.of(overrideLiveEvidence);
            try{return java.util.Optional.of(java.util.Arrays.equals(store.get(address),Files.readAllBytes(sameInput)));}
            catch(Exception e){throw new IllegalStateException(e);}
        }
        @Override public String publishWithAttemptToken(
                StorageConnection node, Path file, String target, String attemptToken,
                java.util.function.Consumer<String> identified) {
            uploads.incrementAndGet();
            try {
                byte[] bytes = Files.readAllBytes(file);
                if (failAfterWriting) {
                    stagedByToken.put(attemptToken, bytes);
                    throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
                }
                String saved = canonicalizesNewFile ? OBJECT_ID : target;
                store.put(saved, bytes);
                identified.accept(saved);
                return saved;
            } catch (StorageProviderException known) { throw known; }
            catch (Exception e) { throw new IllegalStateException(e); }
        }
        @Override public java.util.Optional<String> reconcileInterruptedUpload(
                StorageConnection node, String plannedDestination, Path sameInput,
                String attemptToken, String confirmedLocator,
                java.util.function.Consumer<String> identified) {
            byte[] landed = stagedByToken.get(attemptToken);
            if (landed == null) return Optional.empty();
            try {
                if (!Arrays.equals(landed, Files.readAllBytes(sameInput))) return Optional.empty();
            } catch (Exception e) { throw new IllegalStateException(e); }
            String saved = confirmedLocator != null ? confirmedLocator : (canonicalizesNewFile ? OBJECT_ID : plannedDestination);
            if (identified != null) identified.accept(saved);
            store.put(saved, landed);
            stagedByToken.remove(attemptToken);
            return Optional.of(saved);
        }
        public void uploadFromSandbox(StorageConnection node,Path file,String target){
            uploads.incrementAndGet();
            try{store.put(target,Files.readAllBytes(file));}catch(Exception e){throw new IllegalStateException(e);}
        }
        public String publishFromSandbox(StorageConnection node,Path file,String target) {
            String saved = canonicalizesNewFile ? OBJECT_ID : target;
            uploadFromSandbox(node,file,saved);
            if(failAfterWriting)throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
            return saved;
        }
        public boolean exists(StorageConnection node,String path){return store.containsKey(path);}
    }

    /** 源端只读提供方：downloadToSandbox 提供同一份输入字节。 */
    static final class SourceAdapter implements StorageAdapter {
        public String supports(){return "SRC";}
        public ListingSample listFiles(StorageConnection node,String path,long maxEntries){return ListingSample.complete(List.of());}
        public Path downloadToSandbox(StorageConnection node,VfsFile file,String taskId){
            try{Path copy=Files.createTempFile("resume-source-",".tmp");Files.write(copy,TEXT);return copy;}
            catch(Exception e){throw new IllegalStateException(e);}
        }
        public void uploadFromSandbox(StorageConnection node,Path file,String target){throw new UnsupportedOperationException();}
    }

    private final class Rig {
        final TargetAdapter target=new TargetAdapter();
        final StorageNode sourceNode=StorageNode.builder().id(UUID.randomUUID()).providerType("SRC").build();
        final StorageNode targetNode=StorageNode.builder().id(UUID.randomUUID()).providerType("FAKE").build();
        final VfsUriResolverImpl resolver=mock(VfsUriResolverImpl.class);
        final StorageNodeRepository nodes=mock(StorageNodeRepository.class);
        final TrashFileRepository trash=mock(TrashFileRepository.class);
        final AssetRepository assets=mock(AssetRepository.class);
        final AssetFileRepository files=mock(AssetFileRepository.class);
        final AssetAttachmentRepository attachments=mock(AssetAttachmentRepository.class);
        final org.springframework.jdbc.core.JdbcTemplate jdbc=new org.springframework.jdbc.core.JdbcTemplate(){
            @Override public <T> T queryForObject(String sql,Class<T> type,Object[] args){
                if(type!=Long.class)throw new AssertionError("测试只建模 count 查询: "+sql);
                return type.cast(answerCount(sql,args));
            }
            @Override public List<Map<String,Object>> queryForList(String sql,Object... args){
                if(sql.contains("FROM trash_files")){
                    if(evidence==null||!Set.of("STAGED","PENDING").contains(evidenceStatus))return List.of();
                    boolean own=Objects.equals(evidence.getPublicationOwnerAssetId(),args[0])
                            &&Objects.equals(evidence.getPublicationOwnerVersionId(),args[1])
                            &&Objects.equals(evidence.getPublicationRole(),args[2])
                            &&Objects.equals(evidence.getStorageNode()!=null?evidence.getStorageNode().getId():null,args[3])
                            &&Objects.equals(evidence.getExpectedContentHash(),args[4]);
                    if(!own)return List.of();
                    return List.of(Map.of(
                            "id",evidence.getId(),
                            "file_path",evidence.getFilePath(),
                            "publication_locator_confirmed",locatorConfirmed,
                            "created_at",evidenceCreatedAt));
                }
                return List.of();
            }
            @Override public int update(String sql,Object[] args){return answerUpdate(sql,args);}
        };
        final List<VfsFile> registered=new ArrayList<>();
        /** 模拟 trash_files 里的发布证据行。 */
        TrashFile evidence;String evidenceStatus="STAGED";int retiredRows;
        java.time.Instant evidenceCreatedAt=java.time.Instant.now();
        boolean locatorConfirmed;
        boolean sameResource;
        long existingOtherRefs;

        Rig(){
            when(resolver.resolve(anyString())).thenReturn(VfsFile.builder()
                    .storageNodeId(sourceNode.getId()).providerType("SRC").remotePath("/来源/原始.epub").fileName("原始.epub").build());
            when(nodes.findById(any(UUID.class))).thenReturn(Optional.of(sourceNode));
            when(trash.saveAndFlush(any())).thenAnswer(inv->{
                TrashFile row=inv.getArgument(0);
                if(row.getId()==null)row.setId(UUID.randomUUID());
                evidence=row;evidenceStatus="STAGED";locatorConfirmed=false;
                return row;
            });
            when(assets.lockContentOwner(any(UUID.class))).thenReturn(Optional.of(mock(com.unifiedmedia.cms.entity.Asset.class)));
        }

        private Long answerCount(String sql,Object[] args){
            if(sql.contains("publication_state='VALID'"))return 0L;                                   // owned：尚未登记
            if(sql.contains("FROM trash_files")&&sql.contains("publication_locator_confirmed")){      // 中断发布证据
                if(evidence==null)return 0L;
                boolean own=Objects.equals(evidence.getPublicationOwnerAssetId(),args[0])
                        &&Objects.equals(evidence.getPublicationOwnerVersionId(),args[1])
                        &&Objects.equals(evidence.getPublicationRole(),args[2])
                        &&Objects.equals(evidence.getStorageNode()!=null?evidence.getStorageNode().getId():null,args[3])
                        &&Objects.equals(evidence.getFilePath(),args[4])
                        &&Objects.equals(evidence.getExpectedContentHash(),args[5]);
                return own && locatorConfirmed && Set.of("STAGED","PENDING").contains(evidenceStatus) ? 1L : 0L;
            }
            if(sql.contains("FROM asset_attachments WHERE storage_node_id=?"))return existingOtherRefs;
            if(sql.contains("FROM collection_files cf"))return 0L;
            if(sql.contains("(SELECT count(*) FROM asset_files"))return existingOtherRefs;          // 目标引用数
            throw new AssertionError("测试未建模的查询: "+sql);
        }

        private int answerUpdate(String sql,Object[] args){
            if(sql.startsWith("UPDATE trash_files SET file_path=")){
                evidence.setFilePath((String)args[0]);
                if(sql.contains("publication_locator_confirmed=true"))locatorConfirmed=true;
                if(sql.contains("status='RETAINED'")){retiredRows++;evidenceStatus="RETAINED";}
                return 1;
            }
            if(sql.startsWith("UPDATE trash_files SET status='PENDING'")){evidenceStatus="PENDING";return 1;}
            if(sql.contains("status IN ('STAGED','PENDING')")&&sql.startsWith("UPDATE trash_files")){retiredRows++;evidenceStatus="RETAINED";return 1;}
            if(sql.startsWith("UPDATE trash_files SET status='RETAINED'")){retiredRows++;evidenceStatus="RETAINED";return 1;}
            return 0; // asset_files 状态维护与本场景无关
        }

        VerifiedFilePublication publication(){
            return publication(new StorageAdapterRegistry(List.of(new SourceAdapter(),target)) {
                @Override public boolean sameResource(StorageConnection source,String path,StorageConnection destination,String address) {
                    return sameResource;
                }
            });
        }

        VerifiedFilePublication publication(StorageAdapterRegistry registry){
            var transactions=mock(org.springframework.transaction.PlatformTransactionManager.class);
            var lock=new PublicationTargetLock(mock(javax.sql.DataSource.class)){
                @Override public void run(StorageNode node,String address,Runnable work){work.run();}
                @Override public void runCoverContent(UUID assetId,String hash,Runnable work){work.run();}
            };
            var temporary=new TemporaryFileService(){
                public Path createStagingFile(){try{return Files.createTempFile(work,"resume-stage-",".tmp");}catch(Exception e){throw new IllegalStateException(e);}}
                public Path createWorkspaceFile(UUID id,String name){return createStagingFile();}
                public CleanupResult releaseFile(Path path){try{Files.deleteIfExists(path);return new CleanupResult(1,0,0);}catch(Exception e){return new CleanupResult(0,1,0);}}
                public CleanupResult releaseWorkspace(UUID id){return new CleanupResult(0,0,0);}
            };
            return new VerifiedFilePublication(resolver,nodes,registry,temporary,mock(RemoteArtifactDownloader.class),
                    trash,assets,files,attachments,transactions,jdbc,lock,
                    mock(com.unifiedmedia.cms.content.BookVersionAttachmentService.class),
                    mock(com.unifiedmedia.cms.content.BookCoverReuse.class));
        }

        VfsSaveCommand command(){
            return VfsSaveCommand.fromUri("src://"+sourceNode.getId()+"/来源/原始.epub",
                    MediaCategory.BOOK,AssetRole.ORIGINAL_SOURCE,TargetEntityType.ASSET_FILE,
                    "原始.epub",SourceFileAction.COPY);
        }
        PublicationOwner owner(){return new PublicationOwner(UUID.randomUUID(),UUID.randomUUID(),null,null,Set.of());}
        PublicationRecordWriter writer(){
            return new PublicationRecordWriter(){
                public void savePublication(VfsSaveCommand command,VfsFile savedFile,PublicationOwner owner){registered.add(savedFile);}
            };
        }
    }

    @Test void interruptedOriginalSourcePublicationCanBeResumedWithoutReuploading(){
        var rig=new Rig();
        var owner=rig.owner();var command=rig.command();
        var publication=rig.publication();var writer=rig.writer();

        rig.target.canonicalizesNewFile = true;
        // 首次按名称发布，提供方返回 ID，回读失败时也必须记住该对象。
        rig.target.failNextDownload=StorageProviderException.confirmedTimeout("回读数据传输超时（网络中断或延迟），可稍后重试");
        assertThrows(RuntimeException.class,()->publication.publishFile(command,rig.targetNode,DESTINATION,owner,writer),
                "首次发布应在回读校验处失败");
        assertThat(rig.target.uploads.get()).as("上传已落地").isEqualTo(1);
        assertThat(rig.evidenceStatus).as("中断证据保留为 PENDING").isEqualTo("PENDING");
        assertThat(rig.registered).isEmpty();
        assertThat(rig.evidence.getFilePath()).isEqualTo(TargetAdapter.OBJECT_ID);

        // 重试：先核验原目标，按发布记录补登记——不重复上传、不重复登记、证据退休。
        publication.publishFile(command,rig.targetNode,DESTINATION,owner,writer);
        assertThat(rig.registered).as("补登记恰好一次").hasSize(1);
        assertThat(rig.registered.get(0).getContentHash()).isEqualTo(HASH);
        assertThat(rig.target.uploads.get()).as("补登记不重复上传").isEqualTo(1);
        assertThat(rig.evidenceStatus).as("补登记后证据退休为 RETAINED").isEqualTo("RETAINED");
    }

    @Test void sameNameAndBytesWithoutAnObjectReceiptDoNotAuthorizeAdoption(){
        var rig=new Rig();
        var owner=rig.owner();
        rig.target.failAfterWriting=true;
        assertThrows(RuntimeException.class,()->rig.publication().publishFile(rig.command(),rig.targetNode,DESTINATION,owner,rig.writer()));
        assertThat(rig.locatorConfirmed).isFalse();

        // At this address a different user could now have written the same bytes.
        rig.target.store.put(DESTINATION,TEXT.clone());
        assertThrows(VerifiedFilePublication.ExistingTargetProtectedException.class,
                ()->rig.publication().publishFile(rig.command(),rig.targetNode,DESTINATION,owner,rig.writer()));
        assertThat(rig.target.uploads.get()).isEqualTo(1);
        assertThat(rig.registered).isEmpty();
    }

    @Test void unconfirmedCloudNameCannotAuthorizeReclamation(){
        var rig=new Rig();
        rig.targetNode.setProviderType("CLOUD115");
        var row=TrashFile.builder().storageNode(rig.targetNode).status("PENDING")
                .publicationOwnerAssetId(UUID.randomUUID()).publicationRole("ORIGINAL_SOURCE")
                .source(com.unifiedmedia.cms.content.ManagedResourceCleanup.ARTIFACT)
                .filePath(DESTINATION).expectedContentHash(HASH).build();
        UUID id=UUID.randomUUID();
        when(rig.trash.lockContentCleanup(id)).thenReturn(Optional.of(row));
        var adapterRegistry=mock(StorageAdapterRegistry.class);
        var jdbc=mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var temporary=mock(TemporaryFileService.class);
        var cleanup=new com.unifiedmedia.cms.content.ManagedResourceCleanup(
                rig.trash,rig.nodes,jdbc,adapterRegistry,temporary);
        assertThat(cleanup.reclaim(id)).isFalse();
        org.mockito.Mockito.verifyNoInteractions(jdbc,adapterRegistry,temporary);
    }

    @Test void aConflictingProviderReceiptCannotRegisterTheObject(){
        var rig=new Rig();
        rig.target.receiptCapable=true;
        rig.target.overrideLiveEvidence=false;
        assertThrows(PublicationStageException.class,
                ()->rig.publication().publishFile(rig.command(),rig.targetNode,DESTINATION,rig.owner(),rig.writer()));
        assertThat(rig.registered).isEmpty();
        assertThat(rig.target.downloads.get()).isZero();
    }

    @Test void sameObjectMustStillMatchThePreparedBytes(){
        var rig=new Rig();
        rig.sameResource=true;
        rig.target.store.put(DESTINATION,new byte[]{1,2,3});
        assertThrows(VerifiedFilePublication.ExistingTargetProtectedException.class,
                ()->rig.publication().publishFile(rig.command(),rig.targetNode,DESTINATION,rig.owner(),rig.writer()));
        assertThat(rig.registered).isEmpty();
        assertThat(rig.target.uploads.get()).isZero();
    }

    @Test void sameTargetWithSomeoneElsesFileStaysProtected(){
        var rig=new Rig();var owner=rig.owner();
        // 他人先落了同名且不同内容的文件：不得覆盖、不得登记、不得误认。
        rig.target.store.put(DESTINATION,"他人内容".getBytes(StandardCharsets.UTF_8));
        assertThrows(VerifiedFilePublication.ExistingTargetProtectedException.class,
                ()->rig.publication().publishFile(rig.command(),rig.targetNode,DESTINATION,owner,rig.writer()));
        assertThat(rig.target.uploads.get()).isEqualTo(0);
        assertThat(rig.registered).isEmpty();
        // 内容相同但无任何归属证据：同样保持保护，不误认他人文件。
        var twin=new Rig();twin.target.store.put(DESTINATION,TEXT);
        assertThrows(VerifiedFilePublication.ExistingTargetProtectedException.class,
                ()->twin.publication().publishFile(twin.command(),twin.targetNode,DESTINATION,twin.owner(),twin.writer()));
        assertThat(twin.registered).isEmpty();
    }

    @Test void evidenceFromAnotherOwnerNeverConfirmsOurPublication(){
        var rig=new Rig();
        // "另一作品"先中断，留下 PENDING 证据行（文件已落地、未登记）。
        rig.target.failNextDownload=StorageProviderException.confirmedTimeout("回读数据传输超时");
        var other=rig.owner();
        assertThrows(RuntimeException.class,()->rig.publication().publishFile(rig.command(),rig.targetNode,DESTINATION,other,rig.writer()));
        assertThat(rig.evidenceStatus).isEqualTo("PENDING");
        // 换一个作品重试：内容一致但证据属于别人 → 归属保护，不误认他人文件、不补登记。
        var stranger=rig.owner();
        assertThrows(VerifiedFilePublication.ExistingTargetProtectedException.class,
                ()->rig.publication().publishFile(rig.command(),rig.targetNode,DESTINATION,stranger,rig.writer()));
        assertThat(rig.registered).isEmpty();
        assertThat(rig.evidenceStatus).as("他人证据不被消耗").isEqualTo("PENDING");
    }

    /** 受控提供方计数（2026-11-23 修复轮）：执行器发布校验的请求数与回读字节前后对比。
     *  无凭据（现状）：发布后全量回读 1 次、回读字节=文件大小；有凭据（115 实时核对）：
     *  发布后凭据核对 1 次、0 次回读、0 回读字节——优化单独以请求数和字节差报告。 */
    @Test void providerReceiptReplacesExecutorFullReadbackForVerification(){
        var plain=new Rig();  // 现状：提供方无法核对，执行器保留全量回读
        plain.publication().publishFile(plain.command(),plain.targetNode,DESTINATION,plain.owner(),plain.writer());
        assertThat(plain.target.uploads.get()).isEqualTo(1);
        assertThat(plain.target.downloads.get()).as("无凭据时发布后全量回读一次").isEqualTo(1);
        assertThat(plain.target.readbackBytes.get()).as("回读字节=文件大小").isEqualTo(TEXT.length);
        assertThat(plain.target.verifies.get()).isEqualTo(0);

        var receipted=new Rig();receipted.target.receiptCapable=true;  // 115：确切对象实时核对
        receipted.publication().publishFile(receipted.command(),receipted.targetNode,DESTINATION,receipted.owner(),receipted.writer());
        assertThat(receipted.target.uploads.get()).isEqualTo(1);
        assertThat(receipted.target.verifies.get()).as("发布后凭据核对一次").isEqualTo(1);
        assertThat(receipted.target.downloads.get()).as("凭据核对替代全量回读").isEqualTo(0);
        assertThat(receipted.target.readbackBytes.get()).as("回读字节为 0").isEqualTo(0);
        assertThat(receipted.registered).hasSize(1);
    }

    /** G1 因果对账主场景：
     *  1) 本次写入成功（以专属 attemptToken 暂存落盘）但客户端丢回执：重试时按 attemptToken 找回、定型、补登记一次，不重复上传；
     *  2) 别的操作在目标位置写入同名同内容文件（无本次 attemptToken）：重试时必须触发归属保护拒绝，绝不误认。 */
    @Test void lostReceiptServerWriteRecoversByAttemptTokenWhileExternalSameContentStaysProtected(){
        var rig=new Rig();
        var owner=rig.owner();var command=rig.command();
        var publication=rig.publication();var writer=rig.writer();

        rig.target.canonicalizesNewFile=true;
        rig.target.receiptCapable=true;
        rig.target.failAfterWriting=true;
        // 首次上传：远端已按本次 attemptToken 写入暂存对象，但在保存对象 ID 前抛出 UNAVAILABLE
        var firstFailure=assertThrows(PublicationStageException.class,
                ()->publication.publishFile(command,rig.targetNode,DESTINATION,owner,writer));
        assertThat(firstFailure.stageCode()).isEqualTo("UPLOAD_ORIGINAL");
        assertThat(firstFailure.stageLabel()).isEqualTo("上传原件");
        assertThat(rig.target.uploads.get()).isEqualTo(1);
        assertThat(rig.locatorConfirmed).isFalse();
        assertThat(rig.evidenceStatus).isEqualTo("PENDING");
        assertThat(rig.evidence.getFilePath()).isEqualTo(DESTINATION);
        assertThat(rig.registered).isEmpty();

        // 正向恢复：无他方引用 + 待恢复记录 + 提供方按 attemptToken 找回并定型 → 补登记一次、不重复上传、退休证据
        rig.target.failAfterWriting=false;
        var saved=publication.publishFile(command,rig.targetNode,DESTINATION,owner,writer);
        assertThat(saved.getRemotePath()).isEqualTo(TargetAdapter.OBJECT_ID);
        assertThat(rig.registered).hasSize(1);
        assertThat(rig.target.uploads.get()).as("不得重复上传").isEqualTo(1);
        assertThat(rig.locatorConfirmed).isTrue();
        assertThat(rig.evidence.getFilePath()).isEqualTo(TargetAdapter.OBJECT_ID);
        assertThat(rig.evidenceStatus).isEqualTo("RETAINED");

        // 反例：别的操作写入同名同内容文件（即使存在本任务的未确认 PENDING 意图行，也没有本次 attemptToken 对应的暂存对象）→ 拒绝
        var ext=new Rig();
        var extOwner=ext.owner();
        ext.evidence=TrashFile.builder()
                .id(UUID.randomUUID())
                .storageNode(ext.targetNode)
                .filePath(DESTINATION)
                .expectedContentHash(HASH)
                .publicationOwnerAssetId(extOwner.assetId())
                .publicationOwnerVersionId(extOwner.versionId())
                .publicationRole("ORIGINAL_SOURCE")
                .build();
        ext.evidenceStatus="PENDING";
        ext.locatorConfirmed=false;
        ext.target.canonicalizesNewFile=true;
        ext.target.receiptCapable=true;
        ext.target.store.put(TargetAdapter.OBJECT_ID,TEXT);
        assertThrows(VerifiedFilePublication.ExistingTargetProtectedException.class,
                ()->ext.publication().publishFile(ext.command(),ext.targetNode,DESTINATION,extOwner,ext.writer()));
        assertThat(ext.registered).isEmpty();
        assertThat(ext.target.uploads.get()).isZero();
    }

    @Test void conflictPolicyCheapIdenticalAutoReusesWhileUnsupportedProviderAsksWithoutDownloading() throws Exception {
        // 选项 B：提供方通过 SPI 支持免下载核对且内容一字不差 → 零上传、零下载、零打扰自动复用并登记
        var rigB = new Rig();
        rigB.target.store.put("/书库/师尊.txt", TEXT);
        var cheapAdapter = new StorageAdapter() {
            int downloads = 0, uploads = 0;
            @Override public String supports() { return "FAKE"; }
            @Override public ListingSample listFiles(StorageConnection n, String p, long m) { return ListingSample.complete(List.of()); }
            @Override public Path downloadToSandbox(StorageConnection n, VfsFile f, String t) { downloads++; throw new AssertionError("不应为了比对而下载远端文件"); }
            @Override public void uploadFromSandbox(StorageConnection n, Path f, String t) { uploads++; }
            @Override public boolean exists(StorageConnection n, String p) { return rigB.target.store.containsKey(p); }
            @Override public Optional<ExistingTargetInfo> inspectExistingTarget(StorageConnection n, String a, Path in) {
                return Optional.of(new ExistingTargetInfo(TEXT.length, java.time.Instant.now(), Boolean.TRUE));
            }
        };
        var pubB = rigB.publication(new StorageAdapterRegistry(List.of(new SourceAdapter(), cheapAdapter)));
        var saved = pubB.publishFile(rigB.command(), rigB.targetNode, "/书库/师尊.txt",
                rigB.owner().withConflict(TargetConflictPolicy.ASK, null), rigB.writer());
        assertEquals("/书库/师尊.txt", saved.getRemotePath());
        assertEquals(1, rigB.registered.size());
        assertEquals(0, cheapAdapter.downloads);
        assertEquals(0, cheapAdapter.uploads);

        // 选项 A：提供方不支持免下载核对（inspectExistingTarget 沿用默认空）→ 绝不下载，直接抛待确认
        var rigA = new Rig();
        rigA.target.store.put("/书库/师尊.txt", TEXT);
        var opaqueAdapter = new StorageAdapter() {
            int downloads = 0;
            @Override public String supports() { return "FAKE"; }
            @Override public ListingSample listFiles(StorageConnection n, String p, long m) { return ListingSample.complete(List.of()); }
            @Override public Path downloadToSandbox(StorageConnection n, VfsFile f, String t) { downloads++; throw new AssertionError("不支持免下载核对时不得盲目下载"); }
            @Override public void uploadFromSandbox(StorageConnection n, Path f, String t) {}
            @Override public boolean exists(StorageConnection n, String p) { return rigA.target.store.containsKey(p); }
        };
        var pubA = rigA.publication(new StorageAdapterRegistry(List.of(new SourceAdapter(), opaqueAdapter)));
        var pending = assertThrows(TargetConflictPendingException.class,
                () -> pubA.publishFile(rigA.command(), rigA.targetNode, "/书库/师尊.txt",
                        rigA.owner().withConflict(TargetConflictPolicy.ASK, null), rigA.writer()));
        assertNull(pending.snapshot().contentMatches());
        assertEquals(0, opaqueAdapter.downloads);

        // SKIP 策略：不覆盖、不下载、抛 TargetConflictSkippedException
        assertThrows(TargetConflictSkippedException.class,
                () -> pubA.publishFile(rigA.command(), rigA.targetNode, "/书库/师尊.txt",
                        rigA.owner().withConflict(TargetConflictPolicy.SKIP, null), rigA.writer()));
        assertEquals(0, opaqueAdapter.downloads);
    }
}
