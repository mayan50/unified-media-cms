package com.unifiedmedia.cms.resources;

import com.unifiedmedia.cms.controller.FileCacheController;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.pipeline.spi.FileContentCache.ContentIdentity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class FileCacheManagementTest {
    @TempDir Path temp;
    private FilesystemTemporaryFileService files;
    private AppSettingRepository repository;
    private PlatformTransactionManager manager;
    private FileCacheSettingsService settings;
    private MockMvc mvc;
    @BeforeEach void setup() {
        files = new FilesystemTemporaryFileService(temp.resolve("resources").toString());
        repository = mock(AppSettingRepository.class); when(repository.findBySettingKey("file_cache")).thenReturn(Optional.empty());
        manager = mock(PlatformTransactionManager.class); when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        settings = new FileCacheSettingsService(repository, new TransactionTemplate(manager), files);
        mvc = MockMvcBuilders.standaloneSetup(new FileCacheController(files, settings)).build();
    }
    private Path cache(int id) {
        return files.acquire(new ContentIdentity(String.format("%064x", id), "book" + id + ".txt"),
                path -> Files.writeString(path, "book"));
    }
    @Test void managementSearchPaginationAndJsonAreSafeWithoutExternalQueries() throws Exception {
        files.releaseFile(cache(1)); files.releaseFile(cache(2));
        var response = mvc.perform(get("/api/cache/files").param("search", "book2").param("pageSize", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].displayName").value("book2.txt")).andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain(temp.toString(), "opaqueKey", "cacheKey", "contentHash", ".tmp");
        mvc.perform(get("/api/cache/files").param("page", "2147483647"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get("/api/cache/files").param("pageSize", "101")).andExpect(status().isBadRequest());
    }
    @Test void clearApiProtectsActiveFileAndAcceptsExplicitAllOnly() throws Exception {
        Path file = cache(1);
        mvc.perform(post("/api/cache/files/clear").contentType("application/json").content("{\"all\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ignored").value(1));
        assertThat(file).exists(); files.releaseFile(file);
        assertThat(files.cacheRecords()).isEmpty();
        mvc.perform(post("/api/cache/files/clear").contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
    }
    @Test void settingsWriteCommitsBeforeChangingRuntimePolicy() throws Exception {
        mvc.perform(put("/api/settings/cache/files").contentType("application/json")
                .content("{\"enabled\":false,\"maxBytes\":100,\"weeklyCleanupEnabled\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));
        assertThat(files.policy()).isEqualTo(new FileCachePolicy(false, 100, false));
        verify(repository).saveAndFlush(any(AppSetting.class)); verify(manager).commit(any());
    }
    @Test void failedCommitCannotChangePolicyOrClearFiles() {
        files.releaseFile(cache(1));
        doThrow(new IllegalStateException("fixture DB unavailable")).when(manager).commit(any());
        assertThatThrownBy(() -> settings.save(new FileCachePolicy(false, 100, false))).isInstanceOf(IllegalStateException.class);
        assertThat(files.policy()).isEqualTo(FileCachePolicy.defaults()); assertThat(files.cacheRecords()).hasSize(1);
    }
    @Test void missingSettingsFieldsCannotSilentlyDisableDefaults() throws Exception {
        mvc.perform(put("/api/settings/cache/files").contentType("application/json").content("{\"maxBytes\":100}"))
                .andExpect(status().isBadRequest()); verify(repository, never()).saveAndFlush(any());
        assertThat(files.policy()).isEqualTo(FileCachePolicy.defaults());
    }
    @Test void weeklyCleanupAndRestartUseSameServiceAndKeepRecoveryWorkspace() throws Exception {
        UUID failed = UUID.randomUUID(), complete = UUID.randomUUID();
        Path retry = files.createWorkspaceFile(failed, "retry.epub"), done = files.createWorkspaceFile(complete, "done.epub");
        files.releaseFile(cache(1));
        files = new FilesystemTemporaryFileService(temp.resolve("resources").toString());
        settings = new FileCacheSettingsService(repository, new TransactionTemplate(manager), files);
        PipelineTaskRepository tasks = mock(PipelineTaskRepository.class);
        when(tasks.findStatusById(failed)).thenReturn(Optional.of("FAILED"));
        when(tasks.findStatusById(complete)).thenReturn(Optional.of("SUCCESS"));
        var lifecycle = new ResourceCacheLifecycle(files, settings, tasks, new LocalWriteStagingService(temp.resolve("resources").toString()), mock(com.unifiedmedia.cms.library.store.LibraryMetadataCacheMaintenance.class));
        lifecycle.recoverAfterTaskRecovery(); assertThat(retry).exists(); assertThat(done).doesNotExist();
        assertThat(files.cacheRecords()).hasSize(1);
        lifecycle.cleanWeekly(); assertThat(files.cacheRecords()).isEmpty(); assertThat(retry).exists();
    }
    @Test void disablingWeeklyCleanupDoesNotClearValidCache() {
        files.releaseFile(cache(1)); files.configure(new FileCachePolicy(true, 100, false));
        var writes=mock(LocalWriteStagingService.class);
        new ResourceCacheLifecycle(files, settings, mock(PipelineTaskRepository.class), writes, mock(com.unifiedmedia.cms.library.store.LibraryMetadataCacheMaintenance.class)).cleanWeekly();
        assertThat(files.cacheRecords()).hasSize(1);
        verifyNoInteractions(writes);
    }
    @Test void weeklyLifecycleReclaimsRegisteredInterruptedLocalWrite() throws Exception {
        Path output=Files.createDirectory(temp.resolve("output"));
        var interrupted=new LocalWriteStagingService(temp.resolve("resources").toString());
        var staged=interrupted.create(output); Files.writeString(staged.path(),"partial"); interrupted.close();
        try(var writes=new LocalWriteStagingService(temp.resolve("resources").toString())) {
            new ResourceCacheLifecycle(files,settings,mock(PipelineTaskRepository.class),writes,mock(com.unifiedmedia.cms.library.store.LibraryMetadataCacheMaintenance.class)).cleanWeekly();
        }
        assertThat(staged.path()).doesNotExist();
    }
    @Test void filterAndSortApplyBeforePagingAndSummaryIsGlobal() throws Exception {
        files.releaseFile(cache(2)); Path active = cache(1);
        mvc.perform(get("/api/cache/files").param("status", "available").param("pageSize", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].displayName").value("book2.txt"))
                .andExpect(jsonPath("$.summary.count").value(2)).andExpect(jsonPath("$.summary.inUse").value(1));
        mvc.perform(get("/api/cache/files").param("sort", "name").param("pageSize", "1"))
                .andExpect(jsonPath("$.items[0].displayName").value("book1.txt"));
        files.clearCache(Set.of(files.cacheRecords().stream().filter(r -> r.inUse()).findFirst().orElseThrow().id()));
        mvc.perform(get("/api/cache/files").param("status", "pending"))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.summary.pending").value(1));
        files.releaseFile(active);
        mvc.perform(get("/api/cache/files").param("sort", "sql")) .andExpect(status().isBadRequest());
        mvc.perform(get("/api/cache/files").param("status", "unknown")) .andExpect(status().isBadRequest());
    }
}
