package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
class TaskPendingPresentationTest {
 @Mock PipelineTaskRepository taskRepository;
 @Mock PipelineTaskNodeLogRepository taskNodeLogRepository;
 @Mock AssetContentVersionRepository contentVersions;
 @Mock PipelineTaskWarningService warnings;
 @Mock PipelineRunRepository runRepository;
 @InjectMocks PipelineTaskService service;
 @Test void failedInputStillShowsFrozenFilenameBeforeAnyParsingResult(){
  var task=new PipelineTask();task.setId(UUID.randomUUID());task.setRunId(UUID.randomUUID());task.setFilePath("/123456/987654");task.setStatus("FAILED");
  var run=new PipelineRun();run.setId(task.getRunId());run.setJobConfigsSnapshot(Map.of(com.unifiedmedia.cms.product.SelectedOrganizerInputs.KEY,List.of(Map.of("path",task.getFilePath(),"name","无法解码的书.txt","format","TXT"))));
  when(taskRepository.findById(task.getId())).thenReturn(Optional.of(task));when(runRepository.findAllById(List.of(run.getId()))).thenReturn(List.of(run));
  assertThat(service.getTask(task.getId()).orElseThrow().getDisplayFileName()).isEqualTo("无法解码的书.txt");
  assertThat(task.getFilePath()).isEqualTo("/123456/987654");verifyNoInteractions(contentVersions);
 }
 @Test void pendingRemoteFileUsesObservedNameWithoutRequeryingCloud(){
  var task=new PipelineTask();task.setId(UUID.randomUUID());task.setFilePath("/123456/987654");task.setStatus("PENDING_ARBITRATION");
  task.setResultSnapshots(Map.of("1",Map.of("fileName","真实书名.txt")));
  when(taskRepository.findById(task.getId())).thenReturn(Optional.of(task));
  when(taskNodeLogRepository.findByTaskIdInAndStatus(List.of(task.getId()),"PENDING_ARBITRATION")).thenReturn(List.of());
  assertThat(service.getTask(task.getId()).orElseThrow().getDisplayFileName()).isEqualTo("真实书名.txt");
  assertThat(task.getFilePath()).isEqualTo("/123456/987654");
  verify(taskRepository,never()).save(any());verifyNoInteractions(contentVersions);
 }
 @Test void authoritativeCurrentAttemptReplacesMisleadingLastCompletedSibling(){
  var task=new PipelineTask();task.setId(UUID.randomUUID());task.setStatus("PENDING_ARBITRATION");task.setCurrentAttemptNo(2);task.setLastCompletedNode("豆瓣元数据");
  var old=new PipelineTaskNodeLog();old.setTaskId(task.getId());old.setTaskAttemptNo(1);old.setNodeLabel("旧来源");
  var current=new PipelineTaskNodeLog();current.setTaskId(task.getId());current.setTaskAttemptNo(2);current.setNodeLabel("晋江元数据");
  when(taskRepository.findAll(ArgumentMatchers.<Specification<PipelineTask>>any(),any(Pageable.class))).thenReturn(new PageImpl<>(List.of(task)));
  when(taskNodeLogRepository.findByTaskIdInAndStatus(List.of(task.getId()),"PENDING_ARBITRATION")).thenReturn(List.of(old,current));
  service.getRunTasksPaged(UUID.randomUUID(),1,50);
  assertThat(task.getPendingNodeLabel()).isEqualTo("晋江元数据");assertThat(task.getLastCompletedNode()).isEqualTo("豆瓣元数据");
 }
}
