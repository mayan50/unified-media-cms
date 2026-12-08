package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.payload.ChapterCatalog;
import org.pf4j.ExtensionPoint;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Format-specific business capability, discovered without node metadata or graph ports. */
public interface BookReaderPlugin extends ExtensionPoint {
    Set<MediaFormat> formats();
    default boolean available() { return true; }
    BookPluginSettings settings();
    Result readBook(Input input) throws IOException;

    @FunctionalInterface interface Workspace {
        /** Allocates a tracked empty file. Its lifetime is managed by the caller. */
        Path allocate(String name);

        /** Finds a prior file under the same task. Callers still validate its contents. */
        default Optional<Path> find(String name) { return Optional.empty(); }
    }
    @FunctionalInterface interface ReadProgress {
        ReadProgress NOOP = (stage, completed, total) -> {};
        /** Reports structured reading progress (e.g. OCR page progress) using sanitized numeric counts. */
        void report(String stage, int completed, int total);
    }
    record Input(Path source, String fileName, Long declaredSize, String expectedHash,
                 Map<String,Object> options, Workspace workspace,MediaFormat sourceFormat,Runnable cancellation,ReadProgress progress) {
        public Input(Path source,String name,Long size,String hash,Map<String,Object> options,Workspace workspace) {
            this(source,name,size,hash,options,workspace,MediaFormat.fromExtension(name),()-> {
                if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
            },ReadProgress.NOOP);
        }
        public Input(Path source,String name,Long size,String hash,Map<String,Object> options,
                     Workspace workspace,MediaFormat sourceFormat,Runnable cancellation) {
            this(source,name,size,hash,options,workspace,sourceFormat,cancellation,ReadProgress.NOOP);
        }
        public Input {
            Objects.requireNonNull(source); Objects.requireNonNull(fileName);
            Objects.requireNonNull(sourceFormat);Objects.requireNonNull(cancellation);
            progress=progress==null?ReadProgress.NOOP:progress;
            options=Map.copyOf(options);
        }
    }
    record Cover(byte[] bytes, String mime, String extension) {
        public Cover { bytes=bytes.clone(); Objects.requireNonNull(mime); Objects.requireNonNull(extension); }
        @Override public byte[] bytes(){return bytes.clone();}
    }
    record Result(BookDocument document, String sourceHash, long sourceBytes,
                  ChapterCatalog nativeChapters, Map<String,FieldValue> metadata, Cover cover, java.util.List<String> warnings) {
        public Result(BookDocument document,String sourceHash,long sourceBytes,ChapterCatalog nativeChapters,
                      Map<String,FieldValue> metadata,Cover cover) {
            this(document,sourceHash,sourceBytes,nativeChapters,metadata,cover,java.util.List.of());
        }
        public Result {
            Objects.requireNonNull(document); Objects.requireNonNull(sourceHash);
            if(sourceBytes<0)throw new IllegalArgumentException("Invalid source size");
            metadata=Map.copyOf(metadata);
            warnings=java.util.List.copyOf(warnings);
        }
    }
}
