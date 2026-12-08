package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineJob;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * GRAPH-01B.1：WATCH 触发不再解析图 JSON。
 * 监听源唯一权威 = Job.inputStorageNodeId + inputPathText；图内伪造的
 * FileSourceNode/sourcePath 不改变监听源；输入配置缺失时不触发（安全状态）。
 */
@ExtendWith(MockitoExtension.class)
class JobTriggerManagerWatchSourceTest {

    @Mock private PipelineJobRepository jobRepository;
    @Mock private com.unifiedmedia.cms.service.PipelineJobService jobService;
    @Mock private com.unifiedmedia.cms.pipeline.run.PipelineRunService runService;
    @Mock private com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor runExecutor;
    @Mock private org.springframework.transaction.support.TransactionTemplate triggerTxTemplate;
    @Mock private StorageNodeRepository storageNodeRepository;
    @Mock private com.unifiedmedia.cms.pipeline.engine.JobSourceScanner sourceScanner;

    private JobTriggerManager manager;

    @BeforeEach
    void setUp() {
        manager = new JobTriggerManager(jobRepository, jobService, runService, runExecutor,
                triggerTxTemplate, storageNodeRepository, sourceScanner);
    }

    private PipelineJob job(UUID storageNodeId, String path) {
        PipelineJob job = new PipelineJob();
        job.setId(UUID.randomUUID());
        job.setName("watch-job");
        job.setStatus("PENDING");
        job.setTriggerEnabled(true);
        job.setTriggerMode("WATCH");
        job.setIntervalSeconds(1);
        job.setLastTriggeredAt(Instant.now().minusSeconds(60));
        job.setInputStorageNodeId(storageNodeId);
        job.setInputPathText(path);
        return job;
    }

    private Map<String, Object> graphWithForgedSourcePath(UUID forgedNodeId) {
        Map<String, Object> sourcePath = new LinkedHashMap<>();
        sourcePath.put("storage_node_id", forgedNodeId.toString());
        sourcePath.put("path", "/forged-dir");
        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("schemaVersion", 2);
        graph.put("nodes", List.of(Map.of("id", "n1", "typeId", "FileSourceNode",
                "config", Map.of("sourcePath", sourcePath))));
        graph.put("edges", List.of());
        return graph;
    }

    @Test
    @DisplayName("图内伪造 FileSourceNode sourcePath 不改变监听源：扫描只用 Job 输入配置")
    void forgedGraphSourcePathIgnored() {
        UUID realNodeId = UUID.randomUUID();
        UUID forgedNodeId = UUID.randomUUID();
        PipelineJob job = job(realNodeId, "/real-watch-dir");
        job.setGraphDefinition(graphWithForgedSourcePath(forgedNodeId));

        var realNode = new com.unifiedmedia.cms.entity.StorageNode();
        realNode.setProviderType("LOCAL");
        when(storageNodeRepository.findById(realNodeId)).thenReturn(Optional.of(realNode));
        when(sourceScanner.scanFiles(any(), anyString())).thenReturn(List.of());
        when(jobRepository.findByTriggerEnabledTrueAndTriggerModeNot("MANUAL")).thenReturn(List.of(job));

        manager.scanAndTrigger();

        verify(sourceScanner).scanFiles(any(), anyString());
        // 伪造节点 id 的存储节点从未被查询
        verify(storageNodeRepository, never()).findById(forgedNodeId);
    }

    @Test
    @DisplayName("输入存储节点/路径缺失 → 不触发、不扫描（安全状态，不回退猜测图内节点）")
    void missingInputConfigNeverTriggers() {
        UUID forgedNodeId = UUID.randomUUID();
        PipelineJob job = job(null, null);
        job.setGraphDefinition(graphWithForgedSourcePath(forgedNodeId));

        when(jobRepository.findByTriggerEnabledTrueAndTriggerModeNot("MANUAL")).thenReturn(List.of(job));

        manager.scanAndTrigger();

        verify(sourceScanner, never()).scanFiles(any(), anyString());
        verify(storageNodeRepository, never()).findById(any());
    }
}
