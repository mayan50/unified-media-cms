package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import org.junit.jupiter.api.Test;
import org.jsoup.Jsoup;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;

class DoubanMetadataPluginTest {
    static final class Secret implements com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret {
        byte[] copy;boolean closed;
        public byte[] copyBytes(){copy="fixture-cookie".getBytes(java.nio.charset.StandardCharsets.UTF_8);return copy;}
        public boolean isClosed(){return closed;}
        public void close(){closed=true;}
    }
    @Test void cookieLeaseAndCopyAreReleasedOnSuccessAndHttpFailure(){
        for(boolean fail:java.util.List.of(false,true)){
            var secret=new Secret();
            var plugin=new DoubanMetadataPlugin((url,cookie)->{
                assertEquals("fixture-cookie",cookie);
                if(fail)throw new java.net.SocketTimeoutException("private-cookie");
                return Jsoup.parse("<html><body>没有匹配作品</body></html>");
            });
            var input=new BookMetadataPlugin.Input("虚构书名",null,null,null,MetadataLookupCache.none(),()->secret,()->{});
            if(fail){
                var error=assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,()->plugin.lookup(input));
                assertEquals(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.TIMEOUT,error.getReason());
                assertFalse(error.toString().contains("private-cookie"));assertNull(error.getCause());
            }else assertEquals(BookMetadataPlugin.Status.NOT_FOUND,plugin.lookup(input).status());
            assertTrue(secret.closed);assertNotNull(secret.copy);
            assertArrayEquals(new byte[secret.copy.length],secret.copy);
        }
    }
    @Test void credentialFailurePreventsHttp(){
        var plugin=new DoubanMetadataPlugin((url,cookie)->{throw new AssertionError("must not call");});
        assertThrows(com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolutionException.class,()->plugin.lookup(
                new BookMetadataPlugin.Input("作品",null,null,null,MetadataLookupCache.none(),
                    ()->{throw new com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolutionException("unavailable");},()->{})));
    }
    @Test void explicitSubjectReturnsTypedFieldsWithoutSearch() {
        var plugin = new DoubanMetadataPlugin((url, cookie) -> {
            assertEquals("https://book.douban.com/subject/4913064/", url);
            return Jsoup.parse(DoubanDetailClientTest.DETAIL, url);
        });
        var result = plugin.lookup(new BookMetadataPlugin.Input(null, null, null, "4913064",
                MetadataLookupCache.none(), () -> null, () -> {}));
        assertEquals(BookMetadataPlugin.Status.FOUND, result.status());
        assertTrue(result.complete());
        assertEquals("活着", result.fields().get("title").value());
        assertNotNull(result.fields().get("isbn"));
    }

    @Test void cancellationDoesNotAcquireCredentialsOrCallSource() {
        var plugin = new DoubanMetadataPlugin((url, cookie) -> { throw new AssertionError(); });
        var input = new BookMetadataPlugin.Input("作品", null, null, null, MetadataLookupCache.none(),
                () -> { throw new AssertionError(); }, () -> { throw new CancellationException(); });
        assertThrows(CancellationException.class, () -> plugin.lookup(input));
    }
}
