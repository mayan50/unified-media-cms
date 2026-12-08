package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import com.unifiedmedia.cms.dto.NodeAttemptDTO;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.*;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

/** Retired-node contract replaces executable-node retry expectations. */
class PipelineNodeRetryServiceTest {
    @Test void historyRemainsReadableButNeverAdvertisesRetry() {
        var logs=mock(PipelineTaskNodeLogRepository.class);
        var task=UUID.randomUUID();var row=new PipelineTaskNodeLog();
        row.setId(UUID.randomUUID());row.setTaskId(task);row.setStatus("FAILED");row.setNodeId("reader");
        when(logs.findByTaskId(eq(task),any(Pageable.class))).thenReturn(new PageImpl<>(List.of(row)));
        var result=new PipelineNodeRetryQueryService(logs).getNodeAttempts(task,0,900);
        assertThat(result).containsEntry("page",1).containsEntry("size",500).containsEntry("total",1L);
        var dto=(NodeAttemptDTO)((List<?>)result.get("items")).get(0);
        assertThat(dto.isRetryable()).isFalse();
        assertThat(dto.getRetryBlockedReason()).contains("仅供查看");
        verify(logs).findByTaskId(eq(task),any(Pageable.class));verifyNoMoreInteractions(logs);
    }
    @Test void oldRetryEndpointCannotInvokeAnExecutor() {
        var controller=new com.unifiedmedia.cms.controller.PipelineTaskController(null,null,null,null,null,null,null);
        assertThat(controller.retryNodeAttempt(UUID.randomUUID(),UUID.randomUUID()).getStatusCode().value()).isEqualTo(410);
    }
}
