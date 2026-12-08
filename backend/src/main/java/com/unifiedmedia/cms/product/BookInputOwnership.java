package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.util.*;

/** Work ownership from verified source bytes, independent of execution contexts and graph plans. */
@Service
public class BookInputOwnership {
    private final AssetRepository assets;
    private final AssetFileRepository files;
    private final AssetContentVersionRepository versions;

    public BookInputOwnership(AssetRepository assets, AssetFileRepository files, AssetContentVersionRepository versions) {
        this.assets = assets;
        this.files = files;
        this.versions = versions;
    }

    /** Call after current source bytes are verified. Existing task ownership is handled by the task transaction. */
    @Transactional
    public Asset resolve(VfsFile file) {
        Objects.requireNonNull(file);
        Objects.requireNonNull(file.getRemotePath(), "Source path is required");
        Asset existing = findUniqueContentOwner(file);
        if (existing != null) return existing;
        return createProvisional(file);
    }

    Asset createProvisional(VfsFile file) {
        return assets.save(Asset.builder()
                .title(Path.of(file.getFileName() == null ? file.getRemotePath() : file.getFileName())
                        .getFileName().toString().replaceAll("\\.[^.]+$", ""))
                .titleProvisional(true).mediaType("BOOK").build());
    }

    private Asset findUniqueContentOwner(VfsFile file) {
        String hash = file.getContentHash();
        if (hash == null || !hash.matches("[0-9a-f]{64}")) return null;
        List<AssetFile> matches = new ArrayList<>(files.findByContentHash(hash));
        if (file.getStorageNodeId() != null) {
            matches.addAll(files.findAllByRemotePathAndStorageNodeId(file.getRemotePath(), file.getStorageNodeId())
                    .stream().filter(record -> hash.equals(record.getContentHash())).toList());
        }
        Map<UUID, Asset> owners = new LinkedHashMap<>();
        matches.stream().filter(record -> record.getAssetId() != null && record.getMediaDetails() != null
                        && "ORIGINAL_SOURCE".equals(record.getMediaDetails().get("assetRole")))
                .forEach(record -> assets.findById(record.getAssetId()).ifPresent(asset -> owners.put(asset.getId(), asset)));
        for (UUID owner : versions.findOwnersBySourceHash(hash))
            assets.findById(owner).ifPresent(asset -> owners.put(asset.getId(), asset));
        // Multiple owners are not evidence to pick one. Continue normal recognition with a new provisional work.
        return owners.size() == 1 ? owners.values().iterator().next() : null;
    }
}
