package com.unifiedmedia.cms.content;

import java.io.*;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Text representation only; callers own storage, resource identity and lifetime.
 * Rich document containers can use another representation without changing consumers.
 */
public final class BookContentCodec {
    public enum Encoding { IDENTITY, GZIP }
    public static final int MAX_LOGICAL_BYTES = 256 * 1024 * 1024;
    // Gzip may be slightly larger than incompressible input.
    public static final long MAX_STORED_BYTES = MAX_LOGICAL_BYTES + 1024L * 1024;

    private BookContentCodec() { }

    /** Invalid representation is different from failure to access the storage medium. */
    public static final class InvalidContentException extends IOException {
        InvalidContentException(String message) { super(message); }
    }

    /** Writes without allocating another whole-book UTF-8 byte array. */
    public static long write(Path target, String content, Encoding encoding, long limit) throws IOException {
        try (OutputStream file = Files.newOutputStream(target);
             OutputStream encoded = encoding == Encoding.GZIP ? new GZIPOutputStream(file, 8192) : file;
             LimitedOutput logical = new LimitedOutput(encoded, limit);
             Writer writer = new OutputStreamWriter(logical, StandardCharsets.UTF_8.newEncoder()
                     .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))) {
            for (int offset = 0; offset < content.length(); offset += 8192)
                writer.write(content, offset, Math.min(8192, content.length() - offset));
            writer.flush();
            return logical.count;
        }
    }

    /** Decoded byte limit prevents a small compressed input from expanding without bound. */
    public static String read(Path source, Encoding encoding, long expectedLogicalBytes, long limit) throws IOException {
        try (InputStream file = Files.newInputStream(source);
             InputStream decoded = encoding == Encoding.GZIP ? new GZIPInputStream(file, 8192) : file;
             LimitedInput logical = new LimitedInput(decoded, limit);
             Reader reader = new InputStreamReader(logical, StandardCharsets.UTF_8.newDecoder()
                     .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))) {
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[8192];
            int count;
            while ((count = reader.read(buffer)) != -1) text.append(buffer, 0, count);
            if (expectedLogicalBytes >= 0 && logical.count != expectedLogicalBytes)
                throw new InvalidContentException("正文长度校验失败");
            return text.toString();
        }
    }

    private static final class LimitedOutput extends FilterOutputStream {
        private final long limit;
        private long count;
        LimitedOutput(OutputStream out, long limit) { super(out); this.limit = limit; }
        @Override public void write(int value) throws IOException {
            if (count >= limit) throw new InvalidContentException("正文超过受管内容大小限制");
            out.write(value); count++;
        }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            if (length > limit - count) throw new InvalidContentException("正文超过受管内容大小限制");
            out.write(bytes, offset, length); count += length;
        }
    }

    private static final class LimitedInput extends FilterInputStream {
        private final long limit;
        private long count;
        LimitedInput(InputStream in, long limit) { super(in); this.limit = limit; }
        @Override public int read() throws IOException {
            int value = in.read();
            if (value != -1 && ++count > limit) throw new InvalidContentException("正文超过受管内容大小限制");
            return value;
        }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int n = in.read(bytes, offset, (int)Math.min(length, Math.max(1, limit - count + 1)));
            if (n > 0 && (count += n) > limit) throw new InvalidContentException("正文超过受管内容大小限制");
            return n;
        }
    }
}
