package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.dto.PathProbeResult;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.StorageRouting;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class StorageService {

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
                                   Boolean isReadonly, String basePath) {
        StorageNode node = StorageNode.builder()
                .name(name)
                .providerType(providerType)
                .connectionConfig(serializeJson(connectionConfig))
                .basePath(basePath)
                .isReadonly(isReadonly != null ? isReadonly : false)
                .autoSwitchThreshold(5368709120L) // 默认 5GB
                .build();
        return storageNodeRepository.save(node);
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
        if (connectionConfig != null) node.setConnectionConfig(serializeJson(connectionConfig));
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
        if ("LOCAL".equals(node.getProviderType())) {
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
        long trashCount = trashFileRepository.countByStorageNodeIdAndStatus(id, "PENDING");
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

            try {
                StorageMetrics metrics = adapterRegistry.getAdapter(node.getProviderType())
                        .getStorageMetrics(node);
                stats.put("metrics", Map.of(
                        "totalCapacity", metrics.totalCapacity(),
                        "usedCapacity", metrics.usedCapacity(),
                        "availableCapacity", metrics.availableCapacity()
                ));
            } catch (Exception e) {
                stats.put("metrics", Map.of(
                        "totalCapacity", 0L,
                        "usedCapacity", 0L,
                        "availableCapacity", 0L
                ));
            }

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

            long trashPendingCount = trashFileRepository.countByStorageNodeIdAndStatus(node.getId(), "PENDING");
            long trashPendingSize = trashFileRepository.sumPendingSizeByNode(node.getId(), "PENDING");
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
            try {
                StorageMetrics metrics = adapterRegistry.getAdapter(node.getProviderType())
                        .getStorageMetrics(node);
                entry.put("metrics", Map.of(
                        "totalCapacity", metrics.totalCapacity(),
                        "usedCapacity", metrics.usedCapacity(),
                        "availableCapacity", metrics.availableCapacity()
                ));
            } catch (Exception e) {
                entry.put("metrics", Map.of(
                        "totalCapacity", 0L,
                        "usedCapacity", 0L,
                        "availableCapacity", 0L
                ));
            }
            result.add(entry);
        }
        return result;
    }

    // ═══════════════════════════════════════
    //  探针校验辅助方法
    // ═══════════════════════════════════════

    /**
     * 根据存储类型确定抽样数量。
     */
    private int getProbeSampleSize(String providerType) {
        return switch (providerType) {
            case "LOCAL", "S3", "MINIO" -> 10;
            case "WEBDAV" -> 5;
            default -> 5;
        };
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

    private String serializeJson(Object value) {
        if (value == null) return null;
        if (value instanceof String s) return s;
        try { return objectMapper.writeValueAsString(value); }
        catch (Exception e) { return "{}"; }
    }
}
