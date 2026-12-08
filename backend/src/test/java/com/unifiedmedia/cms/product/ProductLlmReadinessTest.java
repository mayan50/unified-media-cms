package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.content.BookContentLocation;
import com.unifiedmedia.cms.content.cover.*;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.graph.GraphDefinitionV2;
import com.unifiedmedia.cms.plugin.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductLlmReadinessTest {
    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({
            "metadata.jjwxc,true,true","metadata.jjwxc,false,true","metadata.douban,true,true","metadata.douban,false,true",
            "metadata.jjwxc,true,false","metadata.douban,true,false"})
    void optionalCapabilityFollowsReadinessAndKeepsBaseFlow(String feature,boolean ready,boolean override) {
        var jobs=mock(PipelineJobService.class);var storages=mock(StorageNodeRepository.class);
        var resources=mock(BookContentLocation.class);var settings=mock(SettingsService.class);
        var scanner=mock(JobSourceScanner.class);
        var covers=mock(CoverStyleSettingsService.class);var defaults=mock(NodeDefaultSettingsService.class);
        when(settings.getSetting("organizer_source_priorities")).thenReturn(Optional.of(com.unifiedmedia.cms.entity.AppSetting.builder()
                .settingKey("organizer_source_priorities").settingValue("{\"metadata.jjwxc\":4,\"metadata.douban\":4}").build()));
        var input=new StorageNode();input.setId(UUID.randomUUID());input.setProviderType("LOCAL");
        when(storages.findById(input.getId())).thenReturn(Optional.of(input));
        when(scanner.scanFiles(input,"/fixture/input")).thenReturn(List.of(VfsFile.builder().format(MediaFormat.TXT).build()));
        String type=switch(feature) {case "analysis.ai" -> "BookTextAnalyzerNode";
            case "metadata.jjwxc" -> "JjwxcScraperNode";default -> "DoubanScraperNode";};
        var sources=mock(SourceSearchService.class);
        if(!ready && !feature.equals("analysis.ai")) doThrow(new IllegalStateException("private"))
                .when(sources).checkConfiguration(type);
        when(covers.current()).thenReturn(CoverStyleSettings.defaults());
        when(resources.target()).thenReturn(new BookContentLocation.Target(input,"/fixture/resources"));
        when(defaults.effective(anyString(),anyMap())).thenAnswer(call->call.getArgument(1));
        when(defaults.validateProductOverrides(eq(type),anyMap())).thenAnswer(call->call.getArgument(1));
        var service=new ProductService(OrganizerTestSources.catalog(),jobs,storages,resources,settings,
                new ObjectMapper(),scanner,defaults,
                new OrganizerCapabilityService(settings,sources,defaults,OrganizerTestSources.registry()));
        var options=new java.util.LinkedHashMap<String,Object>(Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"policyMode","custom"));
        options.put(feature,true);
        service.createJob(BuiltInProductCatalog.NOVEL_ORGANIZER_ID,new ProductJobRequest("测试",
                new ProductJobRequest.StoragePath(input.getId(),"/fixture/input"),
                options,override?Map.of(feature,Map.of("sourcePriority",8)):Map.of()));
        var request=org.mockito.ArgumentCaptor.forClass(BookRunConfiguration.Request.class);
        @SuppressWarnings("unchecked") var configs=org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(jobs).submitBookJob(eq("测试"),eq(input.getId()),eq("/fixture/input"),configs.capture(),request.capture());
        String sourceId=feature.substring("metadata.".length());
        assertEquals(ready,request.getValue().sources().contains(sourceId));
        if(ready)assertEquals(override?8:4,request.getValue().overrides().get(sourceId).get("sourcePriority"));
        assertEquals(List.of(MediaFormat.TXT),request.getValue().formats());
        assertEquals(ready?0:1,((List<?>)configs.getValue().get("productWarnings")).size());

    }
}
