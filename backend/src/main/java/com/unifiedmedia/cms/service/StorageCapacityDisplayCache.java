package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.StorageNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;

/**
 * 容量展示短时缓存：页面往返、HTTP 与 WS 推送共用同一份查询结果。
 *
 * <p>只服务展示查询。发布前的容量探针与阈值判断仍走 {@link StorageCapacityService#read(StorageNode)}，
 * 不受这里的 TTL 影响。键包含节点、连接配置与容量目录，配置或目录变化后旧结果自然不可达；
 * 节点保存/删除时再显式失效，避免内存里留下无用条目。
 */
@Service
public class StorageCapacityDisplayCache {
    private static final long DEFAULT_WAIT_MILLIS = 5000;

    private record Entry(StorageCapacityService.Capacity capacity,long attemptedAt,UUID nodeId) {}

    /**
     * 缓存管理入口展示用的条目摘要：只描述查询状态与时间，不谎报内存字节。
     * state 为 VALID（TTL 内可复用）或 EXPIRED（时间已过，仅作为失败时的回退值）。
     */
    public record EntryStat(UUID nodeId,String state,long attemptedAt,long capturedAt,long expiresAt,
            boolean stale,boolean refreshFailed) {}

    public record Summary(long ttlSeconds,int entries,int validEntries,int expiredEntries,List<EntryStat> items) {}

    private final StorageCapacityService capacity;
    private final long ttlMillis;
    private final long waitMillis;
    private final Clock clock;
    /** 已完成的展示结果；attemptedAt 用于 TTL，失败重试也按它计算。 */
    private final Map<String,Entry> entries=new ConcurrentHashMap<>();
    /** 同一节点/目录的并发查询只允许一个真实探针在跑。 */
    private final Map<String,CompletableFuture<StorageCapacityService.Capacity>> flights=new ConcurrentHashMap<>();
    /** 远端探针可能长时间阻塞；按需线程避免一个慢节点占满固定线程池。 */
    private final ExecutorService probes=Executors.newCachedThreadPool(task->{
        var thread=new Thread(task,"storage-capacity-probe");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    public StorageCapacityDisplayCache(StorageCapacityService capacity,
            @Value("${cms.storage.capacity-display-ttl-seconds:300}") long ttlSeconds) {
        this(capacity,Math.max(0,ttlSeconds)*1000,DEFAULT_WAIT_MILLIS,Clock.systemUTC());
    }

    StorageCapacityDisplayCache(StorageCapacityService capacity,long ttlMillis,long waitMillis,Clock clock) {
        this.capacity=capacity;
        this.ttlMillis=Math.max(0,ttlMillis);
        this.waitMillis=Math.max(1,waitMillis);
        this.clock=clock;
    }

    /** 页面/WS 展示查询；force 由手动刷新触发，绕过 TTL 但不绕过并发合并。 */
    public StorageCapacityService.Capacity read(StorageNode node,boolean force) {
        return read(node,capacity.directories(node),force);
    }

    /** 按节点并发查询；单个慢节点在超时后回退到上次结果，不拖住其他节点。 */
    public Map<UUID,StorageCapacityService.Capacity> readAll(List<StorageNode> nodes,boolean force) {
        if(nodes.isEmpty())return Map.of();
        var directories=new ArrayList<List<String>>(nodes.size());
        for(var node:nodes)directories.add(capacity.directories(node));
        var futures=new ArrayList<CompletableFuture<StorageCapacityService.Capacity>>(nodes.size());
        for(int i=0;i<nodes.size();i++){
            var node=nodes.get(i);var dirs=directories.get(i);
            futures.add(CompletableFuture.supplyAsync(()->read(node,dirs,force),probes));
        }
        long deadline=clock.millis()+waitMillis;
        var result=new LinkedHashMap<UUID,StorageCapacityService.Capacity>();
        for(int i=0;i<nodes.size();i++){
            var node=nodes.get(i);var dirs=directories.get(i);
            try{
                long remaining=Math.max(1,deadline-clock.millis());
                result.put(node.getId(),futures.get(i).get(remaining,TimeUnit.MILLISECONDS));
            }catch(InterruptedException interrupted){
                Thread.currentThread().interrupt();
                result.put(node.getId(),fallback(key(node,dirs),clock.millis()));
            }catch(ExecutionException|TimeoutException slow){
                futures.get(i).cancel(true);
                result.put(node.getId(),fallback(key(node,dirs),clock.millis()));
            }
        }
        return result;
    }

    /** 节点连接或登录状态变化后失效；目录/路由变化由键自动隔离。 */
    public void invalidate(UUID nodeId) {
        if(nodeId==null)return;
        String prefix=nodeId+":";
        entries.keySet().removeIf(key->key.startsWith(prefix));
    }

    /** 缓存管理入口的清理动作：只丢弃展示结果，发布前容量探针不受影响。 */
    public void invalidateAll() {
        entries.clear();
    }

    /** 当前展示缓存概况；TTL 过后条目仍保留为失败回退值，故需区分有效与已过期。 */
    public Summary summary() {
        long now=clock.millis();
        var items=new ArrayList<EntryStat>(entries.size());
        for(var item:entries.entrySet()){
            var entry=item.getValue();
            boolean valid=now-entry.attemptedAt()<ttlMillis;
            items.add(new EntryStat(entry.nodeId(),valid?"VALID":"EXPIRED",entry.attemptedAt(),
                    entry.capacity().capturedAt(),entry.attemptedAt()+ttlMillis,
                    entry.capacity().stale(),entry.capacity().refreshFailed()));
        }
        items.sort(Comparator.comparing(EntryStat::nodeId));
        int valid=(int)items.stream().filter(item->"VALID".equals(item.state())).count();
        return new Summary(ttlMillis/1000,items.size(),valid,items.size()-valid,List.copyOf(items));
    }

    private StorageCapacityService.Capacity read(StorageNode node,List<String> directories,boolean force) {
        String key=key(node,directories);
        Entry cached=entries.get(key);
        long now=clock.millis();
        if(!force&&cached!=null&&now-cached.attemptedAt()<ttlMillis)return cached.capacity();
        var own=new CompletableFuture<StorageCapacityService.Capacity>();
        var running=flights.putIfAbsent(key,own);
        if(running!=null)return await(running,cached);
        try{
            var fresh=capacity.read(node,directories);
            var value=merge(cached==null?null:cached.capacity(),fresh);
            store(key,node,value);
            own.complete(value);
            return value;
        }catch(RuntimeException unexpected){
            var value=fallback(cached,clock.millis());
            store(key,node,value);
            own.complete(value);
            return value;
        }finally{
            flights.remove(key,own);
        }
    }

    /**
     * 每个节点只保留最新一条展示结果：节点连接/目录变化后键会变化，
     * 旧键不再被读取，也没有继续占用内存的理由；保留的单条仍可在刷新失败时作为回退值。
     */
    private void store(String key,StorageNode node,StorageCapacityService.Capacity value) {
        UUID nodeId=node.getId();
        if(nodeId!=null)entries.keySet().removeIf(existing->!existing.equals(key)&&existing.startsWith(nodeId+":"));
        entries.put(key,new Entry(value,clock.millis(),nodeId));
    }

    private StorageCapacityService.Capacity await(CompletableFuture<StorageCapacityService.Capacity> running,Entry cached) {
        try{
            return running.get(waitMillis,TimeUnit.MILLISECONDS);
        }catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();
            return fallback(cached,clock.millis());
        }catch(ExecutionException|TimeoutException unavailable){
            return fallback(cached,clock.millis());
        }
    }

    /** 失败不刷掉已知值：保留上次成功结果，标 stale 并带上原采集时间。 */
    private StorageCapacityService.Capacity merge(StorageCapacityService.Capacity previous,StorageCapacityService.Capacity fresh) {
        if(previous==null)return fresh;
        if("FAILED".equals(fresh.state())&&hasKnown(previous))return staleOf(previous);
        if("DIRECTORIES".equals(fresh.state())&&!fresh.directories().isEmpty()){
            var prior=new HashMap<String,StorageCapacityService.Directory>();
            for(var directory:previous.directories())prior.put(directory.path(),directory);
            var merged=new ArrayList<StorageCapacityService.Directory>();
            boolean kept=false,failed=false;
            for(var directory:fresh.directories()){
                var old=prior.get(directory.path());
                if("FAILED".equals(directory.state())){
                    failed=true;
                    if(old!=null&&old.availableCapacity()>=0){merged.add(old);kept=true;continue;}
                }
                merged.add(directory);
            }
            if(failed)return new StorageCapacityService.Capacity(-1,-1,-1,"DIRECTORIES",List.copyOf(merged),
                    kept?previous.capturedAt():fresh.capturedAt(),true,true);
        }
        return fresh;
    }

    private StorageCapacityService.Capacity fallback(Entry cached,long now) {
        if(cached==null)return new StorageCapacityService.Capacity(-1,-1,-1,"FAILED",List.of(),now,false,true);
        return hasKnown(cached.capacity())?staleOf(cached.capacity())
                :new StorageCapacityService.Capacity(-1,-1,-1,"FAILED",List.of(),now,false,true);
    }

    private StorageCapacityService.Capacity fallback(String key,long now) {
        return fallback(entries.get(key),now);
    }

    private StorageCapacityService.Capacity staleOf(StorageCapacityService.Capacity known) {
        return new StorageCapacityService.Capacity(known.totalCapacity(),known.usedCapacity(),known.availableCapacity(),
                known.state(),known.directories(),known.capturedAt(),true,true);
    }

    private boolean hasKnown(StorageCapacityService.Capacity value) {
        if(value.directories()!=null&&!value.directories().isEmpty())
            return value.directories().stream().anyMatch(directory->directory.availableCapacity()>=0);
        return value.availableCapacity()>=0;
    }

    private String key(StorageNode node,List<String> directories) {
        String material=node.getProviderType()+"\u0000"+Objects.toString(node.getConnectionConfig(),"")
                +"\u0000"+String.join("\u0000",directories);
        return node.getId()+":"+hash(material);
    }

    private String hash(String value) {
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        }catch(NoSuchAlgorithmException unavailable){
            throw new IllegalStateException("SHA-256 不可用，无法隔离容量展示缓存",unavailable);
        }
    }
}
