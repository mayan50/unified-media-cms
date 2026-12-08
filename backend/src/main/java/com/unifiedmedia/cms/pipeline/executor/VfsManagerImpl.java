package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.VfsUriResolverImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** 读取门面：传输协议委托适配器/受控 HTTP 下载器，临时资源委托唯一服务。 */
@Component
@RequiredArgsConstructor
public class VfsManagerImpl implements VfsManager {
    private final VfsUriResolverImpl uriResolver;
    private final StorageAdapterRegistry adapterRegistry;
    private final StorageNodeRepository storageNodeRepository;
    private final TemporaryFileService temporaryFiles;
    private final RemoteArtifactDownloader remoteDownloader;

    @Override
    public InputStream getAsStream(String sourceUri) {
        Path local = obtain(sourceUri);
        try {
            return new FilterInputStream(Files.newInputStream(local)) {
                private boolean closed;
                @Override public void close() throws IOException {
                    if (closed) return;
                    closed = true;
                    try { super.close(); }
                    finally { temporaryFiles.releaseFile(local); }
                }
            };
        } catch (IOException e) {
            temporaryFiles.releaseFile(local);
            throw new IllegalStateException("无法读取文件副本");
        }
    }

    private Path obtain(String sourceUri) {
        SourceScheme scheme = SourceScheme.from(sourceUri);
        if (scheme == SourceScheme.HTTP) return remoteDownloader.download(sourceUri).tempFile();
        if (scheme == SourceScheme.VFS) {
            VfsFile source = resolve(sourceUri);
            StorageNode node = node(source);
            return adapterRegistry.getAdapter(node.getProviderType()).downloadToSandbox(node, source, "vfs-read");
        }
        throw new IllegalArgumentException("不支持的文件来源协议");
    }

    private VfsFile resolve(String uri) {
        VfsFile file = uriResolver.resolve(uri);
        if (file == null || file.getStorageNodeId() == null) throw new IllegalArgumentException("文件来源无法解析");
        return file;
    }

    private StorageNode node(VfsFile file) {
        StorageNode node = storageNodeRepository.findById(file.getStorageNodeId())
                .orElseThrow(() -> new IllegalStateException("文件来源节点不存在"));
        if (node.getProviderType() == null || !node.getProviderType().equalsIgnoreCase(file.getProviderType()))
            throw new IllegalArgumentException("文件来源类型不一致");
        return node;
    }
}
