package com.unifiedmedia.cms.plugins.quark;

import com.fasterxml.jackson.databind.JsonNode;
import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.storage.spi.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/** Per-account requests, short metadata cache, and one borrowed credential per operation. */
final class QuarkRuntime {
    final QuarkClient client;
    private final long spacing;
    private final Map<String,Account> accounts=new HashMap<>();
    private final LinkedHashMap<String,Cached> cache=new LinkedHashMap<>(16,.75f,true);
    private record Cached(Object value,Instant expires){}
    /** 采样列举结果：条目 + 第一页免费已知的全目录 _total + 是否截断。 */
    record Sampled(java.util.List<Entry> entries,long total,boolean truncated){}
    private static final class Account {final ReentrantLock operation=new ReentrantLock(true);long next;Instant until=Instant.MIN;}
    QuarkRuntime(){this(new QuarkClient(),Duration.ofSeconds(2));}
    QuarkRuntime(QuarkClient client,Duration spacing){this.client=client;this.spacing=spacing.toNanos();}
    private synchronized Account account(String id){if(!accounts.containsKey(id)&&accounts.size()>=128)throw new StorageProviderException(RATE_LIMITED);return accounts.computeIfAbsent(id,k->new Account());}
    <T>T session(StorageConnection node,StoragePluginServices services,Function<Session,T> operation) {
        String id=(String)node.getConfig().get("accountId");var account=account(id);
        try{
            if(!account.operation.tryLock(30,TimeUnit.SECONDS))throw new StorageProviderException(RATE_LIMITED);
        }catch(InterruptedException cancelled){Thread.currentThread().interrupt();throw new StorageProviderException(UNAVAILABLE);}
        try(var secret=services.secrets().resolveSensitiveValue(node.getConfig().get("cookie")).orElseThrow(()->new StorageProviderException(AUTH_REQUIRED))) {
            byte[] bytes=secret.copyBytes();String original;
            try{char[] chars=new String(bytes,java.nio.charset.StandardCharsets.UTF_8).toCharArray();try{original=QuarkClient.cookie(chars);}finally{Arrays.fill(chars,'\0');}}
            finally{Arrays.fill(bytes,(byte)0);}
            var session=new Session(id,original,account);
            try {
                session.cached("identity",Duration.ofSeconds(60),session::verifyAccount);
                var result=operation.apply(session);
                if(!session.cookie.equals(original)) {
                    char[] before=original.toCharArray(),after=session.cookie.toCharArray();
                    try{
                        if(!services.credentials().replaceIfCurrent(node,"cookie",before,after))throw new StorageProviderException(CONFLICT);
                        // Carry this verified session's entries forward without extending their TTL.
                        String next=id+":"+QuarkClient.hash(session.cookie.getBytes(java.nio.charset.StandardCharsets.UTF_8),"SHA-256")+":";
                        synchronized(cache){
                            var retained=new LinkedHashMap<String,Cached>();
                            for(var entry:cache.entrySet())if(entry.getKey().startsWith(session.key))retained.put(next+entry.getKey().substring(session.key.length()),entry.getValue());
                            cache.keySet().removeIf(k->k.startsWith(session.key));cache.putAll(retained);
                        }
                    }
                    finally{Arrays.fill(before,'\0');Arrays.fill(after,'\0');}
                }
                return result;
            }catch(StorageProviderException failure){if(failure.code()==AUTH_REQUIRED)invalidate(id);throw failure;}
        } finally {account.operation.unlock();}
    }
    Session loginSession(String cookie){return new Session("login",cookie,account("login"));}
    final class Session {
        final String accountId,key;private final Account account;String cookie;
        Session(String id,String cookie,Account account){accountId=id;this.cookie=cookie;this.account=account;key=id+":"+QuarkClient.hash(cookie.getBytes(java.nio.charset.StandardCharsets.UTF_8),"SHA-256")+":";}
        JsonNode api(String path,String method,Map<String,String> query,Object body) {
            var values=new LinkedHashMap<>(query);values.put("pr","ucpro");values.put("fr","pc");
            return request(QuarkClient.API+path,method,values,body,false);
        }
        JsonNode request(String endpoint,String method,Map<String,String> query,Object body,boolean login) {
            synchronized(account) {
                for (int attempt = 0; ; attempt++) {
                    if (Instant.now().isBefore(account.until))
                        throw new StorageProviderException(RATE_LIMITED, Duration.between(Instant.now(), account.until).toSeconds() + 1);
                    long wait = account.next - System.nanoTime();
                    if (wait > 0) try { TimeUnit.NANOSECONDS.sleep(wait); }
                    catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); throw new StorageProviderException(UNAVAILABLE); }
                    account.next = System.nanoTime() + spacing;
                    try {
                        var reply = client.request(endpoint, method, query, body, cookie);
                        cookie = QuarkClient.merge(cookie, reply);
                        return QuarkClient.json(reply, login);
                    } catch (StorageProviderException failure) {
                        if (attempt == 0 && method.equals("GET") && failure.code() == UNAVAILABLE && !Thread.currentThread().isInterrupted()) continue;
                        System.getLogger(QuarkRuntime.class.getName()).log(System.Logger.Level.WARNING,
                                "Quark request stopped: endpoint={0}, code={1}", java.net.URI.create(endpoint).getPath(), failure.code());
                        if (failure.code() == RATE_LIMITED) account.until = Instant.now().plusSeconds(Math.max(60, failure.retryAfterSeconds()));
                        throw failure;
                    }
                }
            }
        }

        String verifyAccount() {return verifyAccount(Map.of());}
        String verifyAccount(Map<String,String> query) {
            var values=new LinkedHashMap<>(query);values.put("fr","pc");values.put("platform","pc");
            // Passport uses success/code, unlike the drive API's numeric status/code.
            var reply=request("https://pan.quark.cn/account/info","GET",values,null,true);
            if(!reply.path("success").asBoolean()||!reply.path("code").asText().equals("OK"))throw new StorageProviderException(AUTH_REQUIRED);
            var data=reply.path("data");
            String uid=QuarkClient.text(data,"uid","user_id");
            // Current Passport returns profile fields; its account id is the __uid session cookie.
            // An id cookie alone is not proof of login: anonymous success/OK has empty data.
            if(uid.isBlank()&&!QuarkClient.text(data,"nickname","mobilekps").isBlank()) {
                for(String field:cookie.split(";")){String[] pair=field.strip().split("=",2);if(pair.length==2&&pair[0].equals("__uid")){uid=pair[1];break;}}
            }
            if(!uid.matches("[a-zA-Z0-9_-]{1,100}")){System.getLogger(QuarkRuntime.class.getName()).log(System.Logger.Level.WARNING,"Quark account response lacks account identity; dataFields={0}, cookieNames={1}",data.properties().stream().map(java.util.Map.Entry::getKey).toList(),Arrays.stream(cookie.split(";")).map(v->v.strip().split("=",2)[0]).toList());throw new StorageProviderException(AUTH_REQUIRED);}
            if(!accountId.equals("login")&&!uid.equals(accountId))throw new StorageProviderException(AUTH_REQUIRED);return uid;
        }
        @SuppressWarnings("unchecked") <T>T cached(String suffix,Duration ttl,java.util.function.Supplier<T> loader) {
            String k=key+suffix;
            synchronized(cache){var c=cache.get(k);if(!ttl.isZero()&&c!=null&&Instant.now().isBefore(c.expires()))return (T)c.value();}
            T value=loader.get();
            synchronized(cache){if(!ttl.isZero()&&(!(value instanceof List<?> list)||list.size()<=10000)&&(!(value instanceof QuarkRuntime.Sampled sampled)||sampled.entries().size()<=10000)){cache.put(k,new Cached(value,Instant.now().plus(ttl)));while(cache.size()>64)cache.remove(cache.keySet().iterator().next());}}
            return value;
        }
        Entry info(String id,String parent,boolean fresh) {
            return cached("entry:"+parent+":"+id,fresh?Duration.ZERO:Duration.ofSeconds(120),()->{
                var data=api("/file/info","GET",Map.of("fid",id,"_fetch_full_path","0"),null).path("data");
                if(!data.isObject()||QuarkClient.text(data,"pdir_fid").isBlank())throw new StorageProviderException(INVALID_RESPONSE);
                var value=entry(data,parent);
                if(!value.id().equals(id))throw new StorageProviderException(INVALID_RESPONSE);
                return value;
            });
        }
        List<Entry> list(String parent,boolean fresh) {return list(parent,fresh,-1).entries();}
        /** 采样列举：总数（_total）第一页免费可知；超预算只取前缀即返回准数，不再翻页凑全量。 */
        QuarkRuntime.Sampled list(String parent,boolean fresh,long maxEntries) {
            return cached("list:"+parent+(maxEntries>=0?":"+maxEntries:""),fresh?Duration.ZERO:Duration.ofSeconds(120),()->{
                var result=new ArrayList<Entry>();var seen=new HashSet<String>();long total=-1;
                for(int page=1;;page++) {
                    var response=api("/file/sort","GET",Map.of("pdir_fid",parent,"_page",String.valueOf(page),"_size","1000","_fetch_total","1","_sort","file_type:asc,file_name:asc"),null);
                    long count=QuarkClient.number(response.path("metadata"),"_total");if(count<0||count>100000||total!=-1&&total!=count)throw new StorageProviderException(INVALID_RESPONSE);total=count;
                    var rows=response.path("data").path("list");if(!rows.isArray()||rows.isEmpty()&&result.size()<total)throw new StorageProviderException(INVALID_RESPONSE);
                    if(maxEntries>=0&&count>maxEntries){
                        var sample=new ArrayList<Entry>();
                        for(var row:rows){if(sample.size()>=maxEntries)break;sample.add(entry(row,parent));}
                        if(sample.isEmpty()&&count>0)throw new StorageProviderException(INVALID_RESPONSE);
                        return new QuarkRuntime.Sampled(List.copyOf(sample),count,true);
                    }
                    for(var row:rows){var entry=entry(row,parent);if(!seen.add(entry.id()))throw new StorageProviderException(CONFLICT);result.add(entry);}
                    if(result.size()==total)return new QuarkRuntime.Sampled(List.copyOf(result),total,false);if(result.size()>total||Thread.currentThread().isInterrupted())throw new StorageProviderException(INVALID_RESPONSE);
                }
            });
        }
    }
    void invalidate(String account){synchronized(cache){cache.keySet().removeIf(k->k.startsWith(account+":"));}}
    record Entry(String id,String parent,String name,boolean directory,long size,long modified,String sha1,String md5) {
        String revision(){return QuarkClient.hash((id+":"+parent+":"+name+":"+size+":"+modified+":"+sha1+":"+md5).getBytes(java.nio.charset.StandardCharsets.UTF_8),"SHA-256");}
    }
    static Entry entry(JsonNode row,String parent) {
        String id=QuarkClient.text(row,"fid"),name=QuarkClient.text(row,"file_name"),actual=QuarkClient.text(row,"pdir_fid");
        boolean directory=row.has("file")?!row.path("file").asBoolean():row.path("file_type").asInt(-1)==0;
        long size=directory?0:QuarkClient.number(row,"size"),modified=QuarkClient.number(row,"updated_at","l_updated_at");
        if(!id.matches("[a-zA-Z0-9_-]{1,100}")||name.isBlank()||name.length()>255||name.contains("/")||name.contains("\\")||Set.of(".","..").contains(name)||name.chars().anyMatch(c->c<32||c==127)||size<0||modified<0||!actual.isBlank()&&!actual.equals(parent))throw new StorageProviderException(INVALID_RESPONSE);
        String sha=QuarkClient.text(row,"sha1").toLowerCase(Locale.ROOT),md5=QuarkClient.text(row,"md5").toLowerCase(Locale.ROOT);
        if(!sha.isBlank()&&!sha.matches("[0-9a-f]{40}")||!md5.isBlank()&&!md5.matches("[0-9a-f]{32}"))throw new StorageProviderException(INVALID_RESPONSE);
        return new Entry(id,parent,name,directory,size,modified,sha,md5);
    }
}
