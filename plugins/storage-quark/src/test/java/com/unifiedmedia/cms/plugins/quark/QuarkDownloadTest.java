package com.unifiedmedia.cms.plugins.quark;

import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.net.ssl.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;
import static org.junit.jupiter.api.Assertions.*;

class QuarkDownloadTest {
    @TempDir Path root;
    private static final long SIZE=64L*1024*1024+7;

    @Test void largeFileUsesConsecutiveRangesAndAssemblesExactBytes()throws Exception {
        var client=new FakeClient(SIZE);Path target=Files.createFile(root.resolve("large"));
        new QuarkDownload.Network(client).download(URI.create("https://dl.quark.cn/test"),"__pus=test",target,SIZE);
        assertEquals(17,client.calls);assertEquals(SIZE,Files.size(target));
        try(var input=Files.newInputStream(target)){for(long n=0;n<SIZE;){byte[] part=input.readNBytes(1024*1024);assertTrue(part.length>0);for(int i=0;i<part.length;i++)assertEquals((byte)((n+i)%251),part[i]);n+=part.length;}}
    }
    @Test void serverIgnoringFirstRangeCanStillReturnTheWholeFile()throws Exception {
        var client=new FakeClient(SIZE);client.ignoreRange=true;Path target=Files.createFile(root.resolve("whole"));
        new QuarkDownload.Network(client).download(URI.create("https://dl.quark.cn/test"),"__pus=test",target,SIZE);
        assertEquals(1,client.calls);assertEquals(SIZE,Files.size(target));
    }
    @Test void wrongRangeIsRejectedBeforeWriting()throws Exception {
        var client=new FakeClient(SIZE);client.wrongRange=true;Path target=Files.createFile(root.resolve("wrong"));
        assertThrows(StorageProviderException.class,()->new QuarkDownload.Network(client).download(URI.create("https://dl.quark.cn/test"),"__pus=test",target,SIZE));
        assertEquals(0,Files.size(target));
    }
    @Test void truncatedRangeIsNotReportedAsSuccess()throws Exception {
        var client=new FakeClient(SIZE);client.truncate=true;Path target=Files.createFile(root.resolve("short"));
        assertThrows(StorageProviderException.class,()->new QuarkDownload.Network(client).download(URI.create("https://dl.quark.cn/test"),"__pus=test",target,SIZE));
    }
    @Test void smallFilesKeepOneRequestWithoutRange()throws Exception {
        var client=new FakeClient(37);Path target=Files.createFile(root.resolve("small"));
        new QuarkDownload.Network(client).download(URI.create("https://dl.quark.cn/test"),"__pus=test",target,37);
        assertEquals(1,client.calls);assertEquals(37,Files.size(target));
    }
    static final class FakeClient extends HttpClient {
        final long size;int calls;long next;boolean ignoreRange,wrongRange,truncate;
        FakeClient(long size){this.size=size;}
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,HttpResponse.BodyHandler<T> handler){
            calls++;assertEquals(QuarkClient.DOWNLOAD_UA,request.headers().firstValue("User-Agent").orElseThrow());
            var range=request.headers().firstValue("Range");long start=0,end=size-1;int status=200;
            if(size>=64L*1024*1024){assertTrue(range.isPresent(),"large files should request a bounded range");
                var bounds=range.orElseThrow().substring(6).split("-");start=Long.parseLong(bounds[0]);end=Long.parseLong(bounds[1]);assertEquals(next,start);assertTrue(end-start<4L*1024*1024);next=end+1;
                if(!ignoreRange)status=206;else{start=0;end=size-1;}
            }else assertTrue(range.isEmpty());
            final int code=status;final long first=start,last=end;
            var headers=HttpHeaders.of(status==206?Map.of("Content-Range",List.of("bytes "+(wrongRange?start+1:start)+"-"+end+"/"+size)):Map.of(),(a,b)->true);
            var subscriber=handler.apply(new HttpResponse.ResponseInfo(){public int statusCode(){return code;}public HttpHeaders headers(){return headers;}public Version version(){return Version.HTTP_1_1;}});
            var cancelled=new boolean[1];subscriber.onSubscribe(new Flow.Subscription(){public void request(long n){}public void cancel(){cancelled[0]=true;}});
            for(long at=first;at<=last&&!cancelled[0];){int count=(int)Math.min(65536,last-at+1);if(truncate&&at==first)count--;byte[] bytes=new byte[count];for(int n=0;n<count;n++)bytes[n]=(byte)((at+n)%251);subscriber.onNext(List.of(ByteBuffer.wrap(bytes)));at+=count;if(truncate)break;}
            subscriber.onComplete();
            return subscriber.getBody().toCompletableFuture().thenApply(body->new HttpResponse<T>(){
                public int statusCode(){return code;}public HttpRequest request(){return request;}public Optional<HttpResponse<T>> previousResponse(){return Optional.empty();}public HttpHeaders headers(){return headers;}public T body(){return body;}public Optional<SSLSession> sslSession(){return Optional.empty();}public URI uri(){return request.uri();}public Version version(){return Version.HTTP_1_1;}
            });
        }
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,HttpResponse.BodyHandler<T> handler,HttpResponse.PushPromiseHandler<T> push){return sendAsync(request,handler);}
        public <T> HttpResponse<T> send(HttpRequest request,HttpResponse.BodyHandler<T> handler){throw new UnsupportedOperationException();}
        public Optional<CookieHandler> cookieHandler(){return Optional.empty();}public Optional<Duration> connectTimeout(){return Optional.empty();}public Redirect followRedirects(){return Redirect.NEVER;}public Optional<ProxySelector> proxy(){return Optional.empty();}public SSLContext sslContext(){throw new UnsupportedOperationException();}public SSLParameters sslParameters(){return new SSLParameters();}public Optional<Authenticator> authenticator(){return Optional.empty();}public Version version(){return Version.HTTP_1_1;}public Optional<Executor> executor(){return Optional.empty();}
    }
}
