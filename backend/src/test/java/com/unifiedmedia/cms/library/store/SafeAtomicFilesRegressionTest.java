package com.unifiedmedia.cms.library.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 返工 S2 回归：安全原子写。
 * 审查反例：写入与原子移动放在同一个 catch 里，磁盘配额/中断造成短写（65536 尝试仅 1024 落盘）时，
 * 残文件会替换旧正式文件且接口返回成功。本类用可注入 ByteSink/Mover 复现短写与移动失败，
 * 证明：短写必须报错、旧文件原样保留、临时残文件被清理、绝不返回成功。
 */
class SafeAtomicFilesRegressionTest {

    @TempDir
    Path temp;

    @Test
    void shortWriteKeepsOldFileAndThrowsInsteadOfReportingSuccess() throws Exception {
        // 审查反例口径：期望写入 65536 字节，故障 sink 只落 1024 字节。
        byte[] intended = new byte[65536];
        for (int i = 0; i < intended.length; i++) intended[i] = (byte) (i % 251);
        byte[] oldContent = "旧正式文件内容，必须原样保留".getBytes(StandardCharsets.UTF_8);

        Path target = temp.resolve("formal").resolve("manifest.json");
        Files.createDirectories(target.getParent());
        Files.write(target, oldContent);

        SafeAtomicFiles.ByteSink shortSink = (tmp, content) ->
                Files.write(tmp, java.util.Arrays.copyOfRange(content, 0, 1024));
        AtomicInteger moveCalls = new AtomicInteger();
        SafeAtomicFiles.Mover failingOnAnyMove = (tmp, t, atomic) -> {
            moveCalls.incrementAndGet();
            throw new IOException("不应执行移动：短写必须先被完整性校验拦截");
        };

        assertThatThrownBy(() -> SafeAtomicFiles.writeAtomic(target, intended, shortSink, failingOnAnyMove))
                .isInstanceOf(java.io.UncheckedIOException.class)
                .hasMessageContaining("资料安全写入失败");

        // 旧正式文件字节级保留，绝不被 1024 字节残文件替换。
        assertThat(Files.readAllBytes(target)).isEqualTo(oldContent);
        // 完整性校验失败后不得尝试移动。
        assertThat(moveCalls.get()).isZero();
        // 临时残文件已清理，目录中只剩正式文件。
        try (var stream = Files.list(target.getParent())) {
            assertThat(stream.filter(p -> p.getFileName().toString().startsWith(".umc-safe-")).toList()).isEmpty();
        }
    }

    @Test
    void moverFailureAlsoKeepsOldFileAndDropsTemp() throws Exception {
        byte[] intended = "新的完整内容，长度确定".getBytes(StandardCharsets.UTF_8);
        byte[] oldContent = "不可丢失的旧内容".getBytes(StandardCharsets.UTF_8);
        Path target = temp.resolve("a").resolve("m.json");
        Files.createDirectories(target.getParent());
        Files.write(target, oldContent);

        SafeAtomicFiles.Mover brokenMover = (tmp, t, atomic) -> {
            throw new IOException("模拟原子移动失败");
        };
        assertThatThrownBy(() -> SafeAtomicFiles.writeAtomic(target, intended, SafeAtomicFiles.DEFAULT_SINK, brokenMover))
                .isInstanceOf(java.io.UncheckedIOException.class);
        assertThat(Files.readAllBytes(target)).isEqualTo(oldContent);
        try (var stream = Files.list(target.getParent())) {
            assertThat(stream.filter(p -> p.getFileName().toString().startsWith(".umc-safe-")).toList()).isEmpty();
        }
    }

    @Test
    void happyPathReplacesOldFileWithVerifiedContent() {
        byte[] intended = "校验通过后的完整新内容".getBytes(StandardCharsets.UTF_8);
        Path target = temp.resolve("b").resolve("ok.json");
        SafeAtomicFiles.writeAtomic(target, intended);
        assertThat(target).exists();
        assertThat(target).hasBinaryContent(intended);
    }

    @Test
    void onlyAtomicMoveNotSupportedFallsBackToNonAtomicMove() throws Exception {
        byte[] intended = "降级移动内容".getBytes(StandardCharsets.UTF_8);
        Path target = temp.resolve("c").resolve("fallback.json");
        AtomicInteger atomicCalls = new AtomicInteger();
        AtomicInteger plainCalls = new AtomicInteger();
        SafeAtomicFiles.Mover selectiveMover = (tmp, t, atomic) -> {
            if (atomic) {
                atomicCalls.incrementAndGet();
                throw new java.nio.file.AtomicMoveNotSupportedException(tmp.toString(), t.toString(), "simulated");
            }
            plainCalls.incrementAndGet();
            Files.move(tmp, t, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        };
        SafeAtomicFiles.writeAtomic(target, intended, SafeAtomicFiles.DEFAULT_SINK, selectiveMover);
        assertThat(atomicCalls.get()).isOne();
        assertThat(plainCalls.get()).isOne();
        assertThat(target).hasBinaryContent(intended);
    }
}
