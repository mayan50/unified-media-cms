package com.unifiedmedia.cms.plugins.storage115;

import com.fasterxml.jackson.databind.JsonNode;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.nio.ByteBuffer;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/** Streaming OSS form upload. Only the one-shot policy is sent; no account cookie leaves 115. */
final class Cloud115Upload {
    interface Uploader {JsonNode upload(JsonNode ticket,Path file,String name);}
    static final class Network implements Uploader {
        private static final System.Logger LOG=System.getLogger(Cloud115Upload.class.getName());
        private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
        public JsonNode upload(JsonNode ticket,Path file,String name){
            try {
                URI uri=URI.create(Cloud115Client.text(ticket,"host"));String host=uri.getHost();
                if(host==null||!uri.getScheme().equalsIgnoreCase("https")||uri.getUserInfo()!=null||uri.getPort()!=-1&&uri.getPort()!=443
                        ||!(host.endsWith(".aliyuncs.com")||host.endsWith(".115.com")))throw new StorageProviderException(INVALID_RESPONSE);
                for(var ip:InetAddress.getAllByName(host))if(ip.isAnyLocalAddress()||ip.isLoopbackAddress()||ip.isLinkLocalAddress()||ip.isSiteLocalAddress()||ip.isMulticastAddress())throw new StorageProviderException(INVALID_RESPONSE);
                var fields=new LinkedHashMap<String,String>();fields.put("name",name);fields.put("key",Cloud115Client.text(ticket,"object"));fields.put("policy",Cloud115Client.text(ticket,"policy"));fields.put("OSSAccessKeyId",Cloud115Client.text(ticket,"accessid"));fields.put("success_action_status","200");fields.put("callback",Cloud115Client.text(ticket,"callback"));fields.put("signature",Cloud115Client.text(ticket,"signature"));
                if(fields.values().stream().anyMatch(String::isBlank))throw new StorageProviderException(INVALID_RESPONSE);
                String boundary="cms115"+UUID.randomUUID().toString().replace("-","");var parts=new ArrayList<HttpRequest.BodyPublisher>();
                for(var item:fields.entrySet())parts.add(HttpRequest.BodyPublishers.ofString("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+item.getKey()+"\"\r\n\r\n"+item.getValue()+"\r\n",StandardCharsets.UTF_8));
                parts.add(HttpRequest.BodyPublishers.ofString("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"upload.bin\"\r\nContent-Type: application/octet-stream\r\n\r\n"));parts.add(HttpRequest.BodyPublishers.ofFile(file));parts.add(HttpRequest.BodyPublishers.ofString("\r\n--"+boundary+"--\r\n"));
                long seconds=Math.max(90,60+Files.size(file)/(128*1024));
                var body = HttpRequest.BodyPublishers.concat(parts.toArray(HttpRequest.BodyPublisher[]::new));
                var progress = LOG.isLoggable(System.Logger.Level.DEBUG) ? new BodyProgress(body) : null;
                var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(seconds)).header("User-Agent",Cloud115Client.UA).header("Content-Type","multipart/form-data; boundary="+boundary).POST(progress == null ? body : progress).build();
                return send(request, seconds, progress);
            }catch(Exception failure){throw Cloud115Download.classified(failure,0);}
        }

        JsonNode send(HttpRequest request,long seconds) {
            return send(request, seconds, null);
        }

        private JsonNode send(HttpRequest request, long seconds, BodyProgress progress) {
            long started = System.nanoTime();
            var responseStatus = new java.util.concurrent.atomic.AtomicInteger();
            var receiver=new Cloud115Client.ByteBody();
            var future=client.sendAsync(request,info->{ responseStatus.set(info.statusCode()); return receiver; });
            try {
                var response=future.get(seconds+5,TimeUnit.SECONDS);
                if(response.statusCode()<200||response.statusCode()>=300)
                    throw Cloud115Download.status(response.statusCode(),response.headers());
                var result=Cloud115Client.JSON.readTree(response.body());
                if(result==null||!result.isObject()||result.has("state")&&!result.path("state").asBoolean())
                    throw new StorageProviderException(INVALID_RESPONSE);
                return result;
            }catch(Exception failure){
                throw Cloud115Download.classified(failure,seconds);
            }finally{
                future.cancel(true);receiver.abort();
                if (progress != null) {
                    long bodyFinished = progress.finishedAt.get();
                    LOG.log(System.Logger.Level.DEBUG,
                            "115 OSS upload timing: elapsedMs={0} timeoutSeconds={1} bodyReadBytes={2} bodyTotalBytes={3} bodyFinishedMs={4} httpStatus={5}",
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), seconds,
                            progress.bytes.get(), progress.contentLength(), bodyFinished == 0 ? -1 : TimeUnit.NANOSECONDS.toMillis(bodyFinished - started),
                            responseStatus.get());
                }
            }
        }
    }

    /** Counts what HttpClient consumed from the publisher, independently of any server receipt. */
    private static final class BodyProgress implements HttpRequest.BodyPublisher {
        private final HttpRequest.BodyPublisher body;
        private final AtomicLong bytes = new AtomicLong();
        private final AtomicLong finishedAt = new AtomicLong();

        private BodyProgress(HttpRequest.BodyPublisher body) { this.body = body; }
        @Override public long contentLength() { return body.contentLength(); }

        @Override public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
            bytes.set(0);
            finishedAt.set(0);
            body.subscribe(new Flow.Subscriber<ByteBuffer>() {
                @Override public void onSubscribe(Flow.Subscription subscription) { subscriber.onSubscribe(subscription); }
                @Override public void onNext(ByteBuffer chunk) {
                    bytes.addAndGet(chunk.remaining());
                    subscriber.onNext(chunk);
                }
                @Override public void onError(Throwable error) { subscriber.onError(error); }
                @Override public void onComplete() {
                    finishedAt.set(System.nanoTime());
                    subscriber.onComplete();
                }
            });
        }
    }
}
