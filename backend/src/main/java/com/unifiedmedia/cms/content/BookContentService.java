package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import java.nio.charset.*;
import java.util.*;

/** Formal content consumer boundary. No network metadata lookup, no conversion, no body in SQL. */
@Service
@RequiredArgsConstructor
public class BookContentService {
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final BookWorkMetadataRepository workMetadata;
    private final AssetFileRepository files;
    private final StorageNodeRepository nodes;
    private final AssetAttachmentRepository attachments;
    private final TrashFileRepository trash;
    private final BookContentStorage storage;
    private final BookContentLocation location;
    private final PlatformTransactionManager transactions;
    private final JdbcTemplate jdbc;
    private final BookVersionMetadataService versionMetadata;
    private final BookConversionRefreshQueue conversionRefresh;
    private final com.unifiedmedia.cms.content.cover.BookCoverRefreshQueue coverRefresh;
    private final BookVersionRelationsService versionRelations;
    private final BookVersionSourceDataService sourceData;
    private final BookVersionAttachmentService versionImages;
    private final TaskMetadataStagingService taskMetadata;
    private final BookDraftMetadataWriter draftWriter;
    private final TaskImageStagingService taskImages;
    private final PipelineTaskRepository tasks;
    private final ManagedResourceCleanup resourceCleanup;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final SourceDocumentRecovery sourceRecovery;
    private final BookPublicationIdentityService publicationIdentity;
    private final CollectionFileRepository collectionFiles;
    private final CollectionGroupRepository collectionGroups;
    private final CollectionEntryRepository collectionEntries;
    private final MediaLibraryDirectoryRepository libraryDirectories;

    public record Loaded(UUID versionId, BookDocument document, ChapterCatalog chapters, ResolvedMetadata metadata) {
        @Override public String toString() { return "LoadedBookContent{content=***, metadata=***}"; }
    }

    @Transactional(readOnly=true)
    public List<BookContentVersionView> listVersions(UUID assetId) {
        Asset owner=assets.findById(assetId).orElseThrow(()->new IllegalArgumentException("作品不存在"));
        return versions.findByAssetIdOrderByCreatedAtAsc(assetId).stream().map(version->{
            var effective=versionMetadata.effectiveFields(version);
            return new BookContentVersionView(version.getId(),version.getLogicalName(),
                    version.getTitleOverride(),
                    summaryText(effective.get("publisher")),summaryText(effective.get("language")),
                    summaryText(effective.get("translator")),summaryText(effective.get("isbn")),
                    version.getNonWhitespaceCharCount(),version.getChapterCatalog().chapters().size(),
                    version.getId().equals(owner.getSelectedContentVersionId()),version.getCreatedAt(),
                    version.getTitleOverride(), version.getSummaryOverride(), version.getCoverAttachmentId(),
                    version.getRowVersion(), conversionRefresh.view(version.getId()),version.getCoverAttachmentId()==null?null:
                        attachments.findById(version.getCoverAttachmentId()).filter(a->Boolean.TRUE.equals(a.getGeneratedCover()))
                            .map(a->new BookContentVersionView.GeneratedCover(a.getGeneratedCoverLayout(),a.getGeneratedCoverPalette(),coverRefresh.view(version.getId()),com.unifiedmedia.cms.content.cover.BookCoverRefreshService.editorOptions(a))).orElse(null),
                    files.findById(version.getDocumentFileId()).map(AssetFile::getResourceState).orElse("MISSING"),version.getSourceFormat());
        }).toList();
    }

    private static String summaryText(Object value) { return value instanceof String text ? text : null; }

    /** Title/description are version-owned; cover selection retains its transitional semantics. */
    public record VersionMetadataUpdate(Long expectedRowVersion, String titleOverride,
                                        String summaryOverride, UUID coverAttachmentId) {
        @Override public String toString() { return "VersionMetadataUpdate{metadata=***}"; }
    }

    @Transactional
    public void updateVersionMetadata(UUID assetId, UUID versionId, VersionMetadataUpdate update) {
        if (update == null || update.expectedRowVersion() == null || update.expectedRowVersion() < 0)
            throw new IllegalArgumentException("缺少有效的版本修订，请刷新后重试");
        if (update.titleOverride() == null || update.titleOverride().isBlank() || update.titleOverride().length() > 8192)
            throw new IllegalArgumentException("版本书名不能为空，且不能超过8192字");
        if (update.summaryOverride() != null && update.summaryOverride().length() > 1024 * 1024)
            throw new IllegalArgumentException("版本简介过长");
        assets.lockContentOwner(assetId).orElseThrow(() -> new IllegalArgumentException("作品不存在"));
        var version = versions.findById(versionId).filter(v -> assetId.equals(v.getAssetId()))
                .orElseThrow(() -> new IllegalArgumentException("正文版本不存在或不属于此作品"));
        if (version.getRowVersion() != update.expectedRowVersion())
            throw new IllegalStateException("版本资料已变化，请刷新后重新确认");
        boolean changed=!Objects.equals(version.getTitleOverride(),update.titleOverride())
                || !Objects.equals(version.getSummaryOverride(),update.summaryOverride())
                || !Objects.equals(version.getCoverAttachmentId(),update.coverAttachmentId());
        if(!Objects.equals(version.getCoverAttachmentId(),update.coverAttachmentId()))
            versionImages.selectCover(assets.findById(assetId).orElseThrow(),versionId,update.coverAttachmentId());
        version.setTitleOverride(update.titleOverride());
        version.setSummaryOverride(update.summaryOverride());
        version.setCoverAttachmentId(update.coverAttachmentId());
        versions.saveAndFlush(version);
        if(changed) {
            versions.findByAssetIdOrderByCreatedAtAsc(assetId).forEach(body->conversionRefresh.request(body.getId()));
            coverRefresh.requestWork(assetId);
        }
    }

    /** Task→work ownership transaction; never acquire parent locks after the task lock.
     * Parent status is read as fresh scalars, not a preloaded JPA entity. This method
     * takes no parent row lock across I/O; concurrent cancellation still converges
     * at the execution control checkpoints, rather than forcibly interrupting I/O.
     */
    @Transactional
    public UUID storeForTask(UUID taskId,UUID runId,UUID assetId,VfsFile source,BookDocument document,
            ChapterCatalog chapters,ResolvedMetadata metadata) {
        var task=tasks.lockById(taskId).orElseThrow(()->new IllegalStateException("正文保存任务不存在"));
        var parents=jdbc.query("""
                SELECT job_id,status,job_configs_snapshot->'resource.location',
                       (job_configs_snapshot->'product.archiveCorrection'->>'assetId')::uuid,
                       source_file_action_snapshot,
                       job_configs_snapshot->>'product.outputStorageNodeId',
                       job_configs_snapshot->>'product.outputDirectory'
                FROM pipeline_runs WHERE id=?
                """, (row,index)->new RunOwner(row.getObject(1,UUID.class),PipelineRunStatus.valueOf(row.getString(2)),
                row.getString(3),row.getObject(4,UUID.class),row.getString(5),row.getString(6),row.getString(7)),runId);
        if (parents.size()!=1) throw new IllegalStateException("正文保存运行不存在");
        var run=parents.get(0);
        if (!runId.equals(task.getRunId()) || !run.jobId().equals(task.getJobId()) || !assetId.equals(task.getAssetId()))
            throw new IllegalStateException("正文保存任务归属不一致");
        if (run.status()==PipelineRunStatus.CANCELLING || run.status()==PipelineRunStatus.CANCELLED)
            throw new com.unifiedmedia.cms.pipeline.run.PipelineCancellationException(runId,run.status(),"运行已请求取消");
        if (!"RUNNING".equals(task.getStatus())) throw new IllegalStateException("正文保存任务不在执行中");
        if(task.getContentVersionSnapshot()!=null && task.getContentVersionId()==null)
            throw new IllegalStateException("本次记录对应的正文版本已删除，不能恢复为其他版本");
        if(task.getContentVersionId()!=null) {
            validate(document,chapters);validateSource(source);
            assets.lockContentOwner(assetId).orElseThrow(()->new IllegalStateException("作品不存在"));
            var bound=versions.findById(task.getContentVersionId()).filter(v->assetId.equals(v.getAssetId()))
                    .orElseThrow(()->new IllegalStateException("任务版本不存在或归属已变化"));
            var initial=new LinkedHashMap<>(bound.getRegistrationIdentity());initial.remove("publication");
            var incoming=new LinkedHashMap<>(registrationIdentity(source,document,chapters,metadata));incoming.remove("publication");
            // Replaying the same task/body cannot create another edition just because
            // manual publication metadata changed since its first registration.
            var initialRead=new LinkedHashMap<>(initial);var incomingRead=new LinkedHashMap<>(incoming);
            initialRead.remove("storageNodeId");initialRead.remove("address");incomingRead.remove("storageNodeId");incomingRead.remove("address");
            boolean boundAddress=Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM asset_source_bindings WHERE content_version_id=? AND asset_id=?
                        AND storage_node_id=? AND resource_address=? AND raw_content_hash=?)
                    """,Boolean.class,bound.getId(),assetId,source.getStorageNodeId(),source.getRemotePath(),source.getContentHash()));
            if(initial.equals(incoming) || initialRead.equals(incomingRead) && boundAddress) {
                try { load(assetId,bound.getId()); }
                catch(ContentResourceException failure) {
                    if(failure.state()!=ContentResourceException.State.MISSING) throw failure;
                    repairMissing(bound,document,snapshotTarget(run.resourceLocation()));
                }
                bind(bound,source);
                task.setInputContentHash(source.getContentHash());tasks.saveAndFlush(task);
                return bound.getId();
            }
            // Identity must be established before any edition-owned write, never
            // inferred here from the old task/path after a changed source was read.
            throw new IllegalStateException("来源内容已变化，需要按新输入重新识别后登记");
        }
        if(task.getInputContentHash()!=null && !task.getInputContentHash().equals(source.getContentHash()))
            throw new IllegalStateException("本次读取内容与任务输入证据不一致");
        // A reused body can still have new metadata from full reprocessing. Capture
        // staging under its original owner, before unique-source identity can rebind it.
        var owner=assets.lockContentOwner(assetId).orElseThrow(()->new IllegalStateException("作品不存在"));
        var pending=task.getWorkingMetadata()==null?null:taskMetadata.read(task,owner,source.getFileName());
        UUID registrationOwner=identifiedOwner(task,assetId,metadata,run.previousArchiveOwner());
        owner=assets.lockContentOwner(registrationOwner).orElseThrow(()->new IllegalStateException("作品不存在"));
        boolean archiveOriginalPlanned = run.sourceFileAction() != null && !"NONE".equalsIgnoreCase(run.sourceFileAction());
        var storageTarget = effectiveStorageTarget(run, archiveOriginalPlanned);
        var stored=storeWithTarget(registrationOwner,source,document,chapters,metadata,storageTarget,archiveOriginalPlanned);
        UUID id=stored.id();
        taskImages.transfer(task,id);
        // Empty locked values cannot be represented by FieldValue(null), but their
        // automation protection must survive the pending -> registered transition.
        var persisted=versions.findById(id).orElseThrow();
        // New editions already register incoming metadata/relations and must never
        // overwrite shared bibliography or duplicate reviews a second time here.
        if(stored.reused()&&pending!=null) {
            if(!Boolean.TRUE.equals(owner.getAutomationLocked()))
                draftWriter.merge(persisted,pending.asset(),pending.book(),false);
            sourceData.write(owner,persisted,pending.asset(),false);
        }
        persisted.getLockedFields().addAll(taskMetadata.lockedFields(task));versions.saveAndFlush(persisted);
        task.setContentVersionId(id);
        task.setInputContentHash(source.getContentHash());
        task.setContentVersionSnapshot(Map.of("versionId",id.toString(),"contentHash",document.contentHash()));
        task.setWorkingMetadata(null);
        tasks.saveAndFlush(task);
        if(!registrationOwner.equals(assetId)) removeEmptyInputOwner(assetId);
        return id;
    }

    private void removeEmptyInputOwner(UUID id) {
        var owner=assets.findById(id).orElse(null);
        if(owner==null || !owner.isTitleProvisional() || versions.existsByAssetId(id)
                || !files.findByAssetId(id).isEmpty() || !attachments.findByAssetId(id).isEmpty()) return;
        if(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE asset_id=?",Long.class,id)!=0
                || jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=?",Long.class,id)!=0) return;
        assets.delete(owner);assets.flush(); // empty provisional row only; no physical deletion
    }

    /** Only a fresh, unregistered input may join an already identified work. */
    private UUID identifiedOwner(PipelineTask task,UUID provisionalId,ResolvedMetadata metadata,UUID previousArchiveOwner) {
        if(versions.existsByAssetId(provisionalId)) return provisionalId;
        var provisional=assets.findById(provisionalId).orElseThrow();
        if(!provisional.isTitleProvisional() || !files.findByAssetId(provisionalId).isEmpty()
                || Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM asset_attachments a WHERE a.asset_id=?
                        AND NOT EXISTS(SELECT 1 FROM task_image_staging s WHERE s.attachment_id=a.id))
                    """,Boolean.class,provisionalId))) return provisionalId;
        var ids=publicationIdentity.identifiers(metadata);
        publicationIdentity.lockIdentities(ids);
        Set<UUID> matches=new LinkedHashSet<>(publicationIdentity.owners(ids));
        matches.remove(previousArchiveOwner);
        if(matches.size()>1) throw new IllegalStateException("出版身份对应多个图书，未自动归入；请核对并重新选择来源资料");
        if(matches.isEmpty()) return provisionalId;
        UUID target=matches.iterator().next();
        if(target.equals(provisionalId)) return provisionalId;
        for(UUID owner:java.util.stream.Stream.of(provisionalId,target).sorted().toList())
            assets.lockContentOwner(owner).orElseThrow(()->new IllegalStateException("识别目标作品已变化"));
        Set<UUID> freshMatches=new LinkedHashSet<>(publicationIdentity.owners(ids));
        freshMatches.remove(previousArchiveOwner);
        if(!freshMatches.equals(Set.of(target))) return provisionalId;
        // This is new-input registration, not a correction or edition overwrite.
        // Its own staging/locks travel with the task; no target bibliography is copied.
        task.setAssetId(target);tasks.saveAndFlush(task);
        return target;
    }

    @Transactional(readOnly=true)
    public UUID ownerOfVersion(UUID versionId) {
        return versions.findById(versionId).orElseThrow(()->new IllegalStateException("正文版本不存在")).getAssetId();
    }
    private record RunOwner(UUID jobId,PipelineRunStatus status,String resourceLocation,UUID previousArchiveOwner,
            String sourceFileAction,String preferredOutputStorageNodeId,String preferredOutputDirectory) {}

    private BookContentLocation.Target effectiveStorageTarget(RunOwner run, boolean archiveOriginalPlanned) {
        if (!archiveOriginalPlanned
                && run.preferredOutputStorageNodeId() != null && !run.preferredOutputStorageNodeId().isBlank()
                && run.preferredOutputDirectory() != null && !run.preferredOutputDirectory().isBlank()) {
            try {
                var node = nodes.findById(UUID.fromString(run.preferredOutputStorageNodeId())).orElse(null);
                if (node != null) {
                    return new BookContentLocation.Target(node, run.preferredOutputDirectory());
                }
            } catch (IllegalArgumentException ignored) {
                // fall back to resource.location snapshot
            }
        }
        return snapshotTarget(run.resourceLocation());
    }

    private BookContentLocation.Target snapshotTarget(String json) {
        return location.fromSnapshot(json);
    }

    @Transactional
    public UUID store(UUID assetId, VfsFile source, BookDocument document, ChapterCatalog chapters, ResolvedMetadata metadata) {
        return storeWithTarget(assetId,source,document,chapters,metadata,null).id();
    }

    private record StoredRegistration(UUID id,boolean reused) {}
    private StoredRegistration storeWithTarget(UUID assetId,VfsFile source,BookDocument document,ChapterCatalog chapters,
            ResolvedMetadata metadata,BookContentLocation.Target target) {
        return storeWithTarget(assetId,source,document,chapters,metadata,target,true);
    }
    private StoredRegistration storeWithTarget(UUID assetId,VfsFile source,BookDocument document,ChapterCatalog chapters,
            ResolvedMetadata metadata,BookContentLocation.Target target,boolean archiveOriginalPlanned) {
        validate(document, chapters);
        validateSource(source);
        Asset owner=assets.lockContentOwner(assetId).orElseThrow(() -> new IllegalArgumentException("作品不存在"));
        var identity=registrationIdentity(source,document,chapters,metadata);
        String registrationHash=registrationHash(identity);
        var existing=versions.findFirstByAssetIdAndRegistrationHashOrderByCreatedAtAscIdAsc(assetId,registrationHash);
        if(existing.isEmpty()) {
            // The work has already been explicitly selected or established by unique source identity.
            // Hash is only a shortlist: original bytes, decoded content, chapter interpretation,
            // format/charset/name and edition publication evidence must ALL match.
            var matches=versions.findByAssetIdAndContentHash(assetId,document.contentHash()).stream()
                    .filter(v->crossPathEquivalent(v,identity,document,chapters,metadata)).toList();
            if(matches.size()==1) existing=Optional.of(matches.get(0));
        }
        if(existing.isPresent() && target!=null && !livesUnderTarget(existing.get(),target)) {
            // Retargeted run (e.g. reprocessing into another output library): the matched edition's
            // body belongs to another output root, and collection_files.asset_file_id is globally
            // unique, so reusing it would register nothing into the new target while still reporting
            // success. Reuse an edition already materialized under this target (idempotent retarget),
            // otherwise fall through and register a fresh edition below; ambiguity is never merged.
            var localEditions=versions.findByAssetIdAndContentHash(assetId,document.contentHash()).stream()
                    .filter(v->crossPathEquivalent(v,identity,document,chapters,metadata))
                    .filter(v->livesUnderTarget(v,target)).toList();
            existing=localEditions.size()==1?Optional.of(localEditions.get(0)):Optional.empty();
        }
        if (existing.isPresent()) {
            if (!identity.equals(existing.get().getRegistrationIdentity())
                    && !crossPathEquivalent(existing.get(),identity,document,chapters,metadata))
                throw new IllegalStateException("版本登记身份冲突");
            var current=existing.get();
            try { load(assetId,current.getId()); }
            catch (ContentResourceException failure) {
                // Only an exact, already validated incoming registration may repair a missing body.
                // Corruption/connection failures must never be treated as proof of absence.
                if (failure.state()!=ContentResourceException.State.MISSING) throw failure;
                repairMissing(current,document,target);
            }
            bind(existing.get(),source);
            return new StoredRegistration(existing.get().getId(),true);
        }
        // Validate incoming detail structure before allocating formal storage.
        var seriesNumber=decimal(metadata,"seriesNumber");
        var totalBooks=integer(metadata,"totalBooks");
        var rating=decimal(metadata,"rating");
        var extraData=extraData(metadata);
        AssetFile file=canUseDirectRebuildableTxt(document,target,archiveOriginalPlanned)
                ? registerDirectRebuildableTxt(assetId,source,document)
                : writeBody(assetId,document,target);
        // Only the first registration may adopt the work's pre-registration identity.
        // Later versions use their own incoming evidence, never another version's values.
        boolean first=versions.findByAssetIdOrderByCreatedAtAsc(assetId).isEmpty();
        String title=text(metadata,"title");
        if (title==null || title.isBlank()) title=first ? owner.getTitle() : document.logicalName();
        var authorValue=metadata==null ? null : metadata.fields().get("author");
        List<String> authors=authorValue==null ? (first ? jdbc.queryForList("""
                SELECT DISTINCT c.name FROM asset_creators ac JOIN creators c ON c.id=ac.creator_id
                WHERE ac.asset_id=? AND ac.role='AUTHOR' ORDER BY c.name
                """,String.class,assetId) : List.of()) : authorNames(authorValue.value());
        var shared=workMetadata.findById(assetId).orElse(null);
        boolean newMetadata=shared==null;
        if(newMetadata) {
            shared=new BookWorkMetadata();shared.setAssetId(assetId);
            shared.setTitle(title);
            shared.setSummary(text(metadata,"summary")!=null ? text(metadata,"summary") : owner.getSummary());
            shared.setOriginalTitle(text(metadata,"originalTitle")!=null ? text(metadata,"originalTitle") : owner.getOriginalTitle());
            shared.setTagline(text(metadata,"tagline")!=null ? text(metadata,"tagline") : owner.getTagline());
            shared.setPublishYear(integer(metadata,"publishYear")!=null ? integer(metadata,"publishYear") : owner.getPublishYear());
            shared.setAuthors(authors);
            shared.setSubtitle(text(metadata,"subtitle"));
            shared.setSeriesName(text(metadata,"seriesName"));
            shared.setSeriesNumber(seriesNumber);
            shared.setTotalBooks(totalBooks);
            shared.setRating(rating);
            shared.setExtraData(extraData);
            shared.setPublisher(text(metadata,"publisher"));
            shared.setLanguage(text(metadata,"language"));
            shared.setTranslator(text(metadata,"translator"));
            shared.setIsbn(text(metadata,"isbn"));
            shared.setPublishedDate(text(metadata,"publishedDate"));
            shared.setPages(integer(metadata,"pages"));
            shared.setCompletionStatus(text(metadata,"completionStatus"));
        }
        AssetContentVersion version=AssetContentVersion.builder().assetId(assetId).documentFileId(file.getId())
                .registrationHash(registrationHash).registrationIdentity(identity)
                .contentHash(document.contentHash()).logicalName(document.logicalName()).sourceFormat(document.sourceFormat().name())
                .charsetName(document.charsetName()).lineCount(document.lineCount()).nonWhitespaceCharCount(document.nonWhitespaceCharCount())
                .chapterCatalog(chapters).metadata(shared).build();

        if(newMetadata) versionRelations.initialize(version,owner,metadata,first);
        var locks=new LinkedHashSet<String>();
        if(first) {
            if(owner.getLockedFields()!=null) locks.addAll(owner.getLockedFields());
            jdbc.query("SELECT locked_fields::text FROM book_details WHERE asset_id=?",rs->{
                String json=rs.getString(1);
                if(json!=null) try {
                    var fields=objectMapper.readTree(json);
                    if(!fields.isArray()) throw new IllegalStateException("已保存的字段锁格式无效");
                    for(var field:fields) {
                        if(!field.isTextual()||field.asText().isBlank()) throw new IllegalStateException("已保存的字段锁格式无效");
                        locks.add(field.asText());
                    }
                } catch(java.io.IOException invalid) { throw new IllegalStateException("已保存的字段锁格式无效"); }
            },assetId);
        }
        if(metadata!=null) metadata.fields().forEach((key,value)->{if(value.locked()) locks.add(key);});
        if(newMetadata) version.setLockedFields(locks);
        shared=workMetadata.saveAndFlush(shared);
        version.setMetadata(shared);
        version=versions.saveAndFlush(version);
        sourceData.initialize(owner,version,metadata);
        versionImages.initialize(owner,version,first);
        file.setContentVersionId(version.getId()); files.saveAndFlush(file);
        bind(version,source);
        if (owner.getSelectedContentVersionId()==null && versions.findByAssetIdOrderByCreatedAtAsc(assetId).size()==1) {
            owner.setSelectedContentVersionId(version.getId()); assets.save(owner);
        }
        return new StoredRegistration(version.getId(),false);
    }

    private void repairMissing(AssetContentVersion version,BookDocument document,BookContentLocation.Target target) {
        repairContent(version,document,target,false);
    }

    private void repairContent(AssetContentVersion version,BookDocument document,BookContentLocation.Target target,boolean allowCorrupt) {
        var old=ownedFile(version);
        // Recheck before publishing. A storage outage must not allocate a second formal resource.
        try { storage.read(nodes.findById(old.getStorageNodeId()).orElseThrow(),old); return; }
        catch (ContentResourceException failure) {
            if (failure.state()!=ContentResourceException.State.MISSING && !(allowCorrupt && failure.state()==ContentResourceException.State.CORRUPT)) throw failure;
        }
        var replacement=writeBody(version.getAssetId(),document,target);
        version.setDocumentFileId(replacement.getId()); versions.saveAndFlush(version);
        // Reuse the durable cleanup queue. A file reappearing with other bytes is protected by its old hash.
        int queued=jdbc.update("UPDATE trash_files SET status='PENDING' WHERE source='BOOK_CONTENT' AND status='RETAINED' AND storage_node_id=? AND file_path=?",
                old.getStorageNodeId(),old.getRemotePath());
        if (queued!=1) throw new IllegalStateException("正文修复归属记录不完整，未替换已有版本");
        files.delete(old); files.flush();
        replacement.setContentVersionId(version.getId()); files.saveAndFlush(replacement);
    }

    /**
     * 普通 TXT 在会归档原书（COPY/MOVE）的整理任务中直接登记为基于已核验原书的可重建阅读记录，
     * 跳过先向网盘或本地写入 document.txt.gz 再回读的前置步骤；随后归档原书落盘后由
     * {@link #useArchivedOriginal} 指向目标库内原书。
     * <p>
     * 当本次任务不归档原书（NONE，如普通重新处理或仅保留原件改投目标库）时，必须写入目标位置的受管正文，
     * 否则正文仍停在输入路径、既无法登记进目标资源库，也会在同目标重跑时因不满足 {@link #livesUnderTarget} 而重复建版。
     */
    private static boolean canUseDirectRebuildableTxt(
            BookDocument document, BookContentLocation.Target snapshot, boolean archiveOriginalPlanned) {
        if (!archiveOriginalPlanned || document == null || document.packageReference() != null
                || document.sourceFormat() != MediaFormat.TXT) {
            return false;
        }
        return snapshot != null && snapshot.node() != null;
    }

    private AssetFile registerDirectRebuildableTxt(UUID assetId, VfsFile source, BookDocument document) {
        long logicalBytes = document.content().getBytes(StandardCharsets.UTF_8).length;
        long storedBytes = source.getSize() != null && source.getSize() > 0 ? source.getSize() : logicalBytes;
        String fileName = (source.getFileName() != null && !source.getFileName().isBlank())
                ? source.getFileName() : document.logicalName();
        return files.saveAndFlush(AssetFile.builder()
                .assetId(assetId)
                .storageNodeId(source.getStorageNodeId())
                .remotePath(source.getRemotePath())
                .resourceRoot(null)
                .fileName(fileName)
                .fileSize(storedBytes)
                .mimeType("text/plain; charset=" + document.charsetName())
                .mediaCategory("BOOK")
                .mediaFormat("TXT")
                .contentEncoding("IDENTITY")
                .logicalSize(logicalBytes)
                .resourceState("AVAILABLE")
                .resourceCheckedAt(java.time.LocalDateTime.now())
                .publicationPurpose("BOOK_DOCUMENT")
                .contentHash(source.getContentHash())
                .mediaDetails(Map.of("assetRole", "BOOK_DOCUMENT", "rebuildableReading", true, "readingSource", "ORIGINAL_SOURCE"))
                .build());
    }

    private AssetFile writeBody(UUID assetId,BookDocument document,BookContentLocation.Target snapshot) {
        var target=snapshot==null ? location.target() : snapshot;
        if (Boolean.TRUE.equals(target.node().getIsReadonly()) || Boolean.TRUE.equals(target.node().getIsMaintaining()))
            throw new IllegalStateException("资源存储当前不可写入");
        var prepared=storage.prepare(document);
        try {
            UUID resourceId=UUID.randomUUID();
            String path=StoragePaths.join(target.node(),target.directory(),resourceId+"/"+prepared.suffix());
            UUID journal=stage(target.node(),path,prepared.storedHash());
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCompletion(int completion) {
                            if (completion==STATUS_ROLLED_BACK) {
                                var retry=new TransactionTemplate(transactions);
                                retry.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                                retry.executeWithoutResult(s -> jdbc.update("UPDATE trash_files SET status='PENDING' WHERE id=? AND status='STAGED'",journal));
                            }
                        }
                    });
            path=storage.upload(target.node(),target.directory(),path,prepared,document);
            AssetFile file=files.saveAndFlush(AssetFile.builder().assetId(assetId).storageNodeId(target.node().getId())
                    .remotePath(path).resourceRoot(target.directory()).fileName(document.logicalName()).fileSize(prepared.storedBytes())
                    .mimeType("PDF_PACKAGE_V1".equals(prepared.encoding())?"application/vnd.unifiedmedia.pdfbook+zip":document.packageReference()==null?"text/plain; charset=UTF-8":"application/epub+zip")
                    .mediaCategory("BOOK").mediaFormat("PDF_PACKAGE_V1".equals(prepared.encoding())?"PDF":document.packageReference()==null?"TXT":"EPUB").contentEncoding(prepared.encoding()).logicalSize(prepared.logicalBytes())
                    .resourceState("AVAILABLE").resourceCheckedAt(java.time.LocalDateTime.now())
                    .publicationPurpose("BOOK_DOCUMENT").contentHash(prepared.storedHash())
                    .mediaDetails(Map.of("assetRole","BOOK_DOCUMENT")).build());
            jdbc.update("UPDATE trash_files SET status='RETAINED',file_size=?,file_path=? WHERE id=?",prepared.storedBytes(),path,journal);
            return file;
        } catch (Exception failure) {
            throw new IllegalStateException("正文保存未完成，已有成果保持不变");
        } finally {
            storage.release(prepared);
            // The independent STAGED row survives DB rollback; startup recovery makes it reclaimable.
        }
    }

    @Transactional
    public Loaded load(UUID assetId, UUID versionId) {
        // Serialize loading against explicit version/asset removal until body bytes are in memory.
        Asset owner=assets.lockContentOwner(assetId).orElseThrow(() -> new IllegalArgumentException("作品不存在"));
        var version=versions.findById(versionId).filter(v -> v.getAssetId().equals(assetId))
                .orElseThrow(() -> new IllegalArgumentException("内容版本不属于当前作品"));
        var file=ownedFile(version);
        if (rebuildable(file)) {
            var candidates=new ArrayList<RecoverySource>();
            candidates.add(new RecoverySource(file.getStorageNodeId(),file.getRemotePath(),file.getContentHash()));
            candidates.addAll(jdbc.query("SELECT storage_node_id,resource_address,raw_content_hash FROM asset_source_bindings WHERE content_version_id=? AND asset_id=? ORDER BY created_at,id",
                    (row,index)->new RecoverySource(row.getObject(1,UUID.class),row.getString(2),row.getString(3)),versionId,assetId));
            for (var candidate:candidates) {
                var recovered=sourceRecovery.read(nodes.findById(candidate.node()).orElse(null),candidate.address(),candidate.hash(),version);
                if(recovered.isPresent()) {
                    recordHealth(file,ContentResourceException.State.AVAILABLE);
                    return new Loaded(versionId,recovered.get(),version.getChapterCatalog(),effectiveMetadata(owner,version));
                }
            }
            recordHealth(file,ContentResourceException.State.UNAVAILABLE);
            throw new ContentResourceException(ContentResourceException.State.UNAVAILABLE);
        }
        String content;
        try {
            StorageNode node=nodes.findById(file.getStorageNodeId())
                    .orElseThrow(() -> new ContentResourceException(ContentResourceException.State.UNAVAILABLE));
            content=storage.read(node,file);
        } catch (ContentResourceException failure) { recordHealth(file,failure.state()); throw failure; }
        BookDocument document;
        try {
            var node=nodes.findById(file.getStorageNodeId()).orElseThrow(()->new IllegalArgumentException("资源连接不存在"));
            var reference=storage.packageReference(node,file);
            document=reference==null?BookDocument.of(MediaFormat.valueOf(version.getSourceFormat()),version.getLogicalName(),Charset.forName(version.getCharsetName()),content)
                    :BookDocument.packaged(MediaFormat.valueOf(version.getSourceFormat()),version.getLogicalName(),content,reference);
            if (!document.contentHash().equals(version.getContentHash()) || document.lineCount()!=version.getLineCount()
                    || document.nonWhitespaceCharCount()!=version.getNonWhitespaceCharCount())
                throw new IllegalArgumentException("正文身份不一致");
            validate(document,version.getChapterCatalog());
        } catch (IllegalArgumentException failure) {
            recordHealth(file,ContentResourceException.State.CORRUPT);
            throw new ContentResourceException(ContentResourceException.State.CORRUPT);
        }
        recordHealth(file,ContentResourceException.State.AVAILABLE);
        return new Loaded(versionId,document,version.getChapterCatalog(),effectiveMetadata(owner,version));
    }

    /** Metadata-only projection for conversion freshness. No formal body download/decompression. */
    public record Description(String bodyHash,ChapterCatalog chapters,ResolvedMetadata metadata,MediaFormat sourceFormat) {
        @Override public String toString() { return "BookContentDescription{metadata=***}"; }
    }

    @Transactional
    public Description describe(UUID assetId,UUID versionId) {
        var owner=assets.lockContentOwner(assetId).orElseThrow(()->new IllegalArgumentException("作品不存在"));
        var version=versions.findById(versionId).filter(v->assetId.equals(v.getAssetId()))
                .orElseThrow(()->new IllegalArgumentException("正文版本不属于该作品"));
        return new Description(version.getContentHash(),version.getChapterCatalog(),effectiveMetadata(owner,version),MediaFormat.valueOf(version.getSourceFormat()));
    }

    private ResolvedMetadata effectiveMetadata(Asset owner,AssetContentVersion version) {
        UUID assetId=owner.getId();
        Map<String,FieldValue> effective=new LinkedHashMap<>();
        versionMetadata.effectiveFields(version).forEach((key,value)->put(effective,key,value));
        put(effective,"wordCount",version.getNonWhitespaceCharCount());
        put(effective,"chapterCount",version.getChapterCatalog().chapters().size());
        if(owner.getUpdatedAt()!=null)
            put(effective,"metadataUpdatedAt",owner.getUpdatedAt().atZone(java.time.ZoneId.systemDefault()).toInstant().toString());
        if (version.getCoverAttachmentId()!=null) {
            var cover=attachments.findById(version.getCoverAttachmentId()).filter(a -> assetId.equals(a.getAsset().getId())
                    && "COVER".equals(a.getAttachmentRole())).orElseThrow(() -> new IllegalStateException("版本封面归属无效"));
            put(effective,"coverUrl",cover.getVfsUri());
        }
        effective.replaceAll((key,value)->version.getLockedFields().contains(key)
                ? new FieldValue(value.value(),value.confidence(),value.sourceUrl(),true) : value);
        return ResolvedMetadata.of(effective);
    }

    @Transactional
    public void select(UUID assetId, UUID versionId) {
        Asset owner=assets.lockContentOwner(assetId).orElseThrow(() -> new IllegalArgumentException("作品不存在"));
        load(assetId,versionId); // Only an owned and readable version can become the remembered selection.
        owner.setSelectedContentVersionId(versionId); owner.setContentSelectionManual(true); assets.save(owner);
    }

    /** The legacy merge cannot move version ownership. Reject before it touches fields or files. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void requireLegacyMergeSafe(Collection<UUID> assetIds) {
        var ordered=assetIds.stream().distinct().sorted().toList();
        for (UUID id:ordered) assets.lockContentOwner(id).orElseThrow(()->new IllegalArgumentException("待合并作品不存在"));
        for (UUID id:ordered) {
            if (workMetadata.existsById(id) || !versions.findByAssetIdOrderByCreatedAtAsc(id).isEmpty()) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                        "图书请使用作品版本关联，保留独立资料；本次未修改资料或文件");
            }
        }
    }

    @Transactional
    public void releaseAllForAsset(UUID assetId) {
        releaseAllForAsset(assetId, true);
    }

    @Transactional
    public void releaseAllForAsset(UUID assetId, boolean reclaimManagedFiles) {
        Asset owner=assets.lockContentOwner(assetId).orElseThrow(() -> new IllegalArgumentException("作品不存在"));
        owner.setSelectedContentVersionId(null); owner.setContentSelectionManual(false); assets.saveAndFlush(owner);
        for (var version:versions.findByAssetIdOrderByCreatedAtAsc(assetId)) releaseVersion(version,reclaimManagedFiles);
    }

    @Transactional
    public void removeVersion(UUID assetId,UUID versionId) {
        Asset owner=assets.lockContentOwner(assetId).orElseThrow(() -> new IllegalArgumentException("作品不存在"));
        var version=versions.findById(versionId).filter(v -> v.getAssetId().equals(assetId))
                .orElseThrow(() -> new IllegalArgumentException("内容版本不属于当前作品"));
        if (versionId.equals(owner.getSelectedContentVersionId())) {
            var remaining=versions.findByAssetIdOrderByCreatedAtAsc(assetId).stream().filter(v->!versionId.equals(v.getId())).findFirst();
            if(remaining.isEmpty())throw new IllegalArgumentException("只有一个正文，请选择删除整个作品");
            owner.setSelectedContentVersionId(remaining.get().getId());owner.setContentSelectionManual(false);assets.saveAndFlush(owner);
        }
        releaseVersion(version,true);
    }

    private void releaseVersion(AssetContentVersion version,boolean reclaimManagedFiles) {
        if (tasks.existsByContentVersionIdAndStatusIn(version.getId(),List.of("PENDING","QUEUED","RUNNING","PENDING_ARBITRATION")))
            throw new IllegalStateException("正文版本仍被未结束的任务使用，不能删除");
        requireNoActivePublication(version.getId());
        var file=files.findById(version.getDocumentFileId()).orElseThrow(() -> new IllegalStateException("正文文件记录缺失"));
        // Locator remains durable after version/work deletion; no physical I/O inside this DB change.
        boolean rebuildable=rebuildable(file);
        if (!rebuildable) {
            int released=jdbc.update("UPDATE trash_files SET status=? WHERE source='BOOK_CONTENT' AND status='RETAINED' AND storage_node_id=? AND file_path=?",
                    reclaimManagedFiles ? "PENDING" : TrashFile.STATUS_RELEASED,file.getStorageNodeId(),file.getRemotePath());
            if (reclaimManagedFiles && released!=1) throw new IllegalStateException("正文清理归属记录不完整，未删除版本");
        } // A source reference is not permission to delete the user's original bytes.
        // Release only THIS edition's library memberships first: collection_files.asset_file_id is a
        // non-cascading restrict FK, so a still-registered body cannot be deleted. Other libraries,
        // other versions and groups with remaining files are deliberately left untouched.
        releaseLibraryMemberships(version);
        for (var derived : files.findByContentVersionId(version.getId())) {
            if (derived.getId().equals(file.getId())) continue;
            if (!"CONVERSION".equals(derived.getPublicationPurpose()))
                throw new IllegalStateException("版本文件用途无法核对，未删除版本");
            if (reclaimManagedFiles) resourceCleanup.queueDerivedFile(derived);
            files.delete(derived);
        }
        jdbc.update("DELETE FROM asset_source_bindings WHERE content_version_id=?",version.getId());
        // 「解除登记/防旧清单复活」与「物理回收」严格分开：本版本实际拥有的 ORIGINAL_SOURCE 归档
        // （COPY/MOVE 原格式字节，与正文是否可重建阅读无关）只释放发布登记，置 RELEASED 权威挡住
        // 旧清单复活，默认不进 PENDING、不驱动物理回收；可回收派生件仍走上面的 BOOK_CONTENT PENDING。
        releaseArchivedOriginalRegistration(version,file);
        if (reclaimManagedFiles) versionImages.release(version);
        versions.delete(version); files.delete(file);
    }

    /**
     * 版本显式删除的归档登记收口，与物理回收严格分开。所有权入口是本版本自己的受管发布登记行
     * （trash_files 里 publication_owner_version_id=本版本、publication_role='ORIGINAL_SOURCE'
     * 的 RETAINED 行），而不是同址或同哈希——绝不凭地址/指纹解绑别人仍在册的共享归档：
     * 1) 先按版本选出本版本实际拥有发布登记的归档坐标，再解析同资产的 ORIGINAL_SOURCE 受管行；
     *    没有发布记录（历史/灾备手工登记）就选不出坐标，维持原保守口径，不补标记、不删行。
     * 2) 更新条件自带 publication_owner_version_id=本版本，只动本版本受管发布留下的 RETAINED
     *    行；命中后置为 {@link TrashFile#STATUS_RELEASED} 而非 PENDING：清单恢复据此拒绝旧清单
     *    重新挂账，定时回收只认 PENDING，COPY/MOVE 原格式字节默认保留。
     * 3) 同址仍有其它在途发布者（其它版本的 STAGED/RETAINED 行，含 MOVE 的无 owner 暂存行）、
     *    在册收藏链接、其它版本重建绑定或同址其它受管文件行时，只留 RELEASED 标记、保留
     *    asset_files 登记；全部清空才删除孤儿登记行，物理字节始终不动。是否共享首先看实际
     *    在册引用（collection_files 落在此节点+地址上的计数，覆盖无独立发布登记的恢复版），
     *    发布登记行数只作补充，绝不以它代替在册引用判断。
     */
    private void releaseArchivedOriginalRegistration(AssetContentVersion version,AssetFile body) {
        var ownedRegistrations=jdbc.queryForList("""
                SELECT storage_node_id, file_path FROM trash_files
                WHERE source='MANAGED_ARTIFACT' AND status='RETAINED'
                  AND publication_role='ORIGINAL_SOURCE' AND publication_owner_version_id=?
                """,version.getId());
        for (Map<String,Object> registration:ownedRegistrations) {
            UUID nodeId=(UUID)registration.get("storage_node_id");
            String address=(String)registration.get("file_path");
            var archived=files.findAllByRemotePathAndStorageNodeId(address,nodeId).stream()
                    .filter(candidate->version.getAssetId().equals(candidate.getAssetId())
                            && "ORIGINAL_SOURCE".equals(candidate.getMediaDetails().get("assetRole")))
                    .toList();
            for (AssetFile original:archived) {
                int released=jdbc.update("""
                        UPDATE trash_files SET status='RELEASED'
                        WHERE source='MANAGED_ARTIFACT' AND status='RETAINED'
                          AND storage_node_id=? AND file_path=?
                          AND publication_owner_version_id=? AND publication_role='ORIGINAL_SOURCE'
                        """,original.getStorageNodeId(),original.getRemotePath(),version.getId());
                // 没有本版本受管发布记录（历史/灾备手工登记的 ORIGINAL_SOURCE）就没有可释放的登记，
                // 维持既有保守口径：不补标记、不删登记，物理字节与原行为完全一致。
                if (released==0) continue;
                // 共享以实际在册引用为准：只要还有 collection_files 经 asset_files 落在同一归档坐标
                // （同节点同址，含其它库凭清单恢复建立的独立 asset_files 行——它没有自己的发布登记），
                // asset_files 登记就必须留给在册引用。发布登记数量不能代替在册引用判断：第二版没有
                // 独立发布行时，下面的 otherOwners 会是 0，但真实收藏链接仍然存在。
                Long inRegisterReferences=jdbc.queryForObject("""
                        SELECT count(*) FROM collection_files cf JOIN asset_files af ON af.id=cf.asset_file_id
                        WHERE af.storage_node_id=? AND af.remote_path=?
                        """,Long.class,original.getStorageNodeId(),original.getRemotePath());
                if (inRegisterReferences!=null && inRegisterReferences>0) continue;
                // 共享归档：同址仍有其它在途发布者时，asset_files 行留给在册所有者，本版本只留标记。
                Long otherOwners=jdbc.queryForObject("""
                        SELECT count(*) FROM trash_files
                        WHERE source='MANAGED_ARTIFACT' AND status IN ('STAGED','RETAINED')
                          AND storage_node_id=? AND file_path=?
                          AND publication_role='ORIGINAL_SOURCE'
                          AND publication_owner_version_id IS DISTINCT FROM ?
                        """,Long.class,original.getStorageNodeId(),original.getRemotePath(),version.getId());
                if (otherOwners!=null && otherOwners>0) continue;
                // 仍被在册收藏链接、其它版本重建绑定或同址受管行引用时，保留文件登记：
                // RELEASED 权威已足以阻止旧清单复活，字节保留是默认语义。
                if (collectionFiles.findByAssetFileId(original.getId()).isPresent()) continue;
                Long bindings=jdbc.queryForObject(
                        "SELECT count(*) FROM asset_source_bindings WHERE storage_node_id=? AND resource_address=?",
                        Long.class,original.getStorageNodeId(),original.getRemotePath());
                if (bindings!=null && bindings>0) continue;
                // body 行在本事务稍后即删（可重建阅读时它与归档同址），不计入同址在册者。
                Long coLocated=jdbc.queryForObject("""
                        SELECT count(*) FROM asset_files
                        WHERE storage_node_id=? AND remote_path=? AND id<>? AND id<>?
                        """,Long.class,original.getStorageNodeId(),original.getRemotePath(),
                        original.getId(),body.getId());
                if (coLocated!=null && coLocated>0) continue;
                files.delete(original);
            }
        }
    }

    /**
     * Library-scoped unlinking for one edition: detach the collection links that reference this
     * version's own files (body/derived) or an ORIGINAL_SOURCE archive whose sole active
     * publication owner is this version, then remove the entries/groups left empty. Ownership is
     * proved by the version's own STAGED/RETAINED MANAGED_ARTIFACT publication row — never by the
     * same address or raw hash alone: a shared archive with another active publisher and an
     * archive registered under another library stay untouched. A group still holding another
     * edition's files is kept — this never widens into deleting another library's membership.
     */
    private void releaseLibraryMemberships(AssetContentVersion version) {
        var assetFiles=files.findByAssetId(version.getAssetId());
        var ownedFileIds=assetFiles.stream()
                .filter(file->version.getId().equals(file.getContentVersionId())
                        || isSoleOwnedOriginal(version,file))
                .map(AssetFile::getId).toList();
        if(ownedFileIds.isEmpty())return;
        var links=new java.util.ArrayList<CollectionFile>();
        for(var fileId:ownedFileIds)
            collectionFiles.findByAssetFileId(fileId).ifPresent(links::add);
        if(links.isEmpty())return;
        var groupIds=links.stream().map(CollectionFile::getGroupId).distinct().toList();
        for(var groupId:groupIds) {
            var group=collectionGroups.findById(groupId)
                    .orElseThrow(()->new IllegalStateException("收藏版本组记录缺失，未删除版本"));
            if(!version.getAssetId().equals(group.getAssetId()))
                throw new IllegalStateException("收藏归属属于另一作品，未删除版本");
        }
        for(var link:links)collectionFiles.delete(link);
        collectionFiles.flush();
        for(var groupId:groupIds) {
            if(collectionFiles.countByGroupId(groupId)!=0)continue;
            collectionEntries.deleteByGroupId(groupId);
            collectionEntries.flush();
            collectionGroups.deleteById(groupId);
            collectionGroups.flush();
        }
    }

    /**
     * ORIGINAL_SOURCE 归档只在「本版本持有在途发布登记且同址没有其它在途发布者」时才随版本
     * 解绑。同址/同哈希本身不是所有权：共享归档（其它版本的 STAGED/RETAINED 行，含 MOVE 的
     * 无 owner 暂存行）与无发布记录的历史/灾备手工登记都保持不动。
     */
    private boolean isSoleOwnedOriginal(AssetContentVersion version,AssetFile file) {
        if(!"ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole")))return false;
        Long owned=jdbc.queryForObject("""
                SELECT count(*) FROM trash_files
                WHERE source='MANAGED_ARTIFACT' AND status IN ('STAGED','RETAINED')
                  AND storage_node_id=? AND file_path=?
                  AND publication_role='ORIGINAL_SOURCE' AND publication_owner_version_id=?
                """,Long.class,file.getStorageNodeId(),file.getRemotePath(),version.getId());
        if(owned==null||owned==0)return false;
        Long others=jdbc.queryForObject("""
                SELECT count(*) FROM trash_files
                WHERE source='MANAGED_ARTIFACT' AND status IN ('STAGED','RETAINED')
                  AND storage_node_id=? AND file_path=?
                  AND publication_role='ORIGINAL_SOURCE'
                  AND publication_owner_version_id IS DISTINCT FROM ?
                """,Long.class,file.getStorageNodeId(),file.getRemotePath(),version.getId());
        return others==null||others==0;
    }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void requireNoActivePublication(UUID versionId) {
        Boolean active=jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM trash_files WHERE publication_owner_version_id=? AND status='STAGED')",Boolean.class,versionId);
        if(Boolean.TRUE.equals(active)) throw new IllegalStateException("版本资源仍在发布，请完成或恢复发布后再操作");
    }

    private UUID stage(StorageNode node,String path,String hash) {
        var tx=new TransactionTemplate(transactions); tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return tx.execute(s -> trash.saveAndFlush(TrashFile.builder().storageNode(node).filePath(path)
                .source("BOOK_CONTENT").status("STAGED").expectedContentHash(hash).build()).getId());
    }
    private void bind(AssetContentVersion version,VfsFile source) {
        String addressHash;
        try {
            addressHash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(source.getRemotePath().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException failure) { throw new IllegalStateException("内容身份算法不可用"); }
        var addresses=jdbc.queryForList("SELECT resource_address FROM asset_source_bindings WHERE content_version_id=? AND storage_node_id=? AND raw_content_hash=? AND resource_address_hash=?",
                String.class,version.getId(),source.getStorageNodeId(),source.getContentHash(),addressHash);
        if (!addresses.isEmpty()) {
            if (!addresses.get(0).equals(source.getRemotePath())) throw new IllegalStateException("来源地址身份冲突");
            return;
        }
        jdbc.update("""
            INSERT INTO asset_source_bindings(id,asset_id,content_version_id,storage_node_id,resource_address,resource_address_hash,raw_content_hash,created_at)
            VALUES(?,?,?,?,?,?,?,CURRENT_TIMESTAMP)
            """,UUID.randomUUID(),version.getAssetId(),version.getId(),source.getStorageNodeId(),source.getRemotePath(),addressHash,source.getContentHash());
    }
    private AssetFile ownedFile(AssetContentVersion version) {
        return files.findById(version.getDocumentFileId()).filter(f -> version.getAssetId().equals(f.getAssetId())
                && version.getId().equals(f.getContentVersionId()) && "BOOK_DOCUMENT".equals(f.getPublicationPurpose()))
                .orElseThrow(() -> new IllegalStateException("正文文件归属无效"));
    }

    /**
     * Whether the edition's formal body already physically lives inside this run's output target.
     * Nested MEDIA_FORMAL roots on one node are independent libraries despite path nesting: a body
     * inside a deeper, different library root is not "under" the outer target, so retargeting must
     * materialize a fresh edition instead of silently reusing the inner library's file.
     */
    private boolean livesUnderTarget(AssetContentVersion version,BookContentLocation.Target target) {
        var body=files.findById(version.getDocumentFileId()).orElse(null);
        if(body==null || !target.node().getId().equals(body.getStorageNodeId())) return false;
        String root=target.directory().replaceAll("/+$","");
        String path=body.getRemotePath().replaceAll("/+$","");
        if(!path.equals(root) && !path.startsWith(root+"/")) return false;
        String pathOwner=deepestFormalRoot(target.node().getId(),path);
        if(pathOwner==null)return true; // No formal root declared on the node: keep plain prefix semantics.
        return pathOwner.equals(deepestFormalRoot(target.node().getId(),root));
    }

    /** Longest MEDIA_FORMAL root prefix containing the path on this node; shared equal-length roots co-own. */
    private String deepestFormalRoot(UUID nodeId,String path) {
        return libraryDirectories.findByStorageNodeId(nodeId).stream()
                .filter(d->"MEDIA_FORMAL".equals(d.getRole()))
                .map(d->d.getRootPath().replaceAll("/+$",""))
                .filter(prefix->path.equals(prefix)||path.startsWith(prefix+"/"))
                .max(Comparator.comparingInt(String::length))
                .orElse(null);
    }

    /** Health survives the caller's failed load transaction; no body/address goes into an error log. */
    private void recordHealth(AssetFile file,ContentResourceException.State state) {
        UUID id=file.getId(); String address=file.getRemotePath(), hash=file.getContentHash();
        var observed=java.time.LocalDateTime.now();
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            // Run only once the owning transaction has released any file-row locks. This also
            // records a failed load after rollback and never waits on its own uncommitted insert.
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCompletion(int status) { persistHealth(id,address,hash,state,observed); }
                    });
        } else persistHealth(id,address,hash,state,observed);
    }

    private void persistHealth(UUID id,String address,String hash,ContentResourceException.State state,java.time.LocalDateTime observed) {
        var tx=new TransactionTemplate(transactions); tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(s -> jdbc.update("UPDATE asset_files SET resource_state=?,resource_checked_at=? WHERE id=? AND remote_path=? AND content_hash=? AND (resource_checked_at IS NULL OR resource_checked_at<=?)",
                state.name(),observed,id,address,hash,observed));
    }

    /** Explicit check; ordinary metadata/version lists remain free of file I/O. */
    @Transactional
    public ContentResourceException.State check(UUID assetId,UUID versionId) {
        try { var loaded=load(assetId,versionId); try(var reference=loaded.document().packageReference()) {
            return ContentResourceException.State.AVAILABLE;
        } }
        catch (ContentResourceException failure) { return failure.state(); }
    }

    /** Restore an exact edition into a new managed file; never overwrite changed bytes in place. */
    @Transactional
    public ContentResourceException.State checkAndRepair(UUID assetId,UUID versionId) {
        assets.lockContentOwner(assetId).orElseThrow();
        var state=check(assetId,versionId);
        if(state!=ContentResourceException.State.MISSING && state!=ContentResourceException.State.CORRUPT) return state;
        var version=versions.findById(versionId).filter(v->assetId.equals(v.getAssetId())).orElseThrow();
        var sources=jdbc.query("SELECT storage_node_id,resource_address,raw_content_hash FROM asset_source_bindings WHERE content_version_id=? AND asset_id=? ORDER BY created_at,id",
                (row,index)->new RecoverySource(row.getObject(1,UUID.class),row.getString(2),row.getString(3)),versionId,assetId);
        for(var source:sources) {
            var document=sourceRecovery.read(nodes.findById(source.node()).orElse(null),source.address(),source.hash(),version);
            if(document.isEmpty()) continue;
            try(var snapshot=document.get().packageReference()) {repairContent(version,document.get(),null,true);}
            return check(assetId,versionId);
        }
        return state; // keep the metadata, selected edition and explicit MISSING observation
    }
    private record RecoverySource(UUID node,String address,String hash) {}

    @Transactional
    public Loaded loadRecovering(UUID assetId,UUID versionId) {
        try {return load(assetId,versionId);}
        catch(ContentResourceException failure) {
            if(failure.state()!=ContentResourceException.State.MISSING) throw failure;
            var state=checkAndRepair(assetId,versionId);
            if(state!=ContentResourceException.State.AVAILABLE) throw new ContentResourceException(state);
            return load(assetId,versionId);
        }
    }

    private static boolean rebuildable(AssetFile file) {
        return Boolean.TRUE.equals(file.getMediaDetails().get("rebuildableReading"));
    }

    /** Called only after verified original publication. Old standalone formal bodies stay unchanged. */
    @Transactional
    public void useArchivedOriginal(UUID assetId, UUID versionId, UUID nodeId, String address) {
        assets.lockContentOwner(assetId).orElseThrow();
        var version=versions.findById(versionId).filter(v->assetId.equals(v.getAssetId())).orElseThrow();
        var body=ownedFile(version);
        String rawHash=String.valueOf(version.getRegistrationIdentity().get("rawHash"));
        var original=files.findAllByRemotePathAndStorageNodeId(address,nodeId).stream()
                .filter(f->assetId.equals(f.getAssetId()) && "ORIGINAL_SOURCE".equals(f.getMediaDetails().get("assetRole"))
                        && rawHash.equals(f.getContentHash())).findFirst().orElseThrow(()->new IllegalStateException("原书发布登记尚未确认"));
        // 扫描PDF定案（2026-11-23）：归档原书后 .pdfbook 仍是本版本的受管正文，读取直接走包文件，
        // 不回收正文包、不切换为按原书重建；原书归档只作为溯源与修复来源登记（bind）。
        if("PDF".equals(version.getSourceFormat())&&"PDF_PACKAGE_V1".equals(body.getContentEncoding())) {
            bind(version,VfsFile.builder().storageNodeId(nodeId).providerType(nodes.findById(nodeId).orElseThrow().getProviderType())
                    .remotePath(address).fileName(original.getFileName()).contentHash(rawHash).build());
            return;
        }
        // The original publisher already verified the archived raw hash; do not repeat OCR/parsing here.
        {
            if(!rebuildable(body)) {
                int queued=jdbc.update("UPDATE trash_files SET status='PENDING' WHERE source='BOOK_CONTENT' AND status='RETAINED' AND storage_node_id=? AND file_path=? AND expected_content_hash=?",
                        body.getStorageNodeId(),body.getRemotePath(),body.getContentHash());
                if(queued!=1)throw new IllegalStateException("阅读派生内容归属无法核对，未改变保存方式");
            }
            body.setStorageNodeId(nodeId);body.setRemotePath(address);body.setResourceRoot(original.getResourceRoot());
            body.setFileName(original.getFileName());body.setFileSize(original.getFileSize());
            body.setContentHash(rawHash);body.setContentEncoding("IDENTITY");body.setMediaFormat(version.getSourceFormat());
            body.setMimeType(original.getMimeType());body.setResourceState("AVAILABLE");
            body.setMediaDetails(Map.of("assetRole","BOOK_DOCUMENT","rebuildableReading",true,"readingSource","ORIGINAL_SOURCE"));
            files.saveAndFlush(body);
            bind(version,VfsFile.builder().storageNodeId(nodeId).providerType(nodes.findById(nodeId).orElseThrow().getProviderType())
                    .remotePath(address).fileName(original.getFileName()).contentHash(rawHash).build());
        }
    }

    /** Attach a proven alias without changing mutable edition metadata. Caller holds owner lock. */
    @Transactional
    public void bindVerifiedInput(UUID assetId,UUID versionId,VfsFile source) {
        validateSource(source);
        assets.lockContentOwner(assetId).orElseThrow();
        var version=versions.findById(versionId).filter(v->assetId.equals(v.getAssetId())).orElseThrow();
        if(!Objects.equals(version.getRegistrationIdentity().get("rawHash"),source.getContentHash()))
            throw new IllegalStateException("来源内容证据不一致");
        bind(version,source);
    }
    private static String text(ResolvedMetadata metadata,String field) {
        if (metadata==null || !metadata.fields().containsKey(field)) return null;
        Object value=metadata.fields().get(field).value();
        return value instanceof String text ? text : value instanceof java.time.LocalDate date ? date.toString() : null;
    }
    private static List<String> authorNames(Object value) {
        if (value instanceof String name) return name.isBlank() ? List.of() : List.of(name);
        if (value instanceof List<?> names && names.stream().allMatch(String.class::isInstance))
            return names.stream().map(String.class::cast).filter(n->!n.isBlank()).distinct().toList();
        throw new IllegalArgumentException("作者资料格式不合法");
    }
    private static Map<String,Object> registrationIdentity(VfsFile source,BookDocument document,
            ChapterCatalog chapters,ResolvedMetadata metadata) {
        var identity=new LinkedHashMap<String,Object>();
        identity.put("storageNodeId",source.getStorageNodeId().toString());
        identity.put("address",source.getRemotePath());
        identity.put("rawHash",source.getContentHash());
        identity.put("bodyHash",document.contentHash());
        identity.put("logicalName",document.logicalName());
        identity.put("sourceFormat",document.sourceFormat().name());
        identity.put("charset",document.charsetName());
        // Use JSON primitives so persisted evidence compares exactly after deserialization.
        identity.put("chapters",chapters.chapters().stream().map(c->List.of(c.title(),c.lineNumber(),c.charOffset(),
                c.format()==null?"":c.format())).toList());
        identity.put("customPattern",chapters.customPatternUsed());
        var publication=new LinkedHashMap<String,Object>();
        for(String field:List.of("publisher","language","translator","isbn","publishedDate","completionStatus"))
            publication.put(field,text(metadata,field));
        publication.put("pages",integer(metadata,"pages"));
        identity.put("publication",publication);
        return identity;
    }

    private boolean crossPathEquivalent(AssetContentVersion version,Map<String,Object> incoming,
            BookDocument document,ChapterCatalog chapters,ResolvedMetadata metadata) {
        var recorded=version.getRegistrationIdentity();
        if(recorded==null || recorded.isEmpty()) return false;
        var left=new LinkedHashMap<>(recorded);var right=new LinkedHashMap<>(incoming);
        // Ownership is already established before this check. Bibliography is not
        // a body identity: manual edits or a refreshed source cannot manufacture a new body.
        // Original bytes, filename, format, decoding and chapter interpretation must still agree.
        left.remove("storageNodeId");left.remove("address");right.remove("storageNodeId");right.remove("address");
        left.remove("publication");right.remove("publication");
        if(!left.equals(right) || !chapters.equals(version.getChapterCatalog())) return false;
        return true;
    }
    private static void validateSource(VfsFile source) {
        if(source==null || source.getStorageNodeId()==null || source.getRemotePath()==null
                || source.getContentHash()==null || !source.getContentHash().matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("保存正文需要完整的来源内容身份");
    }
    private static String registrationHash(Map<String,Object> identity) {
        try {
            byte[] json=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(identity);
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json));
        } catch(java.io.IOException | java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("版本登记身份无法计算");
        }
    }
    private static Integer integer(ResolvedMetadata metadata,String field) {
        if (metadata==null || !metadata.fields().containsKey(field)) return null;
        Object value=metadata.fields().get(field).value();
        if (value==null) return null;
        try { return new java.math.BigDecimal(value.toString()).intValueExact(); }
        catch (ArithmeticException | NumberFormatException failure) { throw new IllegalArgumentException("版本整数资料格式无效"); }
    }
    private static java.math.BigDecimal decimal(ResolvedMetadata metadata,String field) {
        if (metadata==null || !metadata.fields().containsKey(field)) return null;
        Object value=metadata.fields().get(field).value();
        if (value==null) return null;
        try { return new java.math.BigDecimal(value.toString()); }
        catch (NumberFormatException failure) { throw new IllegalArgumentException("版本数值资料格式无效"); }
    }
    private static Map<String,Object> extraData(ResolvedMetadata metadata) {
        if (metadata==null || !metadata.fields().containsKey("extraData")) return Map.of();
        Object raw=metadata.fields().get("extraData").value();
        if (!(raw instanceof Map<?,?> map) || map.keySet().stream().anyMatch(k->!(k instanceof String)))
            throw new IllegalArgumentException("版本扩展资料格式无效");
        // Normalize to detached JSON values. Publication fields have dedicated authoritative columns.
        try {
            var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
            Map<String,Object> copy=mapper.readValue(mapper.writeValueAsBytes(map),
                    new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String,Object>>() {});
            copy.remove("translator");copy.remove("isbn");copy.remove("publishedDateText");
            return copy;
        } catch (java.io.IOException failure) { throw new IllegalArgumentException("版本扩展资料格式无效"); }
    }
    private static void put(Map<String,FieldValue> out,String key,Object value) {
        if (value!=null) out.put(key,FieldValue.of(value,Confidence.HIGH));
    }
    private static void validate(BookDocument document,ChapterCatalog chapters) {
        if (document==null || chapters==null || !document.contentHash().equals(chapters.sourceDocumentHash()))
            throw new IllegalArgumentException("正文与章节目录不匹配");
        for (var chapter:chapters.chapters()) {
            if (chapter.charOffset()>=document.content().length() || chapter.lineNumber()>document.lineCount())
                throw new IllegalArgumentException("章节位置超出正文范围");
        }
        var breaks=java.util.regex.Pattern.compile("\\R").matcher(document.content());
        List<Integer> starts=new ArrayList<>(); starts.add(0);
        while (breaks.find()) starts.add(breaks.end());
        for (var chapter:chapters.chapters()) {
            if (starts.get(chapter.lineNumber()-1)!=chapter.charOffset())
                throw new IllegalArgumentException("章节偏移与行号不一致");
        }
    }
}
