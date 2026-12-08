package com.unifiedmedia.cms.library.sidecar;

import com.unifiedmedia.cms.content.BookContentStorage;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.service.WorkDirectoryLayout;
import com.unifiedmedia.cms.library.store.LocalMetadataLocationStore;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证全媒体三层伴生规范（work.json + <文件名>.json + <文件名>.ocr.txt）：
 * 1. 零库/系统噪音、零目录绑定、零空壳字段、时间格式 yyyy-MM-dd HH:mm:ss；
 * 2. BookWorkMetadata / BookDetail 全字段导出（含 releaseDate / originalTitle / originalSummary / countries / ageRating / publishers / externalIds / credits / series / book）；
 * 3. 多版本（edition）与多卷（part）正交分组还原；
 * 4. 扫描 PDF 的 OCR 伴生文本自动写出并登记到 companions。
 */
class WorkSidecarRoundTripTest {

    @Test
    void writesCleanWorkAndItemSidecarsWithOcrCompanionAndRestoresMultiEdition(@TempDir Path tempDir) throws Exception {
        var codec = new SidecarCodec();
        var assembler = new BookSidecarAssembler();
        var assets = mock(AssetRepository.class);
        var versions = mock(AssetContentVersionRepository.class);
        var assetFiles = mock(AssetFileRepository.class);
        var bookDetails = mock(BookDetailRepository.class);
        var storageNodes = mock(StorageNodeRepository.class);
        var contentStorage = mock(BookContentStorage.class);
        var writer = new WorkSidecarWriter(List.of(assembler), codec, assets, versions, assetFiles, bookDetails, storageNodes, contentStorage);

        UUID assetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID bodyFileId = UUID.randomUUID();

        var workMeta = new BookWorkMetadata();
        workMeta.setAssetId(assetId);
        workMeta.setTitle("轻舔丝绒");
        workMeta.setOriginalTitle("Tipping the Velvet");
        workMeta.setAliases(List.of("南茜的情史"));
        workMeta.setSummary("维多利亚时代伦敦的成长与爱情故事。");
        workMeta.setOriginalSummary("A Victorian coming-of-age story set in London.");
        workMeta.setPublishedDate("2012-06-01");
        workMeta.setPublishers(List.of("上海人民出版社", "世纪文景"));
        workMeta.setCountries(List.of("英国"));
        workMeta.setLanguage("zh-CN");
        workMeta.setAgeRating("18+");
        workMeta.setAuthors(List.of("萨拉·沃特斯"));
        workMeta.setTranslator("张晓意");
        workMeta.setIsbn("9787208106215");
        workMeta.setRating(new BigDecimal("8.9"));
        workMeta.setSeriesName("维多利亚三部曲");
        workMeta.setSeriesNumber(BigDecimal.ONE);
        workMeta.setTotalBooks(3);
        workMeta.setPages(512);
        workMeta.setCompletionStatus("COMPLETED");
        workMeta.setExternalIdentifiers(List.of(
                new AssetContentVersion.Identifier("douban", "10548929", "https://book.douban.com/subject/10548929/", Map.of())));

        var version = AssetContentVersion.builder()
                .id(versionId).assetId(assetId).documentFileId(bodyFileId)
                .contentHash("a".repeat(64)).logicalName("轻舔丝绒.pdf").edition("未删减原版")
                .sourceFormat("PDF").charsetName("UTF-8").lineCount(100).nonWhitespaceCharCount(20000)
                .metadata(workMeta).build();
        var asset = Asset.builder().id(assetId).title("轻舔丝绒").mediaType("BOOK").build();
        var detail = BookDetail.builder().assetId(assetId).publishedDate(LocalDate.of(2012, 6, 1))
                .wordCount(320000L).chapterCount(18).build();
        UUID storageNodeId = UUID.randomUUID();
        var storageNode = StorageNode.builder().id(storageNodeId).providerType("LOCAL").build();
        var bodyFile = AssetFile.builder().id(bodyFileId).storageNodeId(storageNodeId).contentEncoding("PDF_PACKAGE_V1").build();

        when(assets.findById(assetId)).thenReturn(Optional.of(asset));
        when(versions.findById(versionId)).thenReturn(Optional.of(version));
        when(bookDetails.findByAssetId(assetId)).thenReturn(Optional.of(detail));
        when(assetFiles.findById(bodyFileId)).thenReturn(Optional.of(bodyFile));
        when(storageNodes.findById(storageNodeId)).thenReturn(Optional.of(storageNode));
        when(contentStorage.read(storageNode, bodyFile)).thenReturn("第一章 牡蛎女孩\n这是 OCR 识别出的完整正文。");

        var store = new LocalMetadataLocationStore(tempDir);
        Files.createDirectories(tempDir.resolve("轻舔丝绒"));
        Files.writeString(tempDir.resolve("轻舔丝绒/轻舔丝绒 - 原版.pdf"), "pdf-bytes-1");
        Files.writeString(tempDir.resolve("轻舔丝绒/轻舔丝绒 - 注解版.pdf"), "pdf-bytes-2");
        Files.writeString(tempDir.resolve("轻舔丝绒/cover.png"), "png-bytes");

        var media1 = AssetFile.builder().fileName("轻舔丝绒 - 原版.pdf").mediaFormat("PDF").fileSize(67318579L).contentHash("1".repeat(64)).build();
        var media2 = AssetFile.builder().fileName("轻舔丝绒 - 注解版.pdf").mediaFormat("PDF").fileSize(68000000L).contentHash("2".repeat(64)).build();

        var result = writer.writePackage(store, "轻舔丝绒", "BOOK", assetId, versionId, Map.of(),
                "轻舔丝绒/cover.png", "c".repeat(64),
                List.of(
                        new WorkSidecarWriter.ItemEntry("轻舔丝绒/轻舔丝绒 - 原版.pdf", media1, version, "未删减原版", null, null),
                        new WorkSidecarWriter.ItemEntry("轻舔丝绒/轻舔丝绒 - 注解版.pdf", media2, version, "注解版", null, null)));

        // 1. work.json 格式校验：零目录绑定、零库/系统噪音、时间 yyyy-MM-dd HH:mm:ss、无空壳
        String workJson = Files.readString(tempDir.resolve(result.workSidecarPath()), StandardCharsets.UTF_8);
        assertThat(workJson).contains("\"schema\" : \"umc-work\"");
        assertThat(workJson).contains("\"releaseDate\" : \"2012-06-01\"");
        assertThat(workJson).contains("\"originalTitle\" : \"Tipping the Velvet\"");
        assertThat(workJson).contains("\"originalSummary\" : \"A Victorian coming-of-age story set in London.\"");
        assertThat(workJson).contains("\"file\" : \"cover.png\"");
        assertThat(workJson).doesNotContain("轻舔丝绒/cover.png"); // 绝不绑定父目录名
        assertThat(workJson).doesNotContain("library", "workKey", "groupKey", "revision", "textComparison", "null");
        WorkSidecar parsedWork = codec.readWork(workJson.getBytes(StandardCharsets.UTF_8));
        assertThat(parsedWork.updatedAt()).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");
        assertThat(parsedWork.publishers()).containsExactly("上海人民出版社", "世纪文景");
        assertThat(parsedWork.countries()).containsExactly("英国");
        assertThat(parsedWork.ageRating()).isEqualTo("18+");
        assertThat(parsedWork.book().wordCount()).isEqualTo(320000L);
        assertThat(parsedWork.externalIds()).containsEntry("isbn", "9787208106215").containsEntry("douban", "10548929");

        // 2. <完整文件名>.json 与 OCR 伴生文本校验（避免同名不同格式撞车）
        Path ocrFile = tempDir.resolve("轻舔丝绒/轻舔丝绒 - 原版.pdf.ocr.txt");
        assertThat(ocrFile).exists();
        assertThat(Files.readString(ocrFile)).contains("第一章 牡蛎女孩");
        ItemSidecar item1 = codec.readItem(Files.readAllBytes(tempDir.resolve("轻舔丝绒/轻舔丝绒 - 原版.pdf.json")));
        assertThat(item1.edition()).isEqualTo("未删减原版");
        assertThat(item1.companions()).hasSize(1);
        assertThat(item1.companions().get(0).kind()).isEqualTo("OCR_TEXT");
        assertThat(item1.companions().get(0).file()).isEqualTo("轻舔丝绒 - 原版.pdf.ocr.txt");

        // 3. WorkDirectoryLayout 识别伴生文件（完整文件名 + 普通 .nfo，不误当正本媒体）
        assertThat(WorkDirectoryLayout.isWorkManifest("轻舔丝绒/work.json")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("轻舔丝绒/轻舔丝绒 - 原版.pdf.json")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("轻舔丝绒/轻舔丝绒 - 原版.pdf.ocr.txt")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("轻舔丝绒/tvshow.nfo")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("轻舔丝绒/cover.png")).isTrue();
        assertThat(WorkDirectoryLayout.isWorkSidecar("轻舔丝绒/轻舔丝绒 - 原版.pdf")).isFalse();
        assertThat(WorkDirectoryLayout.itemSidecarPath("三体/三体.txt")).isEqualTo("三体/三体.txt.json");
        assertThat(WorkDirectoryLayout.itemSidecarPath("三体/三体.epub")).isEqualTo("三体/三体.epub.json");

        // 4. WorkSidecarReader 还原多版本为 2 个独立版本组
        var reader = new WorkSidecarReader(codec);
        var lib = MediaLibrary.builder().name("测试库").allowedMediaTypes(List.of("BOOK")).build();
        var restored = reader.readWorkPackage(store, "轻舔丝绒/work.json", lib);
        assertThat(restored).hasSize(2);
        assertThat(restored).extracting(m -> m.group().versionTraits().get("edition"))
                .containsExactlyInAnyOrder("未删减原版", "注解版");
    }

    @Test
    void supportsSameStemDifferentFormatsGroupJsonNfoAndMissingItemSidecar(@TempDir Path tempDir) throws Exception {
        var codec = new SidecarCodec();
        var writer = new WorkSidecarWriter(List.of(new BookSidecarAssembler()), codec,
                mock(AssetRepository.class), mock(AssetContentVersionRepository.class),
                mock(AssetFileRepository.class), mock(BookDetailRepository.class),
                mock(StorageNodeRepository.class), mock(BookContentStorage.class));
        var store = new LocalMetadataLocationStore(tempDir);

        Files.createDirectories(tempDir.resolve("三体/第一部"));
        Files.writeString(tempDir.resolve("三体/三体.txt"), "txt-body");
        Files.writeString(tempDir.resolve("三体/三体.epub"), "epub-body");
        Files.writeString(tempDir.resolve("三体/legacy.nfo"), "<book/>");
        Files.writeString(tempDir.resolve("三体/第一部/第一卷.txt"), "vol-1-body");

        var txtFile = AssetFile.builder().fileName("三体.txt").mediaFormat("TXT").fileSize(8L).contentHash("a".repeat(64)).build();
        var epubFile = AssetFile.builder().fileName("三体.epub").mediaFormat("EPUB").fileSize(9L).contentHash("b".repeat(64)).build();

        writer.writePackage(store, "三体", "BOOK", null, null, Map.of("title", "三体", "author", "刘慈欣"), null, null,
                List.of(
                        new WorkSidecarWriter.ItemEntry("三体/三体.txt", txtFile, null, "TXT精校版", null, null),
                        new WorkSidecarWriter.ItemEntry("三体/三体.epub", epubFile, null, "EPUB精装版", null, null)));
        // 写入第二层 group.json，第一卷.txt 故意不写单件伴生，验证缺失单件伴生时能继承 group.json 的 edition 与 group 坐标
        writer.writeGroupSidecar(store, "三体/第一部", new GroupSidecar(
                GroupSidecar.SCHEMA, GroupSidecar.CURRENT_VERSION, SidecarModels.nowTimestamp(),
                "ARC", 1, "分部合集版", "第一部·地球往事", null, null, null, null));

        assertThat(tempDir.resolve("三体/三体.txt.json")).exists();
        assertThat(tempDir.resolve("三体/三体.epub.json")).exists();
        assertThat(tempDir.resolve("三体/第一部/group.json")).exists();

        var reader = new WorkSidecarReader(codec);
        var lib = MediaLibrary.builder().name("测试库").allowedMediaTypes(List.of("BOOK")).build();
        var restored = reader.readWorkPackage(store, "三体/work.json", lib);

        // 3 个正交版本组（TXT精校版、EPUB精装版、从 group.json 继承的分部合集版），legacy.nfo 不混入媒体文件
        assertThat(restored).hasSize(3);
        var arcGroup = restored.stream()
                .filter(m -> "分部合集版".equals(m.group().versionTraits().get("edition")))
                .findFirst().orElseThrow();
        assertThat(arcGroup.entries()).hasSize(1);
        assertThat(arcGroup.entries().get(0).coverage())
                .containsEntry("groupKind", "ARC")
                .containsEntry("groupIndex", 1)
                .containsEntry("groupTitle", "第一部·地球往事");
    }
}
