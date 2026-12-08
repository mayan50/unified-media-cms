package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

/** Downloads only the stored source, validates exact bytes, and never overwrites a present file. */
@Service @RequiredArgsConstructor
public class AttachmentFileRecovery {
    private final AttachmentRecoverySources sources;
    private final SourceImagePreparation images;
    private final AssetAttachmentRepository attachments;
    private final AssetRepository assets;
    private final StorageAdapterRegistry adapters;
    private final PublicationTargetLock locks;
    private final PlatformTransactionManager transactions;

    public boolean restore(UUID assetId,UUID imageId) {
        var tx=new TransactionTemplate(transactions);
        var target=tx.execute(s->{
            var image=attachments.findById(imageId).filter(a->assetId.equals(a.getAsset().getId())).orElseThrow();
            org.hibernate.Hibernate.initialize(image.getStorageNode());
            return new Target(image.getStorageNode(),image.getRelativePath(),image.getContentHash());
        });
        if(target.hash()==null || Boolean.TRUE.equals(target.node().getIsReadonly())||Boolean.TRUE.equals(target.node().getIsMaintaining()))return false;
        var source=sources.source(imageId,target.hash());if(source.isEmpty())return false;
        try(var prepared=images.fetch(source.get().getReference())) {
            if(!target.hash().equals(DigestUtil.computeContentHash(prepared.file())))return false;
            boolean[] restored={false};
            locks.run(target.node(),target.path(),()->tx.executeWithoutResult(s->{
                var owner=assets.lockContentOwner(assetId).orElseThrow();
                var image=attachments.findById(imageId).filter(a->assetId.equals(a.getAsset().getId())).orElseThrow();
                if(!Objects.equals(target.hash(),image.getContentHash())||!Objects.equals(target.path(),image.getRelativePath())
                        ||!target.node().getId().equals(image.getStorageNode().getId()))return;
                var adapter=adapters.getAdapter(target.node().getProviderType());
                // Restoring identical missing bytes is not replacing the selected artwork.
                if(adapter.exists(target.node(),target.path()))return;
                if(!adapter.testConnection(target.node()).success())return;
                if("LOCAL".equals(target.node().getProviderType())) {
                    var parent=java.nio.file.Path.of(target.path()).getParent();
                    if(parent==null||!java.nio.file.Files.isDirectory(parent)||!java.nio.file.Files.isReadable(parent))return;
                }
                String restoredPath=adapter.publishFromSandbox(target.node(),prepared.file(),target.path(),image.getFileName());
                image.setRelativePath(restoredPath);attachments.saveAndFlush(image);
                restored[0]=true; // Caller re-reads and verifies before reporting AVAILABLE.
            }));
            return restored[0];
        }
    }
    private record Target(com.unifiedmedia.cms.entity.StorageNode node,String path,String hash){}
}
