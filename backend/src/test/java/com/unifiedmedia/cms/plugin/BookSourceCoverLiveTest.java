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

/** Opt-in real cover download through the same host boundary used for adoption. No library writes. */
class BookSourceCoverLiveTest {
    @ParameterizedTest @EnabledIfSystemProperty(named="book.sources.live",matches="true")
    @ValueSource(strings={"https://taiwan-image.bookwalker.com.tw/product/148360/148360_1.jpg",
            "https://bookcover.yuewen.com/qdbimg/349573/1209977/180"})
    void sourceCoversDownloadAndDecodeThroughTheHost(String url,@TempDir Path directory)throws Exception {
        var temporary=new FilesystemTemporaryFileService(directory.toString());
        var properties=new RemoteFetchProperties(3*1024*1024,10,30,3,"");
        var downloader=new RemoteArtifactDownloader(properties,new RemoteArtifactFetchPolicy(properties),temporary);
        var artifact=downloader.download(url);
        try{
            var image=ImageIO.read(artifact.tempFile().toFile());assertNotNull(image,"source response must decode as an image");
            assertTrue(image.getWidth()>=180);assertTrue(image.getHeight()>=240);
            System.out.println("SOURCE_COVER_OK "+image.getWidth()+"x"+image.getHeight()+" bytes="+artifact.sizeBytes());
        }finally{temporary.releaseFile(artifact.tempFile());}
    }
}
