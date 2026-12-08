package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.content.BookVersionMetadataService;
import com.unifiedmedia.cms.config.VfsUriConverter;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
class PipelineTaskSummaryTest {
    @Test void deletedWorkHistoryKeepsItsReadableNameWithoutChangingPhysicalLocator() {
        var task=new PipelineTask();task.setId(UUID.randomUUID());task.setFilePath("/managed/document.txt.gz");
        task.setContentVersionSnapshot(Map.of("deletedWorkTitle","已删除作品"));
        when(taskRepository.findAll(any(Specification.class),any(Pageable.class))).thenReturn(new PageImpl<>(List.of(task)));
        var rows=(List<Map<String,Object>>)service.getAllTasksPaged(1,20,"","").get("items");
        assertThat(rows.get(0)).containsEntry("displayFileName","已删除作品").containsEntry("filePath","/managed/document.txt.gz");
        verifyNoInteractions(contentVersions);
    }
    @Mock PipelineTaskRepository taskRepository;
    @Mock AssetRepository assetRepository;
    @Mock AssetCreatorRepository assetCreatorRepository;
    @Mock BookDetailRepository bookDetailRepository;
    @Mock VfsUriConverter vfsUriConverter;
    @Mock BookVersionMetadataService versionMetadata;
    @Mock AssetContentVersionRepository contentVersions;
    @Mock PipelineTaskWarningService warnings;
 @InjectMocks PipelineTaskService service;

    @Test
    @SuppressWarnings("unchecked")
    void listUsesEffectiveWorkMetadataInsteadOfEmptyLegacyFields() {
        UUID assetId=UUID.randomUUID();
        var asset=new Asset();asset.setId(assetId);asset.setMediaType("BOOK");asset.setTitle("旧标题");
        var task=new PipelineTask();task.setId(UUID.randomUUID());task.setAssetId(assetId);
        when(taskRepository.findAll(any(Specification.class),any(Pageable.class))).thenReturn(new PageImpl<>(List.of(task)));
        when(assetRepository.findAllById(any())).thenReturn(List.of(asset));
        when(assetCreatorRepository.findByAssetIdIn(any())).thenReturn(List.of());
        when(bookDetailRepository.findAllByAssetIdIn(any())).thenReturn(List.of());
        var version=new AssetContentVersion();version.setId(UUID.randomUUID());version.setLogicalName("原书名.txt");
        task.setContentVersionId(version.getId());task.setFilePath("/managed/document.txt.gz");
        when(contentVersions.findAllById(any())).thenReturn(List.of(version));
        var data=mock(BookMetadataAccess.class);
        when(versionMetadata.selected(asset)).thenReturn(version);
        when(versionMetadata.data(asset,version)).thenReturn(data);
        when(data.getAuthors()).thenReturn(List.of("作者甲"));
        var display=new Asset();display.setTitle("生效标题");display.setCoverUrl("vfs://cover");
        when(versionMetadata.displayAsset(asset,version)).thenReturn(display);
        when(vfsUriConverter.toProxyUrl("vfs://cover")).thenReturn("/api/images/cover");
        var detail=new BookDetail();detail.setRating(new java.math.BigDecimal("9.9"));
        when(versionMetadata.effectiveDetail(asset,null,version)).thenReturn(detail);
        var rows=(List<Map<String,Object>>)service.getAllTasksPaged(1,20,"","").get("items");
        var summary=(Map<String,Object>)rows.get(0).get("assetSummary");
        assertThat(rows.get(0)).containsEntry("displayFileName","原书名.txt").containsEntry("filePath","/managed/document.txt.gz");
        assertThat(summary).containsEntry("title","生效标题").containsEntry("authors","作者甲")
            .containsEntry("rating",new java.math.BigDecimal("9.9")).containsEntry("coverUrl","/api/images/cover");
        verify(assetRepository,never()).save(any());
        verify(taskRepository,never()).save(any());
    }
}
