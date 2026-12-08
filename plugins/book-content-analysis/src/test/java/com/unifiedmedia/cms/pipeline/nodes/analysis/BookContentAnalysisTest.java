package com.unifiedmedia.cms.pipeline.nodes.analysis;

import com.unifiedmedia.cms.organizer.spi.BookAnalysisPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class BookContentAnalysisTest {
    AiCapability.Model model(Integer window,Integer output){return new AiCapability.Model(ref,"fixture","fixture",window,output,Set.of());}
    @Test void largeModelUsesShared32kWithoutUploadingWholeLongBook(){
        var request=BookContentAnalysis.plan("一段正文".repeat(100000),model(1_000_000,128_000),Map.of());
        assertEquals(32768,request.maxOutputTokens());
        assertTrue(request.messages().stream().mapToInt(m->m.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).sum()<=60*1024);
    }
    @Test void libraryVocabularyReachesAnalysisAlongsideNewTermPermission() {
        var request=BookContentAnalysis.plan("片段正文",model(8192,1024),Map.of(),
                new BookMetadataVocabulary(List.of("都市情感"),List.of("百合","职场")));
        assertTrue(request.messages().get(0).content().contains("可新增"));
        assertTrue(request.messages().get(1).content().contains("库内分类：[\"都市情感\"]"));
        assertTrue(request.messages().get(1).content().contains("库内标签：[\"百合\",\"职场\"]"));
    }
    @Test void shortBooksFitWholeAndLongBooksUseBoundedDistributedSamples(){
        String shortBook="书名：测试\n作者：甲\n第一章\n她走进城里。";
        var shortRequest=BookContentAnalysis.plan(shortBook,model(8192,1024),Map.of());
        assertTrue(shortRequest.messages().get(1).content().endsWith(shortBook));
        String longBook="开始"+"甲乙丙丁".repeat(60000)+"终章";
        var request=BookContentAnalysis.plan(longBook,model(8192,1024),Map.of());
        int total=request.messages().stream().mapToInt(m->m.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).sum();
        assertTrue(total+request.maxOutputTokens()<8192);assertTrue(request.messages().get(1).content().contains("[片段3]"));
        assertTrue(request.messages().get(1).content().endsWith("终章"));
        assertTrue(BookContentAnalysis.sample("🙂".repeat(5000),1800).codePoints().noneMatch(cp->cp>=0xd800&&cp<=0xdfff));
        assertThrows(IllegalStateException.class,()->BookContentAnalysis.plan(longBook,model(512,128),Map.of()));
    }
    @Test void strictFieldsDedupeAndUnknownIdentityNeverInvented(){
        var result=BookContentAnalysis.parse("{\"author\":\"凭空作者\",\"summary\":\" 根据片段的介绍 \",\"tags\":[\"都市\",\" 都市 \",\"ＡＩ\",\"AI\"],\"categories\":[\" 现代 \" ]}","正文没有署名");
        assertFalse(result.fields().containsKey("author"));assertEquals(List.of("都市","AI"),result.fields().get("tags").value());
        assertEquals(List.of("现代"),result.fields().get("categories").value());assertEquals(Confidence.MEDIUM,result.fields().get("summary").confidence());
        for(String invalid:List.of("[]","{\"isbn\":\"invented\"}","{\"tags\":\"标签\"}","```json\n{}\n```","{\"summary\":true}"))assertThrows(IllegalStateException.class,()->BookContentAnalysis.parse(invalid,"正文"));
    }
    final BookContentAnalysis plugin=new BookContentAnalysis();
    final AiCapability.ModelRef ref=new AiCapability.ModelRef(UUID.randomUUID(),"fixture");
    final AiCapability.Context execution=new AiCapability.Context(UUID.randomUUID(),UUID.randomUUID(),"book-content-analysis");
    BookAnalysisPlugin.Input input(String content,Map<String,Object> existing,Set<String> locks,boolean locked,
                                   AiCapability ai,AiMetadataMemo memo,java.util.function.BooleanSupplier cancelled){
        return new BookAnalysisPlugin.Input(BookDocument.utf8(MediaFormat.TXT,"test.txt",content),existing,locks,locked,
                List.of("summary","tags","categories"),ref.configurationValue(),ai,memo,execution,cancelled);
    }
    @Test void directSkipsDoNotRequireModelServices(){
        assertEquals(BookAnalysisPlugin.Status.LOCKED,plugin.analyze(input("正文",Map.of(),Set.of(),true,null,null,()->false)).status());
        assertEquals(BookAnalysisPlugin.Status.ALREADY_COMPLETE,plugin.analyze(input("正文",
                Map.of("summary","简介","tags",List.of("标签"),"categories",List.of("分类")),Set.of(),false,null,null,()->false)).status());
    }
    @Test void cancellationPrecedesModelAndLockedSkip(){
        assertThrows(java.util.concurrent.CancellationException.class,()->plugin.analyze(input("正文",Map.of(),Set.of(),true,null,null,()->true)));
    }
    @Test void directAnalysisUsesMemoAndKeepsManualFields(){
        var calls=new AtomicInteger();var closes=new AtomicInteger();var cached=new java.util.concurrent.atomic.AtomicReference<EnrichmentResult>();
        AiCapability ai=new AiCapability(){
            public List<Model> models(){return List.of();}
            public Session open(ModelRef selected,Context context){
                assertEquals(ref,selected);assertEquals(execution,context);
                return new Session(){
                    public Model model(){return new Model(ref,"fixture","fixture",8192,1024,Set.of());}
                    public Result complete(Request request,Cancellation cancel){calls.incrementAndGet();return new Result("{\"summary\":\"新简介\",\"tags\":[\"新标签\"],\"categories\":[\"分类\"]}",null,"stop",1);}
                    public void close(){closes.incrementAndGet();}
                };
            }
        };
        AiMetadataMemo memo=(context,hash,fingerprint,compute)->{
            assertEquals(64,fingerprint.length());
            if(cached.get()==null)cached.set(compute.get());return cached.get();
        };
        var input=input("正文",Map.of("summary","人工简介"),Set.of("tags"),false,ai,memo,()->false);
        var first=plugin.analyze(input);var second=plugin.analyze(input);
        assertEquals(BookAnalysisPlugin.Status.ENRICHED,first.status());
        assertEquals(Set.of("categories"),first.metadata().fields().keySet());
        assertEquals(first,second);assertEquals(1,calls.get());assertEquals(2,closes.get());
        assertEquals("人工简介",input.existing().get("summary"));
    }
}
