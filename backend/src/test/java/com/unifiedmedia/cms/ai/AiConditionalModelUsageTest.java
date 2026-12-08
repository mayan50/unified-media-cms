package com.unifiedmedia.cms.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.graph.*;
import com.unifiedmedia.cms.pipeline.spi.ConditionalAiModelUsage;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiConditionalModelUsageTest {
    @Test void fixedWorkflowDoesNotNeedGraphAndDropsStaleSnapshotsWhenAiIsOff() {
        var result=service.freezeRun(Map.of("retained","yes",AiCapabilityService.RUN_SNAPSHOTS,List.of("stale")),List.of());
        assertEquals(Map.of("retained","yes"),result);verifyNoInteractions(jdbc);
        assertThrows(UnsupportedOperationException.class,()->result.put("changed",true));
    }
    @Test void requiredUseCannotBeDowngradedByOptionalUseOfSameModel() {
        var optional=new AiCapabilityService.ModelUse("book-metadata","unavailable",true);
        var required=new AiCapabilityService.ModelUse("book-metadata","unavailable",false);
        assertTrue(service.freezeRun(Map.of(),List.of(optional)).isEmpty());
        assertThrows(IllegalArgumentException.class,()->service.freezeRun(Map.of(),List.of(optional,required)));
        assertThrows(IllegalArgumentException.class,()->service.freezeRun(Map.of(),List.of(required,optional)));
        verifyNoInteractions(jdbc);
    }
    @Test void fixedSelectionsValidateConsumerAndKeepReferencesOutOfLogs() {
        assertThrows(IllegalArgumentException.class,()->new AiCapabilityService.ModelUse("../other","model",true));
        assertThrows(IllegalArgumentException.class,()->new AiCapabilityService.ModelUse("book","",true));
        assertFalse(new AiCapabilityService.ModelUse("book","private-reference",true).toString().contains("private-reference"));
    }
    @Test void fixedSelectionsFreezeOncePerConsumerAndNeverOpenInference() {
        var runtime=spy(service);String selected=UUID.randomUUID()+"/fixture-model";
        var reference=com.unifiedmedia.cms.pipeline.spi.AiCapability.ModelRef.parse(selected);
        var connection=new AiCapabilityService.Connection("openai","https://fixture.invalid",Map.of("$secretRef","managed:"+UUID.randomUUID()),null,"",60);
        doReturn(connection).when(runtime).freeze(reference);
        var result=runtime.freezeRun(Map.of(),List.of(new AiCapabilityService.ModelUse("identity",selected,true),
                new AiCapabilityService.ModelUse("identity",selected,false),new AiCapabilityService.ModelUse("analysis",selected,false)));
        var snapshots=(List<?>)result.get(AiCapabilityService.RUN_SNAPSHOTS);
        assertEquals(2,snapshots.size());
        assertEquals("identity",((Map<?,?>)snapshots.get(0)).get("consumer"));
        assertEquals("analysis",((Map<?,?>)snapshots.get(1)).get("consumer"));
        verify(runtime,times(2)).freeze(reference);verifyNoInteractions(jdbc);
    }
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final AiCapabilityService service=new AiCapabilityService(jdbc,mock(AiCatalogService.class),null,new ObjectMapper(),null,mock(com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard.class));
}
