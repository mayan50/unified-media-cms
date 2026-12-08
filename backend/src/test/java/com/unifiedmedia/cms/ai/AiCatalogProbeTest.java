package com.unifiedmedia.cms.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.security.resolve.SecretFieldUpdate;
import org.junit.jupiter.api.Test;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiCatalogProbeTest {
    final ObjectMapper json=new ObjectMapper();
    final AiHttp http=mock(AiHttp.class);
    @SuppressWarnings("unchecked") final ObjectProvider<Pf4jPluginManager> plugins=mock(ObjectProvider.class);
    final AiCatalogService service=new AiCatalogService(mock(JdbcTemplate.class),json,null,null,http,plugins);
    AiCatalogService.Probe probe(Integer context,Integer output){return new AiCatalogService.Probe(
        new AiCatalogService.Draft(null,null,"fixture","openai","http://127.0.0.1:1/v1",SecretFieldUpdate.keep(),
            List.of(new AiCatalogService.ModelInput("fixture",null,context,output,List.of("thinking"),"high",30)),null,null),"fixture",true,true);}
    @Test void thinkingProbeUsesCommonBudgetAndNeverChangesReasoning()throws Exception{
        when(http.request(anyString(),isNull(),any(),eq(30),anyMap(),any())).thenReturn(json.readTree("{\"choices\":[{\"message\":{\"content\":\"OK\"},\"finish_reason\":\"stop\"}]}"));
        assertThat(service.probe(probe(null,393216)).answer()).isEqualTo("OK");
        var body=org.mockito.ArgumentCaptor.forClass(Object.class);verify(http,times(1)).request(anyString(),isNull(),body.capture(),eq(30),anyMap(),any());
        var sent=json.valueToTree(body.getValue());assertThat(sent.path("max_tokens").asInt()).isEqualTo(32768);assertThat(sent.path("reasoning_effort").asText()).isEqualTo("high");
    }
    @Test void smallModelCapacityStillBoundsTest()throws Exception{
        when(http.request(anyString(),isNull(),any(),eq(30),anyMap(),any())).thenReturn(json.readTree("{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}"));
        service.probe(probe(2048,300));var body=org.mockito.ArgumentCaptor.forClass(Object.class);verify(http).request(anyString(),isNull(),body.capture(),eq(30),anyMap(),any());
        assertThat(json.valueToTree(body.getValue()).path("max_tokens").asInt()).isEqualTo(300);
    }
    @Test void truncatedNonemptyAndEmptyAnswersCannotProduceSuccessReceipt()throws Exception{
        for(String content:List.of("OK","")){
            reset(http);when(http.request(anyString(),isNull(),any(),eq(30),anyMap(),any())).thenReturn(json.readTree("{\"choices\":[{\"message\":{\"content\":\""+content+"\",\"reasoning_content\":\"private fixture\"},\"finish_reason\":\"length\"}]}"));
            var failure=catchThrowable(()->service.probe(probe(65536,32768)));assertThat(failure).isInstanceOf(AiServiceException.class).hasMessageNotContaining("private fixture");
            assertThat(((AiServiceException)failure).code()).isEqualTo("AI_OUTPUT_LIMIT");verify(http,times(1)).request(anyString(),isNull(),any(),eq(30),anyMap(),any());
        }
    }
    @Test void emptyAndInvalidShapeAreDifferentFailures()throws Exception{
        for(var sample:Map.of("null","AI_EMPTY_RESPONSE","\" \"","AI_EMPTY_RESPONSE","[]","AI_INVALID_RESPONSE").entrySet()){
            when(http.request(anyString(),isNull(),any(),eq(30),anyMap(),any())).thenReturn(json.readTree("{\"choices\":[{\"message\":{\"content\":"+sample.getKey()+"},\"finish_reason\":\"stop\"}]}"));
            assertThat(((AiServiceException)catchThrowable(()->service.probe(probe(65536,32768)))).code()).isEqualTo(sample.getValue());
        }
    }
    @Test void sessionHeaderIsScopedToOpenCodeGatewayAndStablePerService(){
        var id=UUID.randomUUID();
        // OpenCode Go（套餐）入口：稳定会话头，按服务派生，不含密钥材料
        assertThat(AiCatalogService.sessionHeaders("https://opencode.ai/inference/go/openai/v1",id))
            .containsExactlyEntriesOf(Map.of("x-opencode-session","ses_umc_"+id));
        assertThat(AiCatalogService.sessionHeaders("https://opencode.ai/inference/go/openai/v1/",id))
            .containsExactlyEntriesOf(Map.of("x-opencode-session","ses_umc_"+id));
        // 未保存草稿：null 服务 ID 用稳定兜底值，仍是有效会话 ID
        assertThat(AiCatalogService.sessionHeaders("https://opencode.ai/inference/go/openai/v1",null))
            .containsExactlyEntriesOf(Map.of("x-opencode-session","ses_umc_probe"));
        // 其他服务（含同前缀仿冒域名）不携带任何额外头
        assertThat(AiCatalogService.sessionHeaders("https://api.openai.com/v1",id)).isEmpty();
        assertThat(AiCatalogService.sessionHeaders("https://opencode.com/inference/go",id)).isEmpty();
        assertThat(AiCatalogService.sessionHeaders("https://api.opencode.ai.evil.example/inference/go",id)).isEmpty();
        assertThat(AiCatalogService.sessionHeaders(null,id)).isEmpty();
        assertThat(AiCatalogService.sessionHeaders("   ",id)).isEmpty();
    }
    @Test void opencodeGoProbeCarriesSessionHeaderOnEveryRequest()throws Exception{
        // 未保存草稿（id=null，与真实“添加服务”探测同路径）：会话头取稳定兜底值
        var probe=new AiCatalogService.Probe(new AiCatalogService.Draft(null,null,"fixture","openai","https://opencode.ai/inference/go/openai/v1",SecretFieldUpdate.keep(),
            List.of(new AiCatalogService.ModelInput("fixture",null,4096,1024,List.of(),"auto",30)),null,null),"fixture",true,true);
        when(http.request(anyString(),isNull(),any(),eq(30),anyMap(),any())).thenReturn(json.readTree("{\"choices\":[{\"message\":{\"content\":\"OK\"},\"finish_reason\":\"stop\"}]}"));
        assertThat(service.probe(probe).answer()).isEqualTo("OK");
        var headers=org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(http,times(1)).request(anyString(),isNull(),any(),eq(30),headers.capture(),any());
        assertThat(headers.getValue()).containsExactlyEntriesOf(Map.of("x-opencode-session","ses_umc_probe"));
    }
}
