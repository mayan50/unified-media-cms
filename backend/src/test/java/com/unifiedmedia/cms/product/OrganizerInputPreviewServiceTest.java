package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrganizerInputPreviewServiceTest {
    @TempDir Path root;
    final StorageNodeRepository nodes = mock(StorageNodeRepository.class);
    final StorageAdapterRegistry adapters = mock(StorageAdapterRegistry.class);
    final StorageAdapter adapter = mock(StorageAdapter.class);
    final BuiltInProductCatalog catalog = mock(BuiltInProductCatalog.class);
    final Clock clock = mock(Clock.class);
    final Instant now = Instant.parse("2026-11-20T00:00:00Z");

    OrganizerInputPreviewService service(StorageNode node) {
        when(nodes.findById(node.getId())).thenReturn(Optional.of(node));
        when(adapters.getAdapter(node.getProviderType())).thenReturn(adapter);
        when(adapter.canonicalPath(eq(node),anyString())).thenAnswer(c -> c.getArgument(1));
        when(catalog.inputFormats()).thenReturn(Set.of(MediaFormat.TXT));
        when(clock.instant()).thenReturn(now);
        return new OrganizerInputPreviewService(nodes,adapters,catalog,clock);
    }
    ProductJobRequest.StoragePath input(StorageNode node,String path) { return new ProductJobRequest.StoragePath(node.getId(),path); }
    VfsFile file(String path,boolean directory) {
        return VfsFile.builder().remotePath(path).fileName(path.substring(path.lastIndexOf('/')+1)).isDirectory(directory)
                .format(MediaFormat.fromExtension(path)).build();
    }
    ListingSample sample(List<VfsFile> entries,Long exact,Long atLeast,boolean truncated) {
        return new ListingSample(entries,exact,atLeast,truncated);
    }

    @Test void samplingCapsAtFiftyWithHonestTruncationAndExactLocalCount() throws Exception {
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        var service=service(node);
        for(int i=0;i<60;i++)Files.writeString(root.resolve("book"+i+".txt"),"fixture");
        var preview=service.preview(new OrganizerInputPreviewService.Request(input(node,root.toString()),true));
        assertThat(preview.fileCount()).isEqualTo(50);
        assertThat(preview.truncated()).isTrue();
        assertThat(preview.rootExactCount()).isEqualTo(60L);
        assertThat(preview.files()).hasSize(50);
        Files.writeString(root.resolve("late.txt"),"later");
        assertThat(service.resolve(preview.id(),node,root.toString())).hasSize(50)
                .noneMatch(f -> f.getFileName().equals("late.txt"));
        verify(adapter,never()).listFiles(any(),anyString(),anyLong());
        verify(adapter,never()).downloadToSandbox(any(),any(),anyString());
    }

    @Test void smallDirectoryIsFullyListedWithoutTruncation() throws Exception {
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        var service=service(node);
        for(int i=0;i<30;i++)Files.writeString(root.resolve("book"+i+".txt"),"fixture");
        var preview=service.preview(new OrganizerInputPreviewService.Request(input(node,root.toString()),true));
        assertThat(preview.fileCount()).isEqualTo(30);
        assertThat(preview.truncated()).as("不足采样上限就是全量，不得谎称还有更多").isFalse();
        assertThat(preview.rootExactCount()).isEqualTo(30L);
    }

    @Test void enumerateReturnsTheFullManifestWhilePreviewOnlySamples() throws Exception {
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        var service=service(node);
        Path deep=Files.createDirectories(root.resolve("one/two"));
        for(int i=0;i<60;i++)Files.writeString((i<30?root:deep).resolve("book"+i+".txt"),"fixture");
        var preview=service.preview(new OrganizerInputPreviewService.Request(input(node,root.toString()),true));
        assertThat(preview.fileCount()).isEqualTo(50);
        assertThat(preview.truncated()).isTrue();
        // 提交时的现场枚举是任务的真实输入清单：不受采样上限影响。
        assertThat(service.enumerate(input(node,root.toString()))).hasSize(60);
    }

    @Test void skippedCountReportsTrueTotalEvenWhenDetailRowsAreCapped() throws Exception {
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        var service=service(node);
        // 每个子目录条目数都在采样预算内，整个范围能被完整走完；跳过项总数超 200 触发明细行上限。
        for(int i=0;i<3;i++)Files.writeString(root.resolve("book"+i+".txt"),"fixture");
        for(int d=0;d<5;d++){var sub=root.resolve("covers"+d);Files.createDirectories(sub);
            for(int i=0;i<42;i++)Files.writeString(sub.resolve("cover"+i+".jpg"),"x");}
        var preview=service.preview(new OrganizerInputPreviewService.Request(input(node,root.toString()),true));
        // 计数行必须报真总数：明细 200 行展示上限只影响明细，不能把计数缩成"展示行数"。
        assertThat(preview.skippedCount()).isEqualTo(210);
        assertThat(preview.skipped()).hasSize(201); // 200 行明细 + 1 行"其余已省略"
        assertThat(preview.skipped().get(200).reason()).isEqualTo("其余未列出的跳过项已省略");
        assertThat(preview.fileCount()).isEqualTo(3);
        assertThat(preview.truncated()).isFalse();
    }

    @Test void rootCountPassesThroughFromAdapterSampleAndAtLeastCoversProvidersWithoutTotal() {
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("CLOUD115").build();
        var service=service(node);
        var huge=file("huge.txt",false);huge.setFileName("第一本.txt");
        when(adapter.listFiles(eq(node),eq("root-id"),anyLong()))
                .thenReturn(sample(List.of(huge),57342L,null,true));
        var preview=service.preview(new OrganizerInputPreviewService.Request(input(node,"root-id"),true));
        assertThat(preview.truncated()).isTrue();
        assertThat(preview.rootExactCount()).isEqualTo(57342L);
        assertThat(preview.rootAtLeast()).isNull();
        when(adapter.listFiles(eq(node),eq("s3-root"),anyLong()))
                .thenReturn(sample(List.of(file("/book0.txt",false)),null,1000L,true));
        var bounded=service.preview(new OrganizerInputPreviewService.Request(input(node,"s3-root"),true));
        assertThat(bounded.rootAtLeast()).isEqualTo(1000L);
        assertThat(bounded.rootExactCount()).isNull();
    }

    @Test void remoteOpaquePathsReportUnreadableAndCyclesAndVisitEveryLevel() {
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("CLOUD115").build();
        var service=service(node);
        var unreadable = file("unreadable-id",true);
        unreadable.setFileName("不可读目录");
        when(adapter.listFiles(eq(node),eq("root-id"),anyLong())).thenReturn(sample(List.of(file("child-id",true),unreadable,file("cover.jpg",false)),null,3L,false));
        var book = file("book.txt",false);
        book.setFormat(null); // WebDAV and plugin listings may provide names without a format.
        when(adapter.listFiles(eq(node),eq("child-id"),anyLong())).thenReturn(sample(List.of(file("root-id",true),book),null,2L,false));
        when(adapter.listFiles(eq(node),eq("unreadable-id"),anyLong())).thenThrow(new IllegalStateException("denied"));
        var preview=service.preview(new OrganizerInputPreviewService.Request(input(node,"root-id"),true));
        assertThat(preview.fileCount()).isEqualTo(1);
        assertThat(preview.skipped()).hasSize(3);
        assertThat(preview.skipped()).anyMatch(s -> s.reason().contains("循环"));
        assertThat(preview.skipped()).anyMatch(s -> s.path().equals("unreadable-id") && "不可读目录".equals(s.name()));
        verify(adapter,never()).downloadToSandbox(any(),any(),anyString());
    }

    @Test void enumerateFailsHonestlyWhenADirectoryIsUnreadable() {
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV").build();
        var service=service(node);
        when(adapter.listFiles(eq(node),eq("/root"),anyLong())).thenThrow(new IllegalStateException("denied"));
        assertThatThrownBy(() -> service.enumerate(input(node,"/root"))).hasMessageContaining("目录无法读取");
    }

    @Test void mismatchedNodeRootAndExpiredTokensFail() {
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("QUARK").build();
        var service=service(node);
        when(adapter.listFiles(eq(node),eq("root"),anyLong())).thenReturn(sample(List.of(file("book.txt",false)),1L,null,false));
        var preview=service.preview(new OrganizerInputPreviewService.Request(input(node,"root"),true));
        assertThatThrownBy(() -> service.resolve(preview.id(),node,"different")).hasMessageContaining("不一致");
        var other=StorageNode.builder().id(UUID.randomUUID()).providerType("QUARK").build();
        assertThatThrownBy(() -> service.resolve(preview.id(),other,"root")).hasMessageContaining("不一致");
        when(clock.instant()).thenReturn(now.plus(Duration.ofMinutes(31)));
        assertThatThrownBy(() -> service.resolve(preview.id(),node,"root")).hasMessageContaining("过期");
    }
}
