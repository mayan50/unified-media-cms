package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookInformationStageTest {
    final Pf4jPluginManager plugins=mock(Pf4jPluginManager.class);
    final BookReaderPlugin reader=mock(BookReaderPlugin.class);
    final BookIdentityPlugin identity=mock(BookIdentityPlugin.class);
    final BookChapterPlugin chapters=mock(BookChapterPlugin.class);
    final BookInformationStage stage=new BookInformationStage(plugins);
    final BookReaderPlugin.Input input=new BookReaderPlugin.Input(Path.of("fixture.txt"),"fixture.txt",null,null,Map.of(),null);
    final BookReaderPlugin.Result file=new BookReaderPlugin.Result(BookDocument.utf8(MediaFormat.TXT,"fixture.txt","正文"),
            "a".repeat(64),6,null,Map.of(),null);
    BookInformationStage.Plan plan() throws Exception {
        when(reader.formats()).thenReturn(Set.of(MediaFormat.TXT));
        var catalog=new BookReaderCatalog(List.of(new BookReaderCatalog.Entry("reader","1",reader)));
        when(plugins.captureBookReaders()).thenReturn(catalog);
        when(plugins.requireBookIdentity(MediaFormat.TXT)).thenReturn(new Pf4jPluginManager.IdentityCapability("identity","1",identity,null,null));
        when(plugins.requireBookChapters()).thenReturn(new Pf4jPluginManager.ChapterCapability("chapters","1",chapters));
        when(reader.readBook(any())).thenAnswer(call->{
            var actual=call.getArgument(0,BookReaderPlugin.Input.class);
            assertEquals(input.source(),actual.source());assertEquals(input.fileName(),actual.fileName());
            assertEquals(input.options(),actual.options());assertEquals(MediaFormat.TXT,actual.sourceFormat());
            assertNotNull(actual.cancellation());return file;
        });
        return stage.plan(MediaFormat.TXT);
    }
    @Test void evidenceIsPersistedBeforeChapterOrIdentityWork() throws Exception {
        var plan=plan();var sequence=new ArrayList<String>();
        when(chapters.extract(any(),any(),any())).thenAnswer(call->{assertEquals(List.of("bound"),sequence);sequence.add("chapters");return null;});
        when(identity.extract(any())).thenAnswer(call->{assertEquals(List.of("bound","chapters"),sequence);sequence.add("identity");return new BookIdentityPlugin.Result(Map.of(),"NOT_CONFIGURED",List.of());});
        stage.execute(plan,input,Map.of(),null,null,null,read->{assertSame(file,read);sequence.add("bound");},()->{});
        assertEquals(List.of("bound","chapters","identity"),sequence);
    }
    @Test void failedBindingDoesNotInvokeExtractionOrModel() throws Exception {
        var plan=plan();
        assertThrows(IllegalStateException.class,()->stage.execute(plan,input,Map.of(),"not-used",null,null,
                read->{throw new IllegalStateException("stale input");},()->{}));
        verifyNoInteractions(identity,chapters);
    }
    @Test void cancellationAfterReadDoesNotPersistEvidence() throws Exception {
        var plan=plan();var cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(call->{cancelled.set(true);return file;}).when(reader).readBook(any());
        assertThrows(java.util.concurrent.CancellationException.class,()->stage.execute(plan,input,Map.of(),null,null,null,
                read->fail("cancelled input must not bind"),()->{if(cancelled.get())throw new java.util.concurrent.CancellationException();}));
        verifyNoInteractions(identity,chapters);
    }
}
