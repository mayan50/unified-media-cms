package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookTaskMetadataStageTest {
    @Test void explicitSelectionReplacesExtractedAuthorsIncludingCoauthorsWithoutCreatingLocks(){
        state.asset().addCreator(CreatorRole.AUTHOR,"文件作者");
        state.asset().setCurrentCreators(Map.of(CreatorRole.AUTHOR,List.of("旧作者"),CreatorRole.EDITOR,List.of("编辑")));
        var selected=new BookSelectedMetadata.Snapshot("/book.txt",state.inputHash(),new SelectedMetadata("fixture","1",Map.of(
                "title",FieldValue.of("选用作品",Confidence.HIGH),"author",FieldValue.of("选定作者",Confidence.HIGH),
                "creators",FieldValue.of(List.of(Map.of("role","AUTHOR","name","选定作者"),Map.of("role","AUTHOR","name","共同作者")),Confidence.HIGH))));
        when(drafts.commit(state)).thenReturn(state);
        var result=stage.select(state,VfsFile.builder().remotePath("/book.txt").contentHash(state.inputHash()).build(),selected,List.of(),List.of(),false,new ArtifactSourceRegistry(),()->{});
        assertEquals("选定作者",state.asset().getAuthor());
        assertEquals(List.of("选定作者","共同作者"),state.asset().getPendingCreators().get(CreatorRole.AUTHOR));
        assertEquals(List.of("编辑"),state.asset().getCurrentCreators().get(CreatorRole.EDITOR));
        assertEquals("选定作者",result.resolution().metadata().fields().get("author").value());
        assertTrue(state.asset().getLockedFields().isEmpty());verifyNoInteractions(recovery);
    }

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"author","creators","automation"})
    void explicitSelectionCannotFillAnExplicitlyClearedLockedAuthor(String lock){
        if(lock.equals("automation"))state.asset().setAutomationLocked(true);else state.asset().getLockedFields().add(lock);
        var selected=new BookSelectedMetadata.Snapshot("/book.txt",state.inputHash(),new SelectedMetadata("fixture","1",Map.of("author",FieldValue.of("选定作者",Confidence.HIGH))));
        when(drafts.commit(state)).thenReturn(state);
        var result=stage.select(state,VfsFile.builder().remotePath("/book.txt").contentHash(state.inputHash()).build(),selected,List.of(),List.of(),false,new ArtifactSourceRegistry(),()->{});
        assertNull(state.asset().getAuthor());assertEquals(lock.equals("automation")?Set.of():Set.of(lock),state.asset().getLockedFields());
        assertFalse(result.resolution().metadata().fields().containsKey("author"));
    }

    @Test void selectedResultCompletesAuthorsWithoutRepeatingBookLookup() {
        var completion=mock(AuthorProfileEnrichment.class);
        var reference=Map.of("name","选定作者","source","jjwxc","sourceId","123","url","https://www.jjwxc.net/oneauthor.php?authorid=123");
        var full=new LinkedHashMap<>(reference);full.put("biography","已有介绍");
        when(completion.complete(eq("jjwxc"),any(),any())).thenAnswer(call->{
            var raw=call.<BookMetadataPlugin.Result>getArgument(1);var fields=new LinkedHashMap<>(raw.fields());fields.put("authorProfiles",FieldValue.of(List.of(full),Confidence.HIGH));
            return new BookMetadataPlugin.Result(raw.status(),fields,null,true,List.of(),null);
        });
        var selected=new BookSelectedMetadata.Snapshot("/book.txt",state.inputHash(),new SelectedMetadata("jjwxc","1",Map.of(
                "title",FieldValue.of("书名",Confidence.HIGH),"author",FieldValue.of("选定作者",Confidence.HIGH),"authorProfiles",FieldValue.of(List.of(reference),Confidence.HIGH))));
        when(drafts.commit(state)).thenReturn(state);
        var result=new BookTaskMetadataStage(recovery,drafts,completion).select(state,VfsFile.builder().remotePath("/book.txt").contentHash(state.inputHash()).build(),selected,List.of(),List.of(),false,new ArtifactSourceRegistry(),()->{});
        assertEquals(List.of(full),((Map<?,?>)result.resolution().metadata().fields().get("extraData").value()).get("authorProfiles"));verifyNoInteractions(recovery);
    }
    private final BookMetadataRecovery recovery = mock(BookMetadataRecovery.class);
    private final BookTaskDrafts drafts = mock(BookTaskDrafts.class);
    private final BookTaskMetadataStage stage = new BookTaskMetadataStage(recovery,drafts);
    private final BookTaskDrafts.State state = new BookTaskDrafts.State(UUID.randomUUID(),UUID.randomUUID(),
            UUID.randomUUID(),null,"a".repeat(64),new AssetDraft(),new BookDetailDraft());
    private final BookMetadataLookupPlan lookup = new BookMetadataLookupPlan(List.of(
            new BookMetadataLookupPlan.Query(new BookMetadataStage.SourcePlan("a","plugin-a","1"),"书名",null,null,null,5,Map.of()),
            new BookMetadataLookupPlan.Query(new BookMetadataStage.SourcePlan("b","plugin-b","1"),"书名",null,null,null,1,Map.of())));

    private BookMetadataStage.SourceResult found(String source,String title) {
        return new BookMetadataStage.SourceResult(source,new BookMetadataPlugin.Result(BookMetadataPlugin.Status.FOUND,
                Map.of("title",FieldValue.of(title,Confidence.HIGH)),null,true,List.of(),null));
    }

    @Test void appliesFrozenPrioritiesAndCommitsOnlyAfterLookup() throws Exception {
        when(recovery.execute(eq(lookup),any(),any())).thenReturn(new BookMetadataStage.Result(List.of(found("a","优先标题"),found("b","其他标题")),false));
        when(drafts.commit(state)).thenReturn(state);
        var result = stage.execute(state,lookup,List.of("author"),false,()->{});
        assertEquals("优先标题",result.resolution().metadata().title());
        assertEquals("author",result.resolution().missing().get(0).field());
        var order = inOrder(recovery,drafts);
        order.verify(recovery).execute(eq(lookup),eq(lookup.scope(state.runId(),state.taskId(),state.inputHash())),any());
        order.verify(drafts).commit(state);
    }

    @Test void pendingSelectionDoesNotAdoptEarlierSourcesOrCommit() throws Exception {
        var pending = new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
                new SourceArbitrationRequest("b","书名",null,2,List.of("书名")));
        when(recovery.execute(eq(lookup),any(),any())).thenReturn(new BookMetadataStage.Result(
                List.of(found("a","候选标题"),new BookMetadataStage.SourceResult("b",pending)),true));
        var result = stage.execute(state,lookup,List.of(),false,()->{});
        assertNull(result.resolution()); assertNull(state.asset().getTitle());
        verifyNoInteractions(drafts);
    }

    @Test void missingSourcesRetainExtractedAndLockedInformation() throws Exception {
        state.asset().setTitleLock("人工标题");
        var missing = new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
        when(recovery.execute(eq(lookup),any(),any())).thenReturn(new BookMetadataStage.Result(List.of(
                new BookMetadataStage.SourceResult("a",missing),new BookMetadataStage.SourceResult("b",missing)),false));
        when(drafts.commit(state)).thenReturn(state);
        var result = stage.execute(state,lookup,List.of(),false,()->{});
        assertEquals("人工标题",result.resolution().metadata().title());
        assertTrue(result.resolution().metadata().fields().get("title").locked());
    }

    @Test void foreignResultsAndLateCancellationCannotCommit() throws Exception {
        when(recovery.execute(eq(lookup),any(),any())).thenReturn(new BookMetadataStage.Result(List.of(found("other","错误")),false));
        assertThrows(IllegalStateException.class,()->stage.execute(state,lookup,List.of(),false,()->{}));
        when(recovery.execute(eq(lookup),any(),any())).thenReturn(new BookMetadataStage.Result(List.of(found("a","标题"),found("b","标题")),false));
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(java.util.concurrent.CancellationException.class,()->stage.execute(state,lookup,List.of(),false,()->{
            if(checks.incrementAndGet()==2)throw new java.util.concurrent.CancellationException();
        }));
        verifyNoInteractions(drafts); assertNull(state.asset().getTitle());
    }

    @Test void selectedResultIsAdoptedWithoutLookupOrPermanentLocks() {
        var source=VfsFile.builder().remotePath("/book.txt").contentHash(state.inputHash()).build();
        var selected=new BookSelectedMetadata.Snapshot("/book.txt",state.inputHash(),new SelectedMetadata("fixture","42",
                Map.of("title",FieldValue.of("用户选定书名",Confidence.HIGH),
                        "coverUrl",FieldValue.of("https://example.test/cover.jpg",Confidence.HIGH))));
        when(drafts.commit(state)).thenReturn(state);
        var sources=new ArtifactSourceRegistry();
        var result=stage.select(state,source,selected,List.of(new EnrichmentResult("reader",
                Map.of("title",FieldValue.of("原文件名",Confidence.HIGH),"language",FieldValue.of("zh",Confidence.HIGH)))),
                List.of(),false,sources,()->{});
        assertEquals("用户选定书名",result.resolution().metadata().title());
        assertEquals("zh",result.resolution().metadata().fields().get("language").value());
        assertFalse(state.asset().isFieldLocked("title"));
        assertNotNull(result.selection().cover());
        assertInstanceOf(ArtifactSourceRegistry.RemoteSource.class,sources.resolve(result.selection().cover().candidateId()));
        verifyNoInteractions(recovery);
    }

    @Test void staleSelectionCannotMutateDraftAndInvalidCoverDoesNotDiscardMetadata() {
        var selected=new BookSelectedMetadata.Snapshot("/book.txt",state.inputHash(),new SelectedMetadata("fixture","42",
                Map.of("title",FieldValue.of("选定书名",Confidence.HIGH),"coverUrl",FieldValue.of("file:///private/cover.jpg",Confidence.HIGH))));
        var source=VfsFile.builder().remotePath("/different.txt").contentHash(state.inputHash()).build();
        assertThrows(IllegalStateException.class,()->stage.select(state,source,selected,List.of(),List.of(),false,new ArtifactSourceRegistry(),()->{}));
        assertNull(state.asset().getTitle()); verifyNoInteractions(drafts,recovery);
        source.setRemotePath("/book.txt"); when(drafts.commit(state)).thenReturn(state);
        var result=stage.select(state,source,selected,List.of(),List.of(),false,new ArtifactSourceRegistry(),()->{});
        assertTrue(result.selection().invalidCover()); assertNull(result.selection().cover());
        assertEquals("选定书名",result.resolution().metadata().title());
        verifyNoInteractions(recovery);
    }
}
