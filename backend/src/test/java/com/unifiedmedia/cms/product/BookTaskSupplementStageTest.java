package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.plugin.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookTaskSupplementStageTest {
    final Pf4jPluginManager plugins=mock(Pf4jPluginManager.class);
    final NodeDefaultSettingsService defaults=mock(NodeDefaultSettingsService.class);
    final BookSupplementConfiguration configuration=new BookSupplementConfiguration(plugins,defaults);
    final BookTaskDrafts drafts=mock(BookTaskDrafts.class);
    final BookSupplementCheckpointStore checkpoints=mock(BookSupplementCheckpointStore.class);
    final BookTaskSupplementStage stage=new BookTaskSupplementStage(configuration,drafts,checkpoints);
    final BookSupplementPlugin plugin=mock(BookSupplementPlugin.class);
    final BookTaskDrafts.State state=new BookTaskDrafts.State(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),null,
            "a".repeat(64),new AssetDraft(),new BookDetailDraft());
    final BookDocument document=BookDocument.utf8(MediaFormat.TXT,"book.txt","正文");

    BookSupplementConfiguration.Plan plan(Set<BookExtension.Requirement> requirements) {
        when(checkpoints.reserve(any(),any())).thenReturn(new BookSupplementCheckpointStore.Reservation(UUID.randomUUID(),null));
        var settings=new BookPluginSettings("Rules",new PluginConfigurationSpec(List.of(),Set.of()));
        when(plugin.settings()).thenReturn(settings);
        when(plugin.declaration()).thenReturn(new BookExtension.Declaration("extension.rules","规则补充","fixture",requirements));
        when(plugins.captureBookExtensions()).thenReturn(Map.of("extension.rules",new Pf4jPluginManager.ExtensionCapability(
                "rules","1",plugin,mock(AiCapability.class),mock(AiMetadataMemo.class),mock(WebSearchCapability.class))));
        var frozen=new NodeDefaultSettingsService.FrozenBookSettings("rules","1","Rules",Map.of(),Map.of());
        when(defaults.freezeBook("Rules",Map.of())).thenReturn(frozen);
        return configuration.freeze("extension.rules",Map.of());
    }
    @Test void onlyDeclaredCapabilitiesAndMissingUnlockedFieldsReachAdoption() {
        var plan=plan(Set.of(BookExtension.Requirement.WEB_SEARCH));
        state.asset().setTitle("已有书名");state.asset().setLockedFields(new HashSet<>(Set.of("creators")));
        when(plugin.supplement(any())).thenAnswer(call->{
            var input=call.getArgument(0,BookSupplementPlugin.Input.class);
            assertNull(input.ai());assertNull(input.memo());assertNotNull(input.search());
            assertThrows(UnsupportedOperationException.class,()->input.metadata().values().put("title","改写"));
            return new BookSupplementPlugin.Result(BookSupplementPlugin.Status.ENRICHED,new EnrichmentResult("fake",Map.of(
                    "title",FieldValue.of("替换",Confidence.HIGH),"author",FieldValue.of("作者",Confidence.HIGH),
                    "summary",new FieldValue("简介",Confidence.HIGH,null,true)),1000));
        });
        when(drafts.commit(state)).thenReturn(state);
        var result=stage.execute(state,plan,document,()->{});
        assertEquals(Set.of("summary"),result.adoptedFields());assertEquals("已有书名",state.asset().getTitle());
        assertNull(state.asset().getAuthor());assertFalse(state.asset().isFieldLocked("summary"));
        assertEquals(List.of("rules"),configuration.searchConsumers(plan));assertTrue(configuration.modelUses(plan).isEmpty());
    }
    @Test void hostPassesLibraryNamesAndAdoptsCanonicalNamesFromCachedProposal() {
        var plan=plan(Set.of());
        var vocabulary=mock(VocabularyProvider.class);
        when(vocabulary.snapshot("BOOK")).thenReturn(new BookMetadataVocabulary(List.of("都市情感"),List.of("百合")));
        var withVocabulary=new BookTaskSupplementStage(configuration,drafts,checkpoints,vocabulary);
        when(plugin.supplement(any())).thenAnswer(call->{
            var input=call.getArgument(0,BookSupplementPlugin.Input.class);
            assertEquals(List.of("百合"),input.metadata().vocabulary().tags());
            return new BookSupplementPlugin.Result(BookSupplementPlugin.Status.ENRICHED,
                    new EnrichmentResult("analysis",Map.of("tags",FieldValue.of(List.of("Girls' Love","职场"),Confidence.MEDIUM))));
        });
        when(drafts.commit(state)).thenReturn(state);
        assertEquals(Set.of("tags"),withVocabulary.execute(state,plan,document,()->{}).adoptedFields());
        assertEquals(Set.of("百合","职场"),state.asset().getPendingTagNames());
        // 经接收边界与完整提交链后，采用词是百合，来源原词 Girls' Love 仍在宿主证据中可查。
        var sources=BookTaxonomy.observations(state.book().getExtraData().get(BookTaxonomy.SOURCES));
        assertEquals(1,sources.size());
        assertEquals("extension.rules",sources.get(0).source());
        assertEquals("tags",sources.get(0).field());
        assertEquals(List.of("Girls' Love","职场"),sources.get(0).terms());
    }
    @Test void changedVersionIsRejectedBeforeCallingPlugin() {
        var plan=plan(Set.of());
        when(plugins.captureBookExtensions()).thenReturn(Map.of("extension.rules",new Pf4jPluginManager.ExtensionCapability(
                "rules","2",plugin,null,null,null)));
        assertThrows(IllegalStateException.class,()->stage.execute(state,plan,document,()->{}));
        verify(plugin,never()).supplement(any());verifyNoInteractions(drafts);
    }
    @Test void wholeWorkLockDoesNotInvokeDependencyOrExtension() {
        var plan=plan(Set.of());state.asset().setAutomationLocked(true);clearInvocations(plugins,plugin);
        assertEquals(BookSupplementPlugin.Status.LOCKED,stage.execute(state,plan,document,()->{}).status());
        verifyNoInteractions(plugins,plugin,drafts);
    }
    @Test void cancellationAfterPluginDoesNotCommit() {
        var plan=plan(Set.of());var cancelled=new AtomicBoolean();
        when(plugin.supplement(any())).thenAnswer(call->{cancelled.set(true);return new BookSupplementPlugin.Result(
                BookSupplementPlugin.Status.ENRICHED,new EnrichmentResult("rules",Map.of("summary",FieldValue.of("简介",Confidence.HIGH))));});
        assertThrows(CancellationException.class,()->stage.execute(state,plan,document,()->{
            if(cancelled.get())throw new CancellationException();
        }));
        assertNull(state.asset().getSummary());verifyNoInteractions(drafts);
    }
    @Test void undeclaredFieldRejectsWholeProposalBeforeMutation() {
        var plan=plan(Set.of());
        when(plugin.supplement(any())).thenReturn(new BookSupplementPlugin.Result(BookSupplementPlugin.Status.ENRICHED,
                new EnrichmentResult("rules",Map.of("unknown",FieldValue.of("bad",Confidence.HIGH),
                        "summary",FieldValue.of("简介",Confidence.HIGH)))));
        assertThrows(BookSupplementFailure.class,()->stage.execute(state,plan,document,()->{}));
        assertNull(state.asset().getSummary());verifyNoInteractions(drafts);
    }
    @Test void completedResponseIsReusedWithoutAnotherPluginCall() {
        var plan=plan(Set.of());
        when(checkpoints.reserve(state,plan)).thenReturn(new BookSupplementCheckpointStore.Reservation(UUID.randomUUID(),
                new BookSupplementPlugin.Result(BookSupplementPlugin.Status.ENRICHED,
                        new EnrichmentResult("rules",Map.of("summary",FieldValue.of("已获得的简介",Confidence.HIGH))))));
        when(drafts.commit(state)).thenReturn(state);
        assertEquals(Set.of("summary"),stage.execute(state,plan,document,()->{}).adoptedFields());
        verify(plugin,never()).supplement(any());
        verify(checkpoints,never()).complete(any(),any(),any(),any());
    }

    @Test void directAndWrappedPluginCancellationNeverBecomeOptionalFailures() {
        var plan=plan(Set.of());
        for (var failure:List.of(new CancellationException("cancelled"),
                new IllegalStateException(new InterruptedException("interrupted")))) {
            doThrow(failure).when(plugin).supplement(any());
            var cancelled=assertThrows(CancellationException.class,()->stage.execute(state,plan,document,()->{}));
            assertSame(failure,cancelled.getCause());
        }
        verify(checkpoints,times(2)).failed(eq(state),eq(plan),any());
        verify(checkpoints,never()).complete(any(),any(),any(),any());
        verifyNoInteractions(drafts);
    }

    @Test void noAcceptedFieldsDoesNotClaimEnrichmentOrCommit() {
        var plan=plan(Set.of());state.asset().setTitle("原标题");
        when(plugin.supplement(any())).thenReturn(new BookSupplementPlugin.Result(BookSupplementPlugin.Status.ENRICHED,
                new EnrichmentResult("rules",Map.of("title",FieldValue.of("替换",Confidence.HIGH)))));
        assertEquals(BookSupplementPlugin.Status.NO_ADDITIONS,stage.execute(state,plan,document,()->{}).status());
        verifyNoInteractions(drafts);
    }
}
