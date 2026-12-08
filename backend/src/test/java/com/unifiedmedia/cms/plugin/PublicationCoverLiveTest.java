package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.fetch.*;
import com.unifiedmedia.cms.resources.FilesystemTemporaryFileService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import static org.junit.jupiter.api.Assertions.*;

class PublicationCoverLiveTest {
    @ParameterizedTest @EnabledIfSystemProperty(named="publication.sources.live",matches="true")
    @ValueSource(strings={"https://covers.openlibrary.org/b/id/10479498-L.jpg?default=false","https://covers.openlibrary.org/b/id/15152634-L.jpg?default=false"})
    void editionCoverUsesTheNormalHostDownloadBoundary(String url,@TempDir Path directory)throws Exception{
        var temporary=new FilesystemTemporaryFileService(directory.toString());var properties=new RemoteFetchProperties(3*1024*1024,10,30,3,"");
        var downloader=new RemoteArtifactDownloader(properties,new RemoteArtifactFetchPolicy(properties),temporary);var artifact=downloader.download(url);
        try{var image=ImageIO.read(artifact.tempFile().toFile());assertNotNull(image);assertTrue(image.getWidth()>=100);assertTrue(image.getHeight()>=140);System.out.println("PUBLICATION_COVER_OK "+image.getWidth()+"x"+image.getHeight());}
        finally{temporary.releaseFile(artifact.tempFile());}
    }
}
