package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** Pins the bytes for one fixed task without lending a mutable original to plugins. */
@Service
@lombok.extern.slf4j.Slf4j
public final class BookSourceSnapshot {
    private final TemporaryFileService temporary;
    private final StorageNodeRepository storage;
    private final StorageAdapterRegistry adapters;
    public BookSourceSnapshot(TemporaryFileService temporary,StorageNodeRepository storage,StorageAdapterRegistry adapters) {
        this.temporary=temporary;this.storage=storage;this.adapters=adapters;
    }
    public final class Captured implements AutoCloseable {
        private final VfsFile file;
        private Captured(VfsFile file) { this.file=file; }
        public VfsFile file() { return file; }
        /** FIX-01 复核三轮：清理成败上报——调用方凭此决定暂存额度是否归还
         *  （清理失败仍归还即把实占盘的副本排除在预算外）。close() 保持
         *  AutoCloseable 语义（成败只记日志），有额度决策者用本方法。 */
        public boolean releaseFully() { return release(Path.of(file.getLocalPath())); }
        @Override public void close() { releaseFully(); }
        @Override public String toString() { return "CapturedBookInput"; }
    }
    /**
     * 暂存副本写入前的真实字节预算核对拒绝（FIX-01 复核二轮）：实际大小超出
     * 可用预算时副本尚未落盘——调用方（BookTaskExecution）凭本异常把该件收敛
     * FAILED 并按已计入额归还，兄弟件的预算不受影响。
     */
    public static final class StagingBudgetRefused extends RuntimeException {
        public StagingBudgetRefused(long bytes) {
            super("文件实际大小 "+bytes+" 字节使整理暂存计入超出预算上限，"
                    +"该文件已跳过，其余文件继续；上调 cms.schedule.staging-budget-bytes 后可重试本文件");
        }
        /** 受限整件下载的权威拒绝（FIX-01 复核五轮组4）：适配器按权威大小预检
         *  拒绝，安全明细含真实字节与预算上限（写入前零落盘）。 */
        public StagingBudgetRefused(String safeDetail) { super(safeDetail); }
    }
    public Captured capture(VfsFile source,Runnable cancellation) throws Exception {
        return capture(source,cancellation,null);
    }
    /**
     * 固化输入字节。{@code copyBudget} 为受控路径的真实字节核对（复核二轮反例：
     * 修前只对大小未知件在副本写完后核验——扫描后增长的已知件从未复验、
     * 未知件先落盘再判超）。
     *
     * <p>受控路径（FIX-01 复核三轮 4b 审计）：
     * <ul>
     *   <li>本地来源：暂存副本落盘<b>之前</b>按真实属性核预算，不足即拒绝、
     *       副本零落盘。</li>
     *   <li>远端已知大小：下载<b>之前</b>按扫描值核预算，不足即拒绝——缓存底本
     *       与借出副本都不落盘。</li>
     *   <li>远端大小未知：整件下载接口（downloadToSandbox）无法先询后取——
     *       「缓存底本＋借出副本」两份先行落盘（受文件缓存容量约束、
     *       <b>不受整理暂存预算约束</b>——这是记录在案的残留不受控时刻，
     *       进程峰值以未知件真实大小为上界）；随后按实际字节核预算，
     *       超出即拒绝并释放副本。下一步：适配器补「预检大小」接口后
     *       未知件同样先核后下。</li>
     * </ul>
     * 远端<b>受管</b>借出副本直接充当固化字节（复核三轮）：修前在下载副本之外
     * 再复制第三份暂存副本属重复写盘；修后零额外写，归还语义不变
     * （captured.close 仍走既有 releaseFile）。仅当 {@code temporary.isRegistered}
     * 确认副本在临时服务登记（115／WebDAV 缓存借出、无缓存时的暂存下载）；
     * 零拷贝解析（本地适配器返回来源本体）不在登记之列——固化它即向插件出借
     * 可变原件（反例见 {@code zeroCopyResolveNeverPinsTheOriginal}），
     * 须另建受控暂存副本且绝不释放来源本体。
     */
    public Captured capture(VfsFile source,Runnable cancellation,java.util.function.LongPredicate copyBudget) throws Exception {
        return capture(source,cancellation,copyBudget,null);
    }

    /**
     * {@inheritDoc}
     *
     * <p>FIX-01 复核四轮 2a：失败收口的清理若未完全成功（副本仍实占盘），经
     * {@code cleanupDebtSink} 上报副本路径——调用方据此保留暂存额度待清理重试，
     * 不得照常归还把实占盘副本排除在预算外（反例见
     * {@code captureFailureCleanupDebtHoldsQuotaUntilRetryReturnsItExactlyOnce}）。
     * 与链尾清理失败（captured.close）同一欠账规则。
     */
    public Captured capture(VfsFile source,Runnable cancellation,java.util.function.LongPredicate copyBudget,
            java.util.function.Consumer<Path> cleanupDebtSink) throws Exception {
        return capture(source,cancellation,copyBudget,cleanupDebtSink,-1L);
    }

    /**
     * FIX-01 复核五轮组4（远端暂存受限写入）：{@code exclusiveMaxBytes >= 0} 时
     * 远端输入走 {@link StorageAdapter#downloadExclusive}——写入前按权威大小预检
     * （已知大小、大小未知、扫描值偏小三例同源拒绝）、恰一份登记暂存文件落盘
     * （不经「缓存底本＋借出副本」两份重叠，60 字节件实测峰值即 60 而非 120）、
     * 失败（含部分写入）即清理，清理未完全成功经 {@code cleanupDebtSink} 登记欠账。
     * {@code -1} 为旧无界路径（{@code downloadToSandbox}），供未迁移调用方。
     */
    public Captured capture(VfsFile source,Runnable cancellation,java.util.function.LongPredicate copyBudget,
            java.util.function.Consumer<Path> cleanupDebtSink,long exclusiveMaxBytes) throws Exception {
        Objects.requireNonNull(source);Objects.requireNonNull(cancellation).run();
        if(source.isDirectory()||source.getStorageNodeId()==null||source.getRemotePath()==null||source.getFormat()==null)
            throw new IllegalArgumentException("图书输入缺少文件身份");
        Path original;
        boolean downloaded=source.getLocalPath()==null||source.getLocalPath().isBlank();
        Path copy=null;
        if(downloaded) {
            var node=storage.findById(source.getStorageNodeId()).orElseThrow(()->new IllegalStateException("来源存储不存在"));
            if(Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalStateException("来源存储正在维护");
            // 已知大小的远端输入先按扫描值核对再整件下载：预算不够时不落任何副本。
            if(copyBudget!=null&&source.getSize()!=null&&!copyBudget.test(source.getSize()))
                throw new StagingBudgetRefused(source.getSize());
            original=exclusiveMaxBytes>=0
                    ?exclusiveDownload(node,source,copyBudget,exclusiveMaxBytes,cleanupDebtSink,cancellation)
                    :adapters.getAdapter(node.getProviderType()).downloadToSandbox(node,source,"book-input-"+UUID.randomUUID());
            // FIX-01 复核三轮 4b：受管借出副本（115／WebDAV 缓存借出、无缓存时的
            // 暂存下载）即固化字节——不再复制第三份暂存副本（修前下载副本→复制
            // →读取属重复写盘），captured.close 走既有 releaseFile 归还。
            // 零拷贝解析（本地适配器返回来源本体）不在临时服务登记——把来源本体
            // 当副本固化会向插件出借可变原件且清理沦为对原件的空放：仍走下方
            // 受控暂存副本分支，来源本体不属于临时服务、绝不释放。
            if(temporary.isRegistered(original)) copy=original;
        } else original=Path.of(source.getLocalPath());
        try {
            cancellation.run();
            var before=Files.readAttributes(original,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(!before.isRegularFile())throw new IOException("来源不是可读取的普通文件");
            if(copyBudget!=null&&!copyBudget.test(before.size()))
                throw new StagingBudgetRefused(before.size());
            var digest=java.security.MessageDigest.getInstance("SHA-256");
            long bytes=0;
            if(copy==null) {
                // 本地来源或零拷贝解析：受控副本在此落盘（预算已核）。
                copy=temporary.createStagingFile();
                try(var in=Files.newInputStream(original,LinkOption.NOFOLLOW_LINKS);var out=Files.newOutputStream(copy)) {
                    byte[] buffer=new byte[64*1024];int count;
                    while((count=in.read(buffer))!=-1) {
                        cancellation.run();bytes+=count;
                        if(bytes>before.size())throw new IOException("来源在读取时发生变化");
                        digest.update(buffer,0,count);
                        out.write(buffer,0,count);
                    }
                }
            } else {
                // 远端借出副本已落盘（固化即它）：只读校验＋哈希，零额外写。
                try(var in=Files.newInputStream(original,LinkOption.NOFOLLOW_LINKS)) {
                    byte[] buffer=new byte[64*1024];int count;
                    while((count=in.read(buffer))!=-1) {
                        cancellation.run();bytes+=count;
                        if(bytes>before.size())throw new IOException("来源在读取时发生变化");
                        digest.update(buffer,0,count);
                    }
                }
            }
            var after=Files.readAttributes(original,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(bytes!=before.size()||!after.isRegularFile()||after.size()!=before.size()
                    ||!after.lastModifiedTime().equals(before.lastModifiedTime())||!Objects.equals(after.fileKey(),before.fileKey()))
                throw new IOException("来源在读取时发生变化");
            cancellation.run();
            var input=VfsFile.builder().storageNodeId(source.getStorageNodeId()).providerType(source.getProviderType())
                    .remotePath(source.getRemotePath()).localPath(copy.toString()).fileName(source.getFileName())
                    .format(source.getFormat()).mimeType(source.getMimeType()).size(bytes)
                    .contentHash(java.util.HexFormat.of().formatHex(digest.digest()))
                    .creationTime(source.getCreationTime()).lastModifiedTime(source.getLastModifiedTime()).build();
            // Hash belongs to these pinned bytes, never an earlier directory scan.
            return new Captured(input);
        } catch(Exception failure) {
            // 失败收口（复核三轮 4b：固化字节所有权移交 Captured——成功路径不再
            // 于本方法内释放借出副本，由 captured.close 走既有 releaseFile 归还；
            // 失败则本地件释放已建副本、远端件释放借出副本，各恰一次）。
            // 复核四轮 2a：清理未完全成功（副本仍实占盘）即经欠账上报器登记——
            // 调用方保留暂存额度待清理重试归还，不得照常随收口归还。
            if(copy!=null&&!release(copy)&&cleanupDebtSink!=null)cleanupDebtSink.accept(copy);
            throw failure;
        }
    }
    /** 受限整件下载（FIX-01 复核六轮组2）：把共享暂存预算的原子预留（{@code copyBudget}）
     *  与单件上限（{@code maxBytes}）合为单一原子预留谓词传入适配器——适配器在落盘前
     *  为实际写入量取得共享额度（已知大小提前预留、未知或变化大小流中继续写前核对），
     *  取不到即抛 FILE_TOO_LARGE 映射为可操作的预算拒绝；清理未完全成功经欠账上报器交回。 */
    private Path exclusiveDownload(com.unifiedmedia.cms.entity.StorageNode node,VfsFile source,
            java.util.function.LongPredicate copyBudget,long maxBytes,
            java.util.function.Consumer<Path> cleanupDebtSink,Runnable cancellation) {
        java.util.function.LongPredicate reserveBytes=required->{
            if(required>maxBytes)return false;
            return copyBudget==null||copyBudget.test(required);
        };
        try {
            return adapters.getAdapter(node.getProviderType()).downloadExclusive(node,source,
                    "book-input-"+UUID.randomUUID(),reserveBytes,cleanupDebtSink,cancellation);
        } catch(com.unifiedmedia.cms.storage.spi.StorageProviderException overBudget) {
            if(overBudget.code()==com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.FILE_TOO_LARGE)
                throw new StagingBudgetRefused(overBudget.getMessage());
            throw overBudget;
        }
    }

    /** @return 清理是否完全成功（false＝删除失败或尚未完全释放，额度不得归还）。 */
    private boolean release(Path file) {
        try {
            if(!temporary.releaseFile(file).complete()) {
                log.warn("整理输入副本尚未完全释放，保留登记供清理重试");
                return false;
            }
            return true;
        }
        catch(RuntimeException failure) {
            log.warn("整理输入副本清理失败，保留登记供清理重试");
            return false;
        }
    }
}
