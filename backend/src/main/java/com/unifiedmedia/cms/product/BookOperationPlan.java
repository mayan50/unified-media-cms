package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.cover.CoverStyleSettings;
import java.util.*;

/** Closed set of independent book operations, not a configurable execution graph. */
public record BookOperationPlan(UUID assetId, UUID versionId,
                                BookConversionWorkflow.Plan conversion, CoverRefresh coverRefresh) {
    public BookOperationPlan {
        Objects.requireNonNull(assetId);
        if ((conversion == null) == (coverRefresh == null))
            throw new IllegalArgumentException("必须指定一个图书操作");
        if (conversion != null) Objects.requireNonNull(versionId);
        if (coverRefresh != null && versionId != null)
            throw new IllegalArgumentException("封面更新使用作品资料，不绑定正文版本");
    }
    public record CoverRefresh(UUID expectedCover, CoverStyleSettings style, boolean manual,
                               UUID storage, String directory, String filename) {
        public CoverRefresh {
            Objects.requireNonNull(expectedCover); Objects.requireNonNull(style);
            Objects.requireNonNull(style.recipe()); Objects.requireNonNull(storage);
            if(directory==null||directory.isBlank())throw new IllegalArgumentException("保存目录不能为空");
            filename=com.unifiedmedia.cms.pipeline.core.VfsSaveCommand.validateTargetRelativePath(filename);
        }
    }
}
