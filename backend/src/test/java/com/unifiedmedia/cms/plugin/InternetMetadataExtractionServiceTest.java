package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.ai.AiCapabilityService;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternetMetadataExtractionServiceTest {
    final AiCapabilityService host=mock(AiCapabilityService.class);
    final AiCapability gateway=mock(AiCapability.class);
    final AiCapability.Session session=mock(AiCapability.Session.class);
    final InternetMetadataSettingsService settings=mock(InternetMetadataSettingsService.class);
    final InternetSearchService search=mock(InternetSearchService.class);
    final InternetEvidenceExtractor extractor=new InternetEvidenceExtractor(new ObjectMapper());
    final List<InternetMetadataSettingsService.Choice> choices=List.of(new InternetMetadataSettingsService.Choice("fixture",true));
    final InternetMetadataExtractionService.Plan plan=new InternetMetadataExtractionService.Plan(new InternetMetadataSettingsService.ModelSelection(UUID.randomUUID(),"fixture-model"),InternetMetadataSettingsService.Mode.SEQUENTIAL,choices);
    final InternetEvidenceExtractor.Identity identity=new InternetEvidenceExtractor.Identity("Book","Author");
    final AiCapability.Context context=new AiCapability.Context(null,null,"metadata.preview");
    InternetMetadataExtractionService service;
    final InternetExecutionGuard execution=new InternetExecutionGuard(mock(com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard.class));
    @AfterEach void close(){execution.close();}
    @BeforeEach void setup(){when(host.forConsumer("system.internet-metadata")).thenReturn(gateway);when(gateway.open(any(),any())).thenReturn(session);when(settings.validate(any(),any())).thenReturn(choices);service=new InternetMetadataExtractionService(host,settings,search,extractor,execution);modelReady();}
    @Test void modelResolutionPrecedesAnySearchAndFailureDoesNotSpend(){
        when(gateway.open(any(),any())).thenThrow(new AiCapabilityException(AiCapabilityException.Code.CONFIGURATION));
        assertThrows(AiCapabilityException.class,()->service.extract(identity,plan,context,AiCapability.Cancellation.none()));verifyNoInteractions(search);
    }
    @Test void laterProviderGetsDetailBudgetAndRepeatedPagesReuseEvidence(){
        var pages=mock(InternetPageEvidence.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"pageEvidence",pages);
        when(pages.load(anyString())).thenReturn(org.jsoup.Jsoup.parse("<h1>Book</h1>"));
        when(pages.metadataText(any(),eq(identity))).thenReturn("Book Author 完整简介");
        var inspected=new LinkedHashMap<String,String>();
        List<InternetSearchService.Result> first=new ArrayList<>();
        for(int i=0;i<4;i++)first.add(new InternetSearchService.Result("Book","https://example.org/"+i,"Author",List.of(),List.of("first")));
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"enrichPages",identity,first,inspected,AiCapability.Cancellation.none());
        var later=List.of(first.get(0),new InternetSearchService.Result("Book","https://example.org/later","Author",List.of(),List.of("second")));
        List<InternetSearchService.Result> enriched=org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"enrichPages",identity,later,inspected,AiCapability.Cancellation.none());
        assertTrue(enriched.stream().allMatch(r->r.snippets().stream().anyMatch(s->s.contains("完整简介"))));
        verify(pages,times(1)).load("https://example.org/0");verify(pages).load("https://example.org/later");
        verify(pages,never()).load("https://example.org/3");assertEquals(4,inspected.size());
    }
    @Test void insufficientModelCapacityFailsBeforeSpendingSearchAllowance(){
        when(session.model()).thenReturn(new AiCapability.Model(new AiCapability.ModelRef(plan.model().serviceId(),"tiny"),"fixture","tiny",128,64,Set.of()));
        assertEquals(AiCapabilityException.Code.INPUT_LIMIT,assertThrows(AiCapabilityException.class,()->service.extract(identity,plan,context,AiCapability.Cancellation.none())).code());verifyNoInteractions(search);verify(session).close();
    }
    @Test void emptySearchReturnsEmptyWithoutAiAndClosesSession(){
        when(search.search(any(),any(),any(),isNull(),any())).thenReturn(new InternetSearchService.Outcome(List.of(),List.of(new InternetSearchService.Attempt("fixture","EMPTY",0))));
        var result=service.extract(identity,plan,context,AiCapability.Cancellation.none());assertEquals(InternetEvidenceExtractor.Status.EMPTY,result.extraction().status());
        verify(session,never()).complete(any(),any());verify(session).close();
        var ordered=inOrder(gateway,search);ordered.verify(gateway).open(any(),eq(context));ordered.verify(search).search(eq("\"Book\" \"Author\""),eq(plan.mode()),eq(choices),isNull(),any());
    }
    @Test void failedSearchIsNotReportedAsEmptyAndNeverCallsAi(){
        when(search.search(any(),any(),any(),isNull(),any())).thenReturn(new InternetSearchService.Outcome(List.of(),List.of(new InternetSearchService.Attempt("fixture","AUTH",0))));
        var error=assertThrows(InternetMetadataExtractionService.ExtractionSearchFailure.class,()->service.extract(identity,plan,context,AiCapability.Cancellation.none()));
        assertEquals("AUTH",error.attempts().get(0).status());verify(session,never()).complete(any(),any());verify(session).close();
    }
    @Test void cancellationAfterSearchPreventsInferenceAndClosesSession(){
        var cancelled=new AtomicBoolean();when(search.search(any(),any(),any(),isNull(),any())).thenAnswer(invocation->{cancelled.set(true);return new InternetSearchService.Outcome(List.of(),List.of());});
        assertEquals(AiCapabilityException.Code.CANCELLED,assertThrows(AiCapabilityException.class,()->service.extract(identity,plan,context,cancelled::get)).code());verify(session,never()).complete(any(),any());verify(session).close();
    }
    @Test void confirmationAndErrorProjectionAreSeparateFromInternalExecution(){
        var internal=mock(InternetMetadataExtractionService.class);var controller=new InternetExtractionController(internal);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->controller.preview(new InternetExtractionController.Preview("Book","Author",plan,false)));verifyNoInteractions(internal);
        for(var code:AiCapabilityException.Code.values()){
            var response=controller.aiFailure(new AiCapabilityException(code));
            assertEquals("AI_CAPABILITY_"+code.name(),response.getBody().get("code"));assertFalse(response.getBody().toString().contains("Book"));
        }
    }
    List<InternetMetadataSettingsService.Choice> two(){return List.of(new InternetMetadataSettingsService.Choice("first",true),new InternetMetadataSettingsService.Choice("second",true),new InternetMetadataSettingsService.Choice("off",false));}
    InternetSearchService.Outcome pages(String id,String text){return new InternetSearchService.Outcome(List.of(new InternetSearchService.Result("Book","https://example.org/"+id,text,List.of(),List.of(id))),List.of(new InternetSearchService.Attempt(id,"FOUND",1)));}
    InternetMetadataExtractionService.Plan multi(InternetMetadataSettingsService.Mode mode){when(settings.validate(any(),any())).thenReturn(two());return new InternetMetadataExtractionService.Plan(plan.model(),mode,two());}
    void modelReady(){when(session.model()).thenReturn(new AiCapability.Model(new AiCapability.ModelRef(plan.model().serviceId(),"fixture-model"),"fixture","fixture",16384,1024,Set.of()));}
    AiCapability.Result matching(long tokens){return new AiCapability.Result("""
        {"candidates":[{"fields":[
          {"name":"title","value":"Book","evidence":[{"sourceId":"s1","quote":"Book"}]},
          {"name":"author","value":"Author","evidence":[{"sourceId":"s1","quote":"Author"}]}]}]}
        """,new AiCapability.Usage(tokens,tokens,tokens*2),"stop",1);}
    @Test void nonemptyPagesWithoutExtractedMetadataAdvanceAndUsageIncludesEveryInference(){
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);modelReady();
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","Book Author"));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","Book Author"));
        when(session.complete(any(),any())).thenReturn(new AiCapability.Result("{\"candidates\":[]}",new AiCapability.Usage(3L,4L,7L),"stop",1),matching(5));
        var result=service.extract(identity,multi,context,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,result.extraction().status());assertEquals(2,result.providerExtractions().size());
        assertEquals(InternetEvidenceExtractor.Status.EMPTY,result.providerExtractions().get(0).extraction().status());
        assertEquals(17L,result.totalUsage().totalTokens());assertEquals(8L,result.totalUsage().inputTokens());
        verify(session,times(2)).complete(any(),any());verify(search,never()).search(any(),any(),eq(List.of(two().get(2))),isNull(),any());
    }
    @Test void previewDoesNotStopAtIdentityOnly(){
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);modelReady();
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","Book Author"));when(session.complete(any(),any())).thenReturn(matching(2));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(new InternetSearchService.Outcome(List.of(),List.of(new InternetSearchService.Attempt("second","EMPTY",0))));
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,service.extract(identity,multi,context,AiCapability.Cancellation.none()).extraction().status());
        verify(search).search(any(),any(),eq(List.of(two().get(1))),isNull(),any());verify(session,times(1)).complete(any(),any());
    }
    @Test void disabledOrCompleteSupplementDoesNotResolveModelOrCallSearch(){
        assertTrue(service.supplement(identity,com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy.defaults(),null,null,null,null,null).isEmpty());
        var policy=new com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy(true,List.of("summary"));
        assertTrue(service.supplement(identity,policy,Map.of("summary","Existing"),Set.of(),plan,context,AiCapability.Cancellation.none()).isEmpty());
        verify(gateway,never()).open(any(),any());verifyNoInteractions(search);
    }
    @Test void alreadyKnownIdentityIsNotAUsableSupplementAndNextProviderCanFillAGap(){
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","Book Author"));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","Book Author New summary"));
        String withSummary="""
            {"candidates":[{"fields":[
              {"name":"title","value":"Book","evidence":[{"sourceId":"s1","quote":"Book"}]},
              {"name":"author","value":"Author","evidence":[{"sourceId":"s1","quote":"Author"}]},
              {"name":"summary","value":"New summary","evidence":[{"sourceId":"s1","quote":"New summary"}]}]}]}
            """;
        when(session.complete(any(),any())).thenReturn(matching(2),new AiCapability.Result(withSummary,new AiCapability.Usage(3L,4L,7L),"stop",1));
        var result=service.supplement(identity,new com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy(true,List.of("summary")),
                Map.of("title","Book","author","Author"),Set.of(),multi,context,AiCapability.Cancellation.none()).orElseThrow();
        assertTrue(result.supplemented());assertEquals(Set.of("summary"),result.patch().fields().keySet());
        assertEquals("New summary",result.patch().fields().get("summary").value());assertEquals(2,result.result().providerExtractions().size());
        assertEquals(11L,result.result().totalUsage().totalTokens());verify(session,times(2)).complete(any(),any());
    }
    String withField(String name,Object value,String quote) {
        try {
            var mapper=new ObjectMapper();var tree=mapper.readTree(matching(1).text());
            ((com.fasterxml.jackson.databind.node.ArrayNode)tree.path("candidates").get(0).path("fields")).add(mapper.valueToTree(Map.of("name",name,"value",value,"evidence",List.of(Map.of("sourceId","s1","quote",quote)))));
            return mapper.writeValueAsString(tree);
        }catch(Exception failure){throw new AssertionError(failure);}
    }
    @Test void tagsOnlyContinuesAndRetainsEarlierFieldsAndBothEvidencePages(){
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","Book Author Fantasy"));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","Book Author New summary"));
        
        String tags=withField("tags",List.of("Fantasy"),"Fantasy");
        String summary=withField("summary","New summary","New summary");
        when(session.complete(any(),any())).thenReturn(new AiCapability.Result(tags,null,"stop",1),new AiCapability.Result(summary,null,"stop",1));
        var result=service.supplement(identity,new com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy(true,List.of("summary","tags")),Map.of("title","Book","author","Author"),Set.of(),multi,context,AiCapability.Cancellation.none()).orElseThrow();
        assertEquals(Set.of("tags","summary"),result.patch().fields().keySet());
        assertEquals(2,result.result().extraction().candidates().get(0).fields().get("title").evidence().size());
        verify(session,times(2)).complete(any(),any());
    }
    @Test void laterEmptySearchDoesNotLoseEarlierTags(){
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","Book Author Fantasy"));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(new InternetSearchService.Outcome(List.of(),List.of(new InternetSearchService.Attempt("second","EMPTY",0))));
        String tags=withField("tags",List.of("Fantasy"),"Fantasy");
        when(session.complete(any(),any())).thenReturn(new AiCapability.Result(tags,null,"stop",1));
        var result=service.supplement(identity,new com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy(true,List.of("summary","tags")),Map.of("title","Book","author","Author"),Set.of(),multi,context,AiCapability.Cancellation.none()).orElseThrow();
        assertEquals(Set.of("tags"),result.patch().fields().keySet());assertEquals(2,result.result().attempts().size());
    }
    @Test void allProvidersRepeatingExistingFieldsProduceNoSupplementAndDoNotOverwrite(){
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","Book Author"));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","Book Author"));
        when(session.complete(any(),any())).thenReturn(matching(2));
        var current=Map.<String,Object>of("title","Book","author","Author");
        var result=service.supplement(identity,new com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy(true,List.of("summary")),
                current,Set.of(),multi,context,AiCapability.Cancellation.none()).orElseThrow();
        assertFalse(result.supplemented());assertTrue(result.patch().fields().isEmpty());assertEquals(2,result.result().providerExtractions().size());
        assertEquals(Map.of("title","Book","author","Author"),current);
    }
    @Test void providerQuotaFallsThroughWithoutAiButAuthenticationDoesNot(){
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);modelReady();
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(new InternetSearchService.Outcome(List.of(),List.of(new InternetSearchService.Attempt("first","QUOTA",0))));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","Book Author"));when(session.complete(any(),any())).thenReturn(matching(2));
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,service.extract(identity,multi,context,AiCapability.Cancellation.none()).extraction().status());verify(session,times(1)).complete(any(),any());
        clearInvocations(search,session);when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(new InternetSearchService.Outcome(List.of(),List.of(new InternetSearchService.Attempt("first","AUTH",0))));
        assertThrows(InternetMetadataExtractionService.ExtractionSearchFailure.class,()->service.extract(identity,multi,context,AiCapability.Cancellation.none()));verify(search,never()).search(any(),any(),eq(List.of(two().get(1))),isNull(),any());verify(session,never()).complete(any(),any());
    }
    @Test void invalidAiResponseIsNotTreatedAsNormalEmptyExtraction(){
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);modelReady();when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","Book Author"));
        when(session.complete(any(),any())).thenReturn(new AiCapability.Result("not JSON",null,"stop",1));
        assertEquals(AiCapabilityException.Code.INVALID_RESPONSE,assertThrows(AiCapabilityException.class,()->service.extract(identity,multi,context,AiCapability.Cancellation.none())).code());verify(search,never()).search(any(),any(),eq(List.of(two().get(1))),isNull(),any());
    }
    @Test void allModeSearchesOnceAndExtractsTheCombinedEvidenceOnce(){
        var multi=multi(InternetMetadataSettingsService.Mode.ALL);modelReady();
        when(search.search(any(),eq(InternetMetadataSettingsService.Mode.ALL),eq(two()),isNull(),any())).thenReturn(new InternetSearchService.Outcome(pages("first","Book Author").results(),List.of(new InternetSearchService.Attempt("first","FOUND",1),new InternetSearchService.Attempt("second","EMPTY",0))));
        when(session.complete(any(),any())).thenReturn(matching(2));var result=service.extract(identity,multi,context,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,result.extraction().status());verify(search,times(1)).search(any(),any(),any(),isNull(),any());verify(session,times(1)).complete(any(),any());
    }
    @Test void aLaterMatchDoesNotEraseEarlierEvidenceConflicts(){
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);modelReady();
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","Book Author Summary A Summary B"));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","Book Author"));
        String conflict="""
            {"candidates":[
              {"fields":[{"name":"title","value":"Book","evidence":[{"sourceId":"s1","quote":"Book"}]},{"name":"author","value":"Author","evidence":[{"sourceId":"s1","quote":"Author"}]},{"name":"summary","value":"Summary A","evidence":[{"sourceId":"s1","quote":"Summary A"}]}]},
              {"fields":[{"name":"title","value":"Book","evidence":[{"sourceId":"s1","quote":"Book"}]},{"name":"author","value":"Author","evidence":[{"sourceId":"s1","quote":"Author"}]},{"name":"summary","value":"Summary B","evidence":[{"sourceId":"s1","quote":"Summary B"}]}]}]}
            """;
        when(session.complete(any(),any())).thenReturn(new AiCapability.Result(conflict,null,"stop",1),matching(2));
        var result=service.extract(identity,multi,context,AiCapability.Cancellation.none());assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,result.extraction().status());assertEquals(Set.of("summary"),result.extraction().conflictingFields());assertEquals(2,result.providerExtractions().size());assertNull(result.totalUsage().totalTokens());
    }
    @Test void irrelevantSearchResultsNeverFetchPagesOrSpendAiTokensAndNextProviderContinues() {
        var pages=mock(InternetPageEvidence.class);org.springframework.test.util.ReflectionTestUtils.setField(service,"pageEvidence",pages);
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);modelReady();
        when(pages.metadataText(any(),any())).thenReturn("");
        var irrelevant=new InternetSearchService.Outcome(List.of(new InternetSearchService.Result("Unrelated medical information","https://example.org/wrong","No matching title",List.of(),List.of("first"))),List.of(new InternetSearchService.Attempt("first","FOUND",1)));
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(irrelevant);
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","Book Author"));
        when(session.complete(any(),any())).thenReturn(matching(2));
        var result=service.extract(identity,multi,context,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,result.extraction().status());
        assertEquals(InternetEvidenceExtractor.Status.EMPTY,result.providerExtractions().get(0).extraction().status());
        verify(pages,never()).load("https://example.org/wrong");verify(session,times(1)).complete(any(),any());
    }
    @Test void titlePunctuationAndAuthorUnderscoresAreNormalizedBeforeFetchingEvidence() {
        var pages=mock(InternetPageEvidence.class);org.springframework.test.util.ReflectionTestUtils.setField(service,"pageEvidence",pages);
        when(pages.load(anyString())).thenReturn(org.jsoup.Jsoup.parse("<h1>贤妻良妇</h1>"));
        when(pages.metadataText(any(),any())).thenReturn("完整资料");
        var actual=new InternetEvidenceExtractor.Identity("《贤妻良妇》","蓝_汐");
        var hits=List.of(new InternetSearchService.Result("贤妻良妇GL","https://example.org/book","作者：蓝 汐",List.of(),List.of("first")));
        List<InternetSearchService.Result> enriched=org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"enrichPages",actual,hits,new LinkedHashMap<String,String>(),AiCapability.Cancellation.none());
        assertEquals(1,enriched.size());verify(pages).load("https://example.org/book");
    }

    @Test void reviewResourceRequestAndWrongTitleSpendNoAiBeforeTryingNextProvider() {
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);modelReady();
        var irrelevant=new InternetSearchService.Outcome(List.of(new InternetSearchService.Result("评《Book》","https://example.org/review","Book Author",List.of(),List.of("first")),new InternetSearchService.Result("求Book资源","https://example.org/request","Book Author",List.of(),List.of("first"))),List.of(new InternetSearchService.Attempt("first","FOUND",2)));
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(irrelevant);
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","Book Author"));when(session.complete(any(),any())).thenReturn(matching(2));
        var result=service.extract(identity,multi,context,AiCapability.Cancellation.none());assertEquals(InternetEvidenceExtractor.Status.MATCHED,result.extraction().status());verify(session,times(1)).complete(any(),any());
    }

    @Test void missingSnippetAuthorCanBeConfirmedOnThePageAndKnownAuthorsGetDetailBudgetFirst() {
        var pages=mock(InternetPageEvidence.class);org.springframework.test.util.ReflectionTestUtils.setField(service,"pageEvidence",pages);
        when(pages.metadataText(any(),eq(identity))).thenReturn("Book Author full description");
        var hits=List.of(new InternetSearchService.Result("Book","https://example.org/unknown-0","Introduction",List.of(),List.of("first")),
                new InternetSearchService.Result("Book","https://example.org/unknown-1","Introduction",List.of(),List.of("first")),
                new InternetSearchService.Result("Book","https://example.org/known-2","Author",List.of(),List.of("first")),
                new InternetSearchService.Result("Book","https://example.org/known-3","Author",List.of(),List.of("first")));
        var inspected=new LinkedHashMap<String,String>();
        List<InternetSearchService.Result> result=org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,"enrichPages",identity,hits,inspected,AiCapability.Cancellation.none());
        assertEquals(List.of("https://example.org/known-2","https://example.org/known-3","https://example.org/unknown-0"),new ArrayList<>(inspected.keySet()));
        assertEquals(hits.stream().map(InternetSearchService.Result::url).toList(),result.stream().map(InternetSearchService.Result::url).toList());
        assertTrue(result.get(0).snippets().stream().anyMatch(s->s.contains("full description")));verify(pages,never()).load("https://example.org/unknown-1");
    }

    @Test void nationalityPrefixedAndPlainAuthorAutoMergeWhilePreservingEvidenceAndFillingMissingFields() {
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);modelReady();
        var thornIdentity=new InternetEvidenceExtractor.Identity("荆棘之城","萨拉·沃特斯");
        var firstPage=new InternetSearchService.Outcome(List.of(new InternetSearchService.Result(
                "荆棘之城","https://book.douban.com/subject/4143051/","荆棘之城 [英]萨拉·沃特斯",List.of(),List.of("first"))),
                List.of(new InternetSearchService.Attempt("first","FOUND",1)));
        var secondPage=new InternetSearchService.Outcome(List.of(new InternetSearchService.Result(
                "荆棘之城","https://example.org/fingersmith","荆棘之城 萨拉·沃特斯 维多利亚时代悬疑经典简介",List.of(),List.of("second"))),
                List.of(new InternetSearchService.Attempt("second","FOUND",1)));
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(firstPage);
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(secondPage);
        String brave="""
            {"candidates":[{"fields":[
              {"name":"title","value":"荆棘之城","evidence":[{"sourceId":"s1","quote":"荆棘之城"}]},
              {"name":"author","value":"[英]萨拉·沃特斯","evidence":[{"sourceId":"s1","quote":"[英]萨拉·沃特斯"}]}]}]}
            """;
        String serp="""
            {"candidates":[{"fields":[
              {"name":"title","value":"荆棘之城","evidence":[{"sourceId":"s1","quote":"荆棘之城"}]},
              {"name":"author","value":"萨拉·沃特斯","evidence":[{"sourceId":"s1","quote":"萨拉·沃特斯"}]},
              {"name":"summary","value":"维多利亚时代悬疑经典简介","evidence":[{"sourceId":"s1","quote":"维多利亚时代悬疑经典简介"}]}]}]}
            """;
        when(session.complete(any(),any())).thenReturn(
                new AiCapability.Result(brave,null,"stop",1),
                new AiCapability.Result(serp,null,"stop",1));
        var supplement=service.supplement(thornIdentity,
                new com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy(true,List.of("summary")),
                Map.of("title","荆棘之城","author","萨拉·沃特斯"),Set.of(),multi,context,AiCapability.Cancellation.none()).orElseThrow();
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,supplement.result().extraction().status());
        assertTrue(supplement.result().extraction().conflictingFields().isEmpty());
        var mergedAuthor=supplement.result().extraction().candidates().get(0).fields().get("author");
        assertEquals("[英]萨拉·沃特斯",mergedAuthor.value(),"保留原始署名不改写");
        assertEquals(2,mergedAuthor.evidence().size(),"合并双方引文与出处");
        assertEquals(Set.of("summary"),supplement.patch().fields().keySet(),"仅补充符合规则的缺失字段");
    }

    @Test void differentAuthorsDifferentEditionsAndLanXiVariantStillRequireReview() {
        var multi=multi(InternetMetadataSettingsService.Mode.SEQUENTIAL);modelReady();
        // 1) 蓝汐 vs 蓝汐001：保留作者待确认
        var lanxiIdentity=new InternetEvidenceExtractor.Identity("贤妻良妇",null);
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","贤妻良妇 蓝汐"));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","贤妻良妇 蓝汐001"));
        String a1="""
            {"candidates":[{"fields":[
              {"name":"title","value":"贤妻良妇","evidence":[{"sourceId":"s1","quote":"贤妻良妇"}]},
              {"name":"author","value":"蓝汐","evidence":[{"sourceId":"s1","quote":"蓝汐"}]}]}]}
            """;
        String a2="""
            {"candidates":[{"fields":[
              {"name":"title","value":"贤妻良妇","evidence":[{"sourceId":"s1","quote":"贤妻良妇"}]},
              {"name":"author","value":"蓝汐001","evidence":[{"sourceId":"s1","quote":"蓝汐001"}]}]}]}
            """;
        when(session.complete(any(),any())).thenReturn(new AiCapability.Result(a1,null,"stop",1),new AiCapability.Result(a2,null,"stop",1));
        var lanxiRes=service.extract(lanxiIdentity,multi,context,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,lanxiRes.extraction().status());
        assertEquals(Set.of("author"),lanxiRes.extraction().conflictingFields());

        // 2) 真正不同作者：继续裁决
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","荆棘之城 萨拉·沃特斯"));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","荆棘之城 其他作者"));
        String d1="""
            {"candidates":[{"fields":[
              {"name":"title","value":"荆棘之城","evidence":[{"sourceId":"s1","quote":"荆棘之城"}]},
              {"name":"author","value":"萨拉·沃特斯","evidence":[{"sourceId":"s1","quote":"萨拉·沃特斯"}]}]}]}
            """;
        String d2="""
            {"candidates":[{"fields":[
              {"name":"title","value":"荆棘之城","evidence":[{"sourceId":"s1","quote":"荆棘之城"}]},
              {"name":"author","value":"其他作者","evidence":[{"sourceId":"s1","quote":"其他作者"}]}]}]}
            """;
        when(session.complete(any(),any())).thenReturn(new AiCapability.Result(d1,null,"stop",1),new AiCapability.Result(d2,null,"stop",1));
        var diffAuthorRes=service.extract(new InternetEvidenceExtractor.Identity("荆棘之城",null),multi,context,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,diffAuthorRes.extraction().status());
        assertEquals(Set.of("author"),diffAuthorRes.extraction().conflictingFields());

        // 3) 同作者不同出版版本（不同出版社）：继续区分
        when(search.search(any(),any(),eq(List.of(two().get(0))),isNull(),any())).thenReturn(pages("first","荆棘之城 [英]萨拉·沃特斯 上海人民出版社"));
        when(search.search(any(),any(),eq(List.of(two().get(1))),isNull(),any())).thenReturn(pages("second","荆棘之城 萨拉·沃特斯 世纪文景"));
        String e1="""
            {"candidates":[{"fields":[
              {"name":"title","value":"荆棘之城","evidence":[{"sourceId":"s1","quote":"荆棘之城"}]},
              {"name":"author","value":"[英]萨拉·沃特斯","evidence":[{"sourceId":"s1","quote":"[英]萨拉·沃特斯"}]},
              {"name":"publisher","value":"上海人民出版社","evidence":[{"sourceId":"s1","quote":"上海人民出版社"}]}]}]}
            """;
        String e2="""
            {"candidates":[{"fields":[
              {"name":"title","value":"荆棘之城","evidence":[{"sourceId":"s1","quote":"荆棘之城"}]},
              {"name":"author","value":"萨拉·沃特斯","evidence":[{"sourceId":"s1","quote":"萨拉·沃特斯"}]},
              {"name":"publisher","value":"世纪文景","evidence":[{"sourceId":"s1","quote":"世纪文景"}]}]}]}
            """;
        when(session.complete(any(),any())).thenReturn(new AiCapability.Result(e1,null,"stop",1),new AiCapability.Result(e2,null,"stop",1));
        var diffEditionRes=service.extract(new InternetEvidenceExtractor.Identity("荆棘之城","萨拉·沃特斯"),multi,context,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,diffEditionRes.extraction().status());
        assertEquals(Set.of("publisher"),diffEditionRes.extraction().conflictingFields());
    }

}
