package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.UUID;

/** Durable deletion intent, shared by body and final artifacts. No physical delete in queue(). */
@Service
public class ManagedResourceCleanup {
    public static final String ARTIFACT="MANAGED_ARTIFACT";
    public static final String FORMAL_ARCHIVE="FORMAL_ARCHIVE_DELETE";
    public static final String FORMAL_DIRECTORY="FORMAL_ARCHIVE_DIRECTORY";
    public record CorrectedArchiveBodyReclaimedEvent(UUID trashId) {}
    private final TrashFileRepository trash;
    private final StorageNodeRepository nodes;
    private final JdbcTemplate jdbc;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    private final ApplicationEventPublisher events;

    public ManagedResourceCleanup(TrashFileRepository trash, StorageNodeRepository nodes, JdbcTemplate jdbc,
                                  StorageAdapterRegistry adapters, TemporaryFileService temporary) {
        this(trash, nodes, jdbc, adapters, temporary, ignored -> {});
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ManagedResourceCleanup(TrashFileRepository trash, StorageNodeRepository nodes, JdbcTemplate jdbc,
                                  StorageAdapterRegistry adapters, TemporaryFileService temporary,
                                  ApplicationEventPublisher events) {
        this.trash = trash;
        this.nodes = nodes;
        this.jdbc = jdbc;
        this.adapters = adapters;
        this.temporary = temporary;
        this.events = events == null ? ignored -> {} : events;
    }

    public static boolean handles(String source) {
        return ARTIFACT.equals(source) || "BOOK_CONTENT".equals(source) || "SOURCE_MOVE".equals(source)
                || FORMAL_ARCHIVE.equals(source) || FORMAL_DIRECTORY.equals(source);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void recordLibraryRemoval(AssetFile file) {
        if (file.getStorageNodeId()==null || file.getRemotePath()==null || file.getRemotePath().isBlank()) return;
        // The same restore guard already honors RELEASED for archived originals.
        var node=nodes.getReferenceById(file.getStorageNodeId());
        trash.save(TrashFile.builder().storageNode(node).filePath(file.getRemotePath())
                .fileSize(file.getFileSize()).expectedContentHash(file.getContentHash())
                .source(ARTIFACT).status(TrashFile.STATUS_RELEASED).build());
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void queueAttachment(AssetAttachment attachment) {
        queue(attachment.getStorageNode(),attachment.getRelativePath(),attachment.getContentHash(),attachment.getFileSize());
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void queueDerivedFile(AssetFile file) {
        // A record created by us is not permission to delete an original-format user's file.
        Object role=file.getMediaDetails()==null ? null : file.getMediaDetails().get("assetRole");
        if (!"EPUB_CONVERTED".equals(role) && !"CONVERTED_DOCUMENT".equals(role)) return;
        var node=nodes.findById(file.getStorageNodeId()).orElseThrow(()->new IllegalStateException("产物存储连接不存在"));
        queue(node,file.getRemotePath(),file.getContentHash(),file.getFileSize());
    }

    private void queue(StorageNode node,String address,String expected,Long size) {
        if (node==null || address==null || address.isBlank()) throw new IllegalStateException("产物缺少可回收定位");
        // Legacy artifacts may lack a fingerprint. Capture it while still owned, if readable.
        // Offline storage must not lose deletion intent; a missing identity remains fail-closed.
        if (expected==null || !expected.matches("[0-9a-f]{64}")) expected=capture(node,address);
        trash.save(TrashFile.builder().storageNode(node).filePath(address).fileSize(size)
                .source(ARTIFACT).status("PENDING").expectedContentHash(expected).build());
    }

    private String capture(StorageNode node,String address) {
        Path borrowed=null;
        try {
            var adapter=adapters.getAdapter(node.getProviderType());
            if (!adapter.exists(node,address)) return null;
            borrowed=adapter.downloadToSandbox(node,VfsFile.builder().storageNodeId(node.getId())
                    .providerType(node.getProviderType()).remotePath(address).build(),UUID.randomUUID().toString());
            return DigestUtil.computeContentHash(borrowed);
        } catch (Exception unavailable) { return null; }
        finally { if (borrowed!=null) temporary.releaseFile(borrowed); }
    }

    @Transactional
    public boolean reclaim(UUID id) {
        var record=trash.lockContentCleanup(id).orElseThrow(()->new IllegalArgumentException("回收记录不存在"));
        if (!handles(record.getSource())) throw new IllegalArgumentException("不是受管产物回收记录");
        if (!"PENDING".equals(record.getStatus())) return false;
        if (ARTIFACT.equals(record.getSource()) && record.getPublicationOwnerAssetId() != null
                && "CLOUD115".equals(record.getStorageNode().getProviderType())
                && !record.isPublicationLocatorConfirmed()) return false;
        // Old pending cleanup must not remove a new upload before its DB association commits.
        // Transaction-scoped reservation automatically releases with this reclaim transaction.
        Boolean reserved=jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(?,0))",Boolean.class,
                com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock.key(record.getStorageNode(),record.getFilePath()));
        if (!Boolean.TRUE.equals(reserved)) return false;
        boolean formalArchive = FORMAL_ARCHIVE.equals(record.getSource());
        if (formalArchive || FORMAL_DIRECTORY.equals(record.getSource())) {
            var currentNode = record.getStorageNode();
            if (Boolean.TRUE.equals(currentNode.getIsReadonly()) || Boolean.TRUE.equals(currentNode.getIsMaintaining()))
                throw new IllegalStateException("归档存储只读或正在维护，文件已保留");
            if (FORMAL_DIRECTORY.equals(record.getSource())) return reclaimFormalDirectory(record);
            if (formalArchiveReferenced(currentNode, record.getFilePath(), null)) return false;
            if ("COMPANION".equals(record.getPublicationRole())) {
                var originalNotDeleted = jdbc.queryForList("""
                        SELECT status FROM trash_files WHERE source=? AND publication_owner_asset_id=?
                          AND publication_role='ARCHIVE' AND status<>'DELETED'
                        """, String.class, FORMAL_ARCHIVE, record.getPublicationOwnerAssetId());
                if (originalNotDeleted.contains("PENDING")) return false;
                if (!originalNotDeleted.isEmpty()) {
                    record.setStatus(TrashFile.STATUS_RELEASED);
                    return false;
                }
            }
        }
        boolean correctedArchive = "ORIGINAL_SOURCE".equals(record.getPublicationRole()) && record.getMoveTargetNodeId()!=null;
        if ("SOURCE_MOVE".equals(record.getSource()) || correctedArchive) verifyMoveTarget(record);
        var node=record.getStorageNode();
        // Two LOCAL connection IDs can refer to the same physical address.
        boolean local="LOCAL".equals(node.getProviderType());
        Long references=jdbc.queryForObject("""
            SELECT (SELECT count(*) FROM asset_files f JOIN storage_nodes n ON n.id=f.storage_node_id
                      WHERE f.remote_path=? AND (f.storage_node_id=? OR (? AND n.provider_type='LOCAL'))) +
                   (SELECT count(*) FROM asset_attachments a JOIN storage_nodes n ON n.id=a.storage_node_id
                      WHERE a.relative_path=? AND (a.storage_node_id=? OR (? AND n.provider_type='LOCAL'))) +
                   (SELECT count(*) FROM cover_background_resources b JOIN storage_nodes n ON n.id=b.storage_node_id
                      WHERE b.resource_address=? AND (b.storage_node_id=? OR (? AND n.provider_type='LOCAL')))
            """,Long.class,record.getFilePath(),node.getId(),local,record.getFilePath(),node.getId(),local,
                record.getFilePath(),node.getId(),local);
        if (references==null || references!=0) return false;
        if (local && hasLocalAliasReference(record.getFilePath())) return false;
        if (!local && hasRemoteConnectionReference(node,record.getFilePath())) return false;
        var adapter=adapters.getAdapter(node.getProviderType());
        if (adapter.exists(node,record.getFilePath())) {
            if (record.getExpectedContentHash()==null) throw new IllegalStateException("产物回收缺少内容身份，保留定位待处理");
            if ((formalArchive || correctedArchive && !local) && !adapter.supportsSourceMutation())
                throw new IllegalStateException("存储不支持按文件版本清理旧归档，文件已保留");
            var revision = (correctedArchive || formalArchive) && adapter.supportsSourceMutation()
                    ? adapter.sourceRevision(node, record.getFilePath()) : null;
            if (formalArchive && (revision == null || !revision.identity().equals(record.getCleanupSourceRevision()))) {
                record.setStatus(TrashFile.STATUS_RELEASED);
                return false;
            }
            String actual=capture(node,record.getFilePath());
            if (formalArchive && actual != null && !record.getExpectedContentHash().equals(actual)) {
                record.setStatus(TrashFile.STATUS_RELEASED);
                return false;
            }
            if (!record.getExpectedContentHash().equals(actual)) throw new IllegalStateException("待清理位置的内容已改变或不可验证，保留文件");
            if (revision != null) adapter.deleteSource(node, record.getFilePath(), revision);
            else adapter.delete(node,record.getFilePath());
        }
        if (correctedArchive) events.publishEvent(new CorrectedArchiveBodyReclaimedEvent(record.getId()));
        record.setStatus("DELETED"); record.setDeletedAt(LocalDateTime.now()); trash.save(record);
        if ("SOURCE_MOVE".equals(record.getSource())) jdbc.update("""
            UPDATE asset_files SET media_details=COALESCE(media_details,'{}'::jsonb) ||
                jsonb_build_object('actualSourceFileAction','MOVE','sourceCleanupState','COMPLETE')
            WHERE storage_node_id=? AND remote_path=? AND content_hash=?
              AND media_details->>'requestedSourceFileAction'='MOVE'
            """,record.getMoveTargetNodeId(),record.getMoveTargetPath(),record.getExpectedContentHash());
        return true;
    }

    /** Physical address references surviving removal of this work, including independent input history. */
    public boolean formalArchiveReferenced(StorageNode node, String address, UUID removingOwner) {
        var references = jdbc.queryForList("""
                SELECT storage_node_id FROM asset_files WHERE remote_path=? AND asset_id IS DISTINCT FROM ?
                UNION SELECT storage_node_id FROM asset_attachments WHERE relative_path=? AND asset_id IS DISTINCT FROM ?
                UNION SELECT storage_node_id FROM asset_source_bindings WHERE resource_address=? AND asset_id IS DISTINCT FROM ?
                UNION SELECT storage_node_id FROM cover_background_resources WHERE resource_address=?
                UNION SELECT storage_node_id FROM trash_files WHERE file_path=?
                    AND (status='STAGED' OR (status='RETAINED' AND publication_owner_asset_id IS DISTINCT FROM ?))
                UNION SELECT r.input_storage_node_id_snapshot FROM pipeline_tasks t JOIN pipeline_runs r ON r.id=t.run_id
                    WHERE t.file_path=? AND r.input_storage_node_id_snapshot IS NOT NULL
                """, UUID.class, address, removingOwner, address, removingOwner, address, removingOwner, address,
                address, removingOwner, address);
        for (UUID id : references) {
            if (id == null) return true;
            if (node.getId().equals(id)) return true;
            var other = nodes.findById(id).orElse(null);
            if (other == null || adapters.sameResource(node, address, other, address)) return true;
        }
        return false;
    }

    /** Stable across deleting a directory's children. Symbolic links never count as owned directories. */
    public static String directoryFingerprint(Path path) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.fileKey() == null) return null;
        return DigestUtil.computeBytesHash((path.toRealPath() + "|" + attributes.fileKey()
                + "|" + attributes.creationTime()).getBytes(StandardCharsets.UTF_8));
    }

    private boolean reclaimFormalDirectory(TrashFile record) {
        var node = record.getStorageNode();
        var address = record.getFilePath();
        var pendingFiles = jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM trash_files WHERE source=? AND status='PENDING'
                      AND publication_owner_asset_id=? AND storage_node_id=? AND starts_with(file_path,?))
                    """, Boolean.class, FORMAL_ARCHIVE, record.getPublicationOwnerAssetId(),
                    node.getId(), address + "/");
        if (Boolean.TRUE.equals(pendingFiles)) return false;
        var roots = jdbc.queryForList("SELECT root_path FROM media_library_directories WHERE storage_node_id=?",
                String.class, node.getId());
        try {
            if ("LOCAL".equals(node.getProviderType())) {
                var path = Path.of(address);
                if (roots.stream().map(Path::of).map(Path::normalize).anyMatch(root -> root.startsWith(path))
                        || !record.getExpectedContentHash().equals(directoryFingerprint(path))) {
                    record.setStatus(TrashFile.STATUS_RELEASED);
                    return false;
                }
                Files.delete(path);
            } else {
                var adapter = adapters.getAdapter(node.getProviderType());
                boolean libraryDirectory = roots.stream().map(root -> adapter.canonicalPath(node, root).replaceAll("/+$", ""))
                        .anyMatch(root -> root.equals(address) || root.startsWith(address + "/"));
                if (libraryDirectory || !adapter.deleteEmptyDirectory(node, address, record.getExpectedContentHash())) {
                    record.setStatus(TrashFile.STATUS_RELEASED);
                    return false;
                }
            }
        } catch (DirectoryNotEmptyException changed) {
            record.setStatus(TrashFile.STATUS_RELEASED);
            return false;
        } catch (NoSuchFileException absent) {
            // An already absent directory also satisfies the confirmed cleanup.
        } catch (IOException unavailable) {
            throw new IllegalStateException("归档空目录暂时无法清理", unavailable);
        }
        record.setStatus("DELETED");
        record.setDeletedAt(LocalDateTime.now());
        return true;
    }

    private boolean hasLocalAliasReference(String address) {
        var target=Path.of(address);
        if (!java.nio.file.Files.exists(target)) return false;
        String sql="""
            SELECT f.remote_path FROM asset_files f JOIN storage_nodes n ON n.id=f.storage_node_id WHERE n.provider_type='LOCAL'
            UNION SELECT a.relative_path FROM asset_attachments a JOIN storage_nodes n ON n.id=a.storage_node_id WHERE n.provider_type='LOCAL'
            UNION SELECT b.resource_address FROM cover_background_resources b JOIN storage_nodes n ON n.id=b.storage_node_id WHERE n.provider_type='LOCAL'
            """;
        // A transactional cursor bounds heap usage even for a large library. Keep alias checks exact.
        try(var paths=jdbc.queryForStream(connection->{var statement=connection.prepareStatement(sql);statement.setFetchSize(128);return statement;},(r,n)->r.getString(1))) {
            var iterator=paths.iterator();
            while(iterator.hasNext()) {
                String path=iterator.next();
                Path reference=Path.of(path);
                if (java.nio.file.Files.exists(reference) && java.nio.file.Files.isSameFile(target,reference)) return true;
            }
            return false;
        } catch (Exception unverifiable) {
            throw new IllegalStateException("本地产物引用无法核对，保留文件");
        }
    }

    private void verifyMoveTarget(TrashFile record) {
        var node=nodes.findById(record.getMoveTargetNodeId())
                .orElseThrow(()->new IllegalStateException("移动目标连接不可用，保留来源"));
        Long owned=jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE storage_node_id=? AND remote_path=? AND content_hash=?",
                Long.class,node.getId(),record.getMoveTargetPath(),record.getExpectedContentHash());
        if (owned==null || owned==0 || !record.getExpectedContentHash().equals(capture(node,record.getMoveTargetPath())))
            throw new IllegalStateException("移动目标关联或内容无法验证，保留来源");
    }

    private boolean hasRemoteConnectionReference(StorageNode node,String address) {
        var owners=jdbc.queryForList("""
            SELECT storage_node_id FROM asset_files WHERE remote_path=?
            UNION SELECT storage_node_id FROM asset_attachments WHERE relative_path=?
            UNION SELECT storage_node_id FROM cover_background_resources WHERE resource_address=?
            """,UUID.class,address,address,address);
        for (UUID id:owners) {
            var other=nodes.findById(id).orElseThrow(()->new IllegalStateException("资源引用连接无法核对"));
            if (adapters.sameRemoteConnection(node,other)) return true;
            // Endpoint aliases/account-scoped connections cannot always be proven distinct.
            // Prefer a retained intent over deleting a remotely shared same-address object.
            if (!"LOCAL".equals(other.getProviderType())) return true;
        }
        return false;
    }
}
