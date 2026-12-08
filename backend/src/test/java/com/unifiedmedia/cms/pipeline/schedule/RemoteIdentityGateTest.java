package com.unifiedmedia.cms.pipeline.schedule;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * FIX-01 三段反例锁定（纯单测，不起 Spring）：写入／读取闸门经适配器锁外归并
 * 到稳定资源身份——同 115 账号两节点共用同一份额度（修前按节点键各占一份、
 * 双倍占写入线程为红）；账号冷却中留队列不失败；适配器不可用回退按节点；
 * 本地来源/目标不受限；调度器零厂商认知（身份键对它不透明）。
 */
class RemoteIdentityGateTest {

    private static StorageNode node(String providerType,String accountId) {
        var node=mock(StorageNode.class);
        when(node.getId()).thenReturn(UUID.randomUUID());
        when(node.getProviderType()).thenReturn(providerType);
        when(node.getConfig()).thenReturn(accountId==null?Map.of():Map.of("accountId",accountId));
        return node;
    }

    private static StorageNodeRepository repository(StorageNode... nodes) {
        var repository=mock(StorageNodeRepository.class);
        for(var n:nodes)when(repository.findById(n.getId())).thenReturn(Optional.of(n));
        return repository;
    }

    private static StorageAdapterRegistry registry(StorageNode node,StorageAdapter adapter) {
        var registry=mock(StorageAdapterRegistry.class);
        when(registry.getAdapter(node.getProviderType())).thenReturn(adapter);
        return registry;
    }

    /** 可控适配器：身份取自节点配置（与真实 115 适配器同语义）、冷却可编程，零网络。 */
    static final class ControlledAdapter implements StorageAdapter {
        volatile boolean admissible=true;
        /** 写入受阻的自行解除时刻（null＝不会自行解除，只按归还触发重扫描）。 */
        volatile Instant blockedUntil=null;
        @Override public String supports(){return "CONTROLLED";}
        @Override public String writeQuotaIdentity(com.unifiedmedia.cms.pipeline.core.StorageConnection n){
            return n.getConfig().get("accountId") instanceof String id&&!id.isBlank()?"CLOUD115:"+id:null;
        }
        @Override public String readQuotaIdentity(com.unifiedmedia.cms.pipeline.core.StorageConnection n){
            return n.getConfig().get("accountId") instanceof String id&&!id.isBlank()?"CLOUD115:"+id:null;
        }
        @Override public boolean writeAdmissible(com.unifiedmedia.cms.pipeline.core.StorageConnection n){return admissible;}
        @Override public java.time.Instant writeBlockedUntil(com.unifiedmedia.cms.pipeline.core.StorageConnection n){return blockedUntil;}
        @Override public com.unifiedmedia.cms.pipeline.core.ListingSample listFiles(
                com.unifiedmedia.cms.pipeline.core.StorageConnection n,String p,long max){
            throw new UnsupportedOperationException("受控适配器不列举");
        }
        @Override public java.nio.file.Path downloadToSandbox(
                com.unifiedmedia.cms.pipeline.core.StorageConnection n,
                com.unifiedmedia.cms.pipeline.core.VfsFile f,String t){
            throw new UnsupportedOperationException("受控适配器不下载");
        }
        @Override public void uploadFromSandbox(
                com.unifiedmedia.cms.pipeline.core.StorageConnection n,
                java.nio.file.Path f,String t){
            throw new UnsupportedOperationException("受控适配器不上传");
        }
    }

    @Test void sameAccountTwoNodesShareOneWriteQuota() {
        // 三段反例：两个 115 节点挂同一账号——归并同键共用 1 份写额度；
        // 修前按节点键各占一份，同账号双倍占写入线程（红）。
        var first=node("CLOUD115","1001");
        var second=node("CLOUD115","1001");
        var adapter=new ControlledAdapter();
        var gate=new RemoteTargetWriteGate(repository(first,second),registry(first,adapter),1);
        var firstKey=gate.normalize("storage-write:"+first.getId());
        var secondKey=gate.normalize("storage-write:"+second.getId());
        assertEquals(firstKey,secondKey,"同账号两节点应归并同一身份键");
        assertTrue(gate.acquire(firstKey));
        assertFalse(gate.acquire(secondKey),"同账号第二件不得双占写额度");
        gate.release(firstKey);
        assertTrue(gate.acquire(secondKey));
    }

    @Test void differentAccountsKeepIndependentWriteQuota() {
        var first=node("CLOUD115","1001");
        var second=node("CLOUD115","2002");
        var registry=mock(StorageAdapterRegistry.class);
        when(registry.getAdapter("CLOUD115")).thenReturn(new ControlledAdapter());
        var gate=new RemoteTargetWriteGate(repository(first,second),registry,1);
        assertTrue(gate.acquire(gate.normalize("storage-write:"+first.getId())));
        assertTrue(gate.acquire(gate.normalize("storage-write:"+second.getId())),
                "不同账号各自持有写额度，不受彼此挤占");
    }

    @Test void coolingAccountKeepsNewWritesQueuedNotFailed() {
        // 三段反例：账号限频冷却中——新写入件留队列等待（不失败、不占线程），
        // 冷却解除后照常准入。
        var only=node("CLOUD115","1001");
        var adapter=new ControlledAdapter();
        var gate=new RemoteTargetWriteGate(repository(only),registry(only,adapter),1);
        var key=gate.normalize("storage-write:"+only.getId());
        adapter.admissible=false;
        assertFalse(gate.acquire(key),"冷却中不得开工");
        assertEquals(key,gate.normalize("storage-write:"+only.getId()),"冷却不改变身份键");
        adapter.admissible=true;
        assertTrue(gate.acquire(key));
    }

    @Test void missingAdapterFallsBackToPerNodeQuota() {
        var only=node("MYSTERY",null);
        var registry=mock(StorageAdapterRegistry.class);
        when(registry.getAdapter("MYSTERY")).thenThrow(new UnsupportedOperationException("存储提供方未安装或不可用"));
        var gate=new RemoteTargetWriteGate(repository(only),registry,1);
        var key=gate.normalize("storage-write:"+only.getId());
        assertEquals("storage-write:node:"+only.getId(),key,"适配器不可用回退按节点计量");
        assertTrue(gate.acquire(key));
        assertFalse(gate.acquire(key));
    }

    @Test void localTargetsAreNotGated() {
        var local=node("LOCAL",null);
        var gate=new RemoteTargetWriteGate(repository(local),mock(StorageAdapterRegistry.class),1);
        assertFalse(gate.supports("storage-write:"+local.getId()));
    }

    @Test void sameAccountReadsSerializeWhileOtherSourcesProceed() {
        // 读侧对照反例：同账号两来源节点共用 1 份读取额度——受阻的账号下载
        // 把同账号后续读取留在队列；其他账号／本地读取不受限。
        var first=node("CLOUD115","1001");
        var second=node("CLOUD115","1001");
        var other=node("CLOUD115","3003");
        var registry=mock(StorageAdapterRegistry.class);
        when(registry.getAdapter("CLOUD115")).thenReturn(new ControlledAdapter());
        var gate=new SourceReadGate(repository(first,second,other),registry,1);
        var firstKey=gate.normalize("storage-read:"+first.getId());
        var secondKey=gate.normalize("storage-read:"+second.getId());
        var otherKey=gate.normalize("storage-read:"+other.getId());
        assertEquals(firstKey,secondKey);
        assertTrue(gate.acquire(firstKey));
        assertFalse(gate.acquire(secondKey),"同账号第二件读取留队列，不占读取线程");
        assertTrue(gate.acquire(otherKey),"其他账号读取照常推进");
        gate.release(firstKey);
        assertTrue(gate.acquire(secondKey));
    }

    @Test void localSourcesAreNotReadGated() {
        var local=node("LOCAL",null);
        var gate=new SourceReadGate(repository(local),mock(StorageAdapterRegistry.class),1);
        assertFalse(gate.supports("storage-read:"+local.getId()));
    }

    /** 受控时钟：冷却解除时刻可精确推进，唤醒延迟断言确定性。 */
    private static final class MutableClock extends Clock {
        private volatile Instant now;
        MutableClock(Instant start){this.now=start;}
        void advance(Duration duration){now=now.plus(duration);}
        @Override public Instant instant(){return now;}
        @Override public ZoneOffset getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(java.time.ZoneId zone){return this;}
    }

    /** 捕获式唤醒定时器：不真等时间，手动执行捕获的唤醒任务。 */
    private static final class CapturedTimer implements ResourceGate.WakeTimer {
        final List<Runnable> tasks=new ArrayList<>();
        final List<Long> delays=new ArrayList<>();
        @Override public void schedule(Runnable recheck,long delayMillis){
            tasks.add(recheck);delays.add(delayMillis);
        }
    }

    @Test void cooldownEndSchedulesWakeAndRecheckReAdmitsWrite() {
        // FIX-01 复核二轮反例：账号限频冷却中的写入件被拒绝准入后，闸门必须按
        // 冷却解除时刻安排一次重扫描——冷却结束、无新提交、无他人归还时，
        // 原写入也应自行开工（修前 acquire 只返回 false 不安排唤醒，永挂队列为红）。
        var clock=new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        var only=node("CLOUD115","1001");
        var adapter=new ControlledAdapter();
        adapter.admissible=false;
        adapter.blockedUntil=Instant.parse("2026-01-01T00:00:30Z");
        var gate=new RemoteTargetWriteGate(repository(only),registry(only,adapter),1,clock);
        var rechecks=new java.util.concurrent.atomic.AtomicInteger();
        var timer=new CapturedTimer();
        gate.attachWake(rechecks::incrementAndGet,timer);
        var key=gate.normalize("storage-write:"+only.getId());
        assertFalse(gate.acquire(key),"冷却中拒绝准入");
        assertEquals(1,timer.tasks.size(),"冷却受阻须安排一次唤醒");
        assertEquals(Duration.ofSeconds(30).toMillis(),timer.delays.get(0).longValue(),
                "唤醒延迟＝冷却解除时刻－当前时刻");
        // 同键冷却期内再次受阻：同一份待触发唤醒不得重复安排。
        assertFalse(gate.acquire(key));
        assertEquals(1,timer.tasks.size(),"同一键冷却期内不得重复定时");
        // 冷却解除（时钟推进＋适配器状态翻转）：执行唤醒任务，闸门登记的
        // 重扫描入口被调用，随后准入即恢复。
        clock.advance(Duration.ofSeconds(30));
        adapter.admissible=true;
        timer.tasks.get(0).run();
        assertEquals(1,rechecks.get(),"唤醒须触发闸门登记的重扫描入口");
        assertTrue(gate.acquire(key),"冷却解除后照常准入");
        // 已解除受阻的键不再挂定时；后续新受阻重新安排。
        gate.release(key);
        var afterTimer=new CapturedTimer();
        gate.attachWake(rechecks::incrementAndGet,afterTimer);
        adapter.admissible=true;
        adapter.blockedUntil=null;
        assertTrue(gate.acquire(key));
        assertTrue(afterTimer.tasks.isEmpty(),"不受阻的准入不得安排定时唤醒");
    }

    @Test void nonSelfClearingBlockNeverSchedulesWake() {
        // 受阻条件不会自行解除（如纯额度占用）：归还即触发重扫描，无需定时——
        // 防止无期限的空转重扫描。
        var clock=new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        var only=node("CLOUD115","1001");
        var adapter=new ControlledAdapter();
        adapter.admissible=false;
        adapter.blockedUntil=null; // writeAdmissible=false 但无自行解除时刻
        var gate=new RemoteTargetWriteGate(repository(only),registry(only,adapter),1,clock);
        var timer=new CapturedTimer();
        gate.attachWake(()->{},timer);
        var key=gate.normalize("storage-write:"+only.getId());
        assertFalse(gate.acquire(key));
        assertTrue(timer.tasks.isEmpty(),"不会自行解除的受阻不得安排定时唤醒");
    }

    @Test void cooldownExpiringBetweenAdmissibleAndDeadlineChecksStillSchedulesImmediateWake() {
        // FIX-01 复核三轮反例（Codex 实测边界）：冷却恰好在「准入读 writeAdmissible」
        // 与「排唤醒读 writeBlockedUntil」两次调用之间结束时——writeAdmissible 读到
        // 冷却中的 false、writeBlockedUntil 已读到过去时刻——修前把过去时刻当作
        // 「无需定时」直接返回：件被拒且无唤醒，只能等无关提交才开工（红）。
        // 修后：过去时刻同样排一次立即重扫（自愈一个读序边界），重扫时冷却已解除
        // 即照常准入；限额与其他账号行为不受影响。
        var clock=new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        var only=node("CLOUD115","1001");
        var adapter=new ControlledAdapter();
        // 读序边界夹具：writeAdmissible 读到「冷却中」，writeBlockedUntil 读到的
        // 已是过期后的过去时刻（两次调用之间到期）。
        adapter.admissible=false;
        adapter.blockedUntil=Instant.parse("2025-12-31T23:59:59Z");
        var gate=new RemoteTargetWriteGate(repository(only),registry(only,adapter),1,clock);
        var rechecks=new java.util.concurrent.atomic.AtomicInteger();
        var timer=new CapturedTimer();
        gate.attachWake(rechecks::incrementAndGet,timer);
        var key=gate.normalize("storage-write:"+only.getId());
        assertFalse(gate.acquire(key),"读序边界处仍如实拒绝本次准入");
        assertEquals(1,timer.tasks.size(),"冷却已过期但仍受阻须安排立即重扫（修前无任务即红）");
        assertEquals(1L,timer.delays.get(0).longValue(),"过期边界排立即重扫（不等待无关提交）");
        // 冷却此刻已真实解除（夹具翻转）：执行唤醒任务即恢复准入——
        // 无新提交、无他人归还也能自行推进。
        adapter.admissible=true;
        timer.tasks.get(0).run();
        assertEquals(1,rechecks.get(),"立即重扫须触发闸门登记的重扫描入口");
        assertTrue(gate.acquire(key),"冷却解除后照常准入");
    }

    @Test void pluginReloadResolvesFreshAdapterCooldownState() {
        // FIX-01 复核二轮反例：插件重载换代后，新请求不得继续沿用旧适配器实例
        // 的冷却状态——解析凭据须按换代令牌重解析（修前缓存绑定旧实例，
        // 换代后新实例已可写入仍被旧冷却挡在队外为红）。
        var only=node("CLOUD115","1001");
        var adapterV1=new ControlledAdapter();
        adapterV1.admissible=false; // 旧实例持续冷却
        var registry=mock(StorageAdapterRegistry.class);
        when(registry.getAdapter("CLOUD115")).thenReturn(adapterV1);
        var tokenV1=new Object();var tokenV2=new Object();
        when(registry.providerToken("CLOUD115")).thenReturn(tokenV1);
        var gate=new RemoteTargetWriteGate(repository(only),registry,1);
        var key=gate.normalize("storage-write:"+only.getId());
        assertFalse(gate.acquire(key),"旧适配器冷却中拒绝准入");
        // 插件重载：换代令牌更换，新适配器实例冷却状态从头开始。
        var adapterV2=new ControlledAdapter();adapterV2.admissible=true;
        when(registry.providerToken("CLOUD115")).thenReturn(tokenV2);
        when(registry.getAdapter("CLOUD115")).thenReturn(adapterV2);
        assertEquals(key,gate.normalize("storage-write:"+only.getId()),"换代不改变归并身份键");
        assertTrue(gate.acquire(key),"换代后须按新适配器实例的冷却状态判断准入");
        // 再换代回冷却中的实例：同样即时生效。
        when(registry.providerToken("CLOUD115")).thenReturn(tokenV1);
        when(registry.getAdapter("CLOUD115")).thenReturn(adapterV1);
        gate.normalize("storage-write:"+only.getId());
        assertFalse(gate.acquire(key));
    }
}
