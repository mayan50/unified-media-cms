package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.manifest.ManifestCodec;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.library.sidecar.WorkSidecarWriter;
import com.unifiedmedia.cms.library.store.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LibraryMetadataPendingSyncTest {
    @TempDir Path temp;
    @Mock MediaLibraryRepository libraries;
    @Mock CollectionGroupRepository groups;
    @Mock CollectionFileRepository files;
    @Mock CollectionMetadataRevisionRepository revisions;
    @Mock MediaLibraryDirectoryRepository libraryDirectories;
    @Mock LibraryStoreFactory stores;
    @Mock ManifestCodec codec;
    @Mock WorkSidecarWriter sidecarWriter;
    @Spy @InjectMocks CollectionMetadataService metadata;

    @Test void unavailableLocatorDuringManifestBuildRetainsPendingRevisionInsteadOfRollingBackMetadata() {
        UUID library=UUID.randomUUID(),id=UUID.randomUUID();
        var group=CollectionGroup.builder().id(id).libraryId(library).groupKey("group").workKey("work").title("原有作品")
                .metadataRevision(2).adoptedMetadata(new HashMap<>(Map.of("summary","已保存的人工修改"))).lockedFields(new ArrayList<>(List.of("summary"))).build();
        var lib=MediaLibrary.builder().id(library).name("本库").localMetadataRoot(temp.toString()).build();
        when(groups.lockForMetadata(id)).thenReturn(Optional.of(group));when(libraries.findById(library)).thenReturn(Optional.of(lib));
        when(revisions.findByGroupIdAndRevision(id,2)).thenReturn(Optional.empty());when(revisions.save(any())).thenAnswer(call->call.getArgument(0));
        when(stores.cache(lib)).thenReturn(new LocalMetadataCache(temp.resolve("cache")));
        doThrow(new StorageProviderException(StorageProviderException.Code.CONFLICT)).when(metadata).buildManifest(id);
        var result=metadata.syncManifest(id);
        assertEquals("PENDING_SYNC",result.get("syncState"));assertEquals("写回清单失败：目标目录存在同名冲突",result.get("error"));
        assertEquals("已保存的人工修改",group.getAdoptedMetadata().get("summary"));assertEquals(List.of("summary"),group.getLockedFields());
        var pending=ArgumentCaptor.forClass(CollectionMetadataRevision.class);verify(revisions,atLeastOnce()).save(pending.capture());
        assertEquals("PENDING",pending.getValue().getState());assertEquals("写回清单失败：目标目录存在同名冲突",pending.getValue().getLastError());
        verify(groups).save(group);
    }

    @Test void uploadUnavailableRecordsStageReasonAndRetryOnlyWritesManifest() {
        UUID library=UUID.randomUUID(),id=UUID.randomUUID();
        var group=CollectionGroup.builder().id(id).libraryId(library).groupKey("group").workKey("work").title("荆棘之城")
                .metadataRevision(3).adoptedMetadata(new HashMap<>(Map.of("title","荆棘之城"))).lockedFields(new ArrayList<>()).build();
        var lib=MediaLibrary.builder().id(library).name("本库").localMetadataRoot(temp.toString()).build();
        var formalStore=mock(MetadataLocationStore.class);
        var manifest=new CollectionManifest("1",3,"2026-11-27T00:00:00Z",null,null,List.of(),List.of());
        byte[] payload="{\"title\":\"荆棘之城\"}".getBytes(StandardCharsets.UTF_8);
        when(groups.lockForMetadata(id)).thenReturn(Optional.of(group));
        when(libraries.findById(library)).thenReturn(Optional.of(lib));
        when(revisions.findByGroupIdAndRevision(id,3)).thenReturn(Optional.empty());
        when(revisions.save(any())).thenAnswer(call->call.getArgument(0));
        when(stores.cache(lib)).thenReturn(new LocalMetadataCache(temp.resolve("cache")));
        when(stores.formalStore(lib,group)).thenReturn(formalStore);
        when(codec.write(manifest)).thenReturn(payload);
        when(codec.sha256(payload)).thenReturn("sha256-test");
        doReturn(manifest).when(metadata).buildManifest(id);
        doThrow(new StorageProviderException(StorageProviderException.Code.UNAVAILABLE)
                .withOperation(StorageProviderException.Operation.UPLOAD))
                .doNothing()
                .when(formalStore).write(anyString(),any(byte[].class));

        var failed=metadata.syncManifest(id);
        assertEquals("PENDING_SYNC",failed.get("syncState"));
        assertEquals("上传清单阶段失败：存储服务暂不可用，请稍后重试",failed.get("error"));
        assertEquals("上传清单阶段失败：存储服务暂不可用，请稍后重试",group.getLastSyncError());

        var synced=metadata.syncManifest(id);
        assertEquals("SYNCED",synced.get("syncState"));
        assertNull(group.getLastSyncError());
        verify(formalStore,times(2)).write(argThat(path->path.endsWith(".manifest.json")),any(byte[].class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void syncWithFormalWorkDirectoryReusesMatchingCoverWithoutRetransferringOriginal(boolean publishCover) {
        UUID library=UUID.randomUUID(),id=UUID.randomUUID(),formalNodeId=UUID.randomUUID();
        var group=CollectionGroup.builder().id(id).libraryId(library).groupKey("group").workKey("work").title("荆棘之城")
                .metadataRevision(publishCover ? 3 : 4).adoptedMetadata(new HashMap<>(Map.of("title","荆棘之城"))).lockedFields(new ArrayList<>()).build();
        var lib=MediaLibrary.builder().id(library).name("小说库").localMetadataRoot(temp.toString()).build();
        var formalDir=MediaLibraryDirectory.builder().libraryId(library).storageNodeId(formalNodeId).rootPath("/books").role("MEDIA_FORMAL").build();
        var metadataStore=mock(MetadataLocationStore.class);
        var workDirStore=mock(MetadataLocationStore.class);
        byte[] coverBytes=new byte[]{1,2,3,4,5};
        byte[] manifestBytes="{\"title\":\"荆棘之城\"}".getBytes(StandardCharsets.UTF_8);
        var manifest=new CollectionManifest(
                CollectionManifest.KIND, CollectionManifest.CURRENT_VERSION, "2026-11-27T00:00:00Z",
                new CollectionManifest.LibraryPortable("小说库", List.of("BOOK")),
                new CollectionManifest.GroupPortable("work", "group", "荆棘之城", "BOOK", "ORGANIZED", "ACTIVE",
                        Map.of(), Map.of(), Map.of("title", "荆棘之城", "coverRelativePath", "covers/work.jpg"),
                        List.of(), false, 4, new CollectionManifest.CoverPortable("covers/work.jpg", "cover-sha")),
                List.of(), List.of());

        when(groups.lockForMetadata(id)).thenReturn(Optional.of(group));
        when(libraries.findById(library)).thenReturn(Optional.of(lib));
        when(revisions.findByGroupIdAndRevision(id,4)).thenReturn(Optional.empty());
        when(revisions.save(any())).thenAnswer(call->call.getArgument(0));
        when(stores.cache(lib)).thenReturn(new LocalMetadataCache(temp.resolve("cache")));
        when(stores.formalStore(lib,group)).thenReturn(metadataStore);
        when(libraryDirectories.findByLibraryId(library)).thenReturn(List.of(formalDir));
        when(stores.formalStore(formalNodeId,"/books")).thenReturn(workDirStore);
        when(metadataStore.read("covers/work.jpg")).thenReturn(coverBytes);
        when(workDirStore.exists(anyString())).thenAnswer(inv->((String)inv.getArgument(0)).endsWith(".jpg"));
        when(workDirStore.read(argThat(p->p!=null && p.endsWith(".jpg")))).thenReturn(coverBytes);
        when(codec.write(any())).thenReturn(manifestBytes);
        when(codec.sha256(manifestBytes)).thenReturn("manifest-sha");
        if (publishCover) {
            when(groups.findById(id)).thenReturn(Optional.of(group));
            when(codec.sha256(coverBytes)).thenReturn("cover-sha");
        }
        when(files.findByGroupIdOrderByPositionAsc(id)).thenReturn(List.of());
        doReturn(manifest).when(metadata).buildManifest(id);

        // 首次同步：写回正式作品目录三层伴生（work.json）返回 UNAVAILABLE，保留 PENDING_SYNC 与可读原因
        when(sidecarWriter.writePackage(eq(workDirStore), anyString(), anyString(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new StorageProviderException(StorageProviderException.Code.UNAVAILABLE)
                        .withOperation(StorageProviderException.Operation.UPLOAD))
                .thenReturn(new WorkSidecarWriter.WriteResult("work.json", "work-sha", List.of()));

        var failed=publishCover ? metadata.storeCover(id, coverBytes, "jpg") : metadata.syncManifest(id);
        assertEquals("PENDING_SYNC",failed.get("syncState"));
        assertEquals("上传清单阶段失败：存储服务暂不可用，请稍后重试",group.getLastSyncError());

        // 再次同步：成功转 SYNCED；正式作品目录已有内容一致的封面直接复用（绝不重复写入封面），仅写三层伴生
        var synced=metadata.syncManifest(id);
        assertEquals("SYNCED",synced.get("syncState"));
        assertNull(group.getLastSyncError());
        verify(metadataStore, times(publishCover ? 1 : 2)).read("covers/work.jpg");
        verify(workDirStore,never()).write(argThat(p->p!=null && p.endsWith(".jpg")),any(byte[].class));
        verify(sidecarWriter,times(2)).writePackage(eq(workDirStore), anyString(), anyString(), any(), any(), any(), eq("cover.jpg"), eq("cover-sha"), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"synced", "pending", "stale"})
    void comparisonOnlySkipsSidecarsOnlyForTheExpectedRevisionAfterASuccessfulSync(String prior) {
        UUID libraryId = UUID.randomUUID(), groupId = UUID.randomUUID();
        var group = CollectionGroup.builder().id(groupId).libraryId(libraryId).workKey("work").groupKey("group")
                .metadataRevision(4).build();
        var library = MediaLibrary.builder().id(libraryId).name("测试库").build();
        var manifest = new CollectionManifest("1", 3, "2026-12-01T00:00:00Z", null, null, List.of(), List.of());
        var store = mock(MetadataLocationStore.class);
        byte[] bytes = "{}".getBytes(StandardCharsets.UTF_8);
        when(groups.lockForMetadata(groupId)).thenReturn(Optional.of(group));
        when(libraries.findById(libraryId)).thenReturn(Optional.of(library));
        when(revisions.findByGroupIdAndRevision(groupId, 4)).thenReturn(Optional.empty());
        when(revisions.save(any())).thenAnswer(call -> call.getArgument(0));
        when(stores.formalStore(library, group)).thenReturn(store);
        when(stores.cache(library)).thenReturn(new LocalMetadataCache(temp.resolve("cache")));
        doReturn(manifest).when(metadata).buildManifest(groupId);
        when(codec.write(manifest)).thenReturn(bytes);
        when(codec.sha256(bytes)).thenReturn("new-manifest-sha");
        if (!"stale".equals(prior)) {
            when(revisions.findByGroupIdAndRevision(groupId, 3)).thenReturn(Optional.of(
                    CollectionMetadataRevision.builder().revision(3).state("synced".equals(prior) ? "SYNCED" : "PENDING").build()));
        }

        int requestedRevision = "stale".equals(prior) ? 3 : 4;
        assertEquals("SYNCED", metadata.syncTextComparisonManifest(groupId, requestedRevision).get("syncState"));

        verify(store).write(anyString(), eq(bytes));
        verify(libraryDirectories, times("synced".equals(prior) ? 0 : 1)).findByLibraryId(libraryId);
    }
}
