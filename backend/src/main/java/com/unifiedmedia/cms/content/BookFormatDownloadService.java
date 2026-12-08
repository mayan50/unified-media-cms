package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.reprocess.ReprocessService;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.Path;
import java.util.UUID;

/** Format downloads reuse conversion jobs and verified response copies. No second job state machine. */
@Service @RequiredArgsConstructor
public class BookFormatDownloadService {
    private final BookContentService content;
    private final AssetFileRepository files;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final ManagedFileReadService reads;
    private final TemporaryFileService temporary;
    private final ReprocessService conversions;
    private final JdbcTemplate jdbc;
    private final com.unifiedmedia.cms.content.cover.ConversionCoverInputs covers;
    private final BookConversionRefreshQueue refresh;
    private final com.unifiedmedia.cms.product.BookConversionWorkflow conversion;
    private final PipelineRunExecutor executor;
    private final TransactionTemplate transactions;

    public record Preparation(String status, UUID jobId, UUID runId, boolean dispatchRequired, UUID fileId) {
        public Preparation(String status, UUID jobId, UUID runId, boolean dispatchRequired) {
            this(status, jobId, runId, dispatchRequired, null);
        }
    }
    public record Download(Path copy,String fileName) {
        @Override public String toString() { return "FormatDownload{resource=***}"; }
    }

    public Preparation prepare(UUID assetId,UUID versionId,String format) {
        return prepare(assetId,versionId,format,null);
    }

    public Preparation prepare(UUID assetId,UUID versionId,String format,com.unifiedmedia.cms.content.cover.CoverStyleSettings override) {
        requireFormat(format);
        var result = transactions.execute(s -> locateOrQueue(assetId, versionId, format, override, true));
        if (result.fileId() == null) return result;
        try {
            var file = files.findById(result.fileId()).orElseThrow(() -> new ContentResourceException(ContentResourceException.State.MISSING));
            temporary.releaseFile(borrow(file));
            refresh.verifiedAvailable(versionId);
            return result;
        } catch (ContentResourceException absent) {
            if (absent.state() != ContentResourceException.State.MISSING) throw absent;
            return transactions.execute(s -> locateOrQueue(assetId, versionId, format, override, false));
        }
    }

    private Preparation locateOrQueue(UUID assetId, UUID versionId, String format,
            com.unifiedmedia.cms.content.cover.CoverStyleSettings override, boolean reuseExisting) {
        // describe takes the work lock. Keep it through the lookup and job registration
        // so download, reading and manual conversion join the same run.
        String identity=currentIdentity(assetId,versionId,format,override);
        var active=jdbc.query("""
                SELECT r.job_id,r.id FROM pipeline_tasks t JOIN pipeline_runs r ON r.id=t.run_id
                WHERE t.asset_id=? AND t.content_version_id=? AND r.job_configs_snapshot->>'product.id'='book-conversion'
                AND COALESCE(r.job_configs_snapshot->'product.options'->>'format','EPUB')=?
                AND r.status IN ('QUEUED','RUNNING','PENDING_ARBITRATION','CANCELLING')
                AND t.status NOT IN ('SUCCESS','WARN','FAILED','CANCELLED','SKIPPED') ORDER BY r.created_at DESC LIMIT 1
                """,(row,index)->new Preparation("WAITING",row.getObject(1,UUID.class),row.getObject(2,UUID.class),false),assetId,versionId,format);
        if (!active.isEmpty()) return active.get(0);
        var file=existing(assetId,versionId,format);
        if (reuseExisting && fresh(file,identity)) return new Preparation("READY",null,null,false,file.getId());
        var submitted=conversions.convert(assetId,versionId,format,override);
        return new Preparation("WAITING",submitted.jobId(),submitted.runId(),true);
    }

    /** Read-only waiting: never creates jobs or repeats a failed conversion. */
    public Preparation status(UUID assetId,UUID versionId,String format,UUID runId) {
        return status(assetId,versionId,format,runId,null);
    }

    public Preparation status(UUID assetId,UUID versionId,String format,UUID runId,com.unifiedmedia.cms.content.cover.CoverStyleSettings override) {
        requireFormat(format);
        var run=jdbc.query("""
                SELECT r.job_id,r.status FROM pipeline_runs r JOIN pipeline_tasks t ON t.run_id=r.id
                WHERE r.id=? AND t.asset_id=? AND t.content_version_id=?
                AND r.job_configs_snapshot->>'product.id'='book-conversion'
                AND COALESCE(r.job_configs_snapshot->'product.options'->>'format','EPUB')=?
                """,(row,index)->new Preparation(row.getString(2),row.getObject(1,UUID.class),runId,false),runId,assetId,versionId,format);
        if (run.size()!=1) throw new IllegalArgumentException("转换记录不属于此版本");
        var found=run.get(0);
        return switch(found.status()) {
            case "SUCCESS","WARN" -> {
                var file=existing(assetId,versionId,format);
                if (file==null || !"VALID".equals(file.getPublicationState()) || file.getMediaDetails()==null
                        || !(file.getMediaDetails().get(ConversionInputIdentity.KEY) instanceof String))
                    yield new Preparation("FAILED",found.jobId(),runId,false);
                boolean ready = fresh(file,currentIdentity(assetId,versionId,format,override));
                yield new Preparation(ready ? "READY" : "OUTDATED",found.jobId(),runId,false,ready ? file.getId() : null);
            }
            case "FAILED","CANCELLED" -> found;
            default -> new Preparation("WAITING",found.jobId(),runId,false);
        };
    }

    public Download download(UUID assetId,UUID versionId,String format) {
        return download(assetId,versionId,format,null);
    }

    public Download download(UUID assetId,UUID versionId,String format,com.unifiedmedia.cms.content.cover.CoverStyleSettings override) {
        requireFormat(format);
        var description=content.describe(assetId,versionId);
        String identity=ConversionInputIdentity.forFormat(format,description.bodyHash(),description.chapters(),description.metadata(),"TXT".equals(format)||(description.sourceFormat()==com.unifiedmedia.cms.pipeline.core.MediaFormat.PDF&&"PDF".equals(format))?null:covers.currentIdentity(assetId,versionId,description.metadata(),override));
        var file=existing(assetId,versionId,format);
        if (!fresh(file,identity)) throw new IllegalStateException("资料或生成文件已变化，请重新选择格式下载");
        Path copy=borrow(file);
        try {
            if (!identity.equals(currentIdentity(assetId,versionId,format,override)))
                throw new IllegalStateException("下载准备期间资料发生变化，请重新下载");
            String name=description.metadata().title();
            if (name==null || name.isBlank()) name="book";
            name=name.replaceAll("[\\x00-\\x1f\\x7f/\\\\:*?\"<>|]","_");
            if (name.codePointCount(0,name.length())>120) name=name.substring(0,name.offsetByCodePoints(0,120));
            return new Download(copy,name+"."+format.toLowerCase(java.util.Locale.ROOT));
        } catch (RuntimeException failure) { temporary.releaseFile(copy);throw failure; }
    }

    public Preparation prepareFile(UUID assetId,UUID versionId,UUID fileId) {
        var file=files.findById(fileId).filter(f->assetId.equals(f.getAssetId())&&versionId.equals(f.getContentVersionId())&&"CONVERSION".equals(f.getPublicationPurpose()))
                .orElseThrow(()->new IllegalArgumentException("生成文件不属于此版本"));
        return prepare(assetId,versionId,file.getMediaFormat());
    }

    public String runFormat(UUID runId) {
        return jdbc.queryForObject("SELECT COALESCE(job_configs_snapshot->'product.options'->>'format','EPUB') FROM pipeline_runs WHERE id=? AND job_configs_snapshot->>'product.id'='book-conversion'",String.class,runId);
    }

    public UUID dispatchTask(UUID runId) {
        return jdbc.queryForObject("SELECT id FROM pipeline_tasks WHERE run_id=?",UUID.class,runId);
    }

    public boolean dispatchIfRequired(Preparation preparation) {
        return !preparation.dispatchRequired() || executor.dispatch("start", preparation.runId(),
                dispatchTask(preparation.runId()), () -> executor.executeRun(preparation.runId()));
    }

    private String currentIdentity(UUID assetId,UUID versionId,String format,com.unifiedmedia.cms.content.cover.CoverStyleSettings override) {
        var d=content.describe(assetId,versionId);
        return ConversionInputIdentity.forFormat(format,d.bodyHash(),d.chapters(),d.metadata(),"TXT".equals(format)||(d.sourceFormat()==com.unifiedmedia.cms.pipeline.core.MediaFormat.PDF&&"PDF".equals(format))?null:covers.currentIdentity(assetId,versionId,d.metadata(),override));
    }
    private AssetFile existing(UUID assetId,UUID versionId,String format) {
        var matches=files.findByAssetId(assetId).stream().filter(f->versionId.equals(f.getContentVersionId())
                && "CONVERSION".equals(f.getPublicationPurpose()) && format.equals(f.getMediaFormat())).toList();
        if (matches.size()>1) throw new IllegalStateException("该版本存在多个同格式产物，请检查文件记录");
        return matches.isEmpty() ? null : matches.get(0);
    }
    private static boolean fresh(AssetFile file,String identity) {
        return file!=null && "VALID".equals(file.getPublicationState()) && file.getMediaDetails()!=null
                && identity.equals(file.getMediaDetails().get(ConversionInputIdentity.KEY));
    }
    private Path borrow(AssetFile file) {
        var node=nodes.findById(file.getStorageNodeId()).orElseThrow(()->new ContentResourceException(ContentResourceException.State.UNAVAILABLE));
        try {
            if (Boolean.TRUE.equals(node.getIsMaintaining())) throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
            var adapter=adapters.getAdapter(node.getProviderType());
            if (!adapter.exists(node,file.getRemotePath())) {
                if (!adapter.testConnection(node).success()) throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
                throw new ContentResourceException(ContentResourceException.State.MISSING);
            }
            return reads.borrow(node,VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType())
                    .remotePath(file.getRemotePath()).fileName(file.getFileName()).build())
                    .orElseThrow(()->new IllegalStateException("下载产物不是受管转换文件"));
        } catch (ContentResourceException failure) { throw failure; }
        catch (Exception failure) { throw new IllegalStateException("生成文件暂不可下载，请检查存储或处理记录"); }
    }
    private void requireFormat(String format) { conversion.requireFormat(format); }
}
