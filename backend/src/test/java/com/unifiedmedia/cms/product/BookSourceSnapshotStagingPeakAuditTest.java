package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.FileContentCache;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.resources.FilesystemTemporaryFileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongPredicate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * FIX-01 复核四轮 2b＋复核五轮组4：整件下载接口的进程峰值审计（真实临时服务＋
 * 受控 115 式适配器，普通 JUnit 无 Spring）。
 *
 * <p><b>组4验收口径</b>：{@code exclusiveMaxBytes>=0} 的受限整件下载
 * （{@code StorageAdapter.downloadExclusive}）恰一份登记暂存文件直接落盘、
 * 不经文件缓存——已知 60 字节件在 100 字节预算下的实测峰值＝60（非底本＋
 * 借出的 120）；权威大小预检覆盖已知大小／大小未知／扫描值偏小三例同源；
 * 超限零写盘拒绝；部分写入失败即清理；清理未完全成功经欠账上报器交回。
 *
 * <p><b>未通过项的实测记录（保留为证）</b>：默认无界路径
 * （{@code downloadToSandbox}＝未迁移适配器的退化实现，S3／quark 等仍走此路）
 * 远端件经「缓存底本＋每位消费者借出副本」落盘——已知 60 字节件在 100 字节
 * 预算下的实测峰值＝底本 60＋借出 60＝120 字节，超出预算，见下方
 * {@code knownSizeRemotePeakIsBasePlusBorrowedBeyondBudget} 等三例（即组4
 * 的修前反例实测）：
 * <ul>
 *   <li>缺口接口：{@code StorageAdapter.downloadToSandbox} 整件下载——写入
 *       前无法先询后取（未知大小、大小增长件都只能先落盘后核验）。</li>
 *   <li>峰值构成：{@code FileContentCache.acquire} 的缓存底本按文件缓存容量
 *       计量（Kind.CACHE，不入暂存预算）；借出副本按暂存预算计量
 *       （Kind.STAGING）。两份同时实占盘时暂存预算只看到借出副本一份。</li>
 *   <li>缓解已验收：借出副本直接充当固化字节（零第三份写盘）；大小未知／
 *       扫描值偏小的件在落盘后按真实字节核验或拒绝；已知超预算件在下载前
 *       拒绝且零落盘。</li>
 *   <li>遗留缺口（未通过，待适配器迁移受限接口）：已知大小件在无界路径下的
 *       真实峰值仍为文件大小的 2 倍（底本＋借出），暂存预算对底本不可见。</li>
 * </ul>
 */
class BookSourceSnapshotStagingPeakAuditTest {
    @TempDir Path root;
    static final long BUDGET=100;
    /** 60 字节（与集成预算夹具同口径）：汉字 3 字节逐步加到 57，再补空格至 60。 */
    static final byte[] REMOTE_BYTES=buildSixtyBytes();
    static byte[] buildSixtyBytes() {
        var builder=new StringBuilder("第0章  开始\n独立的短篇正文。\n");
        while(builder.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=57)builder.append('字');
        while(builder.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<60)builder.append(' ');
        var bytes=builder.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(60,bytes.length);
        return bytes;
    }

    /** 镜像 BookTaskExecution.reserveCopyBytes 的预算谓词：准入已计部分不重复扣。 */
    static final class Budget {
        private final AtomicLong remaining=new AtomicLong(BUDGET);
        private long accounted;
        boolean test(long actual){
            if(actual<=accounted)return true;
            long delta=actual-accounted;
            if(delta>remaining.get())return false;
            remaining.addAndGet(-delta);accounted=actual;
            return true;
        }
        long remaining(){return remaining.get();}
        void release(long bytes){remaining.addAndGet(bytes);}
    }

    /** 实测暂存目录内容字节：缓存底本与借出副本同在 resources/staging
     * （登记索引 JSON 另存，不计入内容字节）。目录未建即零。 */
    private long stagingBytes() throws Exception {
        var staging=serviceRoot().resolve("staging");
        if(!Files.isDirectory(staging))return 0;
        try(var stream=Files.list(staging)){
            long total=0;
            for(var path:stream.toList())if(Files.isRegularFile(path))total+=Files.size(path);
            return total;
        }
    }
    private int stagingFiles() throws Exception {
        var staging=serviceRoot().resolve("staging");
        if(!Files.isDirectory(staging))return 0;
        try(var stream=Files.list(staging)){return (int)stream.filter(Files::isRegularFile).count();}
    }
    private Path serviceRoot(){return root.resolve("resources");}

    private FilesystemTemporaryFileService service() {
        return new FilesystemTemporaryFileService(serviceRoot().toString());
    }

    /** 受控 115 式适配器：downloadToSandbox 经真实文件缓存 acquire 借出副本。 */
    private record Fixture(BookSourceSnapshot snapshot, FileContentCache cache,
            FilesystemTemporaryFileService real, byte[] bytes, UUID nodeId) {
        static Fixture remote(Path root,byte[] bytes) {
            var real=new FilesystemTemporaryFileService(root.resolve("resources").toString());
            var storage=mock(StorageNodeRepository.class);
            var adapters=mock(StorageAdapterRegistry.class);
            var snapshot=new BookSourceSnapshot(real,storage,adapters);
            var nodeId=UUID.randomUUID();
            var node=mock(com.unifiedmedia.cms.entity.StorageNode.class);
            when(node.getIsMaintaining()).thenReturn(false);
            when(node.getProviderType()).thenReturn("CLOUD115");
            when(storage.findById(nodeId)).thenReturn(Optional.of(node));
            var adapter=mock(StorageAdapter.class);
            FileContentCache.ContentIdentity identity;
            try { identity=new FileContentCache.ContentIdentity(
                    java.util.HexFormat.of().formatHex(
                            MessageDigest.getInstance("SHA-256").digest(bytes)),"book.txt"); }
            catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
            when(adapter.downloadToSandbox(any(),any(),any()))
                    .thenAnswer(invocation->real.acquire(identity,destination->Files.write(destination,bytes)));
            when(adapters.getAdapter("CLOUD115")).thenReturn(adapter);
            return new Fixture(snapshot,real,real,bytes,nodeId);
        }
        /** 受控 115 镜像适配器（组4受限路径）：downloadExclusive 按权威大小预检
         *  →恰一份登记暂存→失败即清理＋欠账上报，与生产 Cloud115Storage 同语义。
         *  failureMode：null=成功；"partial"=写半抛 UNAVAILABLE；"unreleasable"=
         *  落盘后把登记路径换成目录再抛（真实 releaseFile 拒删非普通文件→欠账）。 */
        static Fixture exclusive(Path root,byte[] bytes,String failureMode) {
            var real=new FilesystemTemporaryFileService(root.resolve("resources").toString());
            var storage=mock(StorageNodeRepository.class);
            var adapters=mock(StorageAdapterRegistry.class);
            var snapshot=new BookSourceSnapshot(real,storage,adapters);
            var nodeId=UUID.randomUUID();
            var node=mock(com.unifiedmedia.cms.entity.StorageNode.class);
            when(node.getIsMaintaining()).thenReturn(false);
            when(node.getProviderType()).thenReturn("CLOUD115");
            when(storage.findById(nodeId)).thenReturn(Optional.of(node));
            var adapter=mock(StorageAdapter.class);
            when(adapter.downloadExclusive(any(),any(),anyString(),any(),any(),any())).thenAnswer(invocation->{
                LongPredicate reserveBytes=invocation.getArgument(3);
                java.util.function.Consumer<Path> sink=invocation.getArgument(4);
                Runnable cancellation=invocation.getArgument(5);
                if(cancellation!=null)cancellation.run();
                if(reserveBytes!=null&&!reserveBytes.test(bytes.length))throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                        com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.FILE_TOO_LARGE,
                        "远端文件 "+bytes.length+" 字节无法取得整理暂存共享预算，未写入任何副本；上调 cms.schedule.staging-budget-bytes 或等待并发任务释放后可重试本文件");
                var staging=real.createStagingFile();
                try{
                    if("partial".equals(failureMode)){
                        Files.write(staging,Arrays.copyOf(bytes,bytes.length/2));
                        throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                                com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.UNAVAILABLE,"远端传输中断");
                    }
                    Files.write(staging,bytes);
                    if("unreleasable".equals(failureMode)){
                        Files.delete(staging);
                        Files.createDirectories(staging);
                        Files.writeString(staging.resolve("junk"),"kept");
                        throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                                com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.UNAVAILABLE,"远端传输中断");
                    }
                    return staging;
                }catch(Exception failure){
                    // 与生产 115 同语义：失败即清理；未完全成功经欠账上报器交回。
                    if(!real.releaseFile(staging).complete()&&sink!=null)sink.accept(staging);
                    if(failure instanceof RuntimeException runtime)throw runtime;
                    throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                            com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.UNAVAILABLE);
                }
            });
            when(adapters.getAdapter("CLOUD115")).thenReturn(adapter);
            return new Fixture(snapshot,real,real,bytes,nodeId);
        }
        VfsFile input(Long size){
            var builder=VfsFile.builder().storageNodeId(nodeId).remotePath("book.txt")
                    .fileName("book.txt").format(MediaFormat.TXT);
            if(size!=null)builder.size(size);
            return builder.build();
        }
    }

    @Test void knownSizeRemotePeakIsBasePlusBorrowedBeyondBudget() throws Exception {
        // 已知 60 字节、预算 100：预算口径只看到借出副本 60（准入即计），实测
        // 磁盘＝缓存底本 60＋借出 60＝120——峰值超出预算，底本对暂存预算不可见
        // （未通过项实测：整件下载接口写入前无法控制）。
        var fixture=Fixture.remote(root,REMOTE_BYTES);
        var budget=new Budget();
        assertTrue(budget.test(60),"已知大小先按扫描值预检：60≤100 通过");
        assertEquals(40,budget.remaining());
        var captured=fixture.snapshot().capture(fixture.input(60L),()->{},budget::test);
        assertEquals(120,stagingBytes(),"实测峰值＝底本＋借出（60＋60），超预算 100（预算口径只见 60）");
        assertEquals(2,stagingFiles(),"底本＋借出恰两份：固化字节即借出副本，无第三份写盘（既有缓解已生效）");
        assertTrue(fixture.real.isRegistered(Path.of(captured.file().getLocalPath())),"借出副本在册");
        captured.close();
        budget.release(60);
        assertEquals(60,stagingBytes(),"close 归还借出副本：底本仍在（受文件缓存容量约束，不入暂存预算）");
        assertEquals(100,budget.remaining());
        assertEquals(1,stagingFiles());
    }

    @Test void unknownSizeRemoteLandsBeforeBudgetCheckAuditsUncontrolledWindow() throws Exception {
        // 大小未知：整件下载无法先询后取——底本＋借出先落盘（120），预算核验
        // 发生在落盘之后（未通过项实测：写入前不可控窗口以实际大小为上界）。
        var fixture=Fixture.remote(root,REMOTE_BYTES);
        var budget=new Budget();
        var captured=fixture.snapshot().capture(fixture.input(null),()->{},actual->{
            // 首次核验时磁盘已 120：预算只看到借出副本的 60。
            try { assertEquals(120,stagingBytes(),"核验发生在落盘之后（未知大小不可预检）"); }
            catch(Exception failure) { throw new RuntimeException(failure); }
            return budget.test(actual);
        });
        assertEquals(120,stagingBytes());
        captured.close();
        assertEquals(60,stagingBytes());
    }

    @Test void scanValueTooSmallStillPeaksAtFullCopyBeforeRecheck() throws Exception {
        // 扫描值 3、实际 60：预检按 3 通过，整件下载后按真实字节补计——
        // 补计核验照常生效（落盘后），峰值仍为底本＋借出＝120（未通过项实测）。
        var fixture=Fixture.remote(root,REMOTE_BYTES);
        var budget=new Budget();
        assertTrue(budget.test(3),"预检按扫描值 3 通过（60≤100 本可容纳，仅演示偏小值路径）");
        var audited=new AtomicLong(-1);
        var captured=fixture.snapshot().capture(fixture.input(3L),()->{},actual->{
            // 预检（actual=3）先于落盘不审计；落盘后的真实字节复验（actual=60，
            // 补计 57）时实测峰值 120。
            if(actual==60)try { audited.set(stagingBytes()); }
            catch(Exception failure) { throw new RuntimeException(failure); }
            return budget.test(actual);
        });
        assertEquals(120,audited.get(),"复验发生在落盘之后");
        assertEquals(120,stagingBytes(),"峰值＝底本＋借出，超出按扫描值预检的口径");
        assertEquals(2,stagingFiles());
        captured.close();
        assertEquals(60,stagingBytes());
        assertEquals(1,stagingFiles());
    }

    // ===== FIX-01 复核五轮组4：受限整件下载（downloadExclusive）实测峰值 =====
    // 修前反例即上方三例：60 字节件在 100 字节预算下峰值 120（底本＋借出）。
    // 受限路径的断言对象：capture(...,cleanupDebtSink,exclusiveMaxBytes) 走
    // 恰一份登记暂存——已知大小、大小未知、扫描值偏小三例峰值同为 60。

    @Test void knownSizeExclusivePeakIsSingleRegisteredCopyWithinBudget() throws Exception {
        // 已知 60 字节、总预算 100、单件上限 100：恰一份登记暂存（无缓存底本），
        // 实测峰值＝60；close 归还后暂存清零、额度可归还、无欠账。
        var fixture=Fixture.exclusive(root,REMOTE_BYTES,null);
        var budget=new Budget();
        assertTrue(budget.test(60),"已知大小先按扫描值预检：60≤100 通过");
        var debt=new ArrayList<Path>();
        var captured=fixture.snapshot().capture(fixture.input(60L),()->{},budget::test,debt::add,100L);
        assertEquals(60,stagingBytes(),"恰一份登记暂存：峰值＝文件本身 60，非底本＋借出 120");
        assertEquals(1,stagingFiles());
        assertTrue(fixture.real.isRegistered(Path.of(captured.file().getLocalPath())),"固化字节在册");
        captured.close();
        assertTrue(debt.isEmpty());
        assertEquals(0,stagingBytes());
        assertEquals(0,stagingFiles());
        budget.release(60);
        assertEquals(100,budget.remaining());
    }

    @Test void unknownSizeExclusivePeakIsSingleRegisteredCopy() throws Exception {
        // 大小未知：受限路径按下载时的权威大小预检（60≤100 通过）——恰一份
        // 登记暂存直接落盘，落盘后的真实字节核验照常生效；峰值＝60。
        var fixture=Fixture.exclusive(root,REMOTE_BYTES,null);
        var budget=new Budget();
        var debt=new ArrayList<Path>();
        var captured=fixture.snapshot().capture(fixture.input(null),()->{},budget::test,debt::add,100L);
        assertEquals(60,stagingBytes());
        assertEquals(1,stagingFiles());
        assertTrue(fixture.real.isRegistered(Path.of(captured.file().getLocalPath())));
        assertEquals(60L,captured.file().getSize(),"固化输入按实际字节登记");
        captured.close();
        assertTrue(debt.isEmpty());
        assertEquals(0,stagingBytes());
    }

    @Test void scanValueTooSmallExclusivePrechecksAuthoritativeSizeNotScanValue() throws Exception {
        // 扫描值 3、实际 60：受限路径按权威 60 预检（≤100 通过），落盘后复验
        // 补计 57 仍在预算内——峰值＝60，不受偏小扫描值影响。
        var fixture=Fixture.exclusive(root,REMOTE_BYTES,null);
        var budget=new Budget();
        assertTrue(budget.test(3),"扫描值预检先按 3 通过");
        var captured=fixture.snapshot().capture(fixture.input(3L),()->{},budget::test,path->{},100L);
        assertEquals(60,stagingBytes(),"权威大小预检：峰值＝实际 60，非按扫描值 3");
        assertEquals(1,stagingFiles());
        assertEquals(40,budget.remaining(),"补计 57 后剩余恰 40");
        captured.close();
        assertEquals(0,stagingBytes());
    }

    @Test void overBudgetExclusiveRefusedBeforeAnyWrite() throws Exception {
        // 单件上限 50、实际 60：写入前按权威大小拒绝——零暂存文件、零字节，
        // 上抛可操作的预算拒绝（StagingBudgetRefused，安全文案含真实字节）。
        var fixture=Fixture.exclusive(root,REMOTE_BYTES,null);
        var budget=new Budget();
        assertTrue(budget.test(60),"总预算 100 内按扫描值通过（拒绝来自单件上限预检）");
        var refused=assertThrows(BookSourceSnapshot.StagingBudgetRefused.class,()->
                fixture.snapshot().capture(fixture.input(60L),()->{},budget::test,path->{},50L));
        assertTrue(refused.getMessage().contains("60")&&refused.getMessage().contains("无法取得整理暂存共享预算"),
                "安全明细含真实字节与拒绝原因："+refused.getMessage());
        assertTrue(refused.getMessage().contains("未写入任何副本"));
        assertEquals(0,stagingBytes(),"超限即拒绝：零字节写盘");
        assertEquals(0,stagingFiles());
    }

    @Test void partialWriteExclusiveFailureLeavesZeroStagingAndNoDebt() throws Exception {
        // 部分写入后传输失败：已建暂存清理干净——零字节、零文件、无欠账，
        // 原始失败原样上抛（UNAVAILABLE，不吞成预算拒绝）。
        var fixture=Fixture.exclusive(root,REMOTE_BYTES,"partial");
        var budget=new Budget();
        var debt=new ArrayList<Path>();
        var failed=assertThrows(com.unifiedmedia.cms.storage.spi.StorageProviderException.class,()->
                fixture.snapshot().capture(fixture.input(60L),()->{},budget::test,debt::add,100L));
        assertEquals(com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.UNAVAILABLE,failed.code());
        assertEquals(0,stagingBytes(),"部分写入随失败清理干净");
        assertEquals(0,stagingFiles());
        assertTrue(debt.isEmpty());
    }

    @Test void incompleteCleanupExclusiveReportsDebtAndKeepsRegisteredPath() throws Exception {
        // 清理未完全成功（登记路径换目录，真实 releaseFile 拒删）：欠账路径恰
        // 上报一次、登记保留（清理重试可回收），原始失败仍然上抛。
        var fixture=Fixture.exclusive(root,REMOTE_BYTES,"unreleasable");
        var budget=new Budget();
        var debt=new ArrayList<Path>();
        var failed=assertThrows(com.unifiedmedia.cms.storage.spi.StorageProviderException.class,()->
                fixture.snapshot().capture(fixture.input(60L),()->{},budget::test,debt::add,100L));
        assertEquals(com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.UNAVAILABLE,failed.code());
        assertEquals(1,debt.size(),"清理未完全成功：欠账路径恰上报一次");
        assertTrue(Files.isDirectory(debt.get(0)),"登记路径保留在临时区（非安全普通文件，待清理重试）");
        assertTrue(fixture.real.isRegistered(debt.get(0)),"路径仍在册——清理重试可回收");
    }

    @Test void cancellationMidVerificationReleasesExclusiveCopyImmediately() throws Exception {
        // 哈希读取中请求取消：恰一份暂存即时释放（零字节、零文件、无欠账），
        // 取消原样上抛，不留半读副本。
        var fixture=Fixture.exclusive(root,REMOTE_BYTES,null);
        var budget=new Budget();
        var guardCalls=new AtomicLong(0);
        var peakAtCancel=new AtomicLong(-1);
        var debt=new ArrayList<Path>();
        Runnable guard=()->{
            if(guardCalls.incrementAndGet()==3){ // 1=入口 2=落盘后 3=读取中（60<缓冲，恰一次）
                try{peakAtCancel.set(stagingBytes());}catch(Exception failure){throw new RuntimeException(failure);}
                throw new IllegalStateException("已请求取消");
            }
        };
        var cancelled=assertThrows(IllegalStateException.class,()->
                fixture.snapshot().capture(fixture.input(60L),guard,budget::test,debt::add,100L));
        assertEquals("已请求取消",cancelled.getMessage());
        assertEquals(60,peakAtCancel.get(),"取消发生在恰一份暂存在场时（60）");
        assertEquals(0,stagingBytes(),"取消即释放：零字节残留");
        assertEquals(0,stagingFiles());
        assertTrue(debt.isEmpty());
    }

    // ===== FIX-01 复核六轮组2：远端并行下载共享暂存额度（原反例：总预算 100，A 持 60，B 实际 60）=====
    // 第五轮仅传总预算 100 作单件上限：B 大小未知或扫描只报 20 时，downloadExclusive 放行写满 60B，
    // 实测占盘先到 120B 再被 copyBudget 拒绝（红）。修后适配器在写入前通过共享预算原子预留，峰值 ≤100。
    @Test void parallelWebDavUnknownOrUnderreportedSizeNeverExceedsSharedBudgetPeak() throws Exception {
        var peakBytes = new AtomicLong(0);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var omitLengthForB = new java.util.concurrent.atomic.AtomicBoolean(true);
        server.createContext("/dav/", exchange -> {
            try {
                String path = exchange.getRequestURI().getRawPath();
                if ("PROPFIND".equals(exchange.getRequestMethod())) {
                    String lengthTag = (path.endsWith("/b.txt") && omitLengthForB.get())
                            ? ""
                            : "<d:getcontentlength>" + REMOTE_BYTES.length + "</d:getcontentlength>";
                    String xml = "<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>"
                            + path + "</d:href><d:propstat><d:prop><d:resourcetype/>" + lengthTag
                            + "</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>";
                    byte[] body = xml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=utf-8");
                    exchange.sendResponseHeaders(207, body.length);
                    exchange.getResponseBody().write(body);
                } else if ("GET".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(200, REMOTE_BYTES.length);
                    exchange.getResponseBody().write(REMOTE_BYTES);
                } else {
                    exchange.sendResponseHeaders(405, -1);
                }
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            var real = service();
            var webdav = new com.unifiedmedia.cms.pipeline.storage.WebDAVStorageAdapter(
                    mock(com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver.class),
                    new com.unifiedmedia.cms.security.storage.StorageCredentialPolicy(),
                    new com.unifiedmedia.cms.pipeline.storage.WebDavClientFactory(),
                    real, mock(FileContentCache.class));
            var storage = mock(StorageNodeRepository.class);
            var adapters = mock(StorageAdapterRegistry.class);
            var nodeId = UUID.randomUUID();
            var node = com.unifiedmedia.cms.entity.StorageNode.builder()
                    .id(nodeId).providerType("WEBDAV")
                    .connectionConfig("{\"url\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/dav/\"}")
                    .isMaintaining(false).build();
            when(storage.findById(nodeId)).thenReturn(Optional.of(node));
            when(adapters.getAdapter("WEBDAV")).thenReturn(webdav);
            var snapshot = new BookSourceSnapshot(real, storage, adapters);
            // 共享预算 100（真实 ThreeQueueWorkScheduler 原子扣减口径）。
            var sharedRemaining = new AtomicLong(BUDGET);
            java.util.function.BiFunction<AtomicLong, Long, Boolean> reserveFor = (accounted, target) -> {
                long cur = accounted.get();
                if (target <= cur) return true;
                long delta = target - cur;
                while (true) {
                    long rem = sharedRemaining.get();
                    if (delta > rem) return false;
                    if (sharedRemaining.compareAndSet(rem, rem - delta)) {
                        accounted.set(target);
                        return true;
                    }
                }
            };

            // A 持有 60 字节（真实落盘）。
            var accA = new AtomicLong(0);
            assertTrue(reserveFor.apply(accA, 60L));
            var fileA = VfsFile.builder().storageNodeId(nodeId).providerType("WEBDAV")
                    .remotePath("/a.txt").fileName("a.txt").format(MediaFormat.TXT).size(60L).build();
            try (var capA = snapshot.capture(fileA, () -> {}, target -> reserveFor.apply(accA, target), p -> {}, BUDGET)) {
                peakBytes.accumulateAndGet(stagingBytes(), Math::max);
                assertEquals(60L, stagingBytes());

                // 反例 1：B 大小未知（size=null，实际 60B，PROPFIND 也无长度），A 持 60B 时下载 B。
                omitLengthForB.set(true);
                var accB1 = new AtomicLong(0);
                var fileBUnknown = VfsFile.builder().storageNodeId(nodeId).providerType("WEBDAV")
                        .remotePath("/b.txt").fileName("b.txt").format(MediaFormat.TXT).build();
                assertThrows(BookSourceSnapshot.StagingBudgetRefused.class, () ->
                        snapshot.capture(fileBUnknown, () -> {}, target -> {
                            try { peakBytes.accumulateAndGet(stagingBytes(), Math::max); }
                            catch (Exception e) { throw new RuntimeException(e); }
                            return reserveFor.apply(accB1, target);
                        }, p -> {}, BUDGET));
                peakBytes.accumulateAndGet(stagingBytes(), Math::max);
                assertTrue(peakBytes.get() <= BUDGET,
                        "B 大小未知时实测占盘峰值不得超过共享预算 100，实测峰值=" + peakBytes.get() + "（第五轮先落满 120 为红）");

                // 反例 2：B 扫描只报 20B（预留 20，剩余 20），实际 60B（PROPFIND 报 60B）。
                omitLengthForB.set(false);
                var accB2 = new AtomicLong(0);
                assertTrue(reserveFor.apply(accB2, 20L));
                var fileBUnder = VfsFile.builder().storageNodeId(nodeId).providerType("WEBDAV")
                        .remotePath("/b.txt").fileName("b.txt").format(MediaFormat.TXT).size(20L).build();
                assertThrows(BookSourceSnapshot.StagingBudgetRefused.class, () ->
                        snapshot.capture(fileBUnder, () -> {}, target -> {
                            try { peakBytes.accumulateAndGet(stagingBytes(), Math::max); }
                            catch (Exception e) { throw new RuntimeException(e); }
                            return reserveFor.apply(accB2, target);
                        }, p -> {}, BUDGET));
                peakBytes.accumulateAndGet(stagingBytes(), Math::max);
                assertTrue(peakBytes.get() <= BUDGET,
                        "B 扫描报 20 实际 60 时实测占盘峰值不得超过共享预算 100，实测峰值=" + peakBytes.get() + "（第五轮先落满 120 为红）");
                sharedRemaining.addAndGet(accB2.get());
            }
            sharedRemaining.addAndGet(accA.get());
            assertEquals(BUDGET, sharedRemaining.get());
            assertEquals(0L, stagingBytes());
        } finally {
            server.stop(0);
        }
    }

    @Test void twoRemoteFilesDownloadTrulyInParallelWithinSharedBudget() throws Exception {
        // 两个 40 字节远端文件在 100 字节共享预算下确实并行下载，合计峰值 80 ≤ 100，一件一份。
        byte[] forty = Arrays.copyOf(REMOTE_BYTES, 40);
        var bothDownloading = new java.util.concurrent.CountDownLatch(2);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
        server.createContext("/dav/", exchange -> {
            try {
                if ("PROPFIND".equals(exchange.getRequestMethod())) {
                    String xml = "<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>"
                            + exchange.getRequestURI().getRawPath()
                            + "</d:href><d:propstat><d:prop><d:resourcetype/></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>";
                    byte[] body = xml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=utf-8");
                    exchange.sendResponseHeaders(207, body.length);
                    exchange.getResponseBody().write(body);
                } else if ("GET".equals(exchange.getRequestMethod())) {
                    bothDownloading.countDown();
                    if (!bothDownloading.await(10, java.util.concurrent.TimeUnit.SECONDS))
                        throw new AssertionError("两件远端下载未真正并行");
                    exchange.sendResponseHeaders(200, forty.length);
                    exchange.getResponseBody().write(forty);
                } else {
                    exchange.sendResponseHeaders(405, -1);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var real = service();
            var webdav = new com.unifiedmedia.cms.pipeline.storage.WebDAVStorageAdapter(
                    mock(com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver.class),
                    new com.unifiedmedia.cms.security.storage.StorageCredentialPolicy(),
                    new com.unifiedmedia.cms.pipeline.storage.WebDavClientFactory(),
                    real, mock(FileContentCache.class));
            var storage = mock(StorageNodeRepository.class);
            var adapters = mock(StorageAdapterRegistry.class);
            var nodeId = UUID.randomUUID();
            var node = com.unifiedmedia.cms.entity.StorageNode.builder()
                    .id(nodeId).providerType("WEBDAV")
                    .connectionConfig("{\"url\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/dav/\"}")
                    .isMaintaining(false).build();
            when(storage.findById(nodeId)).thenReturn(Optional.of(node));
            when(adapters.getAdapter("WEBDAV")).thenReturn(webdav);
            var snapshot = new BookSourceSnapshot(real, storage, adapters);
            var emptyGates = new org.springframework.beans.factory.ObjectProvider<com.unifiedmedia.cms.pipeline.schedule.ResourceGate>() {
                @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getObject() { throw new UnsupportedOperationException(); }
                @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getObject(Object... args) { throw new UnsupportedOperationException(); }
                @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getIfAvailable() { return null; }
                @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getIfUnique() { return null; }
                @Override public Iterator<com.unifiedmedia.cms.pipeline.schedule.ResourceGate> iterator() { return List.<com.unifiedmedia.cms.pipeline.schedule.ResourceGate>of().iterator(); }
                @Override public java.util.stream.Stream<com.unifiedmedia.cms.pipeline.schedule.ResourceGate> stream() { return java.util.stream.Stream.empty(); }
            };
            try (var scheduler = new com.unifiedmedia.cms.pipeline.schedule.ThreeQueueWorkScheduler(emptyGates, 3, 9, BUDGET)) {
                var acc1 = new AtomicLong(0);
                var acc2 = new AtomicLong(0);
                var f1 = pool.submit(() -> snapshot.capture(
                        VfsFile.builder().storageNodeId(nodeId).providerType("WEBDAV")
                                .remotePath("/p1.txt").fileName("p1.txt").format(MediaFormat.TXT).build(),
                        () -> {}, target -> {
                            long cur = acc1.get();
                            if (target <= cur) return true;
                            if (!scheduler.tryAccountStaging(target - cur)) return false;
                            acc1.set(target);
                            return true;
                        }, p -> {}, scheduler.stagingBudgetBytes()));
                var f2 = pool.submit(() -> snapshot.capture(
                        VfsFile.builder().storageNodeId(nodeId).providerType("WEBDAV")
                                .remotePath("/p2.txt").fileName("p2.txt").format(MediaFormat.TXT).build(),
                        () -> {}, target -> {
                            long cur = acc2.get();
                            if (target <= cur) return true;
                            if (!scheduler.tryAccountStaging(target - cur)) return false;
                            acc2.set(target);
                            return true;
                        }, p -> {}, scheduler.stagingBudgetBytes()));
                try (var c1 = f1.get(15, java.util.concurrent.TimeUnit.SECONDS);
                     var c2 = f2.get(15, java.util.concurrent.TimeUnit.SECONDS)) {
                    assertEquals(0, bothDownloading.getCount(), "两件必须真正并行进入 GET");
                    assertEquals(80L, stagingBytes(), "两件并行合计占盘 80 ≤ 100");
                    assertEquals(2, stagingFiles(), "一件一份，恰两份登记暂存");
                    assertTrue(real.isRegistered(Path.of(c1.file().getLocalPath())));
                    assertTrue(real.isRegistered(Path.of(c2.file().getLocalPath())));
                } finally {
                    scheduler.releaseStaging(acc1.get());
                    scheduler.releaseStaging(acc2.get());
                }
                assertEquals(0L, stagingBytes());
                assertEquals(0, stagingFiles());
            }
        } finally {
            pool.shutdownNow();
            server.stop(0);
        }
    }

    @Test void partialRemoteWriteCancelAndCleanupDebtRetryReturnsQuotaExactlyOnce() throws Exception {
        // 覆盖：1) 部分写入后取消 → 清理部分副本且无欠账；2) 部分写入取消且删除失败 → 欠账保留共享额度，
        // 另一 60B 文件被挡在预算外（零落盘）；3) 修复后清理重试成功 → 欠账归还恰一次，第二件随后成功。
        byte[] chunk1 = Arrays.copyOf(REMOTE_BYTES, 30);
        byte[] chunk2 = Arrays.copyOfRange(REMOTE_BYTES, 30, 60);
        var chunk1Sent = new java.util.concurrent.CountDownLatch(1);
        var allowChunk2 = new java.util.concurrent.CountDownLatch(1);
        var chunkMode = new java.util.concurrent.atomic.AtomicBoolean(true);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
        server.createContext("/dav/", exchange -> {
            try {
                if ("PROPFIND".equals(exchange.getRequestMethod())) {
                    String xml = "<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>"
                            + exchange.getRequestURI().getRawPath()
                            + "</d:href><d:propstat><d:prop><d:resourcetype/></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>";
                    byte[] body = xml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=utf-8");
                    exchange.sendResponseHeaders(207, body.length);
                    exchange.getResponseBody().write(body);
                } else if ("GET".equals(exchange.getRequestMethod())) {
                    if (chunkMode.get()) {
                        exchange.sendResponseHeaders(200, 0); // chunked
                        var out = exchange.getResponseBody();
                        out.write(chunk1);
                        out.flush();
                        chunk1Sent.countDown();
                        allowChunk2.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        try { out.write(chunk2); out.flush(); } catch (Exception ignored) {}
                    } else {
                        exchange.sendResponseHeaders(200, REMOTE_BYTES.length);
                        exchange.getResponseBody().write(REMOTE_BYTES);
                    }
                } else {
                    exchange.sendResponseHeaders(405, -1);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            var real = service();
            var sabotageNextRelease = new java.util.concurrent.atomic.AtomicBoolean(false);
            var sabotagedPath = new java.util.concurrent.atomic.AtomicReference<Path>();
            var lastCreatedStaging = new java.util.concurrent.atomic.AtomicReference<Path>();
            var wrappedTemp = (com.unifiedmedia.cms.pipeline.spi.TemporaryFileService) java.lang.reflect.Proxy.newProxyInstance(
                    com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class.getClassLoader(),
                    new Class<?>[]{com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class},
                    (proxy, method, args) -> {
                        if (sabotageNextRelease.get() && "releaseFile".equals(method.getName())
                                && args != null && args.length == 1 && args[0] instanceof Path p
                                && Files.isRegularFile(p)) {
                            sabotageNextRelease.set(false);
                            Files.delete(p);
                            Files.createDirectories(p);
                            Files.writeString(p.resolve("lock"), "blocked");
                            sabotagedPath.set(p);
                        }
                        try {
                            Object result = method.invoke(real, args);
                            if ("createStagingFile".equals(method.getName()) && result instanceof Path created) {
                                lastCreatedStaging.set(created);
                            }
                            return result;
                        } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                    });
            var webdav = new com.unifiedmedia.cms.pipeline.storage.WebDAVStorageAdapter(
                    mock(com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver.class),
                    new com.unifiedmedia.cms.security.storage.StorageCredentialPolicy(),
                    new com.unifiedmedia.cms.pipeline.storage.WebDavClientFactory(),
                    wrappedTemp, mock(FileContentCache.class));
            var storage = mock(StorageNodeRepository.class);
            var adapters = mock(StorageAdapterRegistry.class);
            var nodeId = UUID.randomUUID();
            var node = com.unifiedmedia.cms.entity.StorageNode.builder()
                    .id(nodeId).providerType("WEBDAV")
                    .connectionConfig("{\"url\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/dav/\"}")
                    .isMaintaining(false).build();
            when(storage.findById(nodeId)).thenReturn(Optional.of(node));
            when(adapters.getAdapter("WEBDAV")).thenReturn(webdav);
            var snapshot = new BookSourceSnapshot(wrappedTemp, storage, adapters);
            var emptyGates = new org.springframework.beans.factory.ObjectProvider<com.unifiedmedia.cms.pipeline.schedule.ResourceGate>() {
                @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getObject() { throw new UnsupportedOperationException(); }
                @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getObject(Object... args) { throw new UnsupportedOperationException(); }
                @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getIfAvailable() { return null; }
                @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getIfUnique() { return null; }
                @Override public Iterator<com.unifiedmedia.cms.pipeline.schedule.ResourceGate> iterator() { return List.<com.unifiedmedia.cms.pipeline.schedule.ResourceGate>of().iterator(); }
                @Override public java.util.stream.Stream<com.unifiedmedia.cms.pipeline.schedule.ResourceGate> stream() { return java.util.stream.Stream.empty(); }
            };
            // 场景 A：部分写入（30B）后取消，清理成功 → 零残留、额度全归还。
            try (var scheduler = new com.unifiedmedia.cms.pipeline.schedule.ThreeQueueWorkScheduler(emptyGates, 3, 9, BUDGET)) {
                var cancelledFlag = new java.util.concurrent.atomic.AtomicBoolean(false);
                var acc = new AtomicLong(0);
                var debt = new ArrayList<Path>();
                var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
                try {
                    var task = executor.submit(() -> snapshot.capture(
                            VfsFile.builder().storageNodeId(nodeId).providerType("WEBDAV")
                                    .remotePath("/cancel-clean.txt").fileName("cancel-clean.txt").format(MediaFormat.TXT).build(),
                            () -> { if (cancelledFlag.get()) throw new java.util.concurrent.CancellationException("部分写入取消"); },
                            target -> {
                                long cur = acc.get();
                                if (target <= cur) return true;
                                if (!scheduler.tryAccountStaging(target - cur)) return false;
                                acc.set(target);
                                return true;
                            }, debt::add, scheduler.stagingBudgetBytes()));
                    assertTrue(chunk1Sent.await(10, java.util.concurrent.TimeUnit.SECONDS));
                    // 等待第一块 30B 落盘后触发取消再放行第二块。
                    long deadline = System.currentTimeMillis() + 5_000;
                    while (acc.get() < 30 && System.currentTimeMillis() < deadline) Thread.sleep(10);
                    assertEquals(30L, acc.get(), "首块 30B 须已取得共享额度并落盘");
                    cancelledFlag.set(true);
                    allowChunk2.countDown();
                    var execEx = assertThrows(java.util.concurrent.ExecutionException.class,
                            () -> task.get(10, java.util.concurrent.TimeUnit.SECONDS));
                    assertInstanceOf(java.util.concurrent.CancellationException.class, execEx.getCause());
                    assertTrue(debt.isEmpty());
                    assertEquals(0L, stagingBytes(), "部分写入取消后副本清理干净");
                    scheduler.releaseStaging(acc.get());
                } finally {
                    executor.shutdownNow();
                }

                // 场景 B：删除失败后欠账保留共享额度，重试成功只归还一次（经真实 BookTaskExecution 欠账表）。
                chunkMode.set(false);
                var taskId = UUID.randomUUID();
                var runId = UUID.randomUUID();
                var worker = UUID.randomUUID();
                var state = mock(BookTaskExecutionStore.class);
                var lease = new BookTaskExecutionStore.Lease(runId, taskId, worker);
                when(state.begin(any(), any(), any())).thenReturn(Optional.of(lease));
                var cancelGuard = mock(com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard.class);
                var cancelResolver = mock(BookExecutionCancellation.class);
                var bookExec = new BookTaskExecution(
                        state, snapshot, mock(BookTaskContentWorkflow.class), mock(BookTaskPublicationWorkflow.class),
                        wrappedTemp, cancelGuard,
                        mock(com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository.class),
                        mock(com.unifiedmedia.cms.repository.PipelineMetadataDecisionRepository.class),
                        mock(com.unifiedmedia.cms.service.AssetDecisionService.class),
                        cancelResolver, mock(com.unifiedmedia.cms.content.BookInputReuseService.class),
                        mock(com.unifiedmedia.cms.library.service.LibraryPublicationIndexer.class),
                        mock(BookOriginalPublication.class, RETURNS_DEEP_STUBS),
                        mock(com.unifiedmedia.cms.library.service.PortableOutputService.class),
                        scheduler);
                var plan = mock(BookRunConfiguration.Plan.class, RETURNS_DEEP_STUBS);
                when(plan.analysis()).thenReturn(new BookRunConfiguration.Analysis(false, false));
                when(plan.publication().sourceAction()).thenReturn(SourceFileAction.NONE);
                when(plan.publication().outputStorageNode()).thenReturn(null);
                // 落盘 60B 后在 WebDAV/capture 校验的 cancelGuard 触发取消，且 releaseFile 清理失败 → 产生 60B 欠账。
                lastCreatedStaging.set(null);
                doAnswer(inv -> {
                    Path created = lastCreatedStaging.get();
                    if (created != null && Files.isRegularFile(created) && Files.size(created) >= 60) {
                        throw new java.util.concurrent.CancellationException("落盘后取消");
                    }
                    return null;
                }).when(cancelGuard).throwIfCancellationRequested(runId);
                sabotageNextRelease.set(true);
                var input1 = VfsFile.builder().storageNodeId(nodeId).providerType("WEBDAV")
                        .remotePath("/debt-1.txt").fileName("debt-1.txt").format(MediaFormat.TXT).build();
                var res1 = bookExec.execute(runId, worker, plan, input1);
                assertEquals("FAILED", res1.status());
                assertNotNull(sabotagedPath.get(), "清理失败夹具必须已命中");
                // 欠账 60B 在册：共享预算仅剩 40B，另一个 60B 远端文件必须被原子拒绝且零落盘。
                var accOther = new AtomicLong(0);
                assertThrows(BookSourceSnapshot.StagingBudgetRefused.class, () -> snapshot.capture(
                        VfsFile.builder().storageNodeId(nodeId).providerType("WEBDAV")
                                .remotePath("/debt-2.txt").fileName("debt-2.txt").format(MediaFormat.TXT).build(),
                        () -> {}, target -> {
                            long cur = accOther.get();
                            if (target <= cur) return true;
                            if (!scheduler.tryAccountStaging(target - cur)) return false;
                            accOther.set(target);
                            return true;
                        }, p -> {}, scheduler.stagingBudgetBytes()));
                assertEquals(0L, accOther.get(), "欠账保留期间不得给超限第二件分配额度");
                assertEquals(0, bookExec.retryStagingCleanupDebt(), "未修复前重试不得归还");
                // 修复目录为普通文件，重试归还恰一次；重复重试不再归还。
                var broken = sabotagedPath.get();
                try (var walk = Files.walk(broken)) {
                    for (var p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
                }
                Files.write(broken, REMOTE_BYTES);
                assertEquals(1, bookExec.retryStagingCleanupDebt(), "修复后欠账重试必须归还恰一次");
                assertEquals(0, bookExec.retryStagingCleanupDebt(), "重复重试不得二次归还");
                // 欠账清偿后 60B 远端件可正常取得共享额度并成功固化。
                try (var ok = snapshot.capture(
                        VfsFile.builder().storageNodeId(nodeId).providerType("WEBDAV")
                                .remotePath("/debt-2.txt").fileName("debt-2.txt").format(MediaFormat.TXT).build(),
                        () -> {}, target -> {
                            long cur = accOther.get();
                            if (target <= cur) return true;
                            if (!scheduler.tryAccountStaging(target - cur)) return false;
                            accOther.set(target);
                            return true;
                        }, p -> {}, scheduler.stagingBudgetBytes())) {
                    assertEquals(60L, stagingBytes());
                } finally {
                    scheduler.releaseStaging(accOther.get());
                }
                assertEquals(0L, stagingBytes());
            }
        } finally {
            server.stop(0);
        }
    }

    // ===== FIX-01 复核七轮组1：S3 接入 downloadExclusive 共享暂存额度（真实临时文件＋受控 S3Client）=====
    @Test void s3ExclusiveSharedBudgetCoversParallelUnknownUnderreportedCancelAndCleanupDebt() throws Exception {
        var real = service();
        var sabotageNextRelease = new java.util.concurrent.atomic.AtomicBoolean(false);
        var sabotagedPath = new java.util.concurrent.atomic.AtomicReference<Path>();
        var lastCreatedStaging = new java.util.concurrent.atomic.AtomicReference<Path>();
        var wrappedTemp = (com.unifiedmedia.cms.pipeline.spi.TemporaryFileService) java.lang.reflect.Proxy.newProxyInstance(
                com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class.getClassLoader(),
                new Class<?>[]{com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class},
                (proxy, method, args) -> {
                    if (sabotageNextRelease.get() && "releaseFile".equals(method.getName())
                            && args != null && args.length == 1 && args[0] instanceof Path p
                            && Files.isRegularFile(p)) {
                        sabotageNextRelease.set(false);
                        Files.delete(p);
                        Files.createDirectories(p);
                        Files.writeString(p.resolve("lock"), "blocked");
                        sabotagedPath.set(p);
                    }
                    try {
                        Object res = method.invoke(real, args);
                        if ("createStagingFile".equals(method.getName()) && res instanceof Path created)
                            lastCreatedStaging.set(created);
                        return res;
                    } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                });
        var s3Client = mock(software.amazon.awssdk.services.s3.S3Client.class);
        var factory = mock(com.unifiedmedia.cms.pipeline.storage.S3ClientFactory.class);
        when(factory.create(anyString(), anyString(), anyString(), anyString())).thenReturn(s3Client);
        var secretResolver = mock(com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver.class);
        // 夹具密钥：真实 ResolvedSecret.of（final 类不可匿名继承），每次解析都给新实例防 close 后复用。
        when(secretResolver.resolveSensitiveValue(any())).thenAnswer(inv -> Optional.of(
                com.unifiedmedia.cms.security.resolve.ResolvedSecret.of(
                        "fixture-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        com.unifiedmedia.cms.security.resolve.ResolvedSecret.Source.ENV)));
        var fileCache = mock(FileContentCache.class);
        var s3Adapter = new com.unifiedmedia.cms.pipeline.storage.S3StorageAdapter(
                secretResolver, new com.unifiedmedia.cms.security.storage.StorageCredentialPolicy(),
                factory, wrappedTemp, fileCache);
        var nodeId = UUID.randomUUID();
        var node = com.unifiedmedia.cms.entity.StorageNode.builder()
                .id(nodeId).providerType("S3").isMaintaining(false)
                .connectionConfig("{\"endpoint\":\"http://127.0.0.1:9000\",\"bucket\":\"books\",\"accessKey\":\"ak\",\"secretKey\":\"sk\",\"region\":\"us-east-1\"}")
                .build();
        var storage = mock(StorageNodeRepository.class);
        var adapters = mock(StorageAdapterRegistry.class);
        when(storage.findById(nodeId)).thenReturn(Optional.of(node));
        when(adapters.getAdapter("S3")).thenReturn(s3Adapter);
        var snapshot = new BookSourceSnapshot(wrappedTemp, storage, adapters);
        var emptyGates = new org.springframework.beans.factory.ObjectProvider<com.unifiedmedia.cms.pipeline.schedule.ResourceGate>() {
            @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getObject() { throw new UnsupportedOperationException(); }
            @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getObject(Object... args) { throw new UnsupportedOperationException(); }
            @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getIfAvailable() { return null; }
            @Override public com.unifiedmedia.cms.pipeline.schedule.ResourceGate getIfUnique() { return null; }
            @Override public Iterator<com.unifiedmedia.cms.pipeline.schedule.ResourceGate> iterator() { return List.<com.unifiedmedia.cms.pipeline.schedule.ResourceGate>of().iterator(); }
            @Override public java.util.stream.Stream<com.unifiedmedia.cms.pipeline.schedule.ResourceGate> stream() { return java.util.stream.Stream.empty(); }
        };

        var getCalls = new java.util.concurrent.atomic.AtomicInteger();
        var omitHeadForUnknown = new java.util.concurrent.atomic.AtomicBoolean(false);
        byte[] forty = Arrays.copyOf(REMOTE_BYTES, 40);
        when(s3Client.headObject(any(software.amazon.awssdk.services.s3.model.HeadObjectRequest.class))).thenAnswer(inv -> {
            String key = inv.getArgument(0, software.amazon.awssdk.services.s3.model.HeadObjectRequest.class).key();
            if (key.endsWith("unknown.txt") && omitHeadForUnknown.get()) {
                throw software.amazon.awssdk.core.exception.SdkClientException.create("head unsupported");
            }
            long len = key.startsWith("p") ? forty.length : REMOTE_BYTES.length;
            return software.amazon.awssdk.services.s3.model.HeadObjectResponse.builder()
                    .contentLength(len).eTag("\"etag-" + key + "\"").build();
        });
        var parallelLatch = new java.util.concurrent.CountDownLatch(2);
        var chunk1Read = new java.util.concurrent.CountDownLatch(1);
        var allowChunk2 = new java.util.concurrent.CountDownLatch(1);
        when(s3Client.getObject(any(software.amazon.awssdk.services.s3.model.GetObjectRequest.class))).thenAnswer(inv -> {
            String key = inv.getArgument(0, software.amazon.awssdk.services.s3.model.GetObjectRequest.class).key();
            getCalls.incrementAndGet();
            if (key.startsWith("p")) {
                parallelLatch.countDown();
                if (!parallelLatch.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    throw new AssertionError("S3 两件未真正并行进入 getObject");
                return new software.amazon.awssdk.core.ResponseInputStream<>(
                        software.amazon.awssdk.services.s3.model.GetObjectResponse.builder().contentLength((long) forty.length).build(),
                        new java.io.ByteArrayInputStream(forty));
            }
            if (key.endsWith("cancel.txt")) {
                var twoChunk = new java.io.InputStream() {
                    int step = 0;
                    @Override public int read() { throw new UnsupportedOperationException(); }
                    @Override public int read(byte[] b, int off, int len) {
                        if (step == 0) {
                            step = 1;
                            System.arraycopy(REMOTE_BYTES, 0, b, off, 30);
                            chunk1Read.countDown();
                            return 30;
                        }
                        if (step == 1) {
                            step = 2;
                            try { allowChunk2.await(10, java.util.concurrent.TimeUnit.SECONDS); }
                            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                            System.arraycopy(REMOTE_BYTES, 30, b, off, 30);
                            return 30;
                        }
                        return -1;
                    }
                };
                return new software.amazon.awssdk.core.ResponseInputStream<>(
                        software.amazon.awssdk.services.s3.model.GetObjectResponse.builder().build(), twoChunk);
            }
            var respBuilder = software.amazon.awssdk.services.s3.model.GetObjectResponse.builder();
            if (!key.endsWith("unknown.txt")) respBuilder.contentLength((long) REMOTE_BYTES.length);
            return new software.amazon.awssdk.core.ResponseInputStream<>(
                    respBuilder.build(), new java.io.ByteArrayInputStream(REMOTE_BYTES));
        });

        try (var scheduler = new com.unifiedmedia.cms.pipeline.schedule.ThreeQueueWorkScheduler(emptyGates, 3, 9, BUDGET)) {
            // 1) A 持有 60B，B 大小未知（无 HEAD、GET 无 contentLength）与扫描报 20B（实际 60B）均在写入前拒绝，实测峰值 ≤100（60B）。
            var accA = new AtomicLong(0);
            assertTrue(scheduler.tryAccountStaging(60)); accA.set(60);
            var peak = new AtomicLong(0);
            try (var capA = snapshot.capture(
                    VfsFile.builder().storageNodeId(nodeId).providerType("S3").remotePath("a.txt").fileName("a.txt").format(MediaFormat.TXT).size(60L).build(),
                    () -> {}, target -> { long c = accA.get(); if (target <= c) return true; if (!scheduler.tryAccountStaging(target - c)) return false; accA.set(target); return true; },
                    p -> {}, scheduler.stagingBudgetBytes())) {
                peak.accumulateAndGet(stagingBytes(), Math::max);
                assertEquals(60L, stagingBytes());
                assertEquals(1, stagingFiles());

                omitHeadForUnknown.set(true);
                var accB1 = new AtomicLong(0);
                assertThrows(BookSourceSnapshot.StagingBudgetRefused.class, () -> snapshot.capture(
                        VfsFile.builder().storageNodeId(nodeId).providerType("S3").remotePath("unknown.txt").fileName("unknown.txt").format(MediaFormat.TXT).build(),
                        () -> {}, target -> {
                            try { peak.accumulateAndGet(stagingBytes(), Math::max); } catch (Exception e) { throw new RuntimeException(e); }
                            long c = accB1.get(); if (target <= c) return true; if (!scheduler.tryAccountStaging(target - c)) return false; accB1.set(target); return true;
                        }, p -> {}, scheduler.stagingBudgetBytes()));
                peak.accumulateAndGet(stagingBytes(), Math::max);
                assertTrue(peak.get() <= BUDGET, "S3 大小未知时实测占盘峰值不得超预算 100，实测=" + peak.get());

                int getsBeforeUnder = getCalls.get();
                var accB2 = new AtomicLong(20);
                assertTrue(scheduler.tryAccountStaging(20));
                assertThrows(BookSourceSnapshot.StagingBudgetRefused.class, () -> snapshot.capture(
                        VfsFile.builder().storageNodeId(nodeId).providerType("S3").remotePath("under.txt").fileName("under.txt").format(MediaFormat.TXT).size(20L).build(),
                        () -> {}, target -> {
                            try { peak.accumulateAndGet(stagingBytes(), Math::max); } catch (Exception e) { throw new RuntimeException(e); }
                            long c = accB2.get(); if (target <= c) return true; if (!scheduler.tryAccountStaging(target - c)) return false; accB2.set(target); return true;
                        }, p -> {}, scheduler.stagingBudgetBytes()));
                assertEquals(getsBeforeUnder, getCalls.get(), "HEAD 已知 60B 无法取得共享额度时零 GET");
                scheduler.releaseStaging(accB2.get());
                peak.accumulateAndGet(stagingBytes(), Math::max);
                assertEquals(60L, peak.get(), "A 持 60B 期间全程峰值恰 60B");
            }
            scheduler.releaseStaging(accA.get());
            assertEquals(0L, stagingBytes());

            // 2) 两件 40B S3 对象并行下载（门闩同步重叠），合计峰值 80B ≤ 100B，一件一份。
            var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                var accP1 = new AtomicLong(0); var accP2 = new AtomicLong(0);
                var f1 = pool.submit(() -> snapshot.capture(
                        VfsFile.builder().storageNodeId(nodeId).providerType("S3").remotePath("p1.txt").fileName("p1.txt").format(MediaFormat.TXT).build(),
                        () -> {}, t -> { long c = accP1.get(); if (t <= c) return true; if (!scheduler.tryAccountStaging(t - c)) return false; accP1.set(t); return true; },
                        p -> {}, scheduler.stagingBudgetBytes()));
                var f2 = pool.submit(() -> snapshot.capture(
                        VfsFile.builder().storageNodeId(nodeId).providerType("S3").remotePath("p2.txt").fileName("p2.txt").format(MediaFormat.TXT).build(),
                        () -> {}, t -> { long c = accP2.get(); if (t <= c) return true; if (!scheduler.tryAccountStaging(t - c)) return false; accP2.set(t); return true; },
                        p -> {}, scheduler.stagingBudgetBytes()));
                try (var c1 = f1.get(15, java.util.concurrent.TimeUnit.SECONDS);
                     var c2 = f2.get(15, java.util.concurrent.TimeUnit.SECONDS)) {
                    assertEquals(0, parallelLatch.getCount(), "两件 S3 必须真正并行");
                    assertEquals(80L, stagingBytes(), "两件并行合计 80B ≤ 100B");
                    assertEquals(2, stagingFiles(), "一件一份，零缓存底本");
                } finally {
                    scheduler.releaseStaging(accP1.get());
                    scheduler.releaseStaging(accP2.get());
                }
            } finally { pool.shutdownNow(); }
            assertEquals(0L, stagingBytes());

            // 3) 部分写入（30B）后取消 → 清理干净、零欠账、额度归还。
            omitHeadForUnknown.set(false);
            when(s3Client.headObject(argThat((software.amazon.awssdk.services.s3.model.HeadObjectRequest r) -> r != null && r.key().endsWith("cancel.txt"))))
                    .thenThrow(software.amazon.awssdk.core.exception.SdkClientException.create("no head"));
            var cancelFlag = new java.util.concurrent.atomic.AtomicBoolean(false);
            var accCancel = new AtomicLong(0);
            var cancelDebt = new ArrayList<Path>();
            var exec = java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                var task = exec.submit(() -> snapshot.capture(
                        VfsFile.builder().storageNodeId(nodeId).providerType("S3").remotePath("cancel.txt").fileName("cancel.txt").format(MediaFormat.TXT).build(),
                        () -> { if (cancelFlag.get()) throw new java.util.concurrent.CancellationException("S3 部分写入取消"); },
                        t -> { long c = accCancel.get(); if (t <= c) return true; if (!scheduler.tryAccountStaging(t - c)) return false; accCancel.set(t); return true; },
                        cancelDebt::add, scheduler.stagingBudgetBytes()));
                assertTrue(chunk1Read.await(10, java.util.concurrent.TimeUnit.SECONDS));
                long dl = System.currentTimeMillis() + 5_000;
                while (accCancel.get() < 30 && System.currentTimeMillis() < dl) Thread.sleep(10);
                assertEquals(30L, accCancel.get());
                cancelFlag.set(true);
                allowChunk2.countDown();
                var ex = assertThrows(java.util.concurrent.ExecutionException.class, () -> task.get(10, java.util.concurrent.TimeUnit.SECONDS));
                assertInstanceOf(java.util.concurrent.CancellationException.class, ex.getCause());
                assertTrue(cancelDebt.isEmpty());
                assertEquals(0L, stagingBytes());
                scheduler.releaseStaging(accCancel.get());
            } finally { exec.shutdownNow(); }

            // 4) 删除失败保留 60B 欠账，重试成功恰归还一次。
            var taskId = UUID.randomUUID(); var runId = UUID.randomUUID(); var worker = UUID.randomUUID();
            var state = mock(BookTaskExecutionStore.class);
            when(state.begin(any(), any(), any())).thenReturn(Optional.of(new BookTaskExecutionStore.Lease(runId, taskId, worker)));
            var cancelGuard = mock(com.unifiedmedia.cms.pipeline.run.PipelineCancellationGuard.class);
            var bookExec = new BookTaskExecution(
                    state, snapshot, mock(BookTaskContentWorkflow.class), mock(BookTaskPublicationWorkflow.class),
                    wrappedTemp, cancelGuard,
                    mock(com.unifiedmedia.cms.repository.PipelineSourceArbitrationRepository.class),
                    mock(com.unifiedmedia.cms.repository.PipelineMetadataDecisionRepository.class),
                    mock(com.unifiedmedia.cms.service.AssetDecisionService.class),
                    mock(BookExecutionCancellation.class), mock(com.unifiedmedia.cms.content.BookInputReuseService.class),
                    mock(com.unifiedmedia.cms.library.service.LibraryPublicationIndexer.class),
                    mock(BookOriginalPublication.class, RETURNS_DEEP_STUBS),
                    mock(com.unifiedmedia.cms.library.service.PortableOutputService.class),
                    scheduler);
            var plan = mock(BookRunConfiguration.Plan.class, RETURNS_DEEP_STUBS);
            when(plan.analysis()).thenReturn(new BookRunConfiguration.Analysis(false, false));
            when(plan.publication().sourceAction()).thenReturn(SourceFileAction.NONE);
            when(plan.publication().outputStorageNode()).thenReturn(null);
            lastCreatedStaging.set(null);
            doAnswer(inv -> {
                Path p = lastCreatedStaging.get();
                if (p != null && Files.isRegularFile(p) && Files.size(p) >= 60)
                    throw new java.util.concurrent.CancellationException("S3 落盘后取消");
                return null;
            }).when(cancelGuard).throwIfCancellationRequested(runId);
            sabotageNextRelease.set(true);
            var res = bookExec.execute(runId, worker, plan,
                    VfsFile.builder().storageNodeId(nodeId).providerType("S3").remotePath("debt.txt").fileName("debt.txt").format(MediaFormat.TXT).build());
            assertEquals("FAILED", res.status());
            assertNotNull(sabotagedPath.get());
            assertEquals(0, bookExec.retryStagingCleanupDebt());
            var accBlocked = new AtomicLong(0);
            assertThrows(BookSourceSnapshot.StagingBudgetRefused.class, () -> snapshot.capture(
                    VfsFile.builder().storageNodeId(nodeId).providerType("S3").remotePath("next.txt").fileName("next.txt").format(MediaFormat.TXT).build(),
                    () -> {}, t -> { long c = accBlocked.get(); if (t <= c) return true; if (!scheduler.tryAccountStaging(t - c)) return false; accBlocked.set(t); return true; },
                    p -> {}, scheduler.stagingBudgetBytes()));
            var broken = sabotagedPath.get();
            try (var walk = Files.walk(broken)) { for (var p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
            Files.write(broken, REMOTE_BYTES);
            assertEquals(1, bookExec.retryStagingCleanupDebt(), "修复后欠账重试恰归还一次");
            assertEquals(0, bookExec.retryStagingCleanupDebt(), "重复重试不再归还");
            verifyNoInteractions(fileCache);
        }
    }
}
