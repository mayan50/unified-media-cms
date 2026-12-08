package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SourceSearchServiceTest {
    @Test void draftSearchUsesCurrentConfigurationWithoutSavingAndWipesCredentials(){
        when(provider.getConfigurationNodeTypeId()).thenReturn("DoubanScraperNode");
        var draft=new NodeDefaultSettingsController.ConfigurationUpdate(Map.of(),null,Map.of());byte[] bytes={1,2,3};
        when(defaults.borrowDraft("douban-scraper","DoubanScraperNode",draft.values(),null,Map.of())).thenReturn(new PluginCallConfiguration(Map.of(),Map.of("cookie",bytes)));
        when(provider.search(request,bytes)).thenReturn(List.of());
        assertTrue(service.search(provider,request,"douban-scraper",draft).isEmpty());
        verify(provider).search(request,bytes);assertArrayEquals(new byte[3],bytes);
        verify(defaults,never()).saveConfiguration(anyString(),anyString(),anyMap(),any(),anyMap());verifyNoInteractions(resolver);
    }
    @Test void failedDraftSearchStillWipesCredentialsAndWrongOwnershipNeverCallsProvider(){
        when(provider.getConfigurationNodeTypeId()).thenReturn("DoubanScraperNode");var draft=new NodeDefaultSettingsController.ConfigurationUpdate(Map.of(),null);byte[] bytes={1,2,3};
        when(defaults.borrowDraft("douban-scraper","DoubanScraperNode",Map.of(),null,null)).thenReturn(new PluginCallConfiguration(Map.of(),Map.of("cookie",bytes)));
        when(provider.search(request,bytes)).thenThrow(new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT));
        assertThrows(MetadataSourceException.class,()->service.search(provider,request,"douban-scraper",draft));assertArrayEquals(new byte[3],bytes);
        when(defaults.borrowDraft("wrong-owner","DoubanScraperNode",Map.of(),null,null)).thenThrow(new IllegalArgumentException("插件归属不一致"));
        assertThrows(IllegalArgumentException.class,()->service.search(provider,request,"wrong-owner",draft));verify(provider,times(1)).search(any(),any());
    }
    @Test void explicitlyInvalidCookieDoesNotGetMaskedByAnonymousSearchAndIsWiped(){
        var draft=new NodeDefaultSettingsController.ConfigurationUpdate(Map.of(),null,Map.of());
        byte[] borrowed={1,2,3};when(provider.getConfigurationNodeTypeId()).thenReturn("DoubanScraperNode");
        when(defaults.borrowDraft("douban-scraper","DoubanScraperNode",draft.values(),null,Map.of())).thenReturn(new PluginCallConfiguration(Map.of(),Map.of("cookie",borrowed)));
        when(provider.checkCookie(borrowed)).thenReturn(ScraperSearchProvider.CookieStatus.INVALID);
        assertEquals(ScraperSearchProvider.CookieStatus.INVALID,service.checkConnectivity(provider,"douban-scraper",draft));
        verify(provider,never()).checkConfiguredConnectivity(any());assertArrayEquals(new byte[3],borrowed);
    }
    @Test void draftCheckUsesBorrowedDraftAndWipesItOnFailure(){
        var draft=new NodeDefaultSettingsController.ConfigurationUpdate(Map.of(),null,Map.of());
        byte[] borrowed=new byte[]{1,2,3};when(provider.getConfigurationNodeTypeId()).thenReturn("DoubanScraperNode");
        when(defaults.borrowDraft("douban-scraper","DoubanScraperNode",draft.values(),null,Map.of())).thenReturn(new com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration(Map.of(),Map.of("cookie",borrowed)));
        doThrow(new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED)).when(provider).checkConnectivity(borrowed);
        assertThrows(MetadataSourceException.class,()->service.checkConnectivity(provider,"douban-scraper",draft));
        assertArrayEquals(new byte[3],borrowed);verify(defaults,never()).effective(anyString(),anyMap());verifyNoInteractions(resolver);
    }
    @Test void loginProbeBorrowsTheSameCookieThenErasesAndClosesIt() {
        var reference=Map.of("$secretRef","fixture");configured(reference);
        var secret=mock(PipelineResolvedSecret.class);byte[] bytes={1,2,3};
        when(resolver.resolveSensitiveValue(reference)).thenReturn(Optional.of(secret));
        when(secret.copyBytes()).thenReturn(bytes);
        when(provider.checkCookie(bytes)).thenAnswer(call->{assertSame(bytes,call.getArgument(0));return ScraperSearchProvider.CookieStatus.VALID;});
        assertEquals(ScraperSearchProvider.CookieStatus.VALID,service.checkConnectivity(provider));
        verify(provider).checkConnectivity(bytes);verify(provider).checkCookie(bytes);
        verify(secret).close();assertArrayEquals(new byte[3],bytes);
    }
    @Test void credentialOnlyProviderCannotSearchOrProbeAnonymously() {
        when(provider.requiresCookie()).thenReturn(true);
        when(resolver.resolveSensitiveValue(null)).thenReturn(Optional.empty());
        var request=new ScraperSearchRequest();
        var failure=assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,()->service.search(provider,request));
        assertEquals(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.AUTHENTICATION,failure.getReason());
        assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,()->service.checkConnectivity(provider));
        verify(provider,never()).search(any(),any());verify(provider,never()).checkConnectivity(any());
    }
    @Test void connectivityUsesSavedCredentialAndClosesItEvenOnFailure() {
        var reference=Map.of("$secretRef","fixture");configured(reference);
        var secret=mock(PipelineResolvedSecret.class);byte[] bytes={1,2,3};
        when(resolver.resolveSensitiveValue(reference)).thenReturn(Optional.of(secret));
        when(secret.copyBytes()).thenReturn(bytes);
        doAnswer(call->{assertSame(bytes,call.getArgument(0));throw new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED);})
                .when(provider).checkConnectivity(any());
        assertThrows(MetadataSourceException.class,()->service.checkConnectivity(provider));
        verify(secret).close();assertArrayEquals(new byte[3],bytes);verify(provider,never()).search(any(),any());
    }
    private final NodeDefaultSettingsService defaults=mock(NodeDefaultSettingsService.class);
    private final PipelineSecretResolver resolver=mock(PipelineSecretResolver.class);
    private final ScraperSearchProvider provider=mock(ScraperSearchProvider.class);
    SourceSearchServiceTest(){when(provider.getSource()).thenReturn("douban");registry.register(provider);clearInvocations(provider);doCallRealMethod().when(provider).searchConfigured(any(),any());doCallRealMethod().when(provider).checkConfiguredConnectivity(any());}
    private final SearchProviderRegistry registry=new SearchProviderRegistry();
    private final SourceSearchService service=new SourceSearchService(defaults,resolver,new PluginRuntimeGate(),registry);
    private final ScraperSearchRequest request=ScraperSearchRequest.builder().title("测试书").build();

    private void configured(Object reference) {
        when(provider.getConfigurationNodeTypeId()).thenReturn("DoubanScraperNode");
        configuration(reference);
    }

    private void configuration(Object reference){
        when(defaults.specification("DoubanScraperNode")).thenReturn(new PluginConfigurationSpec(List.of(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.secret("cookie","Cookie")),Set.of()));
        when(defaults.effective("DoubanScraperNode",Map.of())).thenReturn(reference==null?Map.of():Map.of("cookie",reference));
    }

    @Test void anonymousSearchDoesNotInventCredentials() {
        configured(null);when(resolver.resolveSensitiveValue(null)).thenReturn(Optional.empty());
        when(provider.search(request,null)).thenReturn(List.of());
        assertTrue(service.search(provider,request).isEmpty());
        verify(provider).search(request,null);
    }

    @Test void configurationCheckResolvesAndClosesCredentialWithoutSearching() {
        var reference=Map.of("$secretRef","fixture");
        configuration(reference);
        var secret=mock(PipelineResolvedSecret.class);byte[] bytes={1,2,3};
        when(resolver.resolveSensitiveValue(reference)).thenReturn(Optional.of(secret));
        when(secret.copyBytes()).thenReturn(bytes);
        service.checkConfiguration("DoubanScraperNode");
        verify(secret).close();assertArrayEquals(new byte[3],bytes);verifyNoInteractions(provider);
    }

    @Test void everySearchReadsCurrentDefaultAndClosesAndWipesBorrowedBytes() {
        var first=Map.of("$secretRef","first-fixture");var second=Map.of("$secretRef","second-fixture");
        configured(first);
        when(defaults.effective("DoubanScraperNode",Map.of())).thenReturn(Map.of("cookie",first),Map.of("cookie",first),Map.of("cookie",second),Map.of());
        var secret=mock(PipelineResolvedSecret.class);
        when(resolver.resolveSensitiveValue(first)).thenReturn(Optional.of(secret));
        when(resolver.resolveSensitiveValue(second)).thenReturn(Optional.of(secret));
        when(resolver.resolveSensitiveValue(null)).thenReturn(Optional.empty());
        var borrowed=new ArrayList<byte[]>();
        when(secret.copyBytes()).thenAnswer(call->"session=fixture".getBytes(StandardCharsets.UTF_8));
        when(provider.search(eq(request),any())).thenAnswer(call->{
            byte[] bytes=call.getArgument(1);
            if(bytes!=null) {assertEquals("session=fixture",new String(bytes,StandardCharsets.UTF_8));borrowed.add(bytes);}
            return List.of();
        });
        for(int i=0;i<4;i++) service.search(provider,request); // initial / KEEP / REPLACE / CLEAR
        verify(resolver,times(2)).resolveSensitiveValue(first);verify(resolver).resolveSensitiveValue(second);
        verify(provider).search(request,null);verify(secret,times(3)).close();
        for(byte[] bytes:borrowed) assertArrayEquals(new byte[bytes.length],bytes);
    }

    @Test void providerFailureStillClosesAndWipes() {
        configured(Map.of("$secretRef","fixture"));var secret=mock(PipelineResolvedSecret.class);
        var bytes="session=fixture".getBytes(StandardCharsets.UTF_8);
        when(resolver.resolveSensitiveValue(any())).thenReturn(Optional.of(secret));when(secret.copyBytes()).thenReturn(bytes);
        when(provider.search(request,bytes)).thenThrow(new MetadataSourceException(MetadataSourceException.Reason.TIMEOUT));
        assertThrows(MetadataSourceException.class,()->service.search(provider,request));
        assertArrayEquals(new byte[bytes.length],bytes);verify(secret).close();
    }

    @Test void invalidReferenceNeverFallsBackToAnonymous() {
        configured(null);when(defaults.effective("DoubanScraperNode",Map.of())).thenThrow(new IllegalStateException("来源配置不可读取"));
        assertThrows(IllegalStateException.class,()->service.search(provider,request));
        verifyNoInteractions(resolver);verify(provider,never()).search(any(),any());
    }

    @Test void missingSecretNeverCallsProvider() {
        configured(Map.of("$secretRef","fixture"));when(resolver.resolveSensitiveValue(any())).thenReturn(Optional.empty());
        assertThrows(PipelineSecretResolutionException.class,()->service.search(provider,request));
        verify(provider,never()).search(any(),any());
    }

    @Test void emptySecretIsRejectedAndClosed() {
        configured(Map.of("$secretRef","fixture"));var secret=mock(PipelineResolvedSecret.class);
        when(resolver.resolveSensitiveValue(any())).thenReturn(Optional.of(secret));when(secret.copyBytes()).thenReturn(new byte[0]);
        assertThrows(PipelineSecretResolutionException.class,()->service.search(provider,request));
        verify(secret).close();verify(provider,never()).search(any(),any());
    }
}
