package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.content.BookContentLocation;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrganizerAnalysisSettingsTest {
    final ObjectMapper json=new ObjectMapper();
    final Map<String,AppSetting> rows=new HashMap<>();
    SettingsService settings;PipelineJobService jobs;ProductService service;
    StorageNode input;
    @BeforeEach void setup() throws Exception {
        settings=mock(SettingsService.class);jobs=mock(PipelineJobService.class);
        when(settings.getSetting(anyString())).thenAnswer(c->Optional.ofNullable(rows.get(c.getArgument(0))));
        when(settings.saveSetting(anyString(),any())).thenAnswer(c->{var row=AppSetting.builder().settingKey(c.getArgument(0))
                .settingValue(json.writeValueAsString(c.getArgument(1))).build();rows.put(row.getSettingKey(),row);return row;});
        var nodes=mock(StorageNodeRepository.class);var locations=mock(BookContentLocation.class);var scanner=mock(JobSourceScanner.class);
        input=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
        when(nodes.findById(input.getId())).thenReturn(Optional.of(input));
        when(locations.target()).thenReturn(new BookContentLocation.Target(input,"/fixture/library"));
        when(scanner.scanFiles(input,"/fixture/input")).thenReturn(List.of(VfsFile.builder().format(MediaFormat.TXT).build()));
        var defaults=mock(NodeDefaultSettingsService.class);
        when(defaults.effective(anyString(),anyMap())).thenAnswer(c->c.getArgument(1));
        service=new ProductService(OrganizerTestSources.catalog(),jobs,nodes,locations,settings,json,scanner,defaults,mock(OrganizerCapabilityService.class));
    }
    @Test void settingsRoundTripKeepsIndependentChoicesAndOmittedField() {
        assertThat(service.organizerSettings()).containsEntry("recognizeFragments",true).containsEntry("compareTexts",true);
        var request=new LinkedHashMap<String,Object>(Map.of("capabilities",Map.of("metadata.jjwxc",false,"metadata.douban",false),"retries",3,"exhausted","continue","recognizeFragments",false,"compareTexts",true));
        assertThat(service.saveOrganizerSettings(request)).containsEntry("recognizeFragments",false).containsEntry("compareTexts",true);
        request.remove("recognizeFragments");request.put("compareTexts",false);
        assertThat(service.saveOrganizerSettings(request)).containsEntry("recognizeFragments",false).containsEntry("compareTexts",false);
    }
    @Test void malformedSavedBooleanFailsInsteadOfSilentlyEnabling() {
        rows.put("organizer_analysis",AppSetting.builder().settingKey("organizer_analysis").settingValue("{\"compareTexts\":\"false\"}").build());
        assertThatThrownBy(service::organizerSettings).isInstanceOf(IllegalStateException.class);
    }
    @Test void inheritedRunUsesSavedChoicesAndCustomRunOverridesThem() {
        rows.put("organizer_analysis",AppSetting.builder().settingKey("organizer_analysis").settingValue("{\"recognizeFragments\":false,\"compareTexts\":false}").build());
        for(String mode:List.of("inherit","custom")) {
            clearInvocations(jobs);
            service.createJob(BuiltInProductCatalog.NOVEL_ORGANIZER_ID,new ProductJobRequest("analysis-test",new ProductJobRequest.StoragePath(input.getId(),"/fixture/input"),
                    Map.of("metadata.jjwxc",false,"metadata.douban",false,"policyMode",mode,"recognizeFragments",true,"compareTexts",true)));
            @SuppressWarnings("unchecked") var configs=org.mockito.ArgumentCaptor.forClass(Map.class);
            verify(jobs).submitBookJob(eq("analysis-test"),eq(input.getId()),eq("/fixture/input"),configs.capture(),any());
            var options=(Map<?,?>)configs.getValue().get(com.unifiedmedia.cms.pipeline.payload.PipelineKeys.PRODUCT_OPTIONS);
            assertThat(options.get("recognizeFragments")).isEqualTo(mode.equals("custom"));
            assertThat(options.get("compareTexts")).isEqualTo(mode.equals("custom"));
        }
    }
    @Test void explicitIdentityAiOptOutIsFrozenWithoutChangingGlobalConfiguration() {
        service.createJob(BuiltInProductCatalog.NOVEL_ORGANIZER_ID,new ProductJobRequest("local-only",
                new ProductJobRequest.StoragePath(input.getId(),"/fixture/input"),
                Map.of("policyMode","custom","analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false)));
        var request=org.mockito.ArgumentCaptor.forClass(BookRunConfiguration.Request.class);
        verify(jobs).submitBookJob(anyString(),any(),anyString(),anyMap(),request.capture());
        assertThat(request.getValue().identityAi()).isFalse();
        verify(settings,never()).saveSetting(anyString(),any());
    }
}
