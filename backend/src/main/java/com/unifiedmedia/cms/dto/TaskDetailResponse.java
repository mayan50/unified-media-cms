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
    private AssetBriefDTO asset;
    private BookDetail bookDetail;
    private List<CreatorDTO> creators;
    private List<TagDTO> tags;
    private List<CategoryDTO> categories;
    private List<ExternalIdDTO> externalIds;
    private List<PipelineTaskNodeLog> nodeLogs;

    @Data
    public static class AssetBriefDTO {
        private UUID id;
        private String title;
    }

    @Data
    public static class CreatorDTO {
        private UUID id;
        private String name;
        private String role;
    }

    @Data
    public static class TagDTO {
        private UUID id;
        private String name;
    }

    @Data
    public static class CategoryDTO {
        private UUID id;
        private String name;
        private String mediaType;
    }

    @Data
    public static class ExternalIdDTO {
        private UUID id;
        private String source;
        private String identifier;
    }
}
