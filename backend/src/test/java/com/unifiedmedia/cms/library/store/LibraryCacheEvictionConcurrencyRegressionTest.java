package com.unifiedmedia.cms.library.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 返工 S1 补（淘汰/回填并发）：浏览器用例 rl-library-scrape-simulated 第 83 行反例。
 *
 * <p>详情接口在回读清单前要先对组内全部收藏文件做存在性/hash 核验；一个在淘汰前就进入的
 * 详情请求，可能在 {@code evictCache} 删除缓存文件之后才走到清单回读分支，并按旧实现的无条件
 * {@code cache.put} 把缓存复活，使淘汰后的首个读被误标成“缓存回读”。
 *
 * <p>本类用真实本地 IO 确定性复现该交错（不依赖线程时序巧合），并固定
 * {@link LibraryCacheCoordinator} 的契约：世代门控丢弃陈旧回填、新世代回填正常、
 * 淘汰与读临界区互斥、世代按库独立。复核 P2 补充整批契约：{@code runBatchEviction}
 * 让整批删除与结算同处一个排他临界区，批次期间进入的读者等整批结束后才回读，
 * 其旧世代回填被丢弃——逐组加锁会在两组之间空出窗口，读者按新世代复活刚删的副本。
 */
class LibraryCacheEvictionConcurrencyRegressionTest {

    @TempDir
    Path temp;

    private LocalMetadataCache newCache() {
        return new LocalMetadataCache(temp.resolve("cache"));
    }

    @Test
    void staleReaderBackfillAfterEvictionMustNotResurrectCache() {
        LibraryCacheCoordinator coordinator = new LibraryCacheCoordinator();
        LocalMetadataCache cache = newCache();
        UUID libraryId = UUID.randomUUID();
        String rel = "work-key/group-key/manifest.json";
        byte[] formalBytes = "正式位置清单字节".getBytes(StandardCharsets.UTF_8);

        // 读者在请求入口拿到世代快照（随后是耗时的收藏文件 hash 核验）。
        long readerEpoch = coordinator.snapshot(libraryId);
        cache.put(rel, formalBytes);
        assertThat(cache.isCached(rel)).isTrue();

        // 淘汰事务：排他临界区内删除并推进世代。
        coordinator.runEviction(libraryId, () -> assertThat(cache.evict(rel)).isTrue());
        assertThat(cache.isCached(rel)).isFalse();

        // 陈旧读者此刻才走到“正式位置兜底 + 回填”：世代已前进，回填必须被丢弃。
        coordinator.backfill(cache, libraryId, readerEpoch, rel, formalBytes);
        assertThat(cache.isCached(rel))
                .as("淘汰后陈旧读者的回填必须被拒绝，缓存文件不得复活")
                .isFalse();
    }

    @Test
    void freshReaderAfterEvictionRebuildsCacheAndNextReadHitsCache() {
        LibraryCacheCoordinator coordinator = new LibraryCacheCoordinator();
        LocalMetadataCache cache = newCache();
        UUID libraryId = UUID.randomUUID();
        String rel = "work-key/group-key/manifest.json";
        byte[] formalBytes = "正式位置清单字节".getBytes(StandardCharsets.UTF_8);
        cache.put(rel, formalBytes);

        coordinator.runEviction(libraryId, () -> cache.evict(rel));

        // 淘汰后的新读者：快照到新世代，正式位置回读并允许回填，结论如实标注 FORMAL。
        long freshEpoch = coordinator.snapshot(libraryId);
        long stamp = coordinator.enterRead();
        try {
            assertThat(cache.isCached(rel)).isFalse();
            coordinator.backfill(cache, libraryId, freshEpoch, rel, formalBytes);
        } finally {
            coordinator.exitRead(stamp);
        }
        assertThat(cache.isCached(rel)).isTrue();
        // 再下一次读命中缓存。
        assertThat(cache.read(rel)).containsExactly(formalBytes);
    }

    @Test
    void evictionEpochIsScopedPerLibrary() {
        LibraryCacheCoordinator coordinator = new LibraryCacheCoordinator();
        LocalMetadataCache cacheA = new LocalMetadataCache(temp.resolve("cache-a"));
        LocalMetadataCache cacheB = new LocalMetadataCache(temp.resolve("cache-b"));
        UUID libA = UUID.randomUUID();
        UUID libB = UUID.randomUUID();
        byte[] bytes = "x".getBytes(StandardCharsets.UTF_8);

        long epochB = coordinator.snapshot(libB);
        coordinator.runEviction(libA, () -> cacheA.evict("a.json"));
        // 库 A 的淘汰不推进库 B 的世代：库 B 的在途读者回填仍然有效。
        coordinator.backfill(cacheB, libB, epochB, "b.json", bytes);
        assertThat(cacheB.isCached("b.json")).isTrue();
        // 库 A 自己的陈旧快照则被拒。
        long staleEpochA = coordinator.snapshot(libA) - 1;
        coordinator.backfill(cacheA, libA, staleEpochA, "a.json", bytes);
        assertThat(cacheA.isCached("a.json")).isFalse();
    }

    @Test
    void evictionWaitsForInFlightReaderAndRejectsItsStaleBackfill() throws Exception {
        LibraryCacheCoordinator coordinator = new LibraryCacheCoordinator();
        LocalMetadataCache cache = newCache();
        UUID libraryId = UUID.randomUUID();
        String rel = "work-key/group-key/manifest.json";
        byte[] formalBytes = "正式位置清单字节".getBytes(StandardCharsets.UTF_8);
        cache.put(rel, formalBytes);

        long readerEpoch = coordinator.snapshot(libraryId);
        CountDownLatch readerInside = new CountDownLatch(1);
        CountDownLatch releaseReader = new CountDownLatch(1);
        CountDownLatch evictionFinished = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        // 读者先进入读临界区（模拟耗时候验期间持锁）。
        Thread reader = new Thread(() -> {
            long stamp = coordinator.enterRead();
            try {
                readerInside.countDown();
                assertThat(releaseReader.await(5, TimeUnit.SECONDS)).isTrue();
                // 淘汰在读者释放后才完成；此时世代已前进，陈旧回填被丢弃。
                coordinator.backfill(cache, libraryId, readerEpoch, rel, formalBytes);
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                coordinator.exitRead(stamp);
            }
        });
        reader.start();
        assertThat(readerInside.await(5, TimeUnit.SECONDS)).isTrue();

        Thread evictor = new Thread(() -> {
            try {
                coordinator.runEviction(libraryId, () -> cache.evict(rel));
                evictionFinished.countDown();
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        evictor.start();
        // 读临界区未释放时，淘汰必须等待，不能删到正在读取的文件。
        assertThat(evictionFinished.await(200, TimeUnit.MILLISECONDS)).isFalse();
        assertThat(cache.isCached(rel)).isTrue();

        releaseReader.countDown();
        reader.join(5000);
        evictor.join(5000);
        assertThat(evictionFinished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(failure.get()).isNull();
        assertThat(cache.isCached(rel))
                .as("与淘汰并发的陈旧读者不得复活已淘汰缓存")
                .isFalse();
    }

    @Test
    void batchEvictionBumpsEachAffectedLibraryOnceAndDropsMidBatchStaleBackfill() {
        LibraryCacheCoordinator coordinator = new LibraryCacheCoordinator();
        LocalMetadataCache cacheA = new LocalMetadataCache(temp.resolve("batch-a"));
        LocalMetadataCache cacheB = new LocalMetadataCache(temp.resolve("batch-b"));
        UUID libA = UUID.randomUUID(), libB = UUID.randomUUID();
        String relA = "work-a/group-a/manifest.json", relB = "work-b/group-b/manifest.json";
        byte[] bytesA = "库A清单".getBytes(StandardCharsets.UTF_8);
        byte[] bytesB = "库B清单".getBytes(StandardCharsets.UTF_8);
        cacheA.put(relA, bytesA);
        cacheB.put(relB, bytesB);

        // 批次开始前已在途的读者（旧世代快照）。
        long staleA = coordinator.snapshot(libA);
        long staleB = coordinator.snapshot(libB);

        Set<UUID> affected = new HashSet<>();
        coordinator.runBatchEviction(affected, () -> {
            assertThat(cacheA.evict(relA)).isTrue();
            assertThat(cacheB.evict(relB)).isTrue();
            affected.add(libA);
            affected.add(libB);
        });

        // 每个受影响库世代恰好前进 1；世代在批次结束（锁释放前）才推进。
        assertThat(coordinator.snapshot(libA)).isEqualTo(staleA + 1);
        assertThat(coordinator.snapshot(libB)).isEqualTo(staleB + 1);
        assertThat(affected).containsExactlyInAnyOrder(libA, libB);

        // 批次期间进入的读请求：正式资料可回读，但旧世代回填必须被丢弃。
        coordinator.backfill(cacheA, libA, staleA, relA, bytesA);
        coordinator.backfill(cacheB, libB, staleB, relB, bytesB);
        assertThat(cacheA.isCached(relA)).as("批次期间旧世代读者的回填不得复活库A副本").isFalse();
        assertThat(cacheB.isCached(relB)).as("批次期间旧世代读者的回填不得复活库B副本").isFalse();

        // 清理完成后新发起的读取：新世代回填正常，下一次读命中缓存。
        long freshA = coordinator.snapshot(libA);
        coordinator.backfill(cacheA, libA, freshA, relA, bytesA);
        assertThat(cacheA.isCached(relA)).isTrue();
        assertThat(cacheA.read(relA)).containsExactly(bytesA);
    }

    @Test
    void readerEnteringMidBatchWaitsUntilWholeBatchSettles() throws Exception {
        LibraryCacheCoordinator coordinator = new LibraryCacheCoordinator();
        LocalMetadataCache cacheA = new LocalMetadataCache(temp.resolve("mid-a"));
        LocalMetadataCache cacheB = new LocalMetadataCache(temp.resolve("mid-b"));
        UUID libA = UUID.randomUUID(), libB = UUID.randomUUID();
        String relA = "work-a/group-a/manifest.json", relB = "work-b/group-b/manifest.json";
        cacheA.put(relA, "a".getBytes(StandardCharsets.UTF_8));
        cacheB.put(relB, "b".getBytes(StandardCharsets.UTF_8));

        // 复核 P2 反例形态：批次中途（第一组已删、第二组未删）读者试图进入读临界区。
        // 逐组加锁的旧实现此刻锁是空的、读者可以进并按新世代回填第一组；
        // 批次入口必须让整批同处一个排他临界区，读者只能等批次整体结束。
        CountDownLatch batchInside = new CountDownLatch(1);
        CountDownLatch releaseBatch = new CountDownLatch(1);
        CountDownLatch readerFinished = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Set<UUID> affected = new HashSet<>();

        Thread batch = new Thread(() -> {
            try {
                coordinator.runBatchEviction(affected, () -> {
                    assertThat(cacheA.evict(relA)).isTrue();
                    affected.add(libA);
                    batchInside.countDown();
                    try { assertThat(releaseBatch.await(5, TimeUnit.SECONDS)).isTrue(); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); failure.set(e); }
                    assertThat(cacheB.evict(relB)).isTrue();
                    affected.add(libB);
                });
            } catch (Throwable t) {
                failure.set(t);
            }
        });
        batch.start();
        assertThat(batchInside.await(5, TimeUnit.SECONDS)).isTrue();

        Thread reader = new Thread(() -> {
            long stamp = coordinator.enterRead();
            try {
                // 进入读临界区即证明批次已整体结束：第一组不可能被中途读者复活。
                assertThat(cacheA.isCached(relA)).isFalse();
                assertThat(cacheB.isCached(relB)).isFalse();
            } finally {
                coordinator.exitRead(stamp);
                readerFinished.countDown();
            }
        });
        reader.start();
        // 批次未整体结束时，读者不得进入读临界区（不得看到删到一半的中间状态）。
        assertThat(readerFinished.await(200, TimeUnit.MILLISECONDS))
                .as("批次临界区内读者必须等待整批结算")
                .isFalse();

        releaseBatch.countDown();
        batch.join(5000);
        reader.join(5000);
        assertThat(readerFinished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(failure.get()).isNull();
    }

    @Test
    void batchEvictionFailureStillBumpsAffectedLibrariesAndPreservesOriginalCause() {
        LibraryCacheCoordinator coordinator = new LibraryCacheCoordinator();
        LocalMetadataCache cache = newCache();
        UUID libraryId = UUID.randomUUID();
        String rel = "work-key/group-key/manifest.json";
        byte[] formalBytes = "首份已删、第二份删除失败".getBytes(StandardCharsets.UTF_8);
        cache.put(rel, formalBytes);

        // 部分删除失败反例（复核 P2 收口）：第一份删除成功、第二份删除抛错时，
        // 旧实现把世代推进放在工作正常完成之后——异常路径整批跳过推进，
        // 旧读请求可把已删的第一份从正式位置复活。契约：受影响库在首个有副作用的删除前登记，
        // 异常退出也必须在释放写锁前推进世代，且原始异常不被吞掉或替换。
        long staleEpoch = coordinator.snapshot(libraryId);
        Set<UUID> affected = new HashSet<>();
        RuntimeException originalCause = new IllegalStateException("第二份删除失败");
        RuntimeException[] propagated = new RuntimeException[1];
        try {
            coordinator.runBatchEviction(affected, () -> {
                assertThat(cache.evict(rel)).isTrue();
                affected.add(libraryId);
                throw originalCause;
            });
        } catch (RuntimeException e) {
            propagated[0] = e;
        }
        assertThat(propagated[0]).as("原始失败原因必须原样向上传递").isSameAs(originalCause);
        assertThat(coordinator.snapshot(libraryId))
                .as("部分删除失败也必须推进受影响库世代").isEqualTo(staleEpoch + 1);

        // 异常退出后，按旧世代快照发起的读请求回填必须被丢弃，已删副本不得复活。
        coordinator.backfill(cache, libraryId, staleEpoch, rel, formalBytes);
        assertThat(cache.isCached(rel))
                .as("部分删除失败后陈旧读者的回填必须被拒绝").isFalse();

        // 批次结束后的新读取正常回填。
        long freshEpoch = coordinator.snapshot(libraryId);
        coordinator.backfill(cache, libraryId, freshEpoch, rel, formalBytes);
        assertThat(cache.isCached(rel)).isTrue();
    }

    /**
     * 复核 P2 收口二反例（世代推进窗口）：批次删除完成、释放写锁前逐库推进世代——
     * 「A 已推进、B 尚未推进、写锁仍持有」时发起的 A 库读取，旧实现的无锁 {@code snapshot}
     * 读到已推进的新世代，解锁后回填被放行，把刚删副本写回。契约：写锁持有期间发起的读取
     * 一律拿不可回填票根（负值，永不匹配任何真实世代）；批次真正解锁后才发起的读取
     * 照常拿到真实世代、正常回填。票根不等待解锁——已在途的读取仍按入口世代判陈旧。
     */
    @Test
    void snapshotDuringEpochAdvanceWindowIsTicketedNotResurrectable() throws Exception {
        LibraryCacheCoordinator coordinator = Mockito.spy(new LibraryCacheCoordinator());
        LocalMetadataCache cacheA = new LocalMetadataCache(temp.resolve("tick-a"));
        LocalMetadataCache cacheB = new LocalMetadataCache(temp.resolve("tick-b"));
        UUID libA = UUID.randomUUID(), libB = UUID.randomUUID();
        String relA = "work-a/group-a/manifest.json", relB = "work-b/group-b/manifest.json";
        byte[] bytes = "世代推进窗口票根".getBytes(StandardCharsets.UTF_8);
        cacheA.put(relA, bytes);
        cacheB.put(relB, bytes);

        CountDownLatch advanceParked = new CountDownLatch(1);
        CountDownLatch ticketTaken = new CountDownLatch(1);
        CountDownLatch readerDone = new CountDownLatch(1);
        AtomicReference<UUID> advancedFirst = new AtomicReference<>();
        AtomicReference<Long> midTicket = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        // 同步点卡在首个库世代真实推进后、第二个库尚未推进、写锁仍持有。
        Mockito.doAnswer(invocation -> {
            invocation.callRealMethod();
            if (advancedFirst.compareAndSet(null, invocation.<UUID>getArgument(0))) {
                advanceParked.countDown();
                assertThat(ticketTaken.await(5, TimeUnit.SECONDS))
                        .as("读者应在批次仍持写锁、第二库世代尚未推进时取好票根").isTrue();
            }
            return null;
        }).when(coordinator).advanceAffectedEpoch(Mockito.any());
        Mockito.doAnswer(invocation -> {
            long ticket = (Long) invocation.callRealMethod();
            if (advanceParked.getCount() == 0 && midTicket.compareAndSet(null, ticket)) {
                ticketTaken.countDown();
            }
            return ticket;
        }).when(coordinator).snapshot(Mockito.any());

        Set<UUID> affected = new LinkedHashSet<>(List.of(libA, libB));
        Thread batch = new Thread(() -> {
            try {
                coordinator.runBatchEviction(affected, () -> {
                    assertThat(cacheA.evict(relA)).isTrue();
                    assertThat(cacheB.evict(relB)).isTrue();
                });
            } catch (Throwable t) { failure.set(t); }
        });
        Thread reader = new Thread(() -> {
            try {
                assertThat(advanceParked.await(5, TimeUnit.SECONDS)).isTrue();
                UUID advanced = advancedFirst.get();
                LocalMetadataCache chosen = advanced.equals(libA) ? cacheA : cacheB;
                String rel = advanced.equals(libA) ? relA : relB;
                // 读者在批次持写锁期间发起读取：先取票根（旧实现此刻会读到已推进的新世代），
                // 再走回填——回填阻塞到批次解锁后进行，票根不匹配必须被丢弃。
                long ticket = coordinator.snapshot(advanced);
                coordinator.backfill(chosen, advanced, ticket, rel, bytes);
                assertThat(chosen.isCached(rel))
                        .as("世代推进窗口内发起的读取不得复活刚删副本").isFalse();
                readerDone.countDown();
            } catch (Throwable t) { failure.set(t); }
        });
        batch.start();
        reader.start();
        batch.join(5000);
        reader.join(5000);
        assertThat(failure.get()).as("并发交错不得抛错").isNull();
        assertThat(readerDone.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(midTicket.get())
                .as("写锁持有期间发起的读取应拿到不可回填票根（负值），而非已推进的新世代")
                .isNegative();

        // 批次真正解锁后才发起的新读取：拿到真实世代，回填正常。
        long freshA = coordinator.snapshot(libA);
        coordinator.backfill(cacheA, libA, freshA, relA, bytes);
        assertThat(cacheA.isCached(relA)).as("解锁后的新读取应正常回填缓存").isTrue();
    }

    /**
     * 复核 P2 收口三反例（快照窗口）：{@code snapshot} 先判 {@code isWriteLocked} 再读世代，
     * 两步之间可插入整次回收——读者看到无写锁后停拍，回收完整执行（删除＋推进＋解锁），
     * 读者恢复后拿到新世代、回填复活已删副本。契约：世代读取与写锁判定一次完成（单次乐观读、
     * 取值后验证，验证失败即放弃回填资格），不等待写锁释放后重取新世代。停拍世代映射
     * （首次 {@code getOrDefault} 阻塞到回收放行）对旧实现正好落在两步之间；读者不持锁，
     * 回收照常完成、无死锁。
     */
    @Test
    void snapshotEpochReadWindowCannotStraddleCompletedEviction() throws Exception {
        LibraryCacheCoordinator coordinator = new LibraryCacheCoordinator();
        LocalMetadataCache cache = new LocalMetadataCache(temp.resolve("snap-window"));
        UUID libraryId = UUID.randomUUID();
        String rel = "work-key/group-key/manifest.json";
        byte[] bytes = "收口三快照窗口票根".getBytes(StandardCharsets.UTF_8);
        cache.put(rel, bytes);

        CountDownLatch readerParked = new CountDownLatch(1);
        CountDownLatch releaseReader = new CountDownLatch(1);
        AtomicBoolean parkedOnce = new AtomicBoolean(false);
        AtomicReference<Long> windowTicket = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        java.lang.reflect.Field epochsField =
                LibraryCacheCoordinator.class.getDeclaredField("evictionEpochs");
        epochsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, Long> originalEpochs = (Map<UUID, Long>) epochsField.get(coordinator);
        epochsField.set(coordinator, new ParkingEpochMap(originalEpochs, readerParked, releaseReader, parkedOnce));

        Thread reader = new Thread(() -> {
            try {
                // 读者在生产入口处取世代快照：对旧实现先判定无写锁、再停在世代读取前。
                long ticket = coordinator.snapshot(libraryId);
                windowTicket.set(ticket);
                // 读者此刻才走到回填：回收已完成、世代已推进、锁已释放。
                coordinator.backfill(cache, libraryId, ticket, rel, bytes);
            } catch (Throwable t) { failure.set(t); }
        });
        reader.start();
        assertThat(readerParked.await(5, TimeUnit.SECONDS))
                .as("读者应停在「已判定无写锁、尚未读取世代」的窗口内").isTrue();
        // 停拍窗口内完整执行一次回收：删除＋世代推进＋解锁。
        coordinator.runEviction(libraryId, () -> assertThat(cache.evict(rel)).isTrue());
        releaseReader.countDown();
        reader.join(5000);
        assertThat(failure.get()).as("并发交错不得抛错").isNull();
        assertThat(windowTicket.get())
                .as("窗口内停拍的读取不得按已推进的新世代取得回填资格")
                .isNegative();
        assertThat(cache.isCached(rel))
                .as("快照窗口跨越整次回收的旧请求不得复活刚删副本").isFalse();

        // 回收完成后新发起的读取：拿到真实世代，回填正常。
        long fresh = coordinator.snapshot(libraryId);
        coordinator.backfill(cache, libraryId, fresh, rel, bytes);
        assertThat(cache.isCached(rel)).as("回收后的新读取应正常回填缓存").isTrue();
    }

    /** 世代映射停拍版本：首次 {@code getOrDefault} 阻塞到回收放行，其余行为与原映射一致。 */
    private static final class ParkingEpochMap extends ConcurrentHashMap<UUID, Long> {
        private final CountDownLatch parkedSignal;
        private final CountDownLatch releaseSignal;
        private final AtomicBoolean once;

        ParkingEpochMap(Map<UUID, Long> source, CountDownLatch parkedSignal,
                        CountDownLatch releaseSignal, AtomicBoolean once) {
            super(source);
            this.parkedSignal = parkedSignal;
            this.releaseSignal = releaseSignal;
            this.once = once;
        }

        @Override public Long getOrDefault(Object key, Long defaultValue) {
            if (once.compareAndSet(false, true)) {
                parkedSignal.countDown();
                try {
                    if (!releaseSignal.await(60, TimeUnit.SECONDS)) Thread.currentThread().interrupt();
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            return super.getOrDefault(key, defaultValue);
        }
    }
}
