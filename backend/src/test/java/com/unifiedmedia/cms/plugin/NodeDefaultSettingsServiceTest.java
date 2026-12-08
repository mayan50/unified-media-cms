package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import com.unifiedmedia.cms.service.SettingsService;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NodeDefaultSettingsServiceTest {
    @Test void directImageConfigurationAndValidationDoNotRequireOldNode() {
        var image=mock(com.unifiedmedia.cms.organizer.spi.BookImagePlugin.class);
        var schema=new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(
                List.of(ConfigFieldDef.select("theme","样式","navy",List.of("navy","cream"))),Set.of());
        var declaration=new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("ImageSettings",schema);
        when(image.settings()).thenReturn(declaration);
        when(plugins.captureBookImages()).thenReturn(Map.of("image",new Pf4jPluginManager.ImageCapability("image-plugin","1",image)));
        when(plugins.captureBookSettings()).thenReturn(Map.of("ImageSettings",new Pf4jPluginManager.SettingsCapability("image-plugin","1",declaration)));
        when(repository.findBySettingKey(anyString())).thenReturn(Optional.empty());
        assertEquals("navy",service.view("image-plugin","ImageSettings").values().get("theme"));
        var frozen=service.freezeBook("ImageSettings",Map.of("theme","cream"));
        assertEquals("cream",frozen.values().get("theme"));
        verify(image).validateConfiguration(Map.of("theme","cream"));
        doThrow(new IllegalArgumentException("invalid fixture style")).when(image).validateConfiguration(Map.of("theme","navy"));
        assertThrows(IllegalArgumentException.class,()->service.save("image-plugin","ImageSettings",Map.of("theme","navy")));
        verifyNoInteractions(settings,secrets);
    }
    @Test void stoppedImageRejectsConfiguration() {
        assertThrows(IllegalArgumentException.class,()->service.view("image-plugin","ImageSettings"));
        verifyNoInteractions(repository,settings,secrets);
    }
    private void directSource() {
        var source=mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class);
        when(source.declaration()).thenReturn(new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Declaration(
                "DirectSource","直接来源",true,new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(
                ConfigFieldDef.sourcePriority(),ConfigFieldDef.secret("cookie","Cookie"),
                ConfigFieldDef.text("externalId","本次作品ID","")),Set.of()),Set.of("externalId")));
        var configuration=new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("DirectSource",source.declaration().globalConfiguration());
        when(plugins.captureBookSettings()).thenReturn(Map.of("DirectSource",new Pf4jPluginManager.SettingsCapability("direct-plugin","1",configuration)));
        when(repository.findBySettingKey(anyString())).thenReturn(Optional.empty());
    }
    @Test void directSourceSettingsWorkWithoutAnyNodeAndExcludeTaskInputs() {
        directSource();var row=new AppSetting();row.setSettingValue("{\"sourcePriority\":7}");
        when(repository.findBySettingKey("plugin.node.DirectSource")).thenReturn(Optional.of(row));
        var view=service.view("direct-plugin","DirectSource");
        assertEquals(Map.of("sourcePriority",7),view.values());assertTrue(view.cookie().supported());
        assertEquals(Map.of("sourcePriority",7),service.effective("DirectSource",Map.of()));
        for(String key:List.of("externalId","cookie","undeclared"))
            assertThrows(IllegalArgumentException.class,()->service.validateProductOverrides("DirectSource",Map.of(key,"value")));
        assertThrows(IllegalArgumentException.class,()->service.view("wrong-plugin","DirectSource"));
        service.save("direct-plugin","DirectSource",Map.of("sourcePriority",3));
        verify(settings).saveSetting("plugin.node.DirectSource",Map.of("sourcePriority",3));
    }
    @Test void stoppedDirectSourceRejectsConfiguration() {
        assertThrows(IllegalArgumentException.class,()->service.view("direct-plugin","DirectSource"));
        assertThrows(IllegalArgumentException.class,()->service.effective("DirectSource",Map.of()));
        verifyNoInteractions(repository,settings,secrets);
    }
    @Test void directFreezeCapturesVersionValuesAndReferencesWithoutNodesOrSecretResolution() throws Exception {
        directSource();var row=new AppSetting();row.setSettingValue("{\"sourcePriority\":7}");
        when(repository.findBySettingKey("plugin.node.DirectSource")).thenReturn(Optional.of(row));
        var reference=Map.<String,Object>of("$secretRef","managed:"+UUID.randomUUID());
        var secretRow=new AppSetting();secretRow.setSettingValue(new ObjectMapper().writeValueAsString(Map.of("cookie",reference)));
        when(repository.findBySettingKey("plugin.node.DirectSource.secrets")).thenReturn(Optional.of(secretRow));
        var validator=mock(com.unifiedmedia.cms.security.resolve.SecretConfigReferenceValidator.class);
        when(validator.validate(reference)).thenReturn(SecretRef.fromMap(reference));
        var subject=new NodeDefaultSettingsService(plugins,repository,settings,new ObjectMapper(),secrets,validator,mock(com.unifiedmedia.cms.ai.AiPluginModelBindings.class));
        var frozen=subject.freezeBook("DirectSource",Map.of("sourcePriority",12));
        assertEquals("direct-plugin",frozen.pluginId());assertEquals("1",frozen.version());
        assertEquals(Map.of("sourcePriority",12),frozen.values());assertEquals(reference,frozen.credentials().get("cookie"));
        row.setSettingValue("{\"sourcePriority\":2}");secretRow.setSettingValue("{}");
        assertEquals(12,frozen.values().get("sourcePriority"));assertEquals(reference,frozen.credentials().get("cookie"));
        assertThrows(UnsupportedOperationException.class,()->frozen.credentials().get("cookie").clear());
        assertThrows(UnsupportedOperationException.class,()->frozen.values().clear());
        var mapper=new ObjectMapper();
        assertEquals(frozen,mapper.readValue(mapper.writeValueAsString(frozen),NodeDefaultSettingsService.FrozenBookSettings.class));
        assertFalse(frozen.toString().contains("managed:"));
        verifyNoInteractions(settings,secrets);
    }
    @Test void directFreezeRejectsGraphOptionsCredentialsAndMissingPlugins() {
        directSource();
        for(String key:List.of("executionPolicy","cookie","externalId","unknown"))
            assertThrows(IllegalArgumentException.class,()->service.freezeBook("DirectSource",Map.of(key,"private-value")));
        when(plugins.captureBookSettings()).thenReturn(Map.of());
        assertThrows(IllegalArgumentException.class,()->service.freezeBook("DirectSource",Map.of()));
        verifyNoInteractions(settings,secrets);
    }
    @Test void unavailableCapabilityDoesNotReviveLegacySettings() {
        when(repository.findBySettingKey(anyString())).thenReturn(Optional.empty());
        assertThrows(IllegalArgumentException.class,()->service.view("scoped-plugin","ScopedNode"));
        verifyNoInteractions(repository,settings,secrets);
    }
    @Test void draftCheckBorrowsOnlyDeclaredInputWithoutPersistingIt(){
        source();when(repository.findBySettingKey(anyString())).thenReturn(Optional.empty());
        var support=new PluginConfigurationSupport(secrets,mock(com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver.class),mock(com.unifiedmedia.cms.security.resolve.SecretConfigReferenceValidator.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"callConfigurations",support);
        byte[] borrowed;
        try(var configuration=service.borrowDraft("douban-scraper","DoubanScraperNode",Map.of("sourcePriority",3),new com.unifiedmedia.cms.security.resolve.SecretFieldUpdate(com.unifiedmedia.cms.security.resolve.SecretUpdateAction.REPLACE,"session=temporary-fixture"),Map.of())){
            assertEquals(3,configuration.values().get("sourcePriority"));borrowed=configuration.secret("cookie");assertNotNull(borrowed);
        }
        assertArrayEquals(new byte[borrowed.length],borrowed);verifyNoInteractions(settings,secrets);
        assertThrows(IllegalArgumentException.class,()->service.borrowDraft("wrong","DoubanScraperNode",Map.of(),null,Map.of()));
        assertThrows(IllegalArgumentException.class,()->service.borrowDraft("douban-scraper","DoubanScraperNode",Map.of("undeclared","value"),null,Map.of()));
    }
    @Test void modelAndCompletenessFieldsAreDeclaredTypedValuesNotFreeText(){
        directSettings("AnalysisNode","third-party-analysis",List.of(ConfigFieldDef.aiModel("model","使用的模型"),ConfigFieldDef.multiSelect("requiredFields","检查字段","summary,tags",List.of("summary","tags","categories"))));
        when(repository.findBySettingKey(anyString())).thenReturn(Optional.empty());
        assertEquals(List.of("summary","tags"),service.effective("AnalysisNode",Map.of()).get("requiredFields"));
        String ref=UUID.randomUUID()+"/model";
        assertEquals(Map.of("model",ref,"requiredFields",List.of("categories")),service.validateProductOverrides("AnalysisNode",Map.of("model",ref,"requiredFields",List.of("categories"))));
        for(var values:List.of(Map.<String,Object>of("model","secret-key"),Map.<String,Object>of("requiredFields","tags"),Map.<String,Object>of("requiredFields",List.of("tags","tags")),Map.<String,Object>of("requiredFields",List.of("unknown"))))
            assertThrows(IllegalArgumentException.class,()->service.validateProductOverrides("AnalysisNode",values));
    }
    @Test void thirdPartyDefaultsAndCookieUseDeclaredSchemaAndActualOwnerWithoutProviderAllowlist() {
        directSettings("ExtraSourceNode","extra-plugin",List.of(ConfigFieldDef.text("region","区域","cn"),ConfigFieldDef.secret("cookie","Cookie")));
        when(repository.findBySettingKey(anyString())).thenReturn(Optional.empty());
        assertEquals("cn",service.view("extra-plugin","ExtraSourceNode").values().get("region"));
        assertTrue(service.view("extra-plugin","ExtraSourceNode").cookie().supported());
        assertEquals(Map.of("region","eu"),service.validateProductOverrides("ExtraSourceNode",Map.of("region","eu")));
        service.save("extra-plugin","ExtraSourceNode",Map.of("region","eu"));
        verify(settings).saveSetting("plugin.node.ExtraSourceNode",Map.of("region","eu"));
        assertThrows(IllegalArgumentException.class,()->service.view("wrong-owner","ExtraSourceNode"));
        assertThrows(IllegalArgumentException.class,()->service.validateProductOverrides("ExtraSourceNode",Map.of("cookie","fixture-secret")));
    }
    private final Pf4jPluginManager plugins=mock(Pf4jPluginManager.class);
    private final AppSettingRepository repository=mock(AppSettingRepository.class);
    private final SettingsService settings=mock(SettingsService.class);
    private final com.unifiedmedia.cms.security.resolve.SecretConfigWriteService secrets=mock(com.unifiedmedia.cms.security.resolve.SecretConfigWriteService.class);
    private final NodeDefaultSettingsService service=new NodeDefaultSettingsService(plugins,repository,settings,new ObjectMapper(),secrets,
            mock(com.unifiedmedia.cms.security.resolve.SecretConfigReferenceValidator.class),mock(com.unifiedmedia.cms.ai.AiPluginModelBindings.class));
    private void directSettings(String id,String owner,List<ConfigFieldDef> fields) {
        var declaration=new com.unifiedmedia.cms.organizer.spi.BookPluginSettings(id,
                new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(fields,Set.of()));
        when(plugins.captureBookSettings()).thenReturn(Map.of(id,new Pf4jPluginManager.SettingsCapability(owner,"1",declaration)));
    }
    private void source() {
        directSettings("DoubanScraperNode","douban-scraper",List.of(ConfigFieldDef.sourcePriority(),ConfigFieldDef.secret("cookie","Cookie")));
        when(repository.findBySettingKey(anyString())).thenReturn(Optional.empty());
    }
    @Test void credentialOnlySourceExposesRequirementAndBlocksMissingCredentialAtAllBoundaries() {
        var source=mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class);
        when(source.declaration()).thenReturn(new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Declaration(
                "RequiredSourceNode","需要凭据",false,new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(
                List.of(ConfigFieldDef.sourcePriority(),ConfigFieldDef.secret("cookie","Cookie")),Set.of("cookie")),Set.of()));
        var configuration=new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("RequiredSourceNode",source.declaration().globalConfiguration());
        when(plugins.captureBookSettings()).thenReturn(Map.of("RequiredSourceNode",new Pf4jPluginManager.SettingsCapability("required-plugin","1",configuration)));
        when(repository.findBySettingKey(anyString())).thenReturn(Optional.empty());
        var view=service.view("required-plugin","RequiredSourceNode");
        assertTrue(view.cookie().required());assertFalse(view.cookie().configured());
        when(secrets.protectForUpdate(isNull(),any())).thenReturn(null);
        assertThrows(IllegalArgumentException.class,()->service.saveConfiguration("required-plugin","RequiredSourceNode",Map.of(),com.unifiedmedia.cms.security.resolve.SecretFieldUpdate.keep()));
        assertThrows(IllegalArgumentException.class,()->service.save("required-plugin","RequiredSourceNode",Map.of()));
        assertThrows(IllegalStateException.class,()->service.searchCookieReference("RequiredSourceNode"));
        assertThrows(IllegalStateException.class,()->service.effective("RequiredSourceNode",Map.of()));
        verifyNoInteractions(settings);
    }
    @Test void exposesOnlyDeclaredOrdinaryFieldsAndDoesNotWriteOnRead() {
        source();var result=service.view("douban-scraper","DoubanScraperNode");
        assertEquals(Map.of("sourcePriority",0),result.values());assertTrue(result.overriddenFields().isEmpty());
        assertEquals(List.of("sourcePriority"),result.fields().stream().map(NodeDefaultSettingsService.Field::key).toList());
        verifyNoInteractions(settings);
    }
    @Test void productOverridesAreOrdinaryDeclaredFieldsOnlyAndDoNotSaveGlobals() {
        source();assertEquals(Map.of("sourcePriority",12),service.validateProductOverrides("DoubanScraperNode",Map.of("sourcePriority",12)));
        for(String key:List.of("cookie","provider","executionPolicy","novelId","unknown"))
            assertThrows(IllegalArgumentException.class,()->service.validateProductOverrides("DoubanScraperNode",Map.of(key,"fixture-private")));
        assertThrows(IllegalArgumentException.class,()->service.validateProductOverrides("DoubanScraperNode",Map.of("sourcePriority",1001)));
        verify(settings,never()).saveSetting(anyString(),any());
    }
    @Test void rejectsSecretUnknownAndInvalidValuesWithoutEchoingThem() {
        source();
        for(var values:List.of(Map.<String,Object>of("cookie","private-secret"),Map.<String,Object>of("unknown",123),
                Map.<String,Object>of("sourcePriority",1001),Map.<String,Object>of("sourcePriority",1.5),
                Map.<String,Object>of("sourcePriority","1"))) {
            var error=assertThrows(IllegalArgumentException.class,()->service.save("douban-scraper","DoubanScraperNode",values));
            assertFalse(error.getMessage().contains("private-secret"));
        }
        verifyNoInteractions(settings);
    }
    @Test void savesTypedValuesAndInstanceOverridesGlobalWithoutMutatingEither() {
        source();var row=new AppSetting();row.setSettingValue("{\"sourcePriority\":12}");
        when(repository.findBySettingKey("plugin.node.DoubanScraperNode")).thenReturn(Optional.of(row));
        var instance=Map.<String,Object>of("sourcePriority",88,"executionPolicy",Map.of("maxAttempts",2));
        var effective=service.effective("DoubanScraperNode",instance);
        assertEquals(88,effective.get("sourcePriority"));assertTrue(effective.containsKey("executionPolicy"));
        assertEquals(12,service.view("douban-scraper","DoubanScraperNode").values().get("sourcePriority"));
        service.save("douban-scraper","DoubanScraperNode",Map.of("sourcePriority",23));
        verify(settings).saveSetting("plugin.node.DoubanScraperNode",Map.of("sourcePriority",23));verify(repository).flush();
        assertThrows(UnsupportedOperationException.class,()->effective.put("sourcePriority",4));
    }
    @Test void malformedPersistedConfigurationFailsClosed() {
        source();var row=new AppSetting();row.setSettingValue("{\"cookie\":\"private-secret\"}");
        when(repository.findBySettingKey(anyString())).thenReturn(Optional.of(row));
        var error=assertThrows(IllegalStateException.class,()->service.view("douban-scraper","DoubanScraperNode"));
        assertFalse(error.getMessage().contains("private-secret"));
        assertThrows(IllegalArgumentException.class,()->service.view("other-plugin","DoubanScraperNode"));
    }

    @Test void specificBookIdentityCannotBecomeBatchGlobalDefault() {
        directSettings("JjwxcScraperNode","jjwxc-scraper",List.of(ConfigFieldDef.sourcePriority()));
        when(repository.findBySettingKey(anyString())).thenReturn(Optional.empty());
        assertFalse(service.view("jjwxc-scraper","JjwxcScraperNode").values().containsKey("novelId"));
        assertThrows(IllegalArgumentException.class,()->service.save("jjwxc-scraper","JjwxcScraperNode",Map.of("novelId","123")));
        assertEquals("123",service.effective("JjwxcScraperNode",Map.of("novelId","123")).get("novelId"));
    }

    @Test void replacementCreatesNewReferenceAndRejectsHeaderInjectionBeforeWriting() {
        source();
        var replacement=new com.unifiedmedia.cms.security.resolve.SecretFieldUpdate(
                com.unifiedmedia.cms.security.resolve.SecretUpdateAction.REPLACE,"session=fixture-only");
        when(secrets.protectForUpdate(null,replacement)).thenReturn(Map.of("$secretRef","managed:fixture"));
        service.saveConfiguration("douban-scraper","DoubanScraperNode",Map.of(),replacement);
        verify(secrets).protectForUpdate(null,replacement);
        verify(settings).saveSetting("plugin.node.DoubanScraperNode.secrets",Map.of("cookie",Map.of("$secretRef","managed:fixture")));
        var unsafe=new com.unifiedmedia.cms.security.resolve.SecretFieldUpdate(
                com.unifiedmedia.cms.security.resolve.SecretUpdateAction.REPLACE,"session=x\r\nOther: y");
        assertThrows(IllegalArgumentException.class,()->service.saveConfiguration("douban-scraper","DoubanScraperNode",Map.of(),unsafe));
        verifyNoMoreInteractions(secrets);
    }

    @Test void requestStringNeverIncludesOrdinaryOrSecretPayload() {
        var request=new NodeDefaultSettingsController.ConfigurationUpdate(Map.of("unknown","fixture-private"),
                new com.unifiedmedia.cms.security.resolve.SecretFieldUpdate(com.unifiedmedia.cms.security.resolve.SecretUpdateAction.REPLACE,"fixture-cookie"));
        assertFalse(request.toString().contains("fixture"));
    }

    @Test void independentSearchReadsOnlyProtectedCookieNotOrdinaryDefaults() {
        source();var row=new AppSetting();
        String id=java.util.UUID.randomUUID().toString();
        var reference=Map.<String,Object>of("$secretRef","managed:"+id);
        row.setSettingValue("{\"cookie\":{\"$secretRef\":\"managed:"+id+"\"}}");
        when(repository.findBySettingKey("plugin.node.DoubanScraperNode.secrets")).thenReturn(Optional.of(row));
        var validator=mock(com.unifiedmedia.cms.security.resolve.SecretConfigReferenceValidator.class);
        when(validator.validate(reference)).thenReturn(com.unifiedmedia.cms.pipeline.core.SecretRef.fromMap(reference));
        var reader=new NodeDefaultSettingsService(plugins,repository,settings,new ObjectMapper(),secrets,validator,mock(com.unifiedmedia.cms.ai.AiPluginModelBindings.class));
        assertEquals(reference,reader.searchCookieReference("DoubanScraperNode"));
        verify(repository,never()).findBySettingKey("plugin.node.DoubanScraperNode");
        assertNull(reader.searchCookieReference(null));assertThrows(IllegalArgumentException.class,()->reader.searchCookieReference("OtherNode"));
    }

    @Test void independentSearchRejectsMalformedCookieInsteadOfAnonymousFallback() {
        source();var row=new AppSetting();row.setSettingValue("{\"cookie\":\"private-cookie-fixture\"}");
        when(repository.findBySettingKey("plugin.node.DoubanScraperNode.secrets")).thenReturn(Optional.of(row));
        var failure=assertThrows(IllegalStateException.class,()->service.searchCookieReference("DoubanScraperNode"));
        assertFalse(failure.toString().contains("private-cookie-fixture"));assertNull(failure.getCause());
    }
}
