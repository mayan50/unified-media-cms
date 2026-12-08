package com.unifiedmedia.cms.library.sidecar;

import com.unifiedmedia.cms.content.BookContentStorage;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.service.WorkDirectoryLayout;
import com.unifiedmedia.cms.library.store.MetadataLocationStore;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 统一三层伴生元数据写入器：
 * <ul>
 *   <li>在作品目录写入干净的 {@code work.json}（零目录绑定、零库/系统噪音）；</li>
 *   <li>为每个主媒体文件写入同名 {@code <文件主名>.json}（含校验、版本与分卷坐标）；</li>
 *   <li>若为扫描 PDF（{@code PDF_PACKAGE_V1}）且存在 OCR 识别正文，同步伴生写入 {@code <文件主名>.ocr.txt} 并在 {@code companions} 登记。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkSidecarWriter {

    private final List<WorkSidecarAssembler> assemblers;
    private final SidecarCodec codec;
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final AssetFileRepository assetFiles;
    private final BookDetailRepository bookDetails;
    private final StorageNodeRepository storageNodes;
    private final BookContentStorage contentStorage;

    public record ItemEntry(
            String rootRelativeMediaPath,
            AssetFile mediaFile,
            AssetContentVersion version,
            String edition,
            SidecarModels.Coordinate group,
            SidecarModels.Coordinate part) {}

    public record WriteResult(String workSidecarPath, String workSha256, List<String> itemSidecarPaths) {}

    public WriteResult writePackage(
            MetadataLocationStore store,
            String workDir,
            String mediaType,
            UUID assetId,
            UUID versionId,
            Map<String, Object> adoptedMetadata,
            String coverFileName,
            String coverSha256,
            List<ItemEntry> items) {
        WorkSidecarAssembler assembler = assemblers.stream()
                .filter(a -> a.supports(mediaType))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("未注册媒体类型伴生装配器: " + mediaType));

        Asset asset = assetId == null ? null : assets.findById(assetId).orElse(null);
        AssetContentVersion version = versionId == null ? null : versions.findById(versionId).orElse(null);
        if (version == null && asset != null && asset.getSelectedContentVersionId() != null) {
            version = versions.findById(asset.getSelectedContentVersionId()).orElse(null);
        }
        BookDetail detail = assetId == null ? null : bookDetails.findByAssetId(assetId).orElse(null);

        // 封面名只保留纯文件名（相对 workDir），绝不带父目录名
        String bareCoverName = WorkDirectoryLayout.fileNameOf(coverFileName);
        WorkSidecar work = assembler.assembleWork(new WorkSidecarAssembler.WorkContext(
                mediaType, asset, version, detail, adoptedMetadata, bareCoverName, coverSha256));
        byte[] workBytes = codec.writeWork(work);
        String workPath = WorkDirectoryLayout.workSidecarPath(workDir);
        store.write(workPath, workBytes);

        List<String> writtenItems = new ArrayList<>();
        if (items != null) {
            for (ItemEntry item : items) {
                if (item == null || item.rootRelativeMediaPath() == null || item.rootRelativeMediaPath().isBlank()) {
                    continue;
                }
                List<SidecarModels.CompanionRef> companions = exportOcrCompanionIfPresent(
                        store, item.rootRelativeMediaPath(), item.version() != null ? item.version() : version);
                ItemSidecar itemSidecar = assembler.assembleItem(new WorkSidecarAssembler.ItemContext(
                        item.mediaFile(),
                        item.version() != null ? item.version() : version,
                        item.edition(),
                        item.group(),
                        item.part(),
                        companions));
                String itemPath = WorkDirectoryLayout.itemSidecarPath(item.rootRelativeMediaPath());
                store.write(itemPath, codec.writeItem(itemSidecar));
                writtenItems.add(itemPath);
            }
        }
        return new WriteResult(workPath, codec.sha256(workBytes), List.copyOf(writtenItems));
    }

    /** 写入第二层分组伴生文件（{@code <groupDir>/group.json}，用于季/篇/碟或版本子目录）。 */
    public String writeGroupSidecar(MetadataLocationStore store, String groupDir, GroupSidecar group) {
        String path = WorkDirectoryLayout.groupSidecarPath(groupDir);
        store.write(path, codec.writeGroup(group));
        return path;
    }

    /** 若该版本对应的受管正文是扫描 PDF OCR 打包件（PDF_PACKAGE_V1），同步导出伴生 <文件主名>.ocr.txt。 */
    private List<SidecarModels.CompanionRef> exportOcrCompanionIfPresent(
            MetadataLocationStore store, String rootRelativeMediaPath, AssetContentVersion version) {
        if (version == null || !"PDF".equalsIgnoreCase(version.getSourceFormat()) || version.getDocumentFileId() == null) {
            return List.of();
        }
        AssetFile bodyFile = assetFiles.findById(version.getDocumentFileId()).orElse(null);
        if (bodyFile == null || !"PDF_PACKAGE_V1".equals(bodyFile.getContentEncoding()) || bodyFile.getStorageNodeId() == null) {
            return List.of();
        }
        StorageNode node = storageNodes.findById(bodyFile.getStorageNodeId()).orElse(null);
        if (node == null) {
            return List.of();
        }
        try {
            String ocrText = contentStorage.read(node, bodyFile);
            if (ocrText == null || ocrText.isBlank()) {
                return List.of();
            }
            byte[] bytes = ocrText.getBytes(StandardCharsets.UTF_8);
            String ocrPath = WorkDirectoryLayout.ocrCompanionPath(rootRelativeMediaPath);
            store.write(ocrPath, bytes);
            String bareOcrName = WorkDirectoryLayout.fileNameOf(ocrPath);
            return List.of(SidecarModels.CompanionRef.ocrText(bareOcrName, codec.sha256(bytes)));
        } catch (RuntimeException failure) {
            log.warn("[WorkSidecarWriter] 导出 PDF OCR 伴生文本失败（不阻塞主归档）: {}", failure.getMessage());
            return List.of();
        }
    }
}
