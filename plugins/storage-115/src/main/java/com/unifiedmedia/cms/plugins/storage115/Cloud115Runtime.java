package com.unifiedmedia.cms.plugins.storage115;

import com.fasterxml.jackson.databind.JsonNode;
import com.unifiedmedia.cms.storage.spi.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/** Account-scoped throttling survives adapter factories. Auth-failed sessions cannot serve cached data. */
final class Cloud115Runtime {
    final Cloud115Client client;final AccountRequests requests;
    private final Set<String> invalid=ConcurrentHashMap.newKeySet();
    private final Map<String,AtomicLong> revisions=new ConcurrentHashMap<>();
    private record RequestScope(UUID nodeId, AccountRequests.RateLimitPolicy policy, long policyRevision) {}
    private final ThreadLocal<RequestScope> currentScope = new ThreadLocal<>();
    Cloud115Runtime(){this(new Cloud115Client(),new AccountRequests());}
    Cloud115Runtime(Cloud115Client client,AccountRequests requests){this.client=client;this.requests=requests;}
    AccountRequests.RateLimitPolicy policyFor(Map<String, Object> config) {
        if (config == null || StorageRequestRateLimit.KEYS.stream().noneMatch(k -> config.get(k) != null)) {
            return requests.policy();
        }
        return AccountRequests.RateLimitPolicy.from(StorageRequestRateLimit.from(config, AccountRequests.systemSettings()));
    }
    <T> T withNode(UUID nodeId, Map<String, Object> config, Supplier<T> operation) {
        var previous = currentScope.get();
        currentScope.set(new RequestScope(nodeId, policyFor(config), StorageRequestRateLimit.revisionOf(config)));
        try {
            return operation.get();
        } finally {
            if (previous == null) currentScope.remove();
            else currentScope.set(previous);
        }
    }
    private AtomicLong revision(String account){synchronized(revisions){if(!revisions.containsKey(account)&&revisions.size()>=128)throw new StorageProviderException(UNAVAILABLE);return revisions.computeIfAbsent(account,k->new AtomicLong());}}
    String key(String cookie){String key=Cloud115Client.digest(cookie);if(invalid.contains(key))throw new StorageProviderException(AUTH_REQUIRED);return Cloud115Client.account(cookie)+":"+key+":"+revision(Cloud115Client.account(cookie)).get()+":";}
    <T>T call(String cookie,Supplier<T> operation){
        key(cookie);
        String account = Cloud115Client.account(cookie);
        var scope = currentScope.get();
        try{
            return scope == null
                    ? requests.request(account, ()->{key(cookie);return operation.get();})
                    : requests.request(account, scope.nodeId(), scope.policy(), scope.policyRevision(), ()->{key(cookie);return operation.get();});
        }
        catch(StorageProviderException e){if(e.code()==AUTH_REQUIRED){
            revision(account).incrementAndGet();
            synchronized(invalid){if(invalid.size()>=256)invalid.remove(invalid.iterator().next());invalid.add(Cloud115Client.digest(cookie));}
            requests.invalidate(account+":");
        }throw e;}
    }
    boolean cooling(String account){return requests.cooling(account);}
    /** 冷却解除时刻（无冷却返回 null）：写入闸门据此安排冷却结束后的自行唤醒。 */
    Instant coolingUntil(String account){return requests.coolingUntil(account);}
    <T>T write(String cookie,Supplier<T> operation){key(cookie);return requests.write(Cloud115Client.account(cookie),operation);}
    <T>T read(String cookie,Supplier<T> operation){
        try{return call(cookie,operation);}
        catch(StorageProviderException failure){
            if(failure.code()!=UNAVAILABLE||failure.connectionFailure()!=StorageProviderException.ConnectionFailure.NONE||Thread.currentThread().isInterrupted())throw failure;
            System.getLogger(Cloud115Runtime.class.getName()).log(System.Logger.Level.WARNING,"115 read unavailable; retrying once under the existing account limiter");
            return call(cookie,operation);
        }
    }
    <T>T transfer(String cookie,Supplier<T> operation){
        key(cookie);
        String account = Cloud115Client.account(cookie);
        var scope = currentScope.get();
        return scope == null
                ? requests.transfer(account, null, requests.policy(), 0L, operation)
                : requests.transfer(account, scope.nodeId(), scope.policy(), scope.policyRevision(), operation);
    }
    void refresh(String cookie){key(cookie);changed(cookie);}
    void changed(String cookie){revision(Cloud115Client.account(cookie)).incrementAndGet();requests.invalidate(Cloud115Client.account(cookie)+":");}
    void changed(String cookie,String directory){
        String prefix=key(cookie);
        requests.invalidate(prefix+"directory:"+directory+":");
        requests.invalidate(prefix+"capacity");
    }
    /** 新建子目录拿到 115 回执 cid 后，就地把新目录项追加进父目录列表缓存，
     *  避免同批每新建一本作品目录就清空并整页重扫父目录（如资源库根目录）。 */
    void addCachedDirectoryEntry(String cookie,String parentDirectory,Cloud115Client.Entry entry){
        String prefix=key(cookie);
        String listingKey=prefix+"directory:"+parentDirectory+":listing";
        requests.<Sampled>updateCached(listingKey,existing->{
            if(existing.truncated()||existing.entries().stream().anyMatch(e->e.id().equals(entry.id())))return existing;
            var next=new ArrayList<Cloud115Client.Entry>(existing.entries().size()+1);
            next.addAll(existing.entries());
            next.add(entry);
            return new Sampled(List.copyOf(next),existing.total()+1,false);
        });
        requests.invalidate(prefix+"directory:"+parentDirectory+":browse");
        requests.invalidate(prefix+"directory:"+parentDirectory+":fresh");
    }
    void verify(String cookie){call(cookie,()->{
        var result=client.json("https://webapi.115.com/files","GET",params("0",0,1),cookie);
        validatePage(result,"0",0);return true;
    });}
    /** 采样列举结果：条目 + 第一页免费已知的全目录 count + 是否截断。 */
    record Sampled(java.util.List<Cloud115Client.Entry> entries,long total,boolean truncated){}
    List<Cloud115Client.Entry> list(String cookie,String directory){return list(cookie,directory,false);}
    List<Cloud115Client.Entry> list(String cookie,String directory,boolean fresh){
        return readDirectory(cookie,directory,fresh,false).entries();
    }
    List<Cloud115Client.Entry> browse(String cookie,String directory){return readDirectory(cookie,directory,false,true).entries();}
    /** 采样浏览：count 第一页免费可得；超预算只取当前页条目并如实报准数，不再翻页拉全量（省时也省账号限流额度）。 */
    Sampled browse(String cookie,String directory,long maxEntries){return readDirectory(cookie,directory,false,true,maxEntries);}
    private Sampled readDirectory(String cookie,String directory,boolean fresh,boolean browsing){
        return readDirectory(cookie,directory,fresh,browsing,-1);
    }
    private Sampled readDirectory(String cookie,String directory,boolean fresh,boolean browsing,long maxEntries){
        String key=key(cookie)+"directory:"+directory+(browsing?":browse":fresh?":fresh":":listing")+(maxEntries>=0?":"+maxEntries:"");
        return requests.cached(key,fresh?Duration.ZERO:Duration.ofSeconds(120),()->{
            var entries=new ArrayList<Cloud115Client.Entry>();var seen=new HashSet<String>();long expected=-1;
            for(int offset=0,pages=0;;pages++){
                if(browsing&&pages>=100)throw new StorageProviderException(CONFLICT);
                final int at=offset;
                var page=read(cookie,()->client.json("https://webapi.115.com/files","GET",params(directory,at,1150),cookie));
                validatePage(page,directory,offset);
                long count=Cloud115Client.number(page,"count");if(count<0)throw new StorageProviderException(INVALID_RESPONSE);
                if(count>100000)throw new StorageProviderException(INVALID_RESPONSE);
                // 采样语义：count 免费已知且超预算时，取当前页前缀（最多 maxEntries 条）即返回，绝不翻页凑全量。
                if(maxEntries>=0&&count>maxEntries){
                    var data=page.get("data");if(data==null||!data.isArray())throw new StorageProviderException(INVALID_RESPONSE);
                    var sample=new ArrayList<Cloud115Client.Entry>();
                    for(var row:data){if(sample.size()>=maxEntries)break;sample.add(Cloud115Client.entry(row,directory));}
                    if(sample.isEmpty()&&count>0)throw new StorageProviderException(INVALID_RESPONSE);
                    return new Sampled(List.copyOf(sample),count,true);
                }
                // Browse is a live view: concurrent additions can shift name-sorted pages.
                // Its separate cache must never supply a write/import completeness check.
                if(expected>=0&&expected!=count&&(!browsing||count<expected))throw new StorageProviderException(CONFLICT);
                expected=count;
                var data=page.get("data");if(data==null||!data.isArray()||data.size()==0&&offset<count)throw new StorageProviderException(INVALID_RESPONSE);
                for(var row:data){
                    var entry=Cloud115Client.entry(row,directory);
                    String actualParent=Cloud115Client.text(row,entry.directory()?new String[]{"pid","parent_id"}:new String[]{"cid","parent_id"});
                    if(!actualParent.isBlank()&&!actualParent.equals(directory))throw new StorageProviderException(INVALID_RESPONSE);
                    if(!seen.add(entry.id())){if(browsing)continue;throw new StorageProviderException(CONFLICT);}
                    entries.add(entry);
                }
                offset+=data.size();if(offset>count)throw new StorageProviderException(INVALID_RESPONSE);
                if(offset==count)return new Sampled(List.copyOf(entries),count,false);
                if(Thread.currentThread().isInterrupted())throw new StorageProviderException(UNAVAILABLE);
            }
        });
    }
    private static Map<String,String> params(String cid,int offset,int limit){return Map.of("cid",cid,"offset",String.valueOf(offset),"limit",String.valueOf(limit),"show_dir","1","cur","1","count_folders","1","record_open_time","0","o","file_name","asc","1");}
    private static void validatePage(JsonNode page,String cid,int offset){
        if(!page.has("count"))throw new StorageProviderException(INVALID_RESPONSE);
        if(page.has("offset")&&page.path("offset").asLong(-1)!=offset)throw new StorageProviderException(CONFLICT);
        // This endpoint may silently return root when a directory disappeared. Never accept that fallback.
        if(page.has("path")){
            var path=page.get("path");if(!path.isArray())throw new StorageProviderException(INVALID_RESPONSE);
            String actual=path.isEmpty()?"0":Cloud115Client.text(path.get(path.size()-1),"cid","file_id");
            if(!actual.equals(cid))throw new StorageProviderException(NOT_FOUND);
        }else if(!cid.equals("0"))throw new StorageProviderException(INVALID_RESPONSE);
    }
    Cloud115Client.Entry fresh(String cookie,Cloud115Client.Entry old){
        return fresh(cookie,old,false);
    }
    Cloud115Client.Entry fresh(String cookie,Cloud115Client.Entry old,boolean allowMissingDigest){
        var response=requests.cached(key(cookie)+"info:"+old.id(),Duration.ZERO,()->read(cookie,()->client.json("https://webapi.115.com/files/get_info","GET",Map.of("file_id",old.id()),cookie)));
        var data=response.path("data");if(data.isArray()){if(data.size()!=1)throw new StorageProviderException(NOT_FOUND);data=data.get(0);}
        if(!data.isObject())throw new StorageProviderException(INVALID_RESPONSE);
        // get_info uses full names; listings use abbreviated names.
        String id=Cloud115Client.text(data,"file_id","fid");String name=Cloud115Client.text(data,"file_name","n");String parent=Cloud115Client.text(data,"parent_id","cid");
        long size=Cloud115Client.number(data,"file_size","size","s");String sha=Cloud115Client.text(data,"sha1","sha").toLowerCase(Locale.ROOT);
        boolean missingDigest=allowMissingDigest&&sha.isBlank();
        if(!id.equals(old.id())||!name.equals(old.name())||!parent.equals(old.parent())||size!=old.size()
                ||!missingDigest&&(!sha.matches("[0-9a-f]{40}")||!old.sha1().isBlank()&&!old.sha1().equals(sha))){
            refresh(cookie);throw new StorageProviderException(CONFLICT);
        }
        String pick=Cloud115Client.text(data,"pick_code","pickcode","pc");if(pick.isBlank())pick=old.pickcode();
        if(pick.isBlank()&&!allowMissingDigest)throw new StorageProviderException(INVALID_RESPONSE);
        long modified=Cloud115Client.number(data,"ptime","user_ptime","te","utime","user_utime","t");
        if(modified<=0)modified=old.modified();
        return new Cloud115Client.Entry(id,parent,name,false,size,modified,sha,pick);
    }
    /** 按对象数字 ID 实时直查 get_info（FIX-01 复核七轮组2）：验证对象 ID、父目录与元数据，
     *  避免下载/发布核对为了定位一个已知 ID 而重扫整个父目录（大目录一次列举可达数十页）。
     *  目录对象或缺失对象返回 empty（由调用方按常规路径回退或报 NOT_FOUND）。 */
    Optional<Cloud115Client.Entry> directInfo(String cookie,String fileId,String expectedParent){
        JsonNode response;
        try{
            response=requests.cached(key(cookie)+"info:"+fileId,Duration.ZERO,
                    ()->read(cookie,()->client.json("https://webapi.115.com/files/get_info","GET",Map.of("file_id",fileId),cookie)));
        }catch(StorageProviderException missing){
            if(missing.code()==NOT_FOUND)return Optional.empty();
            throw missing;
        }
        var data=response.path("data");
        if(data.isArray()){if(data.size()!=1)return Optional.empty();data=data.get(0);}
        if(!data.isObject())throw new StorageProviderException(INVALID_RESPONSE);
        boolean directory=data.has("file_category")&&data.path("file_category").asInt()==0
                ||data.has("is_directory")&&data.path("is_directory").asBoolean();
        if(directory)return Optional.empty();
        String id=Cloud115Client.text(data,"file_id","fid");
        String name=Cloud115Client.text(data,"file_name","n");
        String parent=Cloud115Client.text(data,"parent_id","cid");
        if(!id.equals(fileId)||name.isBlank()||!parent.equals(expectedParent))return Optional.empty();
        long size=Cloud115Client.number(data,"file_size","size","s");
        long modified=Cloud115Client.number(data,"ptime","user_ptime","te","utime","user_utime","t");
        String sha=Cloud115Client.text(data,"sha1","sha").toLowerCase(Locale.ROOT);
        String pick=Cloud115Client.text(data,"pick_code","pickcode","pc");
        return Optional.of(new Cloud115Client.Entry(id,parent,name,false,size,modified,sha,pick));
    }
}
