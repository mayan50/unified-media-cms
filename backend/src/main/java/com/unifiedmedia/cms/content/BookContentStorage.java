package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

/** One formal-text I/O boundary. Does not query metadata providers or fall back to input files. */
@Service
public class BookContentStorage {
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    private final BookContentCodec.Encoding writeEncoding;

    public BookContentStorage(StorageAdapterRegistry adapters, TemporaryFileService temporary,
            @Value("${cms.content.compression:gzip}") String compression) {
        this.adapters = adapters;
        this.temporary = temporary;
        this.writeEncoding = switch (compression) {
            case "gzip" -> BookContentCodec.Encoding.GZIP;
            case "none" -> BookContentCodec.Encoding.IDENTITY;
            default -> throw new IllegalArgumentException("正文压缩配置只支持 gzip 或 none");
        };
    }

    public record Prepared(Path path, String encoding, String storedHash, long storedBytes, long logicalBytes) {
        public String suffix() { return "PDF_PACKAGE_V1".equals(encoding)?"document.pdfbook":"EPUB_PACKAGE_V1".equals(encoding)?"document.epub":"GZIP".equals(encoding) ? "document.txt.gz" : "document.txt"; }
        @Override public String toString() { return "PreparedBookContent{content=***}"; }
    }

    public Prepared prepare(BookDocument document) {
        Path path = temporary.createStagingFile();
        try {
            if(document.packageReference()!=null) {
                long maximum=document.sourceFormat()==com.unifiedmedia.cms.pipeline.core.MediaFormat.PDF?com.unifiedmedia.cms.document.pdf.PdfBookPackage.MAX_PACKAGE_BYTES:com.unifiedmedia.cms.document.epub.EpubDocumentCodec.MAX_PACKAGE_BYTES;
                if(document.packageReference().size()>maximum)throw new IllegalStateException("图书包超过大小限制");
                document.packageReference().copyTo(path);
                return new Prepared(path,document.sourceFormat()==com.unifiedmedia.cms.pipeline.core.MediaFormat.PDF?"PDF_PACKAGE_V1":"EPUB_PACKAGE_V1",document.packageReference().contentHash(),Files.size(path),document.packageReference().size());
            }
            long logical = BookContentCodec.write(path, document.content(), writeEncoding, BookContentCodec.MAX_LOGICAL_BYTES);
            String hash=DigestUtil.computeContentHash(path);
            if (hash==null) throw new IllegalStateException("暂存正文无法验证");
            return new Prepared(path, writeEncoding.name(), hash, Files.size(path), logical);
        } catch (Exception failure) {
            temporary.releaseFile(path);
            throw new IllegalStateException("正文编码未完成");
        }
    }

    public void release(Prepared prepared) { temporary.releaseFile(prepared.path()); }

    public String upload(StorageNode node, String root, String address, Prepared prepared, BookDocument expected) {
        address=adapters.getAdapter(node.getProviderType()).publishFromSandbox(node, prepared.path(), address);
        var descriptor = AssetFile.builder().storageNodeId(node.getId()).remotePath(address).resourceRoot(root)
                .contentEncoding(prepared.encoding()).contentHash(prepared.storedHash())
                .fileSize(prepared.storedBytes()).logicalSize(prepared.logicalBytes()).build();
        if (!read(node, descriptor).equals(expected.content()))
            throw new ContentResourceException(ContentResourceException.State.CORRUPT);
        return address;
    }

    public String read(StorageNode node, AssetFile file) {
        Path borrowed = null;
        try {
            if (Boolean.TRUE.equals(node.getIsMaintaining()))
                throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
            requirePresent(node, file);
            borrowed = adapters.getAdapter(node.getProviderType()).downloadToSandbox(node, VfsFile.builder()
                    .storageNodeId(node.getId()).providerType(node.getProviderType()).remotePath(file.getRemotePath())
                    .build(), UUID.randomUUID().toString());
            // A successful acquisition is required before data can be classified as corrupt.
            try {
                long size = Files.size(borrowed);
                if (size > ("PDF_PACKAGE_V1".equals(file.getContentEncoding())?com.unifiedmedia.cms.document.pdf.PdfBookPackage.MAX_PACKAGE_BYTES:"EPUB_PACKAGE_V1".equals(file.getContentEncoding())?com.unifiedmedia.cms.document.epub.EpubDocumentCodec.MAX_PACKAGE_BYTES:BookContentCodec.MAX_STORED_BYTES) || (file.getFileSize() != null && size != file.getFileSize()))
                    throw new ContentResourceException(ContentResourceException.State.CORRUPT);
                String actual=DigestUtil.computeContentHash(borrowed);
                if (actual==null) throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
                if (file.getContentHash()==null || !file.getContentHash().equals(actual))
                    throw new ContentResourceException(ContentResourceException.State.CORRUPT);
                if("EPUB_PACKAGE_V1".equals(file.getContentEncoding())) {
                    try{return com.unifiedmedia.cms.document.epub.EpubDocumentCodec.read(borrowed).text();}
                    catch(java.io.IOException invalid){throw new ContentResourceException(ContentResourceException.State.CORRUPT);}
                }
                if("PDF_PACKAGE_V1".equals(file.getContentEncoding()))return com.unifiedmedia.cms.document.pdf.PdfBookPackage.readText(borrowed);
                return BookContentCodec.read(borrowed, BookContentCodec.Encoding.valueOf(file.getContentEncoding()),
                        file.getLogicalSize() == null ? -1 : file.getLogicalSize(), BookContentCodec.MAX_LOGICAL_BYTES);
            } catch (ContentResourceException failure) { throw failure; }
            catch (BookContentCodec.InvalidContentException | java.nio.charset.CharacterCodingException
                    | java.util.zip.ZipException | java.io.EOFException | IllegalArgumentException failure) {
                throw new ContentResourceException(ContentResourceException.State.CORRUPT);
            } catch (java.io.IOException failure) {
                throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
            }
        } catch (ContentResourceException failure) { throw failure; }
        catch (Exception failure) { throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE); }
        finally { if (borrowed != null) temporary.releaseFile(borrowed); }
    }

    public com.unifiedmedia.cms.pipeline.payload.BookPackageReference packageReference(StorageNode node,AssetFile file) {
        if(!java.util.Set.of("EPUB_PACKAGE_V1","PDF_PACKAGE_V1").contains(java.util.Objects.toString(file.getContentEncoding(),"")))return null;
        return new com.unifiedmedia.cms.pipeline.payload.BookPackageReference(file.getContentHash(),file.getFileSize(),()->{
            requirePresent(node,file);
            Path borrowed=adapters.getAdapter(node.getProviderType()).downloadToSandbox(node,VfsFile.builder()
                    .storageNodeId(node.getId()).providerType(node.getProviderType()).remotePath(file.getRemotePath()).build(),UUID.randomUUID().toString());
            try {
                var stream=Files.newInputStream(borrowed);
                return new java.io.FilterInputStream(stream){@Override public void close() throws java.io.IOException {try{super.close();}finally{temporary.releaseFile(borrowed);}}};
            }catch(Exception failure){temporary.releaseFile(borrowed);throw failure;}
        });
    }

    private void requirePresent(StorageNode node, AssetFile file) throws java.io.IOException {
        String address = file.getRemotePath();
        if ("LOCAL".equals(node.getProviderType())) {
            if (file.getResourceRoot() != null) {
                try {
                    if (!Files.readAttributes(StoragePaths.local(file.getResourceRoot()), BasicFileAttributes.class).isDirectory())
                        throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
                } catch (java.io.IOException unavailable) {
                    throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
                }
            }
            try {
                var attributes = Files.readAttributes(StoragePaths.local(address), BasicFileAttributes.class);
                if (!attributes.isRegularFile()) throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
            } catch (NoSuchFileException absent) {
                // Legacy records have no stable root: don't guess absence when the parent is unavailable.
                if (file.getResourceRoot() == null && !Files.isDirectory(StoragePaths.local(address).getParent()))
                    throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
                throw new ContentResourceException(ContentResourceException.State.MISSING);
            }
        } else {
            var adapter=adapters.getAdapter(node.getProviderType());
            if (!adapter.exists(node,address)) {
                // A missing bucket/unreachable endpoint must not become a library-wide missing-file report.
                if (!adapter.testConnection(node).success())
                    throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
                throw new ContentResourceException(ContentResourceException.State.MISSING);
            }
        }
    }
}
