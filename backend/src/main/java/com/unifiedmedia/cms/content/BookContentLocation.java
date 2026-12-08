package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import java.nio.file.Path;
import java.util.UUID;

/** Default persistent body location; separate from user output and evictable cache. */
@Component
public class BookContentLocation {
    private final JdbcTemplate jdbc;
    private final StorageNodeRepository nodes;
    private final TransactionTemplate independent;
    private final String directory;
    private final String backgroundDirectory;
    private final String configuredNode;
    private final com.unifiedmedia.cms.repository.AppSettingRepository settings;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;
    public static final String SETTING_KEY="managed_resource_location";
    public BookContentLocation(JdbcTemplate jdbc, StorageNodeRepository nodes, PlatformTransactionManager manager,
            com.unifiedmedia.cms.repository.AppSettingRepository settings,com.fasterxml.jackson.databind.ObjectMapper mapper,
            @Value("${cms.content.root:${cms.data-root}/content}") String root,
            @Value("${cms.content.storage-node-id:}") String configuredNode) {
        this.jdbc=jdbc; this.nodes=nodes; this.configuredNode=configuredNode;this.settings=settings;this.mapper=mapper;
        this.directory=configuredNode.isBlank() ? Path.of(root).toAbsolutePath().normalize().toString() : root;
        this.backgroundDirectory=Path.of(root).toAbsolutePath().normalize().toString();
        this.independent=new TransactionTemplate(manager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    public record Target(StorageNode node, String directory) {}
    public record Selection(UUID storageNodeId,String path,boolean overridden) {}

    /** Known resource destinations for a capacity read; never creates a node or changes settings. */
    public java.util.Set<String> capacityDirectories(StorageNode node) {
        var paths=new java.util.LinkedHashSet<String>();
        if(configuredNode.isBlank()?"BOOK_CONTENT".equals(node.getSystemUsage()):configuredNode.equals(node.getId().toString()))paths.add(directory);
        if("BOOK_COVER_BACKGROUND".equals(node.getSystemUsage()))paths.add(backgroundDirectory);
        settings.findBySettingKey(SETTING_KEY).ifPresent(setting->{
            var chosen=fromSnapshot(setting.getSettingValue());
            if(chosen.node().getId().equals(node.getId()))paths.add(chosen.directory());
        });
        return paths;
    }

    /** Resolve a frozen run destination; malformed snapshots never use today's setting. */
    public Target fromSnapshot(String json) {
        if(json==null) return null;
        try {
            var tree=mapper.readTree(json);
            if(!tree.isObject() || tree.size()!=2 || !tree.path("storageNodeId").isTextual() || !tree.path("path").isTextual())
                throw new IllegalArgumentException();
            var node=nodes.findById(UUID.fromString(tree.get("storageNodeId").asText())).orElseThrow();
            return new Target(node,com.unifiedmedia.cms.pipeline.storage.StoragePaths.directory(node,tree.get("path").asText()));
        } catch(Exception invalid) { throw new IllegalStateException("运行的资源位置快照不合法，未使用当前配置替代"); }
    }

    /** Select the destination for NEW resources. Persisted resources keep their own actual addresses. */
    public Selection selection() {
        var override=settings.findBySettingKey(SETTING_KEY);
        if (override.isPresent()) {
            try {
                var tree=mapper.readTree(override.get().getSettingValue());
                if (!tree.isObject() || tree.size()!=2 || !tree.path("storageNodeId").isTextual() || !tree.path("path").isTextual())
                    throw new IllegalArgumentException();
                UUID id=UUID.fromString(tree.get("storageNodeId").asText());String path=tree.get("path").asText();
                if (path.isBlank()) throw new IllegalArgumentException();
                return new Selection(id,path,true);
            } catch(Exception invalid) { throw new IllegalStateException("资源保存位置配置不合法，请在存储设置中重新保存"); }
        }
        return defaultSelection();
    }

    public Selection defaultSelection() {
        UUID id=independent.execute(status->defaultNodeId());
        return new Selection(id,directory,false);
    }

    private UUID defaultNodeId() {
        if (!configuredNode.isBlank()) return UUID.fromString(configuredNode);
        jdbc.update("""
            INSERT INTO storage_nodes(id,name,provider_type,connection_config,system_usage,is_readonly,is_maintaining,created_at)
            VALUES(?,'系统资源存储','LOCAL','{}','BOOK_CONTENT',false,false,CURRENT_TIMESTAMP)
            ON CONFLICT (system_usage) WHERE system_usage IS NOT NULL DO NOTHING
            """,UUID.randomUUID());
        return jdbc.queryForObject("SELECT id FROM storage_nodes WHERE system_usage='BOOK_CONTENT'",UUID.class);
    }

    public Target target() {
        var chosen=selection();
        return independent.execute(status -> {
            StorageNode node=nodes.findById(chosen.storageNodeId()).orElseThrow(() -> new IllegalStateException("资源存储连接不存在"));
            if (Boolean.TRUE.equals(node.getIsReadonly()) || Boolean.TRUE.equals(node.getIsMaintaining()))
                throw new IllegalStateException("资源存储当前不可写入");
            return new Target(node, com.unifiedmedia.cms.pipeline.storage.StoragePaths.directory(node,chosen.path()));
        });
    }

    /** Backgrounds are small formal local resources, regardless of the user's body destination. */
    public Target localBackgroundTarget() {
        return independent.execute(status->{
            jdbc.update("""
                INSERT INTO storage_nodes(id,name,provider_type,connection_config,system_usage,is_readonly,is_maintaining,created_at)
                VALUES(?,'内置封面背景','LOCAL','{}','BOOK_COVER_BACKGROUND',false,false,CURRENT_TIMESTAMP)
                ON CONFLICT (system_usage) WHERE system_usage IS NOT NULL DO NOTHING
                """,UUID.randomUUID());
            UUID id=jdbc.queryForObject("SELECT id FROM storage_nodes WHERE system_usage='BOOK_COVER_BACKGROUND'",UUID.class);
            var node=nodes.findById(id).orElseThrow();
            if(!"LOCAL".equals(node.getProviderType())||Boolean.TRUE.equals(node.getIsReadonly())||Boolean.TRUE.equals(node.getIsMaintaining()))
                throw new IllegalStateException("本地封面背景存储不可写入");
            return new Target(node,backgroundDirectory);
        });
    }
}
