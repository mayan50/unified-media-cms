package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * W2 阅读流端点单元测试：真实临时文件 + mock 仓储，不访问真实 PG / 用户文件。
 * Range 206 走 standalone MockMvc 的完整 Spring MVC 转换链（ResourceHttpMessageConverter）。
 */
class ReaderStreamControllerTest {

    @TempDir Path temp;
    private final AssetFileRepository files = mock(AssetFileRepository.class);
    private final StorageNodeRepository nodes = mock(StorageNodeRepository.class);
    private ReaderStreamController controller;
    private com.unifiedmedia.cms.resources.FilesystemTemporaryFileService cache;
    private MockMvc mvc;

    private final UUID assetId = UUID.randomUUID();
    private final UUID fileId = UUID.randomUUID();
    private final UUID nodeId = UUID.randomUUID();
    private StorageNode node;
    private Path book;

    @BeforeEach
    void setup() throws Exception {
        var adapters=mock(com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry.class);
        var adapter=mock(com.unifiedmedia.cms.pipeline.core.StorageAdapter.class);
        when(adapters.getAdapter(org.mockito.ArgumentMatchers.anyString())).thenReturn(adapter);
        when(adapter.downloadToSandbox(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> com.unifiedmedia.cms.pipeline.storage.StoragePaths.local(
                        ((com.unifiedmedia.cms.pipeline.core.VfsFile)invocation.getArgument(1)).getRemotePath()));
        cache = new com.unifiedmedia.cms.resources.FilesystemTemporaryFileService(temp.resolve("resources").toString());
        controller = new ReaderStreamController(files, nodes, adapters, cache,
                mock(com.unifiedmedia.cms.resources.RequestTemporaryFileCleanup.class));
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
        node = StorageNode.builder().id(nodeId).providerType("LOCAL").build();
        when(nodes.findById(nodeId)).thenReturn(Optional.of(node));
        // 足够大的固定内容，便于 Range 断言
        byte[] content = "0123456789".repeat(200).getBytes();
        book = Files.write(temp.resolve("sample.epub"), content);
    }

    private AssetFile.AssetFileBuilder<?, ?> fileBuilder(String format) {
        return AssetFile.builder()
                .id(fileId).assetId(assetId).storageNodeId(nodeId)
                .mediaFormat(format).fileName("sample." + format.toLowerCase())
                .remotePath(book.toString());
    }

    private void register(AssetFile file) {
        when(files.findById(fileId)).thenReturn(Optional.of(file));
    }

    private String url() {
        return "/api/assets/" + assetId + "/reader-source/" + fileId + "/sample.epub";
    }

    @Test
    void servesOriginalPackageWithReaderHeaders() throws Exception {
        register(fileBuilder("EPUB").build());
        byte[] disk = Files.readAllBytes(book);

        var response = controller.stream(assetId, fileId, "sample.epub", new org.springframework.mock.web.MockHttpServletRequest());

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType("application/epub+zip"));
        assertThat(response.getHeaders().getFirst(HttpHeaders.ACCEPT_RANGES)).isEqualTo("bytes");
        assertThat(response.getHeaders().getFirst(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS)).contains("Content-Range");
        assertThat(response.getHeaders().getContentDisposition().getFilename()).isEqualTo("sample.epub");
        var resource = (org.springframework.core.io.FileSystemResource) response.getBody();
        assertThat(resource.getInputStream().readAllBytes()).isEqualTo(disk);
    }

    @Test
    void rangeRequestReturnsPartialContent() throws Exception {
        register(fileBuilder("EPUB").build());

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url())
                        .header(HttpHeaders.RANGE, "bytes=0-99"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().is(206))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string(HttpHeaders.CONTENT_RANGE, "bytes 0-99/" + Files.size(book)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string(HttpHeaders.ACCEPT_RANGES, "bytes"));
    }

    @Test
    void rejectsFileOwnedByAnotherAsset() {
        register(fileBuilder("EPUB").assetId(UUID.randomUUID()).build());
        assertThat(controller.stream(assetId, fileId, "sample.epub", new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void rejectsUnknownFile() {
        when(files.findById(fileId)).thenReturn(Optional.empty());
        assertThat(controller.stream(assetId, fileId, "sample.epub", new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void rejectsUnsupportedFormat() {
        register(fileBuilder("AZW3").build());
        assertThat(controller.stream(assetId, fileId, "sample.azw3", new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void remoteNodeUsesTheSameStorageDownloadBoundary() {
        node.setProviderType("WEBDAV");
        register(fileBuilder("EPUB").build());
        assertThat(controller.stream(assetId, fileId, "sample.epub", new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void missingStorageNodeIsNotFound() {
        when(nodes.findById(nodeId)).thenReturn(Optional.empty());
        register(fileBuilder("PDF").build());
        assertThat(controller.stream(assetId, fileId, "sample.pdf", new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void missingDiskFileIsNotFound() {
        AssetFile file = fileBuilder("PDF").remotePath(temp.resolve("gone.pdf").toString()).build();
        register(file);
        assertThat(controller.stream(assetId, fileId, "gone.pdf", new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void relativePathIsRejected() {
        register(fileBuilder("TXT").remotePath("relative/file.txt").build());
        assertThat(controller.stream(assetId, fileId, "file.txt", new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void gzippedTxtAdvertisesContentEncodingAndNoRange() throws Exception {
        Path gz = temp.resolve("book.txt.gz");
        try (java.util.zip.GZIPOutputStream out = new java.util.zip.GZIPOutputStream(Files.newOutputStream(gz))) {
            out.write("你好，阅读器".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        register(AssetFile.builder()
                .id(fileId).assetId(assetId).storageNodeId(nodeId)
                .mediaFormat("TXT").fileName("book.txt").contentEncoding("GZIP")
                .remotePath(gz.toString()).build());

        var response = controller.stream(assetId, fileId, "book.txt", new org.springframework.mock.web.MockHttpServletRequest());

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_ENCODING)).isEqualTo("gzip");
        assertThat(response.getHeaders().getFirst(HttpHeaders.ACCEPT_RANGES)).isNull();
        // 原样输出压缩字节（byte[] 载体天然不支持 Range），解压责任在浏览器
        assertThat((byte[]) response.getBody()).isEqualTo(Files.readAllBytes(gz));
    }

    @Test
    void pdfPackageIsExtractedToCacheAndServedAsBarePdf() throws Exception {
        // 用官方打包器构造 PDF_PACKAGE_V1 夹具（内层 PDF 不做语法解析，任意确定性字节即可验证抽取链路）
        byte[] pdfBytes = "%PDF-1.7 fixture bytes for reader extraction".getBytes();
        Path sourcePdf = Files.write(temp.resolve("inner.pdf"), pdfBytes);
        Path pdfbook = temp.resolve("document.pdfbook");
        com.unifiedmedia.cms.document.pdf.PdfBookPackage.write(sourcePdf, "inner text", pdfbook);
        register(AssetFile.builder()
                .id(fileId).assetId(assetId).storageNodeId(nodeId)
                .mediaFormat("PDF").fileName("document.pdfbook").contentEncoding("PDF_PACKAGE_V1")
                .contentHash(com.unifiedmedia.cms.pipeline.core.DigestUtil.computeContentHash(pdfbook)).remotePath(pdfbook.toString()).build());

        var first = controller.stream(assetId, fileId, "document.pdfbook", new org.springframework.mock.web.MockHttpServletRequest());
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(first.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(first.getHeaders().getFirst(HttpHeaders.ACCEPT_RANGES)).isEqualTo("bytes");
        var firstResource = (org.springframework.core.io.FileSystemResource) first.getBody();
        assertThat(firstResource.getInputStream().readAllBytes()).isEqualTo(pdfBytes);

        // 第二次必须命中同一份抽取缓存（目录中仅一个缓存文件）
        var second = controller.stream(assetId, fileId, "document.pdfbook", new org.springframework.mock.web.MockHttpServletRequest());
        assertThat(((org.springframework.core.io.Resource) second.getBody()).getInputStream()
                .readAllBytes()).isEqualTo(pdfBytes);
        assertThat(cache.cacheRecords()).hasSize(1);
        assertThat(firstResource.getFile().toPath()).startsWith(temp.resolve("resources"));
        cache.releaseFile(firstResource.getFile().toPath());
        cache.releaseFile(((org.springframework.core.io.FileSystemResource)second.getBody()).getFile().toPath());
        assertThat(cache.clearCache(java.util.Set.of()).failed()).isZero();
        assertThat(Files.exists(sourcePdf)).isTrue();

    }

    @Test
    void formatSpecificMediaTypes() {
        for (var spec : new String[][]{
                {"PDF", "application/pdf"},
                {"CBZ", "application/vnd.comicbook+zip"},
                {"TXT", MediaType.APPLICATION_OCTET_STREAM_VALUE},
        }) {
            register(fileBuilder(spec[0]).build());
            var response = controller.stream(assetId, fileId, "sample." + spec[0].toLowerCase(), new org.springframework.mock.web.MockHttpServletRequest());
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType(spec[1]));
        }
    }
}
