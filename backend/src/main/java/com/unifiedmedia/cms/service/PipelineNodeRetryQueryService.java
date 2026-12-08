package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.NodeAttemptDTO;
import com.unifiedmedia.cms.repository.PipelineTaskNodeLogRepository;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import java.util.*;

/** Read-only historical records, without execution or retry reconstruction dependencies. */
@Service
@lombok.RequiredArgsConstructor
public class PipelineNodeRetryQueryService {
    private final PipelineTaskNodeLogRepository logs;
    public Map<String,Object> getNodeAttempts(UUID taskId,int page,int size) {
        int safePage=Math.max(page,1),safeSize=Math.min(Math.max(size,1),500);
        var result=logs.findByTaskId(taskId,PageRequest.of(safePage-1,safeSize,
                Sort.by(Sort.Direction.DESC,"taskAttemptNo").and(Sort.by("sequenceNo","id"))));
        var items=result.getContent().stream().map(row->NodeAttemptDTO.from(row,false,"历史节点记录仅供查看")).toList();
        return Map.of("items",items,"total",result.getTotalElements(),"page",safePage,"size",safeSize);
    }
}
