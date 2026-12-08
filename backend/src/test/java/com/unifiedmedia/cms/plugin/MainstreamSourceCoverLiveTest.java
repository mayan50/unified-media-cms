package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.fetch.*;
import com.unifiedmedia.cms.resources.FilesystemTemporaryFileService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import static org.junit.jupiter.api.Assertions.*;

/** Official cover URLs returned by the six real lookups; exercises the normal host download boundary. */
class MainstreamSourceCoverLiveTest {
    @ParameterizedTest @EnabledIfSystemProperty(named="novel.sources.live",matches="true")
    @CsvSource({
        "qimao,https://cdn.qimao.com/bookimg/zww/upload/readerCover/68/203050_360x480.jpg?time=1607394498",
        "fanqie,https://p1-tt.byteimg.com/origin/novel-static/5cb03bd354145bc7815a5e09d4b15cfc",
        "seventeen-k,https://cdn.static.17k.com/book/189x272/47/07/1050747.jpg-189x272?v=1565765214000",
        "zongheng,https://static.zongheng.com/upload/cover/dc/c7/dcc7cef70c18957708e45218ed6df2df1789041849170.jpeg",
        "changpei,https://resourcecp-cdn.gongzicp.com/uploads/20230209/0c7e738c5a05b930cd430a266aa8d41c74.jpg?x-oss-process=style/original",
        "qqreading,https://wfqqreader-1252317822.image.myqcloud.com/cover/84/49391084/t5_49391084.jpg"
    })
    void officialCoversDownloadAndDecode(String source,String url,@TempDir Path directory)throws Exception {
        var temporary=new FilesystemTemporaryFileService(directory.toString());
        var properties=new RemoteFetchProperties(3*1024*1024,10,30,3,"");
        var downloader=new RemoteArtifactDownloader(properties,new RemoteArtifactFetchPolicy(properties),temporary);
        var artifact=downloader.download(url);
        try {
            var image=ImageIO.read(artifact.tempFile().toFile());
            assertNotNull(image,"official cover must decode");
            assertTrue(image.getWidth()>=100);assertTrue(image.getHeight()>=140);
            System.out.println("NOVEL_COVER_OK "+source+" "+image.getWidth()+"x"+image.getHeight()+" bytes="+artifact.sizeBytes());
        } finally { temporary.releaseFile(artifact.tempFile()); }
    }
}
