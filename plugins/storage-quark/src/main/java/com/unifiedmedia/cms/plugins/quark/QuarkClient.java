package com.unifiedmedia.cms.plugins.quark;

import com.fasterxml.jackson.databind.*;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/** Protocol boundary: fixed API origins, bounded bodies, no external response text in exceptions. */
final class QuarkClient {
    static final ObjectMapper JSON=new ObjectMapper();
    static final String API="https://drive-pc.quark.cn/1/clouddrive",UA="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36",REFERER="https://pan.quark.cn/";
    // Download tickets and file reads must use the same client identity.
    static final String DOWNLOAD_UA="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch";
    record Reply(int status,Map<String,List<String>> headers,byte[] body){@Override public String toString(){return "QuarkReply{***}";}}
    interface Transport {Reply send(String method,URI uri,Map<String,String> headers,byte[] body);}
    final Transport transport;
    QuarkClient(){this(new Network());}
    QuarkClient(Transport transport){this.transport=transport;}
    Reply request(String endpoint,String method,Map<String,String> query,Object body,String cookie) {
        URI uri=URI.create(endpoint+(query.isEmpty()?"":(endpoint.contains("?")?"&":"?")+form(query)));
        var headers=new LinkedHashMap<String,String>();headers.put("User-Agent",uri.getPath().equals("/1/clouddrive/file/download")?DOWNLOAD_UA:UA);headers.put("Referer",REFERER);headers.put("Origin","https://pan.quark.cn");headers.put("Accept","application/json");
        if(!cookie.isBlank())headers.put("Cookie",cookie);
        byte[] bytes=null;
        if(body!=null){headers.put("Content-Type","application/json");try{bytes=JSON.writeValueAsBytes(body);}catch(IOException invalid){throw new StorageProviderException(INVALID_RESPONSE);}}
        return checked(transport.send(method,uri,headers,bytes));
    }
    static Reply checked(Reply reply) {
        if(reply.status()==401)throw new StorageProviderException(AUTH_REQUIRED);
        if(reply.status()==404)throw new StorageProviderException(NOT_FOUND);
        if(reply.status()==400){
            try{
                var error=JSON.readTree(reply.body());
                if(error!=null&&error.path("code").asInt(0)==23018)throw new StorageProviderException(FILE_TOO_LARGE);
            }catch(IOException malformed){/* Unknown HTTP error bodies retain the generic transport failure. */}
        }
        if(Set.of(403,405,429).contains(reply.status())) {
            System.getLogger(QuarkClient.class.getName()).log(System.Logger.Level.WARNING,"Quark HTTP access limited: status={0}",reply.status());
            long seconds=reply.headers().entrySet().stream().filter(e->e.getKey().equalsIgnoreCase("Retry-After")).flatMap(e->e.getValue().stream()).filter(v->v.matches("[0-9]{1,8}")).mapToLong(Long::parseLong).findFirst().orElse(60);
            throw new StorageProviderException(RATE_LIMITED,seconds);
        }
        if(reply.status()<200||reply.status()>=300){System.getLogger(QuarkClient.class.getName()).log(System.Logger.Level.WARNING,"Quark HTTP response rejected: status={0}",reply.status());throw new StorageProviderException(UNAVAILABLE);}
        return reply;
    }
    static JsonNode json(Reply reply,boolean login) {
        try {
            var data=JSON.readTree(reply.body());if(data==null||!data.isObject())throw new StorageProviderException(INVALID_RESPONSE);
            if(login)return data;
            int status=data.path("status").asInt(-1),code=data.path("code").asInt(0);
            if(status==200&&code==0)return data;
            System.getLogger(QuarkClient.class.getName()).log(System.Logger.Level.WARNING,"Quark API response rejected: status={0}, code={1}",status,code);
            if(Set.of(401,410).contains(status)||Set.of(31001,31002,32001).contains(code))throw new StorageProviderException(AUTH_REQUIRED);
            if(Set.of(403,429).contains(status))throw new StorageProviderException(RATE_LIMITED,60);
            if(status==404)throw new StorageProviderException(NOT_FOUND);
            throw new StorageProviderException(INVALID_RESPONSE);
        }catch(IOException failure){throw new StorageProviderException(INVALID_RESPONSE);}
    }
    static String cookie(char[] input) {
        if(input.length==0||input.length>16384)throw new StorageProviderException(AUTH_REQUIRED);
        var fields=new LinkedHashMap<String,String>();
        for(String segment:new String(input).split(";")) {
            String[] pair=segment.strip().split("=",2);
            if(pair.length!=2||!pair[0].matches("[A-Za-z0-9_-]{1,80}")||pair[1].isBlank()||!pair[1].matches("[\\x21-\\x3A\\x3C-\\x7E]{1,8192}")||fields.putIfAbsent(pair[0],pair[1])!=null)throw new StorageProviderException(AUTH_REQUIRED);
        }
        if(!fields.containsKey("__pus")&&!fields.containsKey("__puus"))throw new StorageProviderException(AUTH_REQUIRED);
        return fields.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; "));
    }
    static String merge(String cookie,Reply reply) {
        var fields=new LinkedHashMap<String,String>();
        for(String segment:cookie.split(";")){String[] p=segment.strip().split("=",2);if(p.length==2)fields.put(p[0],p[1]);}
        for(var header:reply.headers().entrySet())if(header.getKey().equalsIgnoreCase("Set-Cookie"))for(String value:header.getValue()) {
            List<HttpCookie> cookies;
            try{cookies=HttpCookie.parse(value);}catch(IllegalArgumentException malformed){continue;}
            for(var item:cookies)if(Set.of("__pus","__puus","__kps","__uid").contains(item.getName())&&item.getMaxAge()!=0
                    &&(item.getDomain()==null||item.getDomain().equals("quark.cn")||item.getDomain().endsWith(".quark.cn"))
                    &&item.getValue().matches("[\\x21-\\x3A\\x3C-\\x7E]{1,8192}"))fields.put(item.getName(),item.getValue());
        }
        String result=fields.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; "));
        if(result.length()>16384)throw new StorageProviderException(INVALID_RESPONSE);return result;
    }
    static String form(Map<String,String> values){return values.entrySet().stream().map(e->URLEncoder.encode(e.getKey(),StandardCharsets.UTF_8)+"="+URLEncoder.encode(e.getValue(),StandardCharsets.UTF_8)).collect(java.util.stream.Collectors.joining("&"));}
    static String hash(byte[] data,String algorithm){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance(algorithm).digest(data));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    static String text(JsonNode data,String... keys){for(String key:keys){var v=data.get(key);if(v!=null&&(v.isTextual()||v.isIntegralNumber()))return v.asText();}return "";}
    static long number(JsonNode data,String...keys){for(String key:keys){var v=data.get(key);if(v!=null&&(v.isIntegralNumber()||v.isTextual()&&v.asText().matches("[0-9]{1,18}")))return v.asLong(-1);}return -1;}
    static URI downloadUri(String value) {
        URI uri;try{uri=URI.create(value);}catch(IllegalArgumentException invalid){throw new StorageProviderException(INVALID_RESPONSE);}
        String host=uri.getHost();
        if(!"https".equals(uri.getScheme())||host==null||uri.getUserInfo()!=null||uri.getFragment()!=null||uri.getPort()!=-1&&uri.getPort()!=443
                ||!(host.equals("quark.cn")||host.endsWith(".quark.cn")))throw new StorageProviderException(INVALID_RESPONSE);
        return uri;
    }
    static final class Network implements Transport {
        private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
        public Reply send(String method,URI uri,Map<String,String> headers,byte[] body) {
            var builder=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(25));headers.forEach(builder::header);
            var receiver=new BoundedBody();var pending=client.sendAsync(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(body)).build(),info->receiver);
            try{var reply=pending.get(30,TimeUnit.SECONDS);return new Reply(reply.statusCode(),reply.headers().map(),reply.body());}
            catch(InterruptedException cancelled){Thread.currentThread().interrupt();throw new StorageProviderException(UNAVAILABLE);}
            catch(ExecutionException|TimeoutException unavailable){System.getLogger(QuarkClient.class.getName()).log(System.Logger.Level.WARNING,"Quark transport failed: endpoint={0}, failure={1}",uri.getPath(),unavailable instanceof ExecutionException?unavailable.getCause().getClass().getSimpleName():"TimeoutException");throw new StorageProviderException(UNAVAILABLE);}
            finally{pending.cancel(true);receiver.abort();}
        }
    }
    static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();private final CompletableFuture<byte[]> result=new CompletableFuture<>();private Flow.Subscription subscription;private boolean closed;
        public CompletionStage<byte[]> getBody(){return result;}
        public synchronized void onSubscribe(Flow.Subscription value){if(closed){value.cancel();return;}subscription=value;value.request(1);}
        public synchronized void onNext(List<ByteBuffer> values){if(closed)return;for(var buffer:values){if((long)bytes.size()+buffer.remaining()>4L*1024*1024){abort();return;}byte[] chunk=new byte[buffer.remaining()];buffer.get(chunk);bytes.writeBytes(chunk);}subscription.request(1);}
        public synchronized void onComplete(){if(!closed){closed=true;result.complete(bytes.toByteArray());}}
        public synchronized void onError(Throwable failure){abort();}
        synchronized void abort(){if(closed)return;closed=true;if(subscription!=null)subscription.cancel();result.completeExceptionally(new StorageProviderException(UNAVAILABLE));}
    }
}
