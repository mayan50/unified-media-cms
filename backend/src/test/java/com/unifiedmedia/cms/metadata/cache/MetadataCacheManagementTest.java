package com.unifiedmedia.cms.metadata.cache;

import com.unifiedmedia.cms.controller.MetadataCacheController;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import org.junit.jupiter.api.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MetadataCacheManagementTest {
    private RedisMetadataLookupCache cache;
    private AppSettingRepository repository;
    private PlatformTransactionManager tx;
    private MetadataCacheSettingsService settings;
    private MockMvc mvc;
    @BeforeEach void setup() {
        cache=mock(RedisMetadataLookupCache.class);
        when(cache.policy()).thenReturn(new MetadataCachePolicy(true,86400));
        when(cache.status()).thenReturn("available");
        repository=mock(AppSettingRepository.class);
        when(repository.findBySettingKey("metadata_cache")).thenReturn(Optional.empty());
        tx=mock(PlatformTransactionManager.class);
        when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        settings=new MetadataCacheSettingsService(repository,new TransactionTemplate(tx),cache);
        mvc=MockMvcBuilders.standaloneSetup(new MetadataCacheController(cache,settings)).build();
    }
    @Test void savedPolicyOnlyAppliedAfterCommit() throws Exception {
        mvc.perform(put("/api/settings/cache/metadata").contentType("application/json")
                .content("{\"enabled\":false,\"ttlSeconds\":3600}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.policy.enabled").value(false));
        var order=inOrder(repository,tx,cache);
        order.verify(repository).saveAndFlush(any());order.verify(tx).commit(any());
        order.verify(cache).configure(new MetadataCachePolicy(false,3600));
    }
    @Test void failedCommitDoesNotChangeRuntimePolicy() {
        doThrow(new IllegalStateException("fixture DB failure")).when(tx).commit(any());
        assertThrows(IllegalStateException.class,()->settings.save(new MetadataCachePolicy(false,3600)));
        verify(cache,never()).configure(any());
    }
    @Test void incompleteSettingsAndClearScopeFailClosed() throws Exception {
        mvc.perform(put("/api/settings/cache/metadata").contentType("application/json").content("{\"enabled\":true}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/cache/metadata/clear").contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        verify(cache,never()).clear(any());
    }
    @Test void filteringBeforePaginationAndSafeSummaryOnly() throws Exception {
        long now=System.currentTimeMillis();
        when(cache.records()).thenReturn(List.of(
                new RedisMetadataLookupCache.CacheRecord("a".repeat(64),"jjwxc","search","青山",10,now,now+86400000),
                new RedisMetadataLookupCache.CacheRecord("b".repeat(64),"douban","detail","夜航",20,now,now+86400000)));
        mvc.perform(get("/api/cache/metadata").param("kind","detail").param("pageSize","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].label").value("夜航"))
                .andExpect(jsonPath("$.items[0].payload").doesNotExist());
    }
    @Test void sourceFacetComesFromRealRecords() throws Exception {
        long now=System.currentTimeMillis();
        when(cache.records()).thenReturn(List.of(
                new RedisMetadataLookupCache.CacheRecord("a".repeat(64),"jjwxc","search","青山",10,now,now+86400000),
                new RedisMetadataLookupCache.CacheRecord("b".repeat(64),"douban","detail","夜航",20,now,now+86400000)));
        mvc.perform(get("/api/cache/metadata"))
                .andExpect(jsonPath("$.sources").value(org.hamcrest.Matchers.contains("douban","jjwxc")));
    }
    @Test void clearAllScopedToFilteredSourceDoesNotTouchWholeNamespace() throws Exception {
        when(cache.clearSource("jjwxc")).thenReturn(new RedisMetadataLookupCache.Cleanup(2,0,0));
        mvc.perform(post("/api/cache/metadata/clear").contentType("application/json")
                .content("{\"all\":true,\"source\":\"jjwxc\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(2));
        verify(cache).clearSource("jjwxc");
        verify(cache,never()).clear(any());
    }
    @Test void clearAllWithoutSourceClearsWholeNamespace() throws Exception {
        when(cache.clear(null)).thenReturn(new RedisMetadataLookupCache.Cleanup(3,0,0));
        mvc.perform(post("/api/cache/metadata/clear").contentType("application/json").content("{\"all\":true}"))
                .andExpect(status().isOk());
        verify(cache).clear(null);
        verify(cache,never()).clearSource(any());
    }
    @Test void diagnosisDelegatesWithoutTriggeringLoad() throws Exception {
        var id="c".repeat(64);
        when(cache.diagnose(id)).thenReturn(new RedisMetadataLookupCache.Diagnosis(id,true,true,3600,"jjwxc","search","青山",10,1,2));
        mvc.perform(get("/api/cache/metadata/"+id+"/diagnosis"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.present").value(true))
                .andExpect(jsonPath("$.payloadSafe").value(true)).andExpect(jsonPath("$.ttlSeconds").value(3600));
        verify(cache).diagnose(id);
        verify(cache,never()).getOrLoad(any(),any(),any());
    }
    @Test void diagnosisUnavailableIsExplicit503() throws Exception {
        when(cache.status()).thenReturn("unavailable");
        mvc.perform(get("/api/cache/metadata/"+"d".repeat(64)+"/diagnosis"))
                .andExpect(status().isServiceUnavailable());
        verify(cache,never()).diagnose(any());
    }
    @Test void redisFailureIsExplicitNotFakeConnected() throws Exception {
        when(cache.status()).thenReturn("unavailable");
        mvc.perform(get("/api/cache/metadata"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.connectionStatus").value("unavailable"));
        verify(cache,never()).records();
        when(cache.clear(null)).thenThrow(new IllegalStateException("fixture internal connection"));
        mvc.perform(post("/api/cache/metadata/clear").contentType("application/json").content("{\"all\":true}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("fixture internal"))));
    }
}
