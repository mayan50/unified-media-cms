package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.StorageRoutingService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 归档预览与正式归档规则一致性测试：
 * 覆盖默认规则、仅 {{material.fileName}} 规则、正式路由报错透传（同目录归属两库）、同名冲突、只读限制与云盘未核对重名提示。
 */
class BookArchivePreviewServiceTest {

    @Test
    void batchDistinguishesExistingTargetFromPossibleDuplicateAndPendingFields(@TempDir Path target) throws Exception {
        var nodes = mock(StorageNodeRepository.class);
        var routing = mock(StorageRoutingService.class);
        var renderer = new com.unifiedmedia.cms.service.OutputPathRenderer(
                new io.pebbletemplates.pebble.PebbleEngine.Builder().autoEscaping(false).build());
        var service = new BookArchivePreviewService(nodes, renderer, routing);
        UUID nodeId = UUID.randomUUID();
        when(nodes.findById(nodeId)).thenReturn(Optional.of(StorageNode.builder().id(nodeId).providerType("LOCAL").build()));
        when(routing.templateForTarget(nodeId, target.toString(), "BOOK")).thenReturn("{{material.fileName}}");
        Path existing = Files.writeString(target.resolve("已有.txt"), "原目标");
        var request = new BookArchivePreviewService.BatchPreviewRequest(nodeId, nodeId, target.toString(), "COPY",
                List.of("已有.txt", "同名.epub", "同名.epub"));

        var result = service.previewBatch(request);
        assertThat(result.unavailableReason()).isNull();
        assertThat(result.files()).containsExactly(
                new BookArchivePreviewService.FilePreview("已有.txt", false, "CONFLICT", false),
                new BookArchivePreviewService.FilePreview("同名.epub", false, "CHECKED_CLEAR", true),
                new BookArchivePreviewService.FilePreview("同名.epub", false, "CHECKED_CLEAR", true));
        verify(routing).templateForTarget(nodeId, target.toString(), "BOOK");
        assertThat(Files.readString(existing)).isEqualTo("原目标");
        assertThat(target.resolve("同名.epub")).doesNotExist();

        when(routing.templateForTarget(nodeId, target.toString(), "BOOK")).thenReturn("{{asset.title}}/{{material.fileName}}");
        assertThat(service.previewBatch(request).files()).containsExactly(
                new BookArchivePreviewService.FilePreview("待识别作品名/已有.txt", true, "PENDING_SCRAPE", false),
                new BookArchivePreviewService.FilePreview("待识别作品名/同名.epub", true, "PENDING_SCRAPE", true),
                new BookArchivePreviewService.FilePreview("待识别作品名/同名.epub", true, "PENDING_SCRAPE", true));
    }

    @Test
    void coversDefaultRuleFilenameOnlyRuleTwoLibraryErrorConflictReadonlyAndCloudUnchecked(@TempDir Path tempDir) throws Exception {
        var nodeRepo = mock(StorageNodeRepository.class);
        var routingService = mock(StorageRoutingService.class);
        var renderer = new com.unifiedmedia.cms.service.OutputPathRenderer(
                new io.pebbletemplates.pebble.PebbleEngine.Builder().autoEscaping(false).build());
        var service = new BookArchivePreviewService(nodeRepo, renderer, routingService);

        UUID localId = UUID.randomUUID();
        UUID readonlyId = UUID.randomUUID();
        UUID cloudId = UUID.randomUUID();
        var localNode = StorageNode.builder().id(localId).name("本地盘").providerType("LOCAL").isReadonly(false).isMaintaining(false).build();
        var readonlyNode = StorageNode.builder().id(readonlyId).name("只读盘").providerType("LOCAL").isReadonly(true).isMaintaining(false).build();
        var cloudNode = StorageNode.builder().id(cloudId).name("115云盘").providerType("CLOUD_115").isReadonly(false).isMaintaining(false).build();
        when(nodeRepo.findById(localId)).thenReturn(Optional.of(localNode));
        when(nodeRepo.findById(readonlyId)).thenReturn(Optional.of(readonlyNode));
        when(nodeRepo.findById(cloudId)).thenReturn(Optional.of(cloudNode));

        // 1. 默认目录规则：{{asset.title}}/{{material.fileName}}，未填书名时标示预计结果与待刮削字段
        when(routingService.templateForTarget(localId, tempDir.toString(), "BOOK"))
                .thenReturn("{{asset.title}}/{{material.fileName}}");
        var defaultRes = service.preview(new BookArchivePreviewService.PreviewRequest(
                localId, localId, tempDir.toString(), "余生为期GL.txt", "COPY", null, null, true));
        assertThat(defaultRes.pathRule()).isEqualTo("{{asset.title}}/{{material.fileName}}");
        assertThat(defaultRes.targetSubdir()).isEqualTo("待识别作品名");
        assertThat(defaultRes.targetFileName()).isEqualTo("余生为期GL.txt");
        assertThat(defaultRes.estimated()).isTrue();
        assertThat(defaultRes.pendingFields()).containsExactly("作品名");
        assertThat(defaultRes.conflictCheckStatus()).isEqualTo("PENDING_SCRAPE");
        assertThat(defaultRes.supported()).isTrue();

        // 2. 自定义规则只有 {{material.fileName}}：直接落在根目录，无伪造子目录，不需等刮削
        when(routingService.templateForTarget(localId, tempDir.toString(), "BOOK"))
                .thenReturn("{{material.fileName}}");
        var flatRes = service.preview(new BookArchivePreviewService.PreviewRequest(
                localId, localId, tempDir.toString(), "直落样本.txt", "COPY", null, null, true));
        assertThat(flatRes.pathRule()).isEqualTo("{{material.fileName}}");
        assertThat(flatRes.targetSubdir()).isEmpty();
        assertThat(flatRes.targetFileName()).isEqualTo("直落样本.txt");
        assertThat(flatRes.relativePath()).isEqualTo("直落样本.txt");
        assertThat(flatRes.estimated()).isFalse();
        assertThat(flatRes.pendingFields()).isEmpty();
        assertThat(flatRes.conflictCheckStatus()).isEqualTo("CHECKED_CLEAR");

        // A failed filesystem lookup must not be reported as confirmed absence.
        Path unusableDirectory = Files.writeString(tempDir.resolve("不是目录.txt"), "fixture");
        when(routingService.templateForTarget(localId, unusableDirectory.toString(), "BOOK"))
                .thenReturn("{{material.fileName}}");
        var unchecked = service.preview(new BookArchivePreviewService.PreviewRequest(
                localId, localId, unusableDirectory.toString(), "直落样本.txt", "COPY", null, null, false));
        assertThat(unchecked.conflictCheckStatus()).isEqualTo("UNCHECKED_LOCAL");
        assertThat(unchecked.sameNameConflict()).isFalse();

        // 3. 同名冲突检测：目标路径已存在同名文件时返回明确冲突提示
        Files.writeString(tempDir.resolve("直落样本.txt"), "existing");
        var conflictRes = service.preview(new BookArchivePreviewService.PreviewRequest(
                localId, localId, tempDir.toString(), "直落样本.txt", "COPY", null, null, false));
        assertThat(conflictRes.sameNameConflict()).isTrue();
        assertThat(conflictRes.conflictCheckStatus()).isEqualTo("CONFLICT");

        // 4. 正式路由报错（同一个输出目录归属两个库）：不回退到第二套规则，直接返回同一阻碍
        when(routingService.templateForTarget(localId, tempDir.toString(), "BOOK"))
                .thenThrow(new IllegalArgumentException("输出目录属于多个库，请先明确库目录归属"));
        var twoLibRes = service.preview(new BookArchivePreviewService.PreviewRequest(
                localId, localId, tempDir.toString(), "直落样本.txt", "COPY", null, null, false));
        assertThat(twoLibRes.supported()).isFalse();
        assertThat(twoLibRes.unsupportedReason()).isEqualTo("输出目录属于多个库，请先明确库目录归属");
        assertThat(twoLibRes.pathRule()).isEmpty();

        // 5. 云盘无法预查重名：明确告知当前未核对重名
        when(routingService.templateForTarget(cloudId, "/3410101500", "BOOK"))
                .thenReturn("{{asset.title}}/{{material.fileName}}");
        var cloudRes = service.preview(new BookArchivePreviewService.PreviewRequest(
                cloudId, cloudId, "/3410101500", "测试.txt", "COPY", "测试", null, false));
        assertThat(cloudRes.supported()).isTrue();
        assertThat(cloudRes.sameNameConflict()).isFalse();
        assertThat(cloudRes.conflictCheckStatus()).isEqualTo("UNCHECKED_CLOUD");
        assertThat(cloudRes.conflictCheckNote()).contains("暂未核对重名");

        // 6. 存储不支持：目标只读或 MOVE 来源只读时返回明确反馈
        org.mockito.Mockito.doReturn("{{material.fileName}}").when(routingService)
                .templateForTarget(readonlyId, tempDir.toString(), "BOOK");
        var readonlyOut = service.preview(new BookArchivePreviewService.PreviewRequest(
                localId, readonlyId, tempDir.toString(), "直落样本.txt", "COPY", null, null, false));
        assertThat(readonlyOut.supported()).isFalse();
        assertThat(readonlyOut.unsupportedReason()).contains("只读");

        org.mockito.Mockito.doReturn("{{material.fileName}}").when(routingService)
                .templateForTarget(localId, tempDir.toString(), "BOOK");
        var readonlyMoveIn = service.preview(new BookArchivePreviewService.PreviewRequest(
                readonlyId, localId, tempDir.toString(), "直落样本.txt", "MOVE", null, null, false));
        assertThat(readonlyMoveIn.supported()).isFalse();
        assertThat(readonlyMoveIn.unsupportedReason()).contains("不支持移动");
    }
}
