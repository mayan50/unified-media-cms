package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.pipeline.spi.AiMetadataMemo;
import org.pf4j.ExtensionPoint;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Optional body analysis, called by a fixed stage without graph ports or task context. */
public interface BookAnalysisPlugin extends BookSupplementPlugin {
    BookPluginSettings settings();
    Result analyze(Input input);

    @Override default BookSupplementPlugin.Result supplement(BookSupplementPlugin.Input input) {
        Object raw = input.configuration().get("requiredFields");
        if (!(raw instanceof List<?> fields) || !fields.stream().allMatch(String.class::isInstance))
            throw new IllegalArgumentException("正文分析字段配置不合法");
        var result = analyze(new Input(input.document(), input.metadata().values(), input.metadata().lockedFields(),
                input.metadata().locked(), fields.stream().map(String.class::cast).toList(),
                Objects.toString(input.configuration().get("model"), ""), input.ai(), input.memo(),
                input.execution(), input.cancelled(),input.metadata().vocabulary()));
        return new BookSupplementPlugin.Result(BookSupplementPlugin.Status.valueOf(result.status().name()), result.metadata());
    }

    record Input(BookDocument document, Map<String,Object> existing, Set<String> lockedFields,
                 boolean locked, List<String> requiredFields, String model,
                 AiCapability ai, AiMetadataMemo memo, AiCapability.Context execution,
                 BooleanSupplier cancelled,com.unifiedmedia.cms.pipeline.core.BookMetadataVocabulary vocabulary) {
        public Input(BookDocument document,Map<String,Object> existing,Set<String> lockedFields,boolean locked,
                     List<String> requiredFields,String model,AiCapability ai,AiMetadataMemo memo,
                     AiCapability.Context execution,BooleanSupplier cancelled) {
            this(document,existing,lockedFields,locked,requiredFields,model,ai,memo,execution,cancelled,
                    com.unifiedmedia.cms.pipeline.core.BookMetadataVocabulary.EMPTY);
        }
        public Input {
            Objects.requireNonNull(document); existing=Collections.unmodifiableMap(new LinkedHashMap<>(existing));
            lockedFields=Set.copyOf(lockedFields); requiredFields=List.copyOf(requiredFields);
            Objects.requireNonNull(execution); Objects.requireNonNull(cancelled);
            Objects.requireNonNull(vocabulary);
        }
        @Override public String toString() { return "BookAnalysisInput"; }
    }
    enum Status { LOCKED, ALREADY_COMPLETE, EMPTY_DOCUMENT, NO_ADDITIONS, ENRICHED }
    record Result(Status status, EnrichmentResult metadata) {
        public Result {
            Objects.requireNonNull(status);
            if ((status==Status.ENRICHED)!=(metadata!=null))
                throw new IllegalArgumentException("分析结果与状态不一致");
        }
    }
}
