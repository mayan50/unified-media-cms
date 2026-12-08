package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookSourceSnapshotTest {
    @TempDir Path root;
    final TemporaryFileService temporary=mock(TemporaryFileService.class);
    final BookSourceSnapshot snapshot=new BookSourceSnapshot(temporary,mock(StorageNodeRepository.class),mock(StorageAdapterRegistry.class));
    VfsFile source(Path original) { return VfsFile.builder().storageNodeId(UUID.randomUUID()).remotePath(original.toString())
            .localPath(original.toString()).fileName("book.txt").format(MediaFormat.TXT).contentHash("stale").size(999L).build(); }
    @Test void readersReceiveIndependentBytesAndNeverTheOriginal() throws Exception {
        var original=Files.writeString(root.resolve("book.txt"),"原始内容");
        var copy=Files.createFile(root.resolve("copy"));when(temporary.createStagingFile()).thenReturn(copy);
        var input=source(original);
        try(var captured=snapshot.capture(input,()->{})) {
            assertEquals(copy.toString(),captured.file().getLocalPath());
            assertEquals(HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(Files.readAllBytes(original))),captured.file().getContentHash());
            assertEquals(Files.size(original),captured.file().getSize());
            Files.writeString(original,"外部后续修改");assertEquals("原始内容",Files.readString(copy));
            assertEquals(original.toString(),input.getLocalPath());assertEquals("stale",input.getContentHash());
        }
        verify(temporary).releaseFile(copy);verify(temporary,never()).releaseFile(original);
    }
    @Test void cancellationReleasesOnlyOwnedPartialCopy() throws Exception {
        var original=Files.writeString(root.resolve("book.txt"),"原始内容");
        var copy=Files.createFile(root.resolve("copy"));when(temporary.createStagingFile()).thenReturn(copy);
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(CancellationException.class,()->snapshot.capture(source(original),()->{
            if(calls.incrementAndGet()==3)throw new CancellationException();
        }));
        assertEquals("原始内容",Files.readString(original));verify(temporary).releaseFile(copy);
        verify(temporary,never()).releaseFile(original);
    }
    @Test void rejectsSymbolicLinkBeforeCreatingCopy() throws Exception {
        var original=Files.writeString(root.resolve("book.txt"),"内容");
        var link=Files.createSymbolicLink(root.resolve("link"),original);
        assertThrows(java.io.IOException.class,()->snapshot.capture(source(link),()->{}));
        verifyNoInteractions(temporary);
    }

    // FIX-01 复核二轮反例（扫描后增长）：目录快照登记 60 字节、文件实际 101 字节
    // ——预算核验必须看到真实属性而非快照，且发生在副本落盘之前：核验拒绝时
    // createStagingFile 零调用（修前已知大小件从不复验、副本先落盘为红）。
    @Test void budgetRefusalSeesActualBytesBeforeAnyStagingCopy() throws Exception {
        var original=Files.writeString(root.resolve("book.txt"),"六".repeat(60)); // 180 字节实际
        var seen=new java.util.ArrayList<Long>();
        var refused=assertThrows(BookSourceSnapshot.StagingBudgetRefused.class,
                ()->snapshot.capture(source(original),()->{},actual->{seen.add(actual);return false;}));
        assertTrue(refused.getMessage().contains("文件实际大小 180 字节"));
        assertEquals(List.of(180L),seen,"核验只看真实属性，拒绝即止（不重试不落盘）");
        verify(temporary,never()).createStagingFile();
        verify(temporary,never()).releaseFile(any());
    }

    // 核验通过则照常固化：副本字节与真实大小一致，核验值即真实属性值。
    @Test void budgetApprovalCopiesActualBytesUnchanged() throws Exception {
        var original=Files.writeString(root.resolve("book.txt"),"六".repeat(30)); // 实际 90 字节（30×3）
        var copy=Files.createFile(root.resolve("copy"));when(temporary.createStagingFile()).thenReturn(copy);
        var seen=new java.util.ArrayList<Long>();
        try(var ignored=snapshot.capture(source(original),()->{},seen::add)) {
            assertEquals(List.of(90L),seen);
            assertEquals(90L,Files.size(copy));
        }
        verify(temporary).releaseFile(copy);
    }

    // 写到一半取消：核验已通过、副本流式中途取消——部分副本即取即还，
    // 原件与预算语义都不受影响（核验只发生一次）。
    @Test void midStreamCancellationReleasesPartialCopyAfterBudgetApproval() throws Exception {
        var original=Files.writeString(root.resolve("book.txt"),"六".repeat(30));
        var copy=Files.createFile(root.resolve("copy"));when(temporary.createStagingFile()).thenReturn(copy);
        var seen=new java.util.ArrayList<Long>();
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(CancellationException.class,()->snapshot.capture(source(original),()->{
            if(calls.incrementAndGet()==4)throw new CancellationException();
        },seen::add));
        assertEquals(List.of(90L),seen,"预算核验先于流式读取且只核一次");
        assertEquals("六".repeat(30),Files.readString(original));
        verify(temporary).releaseFile(copy);
    }

    // 清理失败：releaseFile 抛错不得外溢打断收口方（登记保留供清理重试的
    // 既有语义），capture 自身照常返回固化结果。
    @Test void cleanupFailureDoesNotBreakCaptureConvergence() throws Exception {
        var original=Files.writeString(root.resolve("book.txt"),"六".repeat(30));
        var copy=Files.createFile(root.resolve("copy"));when(temporary.createStagingFile()).thenReturn(copy);
        when(temporary.releaseFile(any())).thenThrow(new IllegalStateException("fixture: 清理登记故障"));
        var captured=snapshot.capture(source(original),()->{},actual->true);
        assertDoesNotThrow(captured::close);
    }

    // FIX-01 复核四轮 2a：capture 失败（Captured 返回前）且副本清理未完全
    // 成功（releaseFile incomplete）——副本路径必须经欠账上报器交回（调用方
    // 据此保留暂存额度待清理重试），原始取消异常原样上抛；清理完全成功或
    // 未建副本时不上报欠账。
    @Test void captureCleanupDebtReportedOnlyWhenReleaseIncomplete() throws Exception {
        var original=Files.writeString(root.resolve("book.txt"),"六".repeat(30));
        var copy=Files.createFile(root.resolve("copy"));when(temporary.createStagingFile()).thenReturn(copy);
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var debts=new java.util.ArrayList<Path>();
        when(temporary.releaseFile(copy))
                .thenReturn(new com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.CleanupResult(0,1,0));
        assertThrows(CancellationException.class,()->snapshot.capture(source(original),()->{
            if(calls.incrementAndGet()==4)throw new CancellationException();
        },actual->true,debts::add));
        assertEquals(List.of(copy),debts,"清理未完全成功：副本路径必须交回欠账上报器（修前忽略 release 结果即红）");
        verify(temporary).releaseFile(copy);
        // 对照：清理完全成功（deleted=1, failed=0）时不产生欠账。
        var original2=Files.writeString(root.resolve("book2.txt"),"六".repeat(30));
        var copy2=Files.createFile(root.resolve("copy2"));when(temporary.createStagingFile()).thenReturn(copy2);
        when(temporary.releaseFile(copy2))
                .thenReturn(new com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.CleanupResult(1,0,0));
        var calls2=new java.util.concurrent.atomic.AtomicInteger();
        var debts2=new java.util.ArrayList<Path>();
        assertThrows(CancellationException.class,()->snapshot.capture(source(original2),()->{
            if(calls2.incrementAndGet()==4)throw new CancellationException();
        },actual->true,debts2::add));
        assertEquals(List.of(),debts2,"清理完全成功：不产生欠账");
    }

    // 远端已知大小超预算：整件下载接口在下载前先按已知值核对——不触发任何
    // 适配器取数（缓存底本／借出副本零落盘）；大小未知的整件下载副本仍是
    // 记录在案的残留路径（受文件缓存容量而非本预算约束）。
    @Test void knownSizeRemoteOverBudgetRefusedBeforeDownload() throws Exception {
        var storage=mock(com.unifiedmedia.cms.repository.StorageNodeRepository.class);
        var adapters=mock(com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry.class);
        var remote=new BookSourceSnapshot(temporary,storage,adapters);
        var nodeId=UUID.randomUUID();
        var node=mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node.getIsMaintaining()).thenReturn(false);
        when(node.getProviderType()).thenReturn("CLOUD115");
        when(storage.findById(nodeId)).thenReturn(java.util.Optional.of(node));
        var input=VfsFile.builder().storageNodeId(nodeId).remotePath("book.txt")
                .fileName("book.txt").format(MediaFormat.TXT).size(101L).build(); // localPath 空 → 走下载
        var refused=assertThrows(BookSourceSnapshot.StagingBudgetRefused.class,
                ()->remote.capture(input,()->{},actual->false));
        assertTrue(refused.getMessage().contains("文件实际大小 101 字节"));
        verify(adapters,never()).getAdapter(any());
        verify(temporary,never()).createStagingFile();
    }

    // FIX-01 复核三轮 4b（远端副本审计）：远端借出副本直接充当固化字节——
    // 修前在下载副本之外再复制第三份暂存副本（重复写盘为红）；修后零额外写，
    // 固化路径即借出副本，close 走既有 releaseFile 归还，哈希取固化字节。
    @Test void remoteBorrowedCopyPinnedDirectlyWithoutThirdCopy() throws Exception {
        var storage=mock(com.unifiedmedia.cms.repository.StorageNodeRepository.class);
        var adapters=mock(com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry.class);
        var remote=new BookSourceSnapshot(temporary,storage,adapters);
        var nodeId=UUID.randomUUID();
        var node=mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node.getIsMaintaining()).thenReturn(false);
        when(node.getProviderType()).thenReturn("CLOUD115");
        when(storage.findById(nodeId)).thenReturn(java.util.Optional.of(node));
        var borrowed=Files.writeString(root.resolve("borrowed"),"远端内容");
        var adapter=mock(StorageAdapter.class);
        when(adapter.downloadToSandbox(any(),any(),any())).thenReturn(borrowed);
        when(adapters.getAdapter("CLOUD115")).thenReturn(adapter);
        when(temporary.isRegistered(borrowed)).thenReturn(true); // 受管借出：临时服务登记在册
        var input=VfsFile.builder().storageNodeId(nodeId).remotePath("book.txt")
                .fileName("book.txt").format(MediaFormat.TXT).size(12L).build();
        var seen=new java.util.ArrayList<Long>();
        var captured=remote.capture(input,()->{},actual->{seen.add(actual);return true;});
        assertEquals(borrowed.toString(),captured.file().getLocalPath(),
                "固化字节即借出副本，零额外复制（修前复制第三份为红）");
        assertEquals(List.of(12L,12L),seen,"已知值先核（下载前）＋真实字节复验（固化前）");
        assertEquals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(borrowed))),captured.file().getContentHash());
        assertEquals(12L,captured.file().getSize());
        verify(temporary,never()).createStagingFile();
        captured.close();
        verify(temporary).releaseFile(borrowed);
    }

    // FIX-01 复核三轮 4b：大小未知的远端件——整件下载接口无法先询后取：
    // 借出副本先行落盘（记录在案的残留不受控时刻，进程峰值以实际大小为
    // 上界），随后按实际字节核预算：超出即拒绝并释放，零第三份副本。
    @Test void unknownSizeRemoteLandsFirstThenRefusesOnActualBytes() throws Exception {
        var storage=mock(com.unifiedmedia.cms.repository.StorageNodeRepository.class);
        var adapters=mock(com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry.class);
        var remote=new BookSourceSnapshot(temporary,storage,adapters);
        var nodeId=UUID.randomUUID();
        var node=mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node.getIsMaintaining()).thenReturn(false);
        when(node.getProviderType()).thenReturn("CLOUD115");
        when(storage.findById(nodeId)).thenReturn(java.util.Optional.of(node));
        var borrowed=Files.writeString(root.resolve("borrowed"),"六".repeat(60)); // 实际 180 字节
        var adapter=mock(StorageAdapter.class);
        when(adapter.downloadToSandbox(any(),any(),any())).thenReturn(borrowed);
        when(adapters.getAdapter("CLOUD115")).thenReturn(adapter);
        when(temporary.isRegistered(borrowed)).thenReturn(true); // 受管借出：临时服务登记在册
        var input=VfsFile.builder().storageNodeId(nodeId).remotePath("book.txt")
                .fileName("book.txt").format(MediaFormat.TXT).build(); // size 空＝未知
        var refused=assertThrows(BookSourceSnapshot.StagingBudgetRefused.class,
                ()->remote.capture(input,()->{},actual->false));
        assertTrue(refused.getMessage().contains("文件实际大小 180 字节"));
        verify(adapters).getAdapter("CLOUD115");
        verify(temporary,never()).createStagingFile();
        verify(temporary).releaseFile(borrowed);
    }

    // FIX-01 复核三轮 4b 反例（零拷贝解析）：本地适配器 downloadToSandbox 返回
    // 来源本体且不在临时服务登记（isRegistered=false）——修前无条件把返回路径
    // 当固化字节：插件拿到的是可变原件（隔离失守）、清理沦为对原件的空放
    // （releaseFile 未知路径不删除＝额度假归还）。修后另建受控暂存副本，
    // 来源本体绝不固化、绝不释放。
    @Test void zeroCopyResolveNeverPinsTheOriginal() throws Exception {
        var storage=mock(com.unifiedmedia.cms.repository.StorageNodeRepository.class);
        var adapters=mock(com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry.class);
        var remote=new BookSourceSnapshot(temporary,storage,adapters);
        var nodeId=UUID.randomUUID();
        var node=mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node.getIsMaintaining()).thenReturn(false);
        when(node.getProviderType()).thenReturn("LOCAL");
        when(storage.findById(nodeId)).thenReturn(java.util.Optional.of(node));
        var original=Files.writeString(root.resolve("book.txt"),"原始内容"); // 零拷贝解析直接返回来源本体
        var adapter=mock(StorageAdapter.class);
        when(adapter.downloadToSandbox(any(),any(),any())).thenReturn(original);
        when(adapters.getAdapter("LOCAL")).thenReturn(adapter);
        when(temporary.isRegistered(original)).thenReturn(false); // 本地零拷贝：未登记（红先行的修前代码根本不问）
        var copy=Files.createFile(root.resolve("copy"));when(temporary.createStagingFile()).thenReturn(copy);
        var input=VfsFile.builder().storageNodeId(nodeId).remotePath("book.txt")
                .fileName("book.txt").format(MediaFormat.TXT).size(12L).build(); // localPath 空 → 走适配器
        try(var captured=remote.capture(input,()->{},actual->true)) {
            assertEquals(copy.toString(),captured.file().getLocalPath(),
                    "固化字节必须是受控暂存副本——来源本体不得出借给插件（修前直接固化来源为红）");
            Files.writeString(original,"外部后续修改");
            assertEquals("原始内容",Files.readString(copy),"固化字节不受原件后续修改影响");
        }
        verify(temporary).releaseFile(copy);
        verify(temporary,never()).releaseFile(original);
    }

    // ===== FIX-01 复核五轮组4（受限整件下载的映射与转发契约）=====

    // 适配器按权威大小预检拒绝（FILE_TOO_LARGE）→ 上抛可操作的预算拒绝，
    // 安全文案原样保留（真实字节＋预算上限＋上调指引）；不得走无界路径。
    @Test void exclusiveProviderRefusalMapsToActionableBudgetRefusal() throws Exception {
        var storage=mock(com.unifiedmedia.cms.repository.StorageNodeRepository.class);
        var adapters=mock(com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry.class);
        var remote=new BookSourceSnapshot(temporary,storage,adapters);
        var nodeId=UUID.randomUUID();
        var node=mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node.getIsMaintaining()).thenReturn(false);
        when(node.getProviderType()).thenReturn("CLOUD115");
        when(storage.findById(nodeId)).thenReturn(java.util.Optional.of(node));
        var adapter=mock(StorageAdapter.class);
        when(adapter.downloadExclusive(any(),any(),anyString(),any(),any(),any())).thenThrow(
                new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                        com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.FILE_TOO_LARGE,
                        "远端文件 120 字节无法取得整理暂存共享预算，未写入任何副本；上调 cms.schedule.staging-budget-bytes 或等待并发任务释放后可重试本文件"));
        when(adapters.getAdapter("CLOUD115")).thenReturn(adapter);
        var input=VfsFile.builder().storageNodeId(nodeId).remotePath("book.txt")
                .fileName("book.txt").format(MediaFormat.TXT).size(120L).build();
        var refused=assertThrows(BookSourceSnapshot.StagingBudgetRefused.class,
                ()->remote.capture(input,()->{},actual->true,path->{},100L));
        assertTrue(refused.getMessage().contains("120")&&refused.getMessage().contains("未写入任何副本"),
                "适配器安全文案原样映射："+refused.getMessage());
        verify(adapter,never()).downloadToSandbox(any(),any(),anyString());
        verify(temporary,never()).createStagingFile();
    }

    // 欠账上报器原样转发给受限适配器（不得另行包装或丢弃引用——
    // 调用方按路径登记欠账，包装即失联）。
    @Test void exclusiveCleanupDebtSinkForwardedUntouchedToAdapter() throws Exception {
        var storage=mock(com.unifiedmedia.cms.repository.StorageNodeRepository.class);
        var adapters=mock(com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry.class);
        var remote=new BookSourceSnapshot(temporary,storage,adapters);
        var nodeId=UUID.randomUUID();
        var node=mock(com.unifiedmedia.cms.entity.StorageNode.class);
        when(node.getIsMaintaining()).thenReturn(false);
        when(node.getProviderType()).thenReturn("CLOUD115");
        when(storage.findById(nodeId)).thenReturn(java.util.Optional.of(node));
        var borrowed=Files.writeString(root.resolve("borrowed"),"远端受限内容");
        var adapter=mock(StorageAdapter.class);
        var seenSink=new java.util.ArrayList<java.util.function.Consumer<Path>>();
        when(adapter.downloadExclusive(any(),any(),anyString(),any(),any(),any())).thenAnswer(invocation->{
            seenSink.add(invocation.getArgument(4));
            return borrowed;
        });
        when(adapters.getAdapter("CLOUD115")).thenReturn(adapter);
        when(temporary.isRegistered(borrowed)).thenReturn(true);
        java.util.function.Consumer<Path> sink=path->{};
        var input=VfsFile.builder().storageNodeId(nodeId).remotePath("book.txt")
                .fileName("book.txt").format(MediaFormat.TXT).size(20L).build();
        try(var captured=remote.capture(input,()->{},actual->true,sink,100L)){
            assertEquals(borrowed.toString(),captured.file().getLocalPath(),"受限副本即固化字节，零第三份");
            assertEquals(1,seenSink.size());
            assertSame(sink,seenSink.get(0),"欠账上报器原引用直达适配器");
        }
        verify(temporary).releaseFile(borrowed);
    }
}
