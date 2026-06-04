package com.unifiedmedia.cms.dto;

import com.unifiedmedia.cms.entity.BookDetail;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.PipelineTaskNodeLog;
import lombok.Data;

import java.util.List;
import java.util.UUID;

@Data
public class TaskDetailResponse {
    private PipelineTask task;
    private AssetBriefDto asset;
    private BookDetail bookDetail;
    private List<CreatorDto> creators;
    private List<TagDto> tags;
    private List<CategoryDto> categories;
    private List<ExternalIdDto> externalIds;
    private List<PipelineTaskNodeLog> nodeLogs;

    @Data
    public static class AssetBriefDto {
        private UUID id;
        private String title;
    }

    @Data
    public static class CreatorDto {
        private UUID id;
        private String name;
        private String role;
    }

    @Data
    public static class TagDto {
        private UUID id;
        private String name;
    }

    @Data
    public static class CategoryDto {
        private UUID id;
        private String name;
        private String mediaType;
    }

    @Data
    public static class ExternalIdDto {
        private UUID id;
        private String source;
        private String identifier;
    }
}
