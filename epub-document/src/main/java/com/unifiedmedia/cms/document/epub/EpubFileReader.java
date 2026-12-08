package com.unifiedmedia.cms.document.epub;

import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.payload.BookPackageReference;
import com.unifiedmedia.cms.pipeline.payload.ChapterCatalog;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Reads an immutable workspace copy without depending on an execution graph. */
public final class EpubFileReader {
    public record Result(BookDocument document, ChapterCatalog chapters,
                         Map<String, FieldValue> metadata, EpubDocumentCodec.Cover cover) {
        public Result { metadata = Map.copyOf(metadata); }
    }

    /** The caller owns the workspace copy and its lifetime, including failure cleanup. */
    public Result read(Path source, String fileName, String expectedHash, Path snapshot) throws IOException {
        return read(source, fileName, expectedHash, snapshot, false);
    }

    /** Accepts an empty file already allocated and tracked by the workspace owner. */
    public Result readAllocatedWorkspace(Path source, String fileName, String expectedHash, Path snapshot) throws IOException {
        if (Files.isSymbolicLink(snapshot) || !Files.isRegularFile(snapshot) || Files.isSameFile(source, snapshot) || Files.size(snapshot) != 0)
            throw new IOException("EPUB工作副本必须是独立的空白临时文件");
        return read(source, fileName, expectedHash, snapshot, true);
    }

    private Result read(Path source, String fileName, String expectedHash, Path snapshot, boolean allocated) throws IOException {
        Objects.requireNonNull(source);
        Objects.requireNonNull(fileName);
        Objects.requireNonNull(snapshot);
        if (Files.size(source) > EpubDocumentCodec.MAX_PACKAGE_BYTES)
            throw new IOException("EPUB超过图书包大小限制");
        // Never truncate an existing destination, particularly the source itself.
        try (var input = Files.newInputStream(source);
             var output = allocated ? Files.newOutputStream(snapshot, StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                     : Files.newOutputStream(snapshot, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            byte[] buffer = new byte[65536];
            long count = 0;
            int length;
            while ((length = input.read(buffer)) != -1) {
                count += length;
                if (count > EpubDocumentCodec.MAX_PACKAGE_BYTES)
                    throw new IOException("EPUB超过图书包大小限制");
                output.write(buffer, 0, length);
            }
        }
        String hash = DigestUtil.computeContentHash(snapshot);
        if (hash == null || expectedHash != null && !expectedHash.equals(hash))
            throw new IOException("来源内容在读取前已变化，请按新内容重新处理");
        var parsed = EpubDocumentCodec.read(snapshot);
        var reference = new BookPackageReference(hash, Files.size(snapshot), () -> Files.newInputStream(snapshot));
        var document = parsed.document(fileName, reference);
        EpubDocumentCodec.Cover cover = null;
        String mime = parsed.coverMime();
        if (parsed.coverEntry() != null && mime != null && Set.of("image/png", "image/jpeg", "image/gif").contains(mime)) {
            String extension = mime.equals("image/png") ? "png" : mime.equals("image/jpeg") ? "jpg" : "gif";
            cover = new EpubDocumentCodec.Cover(EpubDocumentCodec.readCover(snapshot, parsed.coverEntry()), mime, extension);
        }
        return new Result(document, parsed.chapters(document), parsed.metadata(), cover);
    }
}
