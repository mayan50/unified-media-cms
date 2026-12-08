package com.unifiedmedia.cms.pipeline.schedule;

import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 远程目标写入额度闸门：按「storage-write:＋目标节点」键核对，经适配器
 * <b>锁外归并</b>到稳定资源身份——同一 115 账号挂多个节点时共用同一份额度
 * （{@code writeQuotaIdentity}，如 {@code "CLOUD115:<账号ID>"}），不同节点
 * 不再各占一份（FIX-01 三段反例：两节点同账号曾双倍占用写入线程）。
 *
 * <p>本地目标（LOCAL）不受本闸门约束——文件系统写入便宜，占写入队列空位
 * 即可；远程目标（115／网盘／对象存储等）按身份串行写入
 * （{@code cms.schedule.remote-write-per-node}，默认 1）：一个身份写入进行中
 * 时，同身份的后续写入留在队列不占槽；账号限频冷却中（{@code writeAdmissible}
 * 为 false）同样留队列等待，不失败、不占线程空转——冷却受阻时按适配器给出的
 * 解除时刻（{@code writeBlockedUntil}）安排一次自行唤醒（FIX-01 复核二轮：
 * 冷却结束后无新提交／归还也能开工），纯额度占用仍由归还触发的重扫描放行；
 * 等 115 账号写锁、冷却或重试的语义由既有适配器保留，本闸门只决定“现在能不
 * 能开工”。插件重载换代后解析凭据按换代令牌自动重解析，不沿用旧适配器实例
 * 的冷却状态。键即额度、额度即键：闸门不认识图书或视频，也不认识具体厂商
 * ——身份键由存储适配器出具，本闸门只做归并与计数；解析（含数据库／注册表
 * 查询）只发生在 {@link #normalize}（锁外），acquire/release 持锁期间零查询。
 */
@Component
public class RemoteTargetWriteGate implements ResourceGate {

    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final int perIdentityLimit;
    private final Clock clock;
    private final Map<String,Integer> held=new ConcurrentHashMap<>();
    /** 锁外解析缓存：原始键→凭据、归并身份键→凭据（插件换代时凭重解析刷新）。 */
    private final Map<String,Resolved> rawResolved=new ConcurrentHashMap<>();
    private final Map<String,Resolved> effectiveKeys=new ConcurrentHashMap<>();
    /** 冷却唤醒：键→已安排未触发的定时（触发后自除，受阻时才重新安排）。 */
    private final Set<String> wakeScheduled=ConcurrentHashMap.newKeySet();
    private volatile Runnable recheck;
    private volatile WakeTimer timer;
    private volatile RateLimitCooldownResumeService persistedCooldowns;

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setPersistedCooldowns(RateLimitCooldownResumeService persistedCooldowns) {
        this.persistedCooldowns=persistedCooldowns;
    }

    // 双构造器（公开生产＋包内可注入时钟）后单构造器隐式注入不再适用，显式标注生产构造器。
    @org.springframework.beans.factory.annotation.Autowired
    public RemoteTargetWriteGate(StorageNodeRepository nodes,StorageAdapterRegistry adapters,
            @Value("${cms.schedule.remote-write-per-node:1}") int perIdentityLimit) {
        this(nodes,adapters,perIdentityLimit,Clock.systemUTC());
    }

    RemoteTargetWriteGate(StorageNodeRepository nodes,StorageAdapterRegistry adapters,
            int perIdentityLimit,Clock clock) {
        if(perIdentityLimit<1)throw new IllegalArgumentException("远程目标写入并发额度必须不小于 1");
        this.nodes=nodes;
        this.adapters=adapters;
        this.perIdentityLimit=perIdentityLimit;
        this.clock=clock;
    }

    @Override public boolean supports(String resource) {
        if(resource==null||!resource.startsWith("storage-write:"))return false;
        var id=parse(resource.substring("storage-write:".length()));
        // 本地/零拷贝目标不做节点级串行：键在但不受限，让队列空位自行约束并发。
        return id!=null&&nodes.findById(id).filter(this::requiresRemoteQuota).isPresent();
    }

    /** 锁外归并（含数据库与注册表查询）：把节点键绑定到稳定身份键；解析失败回退按节点计量。 */
    @Override public String normalize(String resource) {
        var resolved=rawResolved.computeIfAbsent(resource,this::resolveKey);
        if(resolved.stale(adapters)) {
            // 插件重载换代（FIX-01 复核二轮）：旧解析绑定的适配器实例已不代表
            // 当前冷却／额度语义，重新解析并替换凭据；身份键本身不变。
            resolved=resolveKey(resource);
            rawResolved.put(resource,resolved);
        }
        effectiveKeys.put(resolved.key,resolved);
        return resolved.key;
    }

    private Resolved resolveKey(String resource) {
        var id=parse(resource.substring("storage-write:".length()));
        if(id==null)return new Resolved(resource,null,null,null,null);
        var node=nodes.findById(id).orElse(null);
        if(node==null)return new Resolved(resource,null,null,null,null);
        var providerType=node.getProviderType();
        if(!requiresRemoteQuota(node))
            return new Resolved(resource,null,null,providerType,null);
        try {
            var adapter=adapters.getAdapter(providerType);
            var identity=adapter.writeQuotaIdentity(node);
            return new Resolved(identity!=null&&!identity.isBlank()
                    ?"storage-write:identity:"+identity
                    :"storage-write:node:"+id,adapter,node,providerType,adapters.providerToken(providerType));
        } catch(RuntimeException unavailable) {
            // 适配器未安装／不可用：保持既有按节点串行，不因解析失败拒之门外；
            // 记录换代令牌，插件补装后凭比对重解析恢复共享身份。
            return new Resolved("storage-write:node:"+id,null,node,providerType,adapters.providerToken(providerType));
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

    /** 冷却唤醒登记（FIX-01 复核二轮）：调度器注入重扫描入口与定时器。 */
    @Override public void attachWake(Runnable recheck,WakeTimer timer) {
        this.recheck=recheck;
        this.timer=timer;
    }

    private void scheduleWake(String key,Instant blockedUntil) {
        var wakes=timer;
        var re=recheck;
        if(wakes==null||re==null||blockedUntil==null)return;
        // FIX-01 复核三轮（Codex 实测边界）：过去时刻同样排一次唤醒（Math.max(1,…) 落到立即重扫），
        // 未来时刻照旧按到期点定时。
        if(wakeScheduled.add(key))
            wakes.schedule(()->{wakeScheduled.remove(key);re.run();},
                    Math.max(1,Duration.between(clock.instant(),blockedUntil).toMillis()));
    }

    @Override public synchronized boolean acquire(String key) {
        var resolved=effectiveKeys.get(key);
        // 未知键（未经过锁外归并的防御路径）不受限直行；本地键在 supports 阶段已被过滤。
        if(resolved==null)return true;
        // 账号限频冷却中：件留队列等待，不失败、不占线程；按冷却解除时刻安排自行唤醒。
        // FIX-01 复核六轮组1：同一次准入内，writeAdmissible 返回 false 后若冷却恰好到期，
        // 紧接的 writeBlockedUntil 会返回 null（如 115 AccountRequests.coolingUntil）。
        // 此时复查 writeAdmissible：若已放行则直接落入同账号并发额度核对并开工；若仍不可准入
        // 且再次查询仍无解除时刻才视作不会自行解除的阻塞（不排定时），若恰好进入新一轮冷却则排唤醒。
        if(resolved.adapter!=null&&!resolved.adapter.writeAdmissible(resolved.node)) {
            var blockedUntil=resolved.adapter.writeBlockedUntil(resolved.node);
            if(blockedUntil!=null) {
                scheduleWake(key,blockedUntil);
                return false;
            }
            if(!resolved.adapter.writeAdmissible(resolved.node)) {
                var recheckedUntil=resolved.adapter.writeBlockedUntil(resolved.node);
                if(recheckedUntil!=null) scheduleWake(key,recheckedUntil);
                return false;
            }
        }
        // 跨重启持久化冷却：进程重启后内存中的账号冷却已清空，仍从数据库读取该账号尚未到期的恢复时点，
        // 仅暂停受影响账号的远端写入并排定时唤醒，其他账号与本地任务照常执行。
        var persisted=persistedCooldowns;
        if(persisted!=null) {
            Instant persistedUntil=persisted.persistedBlockedUntil(accountScopeOf(key),clock.instant());
            if(persistedUntil!=null&&clock.instant().isBefore(persistedUntil)) {
                scheduleWake(key,persistedUntil);
                return false;
            }
        }
        int current=held.getOrDefault(key,0);
        if(current>=perIdentityLimit)return false;
        held.put(key,current+1);
        return true;
    }

    private static String accountScopeOf(String key) {
        if(key==null)return null;
        if(key.startsWith("storage-write:identity:"))return key.substring("storage-write:identity:".length());
        if(key.startsWith("storage-write:node:"))return "node:"+key.substring("storage-write:node:".length());
        return key;
    }

    @Override public synchronized void release(String key) { held.merge(key,-1,Integer::sum); }

    private static UUID parse(String value) {
        try { return UUID.fromString(value); }
        catch(RuntimeException ignored) { return null; }
    }

    /** 锁外解析凭据：归并身份键＋计量所用适配器与节点＋插件换代令牌。 */
    private record Resolved(String key,StorageAdapter adapter,StorageConnection node,
            String providerType,Object providerToken) {
        /** 插件重载探针：换代令牌与当前注册表快照不一致即视为凭据过期。 */
        boolean stale(StorageAdapterRegistry adapters) {
            return providerType!=null
                    &&!Objects.equals(providerToken,adapters.providerToken(providerType));
        }
    }
}
