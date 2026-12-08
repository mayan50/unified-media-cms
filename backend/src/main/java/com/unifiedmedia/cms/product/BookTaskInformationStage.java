package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ManualIdentityCorrection;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import org.springframework.stereotype.Service;
import java.nio.file.Path;
import java.util.*;

/** Read, bind evidence, extract, then commit drafts. Plugin work never runs under the draft transaction. */
@Service
public final class BookTaskInformationStage {
    private static final ThreadLocal<BookReaderPlugin.ReadProgress> CURRENT_PROGRESS = new ThreadLocal<>();
    private final BookInformationStage information;
    private final BookTaskDrafts drafts;
    private final BookDocumentPurposeReview purposes;
    public BookTaskInformationStage(BookInformationStage information,BookTaskDrafts drafts,BookDocumentPurposeReview purposes){this.information=information;this.drafts=drafts;this.purposes=purposes;}
    @FunctionalInterface public interface ScopedCall<T> { T run() throws java.io.IOException; }
    public static <T> T withProgress(BookReaderPlugin.ReadProgress progress, ScopedCall<T> action) throws java.io.IOException {
        var previous = CURRENT_PROGRESS.get();
        CURRENT_PROGRESS.set(progress == null ? BookReaderPlugin.ReadProgress.NOOP : progress);
        try { return action.run(); }
        finally {
            if (previous == null) CURRENT_PROGRESS.remove();
            else CURRENT_PROGRESS.set(previous);
        }
    }
    public record Correction(String path,String inputHash,Map<String,String> fields) {
        public Correction {
            if(path==null||path.isBlank()||inputHash==null||!inputHash.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("人工纠正缺少文件身份，请重新选择文件");
            fields=ManualIdentityCorrection.validate(fields);
        }
    }
    public record Result(BookInformationStage.Result information,BookTaskDrafts.State drafts) {}
    public Result execute(UUID runId,UUID taskId,BookInformationConfiguration.Plan configuration,VfsFile source,
                          Correction correction,
                          BookReaderPlugin.Workspace workspace,Runnable cancellation) throws java.io.IOException {
        return execute(runId,taskId,configuration,source,correction,workspace,cancellation,null,null);
    }
    public Result execute(UUID runId,UUID taskId,BookInformationConfiguration.Plan configuration,VfsFile source,Correction correction,
                          BookReaderPlugin.Workspace workspace,Runnable cancellation,ConfirmedFragments.Part fragment) throws java.io.IOException {
        return execute(runId,taskId,configuration,source,correction,workspace,cancellation,fragment,null);
    }
    public Result execute(UUID runId,UUID taskId,BookInformationConfiguration.Plan configuration,VfsFile source,Correction correction,
                          BookReaderPlugin.Workspace workspace,Runnable cancellation,ConfirmedFragments.Part fragment,
                          BookReaderPlugin.ReadProgress progress) throws java.io.IOException {
        var effectiveProgress = progress != null ? progress
                : Objects.requireNonNullElse(CURRENT_PROGRESS.get(), BookReaderPlugin.ReadProgress.NOOP);
        Objects.requireNonNull(runId);Objects.requireNonNull(taskId);Objects.requireNonNull(configuration);Objects.requireNonNull(source);Objects.requireNonNull(cancellation);
        var plan=configuration.plugins();
        if(source.getFormat()!=plan.format()||source.getLocalPath()==null)
            throw new IllegalArgumentException("任务来源与读取方案不一致");
        var prepared=new java.util.concurrent.atomic.AtomicReference<BookTaskDrafts.State>();
        var fields=new java.util.LinkedHashMap<String,String>(correction==null?Map.of():correction.fields());
        if(fragment!=null)fields.put("title",fragment.title());
        var result=information.execute(plan,new BookReaderPlugin.Input(Path.of(source.getLocalPath()),source.getFileName(),source.getSize(),
                        source.getContentHash(),configuration.reader().values(),workspace,plan.format(),cancellation,effectiveProgress),fields,configuration.model(),null,
                new AiCapability.Context(runId,taskId,"book-identity"),read->{
                    if(correction!=null&&(!correction.path().equals(source.getRemotePath())||!correction.inputHash().equals(read.sourceHash())))
                        throw new IllegalStateException("文件内容已变化，请重新确认人工资料");
                    source.setContentHash(read.sourceHash());source.setSize(read.sourceBytes());
                    purposes.requireChoice(taskId,read);
                    prepared.set(fragment==null?drafts.prepare(runId,taskId,source):drafts.prepare(runId,taskId,source,fragment));
                },cancellation);
        var state=Objects.requireNonNull(prepared.get(),"读取结果尚未绑定任务");
        cancellation.run();
        BookMetadataResolution.resolve(List.of(new EnrichmentResult("book_identity",result.identity().fields())),
                state.asset(),state.book(),List.of(),result.file().cover()!=null);
        return new Result(result,drafts.commit(state));
    }
}
