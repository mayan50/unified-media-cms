package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.dto.StorageNodeResponse;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.pipeline.core.ConnectionTestResult;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.security.resolve.SecretConfigWriteService;
import com.unifiedmedia.cms.security.resolve.SecretFieldUpdate;
import com.unifiedmedia.cms.security.resolve.SecretUpdateAction;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import com.unifiedmedia.cms.storage.spi.StorageProviderDefinition;
import com.unifiedmedia.cms.storage.spi.StorageRequestRateLimit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class StorageService {

    /** 默认自动切换阈值：5 GB */
    private static final long DEFAULT_AUTO_SWITCH_THRESHOLD = 5L * 1024 * 1024 * 1024;

    /** Trash 文件待清理状态 */
    private static final String TRASH_STATUS_PENDING = "PENDING";

    private final StorageNodeRepository storageNodeRepository;
    private final AssetFileRepository assetFileRepository;
    private final AssetAttachmentRepository attachmentRepository;
    private final TrashFileRepository trashFileRepository;
    private final StorageRoutingRepository storageRoutingRepository;
    private final SysOpsJobRepository sysOpsJobRepository;
    private final ObjectMapper objectMapper;
    private final StorageAdapterRegistry adapterRegistry;
    private final StorageProviderRegistry providerRegistry;
    private final SecretConfigWriteService secretConfigWriteService;
    private final StorageCredentialPolicy storageCredentialPolicy;
    private final StorageCapacityDisplayCache capacities;

    @Transactional(readOnly = true)
    public List<StorageNode> getAllNodes() {
        return storageNodeRepository.findAll();
    }

    @Transactional(readOnly = true)
    public StorageNode getNode(UUID id) {
        return storageNodeRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Storage node not found: " + id));
    }

    @Transactional(readOnly = true)
    public List<StorageNodeResponse> getAllNodeResponses() {
        return storageNodeRepository.findAll().stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public StorageNodeResponse getNodeResponse(UUID id) {
        return toResponse(getNode(id));
    }

    @Transactional
    public StorageNode createNode(String name, String providerType, Map<String, Object> connectionConfig,
                                   Map<String, SecretFieldUpdate> credentialUpdates,
                                   Boolean isReadonly, Boolean autoCreateBucket) {
        return createNode(name,providerType,connectionConfig,credentialUpdates,isReadonly,autoCreateBucket,null);
    }

    @Transactional
    public StorageNode createNode(String name,String providerType,Map<String,Object> connectionConfig,
            Map<String,SecretFieldUpdate> credentialUpdates,Boolean isReadonly,Boolean autoCreateBucket,Long autoSwitchThreshold) {
        validateProviderType(providerType);
        Map<String, Object> protectedConfig = buildProtectedConfig(
                providerType, connectionConfig, credentialUpdates, Map.of(), true, false);
        validateConnectionConfig(providerType, protectedConfig);
        stampRateLimitRevision(providerType, protectedConfig, Map.of());

        StorageNode node = StorageNode.builder()
                .name(name)
                .providerType(providerType)
                .connectionConfig(serializeJson(protectedConfig))
                .isReadonly(Boolean.TRUE.equals(isReadonly)||!storageCredentialPolicy.definition(providerType).capabilities().contains(com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.WRITE))
                .autoSwitchThreshold(autoSwitchThreshold==null?DEFAULT_AUTO_SWITCH_THRESHOLD:autoSwitchThreshold)
                .build();
        node = storageNodeRepository.save(node);

        // MinIO/S3 自动创建桶
        if (autoCreateBucket != null && autoCreateBucket
                && (storageCredentialPolicy.definition(providerType).capabilities().contains(com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.CREATE_CONTAINER))) {
            try {
                StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
                boolean created = adapter.ensureBucket(node);
                if (created) {
                    log.info("[StorageService] Auto-created bucket for node: id={}, name={}", node.getId(), name);
                }
            } catch (Exception e) {
                log.error("[StorageService] Failed to auto-create bucket for node: id={}, name={}", node.getId(), name, e);
                // 桶创建失败不阻止节点创建，但标记为维护状态
                node.setIsMaintaining(true);
                node = storageNodeRepository.save(node);
            }
        }

        return node;
    }

    /**
     * 测试存储节点连通性。
     */
    public ConnectionTestResult testConnection(UUID nodeId) {
        StorageNode node = getNode(nodeId);
        StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
        return adapter.testConnection(node);
    }

    @Transactional
    public StorageNode updateNode(UUID id, String name, String providerType,
                                   Map<String, Object> connectionConfig,
                                   Map<String, SecretFieldUpdate> credentialUpdates, Boolean isReadonly,
                                   Long autoSwitchThreshold) {
        StorageNode node = storageNodeRepository.lockResourceConnection(id)
                .orElseThrow(() -> new IllegalArgumentException("Storage node not found: " + id));

        // 检查 providerType 变更限制：有文件的节点禁止修改
        if (providerType != null && !providerType.equals(node.getProviderType())) {
            long fileCount = assetFileRepository.countByStorageNodeId(id);
            long attCount = attachmentRepository.countByStorageNodeId(id);
            if (fileCount > 0 || attCount > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "无法修改存储类型：该节点上仍有 " + (fileCount + attCount) + " 个文件。请先迁移所有数据后再修改。");
            }
        }

        String oldProviderType = node.getProviderType();
        String finalProviderType = providerType != null ? providerType : oldProviderType;
        boolean providerChanged = !finalProviderType.equals(oldProviderType);
        Map<String, Object> ordinaryConfig = connectionConfig != null
                ? connectionConfig
                : storageCredentialPolicy.publicConfig(oldProviderType, node.getConfig());
        boolean identityChanged = providerChanged;
        for (String key : storageCredentialPolicy.definition(finalProviderType).identityFields()) {
            if (!java.util.Objects.equals(ordinaryConfig.get(key), node.getConfig().get(key))) identityChanged = true;
        }
        if (identityChanged && (assetFileRepository.countByStorageNodeId(id) > 0
                || attachmentRepository.countByStorageNodeId(id) > 0 || storageNodeRepository.hasResourceReferences(id))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该连接仍被文件或工作流引用，不能更换服务入口或桶；请新建连接并明确迁移位置");
        }
        Map<String, Object> protectedConfig = buildProtectedConfig(
                finalProviderType, ordinaryConfig, credentialUpdates, node.getConfig(), false, providerChanged);
        validateConnectionConfig(finalProviderType, protectedConfig);
        stampRateLimitRevision(finalProviderType, protectedConfig, node.getConfig());

        if (name != null) node.setName(name);
        node.setProviderType(finalProviderType);
        node.setConnectionConfig(serializeJson(protectedConfig));
        if (isReadonly != null) node.setIsReadonly(isReadonly);
        if(!storageCredentialPolicy.definition(finalProviderType).capabilities().contains(com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.WRITE))node.setIsReadonly(true);
        if (autoSwitchThreshold != null) node.setAutoSwitchThreshold(autoSwitchThreshold);
        StorageNode saved = storageNodeRepository.save(node);
        // 连接身份/登录状态变化后，旧容量的展示结果不能继续回显。
        capacities.invalidate(id);
        if (protectedConfig.containsKey(StorageRequestRateLimit.REVISION)) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        adapterRegistry.getAdapter(finalProviderType).applyRequestRateLimit(saved);
                    } catch (RuntimeException failure) {
                        // Saving succeeded. New adapters also load the committed policy on their first request.
                        log.warn("Storage rate limit notification deferred: node={}, error={}", id,
                                failure.getClass().getSimpleName());
                    }
                }
            });
        }
        return saved;
    }

    private void stampRateLimitRevision(String providerType, Map<String, Object> target, Map<String, Object> previous) {
        if (!storageCredentialPolicy.definition(providerType).capabilities()
                .contains(StorageProviderDefinition.Capability.REQUEST_RATE_LIMIT)) {
            return;
        }
        long prev = StorageRequestRateLimit.revisionOf(previous);
        long next = Math.max(System.currentTimeMillis(), prev + 1L);
        target.put(StorageRequestRateLimit.REVISION, next);
    }

    @Transactional
    public StorageNode updateAutoSwitchThreshold(UUID id, Long threshold) {
        StorageNode node = storageNodeRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Storage node not found: " + id));
        node.setAutoSwitchThreshold(threshold);
        return storageNodeRepository.save(node);
    }


    public StorageNodeResponse toResponse(StorageNode node) {
        var providerDef = providerRegistry.find(node.getProviderType()).orElse(null);
        String providerLabel = providerDef != null ? providerDef.label() : null;
        String providerIcon = providerDef != null ? providerDef.icon() : null;
        if(!storageCredentialPolicy.available(node.getProviderType()))return StorageNodeResponse.builder()
            .id(node.getId()).name(node.getName()).providerType(node.getProviderType())
            .providerLabel(providerLabel).providerIcon(providerIcon)
            .providerAvailable(false).localZeroCopy(false).cloudStorage(true)
            .connectionConfig(Map.of()).credentialStates(Map.of()).isReadonly(node.getIsReadonly()).isMaintaining(node.getIsMaintaining())
            .sourceFileOperationsSupported(false).sourceDirectoryOperationsSupported(false).autoSwitchThreshold(node.getAutoSwitchThreshold()).createdAt(node.getCreatedAt()).build();
        Map<String, Object> persisted = node.getConfig();
        StorageCredentialPolicy.ProviderSchema schema = storageCredentialPolicy.schema(node.getProviderType());
        Map<String, Boolean> states = new LinkedHashMap<>();
        for (String field : schema.sensitiveFields()) {
            states.put(field, storageCredentialPolicy.credentialConfigured(
                    node.getProviderType(), field, persisted.get(field)));
        }
        StorageAdapter adapter = safeAdapter(node.getProviderType());
        boolean localZeroCopy = adapter != null && adapter.isLocalZeroCopy();
        boolean cloudStorage = adapter != null ? adapter.isCloudStorage() : !"LOCAL".equals(node.getProviderType()) && !"WEBDAV".equals(node.getProviderType());
        boolean sourceMutation = adapter != null && adapter.supportsSourceMutation();
        return StorageNodeResponse.builder()
                .id(node.getId())
                .name(node.getName())
                .providerType(node.getProviderType())
                .providerLabel(providerLabel)
                .providerIcon(providerIcon)
                .providerAvailable(true)
                .localZeroCopy(localZeroCopy)
                .cloudStorage(cloudStorage)
                .connectionConfig(storageCredentialPolicy.publicConfig(node.getProviderType(), persisted))
                .credentialStates(states)
                .isReadonly(node.getIsReadonly())
                .isMaintaining(node.getIsMaintaining())
                .sourceFileOperationsSupported(sourceMutation)
                .sourceDirectoryOperationsSupported(localZeroCopy && sourceMutation)
                .autoSwitchThreshold(node.getAutoSwitchThreshold())
                .createdAt(node.getCreatedAt())
                .build();
    }

    private StorageAdapter safeAdapter(String providerType) {
        try { return adapterRegistry.getAdapter(providerType); }
        catch (RuntimeException unavailable) { return null; }
    }

    /**
     * 删除节点 — 五条安全检查。
     */
    @Transactional
    public void deleteNode(UUID id) {
        StorageNode node = storageNodeRepository.lockResourceConnection(id)
                .orElseThrow(() -> new IllegalArgumentException("Storage node not found: " + id));

        // 1. asset_files 有记录？
        long fileCount = assetFileRepository.countByStorageNodeId(id);
        if (fileCount > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "无法删除：该节点上仍有 " + fileCount + " 个主文件。请先将所有主文件迁移到其他节点。");
        }

        // 2. asset_attachments 有记录？
        long attCount = attachmentRepository.countByStorageNodeId(id);
        if (attCount > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "无法删除：该节点上仍有 " + attCount + " 个附件。请先将所有附件迁移到其他节点。");
        }

        // 3. storage_routings 被引用？
        List<StorageRouting> routings = storageRoutingRepository.findAll();
        boolean referenced = routings.stream().anyMatch(r -> r.getPrimaryNode()!=null && r.getPrimaryNode().getId().equals(id));
        if (referenced) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "无法删除：该节点仍被存储路由规则引用。请先移除或修改引用此节点的路由规则。");
        }

        // 4. trash_files 有待清理文件？
        long trashCount = trashFileRepository.countByStorageNodeIdAndStatus(id, TRASH_STATUS_PENDING);
        if (trashCount > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "无法删除：该节点有 " + trashCount + " 个待清理的垃圾文件。请等待垃圾文件清理完成。");
        }

        // 5. 有活跃迁移 Job？
        boolean hasActiveJob = sysOpsJobRepository.existsActiveJobInvolvingNode(id.toString());
        if (hasActiveJob) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "无法删除：该节点有正在执行的迁移任务。请等待迁移任务完成。");
        }

        if (storageNodeRepository.hasResourceReferences(id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "无法删除：该连接仍被工作流、受管资源或资料库资源位置引用，请先处理相关引用。");
        }

        storageNodeRepository.deleteById(id);
        capacities.invalidate(id);
        log.info("[StorageService] Storage node deleted: id={}, name={}", id, node.getName());
    }

    @Transactional(readOnly = true)
    public List<VfsFile> browseNode(UUID nodeId, String path) {
        return browseNode(nodeId,path,false);
    }
    /** 单次浏览条目预算：任何存储超预算都按 DIRECTORY_TOO_LARGE 统一拒绝并报数，避免巨型列表拖垮前端与存储限流。 */
    private static final long BROWSE_ENTRY_LIMIT = 10_000L;
    @Transactional(readOnly = true)
    public List<VfsFile> browseNode(UUID nodeId,String path,boolean refresh) {
        StorageNode node = getNode(nodeId);
        var adapter=adapterRegistry.getAdapter(node.getProviderType());
        if(refresh)adapter.refreshDirectory(node,path);
        var sample=adapter.listFiles(node, path, BROWSE_ENTRY_LIMIT);
        long size=sample.exactCount()!=null?sample.exactCount():sample.atLeast()!=null?sample.atLeast():sample.entries().size();
        if(size>BROWSE_ENTRY_LIMIT||sample.truncated()&&size>=BROWSE_ENTRY_LIMIT)
            throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(
                com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.DIRECTORY_TOO_LARGE,
                "目录约有 "+size+" 项，超过单次浏览上限 "+BROWSE_ENTRY_LIMIT+"，未加载文件列表");
        return sample.entries();
    }
    @Transactional(readOnly = true)
    public List<StorageAdapter.DirectoryBreadcrumb> directoryBreadcrumbs(UUID nodeId,String path) {
        StorageNode node=getNode(nodeId);
        return adapterRegistry.getAdapter(node.getProviderType()).directoryBreadcrumbs(node,path);
    }

    /**
     * 目录浏览器「新建文件夹」：用户显式创建目录，与写入时的自动建目录解耦。
     * 只读/维护中如实拒绝；适配器未实现（如云盘插件暂未接入建目录 API）按 501 语义上抛，前端如实提示。
     */
    public String createNodeDirectory(UUID nodeId,String path) {
        StorageNode node=getNode(nodeId);
        if(Boolean.TRUE.equals(node.getIsReadonly())||Boolean.TRUE.equals(node.getIsMaintaining()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"存储节点只读或正在维护，不能创建目录");
        if(path==null||path.isBlank()||!path.startsWith("/"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"目录路径不能为空且必须是绝对路径");
        var adapter=adapterRegistry.getAdapter(node.getProviderType());
        try {
            adapter.createDirectory(node,path);
            return adapter.canonicalPath(node,path);
        }catch(UnsupportedOperationException unimplemented) {
            throw new ResponseStatusException(HttpStatus.NOT_IMPLEMENTED,"该存储类型暂不支持在线新建文件夹");
        }
    }

    /**
     * 获取所有存储节点的容量展示指标 + 资产分类统计。
     * 容量走展示短时缓存（默认5分钟）；发布前校验仍用实时探针。
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getStorageNodeStats() {
        return getStorageNodeStats(false);
    }

    /** refresh=true 由手动刷新触发，绕过展示缓存 TTL 重查。 */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getStorageNodeStats(boolean refresh) {
        List<StorageNode> nodes = storageNodeRepository.findAll();
        Map<UUID, StorageCapacityService.Capacity> measured = capacities.readAll(nodes, refresh);
        List<Map<String, Object>> result = new ArrayList<>();

        for (StorageNode node : nodes) {
            Map<String, Object> stats = new LinkedHashMap<>();
            stats.put("nodeId", node.getId().toString());
            stats.put("nodeName", node.getName());
            stats.put("providerType", node.getProviderType());
            stats.put("autoSwitchThreshold", node.getAutoSwitchThreshold());
            stats.put("isReadonly", node.getIsReadonly());
            stats.put("isMaintaining", node.getIsMaintaining());

            stats.put("metrics", measured.get(node.getId()));

            List<Object[]> fileStats = assetFileRepository.countByStorageNodeIdGroupByMediaType(node.getId());
            List<Map<String, Object>> categoryStats = new ArrayList<>();
            for (Object[] row : fileStats) {
                categoryStats.add(Map.of(
                        "mediaType", row[0] != null ? row[0].toString() : "UNKNOWN",
                        "fileCount", row[1],
                        "totalSize", row[2]
                ));
            }
            stats.put("categoryStats", categoryStats);

            List<Object[]> attStats = attachmentRepository.countByStorageNodeIdGroupByRole(node.getId());
            List<Map<String, Object>> attachmentStats = new ArrayList<>();
            for (Object[] row : attStats) {
                attachmentStats.add(Map.of(
                        "role", row[0] != null ? row[0].toString() : "UNKNOWN",
                        "count", row[1],
                        "totalSize", row[2]
                ));
            }
            stats.put("attachmentStats", attachmentStats);

            long trashPendingCount = trashFileRepository.countByStorageNodeIdAndStatus(node.getId(), TRASH_STATUS_PENDING);
            long trashPendingSize = trashFileRepository.sumPendingSizeByNode(node.getId(), TRASH_STATUS_PENDING);
            stats.put("trashPendingCount", trashPendingCount);
            stats.put("trashPendingSize", trashPendingSize);

            result.add(stats);
        }

        return result;
    }

    /** WS 推送复用页面同一份展示缓存，避免每 10 秒绕过 TTL 重新探测。 */
    public List<Map<String, Object>> getStorageMetricsOnly() {
        List<StorageNode> nodes = storageNodeRepository.findAll();
        Map<UUID, StorageCapacityService.Capacity> measured = capacities.readAll(nodes, false);
        List<Map<String, Object>> result = new ArrayList<>();
        for (StorageNode node : nodes) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("nodeId", node.getId().toString());
            entry.put("metrics", measured.get(node.getId()));
            result.add(entry);
        }
        return result;
    }

    /**
     * 缓存管理入口：容量展示缓存的用途、有效状态与条目数。
     * 只报告展示查询的键与时间，不伪造精确内存占用；发布前实时探针不在其中。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getCapacityDisplayCacheSummary() {
        List<StorageNode> nodes = storageNodeRepository.findAll();
        Map<UUID, String> names = new LinkedHashMap<>();
        for (StorageNode node : nodes) names.put(node.getId(), node.getName());
        var summary = capacities.summary();
        List<Map<String, Object>> items = new ArrayList<>();
        for (var item : summary.items()) {
            String nodeName = names.get(item.nodeId());
            if (nodeName == null) {
                // 节点已被删除但条目尚未显式失效时清掉，避免管理页显示不可达条目。
                capacities.invalidate(item.nodeId());
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("nodeId", item.nodeId().toString());
            entry.put("nodeName", nodeName);
            entry.put("state", item.state());
            entry.put("attemptedAt", item.attemptedAt());
            entry.put("capturedAt", item.capturedAt());
            entry.put("expiresAt", item.expiresAt());
            entry.put("stale", item.stale());
            entry.put("refreshFailed", item.refreshFailed());
            items.add(entry);
        }
        items.sort(Comparator.comparing(item -> String.valueOf(item.get("nodeName"))));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ttlSeconds", summary.ttlSeconds());
        result.put("entries", items.size());
        result.put("validEntries", items.stream().filter(item -> "VALID".equals(item.get("state"))).count());
        result.put("expiredEntries", items.stream().filter(item -> "EXPIRED".equals(item.get("state"))).count());
        result.put("items", items);
        return result;
    }

    /** 清理容量展示结果；传 null 表示全部清理。只影响展示查询，发布前校验仍实时探测。 */
    public void clearCapacityDisplayCache(UUID nodeId) {
        if (nodeId == null) capacities.invalidateAll();
        else capacities.invalidate(nodeId);
    }

    /**
     * 校验 providerType 必须是合法枚举值。
     */
    private void validateProviderType(String providerType) {
        if (providerType == null || providerType.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "providerType is required");
        }
        try {storageCredentialPolicy.definition(providerType);}
        catch(IllegalArgumentException unavailable){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"存储提供方未安装或不可用");}
    }

    /**
     * 把普通连接字段与显式凭据更新合并为可持久化配置。
     * 整个方法由 create/update 的外层 @Transactional 包围，secret 与业务配置原子提交。
     */
    private Map<String, Object> buildProtectedConfig(
            String providerType,
            Map<String, Object> ordinaryInput,
            Map<String, SecretFieldUpdate> credentialUpdates,
            Map<String, Object> existingPersisted,
            boolean creating,
            boolean providerChanged) {
        validateProviderType(providerType);
        StorageCredentialPolicy.ProviderSchema schema = storageCredentialPolicy.schema(providerType);
        Map<String, Object> result = new LinkedHashMap<>(
                storageCredentialPolicy.validateOrdinaryConfig(providerType, ordinaryInput));

        Map<String, SecretFieldUpdate> updates =
                credentialUpdates != null ? credentialUpdates : Map.of();
        for (String field : updates.keySet()) {
            storageCredentialPolicy.validateCredentialField(providerType, field);
        }

        Map<String, Object> credentialBase = providerChanged ? Map.of() : existingPersisted;
        for (String field : schema.sensitiveFields()) {
            SecretFieldUpdate update = updates.get(field);

            if (creating || providerChanged) {
                if (update == null) {
                    if (schema.requiredCredentials().contains(field)) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                "创建或切换该存储类型时缺少必需凭据");
                    }
                    continue;
                }
                if (update.action() == SecretUpdateAction.KEEP) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            creating ? "创建存储节点时不能使用 KEEP"
                                    : "切换存储类型时不能保留旧类型凭据");
                }
            } else if (update == null) {
                update = SecretFieldUpdate.keep();
            }

            Map<String, Object> protectedValue =
                    secretConfigWriteService.protectForUpdate(credentialBase.get(field), update);
            if (protectedValue != null) {
                result.put(field, protectedValue);
            }
        }

        for (String required : schema.requiredCredentials()) {
            if (!storageCredentialPolicy.credentialConfigured(
                    providerType, required, result.get(required))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "该存储类型缺少必需凭据");
            }
        }

        return result;
    }

    /**
     * 校验 connectionConfig 必填字段。
     * S3/MinIO: bucket 必填
     * WebDAV: url 必填
     * LOCAL: 无必填字段
     */
    private void validateConnectionConfig(String providerType, Map<String, Object> config) {
        var values=config==null?Map.<String,Object>of():config;
        var ordinary=storageCredentialPolicy.publicConfig(providerType,values);var configured=new HashSet<String>();
        for(String key:storageCredentialPolicy.schema(providerType).sensitiveFields())if(storageCredentialPolicy.credentialConfigured(providerType,key,values.get(key)))configured.add(key);
        try{storageCredentialPolicy.validateConfiguration(providerType,ordinary,configured);}
        catch(IllegalArgumentException invalid){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,invalid.getMessage());}
    }

    private String serializeJson(Object value) {
        if (value == null) return null;
        if (value instanceof String s) return s;
        try { return objectMapper.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalArgumentException("存储连接配置无法安全序列化"); }
    }
}
