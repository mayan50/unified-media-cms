package com.unifiedmedia.cms.pipeline.schedule;

import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 来源读取额度闸门（FIX-01 三段）：读取件声明「storage-read:＋来源节点」键，
 * 经适配器锁外归并到稳定来源身份——同一 115 账号挂多个来源节点共用同一份
 * 读取额度，受阻的远端下载把<b>后续同账号读取留在队列</b>而不占读取线程，
 * 本地／其他账号来源的读取照常推进（读侧对照反例：修前读段无来源额度声明，
 * 多件同账号慢下载可占满读取空位把本地读取挡在队外）。
 *
 * <p>本地来源（LOCAL）不受限——文件系统读取便宜。每身份默认
 * {@code cms.schedule.read-per-identity}（1）件并发：远端账号的请求串行／
 * 下载节流本就由适配器保留，闸门只避免把线程浪费在同账号排队上。
 * 解析（含数据库／注册表查询）只发生在 {@link #normalize}（锁外），
 * acquire/release 持锁期间零查询；适配器未安装时回退按节点计量。
 */
@Component
public class SourceReadGate implements ResourceGate {

    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final int perIdentityLimit;
    private final Map<String,Integer> held=new ConcurrentHashMap<>();
    /** 锁外解析缓存：原始键→凭据、归并身份键→凭据（节点与适配器在运行期不变）。 */
    private final Map<String,Resolved> rawResolved=new ConcurrentHashMap<>();
    private final Map<String,Resolved> effectiveKeys=new ConcurrentHashMap<>();

    public SourceReadGate(StorageNodeRepository nodes,StorageAdapterRegistry adapters,
            @Value("${cms.schedule.read-per-identity:1}") int perIdentityLimit) {
        if(perIdentityLimit<1)throw new IllegalArgumentException("来源读取并发额度必须不小于 1");
        this.nodes=nodes;
        this.adapters=adapters;
        this.perIdentityLimit=perIdentityLimit;
    }

    @Override public boolean supports(String resource) {
        if(resource==null||!resource.startsWith("storage-read:"))return false;
        var id=parse(resource.substring("storage-read:".length()));
        return id!=null&&nodes.findById(id).filter(this::requiresRemoteQuota).isPresent();
    }

    @Override public String normalize(String resource) {
        var resolved=rawResolved.computeIfAbsent(resource,this::resolveKey);
        effectiveKeys.putIfAbsent(resolved.key,resolved);
        return resolved.key;
    }

    private Resolved resolveKey(String resource) {
        var id=parse(resource.substring("storage-read:".length()));
        if(id==null)return new Resolved(resource,null,null);
        var node=nodes.findById(id).orElse(null);
        if(node==null||!requiresRemoteQuota(node))return new Resolved(resource,null,null);
        try {
            var adapter=adapters.getAdapter(node.getProviderType());
            var identity=adapter.readQuotaIdentity(node);
            return new Resolved(identity!=null&&!identity.isBlank()
                    ?"storage-read:identity:"+identity
                    :"storage-read:node:"+id,adapter,node);
        } catch(RuntimeException unavailable) {
            return new Resolved("storage-read:node:"+id,null,node);
        }
    }

    private boolean requiresRemoteQuota(StorageConnection node) {
        try {
            var adapter=adapters.getAdapter(node.getProviderType());
            if(adapter!=null)return adapter.requiresRemoteQuota();
        } catch(RuntimeException unavailable) {
            // 适配器未安装或测试桩未配置时按保守回退
        }
        return !"LOCAL".equalsIgnoreCase(node.getProviderType());
    }

    @Override public synchronized boolean acquire(String key) {
        var resolved=effectiveKeys.get(key);
        if(resolved==null)return true;
        int current=held.getOrDefault(key,0);
        if(current>=perIdentityLimit)return false;
        held.put(key,current+1);
        return true;
    }

    @Override public synchronized void release(String key) { held.merge(key,-1,Integer::sum); }

    private static UUID parse(String value) {
        try { return UUID.fromString(value); }
        catch(RuntimeException ignored) { return null; }
    }

    private record Resolved(String key,StorageAdapter adapter,StorageConnection node) {}
}
