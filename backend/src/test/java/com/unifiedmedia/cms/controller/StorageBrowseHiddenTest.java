package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.service.StorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageBrowseHiddenTest {
    @TempDir Path root;
    final UUID node=UUID.randomUUID();
    final StorageService storage=mock(StorageService.class);
    final StorageNodeController controller=new StorageNodeController(storage);

    @Test void completeLocalListingLabelsHiddenDirectoriesFilesAndAliasesWithoutFiltering() throws Exception {
        var ordinary=Files.createDirectory(root.resolve("books"));
        var hidden=Files.createDirectory(root.resolve(".settings"));
        var hiddenFile=Files.writeString(root.resolve(".book.txt"),"test");
        Files.createSymbolicLink(root.resolve(".alias"),ordinary);
        when(storage.getNode(node)).thenReturn(StorageNode.builder().id(node).providerType("LOCAL").build());
        when(storage.browseNode(node,root.toString())).thenReturn(List.of(
                entry("books",ordinary,true),entry(".settings",hidden,true),entry(".book.txt",hiddenFile,false),entry(".alias",ordinary,true)));
        var rows=controller.browse(node,root.toString()).getBody();
        assertThat(rows).hasSize(4);
        assertThat(rows.stream().filter(row->Boolean.TRUE.equals(row.get("hidden"))).map(row->row.get("name")))
                .containsExactlyInAnyOrder(".settings",".book.txt",".alias");
        assertThat(rows.stream().filter(row->row.get("name").equals(".alias")).findFirst().orElseThrow())
                .containsEntry("sourcePath",root.resolve(".alias").toString());
    }

    @Test void remoteDotEntriesUseNamesWithoutProbingLocalFilesystem() {
        when(storage.getNode(node)).thenReturn(StorageNode.builder().id(node).providerType("WEBDAV").build());
        when(storage.browseNode(node,"/books")).thenReturn(List.of(entry(".hidden",Path.of("/books/.hidden"),true),entry("普通目录",Path.of("/books/普通目录"),true)));
        var rows=controller.browse(node,"/books").getBody();
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("hidden",true).doesNotContainKey("sourcePath");
        assertThat(rows.get(1)).containsEntry("hidden",false);
    }


    @Test void locationResponseKeepsNamesSeparateFromIdsAndOriginalArrayApiStillWorks()throws Exception{
        when(storage.getNode(node)).thenReturn(StorageNode.builder().id(node).providerType("CLOUD115").build());
        when(storage.browseNode(node,"/111")).thenReturn(List.of());
        when(storage.directoryBreadcrumbs(node,"/111")).thenReturn(List.of(new com.unifiedmedia.cms.pipeline.core.StorageAdapter.DirectoryBreadcrumb("/111","同名目录")));
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/storage-nodes/"+node+"/browse").param("path","/111").param("location","true"))
           .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
           .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.entries").isEmpty())
           .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.breadcrumbs[0].path").value("/111"))
           .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.breadcrumbs[0].name").value("同名目录"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/storage-nodes/"+node+"/browse").param("path","/111"))
           .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$").isArray());
    }

    private VfsFile entry(String name,Path path,boolean directory){return VfsFile.builder().fileName(name).remotePath(path.toString()).isDirectory(directory).build();}

    @Test void directoryTooLargeSurfacesNoticeWithBreadcrumbsAndLegacyEmptyListing()throws Exception{
        var tooLarge=new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.DIRECTORY_TOO_LARGE,
                "115 目录约有 57342 项，超过单次浏览上限 10000，未加载文件列表");
        when(storage.getNode(node)).thenReturn(StorageNode.builder().id(node).providerType("CLOUD115").build());
        when(storage.browseNode(node,"/大目录")).thenThrow(tooLarge);
        when(storage.directoryBreadcrumbs(node,"/大目录")).thenReturn(List.of(new com.unifiedmedia.cms.pipeline.core.StorageAdapter.DirectoryBreadcrumb("/大目录","大目录")));
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/storage-nodes/"+node+"/browse")
                        .param("path","/大目录").param("location","true"))
           .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
           .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.entries").isEmpty())
           .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.notice").value("115 目录约有 57342 项，超过单次浏览上限 10000，未加载文件列表"))
           .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.breadcrumbs[0].name").value("大目录"));
        assertThat(controller.browse(node,"/大目录").getBody()).isEmpty();
    }

    @Test void otherStorageFailuresStillPropagateFromBrowse()throws Exception{
        when(storage.browseNode(node,"/普通目录")).thenThrow(new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.NOT_FOUND));
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new com.unifiedmedia.cms.exception.GlobalExceptionHandler()).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/storage-nodes/"+node+"/browse")
                        .param("path","/普通目录").param("location","true"))
           .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
    }
}
