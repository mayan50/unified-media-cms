package com.unifiedmedia.cms.plugin;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SourceCookieDisclosureTest {
    final NodeDefaultSettingsService defaults=mock(NodeDefaultSettingsService.class);
    final PipelineSecretResolver secrets=mock(PipelineSecretResolver.class);
    final SourceCookieDisclosureService service=new SourceCookieDisclosureService(defaults,secrets);
    void supported(){when(defaults.view("source","Type")).thenReturn(new NodeDefaultSettingsService.View(List.of(),Map.of(),Set.of(),new NodeDefaultSettingsService.CookieState(true,true,false)));}
    @Test void wrongOwnerCannotResolveAnySecret() {
        when(defaults.view("wrong","Type")).thenThrow(new IllegalArgumentException());
        assertThrows(IllegalArgumentException.class,()->service.reveal("wrong","Type"));verifyNoInteractions(secrets);
    }
    @Test void disclosureClosesSecretWipesBytesAndNeverIncludesItInToString() {
        supported();var reference=Map.of("$secretRef","fixture");
        when(defaults.searchCookieReference("Type")).thenReturn(reference);
        var secret=mock(PipelineResolvedSecret.class);byte[] bytes="session=fixture-only".getBytes(StandardCharsets.UTF_8);
        when(secrets.resolveSensitiveValue(reference)).thenReturn(Optional.of(secret));when(secret.copyBytes()).thenReturn(bytes);
        var result=service.reveal("source","Type");
        assertEquals("session=fixture-only",result.value());assertFalse(result.toString().contains("fixture"));
        verify(secret).close();assertArrayEquals(new byte[bytes.length],bytes);
    }
    @Test void invalidUtf8IsRejectedWithoutSecretDataAndStillWipesBytes() {
        supported();when(defaults.searchCookieReference("Type")).thenReturn("reference");
        var secret=mock(PipelineResolvedSecret.class);byte[] bytes={(byte)0xff};
        when(secrets.resolveSensitiveValue("reference")).thenReturn(Optional.of(secret));when(secret.copyBytes()).thenReturn(bytes);
        assertThrows(PipelineSecretResolutionException.class,()->service.reveal("source","Type"));
        assertArrayEquals(new byte[1],bytes);verify(secret).close();
    }
    @Test void absentCookieDoesNotReadSecretsAndUnreadableReferenceDoesNotBecomeEmpty() {
        supported();assertEquals("",service.reveal("source","Type").value());verifyNoInteractions(secrets);
        when(defaults.searchCookieReference("Type")).thenReturn("missing");when(secrets.resolveSensitiveValue("missing")).thenReturn(Optional.empty());
        assertThrows(PipelineSecretResolutionException.class,()->service.reveal("source","Type"));
    }
    @Test void endpointRequiresExplicitPostAndNeverCachesResponse() throws Exception {
        var disclosure=mock(SourceCookieDisclosureService.class);
        when(disclosure.reveal("source","Type")).thenReturn(new SourceCookieDisclosureService.RevealedCookie("fixture"));
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new SourceCookieDisclosureController(disclosure)).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/plugins/source/nodes/Type/configuration/cookie/reveal"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isMethodNotAllowed());
        verifyNoInteractions(disclosure);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/plugins/source/nodes/Type/configuration/cookie/reveal"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control","no-store"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.value").value("fixture"));
    }
}
