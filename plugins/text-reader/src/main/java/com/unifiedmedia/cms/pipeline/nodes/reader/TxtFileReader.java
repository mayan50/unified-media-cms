package com.unifiedmedia.cms.pipeline.nodes.reader;

import com.unifiedmedia.cms.organizer.spi.TextDocumentReader;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

/** TXT business implementation; independent of nodes, graph ports and task contexts. */
public final class TxtFileReader implements TextDocumentReader {
    private static final long DEFAULT_MAX_BYTES = 64L * 1024 * 1024;
    private static final long MIN_MAX_BYTES = 1024L * 1024;
    private static final long MAX_MAX_BYTES = 256L * 1024 * 1024;
    /** Actual reader implementation, also callable without any pipeline/graph runtime. */
    @Override
    public Result read(Request request) {
        Path path = request.source();
        long maxBytes = resolveMaxBytes(request.maxDocumentBytes());
        if (!Files.exists(path)) {
            throw new IllegalStateException("输入文件不存在（未下载？）");
        }
        if (!Files.isReadable(path)) {
            throw new IllegalStateException("输入文件不可读");
        }

        // ── 资源边界（三重限制）──
        // 1) VfsFile.size（存在时）：检查-读取间隙外的声明大小
        if (request.declaredSize() != null && request.declaredSize() > maxBytes) {
            throw new IllegalStateException("输入文件超过文档大小上限（声明大小 "
                    + request.declaredSize() + " 字节 > 上限 " + maxBytes + " 字节）");
        }
        // 2) 磁盘实际大小
        long diskSize;
        try {
            diskSize = Files.size(path);
        } catch (IOException | SecurityException e) {
            throw new IllegalStateException("输入文件大小读取失败（IO 错误）");
        }
        if (diskSize > maxBytes) {
            throw new IllegalStateException("输入文件超过文档大小上限（实际 "
                    + diskSize + " 字节 > 上限 " + maxBytes + " 字节）");
        }
        // 3) 有上限流式读取：最多 limit + 1 字节，防止大小检查与读取之间文件被放大
        byte[] bytes = readBounded(path, maxBytes);
        String actualHash = com.unifiedmedia.cms.pipeline.core.DigestUtil.computeBytesHash(bytes);
        if (request.expectedHash() != null && !request.expectedHash().equals(actualHash)) {
            throw new IllegalStateException("来源内容在读取前已变化，请按新内容重新处理");
        }
        TxtEncoding.Decoded decoded = TxtEncoding.decode(bytes, request.textEncoding());
        Charset charset = decoded.charset();
        // 除 BOM 外保持正文逐字符不变；空白规范化属于后续显式文本处理节点的职责。
        String content = decoded.content();
        if (content.isBlank()) {
            // 解码成功但内容为空 → 受控失败（不产出空文档）
            throw new IllegalStateException("TXT 文件内容为空，无法构造文档");
        }

        BookDocument document = BookDocument.of(MediaFormat.TXT, request.fileName(), charset, content);
        // 日志只含统计摘要（BookDocument.toString 已脱敏），绝不含正文
        return new Result(document, actualHash, bytes.length, decoded.issues());
    }

    /** 解析并校验 maxDocumentBytes 配置：非数字/越界受控失败（不静默使用异常值）。 */
    static long resolveMaxBytes(Object raw) {
        if (raw == null || raw instanceof String s && s.isBlank()) {
            return DEFAULT_MAX_BYTES;
        }
        final long value;
        try {
            String numeric = raw instanceof String s ? s.trim()
                    : raw instanceof Number ? raw.toString() : null;
            if (numeric == null) throw new NumberFormatException();
            value = new BigDecimal(numeric).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalStateException("maxDocumentBytes 配置非法（必须为整数字节数）");
        }
        if (value < MIN_MAX_BYTES || value > MAX_MAX_BYTES) {
            throw new IllegalStateException("maxDocumentBytes 配置越界（允许 "
                    + MIN_MAX_BYTES + "–" + MAX_MAX_BYTES + " 字节）");
        }
        return value;
    }

    /**
     * 有上限流式读取：最多 {@code limit + 1} 字节。第 limit+1 个字节只用于检测
     * "文件在大小检查后被放大"，不会进入解码与文档构造；超限立即失败。
     */
    static byte[] readBounded(Path path, long limit) {
        byte[] chunk = new byte[8192];
        long total = 0;
        try (InputStream in = Files.newInputStream(path);
             ByteArrayOutputStream out = new ByteArrayOutputStream(chunk.length)) {
            while (true) {
                int requested = (int) Math.min(chunk.length, limit + 1 - total);
                if (requested <= 0) {
                    throw new IllegalStateException("输入文件超过文档大小上限（读取时超过 " + limit + " 字节）");
                }
                int n = in.read(chunk, 0, requested);
                if (n < 0) break;
                if (n == 0) continue;
                total += n;
                if (total > limit) {
                    throw new IllegalStateException("输入文件超过文档大小上限（读取时超过 " + limit + " 字节）");
                }
                out.write(chunk, 0, n);
            }
            return out.toByteArray();
        } catch (IOException | SecurityException e) {
            throw new IllegalStateException("TXT 读取失败（IO 错误）");
        }
    }

}
