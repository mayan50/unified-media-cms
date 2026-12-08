package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BookMetadataResolutionTest {
    private static final String ANNOUNCEMENT = "新书委决难下，不知开哪一本好，还请诸位读者品评一二，帮我做个选择。";

    @Test void standaloneAnnouncementDoesNotCompleteSummaryOrEraseSourceEvidence() {
        var fields=Map.of("title",FieldValue.of("天鹏纵横",Confidence.HIGH),
                "summary",FieldValue.of(ANNOUNCEMENT,Confidence.HIGH));
        var source=new EnrichmentResult("qidian",fields,100);
        var draft=new AssetDraft();
        var result=BookMetadataResolution.resolve(List.of(source),draft,new BookDetailDraft(),List.of("summary"),false);
        assertEquals("天鹏纵横",draft.getTitle());
        assertNull(draft.getSummary());
        assertEquals(List.of("summary"),result.missing().stream().map(MetadataCompletenessChecker.MissingMetadataField::field).toList());
        assertEquals(ANNOUNCEMENT,source.fields().get("summary").value());
        assertEquals(List.of("summary"),new MetadataSupplementPolicy(true,List.of("summary"))
                .missingFields(BookMetadataResolution.snapshotFinalValues(draft,new BookDetailDraft(),result.metadata())));
    }

    @Test void lowerPrioritySynopsisCanFillAnAnnouncementAndBodyAnalysisCanFillTheGap() {
        var source=new EnrichmentResult("qidian",Map.of("summary",FieldValue.of(ANNOUNCEMENT,Confidence.HIGH)),100);
        var synopsis="少年误入妖怪世界，逐渐发现自己的身世。";
        var draft=new AssetDraft();var detail=new BookDetailDraft();
        BookMetadataResolution.resolve(List.of(source,new EnrichmentResult("other",Map.of(
                "summary",FieldValue.of(synopsis,Confidence.HIGH)),1)),draft,detail,List.of(),false);
        assertEquals(synopsis,draft.getSummary());
        var empty=new AssetDraft();
        BookMetadataResolution.resolve(List.of(source),empty,detail,List.of(),false);
        BookMetadataResolution.resolve(List.of(new EnrichmentResult("book-content-analysis",Map.of(
                "summary",FieldValue.of(synopsis,Confidence.MEDIUM)),-1000)),empty,detail,List.of(),false);
        assertEquals(synopsis,empty.getSummary());
    }

    @Test void synopsisMentioningNewBooksAndManualValuesAreNotDiscarded() {
        for(String synopsis:List.of("新书发布后，作家发现书中的人物出现在现实。",ANNOUNCEMENT+"\n少年误入妖怪世界，寻找身世。")) {
            var draft=new AssetDraft();
            BookMetadataResolution.resolve(List.of(new EnrichmentResult("source",Map.of(
                    "summary",FieldValue.of(synopsis,Confidence.HIGH)))),draft,new BookDetailDraft(),List.of(),false);
            assertEquals(synopsis,draft.getSummary());
        }
        var draft=new AssetDraft();draft.setSummaryLock(ANNOUNCEMENT);
        BookMetadataResolution.resolve(List.of(new EnrichmentResult("source",Map.of(
                "summary",FieldValue.of("其他简介",Confidence.HIGH)))),draft,new BookDetailDraft(),List.of(),false);
        assertEquals(ANNOUNCEMENT,draft.getSummary());
        var lockedCandidate=new AssetDraft();
        BookMetadataResolution.resolve(List.of(new EnrichmentResult("manual",Map.of(
                "summary",new FieldValue(ANNOUNCEMENT,Confidence.HIGH,null,true)))),lockedCandidate,new BookDetailDraft(),List.of(),false);
        assertEquals(ANNOUNCEMENT,lockedCandidate.getSummary());
    }
    @Test void publicationIdentityAndCreatorRolesSurviveResolution() {
        var draft=new AssetDraft();var detail=new BookDetailDraft();
        var credits=List.of(Map.of("name","乔治·伽莫夫","role","AUTHOR"),Map.of("name","阳曦","role","TRANSLATOR"));
        var result=BookMetadataResolution.resolve(List.of(new EnrichmentResult("publication",Map.of(
                "isbn",FieldValue.of("9787201151304",Confidence.HIGH),
                "creators",FieldValue.of(credits,Confidence.HIGH)))),draft,detail,List.of(),false);
        assertEquals("9787201151304",result.metadata().fields().get("isbn").value());
        assertEquals("阳曦",result.metadata().fields().get("translator").value());
        assertEquals(List.of("乔治·伽莫夫"),draft.getPendingCreators().get(CreatorRole.AUTHOR));
        assertEquals(List.of("阳曦"),draft.getPendingCreators().get(CreatorRole.TRANSLATOR));
    }

    @Test void publicationFieldsRespectManualLocksAndMissingSourceValues() {
        var draft=new AssetDraft();draft.getCurrentCreators().put(CreatorRole.AUTHOR,List.of("人工作者"));
        draft.getLockedFields().add("author");
        var detail=new BookDetailDraft();detail.setExtraData(new LinkedHashMap<>(Map.of("isbn","9780131103627","translator","人工译者")));
        detail.getLockedFields().addAll(Set.of("isbn","translator"));
        var result=BookMetadataResolution.resolve(List.of(new EnrichmentResult("publication",Map.of(
                "isbn",FieldValue.of("9787201151304",Confidence.HIGH),
                "creators",FieldValue.of(List.of(Map.of("name","来源作者","role","AUTHOR"),
                        Map.of("name","来源译者","role","TRANSLATOR")),Confidence.HIGH)))),draft,detail,List.of(),false);
        assertEquals("9780131103627",result.metadata().fields().get("isbn").value());
        assertEquals("人工译者",result.metadata().fields().get("translator").value());
        assertNull(draft.getPendingCreators().get(CreatorRole.AUTHOR));
        assertNull(draft.getPendingCreators().get(CreatorRole.TRANSLATOR));
        BookMetadataResolution.resolve(List.of(new EnrichmentResult("empty",Map.of())),draft,detail,List.of(),false);
        assertEquals("9780131103627",detail.getExtraData().get("isbn"));
    }

    @Test void creatorLockAlsoProtectsTheScalarTranslator() {
        var draft=new AssetDraft();draft.getLockedFields().add("creators");
        var detail=new BookDetailDraft();detail.setExtraData(new LinkedHashMap<>(Map.of("translator","人工译者")));
        var result=BookMetadataResolution.resolve(List.of(new EnrichmentResult("publication",Map.of(
                "translator",FieldValue.of("来源译者",Confidence.HIGH)))),draft,detail,List.of(),false);
        assertEquals("人工译者",result.metadata().fields().get("translator").value());
    }

    @Test void taxonomySourceEvidenceSurvivesWinnerSelectionWithoutUnioningAdoptedTerms() {
        var draft=new AssetDraft();var detail=new BookDetailDraft();
        var a=new EnrichmentResult("jjwxc",Map.of("categories",FieldValue.of(List.of("Girls’ Love"),Confidence.HIGH)),10);
        var b=new EnrichmentResult("other",Map.of("categories",FieldValue.of(List.of("科幻"),Confidence.HIGH)),0);
        var result=BookMetadataResolution.resolve(List.of(a,b),draft,detail,List.of(),false);
        assertEquals(Set.of("百合"),draft.getPendingCategoryNames());
        var sources=BookTaxonomy.observations(((Map<?,?>)result.metadata().fields().get("extraData").value()).get(BookTaxonomy.SOURCES));
        assertEquals(2,sources.size());
        assertEquals(Set.of("jjwxc","other"),sources.stream().map(BookTaxonomy.Observation::source).collect(java.util.stream.Collectors.toSet()));
        assertEquals(List.of("Girls’ Love"),sources.get(0).terms());
        BookMetadataResolution.resolve(List.of(a,b),draft,detail,List.of(),false);
        assertEquals(2,BookTaxonomy.observations(detail.getExtraData().get(BookTaxonomy.SOURCES)).size());
    }
    @Test void libraryGlSpellingIsAdoptedWhileExtensionRawTermRemainsInspectable() {
        // 库内已有真实词形 GL：边界按库词采用 GL（Girls' Love 是历史别名，绝不优先），
        // 完整解析合并后有效词形仍是 GL，来源原词 Girls' Love 仅留证、不进采用字段。
        var draft=new AssetDraft();draft.setCurrentCategories(Set.of("GL"));var detail=new BookDetailDraft();
        var accepted=new OrganizerMetadataView(Map.of(),Set.of(),false,
                        new BookMetadataVocabulary(List.of("GL"),List.of()))
                .accept(new EnrichmentResult("extension.fixture",Map.of("categories",
                        new FieldValue(List.of("Girls' Love"),Confidence.MEDIUM,"https://x.test/book",false))),
                        "extension.fixture");
        assertEquals(List.of("GL"),accepted.fields().get("categories").value());
        var result=BookMetadataResolution.resolve(List.of(accepted),draft,detail,List.of(),false);
        assertEquals(Set.of("GL"),draft.getCurrentCategories());
        assertTrue(draft.getPendingCategoryNames().isEmpty());
        assertEquals(List.of("GL"),result.metadata().fields().get("categories").value());
        var sources=BookTaxonomy.observations(((Map<?,?>)result.metadata().fields().get("extraData").value())
                .get(BookTaxonomy.SOURCES));
        assertEquals("extension.fixture",sources.get(0).source());
        assertEquals(List.of("Girls' Love"),sources.get(0).terms());
        assertEquals("https://x.test/book",sources.get(0).url());
    }

    @Test void lockedCategoriesKeepUserChoiceWhileSourceTermsRemainInspectable() {
        var draft=new AssetDraft();draft.setCategoriesLock(Set.of("人工分类"));var detail=new BookDetailDraft();
        BookMetadataResolution.resolve(List.of(new EnrichmentResult("jjwxc",Map.of("categories",FieldValue.of(List.of("GL"),Confidence.HIGH)))),draft,detail,List.of(),false);
        assertEquals(Set.of("人工分类"),draft.getPendingCategoryNames());
        assertEquals(List.of("GL"),BookTaxonomy.observations(detail.getExtraData().get(BookTaxonomy.SOURCES)).get(0).terms());
    }

    @Test void storedAuthorProfilesWithAbsentOptionalLinksRemainUsableWithoutChangingStoredData() {
        var profile=new LinkedHashMap<String,Object>();profile.put("name","作者");profile.put("source","jjwxc");
        profile.put("url",null);profile.put("avatarUrl",null);profile.put("biography","保留的简介");
        var book=new BookDetailDraft();book.setExtraData(new LinkedHashMap<>(Map.of("authorProfiles",List.of(profile))));
        var result=BookMetadataResolution.resolve(List.of(),new AssetDraft(),book,List.of(),false);
        var expected=Map.of("name","作者","source","jjwxc","biography","保留的简介");
        assertEquals(List.of(expected),result.metadata().fields().get("authorProfiles").value());
        assertTrue(profile.containsKey("url"));assertNull(profile.get("url"));
        var stored=new com.unifiedmedia.cms.entity.BookWorkMetadata();stored.setExtraData(book.getExtraData());
        var sourceData=org.mockito.Mockito.mock(com.unifiedmedia.cms.content.BookVersionSourceDataService.class);
        org.mockito.Mockito.when(sourceData.fields(stored)).thenReturn(Map.of());
        var service=new com.unifiedmedia.cms.content.BookVersionMetadataService(null,null,null,null,null,null,null,null,sourceData,null,null,null);
        var values=service.effectiveFields(stored);
        var fields=new LinkedHashMap<String,FieldValue>();values.forEach((key,value)->fields.put(key,FieldValue.of(value,Confidence.HIGH)));
        assertDoesNotThrow(()->com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata.of(fields));
        assertTrue(stored.getExtraData().get("authorProfiles") instanceof List<?>);
    }
    @Test void authorProfilesReachPersistableExtrasOnlyForAcceptedAuthorAndRespectLocks() {
        var profile=Map.of("name","小林","source","jjwxc","url","https://www.jjwxc.net/oneauthor.php?authorid=123","biography","公开简介");
        var fields=new LinkedHashMap<String,FieldValue>();fields.put("authorProfiles",FieldValue.of(List.of(profile),Confidence.HIGH));fields.put("author",FieldValue.of("小林",Confidence.HIGH));
        var book=new BookDetailDraft();var draft=new AssetDraft();draft.setTitle("书");
        var result=BookMetadataResolution.resolve(List.of(new EnrichmentResult("jjwxc",fields)),draft,book,List.of(),false);
        assertEquals(List.of(profile),((Map<?,?>)result.metadata().fields().get("extraData").value()).get("authorProfiles"));
        var locked=new AssetDraft();locked.addCreator(CreatorRole.AUTHOR,"人工作者");locked.getLockedFields().add("creators");
        var other=new BookDetailDraft();other.setExtraData(new LinkedHashMap<>());BookMetadataResolution.resolve(List.of(new EnrichmentResult("jjwxc",fields)),locked,other,List.of(),false);
        assertFalse(other.getExtraData().containsKey("authorProfiles"));
        var lockedBook=new BookDetailDraft();lockedBook.setExtraData(new LinkedHashMap<>());lockedBook.getLockedFields().add("authorProfiles");
        BookMetadataResolution.resolve(List.of(new EnrichmentResult("jjwxc",fields)),draft,lockedBook,List.of(),false);
        assertFalse(lockedBook.getExtraData().containsKey("authorProfiles"));
    }
    @Test void fieldsResolveWithoutTaskContext() {
        var draft = new AssetDraft();
        var result = BookMetadataResolution.resolve(List.of(
                new EnrichmentResult("file", Map.of("title", FieldValue.of("文件标题", Confidence.MEDIUM))),
                new EnrichmentResult("source", Map.of("title", FieldValue.of("来源标题", Confidence.HIGH)))),
                draft, new BookDetailDraft(), null, false);
        assertEquals("来源标题", result.metadata().title());
        assertEquals("来源标题", draft.getTitle());
        assertTrue(result.missing().isEmpty());
    }
    @Test void lockedIdentityIsPreservedAndNotAttributedToSource() {
        var draft = new AssetDraft(); draft.setTitleLock("人工标题");
        var result = BookMetadataResolution.resolve(List.of(new EnrichmentResult("source",
                Map.of("title", FieldValue.of("来源标题", Confidence.HIGH)))), draft, new BookDetailDraft(), null, false);
        assertEquals("人工标题", result.metadata().title());
        assertTrue(result.metadata().fields().get("title").locked());
        assertNull(result.metadata().fields().get("title").sourceUrl());
    }
    @Test void missingRequiredInformationIsStructuredNotCompletion() {
        var result = BookMetadataResolution.resolve(List.of(), new AssetDraft(), new BookDetailDraft(),
                List.of("title", "author"), false);
        assertEquals(Set.of("title", "author"), result.missing().stream().map(MetadataCompletenessChecker.MissingMetadataField::field)
                .collect(java.util.stream.Collectors.toSet()));
    }
    @Test void explicitEmptyRequirementsDoNotInventMissingFields() {
        var result = BookMetadataResolution.resolve(List.of(), new AssetDraft(), new BookDetailDraft(), List.of(), false);
        assertTrue(result.missing().isEmpty());
    }

    @Test void lockedEmptySelectionsSurviveAdoptionAndResolutionAgainstExtractedContent() {
        // P2-1 全链路回归：人工清空并锁定的简介/标签沿 selected-metadata 通道穿过
        // BookSelectedMetadata.adopt → BookMetadataResolution，文件提取出的非空简介/标签不得重新填回；
        // 非空锁值照常胜出，选定资料未携带的未锁定字段仍由提取补缺。
        var extracted = List.of(new EnrichmentResult("reader", Map.of(
                "title", FieldValue.of("提取书名", Confidence.HIGH),
                "summary", FieldValue.of("提取简介", Confidence.HIGH),
                "tags", FieldValue.of(List.of("提取标签"), Confidence.HIGH),
                "tagline", FieldValue.of("提取标语", Confidence.HIGH)), 100));
        var selectedFields = new LinkedHashMap<String, FieldValue>();
        selectedFields.put("title", FieldValue.locked("人工书名", Confidence.HIGH));
        selectedFields.put("summary", FieldValue.locked("", Confidence.HIGH));
        selectedFields.put("tags", FieldValue.locked(List.of(), Confidence.HIGH));
        var selection = new SelectedMetadata("reprocess-reuse", null, selectedFields);
        var file = VfsFile.builder().remotePath("/book.txt").contentHash("a".repeat(64)).build();
        var snapshot = new BookSelectedMetadata.Snapshot("/book.txt", "a".repeat(64), selection);

        var adopted = BookSelectedMetadata.adopt(snapshot, file, extracted, new ArtifactSourceRegistry()).metadata();
        var draft = new AssetDraft();
        var detail = new BookDetailDraft();
        var result = BookMetadataResolution.resolve(List.of(adopted), draft, detail, List.of(), false);

        assertEquals("人工书名", draft.getTitle());
        assertEquals("", draft.getSummary());
        assertTrue(draft.getPendingTagNames().isEmpty());
        assertTrue(draft.getLockedFields().containsAll(Set.of("title", "summary", "tags")));
        // 未锁定且选定资料未携带的字段，提取值照常补缺、不加锁。
        assertEquals("提取标语", draft.getTagline());
        assertFalse(draft.getLockedFields().contains("tagline"));
        // 输出层保留空锁：注册阶段据此落锁并保持空值，而不是当成“无数据”丢弃。
        assertTrue(result.metadata().fields().get("summary").locked());
        assertEquals("", result.metadata().fields().get("summary").value());
        assertTrue(result.metadata().fields().get("tags").locked());
        assertEquals(List.of(), result.metadata().fields().get("tags").value());
        assertEquals("人工书名", result.metadata().fields().get("title").value());
    }

    @Test void higherPriorityLockedNonEmptyBeatsLowerPriorityLockedEmpty() {
        // 回归四（1）：空锁不能无条件胜出。同为锁值时按来源优先级竞争，
        // 高优先级的非空锁值必须压过低优先级的空锁，字段不被清空。
        var highNonEmpty = new EnrichmentResult("curated-high", Map.of(
                "summary", FieldValue.locked("高优先级非空锁值", Confidence.HIGH)), 900);
        var lowEmpty = new EnrichmentResult("manual-low", Map.of(
                "summary", FieldValue.locked("", Confidence.HIGH)), 100);
        var draft = new AssetDraft();
        var result = BookMetadataResolution.resolve(List.of(lowEmpty, highNonEmpty),
                draft, new BookDetailDraft(), List.of(), false);

        assertEquals("高优先级非空锁值", draft.getSummary());
        var summary = result.metadata().fields().get("summary");
        assertEquals("高优先级非空锁值", summary.value());
        assertTrue(summary.locked());
    }

    @Test void higherPriorityLockedEmptyClearsLowerPriorityLockedNonEmpty() {
        // 回归四（2）：反向竞争——高优先级空锁是明确的人工清空意图，压过低优先级非空锁值。
        var lowNonEmpty = new EnrichmentResult("curated-low", Map.of(
                "summary", FieldValue.locked("低优先级非空锁值", Confidence.HIGH)), 100);
        var highEmpty = new EnrichmentResult("manual-high", Map.of(
                "summary", FieldValue.locked("", Confidence.HIGH)), 900);
        var draft = new AssetDraft();
        var result = BookMetadataResolution.resolve(List.of(lowNonEmpty, highEmpty),
                draft, new BookDetailDraft(), List.of(), false);

        assertEquals("", draft.getSummary());
        assertTrue(draft.getLockedFields().contains("summary"));
        var summary = result.metadata().fields().get("summary");
        assertEquals("", summary.value());
        assertTrue(summary.locked());
    }

    @Test void equalPriorityLockedEmptiesCompeteByConfidenceAndStableSourceOrder() {
        // 回归四（3）：同优先级回到置信度、再回到稳定来源 ID 的既有决胜规则；
        // 输入顺序反过来结果也必须一致。
        var emptyFromA = new EnrichmentResult("a-source", Map.of(
                "summary", FieldValue.locked("", Confidence.HIGH)), 500);
        var nonEmptyFromB = new EnrichmentResult("b-source", Map.of(
                "summary", FieldValue.locked("B来源非空锁值", Confidence.HIGH)), 500);
        for (var patches : List.of(List.of(emptyFromA, nonEmptyFromB), List.of(nonEmptyFromB, emptyFromA))) {
            var draft = new AssetDraft();
            var result = BookMetadataResolution.resolve(patches, draft, new BookDetailDraft(), List.of(), false);
            // 同优先级同置信度：来源 ID 字典序 a-source < b-source，空锁稳定胜出并清空。
            assertEquals("", draft.getSummary());
            assertEquals("", result.metadata().fields().get("summary").value());
            assertTrue(result.metadata().fields().get("summary").locked());
        }
        var emptyFromZ = new EnrichmentResult("z-source", Map.of(
                "summary", FieldValue.locked("", Confidence.HIGH)), 500);
        var draft = new AssetDraft();
        var result = BookMetadataResolution.resolve(List.of(emptyFromZ, nonEmptyFromB),
                draft, new BookDetailDraft(), List.of(), false);
        // b-source 字典序更小：非空锁值胜出，空锁不得清场。
        assertEquals("B来源非空锁值", draft.getSummary());
        assertEquals("B来源非空锁值", result.metadata().fields().get("summary").value());
    }

    @Test void lockedEmptyStillBeatsAnyUnlockedNonEmptyRegardlessOfPriority() {
        // 回归四（4）：锁 vs 非锁的既有铁律不变——低优先级空锁仍然清掉高优先级非锁非空值。
        var highUnlocked = new EnrichmentResult("reader-high", Map.of(
                "summary", FieldValue.of("高优先级提取简介", Confidence.HIGH)), 1000);
        var lowLockedEmpty = new EnrichmentResult("manual-low", Map.of(
                "summary", FieldValue.locked("", Confidence.HIGH)), -1000);
        var draft = new AssetDraft();
        var result = BookMetadataResolution.resolve(List.of(highUnlocked, lowLockedEmpty),
                draft, new BookDetailDraft(), List.of(), false);

        assertEquals("", draft.getSummary());
        assertTrue(draft.getLockedFields().contains("summary"));
        assertEquals("", result.metadata().fields().get("summary").value());
        assertTrue(result.metadata().fields().get("summary").locked());
    }

    @Test void lockedEmptiesBeatExtractedContentWhileUnlockedBlanksRemainFillable() {
        // P2-1 解析层边界：合并器先把空值当“无数据”丢弃，只有人工锁定的空值会被重新挂回并清场加锁；
        // 未锁定空白保持省略语义，提取来源仍可补缺。
        var extracted = new EnrichmentResult("reader", Map.of(
                "summary", FieldValue.of("提取简介", Confidence.HIGH),
                "tags", FieldValue.of(List.of("提取标签"), Confidence.HIGH),
                "tagline", FieldValue.of("提取标语", Confidence.HIGH)), 100);
        var manualFields = new LinkedHashMap<String, FieldValue>();
        manualFields.put("summary", FieldValue.locked("", Confidence.HIGH));
        manualFields.put("tags", FieldValue.locked(List.of(), Confidence.HIGH));
        manualFields.put("tagline", FieldValue.of("", Confidence.HIGH)); // 未锁定空白：等同无数据
        var manual = new EnrichmentResult("manual", manualFields, 900);

        var draft = new AssetDraft();
        var result = BookMetadataResolution.resolve(List.of(extracted, manual),
                draft, new BookDetailDraft(), List.of(), false);

        assertEquals("", draft.getSummary());
        assertTrue(draft.getPendingTagNames().isEmpty());
        assertTrue(draft.getLockedFields().contains("summary"));
        assertTrue(draft.getLockedFields().contains("tags"));
        assertEquals("提取标语", draft.getTagline());
        assertFalse(draft.getLockedFields().contains("tagline"));
        assertTrue(result.metadata().fields().get("summary").locked());
        assertEquals("", result.metadata().fields().get("summary").value());
        assertTrue(result.metadata().fields().get("tags").locked());
        assertEquals(List.of(), result.metadata().fields().get("tags").value());
    }
}
