package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.cover.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.*;
import com.unifiedmedia.cms.pipeline.run.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import org.springframework.stereotype.Service;
import java.util.*;

/** Fixed independent operations share ownership/cancellation and real publication receipts. */
@Service
@lombok.extern.slf4j.Slf4j
public class BookOperationExecution {
    private final BookOperationStore store;
    private final BookConversionWorkflow conversions;
    private final BookCoverRefreshService covers;
    private final ManagedCoverRendering renderer;
    private final BookFileSaveStage publication;
    private final TemporaryFileService temporary;
    private final PipelineCancellationGuard cancellation;
    private final BookExecutionCancellation interrupted;
    public BookOperationExecution(BookOperationStore store,BookConversionWorkflow conversions,
            @org.springframework.context.annotation.Lazy BookCoverRefreshService covers,ManagedCoverRendering renderer,
            BookFileSaveStage publication,TemporaryFileService temporary,PipelineCancellationGuard cancellation,
            BookExecutionCancellation interrupted) {
        this.store=store;this.conversions=conversions;this.covers=covers;this.renderer=renderer;
        this.publication=publication;this.temporary=temporary;this.cancellation=cancellation;
        this.interrupted=interrupted;
    }
    public void execute(UUID run,UUID worker,UUID task) {
        cancellation.throwIfCancellationRequested(run);
        var acquired=store.begin(run,worker,task);if(acquired.isEmpty())return;
        var work=acquired.get();var lease=work.lease();var plan=work.plan();
        Runnable guard=()->{cancellation.throwIfCancellationRequested(run);store.guard(lease);};
        try {
            var receipt=plan.conversion()!=null
                    ?conversions.execute(lease.taskId(),plan.assetId(),plan.versionId(),plan.conversion(),guard).publication()
                    :refresh(lease.taskId(),plan,guard);
            guard.run();store.finish(lease,receipt,receipt.hasFailures()?"文件保存失败":null);
        } catch(Exception failure) {
            var cancelled=interrupted.resolve(run,failure);
            String message=failure instanceof com.unifiedmedia.cms.storage.spi.StorageProviderException storageFailure
                    ?com.unifiedmedia.cms.pipeline.storage.StorageFailureMessages.message(storageFailure):failure.getMessage();
            store.finish(lease,null,cancelled==null?message:null);
            if(cancelled!=null)throw cancelled;
        } finally {
            try { temporary.releaseWorkspace(lease.taskId()); }
            catch(RuntimeException failure) { log.warn("图书操作暂存清理失败，保留登记供重试"); }
        }
    }
    private VfsSaveExecutor.ExecuteResult refresh(UUID task,BookOperationPlan plan,Runnable guard)throws Exception {
        guard.run();var spec=plan.coverRefresh();
        var input=covers.inputWork(plan.assetId(),spec.expectedCover(),spec.style(),spec.manual());
        byte[] bytes=renderer.render(input.metadata().title(),input.metadata().author(),plan.assetId(),input.options());
        guard.run();
        String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        var file=temporary.createWorkspaceFile(task,"generated-cover-"+hash+".png");
        java.nio.file.Files.write(file,bytes);
        var proof=new GeneratedCoverPublication(null,hash,renderer.effectiveOptions(plan.assetId(),input.options()),
                input.oldAttachment(),null,spec.manual(),plan.assetId(),input.revision());
        var owner=new PublicationOwner(plan.assetId(),null,null,proof,Set.of());
        var batch=new PublicationBatch(task,owner,null,null,spec.storage().toString(),spec.directory(),(level,message)->{},guard);
        var command=VfsSaveCommand.fromSandbox(file.toFile(),MediaCategory.IMAGE,AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,file.getFileName().toString())
                .withProducerNode(spec.style().recipe().pluginId()).withTargetRelativePath(spec.filename());
        return publication.execute(List.of(command),batch);
    }
}
