package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.VerifiedFilePublication;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Explicit edition adoption. Search is read-only; adoption never resumes an old task.
 * Network/physical publication precedes a short atomic metadata/image transaction.
 * Failed publication retains old metadata and uses the existing durable cleanup receipt. */
@Service @RequiredArgsConstructor
public class BookMetadataAdoptionService {
    public static class Conflict extends IllegalStateException {
        public Conflict(String message) { super(message); }
    }
    // UPDATE is the ordinary search command: update this book, never transfer bodies.
    // The older explicit commands remain for existing specialized workflows.
    public enum Mode { UPDATE, SUPPLEMENT, CORRECT, PROMOTE }
    /** 按字段采用的可选字段键（与 BookDraftMetadataWriter 的写入键一一对应）。 */
    public static final Set<String> FIELD_KEYS = Set.of("title","summary","originalTitle","tagline","publishYear","coverUrl",
            "aliases","tags","categories","author","translator","creators","externalIds",
            "subtitle","publisher","publishedDate","language","pages","seriesName","seriesNumber",
            "totalBooks","completionStatus","rating","isbn");
    public record Result(UUID assetId,UUID versionId,long rowVersion,boolean sourceDeleted) {}
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final AssetAttachmentRepository attachments;
    private final BookVersionDraftService drafts;
    private final BookVersionAttachmentService images;
    private final BookVersionCorrectionService corrections;
    private final BookContentLocation location;
    private final VerifiedFilePublication publication;
    private final SourceImagePreparation sourceImages;
    private final AttachmentRecoverySources recoverySources;
    private final BookCoverReuse coverReuse;
    private final com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock publicationLocks;
    private final SearchProviderRegistry providers;
    private final PlatformTransactionManager transactions;
    private final JdbcTemplate jdbc;
    private final BookWorkGroupService groups;
    private final BookPublicationIdentityService publicationIdentity;
    private final com.unifiedmedia.cms.product.AuthorProfileEnrichment authorProfiles;

    public Result adopt(UUID assetId,UUID versionId,long revision,Mode mode,List<String> selectedFields,ScraperSearchResult result) {
        validate(assetId,versionId,revision,mode,result);
        // 按字段采用只在普通更新场景提供；CORRECT 会先清空全部旧资料、PROMOTE 依赖
        // 出版社/ISBN 完整候选，字段裁剪会破坏两者语义，直接拒绝而不是静默降级。
        if(selectedFields!=null && mode!=Mode.UPDATE)
            throw new IllegalArgumentException("按字段采用只适用于更新模式，请刷新后重新确认");
        if(selectedFields!=null) applyFieldSelection(result,selectedFields);
        if (result.getDetailDraft() instanceof BookDetailDraft book) {
            // 分类/标签来源证据只取决于裁剪后草稿的 taxonomy 字段，与书名无关。按字段采用
            // 可能未选书名，故不走要求名称的 SelectedMetadata.from；此处与整体采用产生的
            // SOURCES 证据一致（normalize 仅读取 categories/tags/source）。
            var draft=result.getAssetDraft();
            var taxonomy=new LinkedHashMap<String,FieldValue>();
            if(!draft.getPendingTagNames().isEmpty())
                taxonomy.put("tags",FieldValue.of(List.copyOf(draft.getPendingTagNames()),Confidence.HIGH,result.getExternalUrl()));
            if(!draft.getPendingCategoryNames().isEmpty())
                taxonomy.put("categories",FieldValue.of(List.copyOf(draft.getPendingCategoryNames()),Confidence.HIGH,result.getExternalUrl()));
            var evidence=BookTaxonomy.normalize(new EnrichmentResult(result.getSource(),taxonomy),BookMetadataVocabulary.EMPTY)
                    .fields().get(BookTaxonomy.SOURCES);
            var extras = new LinkedHashMap<String,Object>();
            if (book.getExtraData()!=null) extras.putAll(book.getExtraData());
            if (evidence!=null) extras.put(BookTaxonomy.SOURCES,BookTaxonomy.mergeSources(extras.get(BookTaxonomy.SOURCES),evidence.value()));
            book.setExtraData(extras);
        }
        if(result.getDetailDraft() instanceof BookDetailDraft book&&book.getExtraData()!=null&&book.getExtraData().containsKey("authorProfiles")) {
            Runnable check=()->new TransactionTemplate(transactions).executeWithoutResult(s->{
                var version=versions.findById(versionId).orElseThrow(()->new Conflict("正文版本已变化，请刷新后重试"));
                if(!assetId.equals(version.getAssetId())||version.getRowVersion()!=revision)throw new Conflict("图书资料已变化，请刷新后重新确认");
            });
            check.run();authorProfiles.completeDraft(result.getSource(),result.getAssetDraft(),book,check);
        }
        if(mode==Mode.PROMOTE) return promote(assetId,versionId,revision,result);
        var selected=selectedFields==null?null:new java.util.LinkedHashSet<>(selectedFields);
        UUID target=new TransactionTemplate(transactions).execute(s->target(assetId,mode,result));
        if(!assetId.equals(target)) {
            // Correcting body ownership adopts the destination work as it is. Never
            // clear or overwrite its bibliography/locks/cover using the incoming body.
            return new TransactionTemplate(transactions).execute(s->{
                lockAdoption(assetId,target,versionId,mode,result);
                if(!target.equals(target(assetId,mode,result))) throw new Conflict("资料归属已变化，请刷新后重新选择");
                var moved=corrections.moveToExistingWork(assetId,versionId,target,revision);
                return new Result(target,versionId,versions.findById(versionId).orElseThrow().getRowVersion(),moved.sourceDeleted());
            });
        }
        String cover=result.getAssetDraft().getCoverUrl();
        if(cover==null || cover.isBlank())
            return new TransactionTemplate(transactions).execute(s->{
                lockAdoption(assetId,target,versionId,mode,result);
                return apply(assetId,target,versionId,revision,mode,selected,result,null,null,null);
            });
        // An adopted URL is transient, never the stored cover authority.
        try (var image=sourceImages.fetch(cover)) {
            String hash=DigestUtil.computeContentHash(image.file());
            if(hash==null)throw new IllegalStateException("来源封面内容无法核对，本次未修改资料");
            var applied=new AtomicReference<Result>();
            publicationLocks.runCoverContent(target,hash,()->{
                if(coverReuse.apply(target,hash,size(image.file()),()->lockAdoption(assetId,target,versionId,mode,result),
                        existing->applied.set(apply(assetId,target,versionId,revision,mode,selected,result,null,null,existing))))return;
                String extension=image.extension();
                var destination=location.target();
                String relative="attachments/"+target+"/adopted-cover-"+UUID.randomUUID()+"."+extension;
                var command=VfsSaveCommand.fromSandbox(image.file().toFile(),MediaCategory.IMAGE,AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,"cover."+extension)
                        .withTargetRelativePath(relative);
                var context=new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(target,null,null,null,java.util.Set.of(relative));
                // Not yet linked to an edition: deletion/correction can race safely; the
                // revision is checked at commit, and a failed result is cleanup-owned.
                publication.publishFile(command,destination.node(),StoragePaths.join(destination.node(),destination.directory(),relative),context,
                        (cmd,file,ignored)->{
                                if(file.getMimeType()==null || !file.getMimeType().startsWith("image/"))
                                    throw new IllegalArgumentException("来源封面不是可用的图片，本次未修改资料");
                                applied.set(apply(assetId,target,versionId,revision,mode,selected,result,file,destination.node(),null));
                                jdbc.update("UPDATE trash_files SET publication_owner_version_id=? WHERE publication_owner_asset_id=? AND file_path=? AND status='STAGED'",
                                        versionId,target,file.getRemotePath());
                        },()->lockAdoption(assetId,target,versionId,mode,result));
            });
            if(applied.get()==null) throw new IllegalStateException("资料采用未完成，请刷新后重试");
            return applied.get();
        }
    }

    private long size(java.nio.file.Path file) {
        try {return java.nio.file.Files.size(file);}
        catch(java.io.IOException unreadable) {throw new IllegalStateException("来源封面无法读取，本次未修改资料");}
    }

    /** Promotion creates only a new bibliographic owner, never another copy of the body.
     * New owner, metadata, body transfer and resource/history ownership commit together. */
    private Result promote(UUID source,UUID body,long revision,ScraperSearchResult result) {
        if(!(result.getDetailDraft() instanceof BookDetailDraft book)
                || (book.getPublisher()==null || book.getPublisher().isBlank())
                && (book.getExtraData()==null || BookPublicationIdentityService.canonicalIsbn(Objects.toString(book.getExtraData().get("isbn"),null))==null)
                && result.getAssetDraft().getPendingExternalIds().stream().noneMatch(e->
                        BookVersionMetadataService.isIsbnSource(e.get("source")) && BookPublicationIdentityService.canonicalIsbn(e.get("identifier"))!=null))
            throw new IllegalArgumentException("请选择有出版社或有效ISBN的明确出版资料");
        UUID existing=new TransactionTemplate(transactions).execute(s->promotionTarget(source,result));
        if(existing!=null) return new TransactionTemplate(transactions).execute(s->{
            lockPromotion(source,existing,body,result);
            if(!existing.equals(promotionTarget(source,result))) throw new Conflict("出版资料归属已变化，请刷新后重试");
            var moved=corrections.moveToExistingWork(source,body,existing,revision);
            return new Result(existing,body,versions.findById(body).orElseThrow().getRowVersion(),moved.sourceDeleted());
        });
        String cover=result.getAssetDraft().getCoverUrl();
        if(cover==null || cover.isBlank()) return new TransactionTemplate(transactions).execute(s->{
            lockPromotion(source,source,body,result);
            return applyPromotion(source,body,revision,result,null,null);
        });
        // Stage under the existing source work, so no new empty work is committed
        // before network I/O. The durable receipt follows the new owner at commit.
        try(var image=sourceImages.fetch(cover)) {
            var destination=location.target();
            String relative="attachments/"+source+"/promoted-cover-"+UUID.randomUUID()+"."+image.extension();
            var command=VfsSaveCommand.fromSandbox(image.file().toFile(),MediaCategory.IMAGE,AssetRole.COVER,
                    TargetEntityType.ASSET_ATTACHMENT,"cover."+image.extension()).withTargetRelativePath(relative);
            var context=new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(source,null,null,null,java.util.Set.of(relative));
            var applied=new AtomicReference<Result>();
            publication.publishFile(command,destination.node(),StoragePaths.join(destination.node(),destination.directory(),relative),context,
                    (cmd,file,ignored)->{
                            if(file.getMimeType()==null || !file.getMimeType().startsWith("image/"))
                                throw new IllegalArgumentException("来源封面不是可用的图片，本次未修改资料");
                            applied.set(applyPromotion(source,body,revision,result,file,destination.node()));
                    },()->lockPromotion(source,source,body,result));
            if(applied.get()==null) throw new IllegalStateException("出版图书晋升未完成");
            return applied.get();
        }
    }

    private UUID promotionTarget(UUID source,ScraperSearchResult result) {
        var owners=new ArrayList<>(publicationIdentity.owners(publicationIdentity.identifiers(result)));
        if(owners.size()>1) throw new Conflict("出版身份对应多个图书，请先纠正归属");
        if(owners.isEmpty()) return null;
        if(source.equals(owners.get(0))) throw new Conflict("所选出版资料已属于当前图书，无需晋升");
        return owners.get(0);
    }

    private void lockPublicationIdentity(ScraperSearchResult result) {
        publicationIdentity.lockIdentities(publicationIdentity.identifiers(result));
    }

    private void lockPromotion(UUID source,UUID target,UUID body,ScraperSearchResult result) {
        // Registration uses Task -> identity -> owners; do not invert this order.
        jdbc.queryForList("SELECT id FROM pipeline_tasks WHERE content_version_id=? ORDER BY id FOR UPDATE",UUID.class,body);
        lockPublicationIdentity(result);
        lock(source,target,body);
    }

    private Result applyPromotion(UUID source,UUID body,long revision,ScraperSearchResult result,VfsFile cover,StorageNode node) {
        var original=versions.findById(body).filter(v->source.equals(v.getAssetId()))
                .orElseThrow(()->new Conflict("正文归属已变化，请刷新后重试"));
        if(original.getRowVersion()!=revision) throw new Conflict("图书资料已变化，请刷新后重新确认");
        lockPublicationIdentity(result);
        if(promotionTarget(source,result)!=null) throw new Conflict("对应出版图书已存在，请刷新后重试");
        var owner=assets.saveAndFlush(Asset.builder().title(result.getAssetDraft().getTitle()).mediaType("BOOK").build());
        // Reassign only this staged receipt, not all source work publications.
        if(cover!=null) jdbc.update("UPDATE trash_files SET publication_owner_asset_id=? WHERE publication_owner_asset_id=? AND file_path=? AND status='STAGED'",
                owner.getId(),source,cover.getRemotePath());
        var moved=corrections.moveToExistingWork(source,body,owner.getId(),revision);
        owner=assets.findById(owner.getId()).orElseThrow();
        addSourceIdentity(result);
        drafts.applyManual(owner,body,result.getAssetDraft(),result.getDetailDraft());
        if(cover!=null) {
            var attachment=attachments.saveAndFlush(AssetAttachment.builder().asset(owner).storageNode(node)
                    .attachmentRole("COVER").fileName(cover.getFileName()).relativePath(cover.getRemotePath())
                    .contentHash(cover.getContentHash()).fileSize(cover.getSize()).mimeType(cover.getMimeType()).isPrimary(false).build());
            recoverySources.remember(attachment.getId(),cover.getContentHash(),com.unifiedmedia.cms.pipeline.core.MediaSourceReference.parse(result.getAssetDraft().getCoverUrl()));
            jdbc.update("UPDATE asset_attachments SET resource_state='AVAILABLE',resource_checked_at=CURRENT_TIMESTAMP WHERE id=?",attachment.getId());
            images.selectCover(owner,body,attachment.getId());
            jdbc.update("UPDATE trash_files SET publication_owner_version_id=? WHERE publication_owner_asset_id=? AND file_path=? AND status='STAGED'",
                    body,owner.getId(),cover.getRemotePath());
        }
        versions.flush();
        return new Result(owner.getId(),body,versions.findById(body).orElseThrow().getRowVersion(),moved.sourceDeleted());
    }

    private void addSourceIdentity(ScraperSearchResult result) {
        var draft=result.getAssetDraft();
        draft.getPendingExternalIds().removeIf(id->result.getSource().equals(id.get("source")));
        draft.getPendingExternalIds().add(new LinkedHashMap<>(Map.of("source",result.getSource(),"identifier",result.getExternalId())));
    }

    /** Trim an incoming candidate to the user-selected fields before any write.
     * Unselected fields keep the version's current values; the merged source
     * evidence stays intact because it records provenance, not a field value.
     * In manual adoption the writer replaces aliases/tags/categories with the
     * selected candidate lists (it only merges them in automatic mode), while
     * externalIds are merged onto the existing identity. Selection therefore
     * replaces list fields exactly as whole-result manual adoption does. */
    private void applyFieldSelection(ScraperSearchResult result,List<String> selectedFields) {
        var selected=new LinkedHashSet<String>(selectedFields);
        if(selected.isEmpty()) throw new IllegalArgumentException("请至少选择一个要采用的字段");
        var unknown=selected.stream().filter(key->!FIELD_KEYS.contains(key)).toList();
        if(!unknown.isEmpty()) throw new IllegalArgumentException("包含不可采用的字段: "+String.join(",",unknown));
        var draft=result.getAssetDraft();
        if(!selected.contains("title")) draft.setTitleDirect(null);
        if(!selected.contains("summary")) draft.setSummaryDirect(null);
        if(!selected.contains("originalTitle")) draft.setOriginalTitleDirect(null);
        if(!selected.contains("tagline")) draft.setTaglineDirect(null);
        if(!selected.contains("publishYear")) draft.setPublishYearDirect(null);
        if(!selected.contains("coverUrl")) draft.setCoverUrlDirect(null);
        if(!selected.contains("aliases")) draft.setAliasesDirect(null);
        if(!selected.contains("tags")) draft.setTagsOverride(null);
        if(!selected.contains("categories")) draft.setCategoriesOverride(null);
        var keptRoles=new ArrayList<com.unifiedmedia.cms.pipeline.core.CreatorRole>();
        if(selected.contains("author")) keptRoles.add(com.unifiedmedia.cms.pipeline.core.CreatorRole.AUTHOR);
        if(selected.contains("translator")) keptRoles.add(com.unifiedmedia.cms.pipeline.core.CreatorRole.TRANSLATOR);
        if(selected.contains("creators")) draft.getPendingCreators().keySet().stream()
                .filter(role->!keptRoles.contains(role)).forEach(keptRoles::add);
        draft.getPendingCreators().keySet().retainAll(keptRoles);
        if(!selected.contains("externalIds")) draft.getPendingExternalIds().clear();
        if(result.getDetailDraft() instanceof BookDetailDraft book) {
            if(!selected.contains("subtitle")) book.setSubtitleDirect(null);
            if(!selected.contains("publisher")) book.setPublisherDirect(null);
            if(!selected.contains("publishedDate")) book.setPublishedDateDirect(null);
            if(!selected.contains("language")) book.setLanguageDirect(null);
            if(!selected.contains("pages")) book.setPagesDirect(null);
            if(!selected.contains("seriesName")) book.setSeriesNameDirect(null);
            if(!selected.contains("seriesNumber")) book.setSeriesNumberDirect(null);
            if(!selected.contains("totalBooks")) book.setTotalBooksDirect(null);
            if(!selected.contains("completionStatus")) book.setCompletionStatusDirect(null);
            // FIELD_KEYS 的 rating 是版本书目里的单一评分；下面的 pendingRatings 是作品级
            // 来源评分集合（media_ratings），与它不是一个字段，界面也从未提供选择。
            if(!selected.contains("rating")) book.setRatingDirect(null);
            if(book.getExtraData()!=null)
                book.getExtraData().keySet().removeIf(key-> !selected.contains(key)
                        && !BookTaxonomy.SOURCES.equals(key)
                        && !("authorProfiles".equals(key)&&selected.contains("author"))
                        && !("publishedDateText".equals(key)&&selected.contains("publishedDate")));
        }
        // 评分集合／评论／人物属于作品独立维护的资料，界面对照没有提供这些字段。
        // 人工采用下 BookVersionSourceDataService.write(...,true) 会无条件同步它们，
        // 因此按字段采用必须先清空，保证只选简介等字段时这些资料完全不变；
        // 不改动字段锁，也不把自动采用的锁规则套到人工确认上。
        draft.getPendingRatings().clear();
        draft.getPendingReviews().clear();
        draft.getPendingCharacters().clear();
    }

    private void validate(UUID assetId,UUID versionId,long revision,Mode mode,ScraperSearchResult result) {
        if(assetId==null || versionId==null || revision<0 || mode==null || result==null
                || result.getAssetDraft()==null || result.getAssetDraft().getTitle()==null || result.getAssetDraft().getTitle().isBlank()
                || result.getSource()==null || result.getExternalId()==null || result.getExternalId().isBlank()
                || providers.getProvider(result.getSource()).isEmpty()
                || result.getDetailDraft()!=null && !(result.getDetailDraft() instanceof BookDetailDraft))
            throw new IllegalArgumentException("请选择有效的图书来源、资料和明确版本");
    }

    private UUID target(UUID assetId,Mode mode,ScraperSearchResult result) {
        var owners=new ArrayList<>(publicationIdentity.owners(publicationIdentity.identifiers(result)));
        if(owners.size()>1) throw new Conflict("所选来源对应多个作品，请先在版本中纠正归属");
        if(owners.isEmpty() || owners.get(0).equals(assetId)) return assetId;
        if(mode!=Mode.CORRECT) throw new Conflict("所选资料的来源ID或ISBN已属于库中另一图书，本次未修改；请检查当前图书和所选结果");
        return owners.get(0);
    }

    private void lockAdoption(UUID assetId,UUID target,UUID versionId,Mode mode,ScraperSearchResult result) {
        if(mode==Mode.UPDATE) {
            jdbc.queryForList("SELECT id FROM pipeline_tasks WHERE content_version_id=? ORDER BY id FOR UPDATE",UUID.class,versionId);
            lockPublicationIdentity(result);
        }
        lock(assetId,target,versionId);
    }

    private void lock(UUID assetId,UUID target,UUID versionId) {
        // Same Task -> ordered owners lock sequence as correction and execution.
        jdbc.queryForList("SELECT id FROM pipeline_tasks WHERE content_version_id=? ORDER BY id FOR UPDATE",UUID.class,versionId);
        groups.lockRelatedWorks(new HashSet<>(List.of(assetId,target)));
        java.util.stream.Stream.of(assetId,target).distinct().sorted().forEach(id->
                assets.lockContentOwner(id).orElseThrow(()->new Conflict("作品已变化，请刷新后重新选择")));
    }

    private Result apply(UUID assetId,UUID target,UUID versionId,long revision,Mode mode,java.util.Set<String> selected,
            ScraperSearchResult result,VfsFile cover,StorageNode resourceNode,AssetAttachment reusableCover) {
        if(!target.equals(target(assetId,mode,result))) throw new Conflict("所选资料的归属已变化，请刷新后重新选择");
        var version=versions.findById(versionId).filter(v->assetId.equals(v.getAssetId()))
                .orElseThrow(()->new Conflict("版本已变化，请刷新后重新选择"));
        if(version.getRowVersion()!=revision) throw new Conflict("版本资料已变化，请刷新后重新确认");
        boolean deleted=false;
        if(!target.equals(assetId)) {
            try { deleted=corrections.moveToExistingWork(assetId,versionId,target,revision).sourceDeleted(); }
            catch(IllegalStateException conflict) { throw new Conflict("相关版本或处理状态已变化，请结束处理并刷新后重试"); }
            version=versions.findById(versionId).orElseThrow();
        }
        var owner=assets.findById(target).orElseThrow();
        if(mode==Mode.CORRECT) clearWrongMetadata(owner,version);
        if(mode==Mode.UPDATE && (selected==null || selected.contains("externalIds"))) {
            // A newly chosen record replaces the previous identity from that source,
            // not all of this book's other source links. No body/group ownership changes.
            // Per-field adoption without externalIds keeps the current identity untouched.
            var incomingSources=new HashSet<String>();
            incomingSources.add(result.getSource());
            result.getAssetDraft().getPendingExternalIds().forEach(id->incomingSources.add(id.get("source")));
            version.setExternalIdentifiers(new ArrayList<>(version.getExternalIdentifiers().stream()
                    .filter(id->!incomingSources.contains(id.source())).toList()));
        }
        var draft=result.getAssetDraft();
        if(selected==null || selected.contains("externalIds")) {
            // Source identity is explicit even when a provider omitted the draft list.
            var identifiers=new ArrayList<>(draft.getPendingExternalIds());
            identifiers.removeIf(id->result.getSource().equals(id.get("source")));
            identifiers.add(new LinkedHashMap<>(Map.of("source",result.getSource(),"identifier",result.getExternalId())));
            draft.getPendingExternalIds().clear();draft.getPendingExternalIds().addAll(identifiers);
        }
        drafts.applyManual(owner,versionId,draft,result.getDetailDraft());
        if(cover!=null || reusableCover!=null) {
            var image=reusableCover!=null?reusableCover:attachments.saveAndFlush(AssetAttachment.builder().asset(owner).storageNode(resourceNode)
                    .attachmentRole("COVER").fileName(cover.getFileName()).relativePath(cover.getRemotePath())
                    .contentHash(cover.getContentHash()).fileSize(cover.getSize()).mimeType(cover.getMimeType()).isPrimary(false).build());
            recoverySources.remember(image.getId(),image.getContentHash(),com.unifiedmedia.cms.pipeline.core.MediaSourceReference.parse(result.getAssetDraft().getCoverUrl()));
            jdbc.update("UPDATE asset_attachments SET resource_state='AVAILABLE',resource_checked_at=CURRENT_TIMESTAMP WHERE id=?",image.getId());
            images.selectCover(owner,versionId,image.getId());
        }
        versions.flush();
        return new Result(target,versionId,versions.findById(versionId).orElseThrow().getRowVersion(),deleted);
    }

    private void clearWrongMetadata(Asset owner,AssetContentVersion version) {
        version.setCoverAttachmentId(null);
        version.setAliases(new ArrayList<>());
        version.setTitleOverride(null);version.setSummaryOverride(null);version.setOriginalTitle(null);version.setTagline(null);version.setPublishYear(null);
        version.setAuthors(new ArrayList<>());version.setSubtitle(null);version.setPublisher(null);version.setLanguage(null);version.setTranslator(null);
        version.setIsbn(null);version.setPublishedDate(null);version.setPages(null);version.setCompletionStatus(null);version.setSeriesName(null);
        version.setSeriesNumber(null);version.setTotalBooks(null);version.setRating(null);version.setExtraData(new LinkedHashMap<>());
        version.setContributors(new ArrayList<>());version.setExternalIdentifiers(new ArrayList<>());version.setTags(new LinkedHashSet<>());
        version.setCategories(new LinkedHashSet<>());version.setLockedFields(new LinkedHashSet<>());
        for(String table:List.of("media_ratings","media_reviews","asset_characters"))
            jdbc.update("DELETE FROM "+table+" WHERE asset_id=? AND content_version_id IS NULL"+(table.equals("media_reviews")?" AND user_id IS NULL":""),owner.getId());
    }
}
