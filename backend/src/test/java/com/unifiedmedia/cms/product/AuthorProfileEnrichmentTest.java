package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.repository.BookWorkMetadataRepository;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthorProfileEnrichmentTest {
    final BookWorkMetadataRepository works=mock(BookWorkMetadataRepository.class);
    final Pf4jPluginManager plugins=mock(Pf4jPluginManager.class);
    final AuthorProfileProvider provider=mock(AuthorProfileProvider.class);
    final MetadataLookupCache cache=MetadataLookupCache.none();
    final ObjectMapper json=new ObjectMapper();
    final com.unifiedmedia.cms.content.AuthorProfileStore stored=mock(com.unifiedmedia.cms.content.AuthorProfileStore.class);
    final AuthorProfileEnrichment service=new AuthorProfileEnrichment(works,json,plugins,cache,stored,new com.unifiedmedia.cms.plugin.PluginRuntimeGate());
    Map<String,String> reference(){return Map.of("name","小林","source","jjwxc","sourceId","123","url","https://www.jjwxc.net/oneauthor.php?authorid=123");}
    Map<String,String> full(){var p=new LinkedHashMap<>(reference());p.put("biography","公开作者简介");return p;}
    BookMetadataPlugin.Result result(Object profiles){return new BookMetadataPlugin.Result(BookMetadataPlugin.Status.FOUND,Map.of("authorProfiles",FieldValue.of(profiles,Confidence.HIGH)),null,true,List.of(),null);}
    @Test void refreshedEmptyBiographyDoesNotReviveOldWorkSnapshotsOrRewriteSourceFreshness() throws Exception {
        var current=new LinkedHashMap<>(reference());current.put("profileVersion","verified-v1");
        when(stored.find("jjwxc","123")).thenReturn(Optional.of(current));
        var completed=service.complete("jjwxc",result(List.of(reference())),()->{});
        assertEquals(List.of(current),completed.fields().get("authorProfiles").value());
        verify(works,never()).findSavedAuthorProfiles(any(),any());verify(stored,never()).save(anyMap(),anyBoolean(),anyBoolean(),any());
    }
    @Test void savedBiographyIsReusedAcrossWorksWithoutProviderOrCacheEvenWhenRemoteCacheExpired() throws Exception {
        when(works.findSavedAuthorProfiles("jjwxc","123")).thenReturn(List.of(json.writeValueAsString(full())));
        var completed=service.complete("jjwxc",result(List.of(reference())),()->{});
        assertEquals(List.of(full()),completed.fields().get("authorProfiles").value());verifyNoInteractions(provider);
    }
    @Test void missingBiographyCallsOnlyMatchingProviderAndKeepsOptionalFailureNonFatal() {
        when(plugins.captureAuthorProfiles()).thenReturn(Map.of("jjwxc",new Pf4jPluginManager.AuthorCapability("jjwxc-scraper","1",provider)));when(provider.sourceId()).thenReturn("jjwxc");
        when(provider.lookupAuthor(eq("小林"),eq("123"),same(cache),any())).thenReturn(full());
        assertEquals(List.of(full()),service.complete("jjwxc",result(List.of(reference())),()->{}).fields().get("authorProfiles").value());
        verify(provider,times(1)).lookupAuthor(eq("小林"),eq("123"),same(cache),any());
        when(provider.lookupAuthor(any(),any(),any(),any())).thenThrow(new IllegalStateException());
        var failed=service.complete("jjwxc",result(List.of(reference())),()->{});assertTrue(failed.complete());assertTrue(failed.warnings().isEmpty());assertEquals(List.of(reference()),failed.fields().get("authorProfiles").value());
    }
    @Test void sourceAlreadyProvidedBiographyNeedsNoSeparateRequestAndWrongSavedIdentityIsNotReused() throws Exception {
        var wrong=new LinkedHashMap<>(full());wrong.put("name","同名干扰");
        when(works.findSavedAuthorProfiles("jjwxc","123")).thenReturn(List.of(json.writeValueAsString(wrong)));
        assertEquals(List.of(full()),service.complete("jjwxc",result(List.of(full())),()->{}).fields().get("authorProfiles").value());verifyNoInteractions(provider);
    }
    @Test void manualDraftUsesSameMissingOnlyPathAndDoesNotFetchWhileSearchingCandidates() throws Exception {
        var asset=new AssetDraft();asset.addCreator(CreatorRole.AUTHOR,"小林");var book=new BookDetailDraft();book.setExtraData(Map.of("authorProfiles",List.of(reference())));
        when(works.findSavedAuthorProfiles("jjwxc","123")).thenReturn(List.of(json.writeValueAsString(full())));
        service.completeDraft("jjwxc",asset,book,()->{});assertEquals(List.of(full()),book.getExtraData().get("authorProfiles"));verifyNoInteractions(provider);
        clearInvocations(works,plugins);asset.setAutomationLocked(true);service.completeDraft("jjwxc",asset,book,()->{});verifyNoInteractions(works,plugins);
    }
    @Test void noAuthorFactsOrUnmatchedWorkNeverTriggersLookupAndCancellationPropagates() {
        var absent=new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
        assertSame(absent,service.complete("jjwxc",absent,()->{}));verifyNoInteractions(works,plugins);
        assertThrows(CancellationException.class,()->service.complete("jjwxc",result(List.of(reference())),()->{throw new CancellationException();}));verifyNoInteractions(works,plugins);
    }
    @Test void providerCancellationIsNotDowngradedToOptionalAuthorFailure() {
        when(plugins.captureAuthorProfiles()).thenReturn(Map.of("jjwxc",new Pf4jPluginManager.AuthorCapability("jjwxc-scraper","1",provider)));when(provider.sourceId()).thenReturn("jjwxc");
        when(provider.lookupAuthor(any(),any(),any(),any())).thenThrow(new CancellationException());
        assertThrows(CancellationException.class,()->service.complete("jjwxc",result(List.of(reference())),()->{}));
    }
    @Test void newContractFillsAdditionalFactsAndMissingBiographyRemainsEligible() throws Exception {
        when(plugins.captureAuthorProfiles()).thenReturn(Map.of("jjwxc",new Pf4jPluginManager.AuthorCapability("jjwxc-scraper","1",provider)));when(provider.sourceId()).thenReturn("jjwxc");when(provider.profileVersion()).thenReturn("jjwxc-author-3");
        var old=new LinkedHashMap<>(full());old.put("profileVersion","jjwxc-author-2");
        when(works.findSavedAuthorProfiles("jjwxc","123")).thenReturn(List.of(json.writeValueAsString(old)));
        var fetched=new LinkedHashMap<>(reference());fetched.put("columnName","山海间");fetched.put("profileVersion","jjwxc-author-3");fetched.put("avatarUrl","https://static.jjwxc.net/author/default.png");
        when(provider.lookupAuthor(any(),any(),any(),any())).thenReturn(fetched);
        var expected=new LinkedHashMap<>(full());expected.putAll(fetched);
        assertEquals(List.of(expected),service.complete("jjwxc",result(List.of(reference())),()->{}).fields().get("authorProfiles").value());
        // A previous empty result must not permanently suppress missing-biography enrichment.
        when(works.findSavedAuthorProfiles("jjwxc","123")).thenReturn(List.of(json.writeValueAsString(fetched)));
        var later=new LinkedHashMap<>(fetched);later.put("biography","后来补充的作者简介");
        when(provider.lookupAuthor(any(),any(),any(),any())).thenReturn(later);
        assertEquals(List.of(later),service.complete("jjwxc",result(List.of(reference())),()->{}).fields().get("authorProfiles").value());
        verify(provider,times(2)).lookupAuthor(any(),any(),any(),any());
    }
}
