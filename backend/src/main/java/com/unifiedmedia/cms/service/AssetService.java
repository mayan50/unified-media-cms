package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.dto.AssetDetailResponse;
import com.unifiedmedia.cms.dto.AssetDetailResponse.*;
import com.unifiedmedia.cms.dto.AssetAttachmentDTO;
import com.unifiedmedia.cms.dto.AssetDTO;
import com.unifiedmedia.cms.dto.AssetRecommendation;
import com.unifiedmedia.cms.dto.AssetSummaryDTO;
import com.unifiedmedia.cms.dto.AssetUpdateFullRequest;
import com.unifiedmedia.cms.dto.AssetUpdateResponse;
import com.unifiedmedia.cms.dto.MergePreviewResponse;
import com.unifiedmedia.cms.dto.MergePreviewResponse.*;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AssetService {

    private final AssetRepository assetRepository;
    private final AssetFileRepository assetFileRepository;
    private final StorageNodeRepository storageNodeRepository;
    private final BookDetailRepository bookDetailRepository;
    private final TagRepository tagRepository;
    private final CategoryRepository categoryRepository;
    private final AssetCreatorRepository assetCreatorRepository;
    private final CreatorRepository creatorRepository;
    private final ExternalIdRepository externalIdRepository;
    private final MediaTrackRepository mediaTrackRepository;
    private final MediaReviewRepository mediaReviewRepository;
    private final AssetAttachmentRepository assetAttachmentRepository;
    private final TransactionTemplate transactionTemplate;
    private final PipelineTaskRepository taskRepository;
    private final com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry storageAdapters;
    private final com.unifiedmedia.cms.content.BookContentService bookContentService;
    private final com.unifiedmedia.cms.content.BookVersionMetadataService versionMetadata;
    private final com.unifiedmedia.cms.content.BookWorkGroupService workGroups;
    private final com.unifiedmedia.cms.content.BookVersionAttachmentService versionImages;
    private final com.unifiedmedia.cms.content.TaskMetadataStagingService taskMetadata;
    private final com.unifiedmedia.cms.content.ManagedResourceCleanup resourceCleanup;

    private final LibraryQueryService libraryQueries;
    private final CollectionGroupRepository collectionGroupRepository;
    private final CollectionFileRepository collectionFileRepository;
    private final AssetCharacterRepository assetCharacterRepository;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Transactional(readOnly = true)
    public Optional<Asset> getAsset(UUID id) {
        return assetRepository.findById(id).map(versionMetadata::displayAsset);
    }

    /**
     * RF-2 边界处理（LibraryHome.getAssetOverview 的真实调用端点）：DTO 映射必须发生在读事务内，
     * 否则 open-in-view=false 下 AssetDTO.fromEntity 触及懒加载 tags/categories 抛
     * LazyInitializationException（修前 500，见 data/local-preview/evidence/cc-rf-fix-20261111）。
     */
    @Transactional(readOnly = true)
    public Optional<AssetDTO> getAssetOverview(UUID id) {
        return assetRepository.findById(id).map(a -> AssetDTO.fromEntity(versionMetadata.displayAsset(a)));
    }

    @Transactional(readOnly = true)
    public List<AssetDTO> getAllAssetOverviews() {
        var libraryIds = new java.util.HashSet<>(assetRepository.findLibraryAssetIds());
        libraryIds.removeAll(workGroups.hiddenLibraryMembers());
        return assetRepository.findAll().stream().filter(a -> libraryIds.contains(a.getId()))
                .map(versionMetadata::displayAsset).map(AssetDTO::fromEntity).toList();
    }

    @Transactional(readOnly = true)
    public List<AssetSummaryDTO> getAllAssetSummaries() {
        return libraryQueries.all();
    }

    @Transactional(readOnly = true)
    public List<AssetFile> getAssetFiles(UUID assetId) {
        return assetFileRepository.findByAssetId(assetId);
    }

    @Transactional(readOnly = true)
    public AssetDetailResponse getAssetDetail(UUID id) {
        return getAssetDetail(id,null);
    }

    @Transactional(readOnly = true)
    public AssetDetailResponse getAssetDetail(UUID id,UUID versionId) {
        Asset asset = assetRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + id));
        var selectedVersion=versionId==null?versionMetadata.selected(asset):versionMetadata.explicit(asset,versionId);
        var data=versionMetadata.data(asset,selectedVersion);

        List<AssetFile> files = assetFileRepository.findByAssetId(id);
        List<FileDetailDTO> fileList = files.stream().map(file -> {
            StorageNodeBriefDTO storageNode = storageNodeRepository.findById(file.getStorageNodeId())
                    .map(node -> new StorageNodeBriefDTO(node.getId(), node.getName(), node.getProviderType()))
                    .orElse(null);
            return new FileDetailDTO(
                    file.getId(), file.getFileName(), file.getRemotePath(),
                    file.getFileSize(), file.getMimeType(), file.getMediaFormat(),
                    file.getMediaCategory(), file.getMediaDetails(), file.getContentHash(), storageNode,file.getContentVersionId(),file.getPublicationPurpose()
            );
        }).collect(Collectors.toList());

        BookDetail bookDetail = versionMetadata.effectiveDetail(asset,
                bookDetailRepository.findByAssetId(id).orElse(null),selectedVersion);

        List<AssetCreator> assetCreators = assetCreatorRepository.findByAssetId(id);
        List<CreatorEntry> creators = assetCreators.stream().map(ac -> {
            String creatorName = creatorRepository.findById(ac.getCreatorId())
                    .map(Creator::getName).orElse("Unknown");
            return new CreatorEntry(ac.getCreatorId().toString(), creatorName, ac.getRole().name());
        }).collect(Collectors.toList());
        if (data != null) {
            creators.clear();
            for (var contributor:data.getContributors()) creators.add(new CreatorEntry(
                    "work:"+asset.getId()+":"+creators.size(),contributor.name(),contributor.role()));
            for (String name:data.getAuthors()) creators.add(new CreatorEntry(
                    "work:"+asset.getId()+":"+creators.size(),name,CreatorRole.AUTHOR.name()));
            creators.removeIf(c -> CreatorRole.TRANSLATOR.name().equals(c.getRole()));
            if (data.getTranslator()!=null && !data.getTranslator().isBlank()) creators.add(new CreatorEntry(
                    "work:"+asset.getId(),data.getTranslator(),CreatorRole.TRANSLATOR.name()));
        }

        List<TagEntry> tags = (data==null?asset.getTags():data.getTags()).stream()
                .map(t -> new TagEntry(t.getId().toString(), t.getName()))
                .collect(Collectors.toList());

        List<CategoryEntry> categories = (data==null?asset.getCategories():data.getCategories()).stream()
                .map(c -> new CategoryEntry(c.getId().toString(), c.getName(), c.getMediaType()))
                .collect(Collectors.toList());

        List<ExternalId> externalIds = externalIdRepository.findByAssetId(id);
        List<ExternalIdEntry> externalIdEntries = externalIds.stream()
                .map(e -> new ExternalIdEntry(e.getId().toString(), e.getSource(), e.getIdentifier(), e.getUrl()))
                .collect(Collectors.toList());
        if (data != null) {
            externalIdEntries.clear();
            for(var entry:data.getExternalIdentifiers()) externalIdEntries.add(new ExternalIdEntry(
                    "work:"+asset.getId()+":"+externalIdEntries.size(),entry.source(),entry.identifier(),entry.url()));
            if (data.getIsbn()!=null && !data.getIsbn().isBlank()) externalIdEntries.add(new ExternalIdEntry(
                    "work:"+asset.getId(),"isbn",data.getIsbn(),null));
        }

        List<AssetDetailResponse.TrackEntry> mediaTracks;
        if (selectedVersion!=null) {
            var chapters=selectedVersion.getChapterCatalog().chapters();
            mediaTracks=java.util.stream.IntStream.range(0,chapters.size()).mapToObj(index->{
                var chapter=chapters.get(index);
                return new AssetDetailResponse.TrackEntry("version:"+selectedVersion.getId()+":"+index,
                        id,index+1,chapter.title(),chapter.lineNumber(),0L,0L,0L);
            }).toList();
        } else {
            mediaTracks=mediaTrackRepository.findByAssetIdOrderByTrackIndexAsc(id).stream().map(track->
                    new AssetDetailResponse.TrackEntry(track.getId().toString(),id,track.getTrackIndex(),
                            track.getTitle(),track.getLineNumber(),track.getStartTimeMs(),track.getDurationMs(),track.getStreamSize())).toList();
        }
        List<MediaReview> mediaReviews = selectedVersion==null?mediaReviewRepository.findByAssetIdOrderByCreatedAtDesc(id)
                :mediaReviewRepository.findByAssetIdOrderByCreatedAtDesc(id).stream().filter(r->r.getContentVersionId()==null).toList();

        // Attachments + coverProxyUrl
        List<AssetAttachment> attachments = versionImages.list(asset,selectedVersion==null?null:selectedVersion.getId());
        List<AssetAttachmentDTO> attachmentDTOs = attachments.stream().map(att -> {
            String vfsUri = att.getVfsUri();
            return AssetAttachmentDTO.builder()
                    .id(att.getId())
                    .assetId(att.getAsset() != null ? att.getAsset().getId() : null)
                    .storageNodeId(att.getStorageNode() != null ? att.getStorageNode().getId() : null)
                    .attachmentRole(att.getAttachmentRole())
                    .fileName(att.getFileName())
                    .relativePath(att.getRelativePath())
                    .isPrimary(versionImages.isPrimary(asset,selectedVersion,att))
                    .mimeType(att.getMimeType())
                    .fileSize(att.getFileSize())
                    .sourceUrl(att.getSourceUrl())
                    .vfsUri(vfsUri)
                    .proxyUrl(vfsUri)  // VfsUriSerializer 自动转 VFS URI 为代理 URL
                    .build();
        }).collect(Collectors.toList());

        // 封面代理 URL：优先用 primary COVER attachment 的 VFS URI
        // 序列化时由 VfsUriSerializer 自动转为 HTTP 代理 URL
        String structuralCoverProxyUrl = attachments.stream()
                .filter(a -> "COVER".equals(a.getAttachmentRole()))
                .sorted(Comparator.comparing(a -> !Boolean.TRUE.equals(a.getIsPrimary())))
                .findFirst()
                .map(AssetAttachment::getVfsUri)
                .orElse(null);

        String coverProxyUrl = structuralCoverProxyUrl;

        if (data != null) {
            coverProxyUrl = data.getCoverAttachmentId()==null?null:attachments.stream()
                    .filter(a -> data.getCoverAttachmentId().equals(a.getId())
                            && "COVER".equals(a.getAttachmentRole()))
                    .findFirst().orElseThrow(() -> new IllegalStateException("版本封面归属无效")).getVfsUri();
        }

        AssetDetailResponse response = new AssetDetailResponse();
        // Detached response projection: editing the selected version must not flush
        // its values into the work row, and the editor must see what it is editing.
        Asset display=versionMetadata.displayAsset(asset,selectedVersion);
        response.setContentVersionId(selectedVersion==null?null:selectedVersion.getId());
        response.setContentVersionRevision(selectedVersion==null?(data==null?null:Long.valueOf(data.getRowVersion())):Long.valueOf(selectedVersion.getRowVersion()));
        response.setAsset(display);
        response.setFiles(fileList);
        response.setBookDetail(bookDetail);
        response.setCreators(creators);
        response.setTags(tags);
        response.setCategories(categories);
        response.setExternalIds(externalIdEntries);
        response.setMediaTracks(mediaTracks);
        response.setMediaReviews(mediaReviews);
        response.setAttachments(attachmentDTOs);
        response.setCoverProxyUrl(coverProxyUrl);
        // RF-2：统一读取的展示投影由后端给出最终值（含未提供字段时合法的拥有者链回退），前端
        // 不再做 effective??旧值 的二次回退——组明确清除后旧简介/旧年份不得在页面复活。
        // 题名：工作级覆盖→资产结构题名（V81 的 coalesce(m.title,a.title) 同链）。
        // 简介：工作级/版本行是唯一权威（displayAsset：无工作行时整体回落资产原值；有工作行时
        // 不回退资产列旧简介——BookContentLifecycle 清除简介不得复活共用值的既有语义）。
        // 出版年：工作/版本年缺省回落出版日期年份（保留既有页面回退能力，组表态后由覆盖层决定）。
        response.setEffectiveTitle(display.getTitle()!=null?display.getTitle():asset.getTitle());
        response.setEffectiveSummary(display.getSummary());
        response.setEffectivePublishYear(ownerDisplayYear(display,bookDetail));
        // ER-2（docs/reviews/LIBRARY-EU-REWORK-REVIEW-20261111）：可编辑资料与展示投影分离。
        // creators/tags/categories/externalIds 始终是拥有者（显式版本→该版本自己的资料；统一读取→
        // 资产/工作资料）的值，编辑器从这里加载并全量保存；组展示补接只写入 display*/effective*，
        // 不再替换可编辑列表——展示回退值不能冒充目标版本的资料进入保存请求。
        response.setDisplayCreators(response.getCreators());
        response.setDisplayTags(response.getTags());
        response.setDisplayCategories(response.getCategories());
        // EU-1（docs/reviews/LIBRARY-ENTRY-UNIFIED-REVIEW-20261111）：统一读取时收藏组已采用资料
        // 进入展示投影，与统一读模型同一判定依据（每组按字段最早提供者决定落位）；资料仍留在组上，
        // 不复制数据库记录、不跨库传播、不改写资产/工作数据。显式版本读取（版本编辑器）不叠加组
        // 资料：此时展示即该版本自己的可编辑资料。
        if (versionId == null) {
            List<CollectionGroup> representativeGroups = collectionGroupRepository.findByAssetId(id).stream()
                    .sorted(Comparator.comparing(CollectionGroup::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(CollectionGroup::getId))
                    .toList();
            if (!representativeGroups.isEmpty()) {
                applyGroupAdoptedDisplayOverlay(response, asset, structuralCoverProxyUrl, representativeGroups);
            }
        }
        return response;
    }

    /**
     * ER-3（docs/reviews/LIBRARY-EU-REWORK-REVIEW-20261111）：组采用资料补接展示投影。
     * 与 V91 统一读模型同一判定依据：按组时间序（created_at 最早、id 决胜），每个字段由
     * <b>最早提供该字段的组</b>决定落位，三态区分——
     * <ul>
     *   <li>有效值：写入展示投影；</li>
     *   <li>明确清除（键存在但值为 null／空串／全空数组）：清空展示，不回退其他组或旧资产
     *       元数据，只保留结构化事实（资产题名、附件封面、空出版年）；</li>
     *   <li>未提供（键不存在，或不支持的 JSON 类型）：按 V81 链回退拥有者资料。</li>
     *  </ul>
     *  与 V92 统一读模型同口径（空数组＝明确清除、出版年 0–9999）；来源状态写入 displaySources
     *  （字段→决定落位的收藏组 id），供前端表达"展示值来自整理资料"与组明确清除后的不再回退。
     * 清除不删除字典或其他版本的资料；只作用于本次响应投影。
     */
    private void applyGroupAdoptedDisplayOverlay(AssetDetailResponse response, Asset asset,
            String structuralCoverProxyUrl, List<CollectionGroup> orderedGroups) {
        Map<String, String> sources = new LinkedHashMap<>();
        response.setDisplaySources(sources);
        FieldDecision title = decide(orderedGroups, "title", true, false);
        if (title.addressed()) {
            // 清除后回落资产结构题名（不是另一组的资料，也不是工作级元数据）
            response.setEffectiveTitle(title.cleared() ? asset.getTitle() : title.text().orElseThrow());
            sources.put("title", String.valueOf(title.groupId()));
        }
        FieldDecision summary = decide(orderedGroups, "summary", true, false);
        if (!summary.addressed()) summary = decide(orderedGroups, "tagline", true, false);
        if (summary.addressed()) {
            response.setEffectiveSummary(summary.cleared() ? null : summary.text().orElseThrow());
            sources.put("summary", String.valueOf(summary.groupId()));
        }
        FieldDecision authors = decide(orderedGroups, "author", false, true);
        if (authors.addressed()) {
            List<CreatorEntry> displayCreators = new ArrayList<>(response.getDisplayCreators());
            displayCreators.removeIf(c -> CreatorRole.AUTHOR.name().equals(c.getRole()));
            int index = 0;
            for (String name : authors.list()) displayCreators.add(index++,
                    new CreatorEntry("group:" + name, name, CreatorRole.AUTHOR.name()));
            response.setDisplayCreators(displayCreators);
            sources.put("author", String.valueOf(authors.groupId()));
        }
        FieldDecision tags = decide(orderedGroups, "tags", false, false);
        if (tags.addressed()) {
            response.setDisplayTags(tags.list().stream().map(name -> new TagEntry("group:" + name, name)).toList());
            sources.put("tags", String.valueOf(tags.groupId()));
        }
        FieldDecision categories = decide(orderedGroups, "categories", false, false);
        if (categories.addressed()) {
            response.setDisplayCategories(categories.list().stream()
                    .map(name -> new CategoryEntry("group:" + name, name, asset.getMediaType())).toList());
            sources.put("categories", String.valueOf(categories.groupId()));
        }
        FieldDecision year = decideYear(orderedGroups);
        if (year.addressed()) {
            response.setEffectivePublishYear(year.value() instanceof Integer i ? i : null);
            sources.put("publishYear", String.valueOf(year.groupId()));
        }
        // 封面：最早提供 coverRelativePath／coverUrl 的组决定；组封面经既有封面端点呈现；
        // 明确清除后回落结构化附件封面（不是另一组的封面）。
        FieldDecision cover = decideCover(orderedGroups);
        if (cover.addressed()) {
            response.setCoverProxyUrl(cover.cleared() ? structuralCoverProxyUrl : cover.text().orElseThrow());
            sources.put("cover", String.valueOf(cover.groupId()));
        }
    }

    /** 拥有者出版年展示值：工作/版本年缺省回落出版日期年份（保留既有页面回退能力，组表态后由覆盖层决定）。 */
    private static Integer ownerDisplayYear(Asset display, BookDetail bookDetail) {
        if (display.getPublishYear() != null) return display.getPublishYear();
        return bookDetail == null || bookDetail.getPublishedDate() == null
                ? null : bookDetail.getPublishedDate().getYear();
    }

    /**
     * 字段落位三态：未提供（addressed=false）／明确清除（addressed 且值为空）／有效值。
     * groupId 记录决定落位的组，供展示来源状态（displaySources）使用。
     */
    private record FieldDecision(boolean addressed, Object value, List<String> list, UUID groupId) {
        FieldDecision {
            list = list == null ? List.of() : List.copyOf(list);
        }
        static final FieldDecision NOT_ADDRESSED = new FieldDecision(false, null, List.of(), null);
        static FieldDecision cleared(UUID gid) { return new FieldDecision(true, null, List.of(), gid); }
        static FieldDecision of(String text, UUID gid) { return new FieldDecision(true, text, List.of(text), gid); }
        static FieldDecision of(List<String> values, UUID gid) { return new FieldDecision(true, List.copyOf(values), values, gid); }
        static FieldDecision of(Number number, UUID gid) { return new FieldDecision(true, number, List.of(), gid); }
        boolean cleared() { return addressed && value == null; }
        java.util.Optional<String> text() {
            return value instanceof String s && !s.isBlank() ? java.util.Optional.of(s) : java.util.Optional.empty();
        }
    }

    /**
     * 最早提供该字段的组决定落位；不支持的 JSON 类型视为该组未提供（不拼造假值）。
     * scalarText：题名/简介等单值字段接受字符串；scalarList：作者接受字符串（单作者）。
     * 标签/分类两者皆否，仅接受字符串数组。
     */
    private static FieldDecision decide(List<CollectionGroup> orderedGroups, String key,
            boolean scalarText, boolean scalarList) {
        for (CollectionGroup group : orderedGroups) {
            Map<String, Object> adopted = group.getAdoptedMetadata();
            if (adopted == null || !adopted.containsKey(key)) continue;
            return classify(adopted.get(key), group.getId(), scalarText, scalarList);
        }
        return FieldDecision.NOT_ADDRESSED;
    }

    /**
     * RF-1/RF-2/RF-4：字段类型口径与读模型迁移（V91/V92）一致——
     * <ul>
     *   <li>单值字段（题名/简介/宣传语，scalarText）：字符串→该值；字符串数组→首个非空白元素
     *       （与 SQL 同口径，不再把列表值交给只接受字符串的消费者）；数组无有效元素＝明确清除；</li>
     *   <li>列表字段（作者，scalarList）：字符串→单作者；字符串数组→<b>完整列表</b>（多作者不取首项）；</li>
     *   <li>标签/分类：仅字符串数组（与 SQL jsonb_typeof='array' 同口径，字符串标量＝未提供）；</li>
     *   <li>键存在但 null／空串／空数组／全空白＝<b>明确清除</b>（与 V92 读模型同口径，空数组不再
     *       视为未提供——否则拥有者旧值经回退链复活）；</li>
     *   <li>数值/布尔/对象等不支持类型一律未提供；不拼 JSON 字符串充当题名或作者。</li>
     * </ul>
     */
    private static FieldDecision classify(Object raw, UUID groupId, boolean scalarText, boolean scalarList) {
        if (raw == null) return FieldDecision.cleared(groupId);
        if (raw instanceof String s) {
            if (s.isBlank()) return FieldDecision.cleared(groupId);
            if (scalarText) return FieldDecision.of(s.strip(), groupId);
            if (scalarList) return FieldDecision.of(List.of(s.strip()), groupId);
            return FieldDecision.NOT_ADDRESSED;
        }
        if (raw instanceof List<?> l) {
            List<String> values = l.stream().filter(String.class::isInstance).map(v -> ((String) v).strip())
                    .filter(s -> !s.isEmpty()).toList();
            if (scalarText) return values.isEmpty() ? FieldDecision.cleared(groupId) : FieldDecision.of(values.get(0), groupId);
            return values.isEmpty() ? FieldDecision.cleared(groupId) : FieldDecision.of(values, groupId);
        }
        return FieldDecision.NOT_ADDRESSED;
    }

    /**
     * RF-3：出版年口径与读模型迁移一致——四位数字字符串或 0–9999 整数数值为有效值；
     * null／空串为明确清除；越界整数、小数、负数、其他类型一律未提供（回退拥有者链，
     * 不中断查询、不伪造年份）。上限与 V92 的 ::int 安全转换边界一致。
     */
    private static FieldDecision decideYear(List<CollectionGroup> orderedGroups) {
        for (CollectionGroup group : orderedGroups) {
            Map<String, Object> adopted = group.getAdoptedMetadata();
            if (adopted == null || !adopted.containsKey("publishYear")) continue;
            UUID gid = group.getId();
            Object raw = adopted.get("publishYear");
            if (raw == null) return FieldDecision.cleared(gid);
            if (raw instanceof String s) {
                String text = s.strip();
                if (text.isEmpty()) return FieldDecision.cleared(gid);
                return text.matches("\\d{4}") ? FieldDecision.of(Integer.valueOf(text), gid) : FieldDecision.NOT_ADDRESSED;
            }
            if (raw instanceof Number n) {
                int year = n.intValue();
                return String.valueOf(year).equals(String.valueOf(raw)) && year >= 0 && year <= 9999
                        ? FieldDecision.of(year, gid) : FieldDecision.NOT_ADDRESSED;
            }
            return FieldDecision.NOT_ADDRESSED;
        }
        return FieldDecision.NOT_ADDRESSED;
    }

    private static FieldDecision decideCover(List<CollectionGroup> orderedGroups) {
        for (CollectionGroup group : orderedGroups) {
            Map<String, Object> adopted = group.getAdoptedMetadata();
            if (adopted == null) continue;
            boolean hasPath = adopted.containsKey("coverRelativePath");
            boolean hasUrl = adopted.containsKey("coverUrl");
            if (!hasPath && !hasUrl) continue;
            String path = adopted.get("coverRelativePath") instanceof String s ? s.strip() : "";
            String url = adopted.get("coverUrl") instanceof String s ? s.strip() : "";
            if (!path.isEmpty()) return FieldDecision.of("/api/collections/" + group.getId() + "/cover", group.getId());
            if (!url.isEmpty()) return FieldDecision.of(url, group.getId());
            return FieldDecision.cleared(group.getId());
        }
        return FieldDecision.NOT_ADDRESSED;
    }

    @Transactional
    public void deleteAsset(UUID id) {
        deleteAssetInternal(id, true);
    }

    @Transactional
    public void removeFromLibrary(UUID id) {
        deleteAssetInternal(id, false);
    }

    private void deleteAssetInternal(UUID id, boolean reclaimManagedFiles) {
        Asset asset = assetRepository.findById(id).orElse(null);
        if (asset == null) return;

        // 作品独占的收藏组／收藏文件归属／人物子记录必须在本事务内先清理：
        // collection_files.asset_file_id 是无级联外键，晚于 asset_files 删除会被约束阻断；
        // asset_characters 没有外键级联，不清会永久遗留。若本作品文件仍挂在别的组下，
        // 先拒绝删除并由调用方解除关联，绝不替用户删掉其他作品的收藏归属。
        List<UUID> ownedFileIds = assetFileRepository.findByAssetId(id).stream().map(AssetFile::getId).toList();
        List<CollectionGroup> ownedGroups = collectionGroupRepository.findByAssetId(id);
        if (!ownedFileIds.isEmpty()) {
            Set<UUID> ownedGroupIds = ownedGroups.stream().map(CollectionGroup::getId).collect(Collectors.toSet());
            boolean shared = collectionFileRepository.findByAssetFileIdIn(ownedFileIds).stream()
                    .anyMatch(link -> !ownedGroupIds.contains(link.getGroupId()));
            if (shared) throw new IllegalStateException("作品文件仍被其他收藏组引用，请先解除关联后再删除");
        }
        if (!ownedGroups.isEmpty()) {
            // 组内 entries/files/revisions 由数据库 ON DELETE CASCADE 一并清除；立即落库，
            // 让后续 asset_files 的删除不再撞上外键。
            collectionGroupRepository.deleteAll(ownedGroups);
            collectionGroupRepository.flush();
        }
        assetCharacterRepository.deleteByAssetId(id);
        assetCharacterRepository.flush();

        // Capture the work authority before releaseAllForAsset removes it. The
        // legacy asset.title may still be the original filename placeholder.
        var history=new LinkedHashMap<String,Object>();
        var metadata="BOOK".equals(asset.getMediaType())?versionMetadata.data(asset,null):null;
        String historyTitle=metadata==null?asset.getTitle():metadata.getTitleOverride();
        history.put("title",historyTitle==null?"":historyTitle);
        history.put("mediaType",asset.getMediaType());
        history.put("authors",metadata==null?List.of():List.copyOf(metadata.getAuthors()));
        String historyJson;
        try {historyJson=MAPPER.writeValueAsString(history);}
        catch(com.fasterxml.jackson.core.JsonProcessingException invalid) {throw new IllegalStateException("无法保留处理历史资料",invalid);}

        if("BOOK".equals(asset.getMediaType())) workGroups.beforeWorkDeletion(id);

        if (!reclaimManagedFiles) {
            assetFileRepository.findByAssetId(id).forEach(resourceCleanup::recordLibraryRemoval);
        }
        bookContentService.releaseAllForAsset(id, reclaimManagedFiles);

        // 清空多对多关联（asset_tags, asset_categories）
        asset.getTags().clear();
        asset.getCategories().clear();

        assetCreatorRepository.deleteByAssetId(id);
        bookDetailRepository.findByAssetId(id).ifPresent(bookDetailRepository::delete);
        externalIdRepository.deleteByAssetId(id);
        if (reclaimManagedFiles) {
            assetFileRepository.findByAssetId(id).forEach(resourceCleanup::queueDerivedFile);
            assetAttachmentRepository.findByAssetId(id).forEach(this::deletePhysicalFile);
        }
        assetFileRepository.deleteByAssetId(id);
        assetAttachmentRepository.deleteByAssetId(id);

        taskRepository.detachDeletedWork(id,historyTitle,historyJson);
        assetRepository.deleteById(id);
        log.info("[AssetService] Removed asset {} registration (reclaimManagedFiles={})", id, reclaimManagedFiles);
    }

    /**
     * 登记附件的持久清理意图；事务回滚时不删除任何物理文件。
     */
    private void deletePhysicalFile(AssetAttachment attachment) {
        resourceCleanup.queueAttachment(attachment);
    }


    /**
     * 每部作品在独立事务中移除资料库登记，单部失败不影响其他作品。
     */
    public int batchRemoveFromLibrary(List<UUID> ids) {
        int deleted = 0;
        for (UUID id : ids) {
            try {
                if (!assetRepository.existsById(id)) continue;
                transactionTemplate.executeWithoutResult(status -> deleteAssetInternal(id, false));
                deleted++;
            } catch (Exception e) {
                log.warn("[AssetService] Failed to delete asset {}: {}", id, e.getMessage());
            }
        }
        log.info("[AssetService] Batch delete: requested={}, deleted={}", ids.size(), deleted);
        return deleted;
    }

    @Transactional
    public Map<String, Object> updateAssetFull(UUID assetId, AssetUpdateFullRequest req) {

        PipelineTask task=null;
        if(req.getTaskId()!=null) {
            task=taskRepository.lockById(req.getTaskId()).orElseThrow(()->new IllegalArgumentException("任务不存在"));
            if(!assetId.equals(task.getAssetId()) || !Objects.equals(task.getContentVersionId(),req.getContentVersionId()))
                throw new IllegalStateException("任务对应资料已变化，请刷新后重新确认");
            if(task.getContentVersionSnapshot()!=null && task.getContentVersionId()==null)
                throw new IllegalStateException("本次记录对应的版本已删除");
        }
        Asset asset = assetRepository.lockContentOwner(assetId)
                .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + assetId));
        if(req.getExpectedRowVersion()!=null && req.getContentVersionId()==null && asset.getSelectedContentVersionId()!=null)
            throw new IllegalArgumentException("缺少正文编辑目标，请刷新后重试");
        if(task!=null && task.getContentVersionId()==null) {
            taskMetadata.edit(task,asset,req);
            return Map.of("success",true);
        }
        boolean versionTarget = versionMetadata.updateSelected(asset, req);
        // A confirmed manual title clears uncertainty even when its value is work-owned.
        if (versionTarget && req.getTitle() != null) asset.setTitleProvisional(false);

        if (!versionTarget) {
            if (req.getTitle() != null) { asset.setTitle(req.getTitle()); asset.setTitleProvisional(false); }
            if (req.getOriginalTitle() != null) asset.setOriginalTitle(req.getOriginalTitle());
            if (req.getTagline() != null) asset.setTagline(req.getTagline());
            if (req.getSummary() != null) asset.setSummary(req.getSummary());
            if (req.getPublishYear() != null) asset.setPublishYear(req.getPublishYear());
        }
        if (req.getCoverUrl() != null) {
            if(!versionTarget) asset.setCoverUrl(req.getCoverUrl());
            else if(!java.util.Objects.equals(req.getCoverUrl(),versionMetadata.displayAsset(asset).getCoverUrl()))
                throw new IllegalArgumentException("请通过图片上传或封面选用更新版本封面");
        }
        if (req.getMediaType() != null) {
            if(versionTarget && !req.getMediaType().equals(asset.getMediaType()))
                throw new IllegalArgumentException("有正文版本的作品不能通过资料编辑改变媒体类型");
            // 校验 mediaType 必须是 MediaCategory 枚举值
            try {
                com.unifiedmedia.cms.pipeline.core.MediaCategory.valueOf(req.getMediaType());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("无效的 mediaType: '" + req.getMediaType()
                        + "'。有效值: " + java.util.Arrays.toString(com.unifiedmedia.cms.pipeline.core.MediaCategory.values()));
            }
            asset.setMediaType(req.getMediaType());
        }
        // 人工修改不受自动化锁限制；未提交锁配置时保留，显式 [] 时解除。
        Set<String> parsedLockedFields = req.getLockedFields() == null
                ? null : parseLockedFields(req.getLockedFields());
        if (!versionTarget && parsedLockedFields != null) {
            asset.setLockedFields(new HashSet<>(parsedLockedFields));
        }
        assetRepository.save(asset);

        BookDetail bd = bookDetailRepository.findByAssetId(assetId)
                .orElseGet(() -> BookDetail.builder().assetId(assetId).build());
        if (!versionTarget && parsedLockedFields != null) bd.setLockedFields(new HashSet<>(parsedLockedFields));

        // update* 是自动化写入入口，人工编辑直接赋值，同时保留用户设置的锁。
        if (!versionTarget) {
            if (req.getSubtitle() != null) bd.setSubtitle(req.getSubtitle());
            if (req.getSeriesName() != null) bd.setSeriesName(req.getSeriesName());
            if (req.getSeriesNumber() != null) bd.setSeriesNumber(req.getSeriesNumber());
            if (req.getTotalBooks() != null) bd.setTotalBooks(req.getTotalBooks());
            if (req.getRating() != null) bd.setRating(req.getRating());
            if (req.getWordCount() != null) bd.setWordCount(req.getWordCount());
            if (req.getChapterCount() != null) bd.setChapterCount(req.getChapterCount());
            if (req.getPublisher() != null) bd.setPublisher(req.getPublisher());
            if (req.getLanguage() != null) bd.setLanguage(req.getLanguage());
            if (req.getCompletionStatus() != null) bd.setCompletionStatus(req.getCompletionStatus());
            if (req.getPages() != null) bd.setPages(req.getPages());
            Map<String, Object> extras = new HashMap<>(bd.getExtraData() == null ? Map.of() : bd.getExtraData());
            if (req.getTranslator() != null) extras.put("translator", req.getTranslator());
            if (req.getIsbn() != null) extras.put("isbn", req.getIsbn());
            bd.setExtraData(extras);
        }
        if (!versionTarget && req.getPublishedDate() != null && !req.getPublishedDate().isBlank()) {
            try {
                String dateStr = req.getPublishedDate().trim();
                // 支持多种格式：yyyy-MM-dd / yyyy-MM
                if (dateStr.length() >= 10) {
                    bd.setPublishedDate(LocalDate.parse(dateStr.substring(0, 10)));
                } else if (dateStr.length() >= 7) {
                    bd.setPublishedDate(LocalDate.parse(dateStr.substring(0, 7) + "-01"));
                }
            } catch (Exception e) {
                log.warn("[AssetService] Failed to parse publishedDate '{}': {}", req.getPublishedDate(), e.getMessage());
            }
        }

        bookDetailRepository.save(bd);

        // Tags: tagIds 和 tagNames 可同时传入，合并为全量替换
        if (!versionTarget && (req.getTagIds() != null || req.getTagNames() != null)) {
            asset.getTags().clear();
            // 先按 ID 匹配
            if (req.getTagIds() != null) {
                for (String tagId : req.getTagIds()) {
                    try {
                        UUID id = UUID.fromString(tagId);
                        tagRepository.findById(id).ifPresent(t -> asset.getTags().add(t));
                    } catch (IllegalArgumentException e) {
                        log.warn("[AssetService] Invalid tag ID format '{}': {}", tagId, e.getMessage());
                    }
                }
            }
            // 再按 name 匹配（已存在则关联，不存在则自动创建）
            if (req.getTagNames() != null) {
                for (String tagName : req.getTagNames()) {
                    if (tagName == null || tagName.isBlank()) continue;
                    Tag tag = tagRepository.findByName(tagName.trim())
                            .orElseGet(() -> tagRepository.save(Tag.builder().name(tagName.trim()).build()));
                    asset.getTags().add(tag);
                }
            }
            assetRepository.save(asset);
        }

        // Categories: categoryIds 和 categoryNames 可同时传入，合并为全量替换
        if (!versionTarget && (req.getCategoryIds() != null || req.getCategoryNames() != null)) {
            asset.getCategories().clear();
            String defaultMediaType = asset.getMediaType() != null ? asset.getMediaType() : "BOOK";
            // 先按 ID 匹配
            if (req.getCategoryIds() != null) {
                for (String catId : req.getCategoryIds()) {
                    try {
                        UUID id = UUID.fromString(catId);
                        categoryRepository.findById(id).ifPresent(c -> asset.getCategories().add(c));
                    } catch (IllegalArgumentException e) {
                        log.warn("[AssetService] Invalid category ID format '{}': {}", catId, e.getMessage());
                    }
                }
            }
            // 再按 name 匹配（已存在则关联，不存在则自动创建）
            // 支持格式: "分类名" 或 "分类名|mediaType"
            if (req.getCategoryNames() != null) {
                for (String catEntry : req.getCategoryNames()) {
                    if (catEntry == null || catEntry.isBlank()) continue;
                    String[] parts = catEntry.trim().split("\\|");
                    String catName = parts[0].trim();
                    String mediaType = parts.length > 1 ? parts[1].trim() : defaultMediaType;
                    Category cat = categoryRepository.findByNameAndMediaType(catName, mediaType)
                            .orElseGet(() -> categoryRepository.save(Category.builder().name(catName).mediaType(mediaType).build()));
                    asset.getCategories().add(cat);
                }
            }
            assetRepository.save(asset);
        }

        if (!versionTarget && req.getCreators() != null) {
            assetCreatorRepository.deleteByAssetId(assetId);
            assetCreatorRepository.flush();
            for (var ref : req.getCreators()) {
                if (ref.getName() == null || ref.getName().isBlank()) continue;
                Creator creator = creatorRepository.findByName(ref.getName())
                        .orElseGet(() -> creatorRepository.save(Creator.builder().name(ref.getName()).build()));
                AssetCreator ac = AssetCreator.builder()
                        .assetId(assetId).creatorId(creator.getId())
                        .role(CreatorRole.fromLabel(ref.getRole()))
                        .build();
                assetCreatorRepository.save(ac);
            }
        }

        if (!versionTarget && req.getExternalIds() != null) {
            externalIdRepository.deleteByAssetId(assetId);
            externalIdRepository.flush();
            for (var ref : req.getExternalIds()) {
                if (ref.getSource() == null || ref.getIdentifier() == null) continue;
                ExternalId ext = ExternalId.builder()
                        .assetId(assetId).source(ref.getSource()).identifier(ref.getIdentifier())
                        .build();
                externalIdRepository.save(ext);
            }
        }

        log.info("[AssetService] Full update completed for asset {}", assetId);
        return Map.of("success", true);
    }

    /**
     * 类型安全版本的 updateAssetFull — 返回 DTO 而非 Map。
     */
    /** PLUGIN-03C 四.2：全本自动化锁切换（人工操作不受此锁限制；字段锁独立生效）。 */
    @Transactional
    public boolean setAutomationLocked(UUID assetId, boolean enabled) {
        Asset asset = assetRepository.findById(assetId)
                .orElseThrow(() -> new IllegalArgumentException("Asset not found: " + assetId));
        asset.setAutomationLocked(enabled);
        assetRepository.save(asset);
        return Boolean.TRUE.equals(asset.getAutomationLocked());
    }

    @Transactional
    public AssetUpdateResponse updateAssetFullTyped(UUID assetId, AssetUpdateFullRequest req) {
        updateAssetFull(assetId, req);
        return new AssetUpdateResponse(true);
    }

    @Transactional(readOnly = true)
    public List<AssetRecommendation> getRecommendations(UUID assetId, int limit) {
        // Reuse library membership, work-group visibility and the effective bibliographic projection.
        // This prevents provisional records or superseded metadata from becoming recommendations.
        var source=libraryQueries.find(assetId).orElse(null);
        return source==null?List.of():RelatedWorks.match(source,libraryQueries.related(source,limit),limit);
    }

    // ==================== 疑似重复检测 ====================

    /**
     * 查找与指定资产疑似重复的其他资产。
     * 信号来源：contentHash（强）、外部ID（强）、标题（中）。
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> findDuplicates(UUID assetId) {
        List<Map<String, Object>> results = new ArrayList<>();

        // 信号1：contentHash 相同
        List<AssetFile> myFiles = assetFileRepository.findByAssetId(assetId);
        for (AssetFile f : myFiles) {
            if (f.getContentHash() != null) {
                List<AssetFile> matches = assetFileRepository.findByContentHash(f.getContentHash());
                for (AssetFile match : matches) {
                    if (!match.getAssetId().equals(assetId)) {
                        Optional<Asset> other = assetRepository.findById(match.getAssetId());
                        if (other.isPresent()) {
                            results.add(Map.of(
                                    "assetId", other.get().getId().toString(),
                                    "title", Optional.ofNullable(versionMetadata.displayAsset(other.get()).getTitle()).orElse(""),
                                    "signal", "contentHash",
                                    "strength", "strong",
                                    "hash", f.getContentHash()
                            ));
                        }
                    }
                }
            }
        }

        // 信号2：外部 ID 相同
        Asset myAsset=assetRepository.findById(assetId).orElseThrow(()->new IllegalArgumentException("作品不存在"));
        var version=versionMetadata.selected(myAsset);
        var identityData=versionMetadata.data(myAsset,version);
        List<ExternalId> myExtIds = new ArrayList<>();
        if(identityData==null) myExtIds.addAll(externalIdRepository.findByAssetId(assetId));
        else {
            for(var id:identityData.getExternalIdentifiers()) myExtIds.add(ExternalId.builder().source(id.source()).identifier(id.identifier()).build());
            if(identityData.getIsbn()!=null && !identityData.getIsbn().isBlank()) myExtIds.add(ExternalId.builder().source("isbn").identifier(identityData.getIsbn()).build());
        }
        for (ExternalId ext : myExtIds) {
            List<Asset> matches = assetRepository.findByVersionIdentifier(ext.getSource(),ext.getIdentifier(),assetId);
            for (Asset match : matches) {
                if (!match.getId().equals(assetId)) {
                    Optional<Asset> other = Optional.of(versionMetadata.displayAsset(match));
                    if (other.isPresent()) {
                        results.add(Map.of(
                                "assetId", other.get().getId().toString(),
                                "title", other.get().getTitle() != null ? other.get().getTitle() : "",
                                "signal", ext.getSource(),
                                "strength", "strong",
                                "identifier", ext.getIdentifier()
                        ));
                    }
                }
            }
        }

        // 信号3：标题相同（先用标准化标题做数据库查询，再二次过滤）
        myAsset=versionMetadata.displayAsset(myAsset);
        if (myAsset != null && myAsset.getTitle() != null) {
            String normalizedTitle = normalizeTitle(myAsset.getTitle());
            // 先用原始标题做数据库查询（忽略大小写）
            List<Asset> titleMatches = assetRepository.findByTitleIgnoreCase(myAsset.getTitle(), assetId);
            titleMatches=titleMatches.stream().map(versionMetadata::displayAsset).toList();
            for (Asset other : titleMatches) {
                boolean alreadyFound = results.stream()
                        .anyMatch(r -> r.get("assetId").equals(other.getId().toString()));
                if (!alreadyFound && normalizeTitle(other.getTitle()).equals(normalizedTitle)) {
                    results.add(Map.of(
                            "assetId", other.getId().toString(),
                            "title", other.getTitle(),
                            "signal", "title",
                            "strength", "medium"
                    ));
                }
            }
            // 如果标准化标题与原始不同（去掉了书名号等），再查一次标准化版本
            if (!normalizedTitle.equalsIgnoreCase(myAsset.getTitle().trim())) {
                List<Asset> normalizedMatches = assetRepository.findByTitleIgnoreCase(normalizedTitle, assetId);
                normalizedMatches=normalizedMatches.stream().map(versionMetadata::displayAsset).toList();
                for (Asset other : normalizedMatches) {
                    boolean alreadyFound = results.stream()
                            .anyMatch(r -> r.get("assetId").equals(other.getId().toString()));
                    if (!alreadyFound && normalizeTitle(other.getTitle()).equals(normalizedTitle)) {
                        results.add(Map.of(
                                "assetId", other.getId().toString(),
                                "title", other.getTitle(),
                                "signal", "title",
                                "strength", "medium"
                        ));
                    }
                }
            }
        }

        if("BOOK".equals(assetRepository.findById(assetId).orElseThrow().getMediaType())) {
            var associated=workGroups.view(assetId).members().stream().map(member->member.id().toString()).collect(Collectors.toSet());
            results.removeIf(result->associated.contains(result.get("assetId")));
        }
        return results;
    }

    private String normalizeTitle(String title) {
        if (title == null) return "";
        return title.replaceAll("[《》【】\\[\\]()（）]", " ")
                .replaceAll("\\s+", " ")
                .trim()
                .toLowerCase();
    }

    // ==================== 资产合并 ====================

    /**
     * 合并预览 — 对比目标资产与源资产的所有字段，返回自动合并和冲突字段。
     */
    @Transactional(readOnly = true)
    public MergePreviewResponse previewMerge(UUID targetId, List<UUID> sourceIds) {
        Asset target = assetRepository.findById(targetId)
                .orElseThrow(() -> new IllegalArgumentException("Target asset not found: " + targetId));

        List<Asset> sources = sourceIds.stream()
                .map(id -> assetRepository.findById(id)
                        .orElseThrow(() -> new IllegalArgumentException("Source asset not found: " + id)))
                .toList();

        // 校验 mediaType 一致
        for (Asset source : sources) {
            if (!target.getMediaType().equals(source.getMediaType())) {
                throw new IllegalArgumentException("Cannot merge assets of different mediaType: " + target.getMediaType() + " vs " + source.getMediaType());
            }
        }

        // 收集所有文件
        List<MergeFileEntry> fileEntries = new ArrayList<>();
        List<AssetFile> targetFiles = assetFileRepository.findByAssetId(targetId);
        for (AssetFile f : targetFiles) {
            fileEntries.add(MergeFileEntry.builder()
                    .fileId(f.getId()).assetId(targetId)
                    .fileName(f.getFileName()).mediaFormat(f.getMediaFormat())
                    .fileSize(f.getFileSize()).contentHash(f.getContentHash())
                    .attachmentRole(null).markedForDelete(false).build());
        }
        List<AssetAttachment> targetAtts = assetAttachmentRepository.findByAssetId(targetId);
        for (AssetAttachment a : targetAtts) {
            fileEntries.add(MergeFileEntry.builder()
                    .fileId(a.getId()).assetId(targetId)
                    .fileName(a.getFileName()).mediaFormat(null)
                    .fileSize(a.getFileSize()).contentHash(null)
                    .attachmentRole(a.getAttachmentRole()).markedForDelete(false).build());
        }
        for (Asset source : sources) {
            List<AssetFile> sourceFiles = assetFileRepository.findByAssetId(source.getId());
            for (AssetFile f : sourceFiles) {
                fileEntries.add(MergeFileEntry.builder()
                        .fileId(f.getId()).assetId(source.getId())
                        .fileName(f.getFileName()).mediaFormat(f.getMediaFormat())
                        .fileSize(f.getFileSize()).contentHash(f.getContentHash())
                        .attachmentRole(null).markedForDelete(false).build());
            }
            List<AssetAttachment> sourceAtts = assetAttachmentRepository.findByAssetId(source.getId());
            for (AssetAttachment a : sourceAtts) {
                fileEntries.add(MergeFileEntry.builder()
                        .fileId(a.getId()).assetId(source.getId())
                        .fileName(a.getFileName()).mediaFormat(null)
                        .fileSize(a.getFileSize()).contentHash(null)
                        .attachmentRole(a.getAttachmentRole()).markedForDelete(false).build());
            }
        }

        // 对比各字段
        List<MergeField> autoMerged = new ArrayList<>();
        List<MergeField> conflicts = new ArrayList<>();
        List<MergeCollectionField> collectionFields = new ArrayList<>();

        // Asset 级字段
        compareField("title", "标题", target.getTitle(), sources, Asset::getTitle, autoMerged, conflicts, targetId);
        compareField("summary", "简介", target.getSummary(), sources, Asset::getSummary, autoMerged, conflicts, targetId);
        compareField("coverUrl", "封面", target.getCoverUrl(), sources, Asset::getCoverUrl, autoMerged, conflicts, targetId);
        compareField("originalTitle", "原标题", target.getOriginalTitle(), sources, Asset::getOriginalTitle, autoMerged, conflicts, targetId);
        compareField("tagline", "标语", target.getTagline(), sources, Asset::getTagline, autoMerged, conflicts, targetId);

        // publishYear — 特殊处理：Integer 比较
        {
            String targetVal = target.getPublishYear() != null ? target.getPublishYear().toString() : null;
            List<SourceValue> sourceVals = sources.stream()
                    .map(s -> SourceValue.builder().assetId(s.getId())
                            .value(s.getPublishYear() != null ? s.getPublishYear().toString() : null).build())
                    .toList();
            classifyField("publishYear", "出版年份", targetVal, sourceVals, autoMerged, conflicts, targetId);
        }

        // BookDetail 级字段 — 先收集所有源的值，再一次性分类（避免 N 源产生重复条目）
        BookDetail targetBd = bookDetailRepository.findByAssetId(targetId).orElse(null);
        List<BookDetail> sourceBds = sources.stream()
                .map(s -> bookDetailRepository.findByAssetId(s.getId()).orElse(null))
                .toList();

        compareBdFieldMulti("subtitle", "副标题", targetBd, sourceBds, sources, BookDetail::getSubtitle, autoMerged, conflicts, targetId);
        compareBdFieldMulti("publisher", "出版社", targetBd, sourceBds, sources, BookDetail::getPublisher, autoMerged, conflicts, targetId);
        compareBdFieldMulti("language", "语言", targetBd, sourceBds, sources, BookDetail::getLanguage, autoMerged, conflicts, targetId);
        compareBdFieldMulti("completionStatus", "完结状态", targetBd, sourceBds, sources, BookDetail::getCompletionStatus, autoMerged, conflicts, targetId);
        compareBdFieldMulti("seriesName", "系列名", targetBd, sourceBds, sources, BookDetail::getSeriesName, autoMerged, conflicts, targetId);
        compareBdFieldMulti("seriesNumber", "系列编号", targetBd, sourceBds, sources,
                bd -> bd.getSeriesNumber() != null ? bd.getSeriesNumber().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("totalBooks", "总册数", targetBd, sourceBds, sources,
                bd -> bd.getTotalBooks() != null ? bd.getTotalBooks().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("wordCount", "字数", targetBd, sourceBds, sources,
                bd -> bd.getWordCount() != null ? bd.getWordCount().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("chapterCount", "章节数", targetBd, sourceBds, sources,
                bd -> bd.getChapterCount() != null ? bd.getChapterCount().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("pages", "页数", targetBd, sourceBds, sources,
                bd -> bd.getPages() != null ? bd.getPages().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("rating", "评分", targetBd, sourceBds, sources,
                bd -> bd.getRating() != null ? bd.getRating().toString() : null,
                autoMerged, conflicts, targetId);
        compareBdFieldMulti("publishedDate", "出版日期", targetBd, sourceBds, sources,
                bd -> bd.getPublishedDate() != null ? bd.getPublishedDate().toString() : null,
                autoMerged, conflicts, targetId);

        // 集合字段对比（分类、标签、创作者、外部ID）— 合并策略为取并集
        // 分类
        List<String> targetCats = target.getCategories().stream().map(Category::getName).sorted().toList();
        List<CollectionSourceValues> sourceCats = new ArrayList<>();
        Set<String> allCatValues = new LinkedHashSet<>(targetCats);
        for (Asset source : sources) {
            List<String> vals = source.getCategories().stream().map(Category::getName).sorted().toList();
            sourceCats.add(CollectionSourceValues.builder().assetId(source.getId()).values(vals).build());
            allCatValues.addAll(vals);
        }
        collectionFields.add(buildCollectionField("categories", "分类", targetCats, sourceCats));

        // 标签
        List<String> targetTags = target.getTags().stream().map(Tag::getName).sorted().toList();
        List<CollectionSourceValues> sourceTags = new ArrayList<>();
        for (Asset source : sources) {
            List<String> vals = source.getTags().stream().map(Tag::getName).sorted().toList();
            sourceTags.add(CollectionSourceValues.builder().assetId(source.getId()).values(vals).build());
        }
        collectionFields.add(buildCollectionField("tags", "标签", targetTags, sourceTags));

        // 创作者
        List<AssetCreator> targetAcs = assetCreatorRepository.findByAssetId(targetId);
        Map<String, String> targetCreatorMap = new LinkedHashMap<>();
        for (AssetCreator ac : targetAcs) {
            creatorRepository.findById(ac.getCreatorId()).ifPresent(c ->
                    targetCreatorMap.put(c.getName() + "(" + ac.getRole().getLabel() + ")", ac.getRole().getLabel()));
        }
        List<String> targetCreatorNames = targetCreatorMap.keySet().stream().sorted().toList();
        List<CollectionSourceValues> sourceCreatorVals = new ArrayList<>();
        for (Asset source : sources) {
            List<AssetCreator> sacs = assetCreatorRepository.findByAssetId(source.getId());
            Map<String, String> sMap = new LinkedHashMap<>();
            for (AssetCreator ac : sacs) {
                creatorRepository.findById(ac.getCreatorId()).ifPresent(c ->
                        sMap.put(c.getName() + "(" + ac.getRole().getLabel() + ")", ac.getRole().getLabel()));
            }
            sourceCreatorVals.add(CollectionSourceValues.builder().assetId(source.getId())
                    .values(sMap.keySet().stream().sorted().toList()).build());
        }
        collectionFields.add(buildCollectionField("creators", "创作者", targetCreatorNames, sourceCreatorVals));

        // 外部 ID
        List<ExternalId> targetExtIds = externalIdRepository.findByAssetId(targetId);
        List<String> targetExtIdNames = targetExtIds.stream()
                .map(e -> e.getSource() + ":" + e.getIdentifier()).sorted().toList();
        List<CollectionSourceValues> sourceExtIdVals = new ArrayList<>();
        for (Asset source : sources) {
            List<ExternalId> sexIds = externalIdRepository.findByAssetId(source.getId());
            sourceExtIdVals.add(CollectionSourceValues.builder().assetId(source.getId())
                    .values(sexIds.stream().map(e -> e.getSource() + ":" + e.getIdentifier()).sorted().toList()).build());
        }
        collectionFields.add(buildCollectionField("externalIds", "外部ID", targetExtIdNames, sourceExtIdVals));

        // 过滤掉空集合字段
        collectionFields.removeIf(Objects::isNull);

        return MergePreviewResponse.builder()
                .targetId(targetId)
                .sourceIds(sourceIds)
                .autoMergedFields(autoMerged)
                .conflictFields(conflicts)
                .collectionFields(collectionFields)
                .files(fileEntries)
                .canAutoMerge(conflicts.isEmpty())
                .build();
    }

    /**
     * 自动合并 — 高置信度场景（外部 ID 完全匹配），不需要用户确认。
     * 元数据取并集/有值优先，文件全部保留。
     */
    @Transactional
    public void autoMerge(UUID targetId, List<UUID> sourceIds) {
        doMerge(targetId, sourceIds, Map.of(), Set.of(), Map.of());
    }

    /**
     * 手动合并 — 用户提供冲突解决方案和文件删除决策。
     */
    @Transactional
    public void manualMerge(UUID targetId, List<UUID> sourceIds,
                            Map<String, UUID> conflictResolutions,
                            Set<UUID> filesToDelete,
                            Map<String, List<String>> collectionResolutions) {
        doMerge(targetId, sourceIds,
                conflictResolutions != null ? conflictResolutions : Map.of(),
                filesToDelete != null ? filesToDelete : Set.of(),
                collectionResolutions != null ? collectionResolutions : Map.of());
    }

    private void doMerge(UUID targetId, List<UUID> sourceIds,
                         Map<String, UUID> conflictResolutions,
                         Set<UUID> filesToDelete,
                         Map<String, List<String>> collectionResolutions) {
        var participants=new ArrayList<UUID>(sourceIds);
        participants.add(targetId);
        bookContentService.requireLegacyMergeSafe(participants);
        Asset target = assetRepository.findById(targetId)
                .orElseThrow(() -> new IllegalArgumentException("Target asset not found: " + targetId));

        for (UUID sourceId : sourceIds) {
            Asset source = assetRepository.findById(sourceId)
                    .orElseThrow(() -> new IllegalArgumentException("Source asset not found: " + sourceId));

            if (!target.getMediaType().equals(source.getMediaType())) {
                throw new IllegalArgumentException("Cannot merge assets of different mediaType");
            }

            // 1. 冲突字段 — 按 conflictResolutions 决策，未指定的保留 target
            resolveConflictFields(target, source, conflictResolutions);

            // 2. 集合数据合并 — 按 collectionResolutions 决策（无则取并集）
            applyCollectionResolutions(target, source, collectionResolutions);

            // 5. BookDetail 合并
            mergeBookDetail(targetId, sourceId, conflictResolutions);

            // 6. 迁移 AssetFile
            List<AssetFile> sourceFiles = assetFileRepository.findByAssetId(sourceId);
            for (AssetFile f : sourceFiles) {
                if (!filesToDelete.contains(f.getId())) {
                    f.setAssetId(targetId);
                }
            }
            assetFileRepository.saveAll(sourceFiles);

            // 7. 迁移 AssetAttachment
            List<AssetAttachment> sourceAtts = assetAttachmentRepository.findByAssetId(sourceId);
            for (AssetAttachment att : sourceAtts) {
                if (!filesToDelete.contains(att.getId())) {
                    att.setAsset(target);
                }
            }
            assetAttachmentRepository.saveAll(sourceAtts);

            // 8. 删除用户标记的文件
            for (UUID fileId : filesToDelete) {
                assetFileRepository.findById(fileId).ifPresent(f -> {
                    if (f.getAssetId().equals(sourceId)) {
                        resourceCleanup.queueDerivedFile(f);
                        assetFileRepository.delete(f);
                    }
                });
                assetAttachmentRepository.findById(fileId).ifPresent(a -> {
                    if (a.getAsset() != null && a.getAsset().getId().equals(sourceId)) {
                        deletePhysicalFile(a);
                        assetAttachmentRepository.delete(a);
                    }
                });
            }

            // 9. 迁移 PipelineTask.assetId
            taskRepository.bulkUpdateAssetId(sourceId, targetId);

            // 10. 删除源资产（数据删除，文件已迁移或按用户决策删除）
            deleteAssetInternal(sourceId, true);

            log.info("[AssetService] Merged source asset {} into target {}", sourceId, targetId);
        }

        assetRepository.save(target);
    }

    /**
     * 集合字段合并 — 按用户决策或默认取并集。
     * collectionResolutions: key=字段名(categories/tags/creators/externalIds), value=最终值列表
     * 如果用户没指定，则取并集。
     */
    private void applyCollectionResolutions(Asset target, Asset source,
                                            Map<String, List<String>> collectionResolutions) {
        UUID targetId = target.getId();
        UUID sourceId = source.getId();

        // --- 分类 ---
        List<String> resolvedCats = collectionResolutions.get("categories");
        if (resolvedCats != null) {
            // 用户指定了最终分类列表 — 先清空再按列表加回
            target.getCategories().clear();
            List<Category> allCats = categoryRepository.findByNameIn(resolvedCats);
            for (Category c : allCats) {
                if (resolvedCats.contains(c.getName())) target.getCategories().add(c);
            }
        } else {
            // 默认取并集
            source.getCategories().forEach(c -> target.getCategories().add(c));
        }

        // --- 标签 ---
        List<String> resolvedTags = collectionResolutions.get("tags");
        if (resolvedTags != null) {
            target.getTags().clear();
            List<Tag> allTags = tagRepository.findByNameIn(resolvedTags);
            for (Tag t : allTags) {
                if (resolvedTags.contains(t.getName())) target.getTags().add(t);
            }
        } else {
            source.getTags().forEach(t -> target.getTags().add(t));
        }

        // --- 创作者 ---
        List<String> resolvedCreators = collectionResolutions.get("creators");
        if (resolvedCreators != null) {
            // 用户指定了最终创作者列表 — 先删除目标的所有，再按列表加回
            List<AssetCreator> existingAcs = assetCreatorRepository.findByAssetId(targetId);
            // 保留不在 resolvedCreators 中的将被删除
            Set<String> resolvedSet = new HashSet<>(resolvedCreators);
            for (AssetCreator ac : existingAcs) {
                String display = creatorRepository.findById(ac.getCreatorId())
                        .map(c -> c.getName() + "(" + ac.getRole().getLabel() + ")").orElse("");
                if (!resolvedSet.contains(display)) {
                    assetCreatorRepository.delete(ac);
                }
            }
            // 添加缺失的
            mergeCreators(targetId, sourceId);
        } else {
            mergeCreators(targetId, sourceId);
        }

        // --- 外部 ID ---
        List<String> resolvedExtIds = collectionResolutions.get("externalIds");
        if (resolvedExtIds != null) {
            // 用户指定了最终外部 ID 列表 — 删除不在列表中的
            List<ExternalId> existingExts = externalIdRepository.findByAssetId(targetId);
            Set<String> resolvedSet = new HashSet<>(resolvedExtIds);
            for (ExternalId ext : existingExts) {
                String display = ext.getSource() + ":" + ext.getIdentifier();
                if (!resolvedSet.contains(display)) {
                    externalIdRepository.delete(ext);
                }
            }
            // 添加源资产的（并集）
            mergeExternalIds(targetId, sourceId);
        } else {
            mergeExternalIds(targetId, sourceId);
        }
    }

    /**
     * 冲突字段解决 — 按 conflictResolutions 选择以哪个为准。
     */
    private void resolveConflictFields(Asset target, Asset source, Map<String, UUID> conflictResolutions) {
        UUID chosenAssetId = conflictResolutions.get("title");
        if (source.getId().equals(chosenAssetId) && source.getTitle() != null) {
            target.setTitle(source.getTitle());
        }
        chosenAssetId = conflictResolutions.get("summary");
        if (source.getId().equals(chosenAssetId) && source.getSummary() != null) {
            target.setSummary(source.getSummary());
        }
        chosenAssetId = conflictResolutions.get("coverUrl");
        if (source.getId().equals(chosenAssetId) && source.getCoverUrl() != null) {
            target.setCoverUrl(source.getCoverUrl());
        }
        chosenAssetId = conflictResolutions.get("originalTitle");
        if (source.getId().equals(chosenAssetId) && source.getOriginalTitle() != null) {
            target.setOriginalTitle(source.getOriginalTitle());
        }
        chosenAssetId = conflictResolutions.get("tagline");
        if (source.getId().equals(chosenAssetId) && source.getTagline() != null) {
            target.setTagline(source.getTagline());
        }
        chosenAssetId = conflictResolutions.get("publishYear");
        if (source.getId().equals(chosenAssetId) && source.getPublishYear() != null) {
            target.setPublishYear(source.getPublishYear());
        }
    }

    /**
     * 合并创作者 — 取并集。
     */
    private void mergeCreators(UUID targetId, UUID sourceId) {
        List<AssetCreator> sourceCreators = assetCreatorRepository.findByAssetId(sourceId);
        List<AssetCreator> targetCreators = assetCreatorRepository.findByAssetId(targetId);

        // 已有的 (creatorId + role) 组合
        Set<String> existingKeys = targetCreators.stream()
                .map(ac -> ac.getCreatorId() + ":" + ac.getRole().name())
                .collect(Collectors.toSet());

        for (AssetCreator ac : sourceCreators) {
            String key = ac.getCreatorId() + ":" + ac.getRole().name();
            if (!existingKeys.contains(key)) {
                AssetCreator newAc = AssetCreator.builder()
                        .assetId(targetId)
                        .creatorId(ac.getCreatorId())
                        .role(ac.getRole())
                        .build();
                assetCreatorRepository.save(newAc);
                existingKeys.add(key);
            }
        }
    }

    /**
     * 合并外部 ID — 取并集（同 source 覆盖）。
     */
    private void mergeExternalIds(UUID targetId, UUID sourceId) {
        List<ExternalId> sourceExtIds = externalIdRepository.findByAssetId(sourceId);
        List<ExternalId> targetExtIds = externalIdRepository.findByAssetId(targetId);

        Set<String> existingSources = targetExtIds.stream()
                .map(ExternalId::getSource)
                .collect(Collectors.toSet());

        for (ExternalId ext : sourceExtIds) {
            if (!existingSources.contains(ext.getSource())) {
                ExternalId newExt = ExternalId.builder()
                        .assetId(targetId)
                        .source(ext.getSource())
                        .identifier(ext.getIdentifier())
                        .url(ext.getUrl())
                        .build();
                externalIdRepository.save(newExt);
                existingSources.add(ext.getSource());
            }
        }
    }

    /**
     * 合并 BookDetail — 冲突字段按 conflictResolutions 决策，不冲突的有值优先。
     */
    private void mergeBookDetail(UUID targetId, UUID sourceId, Map<String, UUID> conflictResolutions) {
        BookDetail targetBd = bookDetailRepository.findByAssetId(targetId).orElse(null);
        BookDetail sourceBd = bookDetailRepository.findByAssetId(sourceId).orElse(null);
        if (sourceBd == null) return;
        if (targetBd == null) {
            // target 没有 BookDetail，直接迁移
            sourceBd.setAssetId(targetId);
            bookDetailRepository.save(sourceBd);
            return;
        }

        // 不冲突的字段：有值优先（target 有值就保留，没有就从 source 取）
        if (targetBd.getSubtitle() == null && sourceBd.getSubtitle() != null) targetBd.setSubtitle(sourceBd.getSubtitle());
        if (targetBd.getPublisher() == null && sourceBd.getPublisher() != null) targetBd.setPublisher(sourceBd.getPublisher());
        if (targetBd.getLanguage() == null && sourceBd.getLanguage() != null) targetBd.setLanguage(sourceBd.getLanguage());
        if (targetBd.getCompletionStatus() == null && sourceBd.getCompletionStatus() != null) targetBd.setCompletionStatus(sourceBd.getCompletionStatus());
        if (targetBd.getSeriesName() == null && sourceBd.getSeriesName() != null) targetBd.setSeriesName(sourceBd.getSeriesName());
        if (targetBd.getSeriesNumber() == null && sourceBd.getSeriesNumber() != null) targetBd.setSeriesNumber(sourceBd.getSeriesNumber());
        if (targetBd.getTotalBooks() == null && sourceBd.getTotalBooks() != null) targetBd.setTotalBooks(sourceBd.getTotalBooks());
        if (targetBd.getWordCount() == null && sourceBd.getWordCount() != null) targetBd.setWordCount(sourceBd.getWordCount());
        if (targetBd.getChapterCount() == null && sourceBd.getChapterCount() != null) targetBd.setChapterCount(sourceBd.getChapterCount());
        if (targetBd.getPages() == null && sourceBd.getPages() != null) targetBd.setPages(sourceBd.getPages());
        if (targetBd.getRating() == null && sourceBd.getRating() != null) targetBd.setRating(sourceBd.getRating());
        if (targetBd.getPublishedDate() == null && sourceBd.getPublishedDate() != null) targetBd.setPublishedDate(sourceBd.getPublishedDate());

        // 冲突字段：按 conflictResolutions 覆盖
        UUID chosenId;
        chosenId = conflictResolutions.get("subtitle");
        if (sourceId.equals(chosenId) && sourceBd.getSubtitle() != null) targetBd.setSubtitle(sourceBd.getSubtitle());
        chosenId = conflictResolutions.get("publisher");
        if (sourceId.equals(chosenId) && sourceBd.getPublisher() != null) targetBd.setPublisher(sourceBd.getPublisher());
        chosenId = conflictResolutions.get("language");
        if (sourceId.equals(chosenId) && sourceBd.getLanguage() != null) targetBd.setLanguage(sourceBd.getLanguage());
        chosenId = conflictResolutions.get("completionStatus");
        if (sourceId.equals(chosenId) && sourceBd.getCompletionStatus() != null) targetBd.setCompletionStatus(sourceBd.getCompletionStatus());
        chosenId = conflictResolutions.get("seriesName");
        if (sourceId.equals(chosenId) && sourceBd.getSeriesName() != null) targetBd.setSeriesName(sourceBd.getSeriesName());
        chosenId = conflictResolutions.get("seriesNumber");
        if (sourceId.equals(chosenId) && sourceBd.getSeriesNumber() != null) targetBd.setSeriesNumber(sourceBd.getSeriesNumber());
        chosenId = conflictResolutions.get("totalBooks");
        if (sourceId.equals(chosenId) && sourceBd.getTotalBooks() != null) targetBd.setTotalBooks(sourceBd.getTotalBooks());
        chosenId = conflictResolutions.get("wordCount");
        if (sourceId.equals(chosenId) && sourceBd.getWordCount() != null) targetBd.setWordCount(sourceBd.getWordCount());
        chosenId = conflictResolutions.get("chapterCount");
        if (sourceId.equals(chosenId) && sourceBd.getChapterCount() != null) targetBd.setChapterCount(sourceBd.getChapterCount());
        chosenId = conflictResolutions.get("pages");
        if (sourceId.equals(chosenId) && sourceBd.getPages() != null) targetBd.setPages(sourceBd.getPages());
        chosenId = conflictResolutions.get("rating");
        if (sourceId.equals(chosenId) && sourceBd.getRating() != null) targetBd.setRating(sourceBd.getRating());
        chosenId = conflictResolutions.get("publishedDate");
        if (sourceId.equals(chosenId) && sourceBd.getPublishedDate() != null) targetBd.setPublishedDate(sourceBd.getPublishedDate());

        bookDetailRepository.save(targetBd);
    }

    // ==================== 合并辅助方法 ====================

    /**
     * 构建集合字段的对比数据 — 计算 targetOnly / sourceOnly / common。
     */
    private MergeCollectionField buildCollectionField(String fieldName, String fieldLabel,
                                                      List<String> targetValues,
                                                      List<CollectionSourceValues> sourceValues) {
        Set<String> targetSet = new LinkedHashSet<>(targetValues);
        Set<String> allSourceValues = new LinkedHashSet<>();
        for (CollectionSourceValues sv : sourceValues) {
            allSourceValues.addAll(sv.getValues());
        }

        List<String> common = targetSet.stream()
                .filter(allSourceValues::contains).sorted().toList();
        List<String> targetOnly = targetSet.stream()
                .filter(v -> !allSourceValues.contains(v)).sorted().toList();
        List<String> sourceOnly = allSourceValues.stream()
                .filter(v -> !targetSet.contains(v)).sorted().toList();

        // 如果没有任何值，不展示
        if (targetSet.isEmpty() && allSourceValues.isEmpty()) return null;

        // 合并预览：默认取并集
        Set<String> mergedSet = new LinkedHashSet<>(targetSet);
        mergedSet.addAll(allSourceValues);
        List<String> mergedValues = mergedSet.stream().sorted().toList();

        return MergeCollectionField.builder()
                .fieldName(fieldName)
                .fieldLabel(fieldLabel)
                .targetValues(targetValues)
                .sourceValues(sourceValues)
                .targetOnly(targetOnly)
                .sourceOnly(sourceOnly)
                .common(common)
                .mergedValues(mergedValues)
                .build();
    }

    private void compareField(String fieldName, String fieldLabel,
                             String targetValue, List<Asset> sources,
                             java.util.function.Function<Asset, String> extractor,
                             List<MergeField> autoMerged, List<MergeField> conflicts,
                             UUID targetId) {
        List<SourceValue> sourceVals = sources.stream()
                .map(s -> SourceValue.builder().assetId(s.getId()).value(extractor.apply(s)).build())
                .toList();
        classifyField(fieldName, fieldLabel, targetValue, sourceVals, autoMerged, conflicts, targetId);
    }

    private void compareBdField(String fieldName, String fieldLabel,
                                BookDetail targetBd, BookDetail sourceBd,
                                java.util.function.Function<BookDetail, String> extractor,
                                List<MergeField> autoMerged, List<MergeField> conflicts,
                                UUID targetId, UUID sourceId) {
        String targetVal = targetBd != null ? extractor.apply(targetBd) : null;
        String sourceVal = sourceBd != null ? extractor.apply(sourceBd) : null;
        classifyField(fieldName, fieldLabel, targetVal,
                List.of(SourceValue.builder().assetId(sourceId).value(sourceVal).build()),
                autoMerged, conflicts, targetId);
    }

    /** N 源版 BookDetail 字段对比 — 收集所有源的值后一次性分类 */
    private void compareBdFieldMulti(String fieldName, String fieldLabel,
                                     BookDetail targetBd, List<BookDetail> sourceBds, List<Asset> sources,
                                     java.util.function.Function<BookDetail, String> extractor,
                                     List<MergeField> autoMerged, List<MergeField> conflicts,
                                     UUID targetId) {
        String targetVal = targetBd != null ? extractor.apply(targetBd) : null;
        List<SourceValue> sourceVals = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            BookDetail sbd = i < sourceBds.size() ? sourceBds.get(i) : null;
            String val = sbd != null ? extractor.apply(sbd) : null;
            sourceVals.add(SourceValue.builder().assetId(sources.get(i).getId()).value(val).build());
        }
        classifyField(fieldName, fieldLabel, targetVal, sourceVals, autoMerged, conflicts, targetId);
    }

    /**
     * 分类字段为自动合并或冲突。
     * 规则：
     * - target 有值且 source 也有值且不同 → 冲突
     * - target 有值 source 无值 → 自动合并（保留 target）
     * - target 无值 source 有值 → 自动合并（取 source）
     * - 都无值 → 不展示
     * - 值相同 → 自动合并
     */
    private void classifyField(String fieldName, String fieldLabel,
                               String targetValue, List<SourceValue> sourceValues,
                               List<MergeField> autoMerged, List<MergeField> conflicts,
                               UUID targetId) {
        boolean anySourceHasValue = sourceValues.stream().anyMatch(sv -> sv.getValue() != null && !sv.getValue().isBlank());
        boolean targetHasValue = targetValue != null && !targetValue.isBlank();

        // 都无值 — 不展示
        if (!targetHasValue && !anySourceHasValue) return;

        // 检查是否有冲突
        boolean conflict = false;
        if (targetHasValue) {
            for (SourceValue sv : sourceValues) {
                if (sv.getValue() != null && !sv.getValue().equals(targetValue)) {
                    conflict = true;
                    break;
                }
            }
        }

        MergeField field = MergeField.builder()
                .fieldName(fieldName)
                .fieldLabel(fieldLabel)
                .targetValue(targetValue)
                .sourceValues(sourceValues)
                .conflict(conflict)
                .build();

        if (conflict) {
            conflicts.add(field);
        } else {
            autoMerged.add(field);
        }
    }

    private Set<String> parseLockedFields(String lockedFieldsJson) {
        if (lockedFieldsJson.isBlank()) return Set.of();
        try {
            var fields = MAPPER.readTree(lockedFieldsJson);
            if (!fields.isArray()) throw new IllegalArgumentException();
            Set<String> result = new HashSet<>();
            for (var field : fields) {
                if (!field.isTextual() || field.asText().isBlank()) throw new IllegalArgumentException();
                result.add(field.asText());
            }
            return result;
        } catch (Exception e) {
            throw new IllegalArgumentException("字段锁配置必须为字段名称数组");
        }
    }
}
