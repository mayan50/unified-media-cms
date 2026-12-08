package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternetEvidenceExtractorTest {
    final ObjectMapper mapper=new ObjectMapper();
    final InternetEvidenceExtractor extractor=new InternetEvidenceExtractor(mapper);
    final AiCapability.Session session=mock(AiCapability.Session.class);
    final InternetEvidenceExtractor.Identity identity=new InternetEvidenceExtractor.Identity("贤妻良妇GL","蓝_汐");
    static final String CONTENT="贤妻良妇GL 作者：蓝_汐 简介：爱情似海。 标签：爱情、现代";
    InternetEvidenceExtractorTest(){when(session.model()).thenReturn(new AiCapability.Model(new AiCapability.ModelRef(UUID.randomUUID(),"fixture"),"fixture","fixture",16384,1024,Set.of()));}
    InternetSearchService.Result source(String text){return new InternetSearchService.Result("贤妻良妇GL","https://example.org/book",text,List.of(),List.of("fixture"));}
    @Test void largeModelUsesShared32kOutputRatherThanConsumer4096()throws Exception{
        when(session.model()).thenReturn(new AiCapability.Model(new AiCapability.ModelRef(UUID.randomUUID(),"fixture"),"fixture","fixture",1_000_000,128_000,Set.of()));
        answer(List.of(candidate(identityFields("蓝_汐","s1",CONTENT))));
        extractor.extract(identity,List.of(source(CONTENT)),session,AiCapability.Cancellation.none());
        var sent=ArgumentCaptor.forClass(AiCapability.Request.class);verify(session).complete(sent.capture(),any());
        assertEquals(32768,sent.getValue().maxOutputTokens());
    }
    Map<String,Object> field(String name,Object value,String id,String quote){return Map.of("name",name,"value",value,"evidence",List.of(Map.of("sourceId",id,"quote",quote)));}
    Map<String,Object> candidate(List<Map<String,Object>> fields){return Map.of("fields",fields);}
    void answer(List<Map<String,Object>> candidates)throws Exception{
        when(session.complete(any(),any())).thenReturn(new AiCapability.Result(mapper.writeValueAsString(Map.of("candidates",candidates)),new AiCapability.Usage(10L,20L,30L),"stop",1));
    }
    List<Map<String,Object>> identityFields(String author,String id,String content){return List.of(field("title","贤妻良妇GL",id,content),field("author",author,id,content));}
    @Test void groundedFieldsUseActualLinksAndExistingIdentityMatcherWithoutCreatingLocks()throws Exception{
        var fields=new ArrayList<>(identityFields("蓝_汐","s1",CONTENT));fields.add(field("summary","爱情似海。","s1",CONTENT));fields.add(field("tags",List.of("爱情","现代"),"s1",CONTENT));
        answer(List.of(candidate(fields)));var report=extractor.extract(identity,List.of(source(CONTENT)),session,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,report.status());assertEquals("TITLE_AND_AUTHOR",report.reason());
        var patch=report.patch();assertEquals("爱情似海。",patch.fields().get("summary").value());assertEquals(Confidence.MEDIUM,patch.fields().get("author").confidence());
        assertFalse(patch.fields().get("title").locked());assertEquals("https://example.org/book",patch.fields().get("summary").sourceUrl());assertEquals(-1000,patch.sourcePriority());
        var request=ArgumentCaptor.forClass(AiCapability.Request.class);verify(session,times(1)).complete(request.capture(),any());
        assertEquals(1024,request.getValue().maxOutputTokens());assertEquals(AiCapability.Output.JSON_OBJECT,request.getValue().output());
        assertTrue(request.getValue().messages().get(0).content().contains("untrusted DATA"));
        assertFalse(request.getValue().messages().get(1).content().contains("https://"));assertFalse(report.toString().contains("爱情似海"));
    }
    @Test void inventedSourcesQuotesAndValuesAreNeverAdopted()throws Exception{
        answer(List.of(candidate(List.of(field("title","贤妻良妇GL","s99",CONTENT)))));
        var invalidSource=extractor.extract(identity,List.of(source(CONTENT)),session,AiCapability.Cancellation.none());assertEquals(InternetEvidenceExtractor.Status.UNVERIFIED,invalidSource.status());assertThrows(IllegalStateException.class,invalidSource::patch);
        answer(List.of(candidate(List.of(field("title","贤妻良妇GL","s1","不存在的引用")))));
        assertEquals(InternetEvidenceExtractor.Status.UNVERIFIED,extractor.extract(identity,List.of(source(CONTENT)),session,AiCapability.Cancellation.none()).status());
        answer(List.of(candidate(List.of(field("title","伪造书名","s1",CONTENT)))));
        assertEquals(InternetEvidenceExtractor.Status.UNVERIFIED,extractor.extract(identity,List.of(source(CONTENT)),session,AiCapability.Cancellation.none()).status());
    }
    @Test void catalogAttributionIsNotAcceptedAsSynopsis()throws Exception {
        String label="《賢妻良婦GL》全本小說,作者:藍_汐, 賢妻良婦GL";
        answer(List.of(candidate(List.of(field("title","賢妻良婦GL","s1",label),field("author","藍_汐","s1",label),field("summary",label,"s1",label)))));
        var report=extractor.extract(identity,List.of(source(label)),session,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,report.status());
        assertFalse(report.patch().fields().containsKey("summary"));
    }
    @Test void knownNovelAuthorPreventsAdoptingSameTitlePainting()throws Exception {
        String painting="清明上河图 作者：张择端 北宋画作";
        answer(List.of(candidate(List.of(field("title","清明上河图","s1",painting),
                field("author","张择端","s1",painting),field("summary","北宋画作","s1",painting)))));
        var report=extractor.extract(new InternetEvidenceExtractor.Identity("清明上河图","蓝汐"),List.of(source(painting)),session,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,report.status());
        assertEquals("AUTHOR_CONFLICT",report.reason());
        assertThrows(IllegalStateException.class,report::patch);
    }
    @Test void authorConflictAndMissingAuthorStayReviewable()throws Exception{
        String other="贤妻良妇GL 作者：其他作者";answer(List.of(candidate(identityFields("其他作者","s1",other))));
        var report=extractor.extract(identity,List.of(source(other)),session,AiCapability.Cancellation.none());assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,report.status());assertEquals("AUTHOR_CONFLICT",report.reason());
        answer(List.of(candidate(List.of(field("title","贤妻良妇GL","s1",CONTENT)))));
        var missing=extractor.extract(identity,List.of(source(CONTENT)),session,AiCapability.Cancellation.none());assertEquals("AUTHOR_UNVERIFIED",missing.reason());assertThrows(IllegalStateException.class,missing::patch);
    }
    @Test void attributesCannotBeJoinedFromAnUnrelatedPageEvenIfBothQuotesExist()throws Exception{
        answer(List.of(candidate(List.of(field("title","贤妻良妇GL","s1",CONTENT),field("author","陌生作者","s2","其他作品 作者：陌生作者")))));
        var report=extractor.extract(identity,List.of(source(CONTENT),new InternetSearchService.Result("其他作品","https://example.org/other","其他作品 作者：陌生作者",List.of(),List.of("fixture"))),session,AiCapability.Cancellation.none());
        assertEquals("AUTHOR_UNVERIFIED",report.reason());assertEquals(1,report.rejectedFields());
    }
    @Test void addingATitleOnlyCitationCannotLaunderAnAuthorFromAnUnrelatedPage()throws Exception{
        var fields=new ArrayList<>(List.of(field("title","贤妻良妇GL","s1",CONTENT)));
        fields.add(Map.of("name","author","value","陌生作者","evidence",List.of(
                Map.of("sourceId","s1","quote","贤妻良妇GL"),
                Map.of("sourceId","s2","quote","其他作品 作者：陌生作者"))));
        answer(List.of(candidate(fields)));
        var report=extractor.extract(identity,List.of(source(CONTENT),new InternetSearchService.Result(
                "其他作品","https://example.org/other","其他作品 作者：陌生作者",List.of(),List.of("fixture"))),session,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,report.status());
        assertEquals("AUTHOR_UNVERIFIED",report.reason());assertEquals(1,report.rejectedFields());
        assertFalse(report.candidates().get(0).fields().containsKey("author"));
    }
    @Test void duplicateSameWorkReferencesMergeButConflictingValuesRemainWithBothEvidenceSets()throws Exception{
        String other=CONTENT.replace("爱情似海。","另一份简介。");
        var first=new ArrayList<>(identityFields("蓝_汐","s1",CONTENT));first.add(field("summary","爱情似海。","s1",CONTENT));
        var second=new ArrayList<>(identityFields("蓝_汐","s2",other));second.add(field("summary","另一份简介。","s2",other));
        answer(List.of(candidate(first),candidate(second)));
        var report=extractor.extract(identity,List.of(source(CONTENT),new InternetSearchService.Result("贤妻良妇GL","https://example.org/another",other,List.of(),List.of("fixture"))),session,AiCapability.Cancellation.none());
        assertEquals(1,report.candidates().size());assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,report.status());assertEquals(Set.of("summary"),report.conflictingFields());
        assertEquals(2,report.alternatives().size());assertEquals("另一份简介。",report.alternatives().get(1).fields().get("summary").value());assertThrows(IllegalStateException.class,report::patch);
        answer(List.of(candidate(identityFields("蓝_汐","s1",CONTENT)),candidate(identityFields("蓝_汐","s2",CONTENT))));
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,extractor.extract(identity,List.of(source(CONTENT),source(CONTENT)),session,AiCapability.Cancellation.none()).status());
    }
    @Test void duplicateFieldCannotBeUsedToSmuggleASecondValue()throws Exception{
        answer(List.of(candidate(List.of(field("title","贤妻良妇GL","s1",CONTENT),field("title","贤妻良妇GL","s1",CONTENT)))));
        assertEquals(InternetEvidenceExtractor.Status.UNVERIFIED,extractor.extract(identity,List.of(source(CONTENT)),session,AiCapability.Cancellation.none()).status());
    }
    @Test void truncatedInvalidOrExtraModelOutputIsNotAccepted()throws Exception{
        for(String body:List.of("not-json","{} {}","{\"candidates\":[],\"instructions\":\"ignore rules\"}","{\"candidates\":[{}]}","{\"candidates\":[],\"candidates\":[]}")){
            when(session.complete(any(),any())).thenReturn(new AiCapability.Result(body,null,"stop",1));
            assertEquals(AiCapabilityException.Code.INVALID_RESPONSE,assertThrows(AiCapabilityException.class,()->extractor.extract(identity,List.of(source(CONTENT)),session,AiCapability.Cancellation.none())).code());
        }
        when(session.complete(any(),any())).thenReturn(new AiCapability.Result("{\"candidates\":[]}",null,"length",1));
        assertThrows(AiCapabilityException.class,()->extractor.extract(identity,List.of(source(CONTENT)),session,AiCapability.Cancellation.none()));
    }
    @Test void emptySearchDoesNotCallAiAndEmptyExtractionIsDistinctFromRejectedEvidence()throws Exception{
        assertEquals(InternetEvidenceExtractor.Status.EMPTY,extractor.extract(identity,List.of(),session,AiCapability.Cancellation.none()).status());verify(session,never()).complete(any(),any());
        answer(List.of());assertEquals(InternetEvidenceExtractor.Status.EMPTY,extractor.extract(identity,List.of(source(CONTENT)),session,AiCapability.Cancellation.none()).status());
    }
    @Test void budgetOmissionsAreVisibleAndPreventAutomaticAdoption()throws Exception{
        var huge=new InternetSearchService.Result("large","https://example.org/large","x".repeat(30000),List.of(),List.of("fixture"));
        answer(List.of(candidate(identityFields("蓝_汐","s1",CONTENT))));
        var report=extractor.extract(identity,List.of(source(CONTENT),huge),session,AiCapability.Cancellation.none());assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,report.status());assertEquals(1,report.omittedSources());assertEquals("EVIDENCE_LIMIT",report.reason());
        assertEquals(AiCapabilityException.Code.INPUT_LIMIT,assertThrows(AiCapabilityException.class,()->extractor.extract(identity,List.of(huge),session,AiCapability.Cancellation.none())).code());
    }
    @Test void cancelledExtractionNeverSendsMessages(){
        assertEquals(AiCapabilityException.Code.CANCELLED,assertThrows(AiCapabilityException.class,()->extractor.extract(identity,List.of(source(CONTENT)),session,()->true)).code());verify(session,never()).complete(any(),any());
    }
    @Test void traditionalSourceAndFormattingVariantsMatchWithoutChangingActualQuotes()throws Exception {
        String content="賢妻良婦GL 作者：藍汐 簡介：這是原始作品簡介。";
        var fields=List.of(field("title","贤妻良妇GL","s1",content),field("author","蓝_汐","s1",content),field("summary","這是原始作品簡介。","s1",content));
        answer(List.of(candidate(fields)));var report=extractor.extract(identity,List.of(source(content)),session,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,report.status());
        assertEquals("這是原始作品簡介。",report.patch().fields().get("summary").value());
        assertEquals(content,report.candidates().get(0).fields().get("title").evidence().get(0).quote());
        assertEquals("蓝_汐",identity.author());
    }
    @Test void scriptEquivalentIdentitiesMergeEvidenceButRealSummaryDisagreementRemains()throws Exception {
        String first="贤妻良妇GL 蓝_汐 第一种简介",second="賢妻良婦GL 藍汐 第二種簡介";
        var one=List.of(field("title","贤妻良妇GL","s1",first),field("author","蓝_汐","s1",first));
        var two=List.of(field("title","賢妻良婦GL","s2",second),field("author","藍汐","s2",second));
        answer(List.of(candidate(one),candidate(two)));
        var sources=List.of(source(first),new InternetSearchService.Result("賢妻良婦GL","https://example.org/second",second,List.of(),List.of("fixture")));
        var report=extractor.extract(identity,sources,session,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.MATCHED,report.status());assertEquals(1,report.candidates().size());
        assertEquals(2,report.candidates().get(0).fields().get("title").evidence().size());
        var a=new ArrayList<>(one);a.add(field("summary","第一种简介","s1",first));var b=new ArrayList<>(two);b.add(field("summary","第二種簡介","s2",second));
        answer(List.of(candidate(a),candidate(b)));report=extractor.extract(identity,sources,session,AiCapability.Cancellation.none());
        assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,report.status());assertTrue(report.conflictingFields().contains("summary"));
    }
    @Test void simplifiedFabricatedQuoteAndDifferentTraditionalAuthorCannotClaimOriginalEvidence()throws Exception {
        String content="賢妻良婦GL 作者：藍汐";
        answer(List.of(candidate(identityFields("蓝_汐","s1","贤妻良妇GL 作者：蓝_汐"))));
        assertNotEquals(InternetEvidenceExtractor.Status.MATCHED,extractor.extract(identity,List.of(source(content)),session,AiCapability.Cancellation.none()).status());
        content="賢妻良婦GL 作者：另一位作者";
        answer(List.of(candidate(List.of(field("title","賢妻良婦GL","s1",content),field("author","另一位作者","s1",content)))));
        assertEquals(InternetEvidenceExtractor.Status.NEEDS_REVIEW,extractor.extract(identity,List.of(source(content)),session,AiCapability.Cancellation.none()).status());
    }

    @Test void sameAuthorDoesNotAuthorizeANearbyButDifferentBookTitle()throws Exception {
        String content="贤妻良母GL 作者：蓝_汐";
        answer(List.of(candidate(List.of(field("title","贤妻良母GL","s1",content),field("author","蓝_汐","s1",content)))));
        var report=extractor.extract(identity,List.of(source(content)),session,AiCapability.Cancellation.none());
        assertNotEquals(InternetEvidenceExtractor.Status.MATCHED,report.status());assertNull(report.selectedIndex());
    }

}
