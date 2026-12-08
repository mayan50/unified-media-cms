package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import com.unifiedmedia.cms.pipeline.core.OrganizerMetadataView;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** A fixed-stage supplement. The host supplies only declared system capabilities and accepts missing fields. */
public interface BookSupplementPlugin extends BookExtension {
    record Input(BookDocument document, OrganizerMetadataView metadata, Map<String,Object> configuration,
                 AiCapability ai, AiMetadataMemo memo, WebSearchCapability search,
                 AiCapability.Context execution, BooleanSupplier cancelled) {
        public Input {
            Objects.requireNonNull(document); Objects.requireNonNull(metadata);
            configuration = Collections.unmodifiableMap(new LinkedHashMap<>(configuration));
            Objects.requireNonNull(execution); Objects.requireNonNull(cancelled);
        }
        @Override public String toString() { return "BookSupplementInput"; }
    }
    enum Status { LOCKED, ALREADY_COMPLETE, EMPTY_DOCUMENT, NO_ADDITIONS, ENRICHED }
    record Result(Status status, EnrichmentResult metadata) {
        public Result {
            Objects.requireNonNull(status);
            if ((status == Status.ENRICHED) != (metadata != null))
                throw new IllegalArgumentException("补充结果与状态不一致");
        }
    }
    Result supplement(Input input);
}
