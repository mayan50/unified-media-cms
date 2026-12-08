package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.pipeline.spi.AiMetadataMemo;
import org.pf4j.ExtensionPoint;
import java.util.*;

/** Identity extraction capability used directly by the information stage. */
public interface BookIdentityPlugin extends ExtensionPoint {
    String TITLE_CONFIRMATION_REQUIRED = "TITLE_CONFIRMATION_REQUIRED";

    Set<MediaFormat> formats();
    BookPluginSettings settings();
    Result extract(Input input);
    record Input(BookDocument document,Map<String,FieldValue> embedded,Map<String,String> corrections,
                 String model,AiCapability ai,AiMetadataMemo memo,AiCapability.Context execution) {
        public Input {Objects.requireNonNull(document);embedded=Map.copyOf(embedded);corrections=Map.copyOf(corrections);}
    }
    record Result(Map<String,FieldValue> fields,String assistance,List<String> warnings,Map<String,String> review) {
        public Result(Map<String,FieldValue> fields,String assistance,List<String> warnings){this(fields,assistance,warnings,Map.of());}
        public Result {fields=Map.copyOf(fields);warnings=List.copyOf(warnings);review=Map.copyOf(review);}
    }
}
