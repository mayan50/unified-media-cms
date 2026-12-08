package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.VfsUriResolver;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** 真正读取自建临时文件；仅节点查询和远端适配器为 mock，不访问用户文件源。 */
class VfsProxyControllerBoundaryTest {
    @TempDir Path temp;
    private final UUID nodeId = UUID.randomUUID();
    private final VfsUriResolver resolver = mock(VfsUriResolver.class);
    private final StorageNodeRepository nodes = mock(StorageNodeRepository.class);
    private final StorageAdapterRegistry adapters = mock(StorageAdapterRegistry.class);
    private final MediaLibraryDirectoryRepository directories = mock(MediaLibraryDirectoryRepository.class);
    private final AssetFileRepository files = mock(AssetFileRepository.class);
    private final AssetAttachmentRepository attachments = mock(AssetAttachmentRepository.class);
    private VfsProxyController controller;
    private StorageNode node;
    private Path root;

    @BeforeEach
    void setup() throws Exception {
        root = Files.createDirectory(temp.resolve("library"));
        node = StorageNode.builder().id(nodeId).providerType("LOCAL").build();
        when(nodes.findById(nodeId)).thenReturn(Optional.of(node));
        when(directories.findByStorageNodeId(nodeId)).thenReturn(List.of(
                MediaLibraryDirectory.builder().rootPath(root.toString()).build()));
        controller = new VfsProxyController(resolver, nodes, adapters,
                new com.unifiedmedia.cms.resources.RequestTemporaryFileCleanup(
                        new com.unifiedmedia.cms.resources.FilesystemTemporaryFileService(temp.resolve("resources").toString())),
                mock(com.unifiedmedia.cms.content.ManagedFileReadService.class), directories, files, attachments);
    }

    private void resolve(Path file, String provider) {
        when(resolver.resolve(anyString())).thenReturn(VfsFile.builder()
                .storageNodeId(nodeId).providerType(provider).localPath(file.toString())
                .remotePath(file.toString()).fileName("file.txt").build());
    }

    private int status() {
        return controller.proxyFile("local://" + nodeId + "/file.txt", new org.springframework.mock.web.MockHttpServletRequest()).getStatusCode().value();
    }

    @Test void queryParameterIsNotDecodedTwice() throws Exception {
        Path file = Files.writeString(root.resolve("name+%20.txt"), "literal filename");
        resolve(file,"LOCAL");
        String uri="local://"+nodeId+"/"+file;
        var response=controller.proxyFile(uri,new org.springframework.mock.web.MockHttpServletRequest());
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(resolver).resolve(uri);
        assertThat(new String(response.getBody().getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("literal filename");
    }

    @Test
    void localFileWithinRootIsReadable() throws Exception {
        Path file = Files.writeString(root.resolve("file.txt"), "owned fixture");
        resolve(file, "LOCAL");
        var response = controller.proxyFile("local://" + nodeId + "/file.txt", new org.springframework.mock.web.MockHttpServletRequest());
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getFile().toPath()).isEqualTo(file.toRealPath());
        verifyNoInteractions(adapters);
    }

    @Test
    void unapprovedDirectoryIsNotReadable() throws Exception {
        Path sibling = Files.createDirectory(temp.resolve("library-extra"));
        resolve(Files.writeString(sibling.resolve("file.txt"), "outside fixture"), "LOCAL");
        assertThat(status()).isEqualTo(404);
        verifyNoInteractions(adapters);
    }

    @Test
    void registeredFileAndAttachmentCanBeReadOutsideLibraryDirectories() throws Exception {
        Path source = Files.writeString(temp.resolve("registered-file.txt"), "registered fixture");
        when(files.existsByStorageNodeIdAndRemotePath(nodeId, source.toRealPath().toString())).thenReturn(true);
        resolve(source, "LOCAL");
        assertThat(status()).isEqualTo(200);

        Path attachment = Files.writeString(temp.resolve("registered-attachment.txt"), "attachment fixture");
        when(attachments.existsByStorageNodeIdAndRelativePath(nodeId, attachment.toRealPath().toString())).thenReturn(true);
        resolve(attachment, "LOCAL");
        assertThat(status()).isEqualTo(200);
    }

    @Test
    void parentTraversalIsForbidden() throws Exception {
        Files.writeString(temp.resolve("file.txt"), "outside fixture");
        resolve(root.resolve("../file.txt"), "LOCAL");
        assertThat(status()).isEqualTo(400);
    }

    @Test
    void symbolicFileCannotOpenAnUnregisteredTargetOutsideTheDirectory() throws Exception {
        Path outside = Files.writeString(temp.resolve("outside.txt"), "outside fixture");
        resolve(Files.createSymbolicLink(root.resolve("file.txt"), outside), "LOCAL");
        assertThat(status()).isEqualTo(404);
    }

    @Test
    void missingNodeDoesNotAuthorizeLocalRead() throws Exception {
        resolve(Files.writeString(root.resolve("file.txt"), "fixture"), "LOCAL");
        when(nodes.findById(nodeId)).thenReturn(Optional.empty());
        assertThat(status()).isEqualTo(404);
        verifyNoInteractions(adapters);
    }

    @Test
    void repositoryFailureDoesNotBypassBoundary() throws Exception {
        resolve(Files.writeString(root.resolve("file.txt"), "fixture"), "LOCAL");
        when(nodes.findById(nodeId)).thenThrow(new IllegalStateException("fixture failure"));
        assertThat(status()).isEqualTo(500);
        verifyNoInteractions(adapters);
    }

    @Test
    void relativeResourceAddressIsRejected() throws Exception {
        resolve(Files.writeString(root.resolve("file.txt"), "fixture"), "LOCAL");
        resolve(Path.of("relative.txt"), "LOCAL");
        assertThat(status()).isEqualTo(400);
    }

    @Test
    void providerMismatchIsRejected() throws Exception {
        resolve(Files.writeString(root.resolve("file.txt"), "fixture"), "S3");
        assertThat(status()).isEqualTo(400);
        verifyNoInteractions(adapters);
    }

    @Test
    void missingLocalFileNeverFallsBackToDownload() {
        resolve(root.resolve("missing.txt"), "LOCAL");
        assertThat(status()).isEqualTo(404);
        verifyNoInteractions(adapters);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"AUTH_REQUIRED,409", "NOT_FOUND,404", "RATE_LIMITED,429", "CONFLICT,409", "INVALID_RESPONSE,502", "UNAVAILABLE,503", "FILE_TOO_LARGE,422"})
    void remoteStorageFailureUsesExistingPublicErrorContract(String code, int expectedStatus) throws Exception {
        node.setProviderType("CLOUD115");
        resolve(root.resolve("file.txt"), "CLOUD115");
        StorageAdapter adapter = mock(StorageAdapter.class);
        when(adapters.getAdapter("CLOUD115")).thenReturn(adapter);
        when(adapter.downloadToSandbox(any(), any(), anyString())).thenThrow(
                new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                        com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.valueOf(code), 17));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new com.unifiedmedia.cms.exception.GlobalExceptionHandler()).build();
        var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/vfs/proxy")
                        .param("uri", "cloud115://" + nodeId + "//12/34"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().is(expectedStatus))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("STORAGE_" + code));
        if (code.equals("RATE_LIMITED")) result.andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Retry-After", "17"));
    }

    @Test
    void remoteNodeCannotServeCoincidentLocalPath() throws Exception {
        Path unrelated = Files.writeString(root.resolve("file.txt"), "local fixture");
        Path downloaded = Files.writeString(temp.resolve("download.txt"), "remote fixture");
        node.setProviderType("WEBDAV");
        resolve(unrelated, "WEBDAV");
        StorageAdapter adapter = mock(StorageAdapter.class);
        when(adapters.getAdapter("WEBDAV")).thenReturn(adapter);
        when(adapter.downloadToSandbox(any(), any(), anyString())).thenReturn(downloaded);
        var response = controller.proxyFile("webdav://" + nodeId + "/file.txt", new org.springframework.mock.web.MockHttpServletRequest());
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().getFile().toPath()).isEqualTo(downloaded);
        verify(adapter).downloadToSandbox(eq(node), any(), anyString());
    }
}
