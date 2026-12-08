package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.PublicationPathRenderer;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.OutputPathContext;
import com.unifiedmedia.cms.service.StorageRoutingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/**
 * 归档目标预览：直接复用 {@link StorageRoutingService#templateForTarget}、{@link OutputPathContext}
 * 与 {@link PublicationPathRenderer}，不再保留第二套回退路由规则；
 * 正式路由报错时（例如目录归属多个库）与实际提交返回完全一致的阻碍原因。
 */
@Service
public class BookArchivePreviewService {

    public static final String DEFAULT_RULE = StorageRoutingService.DEFAULT_PATH;

    private final StorageNodeRepository storageNodes;
    private final PublicationPathRenderer renderer;
    private final StorageRoutingService storageRoutingService;
    private final StorageAdapterRegistry adapters;

    public BookArchivePreviewService(StorageNodeRepository storageNodes,
                                     PublicationPathRenderer renderer,
                                     StorageRoutingService storageRoutingService) {
        this(storageNodes, renderer, storageRoutingService, null);
    }

    @Autowired
    public BookArchivePreviewService(StorageNodeRepository storageNodes,
                                     PublicationPathRenderer renderer,
                                     StorageRoutingService storageRoutingService,
                                     StorageAdapterRegistry adapters) {
        this.storageNodes = Objects.requireNonNull(storageNodes);
        this.renderer = Objects.requireNonNull(renderer);
        this.storageRoutingService = Objects.requireNonNull(storageRoutingService);
        this.adapters = adapters;
    }

    public record PreviewRequest(
            UUID inputStorageNodeId,
            UUID outputStorageNodeId,
            String outputPath,
            String fileName,
            String sourceFileAction,
            String manualTitle,
            String manualAuthor,
            Boolean hasMetadataSources) {}

    public record PreviewResponse(
            String pathRule,
            String targetSubdir,
            String targetFileName,
            String relativePath,
            boolean estimated,
            List<String> pendingFields,
            boolean sameNameConflict,
            String conflictCheckStatus,
            String conflictCheckNote,
            boolean supported,
            String unsupportedReason) {}

    public record BatchPreviewRequest(UUID inputStorageNodeId, UUID outputStorageNodeId, String outputPath,
                                      String sourceFileAction, List<String> fileNames) {}

    public record BatchPreviewResponse(List<FilePreview> files, String unavailableReason) {}

    public record FilePreview(String relativePath, boolean estimated, String conflictCheckStatus,
                              boolean sameBatchConflict) {}

    private record Destination(String pathRule, boolean local, String unavailableReason) {}

    public PreviewResponse preview(PreviewRequest request) {
        Objects.requireNonNull(request);
        Destination destination = destination(request.inputStorageNodeId(), request.outputStorageNodeId(),
                request.outputPath(), request.sourceFileAction());
        if (destination.pathRule().isEmpty()) return unsupportedResponse(destination.unavailableReason());
        return render(request, destination);
    }

    public BatchPreviewResponse previewBatch(BatchPreviewRequest request) {
        List<String> names = request.fileNames();
        if (names == null || names.isEmpty() || names.size() > 200
                || names.stream().anyMatch(name -> name == null || name.isBlank())) {
            throw new IllegalArgumentException("逐本预演须包含 1 到 200 个有效文件名");
        }
        Destination destination = destination(request.inputStorageNodeId(), request.outputStorageNodeId(),
                request.outputPath(), request.sourceFileAction());
        if (destination.unavailableReason() != null) return new BatchPreviewResponse(List.of(), destination.unavailableReason());

        var previews = new ArrayList<PreviewResponse>();
        var pathCounts = new HashMap<String, Integer>();
        for (String name : names) {
            var file = new PreviewRequest(request.inputStorageNodeId(), request.outputStorageNodeId(),
                    request.outputPath(), name, request.sourceFileAction(), null, null, null);
            try {
                var preview = render(file, destination);
                previews.add(preview);
                pathCounts.merge(preview.relativePath(), 1, Integer::sum);
            } catch (IllegalArgumentException invalidPath) {
                previews.add(unsupportedResponse("该文件的目标路径暂无法计算"));
            }
        }
        return new BatchPreviewResponse(previews.stream().map(preview -> new FilePreview(preview.relativePath(),
                preview.estimated(), preview.conflictCheckStatus(), pathCounts.getOrDefault(preview.relativePath(), 0) > 1))
                .toList(), null);
    }

    private Destination destination(UUID inputId, UUID outputId, String outputPath, String sourceAction) {
        StorageNode outputNode = outputId == null ? null : storageNodes.findById(outputId).orElse(null);
        if (outputNode == null) return new Destination("", false, "所选输出存储不存在");
        if (outputPath == null || outputPath.isBlank()) return new Destination("", false, "请选择有效的输出目录");

        String unavailableReason = null;
        if (Boolean.TRUE.equals(outputNode.getIsReadonly()) || Boolean.TRUE.equals(outputNode.getIsMaintaining())) {
            unavailableReason = "目标存储节点当前只读或维护中，无法写入";
        } else if ("MOVE".equalsIgnoreCase(sourceAction) && inputId != null) {
            StorageNode inputNode = storageNodes.findById(inputId).orElse(null);
            if (inputNode != null && (Boolean.TRUE.equals(inputNode.getIsReadonly()) || Boolean.TRUE.equals(inputNode.getIsMaintaining()))) {
                unavailableReason = "来源存储当前只读或维护中，不支持移动（删除原文件），请改用复制";
            }
        }
        try {
            String resolved = storageRoutingService.templateForTarget(outputId, outputPath, "BOOK");
            String pathRule = (resolved == null || resolved.isBlank()) ? DEFAULT_RULE : resolved.strip();
            return new Destination(pathRule, isLocalZeroCopy(outputNode), unavailableReason);
        } catch (IllegalArgumentException routingBlocked) {
            return new Destination("", false, routingBlocked.getMessage());
        }
    }

    private PreviewResponse render(PreviewRequest request, Destination destination) {
        String pathRule = destination.pathRule();
        boolean supported = destination.unavailableReason() == null;
        boolean hasSources = !Boolean.FALSE.equals(request.hasMetadataSources());
        boolean hasManualTitle = request.manualTitle() != null && !request.manualTitle().isBlank();
        boolean hasManualAuthor = request.manualAuthor() != null && !request.manualAuthor().isBlank();

        List<String> pendingFields = new ArrayList<>();
        if (pathRule.contains("asset.title") && (!hasManualTitle || hasSources)) {
            pendingFields.add("作品名");
        }
        if (pathRule.contains("asset.author") && (!hasManualAuthor || hasSources)) {
            pendingFields.add("作者");
        }
        if (pathRule.contains("asset.series") || pathRule.contains("book.series")) {
            pendingFields.add("系列");
        }
        if (pathRule.contains("asset.year")) {
            pendingFields.add("年份");
        }
        if (pathRule.contains("asset.id") || pathRule.contains("asset.tags") || pathRule.contains("asset.categories")
                || pathRule.contains("book.publisher") || pathRule.contains("book.language")
                || pathRule.contains("book.seriesNumber") || pathRule.contains("comic.")) {
            pendingFields.add("其他归档资料");
        }
        boolean estimated = !pendingFields.isEmpty();

        String fileName = request.fileName() != null && !request.fileName().isBlank()
                ? request.fileName() : "原文件名.txt";
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("title", hasManualTitle ? request.manualTitle().strip() : "待识别作品名");
        metadata.put("author", hasManualAuthor ? request.manualAuthor().strip() : "待识别作者");
        metadata.put("series", "待识别系列");
        metadata.put("year", "年份");
        metadata.put("mediaType", "BOOK");

        var context = OutputPathContext.variables(metadata, fileName,
                Map.of("publisher", "", "language", "", "series", "待识别系列", "seriesNumber", ""),
                Map.of("volume", "", "chapter", "", "organization", "", "group", ""));
        String rendered = renderer.render(pathRule, context).replace('\\', '/').replaceAll("^/+", "");
        int slash = rendered.lastIndexOf('/');
        String targetSubdir = slash < 0 ? "" : rendered.substring(0, slash);
        String targetFileName = slash < 0 ? rendered : rendered.substring(slash + 1);
        if (request.fileName() == null || request.fileName().isBlank()) {
            targetFileName = "{{原文件名}}";
        }

        boolean sameNameConflict = false;
        String conflictCheckStatus;
        String conflictCheckNote = null;
        if (!supported) {
            conflictCheckStatus = "UNSUPPORTED";
        } else if (!destination.local()) {
            conflictCheckStatus = "UNCHECKED_CLOUD";
            conflictCheckNote = "云盘目录暂未核对重名，将在归档时检查";
        } else if (estimated || request.fileName() == null || request.fileName().isBlank()) {
            conflictCheckStatus = "PENDING_SCRAPE";
        } else {
            try {
                Path target = Path.of(request.outputPath()).resolve(rendered).normalize();
                Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                sameNameConflict = true;
                conflictCheckStatus = "CONFLICT";
            } catch (NoSuchFileException missing) {
                conflictCheckStatus = "CHECKED_CLEAR";
            } catch (IOException | InvalidPathException | SecurityException failure) {
                conflictCheckStatus = "UNCHECKED_LOCAL";
                conflictCheckNote = "暂时无法核对本地目标是否重名";
            }
        }

        return new PreviewResponse(pathRule, targetSubdir, targetFileName, rendered,
                estimated, List.copyOf(pendingFields), sameNameConflict,
                conflictCheckStatus, conflictCheckNote, supported, destination.unavailableReason());
    }

    private boolean isLocalZeroCopy(StorageNode node) {
        if (adapters != null) {
            try {
                var adapter = adapters.getAdapter(node.getProviderType());
                return adapter != null && adapter.isLocalZeroCopy();
            } catch (RuntimeException unavailable) {
                return false;
            }
        }
        return "LOCAL".equalsIgnoreCase(node.getProviderType());
    }

    private static PreviewResponse unsupportedResponse(String reason) {
        return new PreviewResponse("", "", "", "", false, List.of(),
                false, "UNSUPPORTED", null, false, reason);
    }
}
