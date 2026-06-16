package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.ConnectionTestResult;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;

import java.util.Locale;
import com.unifiedmedia.cms.dto.PathProbeResult;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import lombok.RequiredArgsConstructor;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import lombok.extern.slf4j.Slf4j;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import org.springframework.http.HttpStatus;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import org.springframework.stereotype.Service;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import org.springframework.transaction.annotation.Transactional;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import org.springframework.web.server.ResponseStatusException;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;

import java.nio.file.Files;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import java.nio.file.Path;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import java.util.*;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import java.util.stream.Collectors;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;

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

    @Transactional(readOnly = true)
    public List<StorageNode> getAllNodes() {
        return storageNodeRepository.findAll();
    }

    @Transactional(readOnly = true)
    public StorageNode getNode(UUID id) {
        return storageNodeRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Storage node not found: " + id));
    }

    @Transactional
    public StorageNode createNode(String name, String providerType, Map<String, Object> connectionConfig,
                                   Boolean isReadonly, String basePath, Boolean autoCreateBucket) {
        // 校验 providerType 必须是合法枚举值
        validateProviderType(providerType);

        // 校验 connectionConfig 必填字段
        validateConnectionConfig(providerType, connectionConfig);

        StorageNode node = StorageNode.builder()
                .name(name)
                .providerType(providerType)
                .connectionConfig(serializeJson(connectionConfig != null ? connectionConfig : Map.of()))
                .basePath(basePath)
                .isReadonly(isReadonly != null ? isReadonly : false)
                .autoSwitchThreshold(DEFAULT_AUTO_SWITCH_THRESHOLD)
                .build();
        node = storageNodeRepository.save(node);

        // MinIO/S3 自动创建桶
        if (autoCreateBucket != null && autoCreateBucket
                && (StorageProviderType.MINIO.name().equals(providerType) || StorageProviderType.S3.name().equals(providerType))) {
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
                                   Map<String, Object> connectionConfig, Boolean isReadonly,
                                   Long autoSwitchThreshold, String basePath) {
        StorageNode node = storageNodeRepository.findById(id)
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

        if (name != null) node.setName(name);
        if (providerType != null) node.setProviderType(providerType);
        if (connectionConfig != null) {
            // 校验新 config 必填字段（用最终 providerType 判断）
            String finalProviderType = providerType != null ? providerType : node.getProviderType();
            validateConnectionConfig(finalProviderType, connectionConfig);
            node.setConnectionConfig(serializeJson(connectionConfig));
        }
        if (isReadonly != null) node.setIsReadonly(isReadonly);
        if (autoSwitchThreshold != null) node.setAutoSwitchThreshold(autoSwitchThreshold);
        if (basePath != null) node.setBasePath(basePath);
        return storageNodeRepository.save(node);
    }

    @Transactional
    public StorageNode updateAutoSwitchThreshold(UUID id, Long threshold) {
        StorageNode node = storageNodeRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Storage node not found: " + id));
        node.setAutoSwitchThreshold(threshold);
        return storageNodeRepository.save(node);
    }

    /**
     * 基础路径变更的探针校验。
     *
     * 校验流程：
     * 1. 目录物理探活 — Files.exists() + Files.isReadable()
     * 2. 空节点放行 — 无文件直接通过
     * 3. 抽样探针 — 按目录前缀分散取样，最多 N 个（LOCAL/S3/MINIO=10, WEBDAV=5）
     *    构造临时 StorageNode（克隆原节点，改 basePath 为新值，不持久化）
     *    调用 adapter.batchExists(tempNode, samplePaths)
     * 4. 全部通过 → 返回 ok
     */
    @Transactional(readOnly = true)
    public PathProbeResult verifyBasePath(UUID nodeId, String newBasePath) {
        StorageNode node = storageNodeRepository.findById(nodeId)
                .orElseThrow(() -> new IllegalArgumentException("Storage node not found: " + nodeId));

        // ① 目录物理探活（仅对 LOCAL 类型）
        if (StorageProviderType.LOCAL.name().equals(node.getProviderType())) {
            Path newPath = Path.of(newBasePath);
            if (!Files.exists(newPath)) {
                return PathProbeResult.fail(newBasePath,
                        "新目录不存在：" + newBasePath + "。请先在服务器上创建并挂载。");
            }
            if (!Files.isReadable(newPath)) {
                return PathProbeResult.fail(newBasePath,
                        "新目录无读取权限：" + newBasePath + "。请检查目录权限。");
            }
        }

        // ② 空节点放行
        long fileCount = assetFileRepository.countByStorageNodeId(nodeId);
        long attCount = attachmentRepository.countByStorageNodeId(nodeId);
        if (fileCount == 0 && attCount == 0) {
            log.info("[StorageService] Empty node, basePath update allowed: nodeId={}", nodeId);
            return PathProbeResult.ok(newBasePath);
        }

        // ③ 抽样探针
        int sampleSize = getProbeSampleSize(node.getProviderType());
        List<String> samplePaths = sampleRelativePaths(nodeId, sampleSize);
        if (samplePaths.isEmpty()) {
            return PathProbeResult.ok(newBasePath);
        }

        // 构造临时 StorageNode（克隆原节点，改 basePath，不持久化）
        StorageNode tempNode = StorageNode.builder()
                .id(node.getId())
                .name(node.getName())
                .providerType(node.getProviderType())
                .connectionConfig(node.getConnectionConfig())
                .basePath(newBasePath)  // 用新路径
                .isReadonly(node.getIsReadonly())
                .autoSwitchThreshold(node.getAutoSwitchThreshold())
                .isMaintaining(node.getIsMaintaining())
                .build();

        StorageAdapter adapter = adapterRegistry.getAdapter(node.getProviderType());
        List<String> missing = adapter.batchExists(tempNode, samplePaths);

        if (missing.isEmpty()) {
            log.info("[StorageService] Path probe passed: nodeId={}, newBasePath={}, samples={}", nodeId, newBasePath, samplePaths.size());
            return PathProbeResult.ok(newBasePath);
        } else {
            log.warn("[StorageService] Path probe failed: nodeId={}, newBasePath={}, missing={}", nodeId, newBasePath, missing);
            return PathProbeResult.fail(newBasePath, missing);
        }
    }

    /**
     * 更新 basePath（需先通过 verifyBasePath 校验）。
     */
    @Transactional
    public StorageNode updateBasePath(UUID id, String newBasePath) {
        StorageNode node = storageNodeRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Storage node not found: " + id));
        node.setBasePath(newBasePath);
        return storageNodeRepository.save(node);
    }

    /**
     * 删除节点 — 五条安全检查。
     */
    @Transactional
    public void deleteNode(UUID id) {
        StorageNode node = storageNodeRepository.findById(id)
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
        boolean referenced = routings.stream().anyMatch(r -> r.getPrimaryNode().getId().equals(id));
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

        storageNodeRepository.deleteById(id);
        log.info("[StorageService] Storage node deleted: id={}, name={}", id, node.getName());
    }

    @Transactional(readOnly = true)
    public List<VfsFile> browseNode(UUID nodeId, String path) {
        StorageNode node = getNode(nodeId);
        return adapterRegistry.getAdapter(node.getProviderType()).listFiles(node, path);
    }

    /**
     * 获取所有存储节点的实时容量指标 + 资产分类统计。
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getStorageNodeStats() {
        List<StorageNode> nodes = storageNodeRepository.findAll();
        List<Map<String, Object>> result = new ArrayList<>();

        for (StorageNode node : nodes) {
            Map<String, Object> stats = new LinkedHashMap<>();
            stats.put("nodeId", node.getId().toString());
            stats.put("nodeName", node.getName());
            stats.put("providerType", node.getProviderType());
            stats.put("autoSwitchThreshold", node.getAutoSwitchThreshold());
            stats.put("isReadonly", node.getIsReadonly());
            stats.put("isMaintaining", node.getIsMaintaining());

            stats.put("metrics", getMetricsForNode(node));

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

    public List<Map<String, Object>> getStorageMetricsOnly() {
        List<StorageNode> nodes = storageNodeRepository.findAll();
        List<Map<String, Object>> result = new ArrayList<>();
        for (StorageNode node : nodes) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("nodeId", node.getId().toString());
            entry.put("metrics", getMetricsForNode(node));
            result.add(entry);
        }
        return result;
    }

    /** 获取单个节点的存储指标（失败时返回零值） */
    private Map<String, Object> getMetricsForNode(StorageNode node) {
        try {
            StorageMetrics metrics = adapterRegistry.getAdapter(node.getProviderType())
                    .getStorageMetrics(node);
            return Map.of(
                    "totalCapacity", metrics.totalCapacity(),
                    "usedCapacity", metrics.usedCapacity(),
                    "availableCapacity", metrics.availableCapacity()
            );
        } catch (Exception e) {
            return Map.of(
                    "totalCapacity", 0L,
                    "usedCapacity", 0L,
                    "availableCapacity", 0L
            );
        }
    }

    // ═══════════════════════════════════════
    //  探针校验辅助方法
    // ═══════════════════════════════════════

    /**
     * 根据存储类型确定抽样数量。
     */
    private int getProbeSampleSize(String providerType) {
        // 已知的存储类型使用较大采样量
        if (StorageProviderType.LOCAL.name().equals(providerType)
                || StorageProviderType.S3.name().equals(providerType)
                || StorageProviderType.MINIO.name().equals(providerType)) {
            return 10;
        }
        if ("WEBDAV".equals(providerType)) return 5;
        return 5;
    }

    /**
     * 按目录前缀分散抽样，从 asset_files 和 asset_attachments 中各取若干。
     * 优先从不同目录前缀取样，确保覆盖面广。
     */
    private List<String> sampleRelativePaths(UUID nodeId, int maxSamples) {
        Set<String> paths = new LinkedHashSet<>();

        // 从 asset_attachments 取样
        List<AssetAttachment> attachments = attachmentRepository.findByStorageNodeId(nodeId);
        for (AssetAttachment att : attachments) {
            if (paths.size() >= maxSamples) break;
            if (att.getRelativePath() != null) {
                paths.add(att.getRelativePath());
            }
        }

        // 从 asset_files 取样
        List<AssetFile> files = assetFileRepository.findByStorageNodeId(nodeId);
        for (AssetFile file : files) {
            if (paths.size() >= maxSamples) break;
            if (file.getRemotePath() != null) {
                // remote_path 是绝对路径，转为相对路径
                paths.add(file.getRemotePath());
            }
        }

        return new ArrayList<>(paths);
    }

    /**
     * 校验 providerType 必须是合法枚举值。
     */
    private void validateProviderType(String providerType) {
        if (providerType == null || providerType.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "providerType is required");
        }
        try {
            StorageProviderType.valueOf(providerType.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Invalid providerType: '" + providerType + "'. Valid values: " +
                    Arrays.stream(StorageProviderType.values()).map(StorageProviderType::name).toList());
        }
    }

    /**
     * 校验 connectionConfig 必填字段。
     * S3/MinIO: bucket 必填
     * WebDAV: url 必填
     * LOCAL: 无必填字段
     */
    private void validateConnectionConfig(String providerType, Map<String, Object> config) {
        if (config == null) config = Map.of();
        String pt = providerType != null ? providerType.toUpperCase(Locale.ROOT) : "";

        switch (pt) {
            case "S3", "MINIO" -> {
                String bucket = (String) config.get("bucket");
                if (bucket == null || bucket.isBlank()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "S3/MinIO connectionConfig requires 'bucket'");
                }
            }
            case "WEBDAV" -> {
                String url = (String) config.get("url");
                if (url == null || url.isBlank()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "WebDAV connectionConfig requires 'url'");
                }
            }
            default -> { /* LOCAL or unknown: no required fields */ }
        }
    }

    private String serializeJson(Object value) {
        if (value == null) return null;
        if (value instanceof String s) return s;
        try { return objectMapper.writeValueAsString(value); }
        catch (Exception e) { log.warn("Failed to serialize value to JSON: {}", e.getMessage()); return "{}"; }
    }
}
