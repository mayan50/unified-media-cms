package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ModelBasicMetadataExtractionTest {
    final AiCapability.ModelRef ref=new AiCapability.ModelRef(UUID.randomUUID(),"fixture");
    AiCapability.Model model(){return new AiCapability.Model(ref,"fixture","fixture",8192,512,Set.of());}
    @Test void largeModelUsesShared32kButStillOnlyBoundedFrontMatter(){
        var input=new BasicMetadataExtractor.Input(MediaFormat.TXT,"测试.txt","前言".repeat(10000),Map.of());
        var plan=ModelBasicMetadataExtraction.plan(input,new AiCapability.Model(ref,"fixture","fixture",1_000_000,128_000,Set.of()));
        assertEquals(32768,plan.request().maxOutputTokens());assertTrue(plan.evidence().frontMatter().length()<=2048);
        assertTrue(plan.request().messages().stream().mapToInt(m->m.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).sum()<=7680);
    }
    BasicMetadataExtractor.Input input(){return new BasicMetadataExtractor.Input(MediaFormat.TXT,"《清晨来信》.txt","由林间创作。",Map.of());}
    @Test void modelFieldsMustBeLiteralEvidenceAndNeverGainLocksOrHighConfidence() {
        var result=ModelBasicMetadataExtraction.parse("{\"title\":\"清晨来信\",\"author\":\"林间\"}",input());
        assertEquals(2,result.metadata().fields().size());
        assertEquals(BasicMetadataExtractor.EvidenceSource.FRONT_MATTER,result.evidence().get("author").get(0).source());
        assertTrue(result.metadata().fields().values().stream().allMatch(field->field.confidence()==Confidence.MEDIUM&&!field.locked()));
        assertFalse(ModelBasicMetadataExtraction.parse("{\"author\":\"凭常识猜的人\"}",input()).metadata().fields().containsKey("author"));
    }
    @Test void malformedAnswersAndHiddenAdditionalFieldsAreRejected() {
        for(String invalid:List.of("[]","{\"title\":1}","{\"title\":\"清晨来信\",\"title\":\"别的\"}","{} trailing","{\"publisher\":\"出版社\"}"))
            assertThrows(IllegalStateException.class,()->ModelBasicMetadataExtraction.parse(invalid,input()));
    }
    @Test void taxonomyArraysRequireLiteralEvidenceAndValidShapes() {
        var input=new BasicMetadataExtractor.Input(MediaFormat.TXT,"[校园]《清晨来信》.txt","标签：Girls’ Love、慢热",Map.of());
        var result=ModelBasicMetadataExtraction.parse("{\"categories\":[\"校园\"],\"tags\":[\"Girls’ Love\",\"慢热\",\"慢热\",\"不存在的标签\"]}",input);
        assertEquals(List.of("校园"),result.metadata().fields().get("categories").value());
        assertEquals(List.of("Girls’ Love","慢热"),result.metadata().fields().get("tags").value());
        assertEquals(2,result.evidence().get("tags").size());
        for(String invalid:List.of("{\"tags\":\"慢热\"}","{\"categories\":[1]}","{\"tags\":[\""+"长".repeat(51)+"\"]}"))
            assertThrows(IllegalStateException.class,()->ModelBasicMetadataExtraction.parse(invalid,input));
    }
    @Test void requestIsBoundedAndDoesNotSendFullBodyOrEmbeddedFields() {
        String body="头部".repeat(10000)+"PRIVATE-TAIL";
        var planned=ModelBasicMetadataExtraction.plan(new BasicMetadataExtractor.Input(MediaFormat.TXT,"book.txt",body,Map.of("publisher",FieldValue.of("PRIVATE-METADATA",Confidence.HIGH))),model());
        String prompt=planned.request().messages().get(1).content();
        assertFalse(prompt.contains("PRIVATE-TAIL"));assertFalse(prompt.contains("PRIVATE-METADATA"));
        assertTrue(planned.evidence().frontMatter().length()<=2048);
        assertFalse(planned.request().toString().contains("头部"));
    }
    final AtomicInteger calls=new AtomicInteger();
    List<String> logs=List.of();
    AiCapability node(String answer,String finish){
        return new AiCapability(){
            public List<Model> models(){throw new AssertionError("No directory refresh during processing");}
            public Session open(ModelRef selected,Context context){
                assertEquals(ref,selected);assertNotNull(context.runId());assertNotNull(context.taskId());
                return new Session(){
                    public Model model(){return ModelBasicMetadataExtractionTest.this.model();}
                    public Result complete(Request request,Cancellation cancellation){calls.incrementAndGet();return new Result(answer,null,finish,1);}
                    public void close(){}
                };
            }
        };
    }
    EnrichmentResult run(AiCapability capability,String selection,String text)throws Exception{
        var result=new BookIdentityExtraction().extract(BookDocument.utf8(MediaFormat.TXT,"《清晨来信》.txt",text),
                Map.of(),Map.of(),selection,capability,(context,hash,fingerprint,compute)->compute.get(),
                new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"basic-identity"));
        logs=result.messages().stream().map(BookIdentityExtraction.Message::text).toList();
        return result.metadata();
    }
    @Test void noModelMeansRulesOnlyAndNoModelDependency()throws Exception{
        var node=node("{}","stop");
        assertEquals(1,new BookIdentityStagePlugin().settings().schema().fields().size());
        assertNotNull(run(node,"","由林间创作。"));assertEquals(0,calls.get());
    }
    @Test void selectedModelSupplementsButNeverReplacesRuleFields()throws Exception{
        var node=node("{\"title\":\"清晨来信\",\"author\":\"林间\"}","stop");
        var result=run(node,ref.configurationValue(),"由林间创作。\n第一章\nPRIVATE-BODY");
        assertEquals("清晨来信",result.fields().get("title").value());assertEquals("林间",result.fields().get("author").value());assertEquals(1,calls.get());
    }
    @Test void completeRulesAreStillVerifiedBySelectedModel()throws Exception{
        var result=run(node("{\"title\":\"清晨来信\",\"author\":\"林间\"}","stop"),ref.configurationValue(),"作者：林间\n第一章\n正文");assertEquals(1,calls.get());
        assertEquals("林间",result.fields().get("author").value());assertTrue(logs.stream().anyMatch(message->message.contains("模型核对一致")));
    }
    @Test void absentHostOrFailedModelRetainsRulesAndDoesNotRetry()throws Exception{
        assertNotNull(run(null,ref.configurationValue(),"由林间创作。"));
        var result=run(node("{}","length"),ref.configurationValue(),"由林间创作。");
        assertNotNull(result.fields().get("title"));assertFalse(result.fields().containsKey("author"));assertEquals(1,calls.get());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value=AiCapabilityException.Code.class,names={"BILLING","AUTHENTICATION","RATE_LIMITED","TIMEOUT","CONNECTION","CONFIGURATION","UNAVAILABLE","REJECTED","INVALID_RESPONSE"})
    void optionalFailuresRetainRulesAndLogSafeVisibleReason(AiCapabilityException.Code code)throws Exception{
        var node=new AiCapability(){
            public List<Model> models(){return List.of();}
            public Session open(ModelRef model,Context context){throw new AiCapabilityException(code);}
        };
        var result=run(node,ref.configurationValue(),"由林间创作。");
        assertNotNull(result.fields().get("title"));assertEquals(0,calls.get());
        String joined=String.join("\n",logs);assertTrue(joined.contains("规则提取已完成"));assertTrue(joined.contains(code.name()));
        assertTrue(joined.contains("继续处理，不自动重试"));assertFalse(joined.contains("由林间创作"));
    }
    @Test void assistanceDelegatesTimeoutAndPreservesRealCancellation(){
        var ai=new AiCapability(){
            public List<Model> models(){return List.of();}
            public Session open(ModelRef ref,Context context){return new Session(){
                public Model model(){return ModelBasicMetadataExtractionTest.this.model();}
                public Result complete(Request request,Cancellation cancellation){assertFalse(cancellation.cancelled());throw new AiCapabilityException(AiCapabilityException.Code.CANCELLED);}
                public void close(){}
            };}
        };
        assertEquals(AiCapabilityException.Code.CANCELLED,assertThrows(AiCapabilityException.class,()->run(ai,ref.configurationValue(),"由林间创作。")).code());
    }
}
