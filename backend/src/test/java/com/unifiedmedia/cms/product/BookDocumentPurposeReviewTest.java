package com.unifiedmedia.cms.product;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class BookDocumentPurposeReviewTest {
    final PipelineTaskRepository tasks=mock(PipelineTaskRepository.class);
    final ObjectMapper json=new ObjectMapper();
    final BookDocumentPurposeReview service=new BookDocumentPurposeReview(tasks,json);
    final UUID id=UUID.randomUUID();
    final String hash="a".repeat(64);
    final BookReaderPlugin.Result file=new BookReaderPlugin.Result(BookDocument.utf8(MediaFormat.TXT,"书源导入.txt","https://example.org/source.json"),hash,30,null,Map.of(),null);
    void choice(String decision,String inputHash){
        var review=new BookDocumentPurposeReview.Review(inputHash,"RESOURCE_LINK",List.of("正文仅包含资源链接"),decision);
        var task=PipelineTask.builder().id(id).organizationOutcome(Map.of("purposeReview",json.convertValue(review,Map.class))).build();
        when(tasks.findById(id)).thenReturn(Optional.of(task));
    }
    @Test void firstVisitWaits(){choice("PENDING",hash);assertThrows(BookDocumentPurposeReview.Awaiting.class,()->service.requireChoice(id,file));}
    @Test void confirmedFileContinues(){choice("INCLUDE",hash);assertDoesNotThrow(()->service.requireChoice(id,file));}
    @Test void skippedFileDoesNotContinue(){choice("SKIP",hash);assertThrows(BookDocumentPurposeReview.Skipped.class,()->service.requireChoice(id,file));}
    @Test void changedSourceNeedsANewDecision(){choice("INCLUDE","b".repeat(64));assertThrows(BookDocumentPurposeReview.Awaiting.class,()->service.requireChoice(id,file));}
}
