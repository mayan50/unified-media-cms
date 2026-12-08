package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookTaskCoversTest {
    @TempDir Path directory;
    final BookCoverPreparationStage preparation=mock(BookCoverPreparationStage.class);
    final BookTaskCovers covers=new BookTaskCovers(preparation);
    BookReaderPlugin.Result read(BookReaderPlugin.Cover cover) {
        return new BookReaderPlugin.Result(BookDocument.utf8(MediaFormat.TXT,"book.txt","text"),"a".repeat(64),4,null,Map.of(),cover);
    }
    void measures() throws Exception {
        when(preparation.execute(anyList(),any(),any(),any())).thenAnswer(call->new BookCoverPreparationStage.Result(call.getArgument(0),0));
    }
    @Test void embeddedBytesAreWrittenOnlyToNewWorkspaceFileThenMeasured() throws Exception {
        measures(); var file=Files.createFile(directory.resolve("cover")); var registry=new ArtifactSourceRegistry();
        byte[] bytes={1,2,3};
        var result=covers.prepare(read(new BookReaderPlugin.Cover(bytes,"image/png","png")),null,null,registry,name->file,()->{});
        assertArrayEquals(bytes,Files.readAllBytes(file));
        assertEquals(1,result.candidates().size());
        assertInstanceOf(ArtifactSourceRegistry.SandboxSource.class,registry.resolve(result.candidates().get(0).candidateId()));
        verify(preparation).execute(eq(result.candidates()),same(registry),any(),any());
    }
    @Test void preexistingBytesAreNeverOverwritten() throws Exception {
        var file=Files.writeString(directory.resolve("original"),"keep");
        assertThrows(IllegalStateException.class,()->covers.prepare(read(new BookReaderPlugin.Cover(new byte[]{1},"image/png","png")),
                null,null,new ArtifactSourceRegistry(),name->file,()->{}));
        assertEquals("keep",Files.readString(file)); verifyNoInteractions(preparation);
    }
    @Test void selectedCoverExcludesOtherProviderCoversAndMalformedReferenceIsCounted() throws Exception {
        measures(); var registry=new ArtifactSourceRegistry();
        var queried=new BookMetadataStage.Result(List.of(new BookMetadataStage.SourceResult("source",
                new BookMetadataPlugin.Result(BookMetadataPlugin.Status.FOUND,Map.of(),"not a URL",true,List.of(),null))),false);
        assertEquals(1,covers.prepare(read(null),queried,null,registry,null,()->{}).unreadable());
        var selected=new BookSelectedMetadata.Result(new EnrichmentResult("selected",Map.of()),null,false);
        var result=covers.prepare(read(null),queried,selected,registry,null,()->{});
        assertTrue(result.candidates().isEmpty()); assertEquals(0,result.unreadable());
    }
}
