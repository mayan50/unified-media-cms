package com.unifiedmedia.cms.pipeline.executor;

import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.VfsSaveCommand;

/** Invoked inside the publication transaction after physical content verification. */
@FunctionalInterface
public interface PublicationRecordWriter {
    void savePublication(VfsSaveCommand command, VfsFile savedFile, PublicationOwner owner);

    /** Only writers which can link an already verified work cover opt in. */
    default boolean supportsCoverReuse(){return false;}
}
