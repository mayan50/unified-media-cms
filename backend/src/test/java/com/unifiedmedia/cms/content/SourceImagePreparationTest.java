package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SourceImagePreparationTest {
    @TempDir Path directory;

    @Test void preparedImageCarriesActualDimensionsAndReleasesLeaseOnce() throws Exception {
        Path file=directory.resolve("cover.png");
        ImageIO.write(new BufferedImage(300,420,BufferedImage.TYPE_INT_RGB),"png",file.toFile());
        var downloader=mock(RemoteArtifactDownloader.class);
        when(downloader.download("https://example.com/cover")).thenReturn(
                new RemoteArtifactDownloader.DownloadedArtifact(file,Files.size(file),"image/png"));
        var prepared=new SourceImagePreparation(downloader).fetch("https://example.com/cover");
        assertEquals(new CoverImageDimensions(300,420),prepared.dimensions().orElseThrow());
        assertEquals("png",prepared.extension());
        prepared.close();
        prepared.close();
        verify(downloader,times(1)).deleteTempFile(file);
        assertThrows(IllegalStateException.class,prepared::file);
    }

    @Test void malformedImageReleasesDownloadedResource() throws Exception {
        Path file=directory.resolve("broken.png");
        Files.write(file,new byte[]{(byte)137,80,78,71,13,10,26,10});
        var downloader=mock(RemoteArtifactDownloader.class);
        when(downloader.download("https://example.com/cover")).thenReturn(
                new RemoteArtifactDownloader.DownloadedArtifact(file,Files.size(file),"image/png"));
        var failure=assertThrows(IllegalArgumentException.class,
                ()->new SourceImagePreparation(downloader).fetch("https://example.com/cover"));
        assertFalse(failure.getMessage().contains(file.toString()));
        verify(downloader).deleteTempFile(file);
    }

    @Test void doubanCoverUsesItsPublicSourcePageWithoutChangingOtherDownloads() throws Exception {
        Path file=directory.resolve("douban.png");
        ImageIO.write(new BufferedImage(300,420,BufferedImage.TYPE_INT_RGB),"png",file.toFile());
        var downloader=mock(RemoteArtifactDownloader.class);
        String url="https://img3.doubanio.com/view/subject/s/public/s4103543.jpg";
        when(downloader.downloadWithReferrer(url,java.net.URI.create("https://book.douban.com/"))).thenReturn(
                new RemoteArtifactDownloader.DownloadedArtifact(file,Files.size(file),"image/png"));
        try(var prepared=new SourceImagePreparation(downloader).fetch(url)) {
            assertEquals("png",prepared.extension());
        }
        verify(downloader,never()).download(anyString());
        verify(downloader).deleteTempFile(file);
    }
}
