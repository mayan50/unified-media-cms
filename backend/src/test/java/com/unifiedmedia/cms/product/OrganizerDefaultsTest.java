package com.unifiedmedia.cms.product;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.service.SettingsService;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrganizerDefaultsTest {
    @Test void globalChoicesAndRetryBudgetArePersistedWithoutResettingUnavailableSourceChoices() throws Exception {
        var settings=mock(SettingsService.class);
        var mapper=new ObjectMapper();var stored=new HashMap<String,AppSetting>();
        stored.put("organizer_capabilities",AppSetting.builder().settingKey("organizer_capabilities").settingValue("{\"metadata.removed.source\":true}").build());
        stored.put("organizer_source_priorities",AppSetting.builder().settingKey("organizer_source_priorities").settingValue("{\"metadata.removed.source\":6}").build());
        when(settings.getSetting(anyString())).thenAnswer(call->Optional.ofNullable(stored.get(call.getArgument(0))));
        when(settings.saveSetting(anyString(),any())).thenAnswer(call->{
            String key=call.getArgument(0);var setting=AppSetting.builder().settingKey(key).settingValue(mapper.writeValueAsString(call.getArgument(1))).build();stored.put(key,setting);return setting;
        });
        var defaults=mock(com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.class);
        when(defaults.validateProductOverrides(anyString(),anyMap())).thenAnswer(call->call.getArgument(1));
        when(defaults.view(anyString(),anyString())).thenReturn(new com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.View(List.of(),Map.of("sourcePriority",2),Set.of(),null));
        var product=new ProductService(OrganizerTestSources.catalog(),null,null,null,settings,mapper,null,defaults,null);
        var selected=Map.of("identityAi",false,"metadata.jjwxc",false,"metadata.douban",true);
        var saved=product.saveOrganizerSettings(Map.of("capabilities",selected,"retries",9,"exhausted","stop"));
        assertEquals(selected,saved.get("capabilities"));
        assertEquals(9,saved.get("retries"));assertEquals("stop",saved.get("exhausted"));
        assertTrue(stored.get("organizer_capabilities").getSettingValue().contains("metadata.removed.source"));
        assertThrows(IllegalArgumentException.class,()->product.saveOrganizerSettings(Map.of("capabilities",Map.of("apiKey","fixture-secret"),"retries",3,"exhausted","continue")));
        assertEquals(saved,product.organizerSettings());
        assertThrows(IllegalArgumentException.class,()->product.saveOrganizerSettings(Map.of("capabilities",Map.of(),"retries",11,"exhausted","continue")));
        assertEquals(9,product.defaultPolicy().get("retries"));
        stored.put("organizer_policy",AppSetting.builder().settingKey("organizer_policy").settingValue("{\"retries\":20,\"exhausted\":\"continue\"}").build());
        assertEquals(20,product.defaultPolicy().get("retries"));
        assertTrue(stored.get("organizer_policy").getSettingValue().contains("20"));
        var withPriority=product.saveOrganizerSettings(Map.of("capabilities",selected,"retries",9,"exhausted","stop","sourcePriorities",Map.of("metadata.douban",7)));
        assertEquals(7,((Map<?,?>)withPriority.get("sourcePriorities")).get("metadata.douban"));
        assertTrue(stored.containsKey("organizer_source_priorities"));
        assertEquals(2,((Map<?,?>)withPriority.get("sourcePriorities")).get("metadata.jjwxc"));
        assertTrue(stored.get("organizer_source_priorities").getSettingValue().contains("metadata.removed.source"));
        var reordered=product.saveOrganizerSettings(Map.of("capabilities",selected,"retries",9,"exhausted","stop","sourcePriorities",Map.of("metadata.douban",0,"metadata.jjwxc",1)));
        assertEquals(Map.of("metadata.douban",0,"metadata.jjwxc",1),reordered.get("sourcePriorities"));
        assertEquals(reordered,product.organizerSettings());
        assertTrue(stored.get("organizer_source_priorities").getSettingValue().contains("metadata.removed.source"));
        assertEquals(6,mapper.readTree(stored.get("organizer_source_priorities").getSettingValue()).get("metadata.removed.source").asInt());
        assertTrue(mapper.readTree(stored.get("organizer_capabilities").getSettingValue()).get("metadata.removed.source").asBoolean());
        assertThrows(IllegalArgumentException.class,()->product.saveOrganizerSettings(Map.of("capabilities",Map.of(),"retries",3,"exhausted","continue","sourcePriorities",Map.of("analysis.ai",5))));
        stored.put("organizer_source_priorities",AppSetting.builder().settingKey("organizer_source_priorities").settingValue("{\"metadata.douban\":1.5}").build());
        assertThrows(IllegalStateException.class,product::organizerSettings);
    }
}
