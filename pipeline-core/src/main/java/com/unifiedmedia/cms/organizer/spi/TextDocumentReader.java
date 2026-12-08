package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import java.nio.file.Path;

/** Direct business call for the text-reading part of information extraction.
 * No graph, ports, task context, persistence or source-file mutation. */
public interface TextDocumentReader {
    record Request(Path source, String fileName, Long declaredSize, String expectedHash,
                   Object maxDocumentBytes, Object textEncoding) {
        public Request {
            java.util.Objects.requireNonNull(source, "source");
            java.util.Objects.requireNonNull(fileName, "fileName");
            if (declaredSize != null && declaredSize < 0) throw new IllegalArgumentException("文件大小不能为负数");
        }
    }

    record DecodingIssue(int byteOffset, int byteLength) {}

    record Result(BookDocument document, String contentHash, long bytesRead, java.util.List<DecodingIssue> issues) {
        public Result(BookDocument document,String contentHash,long bytesRead) {
            this(document,contentHash,bytesRead,java.util.List.of());
        }
        public Result {
            java.util.Objects.requireNonNull(document, "document");
            java.util.Objects.requireNonNull(contentHash, "contentHash");
            if (bytesRead < 0) throw new IllegalArgumentException("读取大小不能为负数");
            issues=java.util.List.copyOf(issues);
        }
    }

    Result read(Request request);
}
