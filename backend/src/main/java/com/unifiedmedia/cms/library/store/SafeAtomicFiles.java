package com.unifiedmedia.cms.library.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * 资料落盘安全写法（返工 S2）：临时文件完整写入并通过完整性校验后才替换正式文件。
 * 只有捕获 {@link java.nio.file.AtomicMoveNotSupportedException} 才允许降级非原子 move；
 * 其他写入失败必须删除残文件、保留旧正式文件并原样抛错，绝不返回成功。
 */
final class SafeAtomicFiles {

    private SafeAtomicFiles() {}

    @FunctionalInterface
    interface ByteSink {
        void write(Path tmp, byte[] content) throws IOException;
    }

    @FunctionalInterface
    interface Mover {
        void move(Path tmp, Path target, boolean atomic) throws IOException;
    }

    static final ByteSink DEFAULT_SINK = Files::write;

    static final Mover DEFAULT_MOVER = (tmp, target, atomic) -> {
        if (atomic) {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } else {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    };

    static void writeAtomic(Path target, byte[] content) {
        writeAtomic(target, content, DEFAULT_SINK, DEFAULT_MOVER);
    }

    static void writeAtomic(Path target, byte[] content, ByteSink sink, Mover mover) {
        Path tmp = null;
        try {
            Files.createDirectories(target.getParent());
            tmp = Files.createTempFile(target.getParent(), ".umc-safe-", ".tmp");
            sink.write(tmp, content);
            // 完整性硬校验：磁盘配额/中断导致的短写在此暴露，绝不拿残文件替换旧正式文件。
            long landed = Files.size(tmp);
            if (landed != content.length) {
                throw new IOException("临时文件写入不完整：期望 " + content.length + " 字节，实际 " + landed);
            }
            try {
                mover.move(tmp, target, true);
            } catch (java.nio.file.AtomicMoveNotSupportedException atomicUnsupported) {
                // 仅在确证文件系统不支持原子移动时降级；tmp 已通过完整性校验，替换是安全的。
                mover.move(tmp, target, false);
            }
            tmp = null;
        } catch (IOException e) {
            throw new UncheckedIOException("资料安全写入失败: " + target, e);
        } finally {
            if (tmp != null) {
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) {
                    // 残文件清理失败不再掩盖原始错误；正式文件从未被触碰。
                }
            }
        }
    }
}
