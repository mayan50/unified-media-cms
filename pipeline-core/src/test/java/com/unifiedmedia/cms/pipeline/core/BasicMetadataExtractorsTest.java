package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.pipeline.spi.BasicMetadataExtractor;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BasicMetadataExtractorsTest {
    private BasicMetadataExtractor implementation(MediaFormat format, BasicMetadataExtractor.Evidence evidence) {
        return new BasicMetadataExtractor() {
            public MediaFormat format(){return format;}
            public Result extract(Input input){return new Result(new EnrichmentResult("fixture",Map.of("title",FieldValue.of("fixture",Confidence.MEDIUM))),Map.of("title",List.of(evidence)));}
        };
    }
    private BasicMetadataExtractor.Input input(MediaFormat format){return new BasicMetadataExtractor.Input(format,"fixture.txt","header",Map.of());}
    @Test void duplicateUnknownAndEmptyFormatsFailBeforeDispatch() {
        var impl=implementation(MediaFormat.TXT,new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.FILE_NAME,0,7));
        assertThrows(IllegalArgumentException.class,()->new BasicMetadataExtractors(List.of(impl,impl)));
        assertThrows(IllegalArgumentException.class,()->new BasicMetadataExtractors(List.of()));
        assertThrows(IllegalArgumentException.class,()->new BasicMetadataExtractors(List.of(implementation(MediaFormat.UNKNOWN,new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.FILE_NAME,0,1)))));
    }
    @Test void formatsRouteWithoutBookSpecificCasesAndUnsupportedIsNotTextFallback() {
        var evidence=new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.FILE_NAME,0,7);
        var registry=new BasicMetadataExtractors(List.of(implementation(MediaFormat.TXT,evidence),implementation(MediaFormat.MP4,evidence)));
        assertEquals(Set.of(MediaFormat.TXT,MediaFormat.MP4),registry.formats());
        assertEquals("fixture",registry.extract(input(MediaFormat.MP4)).metadata().fields().get("title").value());
        assertThrows(IllegalArgumentException.class,()->registry.extract(input(MediaFormat.EPUB)));
    }
    @Test void inputIsBoundedAndItsDiagnosticStringDoesNotLeakTextOrName() {
        assertThrows(IllegalArgumentException.class,()->new BasicMetadataExtractor.Input(MediaFormat.TXT,"/secret/file.txt","x",Map.of()));
        assertThrows(IllegalArgumentException.class,()->new BasicMetadataExtractor.Input(MediaFormat.TXT,"file.txt","x".repeat(65537),Map.of()));
        var input=new BasicMetadataExtractor.Input(MediaFormat.TXT,"private-name.txt","private-text",Map.of());
        assertFalse(input.toString().contains("private"));
    }
    @Test void everyFieldRequiresRealInBoundsEvidenceAndResultIsReadOnly() {
        var bad=implementation(MediaFormat.TXT,new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.FRONT_MATTER,0,100));
        assertThrows(IllegalArgumentException.class,()->new BasicMetadataExtractors(List.of(bad)).extract(input(MediaFormat.TXT)));
        var absent=implementation(MediaFormat.TXT,new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.EMBEDDED_METADATA,0,0));
        assertThrows(IllegalArgumentException.class,()->new BasicMetadataExtractors(List.of(absent)).extract(input(MediaFormat.TXT)));
        var result=new BasicMetadataExtractors(List.of(implementation(MediaFormat.TXT,new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.FILE_NAME,0,7)))).extract(input(MediaFormat.TXT));
        assertThrows(UnsupportedOperationException.class,()->result.metadata().fields().clear());
        assertFalse(result.toString().contains("fixture"));
    }
}
