package com.unifiedmedia.cms.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import static com.unifiedmedia.cms.ai.AiServiceException.Code.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.*;
import java.io.ByteArrayOutputStream;

/** Bounded, single-attempt transport. Vendor bodies and credential URLs never escape. */
@Component
public class AiHttp {
    private static final HttpClient CLIENT=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    public JsonNode request(String url,String key,Object body,int seconds) {
        return request(url,key,body,seconds,java.util.Map.of(),()->false);
    }
    public JsonNode request(String url,String key,Object body,int seconds,java.util.function.BooleanSupplier cancelled) {
        return request(url,key,body,seconds,java.util.Map.of(),cancelled);
    }
    /** Extra headers are entry-point requirements (e.g. OpenCode Go session header), not vendor auth. */
    public JsonNode request(String url,String key,Object body,int seconds,java.util.Map<String,String> headers,java.util.function.BooleanSupplier cancelled) {
        CompletableFuture<HttpResponse<byte[]>> pending=null;
        try {
            if(cancelled.getAsBoolean())throw new AiServiceException(INTERRUPTED);
            var request=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(seconds)).header("Accept","application/json");
            for(var header:headers.entrySet())request.header(header.getKey(),header.getValue());
            if(key!=null&&!key.isBlank())request.header("Authorization","Bearer "+key);
            if(body==null)request.GET();
            else request.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(new ObjectMapper().writeValueAsString(body)));
            pending=CLIENT.sendAsync(request.build(),ignored->new LimitedBody());
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);
            HttpResponse<byte[]> response;
            while(true){
                if(cancelled.getAsBoolean())throw new AiServiceException(INTERRUPTED);
                long remaining=deadline-System.nanoTime();
                if(remaining<=0)throw new TimeoutException();
                try {response=pending.get(Math.min(remaining,TimeUnit.MILLISECONDS.toNanos(100)),TimeUnit.NANOSECONDS);break;}
                catch(TimeoutException waiting){if(System.nanoTime()>=deadline)throw waiting;}
            }
            int status=response.statusCode();
            if(status==401||status==403)throw new AiServiceException(AUTHENTICATION);
            if(status==402)throw new AiServiceException(BILLING);
            if(status==404||status==405)throw new AiServiceException(body==null?MODEL_LIST_UNSUPPORTED:INFERENCE_UNSUPPORTED);
            if(status==429)throw new AiServiceException(RATE_LIMITED);
            if(status<200||status>=300)throw new AiServiceException(status>=500?UPSTREAM_UNAVAILABLE:REQUEST_REJECTED);
            JsonNode json;
            try{json=new ObjectMapper().readTree(response.body());}
            catch(Exception invalid){throw new AiServiceException(INVALID_RESPONSE);}
            if(json==null||!json.isObject())throw new AiServiceException(INVALID_RESPONSE);
            return json;
        } catch(ResponseStatusException safe) {throw safe;}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new AiServiceException(INTERRUPTED);}
        catch(TimeoutException timeout){throw new AiServiceException(TIMEOUT);}
        catch(Exception error){
            Throwable cause=error;
            for(int depth=0;cause!=null&&depth<16;depth++,cause=cause.getCause())
                if(cause instanceof HttpTimeoutException)throw new AiServiceException(TIMEOUT);
                else if(cause instanceof InvalidBody)throw new AiServiceException(INVALID_RESPONSE);
            throw new AiServiceException(CONNECTION);
        }finally{if(pending!=null&&!pending.isDone())pending.cancel(true);}
    }
    private static final class InvalidBody extends RuntimeException { }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> done=new CompletableFuture<>();
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        public CompletionStage<byte[]> getBody(){return done;}
        public void onSubscribe(Flow.Subscription value){subscription=value;value.request(Long.MAX_VALUE);}
        public void onNext(List<ByteBuffer> buffers){for(var buffer:buffers){
            if(bytes.size()+buffer.remaining()>2*1024*1024){subscription.cancel();done.completeExceptionally(new InvalidBody());return;}
            byte[] part=new byte[buffer.remaining()];buffer.get(part);bytes.writeBytes(part);
        }}
        public void onComplete(){done.complete(bytes.toByteArray());}
        public void onError(Throwable failure){done.completeExceptionally(new IllegalStateException("response failed"));}
    }
}
