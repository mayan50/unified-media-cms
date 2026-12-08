package com.unifiedmedia.cms.content.cover;

import com.unifiedmedia.cms.content.BookContentLocation;
import com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.InputStream;
import java.util.UUID;

/** Resource catalog and durable publication/cleanup intent. */
@Service
public class CoverBackgroundService {
    private final BookContentLocation location;
    private final CoverBackgroundStorage storage;
    private final PublicationTargetLock targets;
    private final StorageNodeRepository nodes;
    private final JdbcTemplate jdbc;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;
    private final TransactionTemplate transaction;
    private final CoverBackgroundReferences references;

    public CoverBackgroundService(BookContentLocation location, CoverBackgroundStorage storage,
            PublicationTargetLock targets, StorageNodeRepository nodes, JdbcTemplate jdbc,
            PlatformTransactionManager manager, com.fasterxml.jackson.databind.ObjectMapper mapper,
            CoverBackgroundReferences references) {
        this.location = location; this.storage = storage; this.targets = targets;
        this.nodes = nodes; this.jdbc = jdbc; this.transaction = new TransactionTemplate(manager);
        this.mapper = mapper;
        this.references=references;
    }

    public record Resource(UUID id, UUID storageNodeId, String root, String address, String displayName,
                           String hash, long bytes, int sourceWidth, int sourceHeight) {
        @Override public String toString() { return "CoverBackgroundResource{id=" + id + ", locator=***}"; }
    }

    /** Public catalog data never exposes storage addresses or connection configuration. */
    public record Entry(UUID id,String name,long bytes,int width,int height) {}
    public java.util.List<Entry> list() {
        return jdbc.query("SELECT id,display_name,stored_bytes,source_width,source_height FROM cover_background_resources ORDER BY created_at DESC,id",
            (rs,index)->new Entry(rs.getObject("id",UUID.class),rs.getString("display_name"),rs.getLong("stored_bytes"),
                rs.getInt("source_width"),rs.getInt("source_height")));
    }

    public Resource upload(InputStream upload, String displayName) {
        if (displayName == null || displayName.isBlank() || displayName.length() > 1024
                || displayName.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("背景图片名称为空、过长或包含不支持字符");
        var prepared = CoverBackgroundCodec.prepare(upload);
        var target = location.localBackgroundTarget();
        UUID id = UUID.randomUUID(), journal = UUID.randomUUID();
        String address = StoragePaths.join(target.node(), target.directory(), "cover-backgrounds/" + id + "/background.png");
        var resource = new Resource(id, target.node().getId(), target.directory(), address, displayName.strip(),
                prepared.hash(), prepared.png().length, prepared.sourceWidth(), prepared.sourceHeight());
        // The reservation spans physical write and final association; cleanup takes the same lock.
        targets.run(target.node(), address, () -> {
            transaction.executeWithoutResult(status -> {
                var current = jdbc.queryForList("SELECT provider_type,connection_config,is_readonly,is_maintaining FROM storage_nodes WHERE id=? FOR UPDATE",
                        target.node().getId());
                if (current.size()!=1) throw new IllegalStateException("背景存储连接不存在");
                var row=current.get(0);
                try {
                    if (!target.node().getProviderType().equals(row.get("provider_type"))
                            || !mapper.readTree(target.node().getConnectionConfig()).equals(mapper.readTree(row.get("connection_config").toString()))
                            || Boolean.TRUE.equals(row.get("is_readonly")) || Boolean.TRUE.equals(row.get("is_maintaining")))
                        throw new IllegalStateException("背景存储连接已改变或不可写入，请重试");
                } catch (java.io.IOException invalid) {throw new IllegalStateException("背景存储连接配置无法核对");}
                jdbc.update("""
                INSERT INTO trash_files(id,storage_node_id,file_path,file_size,source,status,expected_content_hash,created_at)
                VALUES(?,?,?,?,'MANAGED_ARTIFACT','STAGED',?,CURRENT_TIMESTAMP)
                """, journal, resource.storageNodeId(), address, resource.bytes(), resource.hash());
            });
            try {
                storage.upload(target.node(), resource.root(), address, prepared);
                transaction.executeWithoutResult(status -> {
                    jdbc.update("""
                        INSERT INTO cover_background_resources(id,storage_node_id,resource_root,resource_address,
                            display_name,content_hash,stored_bytes,source_width,source_height)
                        VALUES(?,?,?,?,?,?,?,?,?)
                        """, id, resource.storageNodeId(), resource.root(), address, resource.displayName(), resource.hash(),
                            resource.bytes(), resource.sourceWidth(), resource.sourceHeight());
                    if (jdbc.update("UPDATE trash_files SET status='RETAINED' WHERE id=? AND status='STAGED'", journal) != 1)
                        throw new IllegalStateException("背景资源发布记录不完整");
                });
            } catch (RuntimeException failure) {
                // If this cannot commit, startup recovery still owns the independently saved STAGED intent.
                try { transaction.executeWithoutResult(status -> jdbc.update(
                        "UPDATE trash_files SET status='PENDING' WHERE id=? AND status='STAGED'", journal)); }
                catch (RuntimeException cleanupUnavailable) { failure.addSuppressed(cleanupUnavailable); }
                throw failure;
            }
        });
        return resource;
    }

    public CoverBackgroundCodec.Prepared read(UUID id) {
        // Rendering is normally outside a DB transaction. Old remote references become local
        // without changing their resource ID, style settings or frozen run identity.
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())ensureLocal(id);
        return transaction.execute(status -> {
            var rows = jdbc.query("SELECT * FROM cover_background_resources WHERE id=? FOR SHARE", (rs, index) ->
                    new Resource(rs.getObject("id", UUID.class), rs.getObject("storage_node_id", UUID.class),
                            rs.getString("resource_root"), rs.getString("resource_address"), rs.getString("display_name"),
                            rs.getString("content_hash"), rs.getLong("stored_bytes"), rs.getInt("source_width"), rs.getInt("source_height")), id);
            if (rows.isEmpty()) throw new IllegalArgumentException("封面背景资源不存在");
            var row = rows.get(0);
            var node = nodes.findById(row.storageNodeId()).orElseThrow(() ->
                    new CoverBackgroundStorage.ResourceException(CoverBackgroundStorage.ResourceException.State.UNAVAILABLE));
            return storage.read(node, row.root(), row.address(), row.hash(), row.bytes(), row.sourceWidth(), row.sourceHeight());
        });
    }

    public void ensureLocal(UUID id) {
        var selected=transaction.execute(status->metadata(id,false));
        var source=nodes.findById(selected.storageNodeId()).orElseThrow(()->new CoverBackgroundStorage.ResourceException(CoverBackgroundStorage.ResourceException.State.UNAVAILABLE));
        if("LOCAL".equals(source.getProviderType()))return;
        var prepared=storage.read(source,selected.root(),selected.address(),selected.hash(),selected.bytes(),selected.sourceWidth(),selected.sourceHeight());
        var destination=location.localBackgroundTarget();
        String address=StoragePaths.join(destination.node(),destination.directory(),"cover-backgrounds/"+id+"/background.png");
        UUID journal=UUID.randomUUID();
        targets.run(destination.node(),address,()->{
            var latest=transaction.execute(status->metadata(id,false));
            if(latest.storageNodeId().equals(destination.node().getId())&&latest.address().equals(address))return;
            if(!latest.storageNodeId().equals(selected.storageNodeId())||!latest.address().equals(selected.address())||!latest.hash().equals(selected.hash()))
                throw new IllegalStateException("背景资源位置已变化，请重试");
            transaction.executeWithoutResult(status->jdbc.update("""
                INSERT INTO trash_files(id,storage_node_id,file_path,file_size,source,status,expected_content_hash,created_at)
                VALUES(?,?,?,?,'MANAGED_ARTIFACT','STAGED',?,CURRENT_TIMESTAMP)
                """,journal,destination.node().getId(),address,selected.bytes(),selected.hash()));
            try {
                storage.upload(destination.node(),destination.directory(),address,prepared);
                storage.read(destination.node(),destination.directory(),address,selected.hash(),selected.bytes(),selected.sourceWidth(),selected.sourceHeight());
                transaction.executeWithoutResult(status->{
                    var current=metadata(id,true);
                    if(!current.storageNodeId().equals(selected.storageNodeId())||!current.address().equals(selected.address())||!current.hash().equals(selected.hash()))
                        throw new IllegalStateException("背景资源位置已变化，请重试");
                    jdbc.update("UPDATE cover_background_resources SET storage_node_id=?,resource_root=?,resource_address=? WHERE id=?",
                        destination.node().getId(),destination.directory(),address,id);
                    jdbc.update("UPDATE trash_files SET status='RETAINED' WHERE id=? AND status='STAGED'",journal);
                    // Only an existing system-owned retained copy is queued; never the upload's original.
                    jdbc.update("UPDATE trash_files SET status='PENDING' WHERE source='MANAGED_ARTIFACT' AND status='RETAINED' AND storage_node_id=? AND file_path=? AND expected_content_hash=?",
                        selected.storageNodeId(),selected.address(),selected.hash());
                });
            }catch(RuntimeException failure){
                try{transaction.executeWithoutResult(status->jdbc.update("UPDATE trash_files SET status='PENDING' WHERE id=? AND status='STAGED'",journal));}
                catch(RuntimeException recovery){failure.addSuppressed(recovery);}throw failure;
            }
        });
    }

    /** Physical cleanup is deferred to the existing hash-checked reclaimer. */
    public UUID remove(UUID id) {
        var selected=transaction.execute(status->metadata(id,false));
        var node=nodes.findById(selected.storageNodeId()).orElseThrow(()->new IllegalStateException("背景存储连接不存在"));
        UUID journal=UUID.randomUUID();
        targets.run(node,selected.address(),()->transaction.executeWithoutResult(status->{
            var current=metadata(id,true);
            if(references.usage(id).inUse()) throw new IllegalArgumentException("背景仍被配置、处理记录或封面使用，不能删除");
            jdbc.update("""
                INSERT INTO trash_files(id,storage_node_id,file_path,file_size,source,status,expected_content_hash,created_at)
                VALUES(?,?,?,?,'MANAGED_ARTIFACT','PENDING',?,CURRENT_TIMESTAMP)
                """,journal,current.storageNodeId(),current.address(),current.bytes(),current.hash());
            if(jdbc.update("DELETE FROM cover_background_resources WHERE id=?",id)!=1)
                throw new IllegalStateException("背景资源删除未完成");
        }));
        return journal;
    }

    private Resource metadata(UUID id,boolean exclusive) {
        var rows=jdbc.query("SELECT * FROM cover_background_resources WHERE id=?"+(exclusive?" FOR UPDATE":""),(rs,index)->
            new Resource(rs.getObject("id",UUID.class),rs.getObject("storage_node_id",UUID.class),
                rs.getString("resource_root"),rs.getString("resource_address"),rs.getString("display_name"),
                rs.getString("content_hash"),rs.getLong("stored_bytes"),rs.getInt("source_width"),rs.getInt("source_height")),id);
        if(rows.isEmpty()) throw new IllegalArgumentException("封面背景资源不存在");
        return rows.get(0);
    }

    /** Pin identity until a caller's configuration/run transaction commits. Offline storage is not absence. */
    public void require(UUID id) {
        if(id==null) return;
        transaction.executeWithoutResult(status -> {
            if(jdbc.queryForList("SELECT id FROM cover_background_resources WHERE id=? FOR SHARE",UUID.class,id).isEmpty())
                throw new IllegalArgumentException("封面背景资源不存在，请重新选择背景");
        });
    }
}
