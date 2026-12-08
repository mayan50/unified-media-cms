package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/** A managed download owns a verified response copy, not a pin on the permanent file. */
@Service @RequiredArgsConstructor
public class ManagedFileReadService {
    private final AssetFileRepository files;
    private final PublicationTargetLock locks;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    private final BookContentService content;

    public Optional<Path> borrow(StorageNode node,VfsFile resource) {
        var candidates=files.findAllByRemotePathAndStorageNodeId(resource.getRemotePath(),node.getId());
        var formalBodies=candidates.stream().filter(f->"BOOK_DOCUMENT".equals(f.getPublicationPurpose())
                && !Boolean.TRUE.equals(f.getMediaDetails().get("rebuildableReading"))).toList();
        if (!formalBodies.isEmpty()) {
            if (formalBodies.size()!=1 || candidates.size()!=1) throw new IllegalStateException("正文资源归属不唯一");
            var file=formalBodies.get(0);
            // The storage representation is private. Downloads receive verified logical text,
            // and the response copy remains valid if the version is later removed.
            var loaded=content.loadRecovering(file.getAssetId(),file.getContentVersionId());
            Path copy=temporary.createStagingFile();
            try {
                BookContentCodec.write(copy,loaded.document().content(),BookContentCodec.Encoding.IDENTITY,
                        BookContentCodec.MAX_LOGICAL_BYTES);
                return Optional.of(copy);
            } catch (Exception failure) {
                temporary.releaseFile(copy);
                throw new IllegalStateException("正式正文当前不可下载");
            }
        }
        if (candidates.stream().noneMatch(f->f.getMediaDetails()!=null &&
                ("EPUB_CONVERTED".equals(f.getMediaDetails().get("assetRole")) || "CONVERTED_DOCUMENT".equals(f.getMediaDetails().get("assetRole")))))
            return Optional.empty();
        var result=new AtomicReference<Path>();
        locks.run(node,resource.getRemotePath(),()-> {
            Path copy=null;
            try {
                var fresh=files.findAllByRemotePathAndStorageNodeId(resource.getRemotePath(),node.getId());
                if (fresh.size()!=1 || !"VALID".equals(fresh.get(0).getPublicationState()))
                    throw new IllegalStateException("生成文件尚未有效发布，请重新生成后下载");
                if ("LOCAL".equals(node.getProviderType())) {
                    copy=temporary.createStagingFile();
                    Files.copy(Path.of(resource.getRemotePath()),copy,StandardCopyOption.REPLACE_EXISTING);
                } else copy=adapters.getAdapter(node.getProviderType()).downloadToSandbox(node,resource,"managed-download");
                String expected=fresh.get(0).getContentHash();
                if (expected==null || !expected.equals(DigestUtil.computeContentHash(copy)))
                    throw new IllegalStateException("生成文件内容已改变，请重新生成后下载");
                result.set(copy);
            } catch (Exception failure) {
                if (copy!=null) temporary.releaseFile(copy);
                throw new IllegalStateException("生成文件当前不可下载，请检查处理记录或重新生成");
            }
        });
        return Optional.of(result.get());
    }
}
