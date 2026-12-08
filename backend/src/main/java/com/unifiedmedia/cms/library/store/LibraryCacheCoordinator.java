package com.unifiedmedia.cms.library.store;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.StampedLock;

/**
 * 缓存淘汰与读回填的单 JVM 协调器（返工 S1 补：淘汰/回填并发 fail-closed）。
 *
 * <p>审查反例（浏览器用例 rl-library-scrape-simulated 第 83 行）：淘汰在事务内立即删除缓存文件，
 * 而一个在淘汰前就进入的详情请求（先做全部收藏文件的存在性/hash 核验，耗时较长）可能在删除之后
 * 才走到“正式位置兜底 + 无条件回填”，把刚淘汰的缓存复活，使淘汰后的首次读被误标成 CACHE。
 *
 * <p>协调手段：
 * <ul>
 *   <li>每库一个淘汰世代（epoch），读者在请求入口快照世代，回填前在共享锁内复核世代，
 *       世代已前进则丢弃回填——陈旧读者不能复活已淘汰缓存；</li>
 *   <li>淘汰在排他写锁内执行删除并推进世代，读侧临界区持共享锁，
 *       淘汰不会删到正在读取的文件，读侧也不会观察到删除中途状态。</li>
 * </ul>
 * 首包 A 为单 JVM 部署，世代保存在内存即可；进程重启无在途淘汰，归零语义安全。
 * 正式位置的权威写入（syncManifest/storeCover）不是读回填，不经过本协调器。
 */
@Slf4j
@Component
public class LibraryCacheCoordinator {

    private final StampedLock lock = new StampedLock();
    private final Map<UUID, Long> evictionEpochs = new ConcurrentHashMap<>();

    /**
     * 淘汰写锁持有期间发起的读取拿到的票根：{@link #backfill} 永不匹配，回填必须失效。
     * 批次真正解锁后才发起的读取才拿到真实世代、具备新一轮回填资格。
     */
    private static final long MID_EVICTION_READ_TICKET = Long.MIN_VALUE;

    /**
     * 请求入口快照当前淘汰世代；回填时据此判断自己是否已是陈旧读者。
     *
     * <p>复核 P2 收口二：释放写锁前的逐库世代推进对无锁读取是可见的——「A 已推进、B 尚未推进
     * 且批次仍持锁」时发起的 A 库读取会拿到新世代，解锁后其回填被误放行，把刚删的副本写回。
     * 写锁持有期间发起的读取一律发不可回填票根：批次中的读取仍可回读正式资料，但其回填失效。
     * 不把这里改成等待解锁后再取新世代——那会把批次开始前已在途的读取误判成新请求；
     * 在途读取仍按其入口世代判陈旧（世代推进后自然失效），各库世代隔离不变。
     *
     * <p>复核 P2 收口三：「判定写锁未持有」与「读取世代」两步之间仍能插入整次回收——读者看到
     * 无写锁后停拍、回收完整执行（删除＋推进＋解锁）、读者恢复后拿到新世代，回填复活刚删副本。
     * 世代读取与写锁判定必须一次完成：单次乐观读，取值后验证，期间发生过任何写锁获取（含已
     * 完成的短暂获取）即验证失败——直接放弃本次回填资格，不等待写锁释放后重取新世代；
     * 写锁持有时乐观票根为 0、验证必失败，收口二的票根语义不变。
     */
    public long snapshot(UUID libraryId) {
        long stamp = lock.tryOptimisticRead();
        long epoch = evictionEpochs.getOrDefault(libraryId, 0L);
        if (!lock.validate(stamp)) return MID_EVICTION_READ_TICKET;
        return epoch;
    }

    /** 进入读临界区（isCached/read/backfill 整体），与淘汰互斥。 */
    public long enterRead() {
        return lock.readLock();
    }

    public void exitRead(long stamp) {
        lock.unlockRead(stamp);
    }

    /** 在排他临界区内执行整库缓存删除，完成后推进世代，使所有在途陈旧读者的回填失效。 */
    public void runEviction(UUID libraryId, Runnable evictionWork) {
        long stamp = lock.writeLock();
        try {
            evictionWork.run();
        } finally {
            try {
                advanceAffectedEpoch(libraryId);
            } finally {
                lock.unlockWrite(stamp);
            }
        }
    }

    /**
     * 淘汰收尾时为单个受影响库推进世代。只允许在持有排他写锁的收尾路径调用
     * （{@link #runEviction}／{@link #runBatchEviction} 释放写锁前，含异常退出路径）；
     * 不得在批次删除循环中按组调用——批次中途推进会把刚删副本放行给中途读者。
     */
    public void advanceAffectedEpoch(UUID libraryId) {
        evictionEpochs.merge(libraryId, 1L, Long::sum);
    }

    /**
     * 批量淘汰入口（复核 P2）：整批候选的删除与结算必须在单次排他临界区内完成，
     * 期间不得逐组调用 {@link #runEviction}——{@link StampedLock} 不可重入，会自锁死；
     * 逐组加锁还会在两组之间空出窗口，让读者按新世代把刚删的第一组从正式位置回填，
     * 结算已按删除口径扣减，结果少报占用、磁盘实际仍超限。
     *
     * <p>工作执行完后、释放写锁前，为 {@code affectedLibraries} 中标记的每个受影响库推进世代：
     * 批次期间进入的读请求仍可回读正式资料，但其按旧世代快照发起的回填被丢弃；
     * 清理完成后新发起的读取拿到新世代，回填照常。{@code affectedLibraries} 由工作自行填充，
     * 未受影响的库世代不动。
     *
     * <p>复核 P2 收口：世代推进放在 finally 里、且仍在释放写锁之前——工作在部分删除后抛错退出时
     * （工作已约定在首个有副作用的删除前登记受影响库），同样必须先使这些库的旧读请求回填失效，
     * 已删副本不能被中途复活；原始异常照常向上传递，由调用方保留原因并如实结算。
     * 世代只在整批结束（而非每组删除后）推进：批次中途进入的读者拿到的仍是旧世代快照，
     * 整批完成才是新回填资格的边界，不会因某库世代提前推进而放行中途读者复活刚删的副本。
     */
    public void runBatchEviction(Set<UUID> affectedLibraries, Runnable evictionWork) {
        long stamp = lock.writeLock();
        try {
            evictionWork.run();
        } finally {
            try {
                for (UUID libraryId : affectedLibraries) {
                    advanceAffectedEpoch(libraryId);
                }
            } finally {
                lock.unlockWrite(stamp);
            }
        }
    }

    /**
     * 条件回填：仅当读者快照世代等于当前世代时写入缓存；
     * 期间发生过淘汰则丢弃回填，避免陈旧读者复活已淘汰缓存。失败不影响正式位置回读结论。
     */
    public void backfill(LocalMetadataCache cache, UUID libraryId, long readerEpoch,
                         String relativePath, byte[] bytes) {
        long stamp = lock.readLock();
        try {
            long current = evictionEpochs.getOrDefault(libraryId, 0L);
            if (current != readerEpoch) {
                log.info("[LibraryCache] 淘汰世代已前进，丢弃陈旧读者回填: library={}, readerEpoch={}, currentEpoch={}, rel={}",
                        libraryId, readerEpoch, current, relativePath);
                return;
            }
            cache.put(relativePath, bytes);
        } finally {
            lock.unlockRead(stamp);
        }
    }
}
