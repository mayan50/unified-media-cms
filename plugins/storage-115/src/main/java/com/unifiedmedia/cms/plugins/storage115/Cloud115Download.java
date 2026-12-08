package com.unifiedmedia.cms.plugins.storage115;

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

/** Bounded streaming download, fixed origin credential policy, no automatic redirects. */
final class Cloud115Download {
    interface Downloader {
        void download(URI uri,String cookie,Path target,long expected,String accessCookie);
        default void download(URI uri,String cookie,Path target,long expected,String accessCookie,Runnable cancellation){
            if(cancellation!=null)cancellation.run();
            download(uri,cookie,target,expected,accessCookie);
            if(cancellation!=null)cancellation.run();
        }
    }
    private Cloud115Download(){}
    static URI checked(String value){
        try{
            URI uri=URI.create(value);String host=uri.getHost();
            if(host==null||uri.getUserInfo()!=null||uri.getFragment()!=null||uri.getPort()!=-1&&uri.getPort()!=443)throw new IllegalArgumentException();
            host=host.toLowerCase(Locale.ROOT);
            final String targetHost=host;
            if(!Set.of("115.com","115cdn.com","115cdn.net").stream().anyMatch(d->hostEquals(targetHost,d)))throw new IllegalArgumentException();
            if(uri.getScheme().equalsIgnoreCase("http"))uri=URI.create("https"+value.substring(4));
            if(!uri.getScheme().equalsIgnoreCase("https"))throw new IllegalArgumentException();
            return uri;
        }catch(IllegalArgumentException e){throw new StorageProviderException(INVALID_RESPONSE);}
    }
    private static boolean hostEquals(String host,String suffix){return host.equalsIgnoreCase(suffix)||host.toLowerCase(Locale.ROOT).endsWith("."+suffix);}
    /**
     * 传输失败分类（2026-11-23 修复轮）：真实原因只在插件内部展开成稳定证据，绝不在异常
     * 报文里携带 URL、Cookie 或原始错误文本。连接建立失败带 ConnectionFailure；读取
     * 超时标记 confirmedTimeout（授权上层对读取做有限重试）；其余仍是 UNAVAILABLE。
     */
    static StorageProviderException classified(Throwable failure,long seconds){
        for(Throwable cause=failure;cause!=null;cause=cause.getCause()==cause?null:cause.getCause()){
            if(cause instanceof InterruptedException){Thread.currentThread().interrupt();return new StorageProviderException(UNAVAILABLE);}
            if(cause instanceof StorageProviderException known)return known;
            if(cause instanceof java.net.UnknownHostException)return StorageProviderException.connectionUnavailable(StorageProviderException.ConnectionFailure.DNS_FAILURE);
            if(cause instanceof java.net.http.HttpConnectTimeoutException)return StorageProviderException.connectionUnavailable(StorageProviderException.ConnectionFailure.CONNECT_TIMEOUT);
            if(cause instanceof java.net.ConnectException)return StorageProviderException.connectionUnavailable(StorageProviderException.ConnectionFailure.CONNECT_FAILED);
            if(cause instanceof java.net.http.HttpTimeoutException)return StorageProviderException.confirmedTimeout("数据传输超时");
            if(cause instanceof java.util.concurrent.TimeoutException)return StorageProviderException.confirmedTimeout("数据传输超时（"+(seconds>0?seconds+"秒内":"超时")+"未完成）");
        }
        return new StorageProviderException(UNAVAILABLE);
    }
    /** 非 2xx（且非重定向）响应分类：429 或携带有效 Retry-After 时归明确限频（带等待秒数供
     *  AccountRequests 冷却）；无明确限频证据的 403/405 归服务拒绝（原因待确认），避免误触发
     *  账号级冷却或误报限频。 */
    static StorageProviderException status(int statusCode,java.net.http.HttpHeaders headers){
        long retry=headers==null?0:Cloud115Client.retryAfterSeconds(headers.firstValue("Retry-After").orElse(""));
        if(statusCode==429)return new StorageProviderException(RATE_LIMITED,retry);
        if(statusCode==403||statusCode==405){
            if(retry>0)return new StorageProviderException(RATE_LIMITED,retry);
            return StorageProviderException.serviceRejected(statusCode);
        }
        return new StorageProviderException(statusCode==401?AUTH_REQUIRED:UNAVAILABLE);
    }
    static final class Network implements Downloader {
        private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
        public void download(URI source,String cookie,Path target,long expected,String accessCookie){
            download(source,cookie,target,expected,accessCookie,null);
        }
        @Override public void download(URI source,String cookie,Path target,long expected,String accessCookie,Runnable cancellation){
            URI uri=checked(source.toString());
            for(int attempt=0;attempt<4;attempt++){
                try{
                    if(cancellation!=null)cancellation.run();
                    for(var address:InetAddress.getAllByName(uri.getHost()))if(address.isAnyLocalAddress()||address.isLoopbackAddress()||address.isLinkLocalAddress()||address.isSiteLocalAddress()||address.isMulticastAddress())throw new StorageProviderException(INVALID_RESPONSE);
                    long seconds=Math.max(90,60+expected/(128*1024));
                    var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(seconds)).header("User-Agent",Cloud115Client.UA).header("Referer","https://115.com/");
                    // Only the short-lived access token goes to an allowlisted CDN; account cookies stay on 115.com.
                    String header=hostEquals(uri.getHost(),"115.com")?cookie:"";
                    if(!accessCookie.isBlank())header+=(header.isBlank()?"":"; ")+accessCookie;
                    if(!header.isBlank())request.header("Cookie",header);
                    var body=new FileBody(target,expected,cancellation);
                    var future=client.sendAsync(request.GET().build(),info->info.statusCode()==200?body:HttpResponse.BodySubscribers.replacing((Path)null));
                    HttpResponse<Path> response;
                    try{response=future.get(seconds+5,TimeUnit.SECONDS);}catch(Exception failure){
                        future.cancel(true);body.abort();
                        if(body.cancelCause!=null)throw body.cancelCause;
                        throw classified(failure,seconds);
                    }
                    if(response.statusCode()==200)return;
                    body.abort();
                    if(Set.of(301,302,303,307,308).contains(response.statusCode())){
                        uri=checked(uri.resolve(response.headers().firstValue("Location").orElseThrow()).toString());continue;
                    }
                    throw status(response.statusCode(),response.headers());
                }catch(StorageProviderException e){throw e;}
                catch(RuntimeException runtime){
                    if(cancellation!=null&&!(runtime instanceof CompletionException))throw runtime;
                    throw classified(runtime,0);
                }
                catch(Exception failure){throw classified(failure,0);}
            }
            throw new StorageProviderException(INVALID_RESPONSE);
        }
    }
    private static final class FileBody implements HttpResponse.BodySubscriber<Path> {
        private final Path path;private final long expected;private final Runnable cancellation;private final CompletableFuture<Path> result=new CompletableFuture<>();
        private FileChannel channel;private Flow.Subscription subscription;private long size;private boolean closed;
        volatile RuntimeException cancelCause;
        FileBody(Path path,long expected,Runnable cancellation){this.path=path;this.expected=expected;this.cancellation=cancellation;}
        public CompletionStage<Path> getBody(){return result;}
        public synchronized void onSubscribe(Flow.Subscription subscription){
            if(closed||this.subscription!=null){subscription.cancel();return;}this.subscription=subscription;
            try{channel=FileChannel.open(path,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING);subscription.request(1);}
            catch(IOException e){abort();}
        }
        public synchronized void onNext(List<ByteBuffer> buffers){
            if(closed)return;
            try{
                for(var buffer:buffers){
                    if(cancellation!=null){
                        try{cancellation.run();}
                        catch(RuntimeException cancelled){cancelCause=cancelled;abort(cancelled);return;}
                    }
                    size+=buffer.remaining();if(size>expected)throw new IOException();while(buffer.hasRemaining())channel.write(buffer);
                }
                subscription.request(1);
            }
            catch(Exception failure){abort();}
        }
        public synchronized void onError(Throwable failure){abort();}
        public synchronized void onComplete(){if(closed)return;try{if(channel!=null)channel.close();if(size!=expected)throw new IOException();closed=true;result.complete(path);}catch(IOException e){abort();}}
        synchronized void abort(){abort(new StorageProviderException(UNAVAILABLE));}
        synchronized void abort(Throwable cause){closed=true;if(subscription!=null)subscription.cancel();try{if(channel!=null)channel.close();}catch(IOException ignored){}result.completeExceptionally(cause);}
    }
}
