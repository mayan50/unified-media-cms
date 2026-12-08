package com.unifiedmedia.cms.content.cover;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Bounded formal-background I/O. Never falls back to the original uploaded image. */
@Service @RequiredArgsConstructor
public class CoverBackgroundStorage {
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;

    public static final class ResourceException extends IllegalStateException {
        public enum State { MISSING, CORRUPT, UNAVAILABLE }
        private final State state;
        public ResourceException(State state) {
            super(switch (state) {
                case MISSING -> "封面背景文件缺失，请重新上传图片";
                case CORRUPT -> "封面背景完整性校验失败，请重新上传图片";
                case UNAVAILABLE -> "封面背景存储暂不可访问，请检查连接后重试";
            });
            this.state = state;
        }
        public State state() { return state; }
    }

    public void upload(StorageNode node, String root, String address, CoverBackgroundCodec.Prepared prepared) {
        if (Boolean.TRUE.equals(node.getIsReadonly()) || Boolean.TRUE.equals(node.getIsMaintaining()))
            throw new ResourceException(ResourceException.State.UNAVAILABLE);
        var checked = CoverBackgroundCodec.readNormalized(prepared.png(), prepared.hash()); checked.flush();
        Path staging = temporary.createStagingFile();
        try {
            Files.write(staging, prepared.png());
            adapters.getAdapter(node.getProviderType()).uploadFromSandbox(node, staging, address);
            read(node, root, address, prepared.hash(), prepared.png().length, prepared.sourceWidth(), prepared.sourceHeight());
        } catch (ResourceException failure) { throw failure; }
        catch (Exception failure) { throw new ResourceException(ResourceException.State.UNAVAILABLE); }
        finally { temporary.releaseFile(staging); }
    }

    public CoverBackgroundCodec.Prepared read(StorageNode node, String root, String address, String hash, long size,
                                                int sourceWidth, int sourceHeight) {
        Path borrowed = null;
        try {
            if (Boolean.TRUE.equals(node.getIsMaintaining()))
                throw new ResourceException(ResourceException.State.UNAVAILABLE);
            var adapter = adapters.getAdapter(node.getProviderType());
            if ("LOCAL".equals(node.getProviderType())) {
                try {
                    if (!Files.readAttributes(StoragePaths.local(root), java.nio.file.attribute.BasicFileAttributes.class).isDirectory())
                        throw new ResourceException(ResourceException.State.UNAVAILABLE);
                } catch (java.io.IOException offline) { throw new ResourceException(ResourceException.State.UNAVAILABLE); }
                var attributes = Files.readAttributes(StoragePaths.local(address), java.nio.file.attribute.BasicFileAttributes.class);
                if (!attributes.isRegularFile()) throw new ResourceException(ResourceException.State.UNAVAILABLE);
            } else if (!adapter.exists(node, address)) {
                if (!adapter.testConnection(node).success()) throw new ResourceException(ResourceException.State.UNAVAILABLE);
                throw new ResourceException(ResourceException.State.MISSING);
            }
            borrowed = adapter.downloadToSandbox(node, VfsFile.builder().storageNodeId(node.getId())
                    .providerType(node.getProviderType()).remotePath(address).build(),
                    UUID.randomUUID().toString());
            byte[] bytes;
            try (InputStream stream = Files.newInputStream(borrowed)) {
                bytes = stream.readNBytes(CoverBackgroundCodec.MAX_UPLOAD_BYTES + 1);
            }
            if (bytes.length != size || bytes.length > CoverBackgroundCodec.MAX_UPLOAD_BYTES)
                throw new ResourceException(ResourceException.State.CORRUPT);
            try { var decoded = CoverBackgroundCodec.readNormalized(bytes, hash); decoded.flush(); }
            catch (IllegalArgumentException invalid) { throw new ResourceException(ResourceException.State.CORRUPT); }
            return new CoverBackgroundCodec.Prepared(bytes, hash, sourceWidth, sourceHeight);
        } catch (ResourceException failure) { throw failure; }
        catch (java.nio.file.NoSuchFileException disappeared) { throw new ResourceException(ResourceException.State.MISSING); }
        catch (Exception failure) { throw new ResourceException(ResourceException.State.UNAVAILABLE); }
        finally { if (borrowed != null) temporary.releaseFile(borrowed); }
    }
}
