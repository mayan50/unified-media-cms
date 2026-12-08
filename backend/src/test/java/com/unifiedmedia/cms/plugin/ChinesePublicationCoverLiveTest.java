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

class ChinesePublicationCoverLiveTest {
    @ParameterizedTest @EnabledIfSystemProperty(named="publication.sources.live",matches="true")
    @ValueSource(strings={"https://cdn.weread.qq.com/weread/cover/67/YueWen_26295687/t6_YueWen_26295687.jpg","https://pic.cp.com.cn/Images/2019/4/15/153234497457292-8_hwc268268.jpg"})
    void editionCoverUsesTheNormalHostDownloadBoundary(String url,@TempDir Path directory)throws Exception{
        var temporary=new FilesystemTemporaryFileService(directory.toString());var properties=new RemoteFetchProperties(3*1024*1024,10,30,3,"");
        var downloader=new RemoteArtifactDownloader(properties,new RemoteArtifactFetchPolicy(properties),temporary);var artifact=downloader.download(url);
        try{var image=ImageIO.read(artifact.tempFile().toFile());assertNotNull(image);assertTrue(image.getWidth()>=100);assertTrue(image.getHeight()>=140);System.out.println("PUBLICATION_COVER_OK "+image.getWidth()+"x"+image.getHeight());}
        finally{temporary.releaseFile(artifact.tempFile());}
    }
}
