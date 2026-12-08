package com.unifiedmedia.cms.plugins.quark;

import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

final class QuarkDownload {
    interface Downloader {
        void download(URI source,String cookie,Path target,long size);
        default void download(URI source,String cookie,Path target,long size,Runnable cancellation){
            if(cancellation!=null)cancellation.run();
            download(source,cookie,target,size);
            if(cancellation!=null)cancellation.run();
        }
    }
    static final class Network implements Downloader {
        private final HttpClient http;
        Network(){this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build());}
        Network(HttpClient http){this.http=http;}
        public void download(URI source,String cookie,Path target,long size) {
            download(source,cookie,target,size,null);
        }
        @Override public void download(URI source,String cookie,Path target,long size,Runnable cancellation) {
            URI uri=QuarkClient.downloadUri(source.toString());
            boolean ranged=size>=64L*1024*1024;long offset=0;int redirects=0;
            do {
                if(cancellation!=null)cancellation.run();
                long start=offset,end=ranged?Math.min(size-1,start+4L*1024*1024-1):size-1;
                long seconds=Math.min(86400,Math.max(120,60+(start==0?size:end-start+1)/(64*1024)));
                var whole=new FileBody(target,size,0,cancellation);
                var part=new FileBody(target,end-start+1,start,cancellation);
                var builder=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(seconds)).header("User-Agent",QuarkClient.DOWNLOAD_UA).header("Referer",QuarkClient.REFERER).header("Cookie",cookie);
                if(ranged)builder.header("Range","bytes="+start+"-"+end);
                String expectedRange="bytes "+start+"-"+end+"/"+size;
                var future=http.sendAsync(builder.GET().build(),info->info.statusCode()==200&&start==0?whole:
                        info.statusCode()==206&&ranged&&info.headers().firstValue("Content-Range").orElse("").equals(expectedRange)?part:HttpResponse.BodySubscribers.replacing((Path)null));
                try {
                    var response=future.get(seconds+5,TimeUnit.SECONDS);
                    if(response.statusCode()==200&&response.body()!=null)return;
                    if(response.statusCode()==206){if(response.body()==null)throw new StorageProviderException(INVALID_RESPONSE);offset=end+1;redirects=0;continue;}
                    if(Set.of(301,302,303,307,308).contains(response.statusCode())){
                        if(++redirects>=4)throw new StorageProviderException(INVALID_RESPONSE);
                        uri=QuarkClient.downloadUri(uri.resolve(response.headers().firstValue("Location").orElseThrow()).toString());continue;
                    }
                    if(Set.of(403,405,429).contains(response.statusCode()))throw new StorageProviderException(RATE_LIMITED);
                    throw new StorageProviderException(UNAVAILABLE);
                }catch(InterruptedException cancelled){Thread.currentThread().interrupt();throw new StorageProviderException(UNAVAILABLE);}
                catch(ExecutionException|TimeoutException failure){
                    if(whole.cancelCause!=null)throw whole.cancelCause;
                    if(part.cancelCause!=null)throw part.cancelCause;
                    throw new StorageProviderException(UNAVAILABLE);
                }
                finally{future.cancel(true);whole.abort();part.abort();}
            }while(offset<size);

        }
    }
    private static final class FileBody implements HttpResponse.BodySubscriber<Path> {
        private final Path path;private final long expected,offset;private final Runnable cancellation;private final CompletableFuture<Path> result=new CompletableFuture<>();
        private Flow.Subscription subscription;private FileChannel channel;private long received;private boolean closed;
        volatile RuntimeException cancelCause;
        FileBody(Path path,long expected,long offset,Runnable cancellation){this.path=path;this.expected=expected;this.offset=offset;this.cancellation=cancellation;}
        public CompletionStage<Path> getBody(){return result;}
        public synchronized void onSubscribe(Flow.Subscription value){if(closed){value.cancel();return;}subscription=value;try{channel=offset==0?FileChannel.open(path,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING):FileChannel.open(path,StandardOpenOption.WRITE);channel.position(offset);value.request(1);}catch(IOException failure){abort();}}
        public synchronized void onNext(List<ByteBuffer> values){if(closed)return;try{for(var value:values){if(cancellation!=null){try{cancellation.run();}catch(RuntimeException cancelled){cancelCause=cancelled;abort(cancelled);return;}}received+=value.remaining();if(received>expected)throw new IOException();while(value.hasRemaining())channel.write(value);}subscription.request(1);}catch(IOException failure){abort();}}
        public synchronized void onComplete(){if(closed)return;try{channel.close();if(received!=expected)throw new IOException();closed=true;result.complete(path);}catch(IOException failure){abort();}}
        public synchronized void onError(Throwable failure){abort();}
        synchronized void abort(){abort(new StorageProviderException(UNAVAILABLE));}
        synchronized void abort(Throwable cause){if(closed)return;closed=true;if(subscription!=null)subscription.cancel();try{if(channel!=null)channel.close();}catch(IOException ignored){/* Best effort after transport failure. */}result.completeExceptionally(cause);}
    }
}
