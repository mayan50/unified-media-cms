package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.BookVersionDraftService;
import com.unifiedmedia.cms.content.cover.BookImageGenerationFailure;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookTaskPublicationWorkflowTest {
    final BookImageGenerationStage images=mock(BookImageGenerationStage.class);
    final BookPublicationStage publication=mock(BookPublicationStage.class);
    final BookTaskPublicationWorkflow workflow=new BookTaskPublicationWorkflow(images,publication);
    final List<BookTaskPublicationWorkflow.ImageReceipt> receipts=new ArrayList<>();
    final AssetDraft asset=new AssetDraft();
    final BookDetailDraft detail=new BookDetailDraft();
    final ResolvedMetadata metadata=ResolvedMetadata.of(Map.of("title",FieldValue.of("书名",Confidence.HIGH)));
    final BookTaskContentWorkflow.Saved saved=new BookTaskContentWorkflow.Saved(UUID.randomUUID(),UUID.randomUUID(),
            new BookContentSaveStage.Result(UUID.randomUUID(),UUID.randomUUID(),null,null,
                    new BookVersionDraftService.Registered(asset,detail,metadata)),
            new BookTaskContentWorkflow.Observations(null,null,null,null,List.of(),
                    new BookMetadataResolution.Result(metadata,List.of())),new BookCoverPreparationStage.Result(List.of(),0));
    final BookTaskPublicationWorkflow.Plan plan=new BookTaskPublicationWorkflow.Plan(
            List.of(new GeneratedImageRecipe("fixture","1","FixtureCover",Map.of())),
            PublicationPolicy.defaultPolicy(),UUID.randomUUID(),"/output",Map.of());

    BookPublicationStage.Result execute(boolean keepGoing)throws Exception {
        return workflow.execute(saved,plan,Map.of(),new ArtifactSourceRegistry(),null,(level,message)->{},()->{},
                List.of(),keepGoing,receipts::add);
    }

    @Test void optionalRenderFailureContinuesWithoutInventingImage()throws Exception {
        asset.setTitle("书名");
        when(images.execute(any(),any(),any())).thenThrow(new BookImageGenerationFailure());
        execute(true);
        assertEquals(List.of(new BookTaskPublicationWorkflow.ImageReceipt("fixture","FAILED")),receipts);
        verify(publication).execute(any(),any(),any());
    }

    @Test void stopPolicyKeepsReceiptAndNeverPublishes()throws Exception {
        when(images.execute(any(),any(),any())).thenThrow(new BookImageGenerationFailure());
        assertThrows(BookImageGenerationFailure.class,()->execute(false));
        assertEquals("FAILED",receipts.get(0).status());
        verifyNoInteractions(publication);
    }

    @Test void frozenPathRuleReachesThePublicationPlannerWithoutChangingOutputRoot() throws Exception {
        asset.setTitle("Fixture");
        var routed=new BookTaskPublicationWorkflow.Plan(List.of(),plan.paths(),plan.outputStorageNode(),"/chosen",Map.of(),"work/{{material.fileName}}");
        workflow.execute(saved,routed,Map.of(),new ArtifactSourceRegistry(),null,(l,m)->{},()->{},List.of());
        var captured=org.mockito.ArgumentCaptor.forClass(BookPublicationStage.Input.class);
        verify(publication).execute(captured.capture(),any(),any());
        assertEquals("work/{{material.fileName}}",captured.getValue().pathRule());
        assertEquals("/chosen",captured.getValue().outputDirectory());
    }

    @Test void configurationStorageAndCancellationAreNeverIgnored()throws Exception {
        for(Exception failure:List.of(new IllegalStateException("插件版本变化"),new java.io.IOException("工作文件写入失败"),
                new java.util.concurrent.CancellationException())) {
            doThrow(failure).when(images).execute(any(),any(),any());
            assertSame(failure,assertThrows(Exception.class,()->execute(true)));
        }
        assertTrue(receipts.isEmpty());
        verifyNoInteractions(publication);
    }
}
