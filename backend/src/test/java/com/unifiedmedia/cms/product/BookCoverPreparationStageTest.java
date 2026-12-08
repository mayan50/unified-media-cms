package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.*;
import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookCoverPreparationStageTest {
    @TempDir Path root;
    final SourceImagePreparation images=mock(SourceImagePreparation.class);
    final BookCoverPreparationStage stage=new BookCoverPreparationStage(images);
    MediaArtifactCandidate candidate(String id) {
        return new MediaArtifactCandidate(id,MediaCategory.IMAGE,MediaFormat.JPG,AssetRoleRef.standard(AssetRole.COVER),AssetSlots.COVER,
                "source",null,MediaSourceReference.parse("https://fixture.invalid/cover.png"),.9,List.of(),null,"cover.png",null,Map.of("width",1,"height",1),false,null);
    }
    Path image() throws Exception {
        var file=root.resolve(UUID.randomUUID()+".png");
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(80,120,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",file.toFile());return file;
    }
    SourceImagePreparation.Prepared remote(Path file) throws Exception {
        var result=mock(SourceImagePreparation.Prepared.class);
        when(result.file()).thenReturn(file);when(result.mime()).thenReturn("image/png");when(result.extension()).thenReturn("png");
        when(result.dimensions()).thenReturn(CoverImageDimensions.inspect(file));when(images.fetch(anyString())).thenReturn(result);return result;
    }
    @Test void directPreparationKeepsBorrowedSourceOwnershipAndMeasuresActualBytes() throws Exception {
        var file=image();var bytes=Files.readAllBytes(file);var candidate=candidate("local");var sources=new ArtifactSourceRegistry();
        sources.registerVfs(candidate.candidateId(),VfsFile.builder().localPath(file.toString()).providerType("LOCAL").build());
        var result=stage.execute(List.of(candidate),sources,name->{throw new AssertionError("Borrowed originals are not sandboxes");},()->{});
        assertEquals(0,result.unreadable());var checked=result.candidates().get(0);
        assertEquals(80,checked.attributes().get("width"));assertEquals(120,checked.attributes().get("height"));
        assertEquals(MediaFormat.PNG,checked.mediaFormat());assertEquals(64,checked.contentHash().length());
        assertInstanceOf(ArtifactSourceRegistry.VfsSource.class,sources.resolve(checked.candidateId()));
        assertArrayEquals(bytes,Files.readAllBytes(file));verifyNoInteractions(images);
    }
    @Test void remoteLeaseClosesAfterCopyAndUnreadableCandidateDoesNotHideGoodOne() throws Exception {
        var file=image();var lease=remote(file);var good=candidate("good");var sources=new ArtifactSourceRegistry();
        sources.registerRemote(good.candidateId(),good.sourceReference());
        var result=stage.execute(List.of(candidate("missing"),good),sources,name->Files.createTempFile(root,"prepared-",".png"),()->{});
        assertEquals(1,result.unreadable());assertEquals(1,result.candidates().size());
        var copied=(ArtifactSourceRegistry.SandboxSource)sources.resolve(result.candidates().get(0).candidateId());
        assertNotEquals(file,copied.sandboxFile().toPath());assertArrayEquals(Files.readAllBytes(file),Files.readAllBytes(copied.sandboxFile().toPath()));
        verify(lease).close();assertTrue(Files.exists(file));
    }
    @Test void cancellationAfterDownloadClosesLeaseAndDoesNotBecomeOrdinaryWarning() throws Exception {
        var file=image();var lease=remote(file);var good=candidate("good");var sources=new ArtifactSourceRegistry();
        sources.registerRemote(good.candidateId(),good.sourceReference());var cancelled=new java.util.concurrent.atomic.AtomicBoolean();
        when(images.fetch(anyString())).thenAnswer(call->{cancelled.set(true);return lease;});
        assertThrows(CancellationException.class,()->stage.execute(List.of(good),sources,name->{throw new AssertionError("Cancelled");},()->{if(cancelled.get())throw new CancellationException();}));
        verify(lease).close();
    }
    @Test void restrictedDestinationKeepsTheReasonWithoutTheRemoteAddress() throws Exception {
        var cover = candidate("blocked");
        var sources = new ArtifactSourceRegistry();
        sources.registerRemote(cover.candidateId(), cover.sourceReference());
        when(images.fetch(anyString())).thenThrow(
                com.unifiedmedia.cms.pipeline.fetch.RemoteFetchException.forbiddenTarget("private diagnostic"));

        var result = stage.execute(List.of(cover), sources, name -> {
            throw new AssertionError("A blocked source cannot allocate a prepared cover");
        }, () -> {});

        assertEquals(1, result.unreadable());
        assertEquals(Map.of("FORBIDDEN_TARGET", 1), result.failures());
        assertTrue(result.candidates().isEmpty());
    }
    @Test void workspaceCannotOverwriteExistingFile() throws Exception {
        var file=image();var lease=remote(file);var good=candidate("good");var sources=new ArtifactSourceRegistry();
        sources.registerRemote(good.candidateId(),good.sourceReference());var target=Files.writeString(root.resolve("existing.txt"),"keep");
        var result=stage.execute(List.of(good),sources,name->target,()->{});
        assertEquals(1,result.unreadable());assertTrue(result.candidates().isEmpty());assertEquals("keep",Files.readString(target));verify(lease).close();
    }

    MediaArtifactCandidate internet() {
        var c=candidate("internet");
        return new MediaArtifactCandidate(c.candidateId(),c.mediaCategory(),c.mediaFormat(),c.role(),c.slot(),
                "internet-metadata",null,c.sourceReference(),1.0,List.of(),null,c.logicalName(),null,
                Map.of("width",2000,"height",3000),false,null);
    }
    @Test void tinyInternetCoverRejectedBeforeCopyButMetadataCoverRetained() throws Exception {
        var file=image();var lease=remote(file);var web=internet();var metadata=candidate("metadata");
        var sources=new ArtifactSourceRegistry();
        sources.registerRemote(web.candidateId(),web.sourceReference());
        sources.registerRemote(metadata.candidateId(),metadata.sourceReference());
        var copies=new java.util.concurrent.atomic.AtomicInteger();
        var result=stage.execute(List.of(web,metadata),sources,name->{copies.incrementAndGet();return Files.createTempFile(root,"cover-",".png");},()->{});
        assertEquals(1,result.rejectedQuality());assertEquals(0,result.unreadable());
        assertEquals(1,result.candidates().size());assertEquals("source",result.candidates().get(0).source());
        assertEquals(1,copies.get());verify(lease,times(2)).close();
    }
    @Test void internetThresholdUsesMeasuredDimensionsAndRejectsUnknownAndLandscape() {
        var web=internet();
        assertFalse(BookCoverPreparationStage.acceptableInternetCover(web,Optional.empty()));
        for(var dimensions:List.of(new CoverImageDimensions(120,160),new CoverImageDimensions(599,900),
                new CoverImageDimensions(900,600),new CoverImageDimensions(1000,1000),new CoverImageDimensions(600,2000)))
            assertFalse(BookCoverPreparationStage.acceptableInternetCover(web,Optional.of(dimensions)));
        assertTrue(BookCoverPreparationStage.acceptableInternetCover(web,Optional.of(new CoverImageDimensions(600,800))));
        assertTrue(BookCoverPreparationStage.acceptableInternetCover(web,Optional.of(new CoverImageDimensions(1200,1680))));
        assertTrue(BookCoverPreparationStage.acceptableInternetCover(candidate("manual"),Optional.empty()));
    }
}
