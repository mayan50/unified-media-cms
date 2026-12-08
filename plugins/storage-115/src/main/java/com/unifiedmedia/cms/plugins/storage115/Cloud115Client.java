package com.unifiedmedia.cms.plugins.storage115;

import com.fasterxml.jackson.databind.*;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/** Protocol implementation, no backend entities and no third-party credential relay. */
final class Cloud115Client {
    private static final System.Logger LOG=System.getLogger(Cloud115Client.class.getName());
    static final String UA="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36";
    static final ObjectMapper JSON=new ObjectMapper();
    interface Transport {
        Reply send(String method,URI uri,Map<String,String> headers,String body);
        default Reply sendBinary(URI uri,Map<String,String> headers,byte[] body){throw new UnsupportedOperationException();}
    }
    record Reply(int status,Map<String,List<String>> headers,byte[] body){@Override public String toString(){return "115Reply{***}";}}
    private final Transport transport;
    Cloud115Client(){this(new Network());}
    Cloud115Client(Transport transport){this.transport=transport;}
    static final class IdlePoll extends RuntimeException {IdlePoll(){super(null,null,false,false);}}
    static final class Network implements Transport {
        private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
        public Reply send(String method,URI uri,Map<String,String> headers,String body){
            return request(method,uri,headers,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body));
        }
        public Reply sendBinary(URI uri,Map<String,String> headers,byte[] body){return request("POST",uri,headers,HttpRequest.BodyPublishers.ofByteArray(body));}
        private Reply request(String method,URI uri,Map<String,String> headers,HttpRequest.BodyPublisher body){
            var b=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(25));headers.forEach(b::header);
            b.method(method,body);
            var receiver=new ByteBody();var future=client.sendAsync(b.build(),info->receiver);
            try{
                var response=future.get(30,TimeUnit.SECONDS);
                return new Reply(response.statusCode(),response.headers().map(),response.body());
            }catch(InterruptedException e){Thread.currentThread().interrupt();throw new StorageProviderException(UNAVAILABLE);}
            catch(ExecutionException e){
                if(uri.getPath().equals("/get/status/")&&e.getCause() instanceof HttpTimeoutException&&!(e.getCause() instanceof HttpConnectTimeoutException))throw new IdlePoll();
                LOG.log(System.Logger.Level.WARNING,"115 request failed: method={0}, endpoint={1}, cause={2}",method,uri.getPath(),e.getCause().getClass().getSimpleName());
                throw transportFailure(e.getCause());
            }
            catch(TimeoutException e){if(uri.getPath().equals("/get/status/"))throw new IdlePoll();LOG.log(System.Logger.Level.WARNING,"115 request timed out: method={0}, endpoint={1}",method,uri.getPath());throw new StorageProviderException(UNAVAILABLE);}
            catch(IllegalArgumentException e){throw new StorageProviderException(UNAVAILABLE);}
            finally{future.cancel(true);receiver.abort();}
        }
    }
    static StorageProviderException transportFailure(Throwable failure){
        var reason=StorageProviderException.ConnectionFailure.NONE;
        for(Throwable cause=failure;cause!=null;cause=cause.getCause()){
            if(cause instanceof StorageProviderException known)return known;
            if(cause instanceof UnknownHostException||cause instanceof java.nio.channels.UnresolvedAddressException){reason=StorageProviderException.ConnectionFailure.DNS_FAILURE;break;}
            if(cause instanceof HttpConnectTimeoutException){reason=StorageProviderException.ConnectionFailure.CONNECT_TIMEOUT;break;}
            // HttpClient may wrap unresolved-address evidence in ConnectException; keep looking for it.
            if(cause instanceof ConnectException)reason=StorageProviderException.ConnectionFailure.CONNECT_FAILED;
        }
        return reason==StorageProviderException.ConnectionFailure.NONE?new StorageProviderException(UNAVAILABLE):StorageProviderException.connectionUnavailable(reason);
    }
    /** Bounds both bytes and elapsed body time, including responses that stall after their headers. */
    static final class ByteBody implements HttpResponse.BodySubscriber<byte[]> {
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();private final CompletableFuture<byte[]> result=new CompletableFuture<>();
        private Flow.Subscription subscription;private boolean closed;
        public CompletionStage<byte[]> getBody(){return result;}
        public synchronized void onSubscribe(Flow.Subscription value){if(closed||subscription!=null){value.cancel();return;}subscription=value;value.request(1);}
        public synchronized void onNext(List<ByteBuffer> values){
            if(closed)return;
            for(var buffer:values){if((long)bytes.size()+buffer.remaining()>8L*1024*1024){fail(INVALID_RESPONSE);return;}byte[] chunk=new byte[Math.min(65536,buffer.remaining())];while(buffer.hasRemaining()){int n=Math.min(chunk.length,buffer.remaining());buffer.get(chunk,0,n);bytes.write(chunk,0,n);}}
            subscription.request(1);
        }
        public synchronized void onComplete(){if(!closed){closed=true;result.complete(bytes.toByteArray());}}
        public synchronized void onError(Throwable error){if(!closed)LOG.log(System.Logger.Level.WARNING,"115 response body failed: cause={0}",error.getClass().getSimpleName());fail(UNAVAILABLE);}
        synchronized void abort(){fail(UNAVAILABLE);}
        private void fail(StorageProviderException.Code code){if(closed)return;closed=true;if(subscription!=null)subscription.cancel();result.completeExceptionally(new StorageProviderException(code));}
    }
    JsonNode json(String endpoint,String method,Map<String,String> values,String cookie){
        return jsonReply(endpoint,method,values,cookie).data();
    }
    record JsonReply(JsonNode data,String accessCookie){@Override public String toString(){return "115JsonReply{***}";}}
    JsonReply jsonReply(String endpoint,String method,Map<String,String> values,String cookie){
        var reply=send(endpoint,method,values,cookie);
        try{
            var data=JSON.readTree(reply.body());if(data==null||!data.isObject())throw new StorageProviderException(INVALID_RESPONSE);
            var state=data.get("state");int code=0;for(String field:List.of("code","errno","errNo")){int candidate=data.path(field).asInt(0);if(candidate!=0){code=candidate;break;}}
            if(state!=null&&!(state.isBoolean()?state.asBoolean():state.asText().equals("1"))||state==null&&code!=0){
                if(Set.of(911,990005,40140117).contains(code))throw new StorageProviderException(RATE_LIMITED);
                if(Set.of(99,401,990001,40140116).contains(code))throw new StorageProviderException(AUTH_REQUIRED);
                if(Set.of(20004,20018,50003).contains(code))throw new StorageProviderException(NOT_FOUND);
                LOG.log(System.Logger.Level.WARNING,"115 rejected request: endpoint={0}, responseCode={1}",URI.create(endpoint).getPath(),code);
                throw new StorageProviderException(UNAVAILABLE);
            }
            var access=new LinkedHashMap<String,String>();
            for(var header:reply.headers().entrySet())if(header.getKey().equalsIgnoreCase("Set-Cookie"))for(String value:header.getValue())try{
                for(var item:HttpCookie.parse(value)){
                    boolean edge=item.getName().equalsIgnoreCase("acw_tc")&&item.getValue().matches("[\\x21-\\x3A\\x3C-\\x7E]{1,4096}");
                    // Web download tickets also carry a short-lived cookie with a hash-shaped name and value.
                    boolean download=endpoint.equals("https://webapi.115.com/files/download")
                            &&item.getName().matches("(?i)[0-9a-f]{32}")&&item.getValue().matches("(?i)[0-9a-f]{32}");
                    if(edge||download)access.put(item.getName(),item.getValue());
                }
            }catch(IllegalArgumentException ignored){/* Ignore malformed optional transport cookies. */}
            return new JsonReply(data,access.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        }catch(IOException e){LOG.log(System.Logger.Level.WARNING,"115 invalid JSON: endpoint={0}",URI.create(endpoint).getPath());throw new StorageProviderException(INVALID_RESPONSE);}
    }
    Reply send(String endpoint,String method,Map<String,String> values,String cookie){
        String form=form(values);var headers=new LinkedHashMap<String,String>();headers.put("User-Agent",UA);headers.put("Referer","https://115.com/");headers.put("Accept","application/json");
        if(cookie!=null&&!cookie.isBlank())headers.put("Cookie",cookie);
        if(method.equals("POST"))headers.put("Content-Type","application/x-www-form-urlencoded");
        var response=transport.send(method,URI.create(endpoint+(method.equals("GET")&&!form.isEmpty()?(endpoint.contains("?")?"&":"?")+form:"")),headers,method.equals("POST")?form:null);
        return checked(response);
    }
    static long retryAfterSeconds(String value){
        String delay=value.strip();
        try{return Long.parseLong(delay);}
        catch(NumberFormatException notNumeric){
            try{
                var deadline=java.time.ZonedDateTime.parse(delay,java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                return java.time.Duration.between(java.time.Instant.now(),deadline).toSeconds();
            }catch(java.time.format.DateTimeParseException invalid){
                return 0;
            }
        }
    }

    static Reply checked(Reply response){
        if(response.status()==429){
            String retry=response.headers().entrySet().stream().filter(e->e.getKey().equalsIgnoreCase("Retry-After")).flatMap(e->e.getValue().stream()).findFirst().orElse("");
            throw new StorageProviderException(RATE_LIMITED,retryAfterSeconds(retry));
        }
        if(response.status()==403||response.status()==405){
            String retry=response.headers().entrySet().stream().filter(e->e.getKey().equalsIgnoreCase("Retry-After")).flatMap(e->e.getValue().stream()).findFirst().orElse("");
            long retrySeconds=retryAfterSeconds(retry);
            // 仅在存在明确限频证据（Retry-After 或已知 115 限频业务码）时归类 RATE_LIMITED 并触发冷却；
            // 无证据的 403/405 按服务拒绝（原因待确认）呈现，不误触发账号冷却，也不自动重试。
            if(retrySeconds>0)throw new StorageProviderException(RATE_LIMITED,retrySeconds);
            if(response.body()!=null&&response.body().length>0){
                try{
                    var data=JSON.readTree(response.body());
                    if(data!=null&&data.isObject()){
                        int code=0;
                        for(String field:List.of("code","errno","errNo")){int c=data.path(field).asInt(0);if(c!=0){code=c;break;}}
                        if(Set.of(911,990005,40140117).contains(code))throw new StorageProviderException(RATE_LIMITED);
                        if(Set.of(99,401,990001,40140116).contains(code))throw new StorageProviderException(AUTH_REQUIRED);
                    }
                }catch(IOException ignored){/* 非 JSON 响应体，按服务拒绝呈现 */}
            }
            LOG.log(System.Logger.Level.WARNING,"115 service rejected request: status={0}",response.status());
            throw StorageProviderException.serviceRejected(response.status());
        }
        if(response.status()==401)throw new StorageProviderException(AUTH_REQUIRED);
        if(response.status()<200||response.status()>=300){LOG.log(System.Logger.Level.WARNING,"115 HTTP failure: status={0}",response.status());throw new StorageProviderException(UNAVAILABLE);}
        return response;
    }
    JsonNode hashUpload(String cookie,Map<String,String> fields){
        var envelope=Cloud115HashCipher.encode(fields,java.time.Instant.now().getEpochSecond());
        var headers=Map.of("User-Agent",Cloud115HashCipher.UA,"Referer","https://115.com/","Cookie",cookie,"Content-Type","application/x-www-form-urlencoded");
        byte[] body=envelope.body();
        try{
            var reply=checked(transport.sendBinary(URI.create("https://uplb.115.com/4.0/initupload.php?k_ec="+URLEncoder.encode(envelope.token(),StandardCharsets.UTF_8)),headers,body));
            var data=JSON.readTree(Cloud115HashCipher.decode(reply.body()));
            if(data==null||!data.isObject())throw new StorageProviderException(INVALID_RESPONSE);
            // UploadInitResp.statuscode is separate from status; 0/701 are non-error codes.
            // https://github.com/SheltonZhu/115driver/blob/542720cb0034954750454e89f32b4852add6e2a9/pkg/driver/response.go
            int code=data.path("statuscode").asInt(0);
            if(code==99||code==990001)throw new StorageProviderException(AUTH_REQUIRED);
            if(code!=0&&code!=701)throw new StorageProviderException(INVALID_RESPONSE);
            var state=data.get("state");
            if(state!=null&&!(state.isBoolean()?state.asBoolean():state.asText().equals("1"))){
                // Cookie error envelopes, not OpenAPI token codes or arbitrary upload statuses.
                // https://github.com/ChenyangGao/p115client/blob/856e4f8f09ce034534bd458f06d3dee4474a1698/p115client/client.py
                for(String field:List.of("errno","errNo","code")){int candidate=data.path(field).asInt(0);if(candidate!=0){code=candidate;break;}}
                if(code==99||code==990001)throw new StorageProviderException(AUTH_REQUIRED);
                if(code==911||code==990005)throw new StorageProviderException(RATE_LIMITED);
                throw new StorageProviderException(INVALID_RESPONSE);
            }
            return data;
        }catch(IOException invalid){throw new StorageProviderException(INVALID_RESPONSE);}
        finally{Arrays.fill(body,(byte)0);}
    }
    /** Decode only the file receipt formats, then verify every field through get_info before accepting it.
     * Wire format reference: p115pickcode protocol documentation (not a runtime dependency).
     */
    static String receiptFileId(String pickcode){
        if(!pickcode.matches("[a-e][0-9a-z]{5,40}"))return "";
        String alphabet="0123456789abcdefghijklmnopqrstuvwxyz";
        String table=switch(pickcode.charAt(0)){
            case 'a'->"fuln1ytpj3smg8d5a094qh7cxkbi62zvewro";
            case 'b'->"sk721n9a0emlfpcrzbqdw3gjh6ty5xui48vo";
            case 'c'->"ywcz3hite6f1j0guoakvdb2ns7p8qr9ml5x4";
            case 'd'->"rq2vl5o7wsken9u8tp4jg3zbyc6xmhifd01a";
            default->"ljm9eqbcfhw7ktv3x1dgp5ua8y6s4znr2io0";
        };
        if(table.charAt(alphabet.indexOf(pickcode.charAt(pickcode.length()-4)))!='0')return "";
        var plain=new StringBuilder();
        for(int i=1;i<pickcode.length()-4;i++)plain.append(table.charAt(alphabet.indexOf(pickcode.charAt(i))));
        String id=new java.math.BigInteger(plain.toString(),36).toString();
        return id.matches("[1-9][0-9]{0,24}")?id:"";
    }
    static String form(Map<String,String> fields){return fields.entrySet().stream().map(e->URLEncoder.encode(e.getKey(),StandardCharsets.UTF_8)+"="+URLEncoder.encode(e.getValue(),StandardCharsets.UTF_8)).collect(java.util.stream.Collectors.joining("&"));}
    static String cookie(char[] input){
        if(input.length==0||input.length>16384)throw new StorageProviderException(AUTH_REQUIRED);
        var fields=new LinkedHashMap<String,String>();
        for(String part:new String(input).split(";")){
            String[] pair=part.trim().split("=",2);if(pair.length!=2||!Set.of("UID","CID","SEID","KID").contains(pair[0]))continue;
            if(pair[1].isBlank()||pair[1].length()>8192||pair[1].chars().anyMatch(c->c<=32||c>=127)||fields.putIfAbsent(pair[0],pair[1])!=null)throw new StorageProviderException(AUTH_REQUIRED);
        }
        if(!fields.keySet().containsAll(Set.of("UID","CID","SEID")))throw new StorageProviderException(AUTH_REQUIRED);
        var result=fields.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; "));account(result);return result;
    }
    static String account(String cookie){var m=java.util.regex.Pattern.compile("(?:^|;\\s*)UID=([1-9][0-9]{0,24})_[^;]+(?:;|$)").matcher(cookie);if(!m.find())throw new StorageProviderException(AUTH_REQUIRED);return m.group(1);}
    static String digest(String text){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException();}}
    record Entry(String id,String parent,String name,boolean directory,long size,long modified,String sha1,String pickcode){}
    static Entry entry(JsonNode row,String parent){
        boolean directory=!row.hasNonNull("fid")&&!row.hasNonNull("file_id")||row.has("file_category")&&row.path("file_category").asInt()==0||row.has("is_directory")&&row.path("is_directory").asBoolean();
        String id=text(row,directory?new String[]{"cid","file_id","id"}:new String[]{"fid","file_id","id"});
        String name=text(row,"n","file_name","fn");String sha=text(row,"sha","sha1");
        if(!id.matches("[1-9][0-9]{0,24}")||name.isBlank()||name.length()>255||name.contains("/")||name.contains("\\")||name.chars().anyMatch(c->c<32||c==127)||Set.of(".","..").contains(name))throw new StorageProviderException(INVALID_RESPONSE);
        long size=number(row,"s","file_size","fs"),modified=number(row,"te","user_utime","t","upt");
        if(size<0||modified<0)throw new StorageProviderException(INVALID_RESPONSE);
        return new Entry(id,parent,name,directory,size,modified,sha.toLowerCase(Locale.ROOT),text(row,"pc","pick_code","pickcode"));
    }
    static String text(JsonNode row,String... names){for(String n:names)if(row.hasNonNull(n)&&row.get(n).isValueNode())return row.get(n).asText();return "";}
    static long number(JsonNode row,String... names){String v=text(row,names);try{return v.isBlank()?0:Long.parseLong(v);}catch(NumberFormatException e){throw new StorageProviderException(INVALID_RESPONSE);}}
}
