package com.unifiedmedia.cms.service;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.ai.AiCapabilityService;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class RoutingTemplateAssistantTest {
 final AiCapabilityService gateway=mock(AiCapabilityService.class);
 final AiCapability capability=mock(AiCapability.class);
 final AiCapability.Session session=mock(AiCapability.Session.class);
 final AiCapability.ModelRef ref=new AiCapability.ModelRef(UUID.randomUUID(),"test-model");
 final RoutingTemplateAssistant assistant=new RoutingTemplateAssistant(gateway,new ObjectMapper(),com.unifiedmedia.cms.support.PathRenderingTestSupport.renderer());
 RoutingTemplateAssistantTest(){
  when(gateway.forConsumer("system.storage-paths")).thenReturn(capability);
  when(capability.open(eq(ref),any())).thenReturn(session);
  when(session.model()).thenReturn(new AiCapability.Model(ref,"test","test",8000,2000,Set.of()));
 }
 void reply(String text,String reason){when(session.complete(any(),any())).thenReturn(new AiCapability.Result(text,null,reason,1));}
 @Test void returnsValidatedDraftAndClosesSingleSession(){
  reply("{\"template\":\"{% if asset.author %}{{asset.author}}/{% endif %}{{asset.title}}/{{material.fileName}}\",\"explanation\":\"按作者归档\"}","stop");
  assertThat(assistant.generate(ref.configurationValue(),"按作者和书名排列","BOOK").template()).contains("asset.author");
  verify(session,times(1)).complete(any(),any());verify(session).close();
 }
 @Test void rejectsInventedVariable(){reply("{\"template\":\"{{mystery.title}}\",\"explanation\":\"x\"}","stop");assertThatThrownBy(()->assistant.generate(ref.configurationValue(),"sort","BOOK")).isInstanceOf(IllegalArgumentException.class);verify(session).close();}
 @Test void rejectsAbsoluteAndTraversalPaths(){for(String path:List.of("/tmp/x","../x")){reply("{\"template\":\""+path+"\",\"explanation\":\"x\"}","stop");assertThatThrownBy(()->assistant.generate(ref.configurationValue(),"sort","BOOK")).isInstanceOf(IllegalArgumentException.class);}}
 @Test void rejectsMalformedAndTruncatedAnswers(){reply("broken-json","stop");assertThatThrownBy(()->assistant.generate(ref.configurationValue(),"sort","BOOK")).isInstanceOf(IllegalArgumentException.class);reply("{}","length");assertThatThrownBy(()->assistant.generate(ref.configurationValue(),"sort","BOOK")).hasMessageContaining("截断");}
 @Test void emptyRequirementDoesNotCallModel(){assertThatThrownBy(()->assistant.generate(ref.configurationValue()," ","BOOK")).isInstanceOf(IllegalArgumentException.class);verifyNoInteractions(capability);}
 @Test void builtInExamplesCoverEntirePublishedCatalog(){
  var renderer=com.unifiedmedia.cms.support.PathRenderingTestSupport.renderer();
  for(String type:List.of("BOOK","COMIC","VIDEO","MUSIC","AUDIO","IMAGE"))for(var field:OutputPathContext.variableCatalog())
   assertThat(renderer.render("{{"+field.get("name")+(field.get("type").equals("list")?" | first":"")+"}}",OutputPathContext.sample(type))).isNotBlank();
 }
}
