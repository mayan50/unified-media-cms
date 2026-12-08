package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

/** Restores only an exact registered input, using its original decoding interpretation. */
@Service @RequiredArgsConstructor
public class SourceDocumentRecovery {
    private static final int MAX_BYTES=256*1024*1024;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    private final com.unifiedmedia.cms.plugin.Pf4jPluginManager plugins;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;

    public Optional<BookDocument> read(StorageNode node,String address,String rawHash,AssetContentVersion version) {
        if(node==null || Boolean.TRUE.equals(node.getIsMaintaining())
                || rawHash==null || !rawHash.matches("[0-9a-f]{64}")) return Optional.empty();
        Path borrowed=null;
        StorageAdapter adapter=null;
        try {
            var file=VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType())
                    .remotePath(address).fileName(version.getLogicalName()).build();
            adapter=adapters.getAdapter(node.getProviderType());
            borrowed=adapter.downloadToSandbox(node,file,"body-recovery-"+UUID.randomUUID());
            var recovered=readSnapshot(borrowed,rawHash,version);
            if(recovered.isPresent()&&"EPUB".equals(version.getSourceFormat())&&recovered.get().packageReference()!=null) {
                var parsed=recovered.get();long size=parsed.packageReference().size();
                var reference=new com.unifiedmedia.cms.pipeline.payload.BookPackageReference(rawHash,size,()->{
                    var streamAdapter=adapters.getAdapter(node.getProviderType());
                    Path acquired=streamAdapter.downloadToSandbox(node,file,"body-recovery-"+UUID.randomUUID());
                    try {var stream=Files.newInputStream(acquired);return new java.io.FilterInputStream(stream){@Override public void close() throws java.io.IOException {try{super.close();}finally{if(!streamAdapter.isLocalZeroCopy())temporary.releaseFile(acquired);}}};}
                    catch(Exception failure){if(!streamAdapter.isLocalZeroCopy())temporary.releaseFile(acquired);throw failure;}
                });
                return Optional.of(BookDocument.packaged(version.getLogicalName(),parsed.content(),reference));
            }
            return recovered;
        } catch(Exception unavailable) { return Optional.empty(); }
        finally {
            // Zero-copy adapters borrow the user's original; it must NEVER be released/deleted.
            if(borrowed!=null && (adapter==null || !adapter.isLocalZeroCopy())) temporary.releaseFile(borrowed);
        }
    }

    public Optional<BookDocument> readSnapshot(Path path,String rawHash,AssetContentVersion version) {
        try {
            if(java.util.Set.of("MOBI","AZW3","AZW","PDF").contains(version.getSourceFormat())) {
                var format=MediaFormat.valueOf(version.getSourceFormat());
                var reader=plugins.captureBookReaders().require(format).reader();
                var snapshots=jdbc.queryForList("""
                        SELECT p#>'{information,reader,values}' FROM pipeline_tasks t JOIN pipeline_runs r ON r.id=t.run_id
                        CROSS JOIN LATERAL jsonb_array_elements(r.book_plan->'content') p
                        WHERE t.asset_id=? AND t.content_version_id=? AND t.input_content_hash=?
                        AND t.status IN ('SUCCESS','WARN') AND p#>>'{information,plugins,format}'=?
                        ORDER BY t.created_at LIMIT 1
                        """,String.class,version.getAssetId(),version.getId(),rawHash,format.name());
                Map<String,Object> options=snapshots.isEmpty()?Map.of():mapper.readValue(snapshots.get(0),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
                UUID workspace=UUID.randomUUID();
                boolean transferred=false;
                try {
                var read=reader.readBook(new com.unifiedmedia.cms.organizer.spi.BookReaderPlugin.Input(path,version.getLogicalName(),Files.size(path),rawHash,options,
                        name->temporary.createWorkspaceFile(workspace,name),format,()->{if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();}));
                var document=read.document();
                if(!version.getContentHash().equals(document.contentHash())||version.getLineCount()!=document.lineCount()||version.getNonWhitespaceCharCount()!=document.nonWhitespaceCharCount())return Optional.empty();
                var original=document.packageReference();
                var reference=new com.unifiedmedia.cms.pipeline.payload.BookPackageReference(original.contentHash(),original.size(),original::open,()->temporary.releaseWorkspace(workspace));
                var owned=BookDocument.packaged(format,document.logicalName(),document.content(),reference);
                transferred=true;return Optional.of(owned);
                } finally {if(!transferred)temporary.releaseWorkspace(workspace);}
            }
            if("EPUB".equals(version.getSourceFormat())) {
                if(Files.size(path)>com.unifiedmedia.cms.document.epub.EpubDocumentCodec.MAX_PACKAGE_BYTES||!rawHash.equals(DigestUtil.computeContentHash(path)))return Optional.empty();
                var parsed=com.unifiedmedia.cms.document.epub.EpubDocumentCodec.read(path);
                var reference=new com.unifiedmedia.cms.pipeline.payload.BookPackageReference(rawHash,Files.size(path),()->Files.newInputStream(path));
                var document=parsed.document(version.getLogicalName(),reference);
                if(!version.getContentHash().equals(document.contentHash())||version.getLineCount()!=document.lineCount()||version.getNonWhitespaceCharCount()!=document.nonWhitespaceCharCount())return Optional.empty();
                return Optional.of(document);
            }
            if(!"TXT".equals(version.getSourceFormat()) || Files.size(path)>MAX_BYTES) return Optional.empty();
            byte[] bytes;
            try(var input=Files.newInputStream(path)) { bytes=input.readNBytes(MAX_BYTES+1); }
            if(bytes.length>MAX_BYTES || !rawHash.equals(DigestUtil.computeBytesHash(bytes))) return Optional.empty();
            var charset=Charset.forName(version.getCharsetName());
            String content=charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            if(content.startsWith("\uFEFF")) content=content.substring(1);
            content=content.replace("\u0000","");
            var document=BookDocument.of(MediaFormat.TXT,version.getLogicalName(),charset,content);
            if(!version.getContentHash().equals(document.contentHash()) || version.getLineCount()!=document.lineCount()
                    || version.getNonWhitespaceCharCount()!=document.nonWhitespaceCharCount()) return Optional.empty();
            return Optional.of(document);
        } catch(Exception unavailable) { return Optional.empty(); }
    }
}
