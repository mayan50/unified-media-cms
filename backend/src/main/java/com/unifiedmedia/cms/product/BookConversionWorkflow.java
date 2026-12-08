package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.*;
import com.unifiedmedia.cms.content.cover.ConversionCoverInputs;
import com.unifiedmedia.cms.organizer.spi.BookConversionPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import org.springframework.stereotype.Service;
import java.util.*;

/** Registered edition -> frozen converter -> actual publication, without reading the original source. */
@Service
public class BookConversionWorkflow {
    private final Pf4jPluginManager plugins;
    private final BookContentService content;
    private final BookVersionDraftService versions;
    private final ConversionCoverInputs covers;
    private final TemporaryFileService temporary;
    private final BookFileSaveStage publication;
    public BookConversionWorkflow(Pf4jPluginManager plugins,BookContentService content,BookVersionDraftService versions,
            ConversionCoverInputs covers,TemporaryFileService temporary,BookFileSaveStage publication) {
        this.plugins=plugins;this.content=content;this.versions=versions;
        this.covers=covers;this.temporary=temporary;this.publication=publication;
    }
    public record Plan(String pluginId,String pluginVersion,String format,Map<String,Object> cover,
                       UUID outputStorage,String outputDirectory,String outputName) {
        public Plan {
            Objects.requireNonNull(pluginId);Objects.requireNonNull(pluginVersion);Objects.requireNonNull(outputStorage);
            com.unifiedmedia.cms.pipeline.core.MediaFormat.valueOf(format);
            if(outputDirectory==null||outputDirectory.isBlank())throw new IllegalArgumentException("转换保存目录不能为空");
            outputName=VfsSaveCommand.validateTargetRelativePath(outputName);cover=Map.copyOf(cover);
        }
    }
    public record Result(UUID versionId,String inputHash,VfsSaveExecutor.ExecuteResult publication) {}

    public Plan freeze(Map<String,Object> cover,UUID storage,String directory,String name) {
        return freeze("EPUB",cover,storage,directory,name);
    }
    public java.util.List<String> formats() {
        return plugins.captureBookConverters().keySet().stream().map(Enum::name).sorted().toList();
    }
    public java.util.List<String> formats(UUID asset,UUID version) {
        var source=content.describe(asset,version).sourceFormat();
        return plugins.captureBookConverters().entrySet().stream().filter(e->e.getValue().plugin().supportsInput(source)).map(e->e.getKey().name()).sorted().toList();
    }
    public void requireInput(String format,MediaFormat source) {
        if(!plugins.captureBookConverters().get(requireFormat(format)).plugin().supportsInput(source))
            throw new IllegalArgumentException("该版本暂不支持此输出格式，请选择可用格式");
    }
    public MediaFormat requireFormat(String format) {
        MediaFormat value=MediaFormat.valueOf(format);
        if(!plugins.captureBookConverters().containsKey(value))throw new IllegalArgumentException("该格式的转换插件或本地工具不可用");
        return value;
    }
    public Plan freeze(String format,Map<String,Object> cover,UUID storage,String directory,String name) {
        return freeze(format,MediaFormat.TXT,cover,storage,directory,name);
    }
    public Plan freeze(String format,MediaFormat source,Map<String,Object> cover,UUID storage,String directory,String name) {
        var converter=plugins.captureBookConverters().get(requireFormat(format));
        if(!"TXT".equals(format)&&!(source==MediaFormat.PDF&&"PDF".equals(format)))covers.fromSnapshot(cover);
        else cover=Map.of();
        return new Plan(converter.pluginId(),converter.version(),format,cover,storage,directory,name);
    }

    public Result execute(UUID taskId,UUID assetId,UUID versionId,Plan plan,Runnable cancellation) throws Exception {
        Objects.requireNonNull(taskId);Objects.requireNonNull(assetId);Objects.requireNonNull(versionId);cancellation.run();
        var converter=plugins.captureBookConverters().get(requireFormat(plan.format()));
        if(converter==null||!plan.pluginId().equals(converter.pluginId())||!plan.pluginVersion().equals(converter.version()))
            throw new IllegalStateException("转换插件与本次冻结版本不一致");
        var loaded=content.loadRecovering(assetId,versionId);
        requireInput(plan.format(),loaded.document().sourceFormat());
        cancellation.run();
        var cover="TXT".equals(plan.format())||(loaded.document().sourceFormat()==MediaFormat.PDF&&"PDF".equals(plan.format()))?null:covers.resolve(assetId,versionId,loaded.metadata(),covers.fromSnapshot(plan.cover()));
        cancellation.run();
        var image=cover==null?null:covers.copy(cover,name->temporary.createWorkspaceFile(taskId,name));
        var output=converter.plugin().convert(new BookConversionPlugin.Input(loaded.document(),loaded.chapters(),loaded.metadata(),image,
                new BookConversionPlugin.Workspace() {
                    public java.nio.file.Path create(String name) { return temporary.createWorkspaceFile(taskId,name); }
                    public void release(java.nio.file.Path path) { temporary.releaseFile(path); }
                },cancellation));
        cancellation.run();
        String fingerprint=ConversionInputIdentity.forFormat(plan.format(),loaded.document().contentHash(),loaded.chapters(),loaded.metadata(),cover==null?null:cover.hash());
        var drafts=versions.readRegistered(assetId,versionId);
        var owner=new PublicationOwner(assetId,versionId,fingerprint,null,Set.of());
        var batch=new PublicationBatch(taskId,owner,drafts.asset(),drafts.detail(),plan.outputStorage().toString(),
                plan.outputDirectory(),(level,message)->{},cancellation);
        var command=VfsSaveCommand.fromSandbox(new java.io.File(output.getLocalPath()),MediaCategory.BOOK,
                AssetRole.CONVERTED_DOCUMENT,TargetEntityType.ASSET_FILE,output.getFileName())
                .withProducerNode(plan.pluginId()).withTargetRelativePath(plan.outputName());
        var saved=publication.execute(List.of(command),batch);
        return new Result(versionId,fingerprint,saved);
    }
}
