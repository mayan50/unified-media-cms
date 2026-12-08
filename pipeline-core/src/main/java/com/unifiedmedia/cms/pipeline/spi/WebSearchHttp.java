package com.unifiedmedia.cms.pipeline.spi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** Shared bounded transport. Providers supply fixed official endpoints; no redirects or retries. */
public final class WebSearchHttp {
    private WebSearchHttp(){}
    @FunctionalInterface public interface Transport { JsonNode get(URI uri,Map<String,String> headers); }
    public static String encode(String value){return URLEncoder.encode(value,StandardCharsets.UTF_8);}
    public static Transport transport(){return transport(Duration.ofSeconds(5),Duration.ofSeconds(20));}
    static Transport transport(Duration connectTimeout,Duration requestTimeout){return (uri,headers)->{
        try {
            var builder=HttpRequest.newBuilder(uri).timeout(requestTimeout).GET();
            headers.forEach(builder::header);builder.header("Accept","application/json");
            var client=HttpClient.newBuilder().connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build();
            var response=client.send(builder.build(),ignored->new BoundedBody());
            if(response.statusCode()==401||response.statusCode()==403)throw new WebSearchException(WebSearchException.Code.AUTH);
            if(response.statusCode()==429)throw new WebSearchException(WebSearchException.Code.RATE_LIMIT);
            if(response.statusCode()<200||response.statusCode()>=300) {
                // Brave reports invalid tokens as HTTP 422, not 401. Inspect only fixed codes;
                // never surface upstream detail, URLs or credentials.
                String code="";
                try { code=new ObjectMapper().readTree(response.body()).path("error").path("code").asText(""); }
                catch(Exception ignored) { }
                if(Set.of("SUBSCRIPTION_TOKEN_INVALID","SUBSCRIPTION_TOKEN_EXPIRED","SUBSCRIPTION_NOT_FOUND").contains(code))
                    throw new WebSearchException(WebSearchException.Code.AUTH);
                if("QUOTA_LIMITED".equals(code))throw new WebSearchException(WebSearchException.Code.QUOTA);
                if("RATE_LIMITED".equals(code))throw new WebSearchException(WebSearchException.Code.RATE_LIMIT);
                throw new WebSearchException(response.statusCode()>=500?WebSearchException.Code.SERVICE
                    :response.statusCode()>=400?WebSearchException.Code.INVALID_REQUEST:WebSearchException.Code.INVALID_RESPONSE);
            }
            JsonNode json;
            try {json=new ObjectMapper().readTree(response.body());}
            catch(java.io.IOException e){throw new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);}
            if(json==null||!json.isObject())throw new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);
            return json;
        }catch(WebSearchException e){throw e;}
        catch(HttpTimeoutException e){throw new WebSearchException(WebSearchException.Code.TIMEOUT);}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new WebSearchException(WebSearchException.Code.NETWORK);}
        catch(Exception e){
            for(Throwable cause=e;cause!=null;cause=cause.getCause())
                if(cause instanceof WebSearchException safe)throw new WebSearchException(safe.code());
            throw new WebSearchException(WebSearchException.Code.NETWORK);
        }
    };}
    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> done=new CompletableFuture<>();
        private final ByteArrayOutputStream data=new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        public CompletionStage<byte[]> getBody(){return done;}
        public void onSubscribe(Flow.Subscription s){subscription=s;s.request(Long.MAX_VALUE);}
        public void onNext(List<ByteBuffer> buffers){
            for(var b:buffers){
                if(data.size()+b.remaining()>2*1024*1024){subscription.cancel();done.completeExceptionally(new WebSearchException(WebSearchException.Code.INVALID_RESPONSE));return;}
                byte[] bytes=new byte[b.remaining()];b.get(bytes);data.writeBytes(bytes);
            }
        }
        public void onError(Throwable t){done.completeExceptionally(t);}
        public void onComplete(){done.complete(data.toByteArray());}
    }
    public static WebSearchProvider.Result result(JsonNode node,String urlField,String snippetField){
        String title=node.path("title").asText("");String url=node.path(urlField).asText("");
        try {
            URI uri=URI.create(url);
            if(url.length()>4096||uri.getScheme()==null||!Set.of("http","https").contains(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||title.isBlank())return null;
        }catch(IllegalArgumentException e){return null;}
        var snippets=new ArrayList<String>();
        if(node.path("extra_snippets").isArray())for(var s:node.path("extra_snippets"))if(s.isTextual()&&snippets.size()<5)snippets.add(limit(s.asText(),4000));
        return new WebSearchProvider.Result(limit(title,500),url,limit(node.path(snippetField).asText(""),4000),snippets);
    }
    private static String limit(String text,int max){return text.length()>max?text.substring(0,max):text;}
}
