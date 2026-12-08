package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

/** Reuse an immutable source cover only after checking its actual bytes and current ownership. */
@Service @RequiredArgsConstructor
public class BookCoverReuse {
    private final AssetAttachmentRepository attachments;
    private final AssetRepository assets;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    private final PublicationTargetLock locks;

    /** Caller holds the work/content reservation through this lookup and any fallback publication. */
    public boolean apply(UUID assetId,String hash,long size,Runnable beforeOwnerLock,Consumer<AssetAttachment> adoption) {
        var tx=new TransactionTemplate(transactions);
        var candidates=tx.execute(s->{
            var ids=jdbc.queryForList("""
                SELECT a.id FROM asset_attachments a
                LEFT JOIN book_work_metadata m ON m.asset_id=a.asset_id
                WHERE a.asset_id=? AND a.attachment_role='COVER' AND a.content_hash=? AND a.file_size=?
                  AND a.generated_cover IS NOT TRUE
                  AND NOT EXISTS(SELECT 1 FROM task_image_staging st WHERE st.attachment_id=a.id)
                ORDER BY (a.id=m.cover_attachment_id) DESC NULLS LAST,a.created_at,a.id
                """,UUID.class,assetId,hash,size);
            if(ids.isEmpty())return List.<AssetAttachment>of();
            var rows=new HashMap<UUID,AssetAttachment>();
            attachments.findByIdIn(ids).forEach(a->rows.put(a.getId(),a));
            return ids.stream().map(rows::get).filter(Objects::nonNull).toList();
        });
        for(var candidate:candidates) {
            var node=candidate.getStorageNode();String path=candidate.getRelativePath();
            if(node==null || path==null || Boolean.TRUE.equals(node.getIsMaintaining()))continue;
            boolean[] reused={false};
            locks.run(node,path,()->{
                // File I/O is outside the DB transaction. The path reservation also excludes cleanup.
                if(!matches(candidate,hash,size))return;
                tx.executeWithoutResult(s->{
                    beforeOwnerLock.run();
                    assets.lockContentOwner(assetId).orElseThrow(()->new IllegalStateException("作品不存在"));
                    var current=attachments.findById(candidate.getId()).orElse(null);
                    if(current==null || !assetId.equals(current.getAsset().getId())
                            || !"COVER".equals(current.getAttachmentRole()) || Boolean.TRUE.equals(current.getGeneratedCover())
                            || !hash.equals(current.getContentHash()) || !Objects.equals(size,current.getFileSize())
                            || !path.equals(current.getRelativePath()) || !node.getId().equals(current.getStorageNode().getId())
                            || !Objects.equals(node.getProviderType(),current.getStorageNode().getProviderType())
                            || !Objects.equals(node.getConnectionConfig(),current.getStorageNode().getConnectionConfig())
                            || Boolean.TRUE.equals(current.getStorageNode().getIsMaintaining())
                            || jdbc.queryForObject("SELECT count(*) FROM task_image_staging WHERE attachment_id=?",Long.class,current.getId())!=0)return;
                    adoption.accept(current);
                    reused[0]=true;
                });
            });
            if(reused[0])return true;
        }
        return false;
    }

    private boolean matches(AssetAttachment candidate,String hash,long size) {
        Path copy=null;
        try {
            var node=candidate.getStorageNode();
            var adapter=adapters.getAdapter(node.getProviderType());
            if(!adapter.exists(node,candidate.getRelativePath()))return false;
            copy=adapter.downloadToSandbox(node,VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType())
                    .remotePath(candidate.getRelativePath()).fileName(candidate.getFileName()).size(size).build(),UUID.randomUUID().toString());
            return Files.size(copy)==size && hash.equals(DigestUtil.computeContentHash(copy));
        } catch(Exception unavailable) {
            // A matching database fingerprint alone never authorizes reusing missing/corrupt bytes.
            return false;
        } finally {if(copy!=null)temporary.releaseFile(copy);}
    }
}
