package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;

/** Fixed information stage: one format reader followed by identity extraction, never a graph. */
@Service
public final class BookInformationStage {
    private final Pf4jPluginManager plugins;
    public BookInformationStage(Pf4jPluginManager plugins){this.plugins=plugins;}

    public record Plan(@com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
                       MediaFormat format,String readerPlugin,String readerVersion,String identityPlugin,String identityVersion,
                       String chapterPlugin,String chapterVersion) {}
    public record Result(BookReaderPlugin.Result file,BookIdentityPlugin.Result identity,
                         com.unifiedmedia.cms.pipeline.payload.ChapterCatalog chapters) {}
    @FunctionalInterface public interface ReadEvidence {
        /** Bind the verified raw input to the task before any task-scoped model/memo operation. */
        void recorded(BookReaderPlugin.Result file);
    }

    public Plan plan(MediaFormat format){
        var reader=plugins.captureBookReaders().require(format);
        var identity=plugins.requireBookIdentity(format);
        var chapters=plugins.requireBookChapters();
        return new Plan(format,reader.pluginId(),reader.version(),identity.pluginId(),identity.version(),chapters.pluginId(),chapters.version());
    }

    /** Caller persists the plan/options and owns cancellation, source binding and workspace cleanup. */
    public Result execute(Plan plan,BookReaderPlugin.Input input,Map<String,String> verifiedCorrections,
                          String model,String chapterPattern,AiCapability.Context execution,ReadEvidence evidence,
                          Runnable cancellationCheckpoint) throws IOException {
        Objects.requireNonNull(plan);Objects.requireNonNull(input);Objects.requireNonNull(cancellationCheckpoint);Objects.requireNonNull(evidence);
        var reader=plugins.captureBookReaders().require(plan.format());
        var identity=plugins.requireBookIdentity(plan.format());
        var chapters=plugins.requireBookChapters();
        if(!reader.pluginId().equals(plan.readerPlugin())||!reader.version().equals(plan.readerVersion())
                ||!identity.pluginId().equals(plan.identityPlugin())||!identity.version().equals(plan.identityVersion())
                ||!chapters.pluginId().equals(plan.chapterPlugin())||!chapters.version().equals(plan.chapterVersion()))
            throw new IllegalStateException("本次运行所需插件版本已变化，请恢复原版本后继续");
        cancellationCheckpoint.run();
        var file=reader.reader().readBook(new BookReaderPlugin.Input(input.source(),input.fileName(),input.declaredSize(),input.expectedHash(),input.options(),input.workspace(),plan.format(),cancellationCheckpoint,input.progress()));
        if(file.document().sourceFormat()!=plan.format())throw new IllegalStateException("读取插件返回了错误的文档格式");
        cancellationCheckpoint.run();
        evidence.recorded(file);
        var catalog=chapters.plugin().extract(file.document(),file.nativeChapters(),chapterPattern);
        cancellationCheckpoint.run();
        var extracted=identity.plugin().extract(new BookIdentityPlugin.Input(file.document(),file.metadata(),verifiedCorrections,
                model,identity.ai(),identity.memo(),execution));
        cancellationCheckpoint.run();
        return new Result(file,extracted,catalog);
    }
}
