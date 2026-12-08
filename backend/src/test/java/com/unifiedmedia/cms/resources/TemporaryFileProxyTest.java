package com.unifiedmedia.cms.resources;

import com.unifiedmedia.cms.controller.VfsProxyController;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 真正写出 Resource 响应（包括多段 Range）后确认登记文件已释放，不只调用 Controller。 */
class TemporaryFileProxyTest {
    @TempDir Path temp;
    private MockMvc mvc;
    private Path downloaded;
    private final UUID nodeId = UUID.randomUUID();

    @BeforeEach void setup() {
        var resources = new FilesystemTemporaryFileService(temp.resolve("resources").toString());
        var completion = new RequestTemporaryFileCleanup(resources);
        var resolver = mock(VfsUriResolver.class);
        var nodes = mock(StorageNodeRepository.class);
        var adapter = mock(StorageAdapter.class);
        when(adapter.supports()).thenReturn("WEBDAV");
        when(resolver.resolve(anyString())).thenReturn(VfsFile.builder().storageNodeId(nodeId)
                .providerType("WEBDAV").remotePath("file.txt").fileName("file.txt").build());
        when(nodes.findById(nodeId)).thenReturn(Optional.of(StorageNode.builder().id(nodeId).providerType("WEBDAV").build()));
        when(adapter.downloadToSandbox(any(), any(), anyString())).thenAnswer(inv -> {
            downloaded = resources.createStagingFile();
            Files.writeString(downloaded, "abcdefghij");
            return downloaded;
        });
        var registry = new CaptureRegistry();
        completion.addInterceptors(registry);
        mvc = MockMvcBuilders.standaloneSetup(new VfsProxyController(resolver, nodes,
                        new StorageAdapterRegistry(List.of(adapter)), completion,
                        mock(com.unifiedmedia.cms.content.ManagedFileReadService.class),
                        mock(MediaLibraryDirectoryRepository.class), mock(AssetFileRepository.class),
                        mock(AssetAttachmentRepository.class)))
                .addInterceptors(registry.first()).build();
    }

    @Test void wholeResponseIsReadableBeforeCleanup() throws Exception {
        mvc.perform(get("/api/vfs/proxy").param("uri", "webdav://" + nodeId + "/file.txt"))
                .andExpect(status().isOk()).andExpect(content().string("abcdefghij"));
        assertThat(downloaded).doesNotExist();
    }

    @Test void rangeResponseRetainsTheFileThroughWriting() throws Exception {
        mvc.perform(get("/api/vfs/proxy").param("uri", "webdav://" + nodeId + "/file.txt")
                        .header("Range", "bytes=2-5"))
                .andExpect(status().isPartialContent()).andExpect(content().string("cdef"));
        assertThat(downloaded).doesNotExist();
    }

    @Test void multipleRangesDoNotDeleteFileAfterFirstRead() throws Exception {
        var response = mvc.perform(get("/api/vfs/proxy").param("uri", "webdav://" + nodeId + "/file.txt")
                        .header("Range", "bytes=0-2,7-9"))
                .andExpect(status().isPartialContent()).andReturn().getResponse();
        assertThat(response.getContentAsString()).contains("abc", "hij");
        assertThat(downloaded).doesNotExist();
    }

    @Test void rejectedRangeStillReleasesTheDownloadedFile() throws Exception {
        mvc.perform(get("/api/vfs/proxy").param("uri", "webdav://" + nodeId + "/file.txt")
                        .header("Range", "bytes=100-200"))
                .andExpect(status().isRequestedRangeNotSatisfiable());
        assertThat(downloaded).doesNotExist();
    }

    private static class CaptureRegistry extends InterceptorRegistry {
        HandlerInterceptor first() { return (HandlerInterceptor) getInterceptors().get(0); }
    }
}
