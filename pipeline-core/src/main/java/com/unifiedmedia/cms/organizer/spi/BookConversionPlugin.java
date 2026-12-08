package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.pf4j.ExtensionPoint;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/** Converts registered content, never rescans the original file or looks up metadata. */
public interface BookConversionPlugin extends ExtensionPoint {
    MediaFormat outputFormat();
    default boolean available() { return true; }
    default boolean supportsInput(MediaFormat format) { return true; }
    interface Workspace {
        Path create(String name) throws IOException;
        void release(Path path);
    }
    record Input(BookDocument document,ChapterCatalog chapters,ResolvedMetadata metadata,VfsFile cover,
                 Workspace workspace,Runnable cancellation) {
        public Input {
            Objects.requireNonNull(document);Objects.requireNonNull(metadata);
            Objects.requireNonNull(workspace);Objects.requireNonNull(cancellation);
        }
    }
    VfsFile convert(Input input) throws IOException;
}
