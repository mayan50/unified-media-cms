package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.PublicationOwner;
import com.unifiedmedia.cms.pipeline.executor.PublicationRecordWriter;
import com.unifiedmedia.cms.pipeline.payload.*;
import com.unifiedmedia.cms.service.AssetService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Real PostgreSQL + actual LOCAL adapter. Only this class's random DB and directory are used. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.test.context.TestExecutionListeners(
    listeners=BookContentLifecycleIntegrationTest.DatabaseCleanupListener.class,
    mergeMode=org.springframework.test.context.TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class BookContentLifecycleIntegrationTest {
    @Autowired com.unifiedmedia.cms.service.AuthorService authorProfilesService;
    @Autowired com.unifiedmedia.cms.product.AuthorProfileEnrichment authorProfileEnrichment;
    @Autowired com.unifiedmedia.cms.service.SettingsService regressionSettings;
    @Autowired com.unifiedmedia.cms.service.LibraryQueryService libraryQueries;
    @Autowired com.unifiedmedia.cms.content.AuthorProfileStore authorProfilesStore;
    @Autowired com.unifiedmedia.cms.repository.CategoryRepository libraryCategories;
    @Autowired com.unifiedmedia.cms.repository.TagRepository libraryTags;
    @Autowired com.unifiedmedia.cms.repository.BookDetailRepository libraryBookDetails;
    @Autowired com.unifiedmedia.cms.content.TrashReclamation trashReclamation;
    @Test void taxonomySourcesPersistWithLibrarySpellingAndAliasSearchWithoutOverwritingManualTerms() throws Exception {
        var libraryName=libraryCategories.findByNameAndMediaType("百合","BOOK").orElseThrow();
        libraryName.setName("GL");libraryCategories.saveAndFlush(libraryName);
        var draft=new AssetDraft();var detail=new BookDetailDraft();
        var resolved=com.unifiedmedia.cms.product.BookMetadataResolution.resolve(List.of(
                new EnrichmentResult("jjwxc",Map.of(
                        "categories",FieldValue.of(List.of("Girls’ Love","GL"),Confidence.HIGH),
                        "tags",FieldValue.of(List.of("青梅竹马","双女主"),Confidence.HIGH)))),
                draft,detail,List.of(),false).metadata();
        var original=input("第一章\n这是一份分类标签入库验证资料。");
        UUID body=service.store(asset.getId(),original.file(),original.doc(),original.catalog(),resolved);
        new TransactionTemplate(manager).executeWithoutResult(tx->{
            var facts=versions.findById(body).orElseThrow().getMetadata();
            assertThat(facts.getCategories()).extracting(Category::getName).containsExactly("GL");
            assertThat(facts.getTags()).extracting(com.unifiedmedia.cms.entity.Tag::getName).containsExactlyInAnyOrder("青梅竹马","双女主");
            assertThat(BookTaxonomy.observations(facts.getExtraData().get(BookTaxonomy.SOURCES)))
                    .filteredOn(observation->observation.field().equals("categories"))
                    .singleElement().satisfies(observation->{
                        assertThat(observation.source()).isEqualTo("jjwxc");
                        assertThat(observation.terms()).containsExactly("Girls’ Love","GL");
                    });
        });
        for(String query:List.of("GL","百合","Girls' Love","Girls’ Love","Yuri")) {
            var found=libraryQueries.search(new com.unifiedmedia.cms.service.LibraryQueryService.Query(query,List.of(),List.of(),null,"BOOK",null,null,"relevance","desc",0,30,null));
            assertThat(found.items()).extracting(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId).contains(asset.getId());
        }
        var filtered=libraryQueries.search(new com.unifiedmedia.cms.service.LibraryQueryService.Query("",List.of("百合","科幻"),List.of("青梅竹马","双女主"),null,"BOOK",null,null,"title","asc",0,30,null));
        assertThat(filtered.items()).extracting(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId).contains(asset.getId());
        var notBoth=libraryQueries.search(new com.unifiedmedia.cms.service.LibraryQueryService.Query("",List.of("百合"),List.of("青梅竹马","从未出现的标签"),null,"BOOK",null,null,"title","asc",0,30,null));
        assertThat(notBoth.items()).extracting(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId).doesNotContain(asset.getId());
        new TransactionTemplate(manager).executeWithoutResult(tx->{
            var facts=versions.findById(body).orElseThrow().getMetadata();
            var manual=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();manual.setCategoryNames(List.of("Yuri"));
            versionMetadata.update(facts,manual);
            assertThat(facts.getCategories()).extracting(Category::getName).containsExactly("Yuri");
            assertThat(BookTaxonomy.observations(facts.getExtraData().get(BookTaxonomy.SOURCES))).hasSize(2);
        });
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void aliasesPersistSearchEditAndClearWithoutChangingPrimaryTitle() {
        var facts=versionMetadata.ensure(asset);
        var request=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        String alias="旧名"+UUID.randomUUID().toString().replace("-", "");
        request.setTitle("当前主名");request.setAliases(List.of(alias," "+alias+" ","当前主名"));
        versionMetadata.update(facts,request);workMetadata.saveAndFlush(facts);
        assertThat(facts.getAliases()).containsExactly(alias);
        assertThat(jdbc.queryForObject("SELECT aliases::text FROM book_work_metadata WHERE asset_id=?",String.class,asset.getId())).contains(alias);
        var results=libraryQueries.search(new com.unifiedmedia.cms.service.LibraryQueryService.Query(alias,List.of(),List.of(),null,"BOOK",null,null,"relevance","desc",0,30,null));
        assertThat(results.items()).extracting(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId).contains(asset.getId());
        assertThat(facts.getTitle()).isEqualTo("当前主名");
        request.setAliases(List.of());versionMetadata.update(facts,request);workMetadata.flush();
        assertThat(libraryQueries.search(new com.unifiedmedia.cms.service.LibraryQueryService.Query(alias,List.of(),List.of(),null,"BOOK",null,null,"relevance","desc",0,30,null)).items()).isEmpty();
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void clearedWorkFactsDoNotReviveLegacyYearSeriesStatusOrCover(){
        asset.setTitleProvisional(false);asset.setPublishYear(1999);asset.setCoverUrl("https://legacy.invalid/stale.png");assets.saveAndFlush(asset);
        libraryBookDetails.saveAndFlush(BookDetail.builder().assetId(asset.getId()).seriesName("旧系列").completionStatus("completed").build());
        var facts=versionMetadata.ensure(asset);facts.setPublishYear(null);facts.setSeriesName(null);facts.setCompletionStatus(null);facts.setCoverAttachmentId(null);workMetadata.saveAndFlush(facts);
        var row=libraryQueries.find(asset.getId()).orElseThrow();
        assertThat(row.getPublishYear()).isNull();assertThat(row.getSeriesName()).isNull();assertThat(row.getCompletionStatus()).isNull();assertThat(row.getCoverUrl()).isNull();assertThat(row.getCoverProxyUrl()).isNull();
    }
    @Test void emptySearchHttpRequestAcceptsOptionalFiltersAndUsesSafeOrdering() throws Exception {
        var response=java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+internetBrowserPort+"/api/assets/query?size=2")).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.body()).get("items").isArray()).isTrue();
    }
    @Test @org.springframework.transaction.annotation.Transactional
    void libraryReadModelPaginatesExactAuthorsAndDoesNotLoseCategoryOrTagSemantics() {
        String author="分页作者"+UUID.randomUUID();
        String marker=UUID.randomUUID().toString().substring(0,8);
        var categoryA=libraryCategories.saveAndFlush(Category.builder().name("分类甲"+marker).mediaType("BOOK").build());
        var categoryB=libraryCategories.saveAndFlush(Category.builder().name("分类乙"+marker).mediaType("BOOK").build());
        var tagA=libraryTags.saveAndFlush(com.unifiedmedia.cms.entity.Tag.builder().name("标签甲"+marker).build());
        var tagB=libraryTags.saveAndFlush(com.unifiedmedia.cms.entity.Tag.builder().name("标签乙"+marker).build());
        for(int n=0;n<61;n++) {
            var work=assets.saveAndFlush(Asset.builder().title("分页作品"+String.format("%03d",n)).mediaType("BOOK").titleProvisional(false).build());
            var facts=versionMetadata.ensure(work);facts.setAuthors(List.of(author));
            facts.setCategories(new java.util.LinkedHashSet<>(List.of(n%2==0?categoryA:categoryB)));
            if(n%3==0)facts.getTags().add(tagA);if(n%5==0)facts.getTags().add(tagB);
            workMetadata.saveAndFlush(facts);
        }
        var first=libraryQueries.search(new com.unifiedmedia.cms.service.LibraryQueryService.Query("",List.of(),List.of(),author,"BOOK",null,null,"title","asc",0,30,null));
        var second=libraryQueries.search(new com.unifiedmedia.cms.service.LibraryQueryService.Query("",List.of(),List.of(),author,"BOOK",null,null,"title","asc",1,30,null));
        var seed=first.items().get(0);var related=libraryQueries.related(seed,20);
        assertThat(related).hasSize(20);assertThat(related).noneSatisfy(item->assertThat(item.getId()).isEqualTo(seed.getId()));
        assertThat(first.total()).isEqualTo(61);assertThat(first.items()).hasSize(30);assertThat(second.items()).hasSize(30);
        assertThat(first.items().stream().map(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId).toList()).doesNotContainAnyElementsOf(second.items().stream().map(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId).toList());
        assertThat(authorProfilesService.detail(author,2,30).works()).hasSize(1);
        assertThat(authorProfilesService.detail(author+"同名干扰").works()).isEmpty();
        var combined=libraryQueries.search(new com.unifiedmedia.cms.service.LibraryQueryService.Query("",List.of(categoryA.getName(),categoryB.getName()),List.of(tagA.getName(),tagB.getName()),author,"BOOK",null,null,"title","asc",0,30,null));
        assertThat(combined.total()).isEqualTo(5);assertThat(combined.items()).allSatisfy(item->assertThat(item.getTagNames()).contains(tagA.getName(),tagB.getName()));
    }
    @Test void failedReclaimDoesNotRollBackAnotherItemsSuccessfulDeletion() throws Exception {
        UUID version=save(input("第一章\n回收隔离测试正文。"));var file=files.findById(versions.findById(version).orElseThrow().getDocumentFileId()).orElseThrow();
        Path bad=ROOT.resolve("cleanup-bad-"+UUID.randomUUID()),good=ROOT.resolve("cleanup-good-"+UUID.randomUUID());Files.writeString(bad,"changed");Files.writeString(good,"owned");
        UUID failed=UUID.randomUUID(),success=UUID.randomUUID();
        jdbc.update("INSERT INTO trash_files(id,storage_node_id,file_path,file_size,source,status,expected_content_hash) VALUES(?,?,?,7,'MANAGED_ARTIFACT','PENDING',?)",failed,file.getStorageNodeId(),bad.toString(),"0".repeat(64));
        jdbc.update("INSERT INTO trash_files(id,storage_node_id,file_path,file_size,source,status,expected_content_hash) VALUES(?,?,?,5,'MANAGED_ARTIFACT','PENDING',?)",success,file.getStorageNodeId(),good.toString(),DigestUtil.computeContentHash(good));
        assertThatThrownBy(()->trashReclamation.reclaim(failed)).isInstanceOf(IllegalStateException.class);
        assertThat(trashReclamation.reclaim(success)).isTrue();assertThat(good).doesNotExist();assertThat(bad).exists();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,success)).isEqualTo("DELETED");
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,failed)).isEqualTo("PENDING");
    }
    @Test void fileStorageForeignKeyRejectsAnOrphanWithoutChangingTheExistingDocument() throws Exception {
        UUID version=save(input("第一章\n数据库外键归属测试。"));var body=versions.findById(version).orElseThrow();
        UUID document=body.getDocumentFileId();var before=files.findById(document).orElseThrow().getStorageNodeId();
        assertThatThrownBy(()->jdbc.update("UPDATE asset_files SET storage_node_id=? WHERE id=?",UUID.randomUUID(),document))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(files.findById(document).orElseThrow().getStorageNodeId()).isEqualTo(before);
    }
    @Test void authorAvatarIsLocalBoundedVerifiedAndSurvivesFailedReplacement() throws Exception {
        var image=new java.awt.image.BufferedImage(240,360,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",bytes);
        var hits=new java.util.concurrent.atomic.AtomicInteger();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/avatar",exchange->{hits.incrementAndGet();byte[] data=bytes.toByteArray();exchange.sendResponseHeaders(200,data.length);exchange.getResponseBody().write(data);exchange.close();});server.start();
        try {
            var profile=new LinkedHashMap<>(Map.of("name","本地头像作者","source","jjwxc","sourceId","avatar-"+UUID.randomUUID(),"url","https://www.jjwxc.net/oneauthor.php?authorid=123","avatarUrl","http://127.0.0.1:"+server.getAddress().getPort()+"/avatar","profileVersion","jjwxc-author-3"));
            authorProfilesStore.save(profile,false,()->{});var display=authorProfilesStore.display(profile);
            assertThat(display.get("avatarUrl")).startsWith("/api/authors/avatars/");
            var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(display.get("avatarUrl"))).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentType("image/png")).andReturn().getResponse();
            assertThat(response.getContentAsByteArray().length).isLessThan(524289);
            authorProfilesStore.save(profile,false,()->{});assertThat(hits.get()).isEqualTo(1);
            profile.put("avatarUrl","http://127.0.0.1:"+server.getAddress().getPort()+"/missing");assertThat(authorProfilesStore.refresh(profile,()->{})).isTrue();
            assertThat(authorProfilesStore.display(profile).get("avatarUrl")).isEqualTo(display.get("avatarUrl"));
            profile.remove("avatarUrl");authorProfilesStore.save(profile,true,()->{});
            assertThat(authorProfilesStore.display(profile)).doesNotContainKey("avatarUrl");
        } finally {server.stop(0);}
    }

    @Test void repeatedSourceAdoptionDoesNotTurnMissingIsbnIntoAnExternalIdentifier() throws Exception {
        var version=save(input("第一章\n没有ISBN的网络小说再次采用资料。"));
        var first=adopted("第一次采用资料");((BookDetailDraft)first.getDetailDraft()).setExtraData(Map.of("isbn","","translator",""));
        metadataAdoption.adopt(asset.getId(),version,versions.findById(version).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.UPDATE,null,first);
        var second=adopted("再次采用资料");
        metadataAdoption.adopt(asset.getId(),version,versions.findById(version).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.UPDATE,null,second);
        assertThat(versions.findById(version).orElseThrow().getTitleOverride()).isEqualTo("再次采用资料");
        assertThat(versions.findById(version).orElseThrow().getExternalIdentifiers()).noneMatch(e->e.source().equals("isbn"));
    }

    @Test void perFieldAdoptionAppliesOnlySelectedFieldsAndKeepsEverythingElse() throws Exception {
        var version=save(input("第一章\n按字段采用只写入选定字段。"));
        var before=versions.findById(version).orElseThrow();
        var candidate=adopted("按字段候选书名");
        candidate.getAssetDraft().setSummaryDirect("按字段候选简介");
        ((BookDetailDraft)candidate.getDetailDraft()).setPublisherDirect("按字段出版社");
        candidate.getAssetDraft().getPendingExternalIds().add(new LinkedHashMap<>(Map.of("source","douban","identifier","123456789")));
        metadataAdoption.adopt(asset.getId(),version,before.getRowVersion(),BookMetadataAdoptionService.Mode.UPDATE,List.of("summary","publisher"),candidate);
        var after=versions.findById(version).orElseThrow();
        // 选定字段写入候选值
        assertThat(after.getSummaryOverride()).isEqualTo("按字段候选简介");
        assertThat(after.getPublisher()).isEqualTo("按字段出版社");
        // 未选字段保持原值：书名、作者、身份都不被改写或追加
        assertThat(after.getTitleOverride()).isEqualTo(before.getTitleOverride());
        assertThat(after.getAuthors()).containsExactlyElementsOf(before.getAuthors());
        assertThat(after.getExternalIdentifiers()).noneMatch(e->"douban".equals(e.source())||"jjwxc".equals(e.source()));
        // 非法/空选择与非 UPDATE 模式拒绝，不静默降级
        assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),version,after.getRowVersion(),
                BookMetadataAdoptionService.Mode.UPDATE,List.of(),candidate)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),version,after.getRowVersion(),
                BookMetadataAdoptionService.Mode.UPDATE,List.of("不存在字段"),candidate)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),version,after.getRowVersion(),
                BookMetadataAdoptionService.Mode.CORRECT,List.of("summary"),candidate)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void perFieldAdoptionReplacesSelectedListsAndPreservesUnselectedCoverTaxonomyIdentityAndProfiles() throws Exception {
        var version=save(input("第一章\n按字段列表替换与未选保留。"));
        // 先用整体人工采用建立旧的别名/标签/分类，作为“替换而非合并”的对照基线。
        var seed=adopted("旧书名");
        seed.getAssetDraft().setAliasesDirect(List.of("旧别名"));
        seed.getAssetDraft().setTagsOverride(Set.of("旧标签"));
        seed.getAssetDraft().setCategoriesOverride(Set.of("旧分类"));
        metadataAdoption.adopt(asset.getId(),version,versions.findById(version).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.UPDATE,null,seed);
        var before=versions.findById(version).orElseThrow();
        assertThat(before.getAliases()).containsExactly("旧别名");
        // 候选携带新列表、未选封面（不可达地址，若被误抓取会失败）、未选作者资料与外部身份。
        var candidate=adopted("候选书名");
        candidate.getAssetDraft().setSummaryDirect("候选简介");
        candidate.getAssetDraft().setAliasesDirect(List.of("新别名"));
        candidate.getAssetDraft().setTagsOverride(Set.of("新标签A","新标签B"));
        candidate.getAssetDraft().setCategoriesOverride(Set.of("新分类"));
        candidate.getAssetDraft().setCoverUrlDirect("https://example.invalid/should-not-be-fetched.jpg");
        ((BookDetailDraft)candidate.getDetailDraft()).setExtraData(new LinkedHashMap<>(Map.of(
                "authorProfiles",List.of(Map.of("name","采用作者","source","jjwxc","biography","未选作者时不应写入")))));
        candidate.getAssetDraft().getPendingExternalIds().add(new LinkedHashMap<>(Map.of("source","douban","identifier","999")));
        metadataAdoption.adopt(asset.getId(),version,before.getRowVersion(),BookMetadataAdoptionService.Mode.UPDATE,List.of("summary","aliases","tags"),candidate);
        var after=versions.findById(version).orElseThrow();
        // 选定的列表字段整体替换：旧别名/旧标签消失，只保留候选列表。
        assertThat(after.getAliases()).containsExactly("新别名");
        var detail=assetService.getAssetDetail(asset.getId(),version);
        assertThat(detail.getTags()).extracting(t->t.getName()).containsExactlyInAnyOrder("新标签A","新标签B");
        assertThat(after.getSummaryOverride()).isEqualTo("候选简介");
        // 未选字段保持原值：分类、书名、封面、外部身份、作者资料都不被改写。
        assertThat(detail.getCategories()).extracting(c->c.getName()).containsExactly("旧分类");
        assertThat(after.getTitleOverride()).isEqualTo(before.getTitleOverride());
        assertThat(after.getCoverAttachmentId()).isEqualTo(before.getCoverAttachmentId());
        assertThat(after.getExternalIdentifiers()).containsExactlyElementsOf(before.getExternalIdentifiers());
        assertThat(workMetadata.findById(asset.getId()).orElseThrow().getExtraData()).doesNotContainKey("authorProfiles");
    }
    @Test void perFieldAdoptionNeverSynchronizesUnselectedWorkLevelSourceData() throws Exception {
        var version=save(input("第一章\n只选简介时作品级评分、评论、人物完全不变。"));
        // 先用整体人工采用写入作品级资料作为基线；基线未写入则本测试没有区分力。
        var seed=adopted("基线书名");
        seed.getAssetDraft().getPendingRatings().add(new LinkedHashMap<>(Map.of(
                "sourcePlatform","douban","ratingValue",8.5,"maxValue",10.0,"ratingCount",123L)));
        seed.getAssetDraft().getPendingReviews().add(new LinkedHashMap<>(Map.of(
                "author","读者甲","content","原有评论","sourcePlatform","douban")));
        seed.getAssetDraft().getPendingCharacters().add(new LinkedHashMap<>(Map.of(
                "name","原有角色","type",com.unifiedmedia.cms.enums.CharacterType.values()[0].name(),"source","douban")));
        metadataAdoption.adopt(asset.getId(),version,versions.findById(version).orElseThrow().getRowVersion(),
                BookMetadataAdoptionService.Mode.UPDATE,null,seed);
        assertThat(ratings.findByAssetId(asset.getId())).hasSize(1);
        assertThat(reviews.findByAssetIdOrderByCreatedAtDesc(asset.getId())).hasSize(1);
        assertThat(characters.findByAssetIdOrderBySortOrder(asset.getId())).hasSize(1);

        // 界面对照不提供评分集合／评论／人物的选择；候选携带另一批也绝不能被偷偷同步。
        var candidate=adopted("候选书名");
        candidate.getAssetDraft().setSummaryDirect("只采用这段简介");
        candidate.getAssetDraft().getPendingRatings().add(new LinkedHashMap<>(Map.of(
                "sourcePlatform","jjwxc","ratingValue",9.9,"maxValue",10.0,"ratingCount",999L)));
        candidate.getAssetDraft().getPendingReviews().add(new LinkedHashMap<>(Map.of(
                "author","读者乙","content","不应写入的评论","sourcePlatform","jjwxc")));
        candidate.getAssetDraft().getPendingCharacters().add(new LinkedHashMap<>(Map.of(
                "name","不应写入的角色","type",com.unifiedmedia.cms.enums.CharacterType.values()[0].name(),"source","jjwxc")));
        var before=versions.findById(version).orElseThrow();
        metadataAdoption.adopt(asset.getId(),version,before.getRowVersion(),BookMetadataAdoptionService.Mode.UPDATE,List.of("summary"),candidate);

        var after=versions.findById(version).orElseThrow();
        assertThat(after.getSummaryOverride()).isEqualTo("只采用这段简介");
        assertThat(after.getTitleOverride()).isEqualTo(before.getTitleOverride());
        var currentRatings=ratings.findByAssetId(asset.getId());
        assertThat(currentRatings).hasSize(1);
        assertThat(currentRatings.get(0).getSourcePlatform()).isEqualTo("douban");
        var currentReviews=reviews.findByAssetIdOrderByCreatedAtDesc(asset.getId());
        assertThat(currentReviews).hasSize(1);
        assertThat(currentReviews.get(0).getContent()).isEqualTo("原有评论");
        var currentCharacters=characters.findByAssetIdOrderBySortOrder(asset.getId());
        assertThat(currentCharacters).hasSize(1);
        assertThat(currentCharacters.get(0).getCharacterName()).isEqualTo("原有角色");
    }
    @Test void acceptedAuthorProfilePersistsThroughRegistrationAndReadsWithoutNetwork() throws Exception {
        var profile=Map.of("name","作者资料验收","source","jjwxc","url","https://www.jjwxc.net/oneauthor.php?authorid=123","biography","公开作者资料，不是作品简介。");
        var fields=new LinkedHashMap<String,FieldValue>();
        fields.put("title",FieldValue.of("作者作品",Confidence.HIGH));fields.put("author",FieldValue.of("作者资料验收",Confidence.HIGH));fields.put("authorProfiles",FieldValue.of(List.of(profile),Confidence.HIGH));
        var resolved=com.unifiedmedia.cms.product.BookMetadataResolution.resolve(List.of(new EnrichmentResult("jjwxc",fields)),new AssetDraft(),new BookDetailDraft(),List.of(),false).metadata();
        var input=input("第一章\n作者来源资料随作品保存的隔离测试。");
        service.store(asset.getId(),input.file(),input.doc(),input.catalog(),resolved);
        var saved=authorProfilesService.detail("作者资料验收");
        assertThat(saved.works()).extracting(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId).containsExactly(asset.getId());
        assertThat(saved.profiles()).containsExactly(profile);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/authors").param("name","作者资料验收"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.profiles[0].biography").value("公开作者资料，不是作品简介。"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.works.length()").value(1));
        assertThat(authorProfilesService.detail("作者资料验收二").works()).isEmpty();
    }
    @Test void persistedBiographyIsReusedByAnotherScrapedWorkAndManualAdoptionWithoutHttp() throws Exception {
        var sourceProviders=fixedPlugins.getExtensions(com.unifiedmedia.cms.organizer.spi.AuthorProfileProvider.class);
        assertThat(sourceProviders).filteredOn(p->p.sourceId().equals("jjwxc")).singleElement().satisfies(p->
                assertThat(p.lookupAuthor("作者","../invalid",com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),()->{})).isEmpty());
        var profile=new LinkedHashMap<>(Map.of("name","跨作品作者资料验收","source","jjwxc","sourceId","987654321","url","https://www.jjwxc.net/oneauthor.php?authorid=987654321","biography","已有作者简介，不重复抓取。"));
        profile.putAll(Map.of("profileVersion","jjwxc-author-3","columnName","山海间","favoriteCount","268","announcement","欢迎看故事","avatarUrl","https://static.jjwxc.net/author/123.png"));
        var original=input("第一章\n已保存作者资料的第一本书。");
        service.store(asset.getId(),original.file(),original.doc(),original.catalog(),ResolvedMetadata.of(Map.of(
                "author",FieldValue.of(profile.get("name"),Confidence.HIGH),"extraData",FieldValue.of(Map.of("authorProfiles",List.of(profile)),Confidence.HIGH))));
        assertThat(workMetadata.findSavedAuthorProfiles("jjwxc","987654321")).hasSize(1);
        var reference=new LinkedHashMap<>(profile);List.of("biography","profileVersion","columnName","favoriteCount","announcement","avatarUrl").forEach(reference::remove);
        var raw=new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND,
                Map.of("authorProfiles",FieldValue.of(List.of(reference),Confidence.HIGH)),null,true,List.of(),null);
        assertThat(authorProfileEnrichment.complete("jjwxc",raw,()->{}).fields().get("authorProfiles").value()).isEqualTo(List.of(profile));
        var second=assets.saveAndFlush(Asset.builder().title("第二本作者作品").mediaType("BOOK").build());
        var body=input("第一章\n后续另一作品的正文。");
        UUID version=service.store(second.getId(),body.file(),body.doc(),body.catalog(),ResolvedMetadata.of(Map.of()));
        var selected=adopted("第二本作者作品");((BookDetailDraft)selected.getDetailDraft()).setExtraData(Map.of("authorProfiles",List.of(reference)));
        selected.getAssetDraft().getPendingCreators().put(CreatorRole.AUTHOR,List.of(profile.get("name")));
        metadataAdoption.adopt(second.getId(),version,versions.findById(version).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.UPDATE,null,selected);
        assertThat(workMetadata.findById(second.getId()).orElseThrow().getExtraData().get("authorProfiles")).isEqualTo(List.of(profile));
        assertThat(authorProfilesService.detail(profile.get("name")).works()).extracting(com.unifiedmedia.cms.dto.AssetSummaryDTO::getId).containsExactlyInAnyOrder(asset.getId(),second.getId());
        assertThat(authorProfilesService.detail(profile.get("name")).profiles()).containsExactly(profile);
        // A checked page with no introduction must still be reusable across works.
        jdbc.update("UPDATE book_work_metadata SET extra_data=jsonb_set(extra_data,'{authorProfiles,0,biography}','null'::jsonb) WHERE asset_id IN (?,?)",asset.getId(),second.getId());
        jdbc.update("UPDATE author_source_profiles SET profile=profile-'biography' WHERE source='jjwxc' AND source_id='987654321'");
        var withoutBio=new LinkedHashMap<>(profile);withoutBio.remove("biography");
        assertThat(authorProfileEnrichment.complete("jjwxc",raw,()->{}).fields().get("authorProfiles").value()).isEqualTo(List.of(withoutBio));
    }
    static final String ADMIN=System.getenv().getOrDefault("IT_ADMIN_URL", "jdbc:postgresql://localhost:5432/postgres");
    static final String USER=System.getenv().getOrDefault("IT_ADMIN_USERNAME", System.getProperty("user.name"));
    static final String PASSWORD=System.getenv().getOrDefault("IT_ADMIN_PASSWORD", "");
    @Autowired AppSettingRepository readingSourceSettings;

    @Test void archivedOriginalReplacesOnlyRebuildableBodyAndSurvivesRelease() throws Exception {
        Path organized=Files.createDirectories(ROOT.resolve("reading-reference-"+UUID.randomUUID()));
        var setting=readingSourceSettings.saveAndFlush(AppSetting.builder().settingKey(BookContentLocation.SETTING_KEY)
                .settingValue(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                        "storageNodeId",sourceNode.getId().toString(),"path",organized.resolve(".umc/reading").toString()))).build());
        try {
            var original=input("第一章 早晨\n原书是正式内容，阅读表示可以重建。\n第二章 归途\n无需重新刮削资料。");
            UUID id=save(original);Path derived=body(id);
            Path archived=organized.resolve("原书.txt");Files.copy(Path.of(original.file().getRemotePath()),archived);
            files.saveAndFlush(AssetFile.builder().assetId(asset.getId()).storageNodeId(sourceNode.getId())
                    .remotePath(archived.toString()).resourceRoot(organized.toString()).fileName("原书.txt")
                    .fileSize(Files.size(archived)).mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain")
                    .contentHash(original.file().getContentHash()).mediaDetails(Map.of("assetRole","ORIGINAL_SOURCE")).build());
            service.useArchivedOriginal(asset.getId(),id,sourceNode.getId(),archived.toString());
            var reference=files.findById(versions.findById(id).orElseThrow().getDocumentFileId()).orElseThrow();
            assertThat(reference.getRemotePath()).isEqualTo(archived.toString());
            assertThat(reference.getMediaDetails()).containsEntry("rebuildableReading",true);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=? AND source='BOOK_CONTENT' AND status='PENDING'",Integer.class,derived.toString())).isEqualTo(1);
            Files.delete(derived);
            for(int i=0;i<2;i++)assertThat(service.loadRecovering(asset.getId(),id).document().content()).isEqualTo(original.doc().content());
            assertThat(derived).doesNotExist();
            service.releaseAllForAsset(asset.getId());
            assertThat(archived).exists();assertThat(Path.of(original.file().getRemotePath())).exists();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=? AND status='PENDING'",Integer.class,archived.toString())).isZero();
        } finally {readingSourceSettings.deleteById(setting.getId());}
    }

    static final String DB="content_lifecycle_it_"+UUID.randomUUID().toString().replace("-", "").substring(0,10);
    static final Path ROOT;
    static final Path PLUGINS;
    static {
        try {
            ROOT=Files.createTempDirectory("cms-content-it-");
            PLUGINS=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(ROOT.resolve("plugins"));
            try (var c=DriverManager.getConnection(ADMIN,USER,PASSWORD); var s=c.createStatement()) { s.execute("CREATE DATABASE "+DB); }
            Runtime.getRuntime().addShutdownHook(new Thread(BookContentLifecycleIntegrationTest::drop));
        } catch(Exception e) { throw new IllegalStateException("无法创建隔离测试环境",e); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("cms.plugin.dir",()->PLUGINS.toString());
        r.add("cms.organizer.automation-enabled",()->"false");
        r.add("server.address",()->"127.0.0.1");
        r.add("cms.security.secrets.master-key",()->Base64.getEncoder().encodeToString(new byte[32]));
        r.add("spring.datasource.url",()->ADMIN.substring(0,ADMIN.lastIndexOf('/')+1)+DB);
        r.add("spring.datasource.username",()->USER); r.add("spring.datasource.password",()->PASSWORD);
        r.add("cms.content.root",()->ROOT.resolve("managed").toString());
        r.add("cms.resources.temporary-root",()->ROOT.resolve("temporary").toString());
        r.add("cms.remote-fetch.trusted-hosts",()->"127.0.0.1");
        r.add("cms.conversions.refresh.enabled",()->"false");
        r.add("cms.covers.refresh.enabled",()->"false");
        r.add("cms.maintenance.enabled",()->"false");
    }
    static void drop() {
        try(var c=DriverManager.getConnection(ADMIN,USER,PASSWORD);var s=c.createStatement()) { s.execute("DROP DATABASE IF EXISTS "+DB+" WITH (FORCE)"); }
        catch(Exception ignored) { }
    }
    public static class DatabaseCleanupListener extends org.springframework.test.context.support.AbstractTestExecutionListener {
        // afterTestClass runs in reverse order: DirtiesContext (3000) closes the context first.
        @Override public int getOrder() {return 2500;}
        @Override public void afterTestClass(org.springframework.test.context.TestContext context) throws Exception {cleanup();}
    }
    static void cleanup() throws Exception {
        drop();
        try(var paths=Files.walk(ROOT)) { for(var p:paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p); }
    }
    /** Opt-in manual session or automatic browser acceptance, always using this disposable DB. */
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_STAGE_MANUAL_BROWSER",matches="1")
    void stageProgressInteractiveBrowserSession() throws Exception {
        productService.saveOrganizerSettings(Map.of("capabilities", Map.of("metadata.jjwxc", false, "metadata.douban", false),
                "retries", 0, "exhausted", "stop", "internetSupplement", Map.of("enabled", false,
                        "requiredFields", List.of("summary", "tags", "categories"))));
        Path directory = Files.createDirectory(ROOT.resolve("stage-browser")).toRealPath();
        Path file = directory.resolve("《阶段验收》隔离作者.txt");
        String body = "书名：阶段验收\n作者：隔离作者\n第一章\n这是自有隔离样本，只用于整理进度验收。\n";
        Files.writeString(file, body);
        Path finish = ROOT.resolve("browser-finished");
        System.out.println("STAGE_BROWSER_READY backend=" + internetBrowserPort + " node=" + sourceNode.getId()
                + " directory=" + directory + " finish=" + finish);
        if("1".equals(System.getenv("CMS_STAGE_MANUAL_AUTOMATE"))) {
            var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
            var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.stage-real.config.ts")
                    .directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-stage-real-browser.log").toFile());
            command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);
            command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
            command.environment().put("CMS_STAGE_FILE",file.toString());
            command.environment().put("CMS_STAGE_NODE",sourceNode.getId().toString());
            command.environment().put("CMS_STAGE_FINISH",finish.toString());
            var browser=command.start();
            try {assertThat(browser.waitFor(65,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(browser.exitValue()).isZero();}
            finally {if(browser.isAlive()){browser.descendants().forEach(child->child.destroyForcibly());browser.destroyForcibly();}}
        }
        long deadline = System.nanoTime() + java.time.Duration.ofMinutes(20).toNanos();
        while (!Files.exists(finish) && System.nanoTime() < deadline) Thread.sleep(250);
        assertThat(Files.exists(finish)).as("interactive browser session completed").isTrue();
        var processed = tasks.findAll().stream().filter(task -> file.toString().equals(task.getFilePath())).toList();
        assertThat(processed).hasSize(1);
        var task = processed.get(0);
        assertThat(task.getStatus()).as(task.getErrorMessage()).isEqualTo("SUCCESS");
        assertThat(task.getContentVersionId()).isNotNull();
        assertThat(task.getResultSummary()).containsEntry("authors",List.of("隔离作者"))
                .containsEntry("format","TXT");
        assertThat(((Number)task.getResultSummary().get("fileSize")).longValue()).isEqualTo(Files.size(file));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/pipeline/tasks/" + task.getId() + "/detail"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.task.organizationOutcome.information.chapters").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.task.organizationOutcome.content").exists())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.stageProgress").doesNotExist());
        assertThat(runs.findById(task.getRunId()).orElseThrow().getGraphDefinitionSnapshot()).isNull();
        assertThat(task.getOrganizationOutcome()).containsKeys("information","metadata","content","publication");
        assertThat(Files.readString(file)).isEqualTo(body);
    }

    @Autowired BookContentService service;
    @Autowired WorkInspectionService workInspection;
    @Autowired WorkMaintenanceQueue workMaintenance;
    @Autowired WorkMaintenanceDeletion workDeletion;
    @Autowired AttachmentRecoverySources recoverySources;
    @Autowired AttachmentFileRecovery imageRecovery;

    @Test @org.springframework.transaction.annotation.Transactional
    void maintenanceScopeMatchesLibraryAndRejectsStalePlaceholderQueueEverywhere() {
        var placeholder=assets.saveAndFlush(Asset.builder().title("同名未入库占位").mediaType("BOOK").titleProvisional(true).build());
        var baseline=workMaintenance.list("",0,100);
        var empty=assets.saveAndFlush(Asset.builder().title("另一个未入库占位").mediaType("BOOK").titleProvisional(true).build());
        assertThat(workMaintenance.list("",0,100).unconfirmed()).isEqualTo(baseline.unconfirmed());
        workMaintenance.discover();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_maintenance WHERE asset_id IN (?,?)",Integer.class,placeholder.getId(),empty.getId())).isZero();
        // Cached false alarms from a previous build must neither show nor be claimed/deleted.
        jdbc.update("INSERT INTO work_maintenance(asset_id,state,message,cleanup_eligible,requested,next_check_at) VALUES (?,'UNUSABLE','旧误报',true,false,CURRENT_TIMESTAMP-interval '200 days')",placeholder.getId());
        assertThat(workMaintenance.request(List.of(placeholder.getId(),empty.getId()),false,true)).isZero();
        workMaintenance.request(List.of(),true,true);
        assertThat(jdbc.queryForObject("SELECT requested FROM work_maintenance WHERE asset_id=?",Boolean.class,placeholder.getId())).isFalse();
        var list=workMaintenance.list("",0,100);
        assertThat(list.items()).noneMatch(row->row.assetId().equals(placeholder.getId()));
        long pending=list.pending();
        jdbc.update("UPDATE work_maintenance SET requested=true,lease_id=?,lease_until=CURRENT_TIMESTAMP-interval '1 minute' WHERE asset_id=?",UUID.randomUUID(),placeholder.getId());
        assertThat(workMaintenance.list("",0,100).pending()).isEqualTo(pending);
        assertThat(workDeletion.preview(List.of(placeholder.getId()),false)).isEmpty();
        jdbc.update("UPDATE work_maintenance SET requested=false,lease_id=NULL WHERE asset_id=?",placeholder.getId());
        assertThat(workDeletion.preview(List.of(),true)).noneMatch(row->row.assetId().equals(placeholder.getId()));
        assertThatThrownBy(()->workInspection.inspect(placeholder.getId(),true)).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("UPDATE work_maintenance SET next_check_at=CURRENT_TIMESTAMP+interval '1 day' WHERE asset_id<>?",placeholder.getId());
        assertThat(workMaintenance.claim()).isNull();
        // A provisional flag alone is not grounds to hide a real work; explicit membership can change.
        jdbc.update("UPDATE assets SET title_provisional=false WHERE id=?",placeholder.getId());
        assertThat(assets.findLibraryAssetIds()).contains(placeholder.getId()).doesNotContain(empty.getId());
        assertThat(workMaintenance.claim().assetId()).isEqualTo(placeholder.getId());
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void libraryIssueCountIgnoresSearchSoLibraryWideActionsStayAvailable() throws Exception {
        long baseline=workMaintenance.list("",0,100).libraryIssues();
        var recent=assets.saveAndFlush(Asset.builder().title("全库问题甲").mediaType("BOOK").build());
        var unusable=assets.saveAndFlush(Asset.builder().title("全库问题乙").mediaType("BOOK").build());
        jdbc.update("INSERT INTO work_maintenance(asset_id,state,message,cleanup_eligible,requested,next_check_at) VALUES (?,'INCOMPLETE','缺少作者',false,false,CURRENT_TIMESTAMP+interval '1 day')",recent.getId());
        jdbc.update("INSERT INTO work_maintenance(asset_id,state,message,cleanup_eligible,requested,next_check_at) VALUES (?,'UNUSABLE','正文不可读',true,false,CURRENT_TIMESTAMP+interval '1 day')",unusable.getId());
        // 当前搜索零命中，pending/unconfirmed 也不含这两部已检查作品：旧口径三个数全为零。
        var miss=workMaintenance.list("绝不存在的书名",0,20);
        assertThat(miss.total()).isZero();
        assertThat(miss.items()).isEmpty();
        assertThat(miss.pending()).isZero();
        assertThat(miss.libraryIssues()).isEqualTo(baseline+2);
        // 无搜索时列表至少包含这两部已检查作品，全库问题计数与之一致。
        var all=workMaintenance.list("",0,100);
        assertThat(all.total()).isGreaterThanOrEqualTo(baseline+2);
        assertThat(all.libraryIssues()).isEqualTo(baseline+2);
        assertThat(all.items()).extracting(WorkMaintenanceQueue.Work::state).contains("INCOMPLETE","UNUSABLE");
        // 前端实际调用的接口把计数暴露出来，不依赖列表命中数。
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/works/maintenance")
                .param("search","绝不存在的书名"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.total").value(0))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.libraryIssues").value((int)(baseline+2)));
        // 全库确实没有已检查问题作品时计数归零，动作才应该禁用。
        jdbc.update("UPDATE work_maintenance SET state=NULL,message='',cleanup_eligible=false WHERE asset_id IN (?,?)",recent.getId(),unusable.getId());
        assertThat(workMaintenance.list("绝不存在的书名",0,20).libraryIssues()).isEqualTo(baseline);
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void unconfirmedWorksStayRetryableFromCurrentPageButAreNotCleanupTargets() throws Exception {
        var baseline=workMaintenance.list("",0,100);
        var offline=assets.saveAndFlush(Asset.builder().title("暂时无法确认的作品").mediaType("BOOK").build());
        var broken=assets.saveAndFlush(Asset.builder().title("已确认不可用的作品").mediaType("BOOK").build());
        jdbc.update("INSERT INTO work_maintenance(asset_id,state,message,cleanup_eligible,requested,next_check_at) VALUES (?,'UNCONFIRMED','暂时无法读取内容，请检查存储连接或权限',false,false,CURRENT_TIMESTAMP+interval '30 minutes')",offline.getId());
        jdbc.update("INSERT INTO work_maintenance(asset_id,state,message,cleanup_eligible,requested,next_check_at) VALUES (?,'UNUSABLE','核心内容不可用，未找到可恢复来源',true,false,CURRENT_TIMESTAMP+interval '1 day')",broken.getId());
        // 搜索零命中，且没有排队/尚未检查项：若不把 UNCONFIRMED 计入全库问题，三个数全为零，全库重试被误禁用。
        var miss=workMaintenance.list("绝不存在的书名",0,20);
        assertThat(miss.total()).isZero();
        assertThat(miss.items()).isEmpty();
        assertThat(miss.pending()).isZero();
        assertThat(miss.unconfirmed()).isEqualTo(baseline.unconfirmed());
        assertThat(miss.libraryIssues()).isEqualTo(baseline.libraryIssues()+2);
        assertThat(miss.libraryUnconfirmed()).isEqualTo(baseline.libraryUnconfirmed()+1);
        // 清理入口只算真正可清理的那一部（已确认不可恢复、未排队未被占用），暂时无法确认的不算。
        assertThat(miss.libraryCleanup()).isEqualTo(baseline.libraryCleanup()+1);
        // 同一场景不搜索时能列出这两部，状态与清理资格各自如实给出。
        var all=workMaintenance.list("",0,100);
        assertThat(all.total()).isGreaterThanOrEqualTo(2);
        assertThat(all.items()).filteredOn(row->row.assetId().equals(offline.getId())).singleElement()
                .satisfies(row->{assertThat(row.state()).isEqualTo("UNCONFIRMED");assertThat(row.cleanupEligible()).isFalse();});
        assertThat(all.items()).filteredOn(row->row.assetId().equals(broken.getId())).singleElement()
                .satisfies(row->{assertThat(row.state()).isEqualTo("UNUSABLE");assertThat(row.cleanupEligible()).isTrue();});
        // 前端实际调用的接口同时暴露两类计数，不靠列表命中数推断全库。
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/works/maintenance")
                .param("search","绝不存在的书名"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.total").value(0))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.libraryIssues").value((int)(baseline.libraryIssues()+2)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.libraryUnconfirmed").value((int)(baseline.libraryUnconfirmed()+1)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.libraryCleanup").value((int)(baseline.libraryCleanup()+1)));
        // 清理资格保持独立：暂时无法确认的作品不进入全库清理建议，已确认不可用的才会。
        assertThat(workDeletion.preview(List.of(),true)).extracting(WorkMaintenanceDeletion.Target::assetId)
                .doesNotContain(offline.getId()).contains(broken.getId());
        // 选中一部重试只提交这一部，其余作品不被顺带排队。
        assertThat(workMaintenance.request(List.of(offline.getId()),false,true)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT requested FROM work_maintenance WHERE asset_id=?",Boolean.class,offline.getId())).isTrue();
        assertThat(jdbc.queryForObject("SELECT requested FROM work_maintenance WHERE asset_id=?",Boolean.class,broken.getId())).isFalse();
        // 全库重试同样覆盖暂时无法确认的作品：用户不必先清搜索再操作。
        jdbc.update("UPDATE work_maintenance SET requested=false WHERE asset_id=?",offline.getId());
        assertThat(workMaintenance.request(List.of(),true,true)).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT requested FROM work_maintenance WHERE asset_id=?",Boolean.class,offline.getId())).isTrue();
        // 已排队或处理中的作品不是清理目标，全库重试后清理计数回落到基线，避免「点开却没有目标」。
        assertThat(workMaintenance.list("",0,100).libraryCleanup()).isEqualTo(baseline.libraryCleanup());
        // 全库确实没有待处理项时计数回到基线，动作才应该禁用。
        jdbc.update("UPDATE work_maintenance SET state=NULL,message='',cleanup_eligible=false,requested=false WHERE asset_id IN (?,?)",offline.getId(),broken.getId());
        var cleared=workMaintenance.list("绝不存在的书名",0,20);
        assertThat(cleared.libraryIssues()).isEqualTo(baseline.libraryIssues());
        assertThat(cleared.libraryUnconfirmed()).isEqualTo(baseline.libraryUnconfirmed());
    }

    @Test void maintenanceMissingTitleIsIncompleteNotReadFailureAndStillChecksCore() throws Exception {
        var original=input("第一章\n资料记录缺失不等于正文损坏");var version=save(original);
        jdbc.update("UPDATE assets SET title_provisional=true WHERE id=?",asset.getId());
        jdbc.update("UPDATE book_work_metadata SET title='' WHERE asset_id=?",asset.getId());
        assertThat(assets.findLibraryAssetIds()).contains(asset.getId());
        var result=workInspection.inspect(asset.getId(),false);
        assertThat(result.state()).isEqualTo("INCOMPLETE");
        assertThat(result.message()).contains("缺少作品名称","内容仍可使用").doesNotContain("暂无法读取");
        assertThat(result.cleanupEligible()).isFalse();
        workMaintenance.request(List.of(asset.getId()),false,false);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_maintenance WHERE asset_id=?",Integer.class,asset.getId())).isEqualTo(1);
        jdbc.update("DELETE FROM work_maintenance WHERE asset_id=?",asset.getId());
        Files.delete(body(version));Files.delete(Path.of(original.file().getRemotePath()));
        result=workInspection.inspect(asset.getId(),true);
        assertThat(result.state()).isEqualTo("UNUSABLE");
        assertThat(result.cleanupEligible()).isTrue();
        assertThat(result.message()).doesNotContain("正文可正常使用");
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void maintenanceExplicitWorkWithoutMetadataIsNotHiddenOrRetriedAsReadFailure() {
        // This is a real explicit work, not a filename placeholder. A registered body
        // cannot lose its metadata row: fk_body_work_metadata enforces that invariant.
        assertThat(assets.findLibraryAssetIds()).contains(asset.getId());
        var result=workInspection.inspect(asset.getId(),false);
        assertThat(result.state()).isEqualTo("UNUSABLE");
        assertThat(result.message()).doesNotContain("暂无法读取");
        assertThat(result.cleanupEligible()).isFalse();
        workMaintenance.request(List.of(asset.getId()),false,false);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_maintenance WHERE asset_id=?",Integer.class,asset.getId())).isEqualTo(1);
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void maintenanceDistinguishesTaskStagedImageFromRegisteredCoverOnlyWork() {
        var owner=assets.saveAndFlush(Asset.builder().title("只有暂存封面的处理中记录").mediaType("BOOK").titleProvisional(true).build());
        var image=attachments.saveAndFlush(AssetAttachment.builder().asset(owner).storageNode(sourceNode)
                .attachmentRole("COVER").fileName("cover.png").relativePath(ROOT.resolve("not-read-in-membership.png").toString()).build());
        jdbc.update("INSERT INTO task_image_staging(attachment_id,input_content_hash) VALUES (?,?)",image.getId(),"a".repeat(64));
        assertThat(assets.findLibraryAssetIds()).doesNotContain(owner.getId());
        assertThat(workMaintenance.request(List.of(owner.getId()),false,true)).isZero();
        assertThat(workDeletion.preview(List.of(owner.getId()),false)).isEmpty();
        // A registered cover-only work is different: missing core must remain visible/ actionable.
        jdbc.update("DELETE FROM task_image_staging WHERE attachment_id=?",image.getId());
        assertThat(assets.findLibraryAssetIds()).contains(owner.getId());
        assertThat(workMaintenance.request(List.of(owner.getId()),false,true)).isEqualTo(1);
        assertThat(workDeletion.preview(List.of(owner.getId()),false)).hasSize(1);
        assertThat(workInspection.inspect(owner.getId(),false).state()).isEqualTo("UNUSABLE");
    }

    @Test void maintenanceRestoresCoreFromSourceAndNeverSuggestsDeletingRecoverableWork() throws Exception {
        var original=input("第一章\n作品级恢复的独立样本");var version=save(original);
        Files.delete(body(version));
        var result=workInspection.inspect(asset.getId(),true);
        assertThat(result.state()).isEqualTo("INCOMPLETE"); // Only the absent cover remains.
        assertThat(result.cleanupEligible()).isFalse();
        assertThat(service.load(asset.getId(),version).document().content()).isEqualTo(original.doc().content());
        assertThat(Files.exists(Path.of(original.file().getRemotePath()))).isTrue();
    }

    @Test void maintenanceCleanupRechecksRecoveredSourceAfterPreview() throws Exception {
        var original=input("第一章\n预览后源文件重新出现");var version=save(original);
        Files.delete(body(version));Files.delete(Path.of(original.file().getRemotePath()));
        assertThat(workInspection.inspect(asset.getId(),true).cleanupEligible()).isTrue();
        var preview=workDeletion.preview(List.of(asset.getId()),false);
        Files.writeString(Path.of(original.file().getRemotePath()),original.doc().content());
        assertThat(workDeletion.delete(preview,true)).singleElement().satisfies(r->assertThat(r.removed()).isFalse());
        assertThat(assets.existsById(asset.getId())).isTrue();
        assertThat(service.load(asset.getId(),version).document().content()).isEqualTo(original.doc().content());
    }

    @Test void maintenanceRestoresCorruptCoreWithoutOverwritingChangedFile() throws Exception {
        var original=input("第一章\n精确来源恢复受损正文");var version=save(original);var old=body(version);
        Files.writeString(old,"这不是已登记的正文");
        assertThat(workInspection.inspect(asset.getId(),true).state()).isEqualTo("INCOMPLETE");
        assertThat(service.load(asset.getId(),version).document().content()).isEqualTo(original.doc().content());
        assertThat(body(version)).isNotEqualTo(old);
        assertThat(Files.readString(old)).isEqualTo("这不是已登记的正文");
    }

    @Test void maintenanceChangedSourceIsNotRecoverableButIsNeverDeletedWithTheWork() throws Exception {
        var original=input("第一章\n这版正文已经没有了");var version=save(original);
        Files.delete(body(version));Path source=Path.of(original.file().getRemotePath());Files.writeString(source,"另一个文件的内容");
        assertThat(workInspection.inspect(asset.getId(),true).cleanupEligible()).isTrue();
        assertThat(workDeletion.delete(workDeletion.preview(List.of(asset.getId()),false),true)).singleElement().satisfies(r->assertThat(r.removed()).isTrue());
        assertThat(Files.readString(source)).isEqualTo("另一个文件的内容");
    }

    @Test void maintenanceManualDeletionDoesNotBlockOnOfflineStorage() throws Exception {
        var version=save(input("第一章\n离线存储由用户决定删除"));
        var file=files.findById(versions.findById(version).orElseThrow().getDocumentFileId()).orElseThrow();
        UUID nodeId=file.getStorageNodeId();
        jdbc.update("UPDATE storage_nodes SET is_maintaining=true WHERE id=?",nodeId);
        try {
            assertThat(workInspection.inspect(asset.getId(),true).cleanupEligible()).isFalse();
            var preview=workDeletion.preview(List.of(asset.getId()),false);
            assertThat(workDeletion.delete(preview,false)).singleElement().satisfies(r->assertThat(r.removed()).as(r.message()).isTrue());
            assertThat(assets.existsById(asset.getId())).isFalse();
        } finally {jdbc.update("UPDATE storage_nodes SET is_maintaining=false WHERE id=?",nodeId);}
    }

    @Test void maintenanceOnlyDeadCoreCanBeCleanedAndAnotherEditionKeepsWorkUsable() throws Exception {
        var first=input("第一章\n第一版丢失");var firstId=save(first);
        var second=input("第一章\n第二版还在");save(second);
        Files.delete(body(firstId));Files.delete(Path.of(first.file().getRemotePath()));
        var result=workInspection.inspect(asset.getId(),true);
        assertThat(result.state()).isEqualTo("INCOMPLETE");assertThat(result.cleanupEligible()).isFalse();
    }

    @Test void maintenanceQueueMergesRequestsAndReadDoesNotScanFiles() throws Exception {
        var version=save(input("第一章\n队列的独立样本"));
        workMaintenance.request(List.of(asset.getId()),false,true);
        workMaintenance.request(List.of(asset.getId()),false,true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_maintenance WHERE asset_id=?",Integer.class,asset.getId())).isEqualTo(1);
        jdbc.update("UPDATE work_maintenance SET state='NORMAL',requested=false,checked_at=CURRENT_TIMESTAMP WHERE asset_id=?",asset.getId());
        Files.delete(body(version));
        assertThat(workMaintenance.list("",0,100).items()).noneMatch(r->r.assetId().equals(asset.getId()));
        assertThat(jdbc.queryForObject("SELECT state FROM work_maintenance WHERE asset_id=?",String.class,asset.getId())).isEqualTo("NORMAL");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/works/maintenance").param("size","100"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items").isArray());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/works/maintenance/request")
                .contentType("application/json").content("{\"ids\":[],\"all\":false,\"repair\":true}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        // A real background claim, not a page read, changes the cached result.
        jdbc.update("UPDATE work_maintenance SET next_check_at=CURRENT_TIMESTAMP-interval '100 days' WHERE asset_id=?",asset.getId());
        var claim=workMaintenance.claim();assertThat(claim.assetId()).isEqualTo(asset.getId());
        workMaintenance.finish(claim,workInspection.inspect(asset.getId(),claim.repair()));
        assertThat(workMaintenance.list("",0,100).items()).anyMatch(r->r.assetId().equals(asset.getId())&&r.state().equals("INCOMPLETE"));
        workMaintenance.request(List.of(asset.getId()),false,true);
        var second=workMaintenance.claim();assertThat(second.assetId()).isEqualTo(asset.getId());
        workMaintenance.request(List.of(asset.getId()),false,true); // New request while a check is active.
        workMaintenance.finish(second,new WorkHealthPolicy.Outcome("INCOMPLETE","still pending",false));
        assertThat(jdbc.queryForObject("SELECT requested FROM work_maintenance WHERE asset_id=?",Boolean.class,asset.getId())).isTrue();
        var third=workMaintenance.claim();assertThat(third.assetId()).isEqualTo(asset.getId());assertThat(third.repair()).isTrue();
        workMaintenance.finish(third,new WorkHealthPolicy.Outcome("INCOMPLETE","latest result",false));
        workMaintenance.finish(second,new WorkHealthPolicy.Outcome("UNUSABLE","stale result",true));
        assertThat(jdbc.queryForObject("SELECT message FROM work_maintenance WHERE asset_id=?",String.class,asset.getId())).isEqualTo("latest result");
    }

    @Test void maintenanceConfirmsDeadCoreDeletionWithoutTouchingOtherWorks() throws Exception {
        var original=input("第一章\n来源与正文都不存在");var version=save(original);
        Files.delete(body(version));Files.delete(Path.of(original.file().getRemotePath()));
        var preview=workDeletion.preview(List.of(asset.getId()),false);
        assertThat(workDeletion.delete(preview,true)).singleElement().satisfies(r->assertThat(r.removed()).as(r.message()).isTrue());
        assertThat(assets.existsById(asset.getId())).isFalse();
    }

    @Test void maintenanceRedownloadsExactAdoptedCoverAndRejectsChangedRemoteBytes() throws Exception {
        var version=save(input("第一章\n封面恢复验收"));
        var image=new java.awt.image.BufferedImage(4,6,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var output=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",output);
        var bytes=new java.util.concurrent.atomic.AtomicReference<>(output.toByteArray());
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/cover",exchange->{var data=bytes.get();exchange.sendResponseHeaders(200,data.length);try(var stream=exchange.getResponseBody()){stream.write(data);}});
        server.start();
        try {
            String url="http://127.0.0.1:"+server.getAddress().getPort()+"/cover?private-token=test-value";
            var candidate=adopted("封面恢复验收");candidate.getAssetDraft().setCoverUrlDirect(url);
            metadataAdoption.adopt(asset.getId(),version,versions.findById(version).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.CORRECT,null,candidate);
            UUID cover=versions.findById(version).orElseThrow().getCoverAttachmentId();
            var record=attachments.findById(cover).orElseThrow();Path path=Path.of(record.getRelativePath());
            assertThat(recoverySources.source(cover,record.getContentHash())).get().extracting(MediaSourceReference::getReference).isEqualTo(url);
            assertThat(jdbc.queryForObject("SELECT resource_state FROM asset_attachments WHERE id=?",String.class,cover)).isEqualTo("AVAILABLE");
            byte[] encrypted=jdbc.queryForObject("SELECT ciphertext FROM attachment_recovery_sources WHERE attachment_id=?",byte[].class,cover);
            assertThat(new String(encrypted,java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("private-token");
            Files.delete(path);
            assertThat(workInspection.inspect(asset.getId(),true).state()).isEqualTo("NORMAL");
            assertThat(Files.readAllBytes(path)).isEqualTo(bytes.get());
            Files.delete(path);image.setRGB(0,0,0xffffff);output.reset();javax.imageio.ImageIO.write(image,"png",output);bytes.set(output.toByteArray());
            assertThat(workInspection.inspect(asset.getId(),true).state()).isEqualTo("INCOMPLETE");
            assertThat(Files.exists(path)).isFalse();assertThat(assets.existsById(asset.getId())).isTrue();
        } finally {server.stop(0);}
    }

    @Test void maintenanceRegeneratesMissingGeneratedCoverAndWaitsForRealCompletion() throws Exception {
        var task=generatedCoverFixture();UUID owner=task.getAssetId();
        UUID old=versions.findById(task.getContentVersionId()).orElseThrow().getCoverAttachmentId();
        Files.delete(Path.of(attachments.findById(old).orElseThrow().getRelativePath()));
        var queued=workInspection.inspect(owner,true);
        assertThat(queued.cleanupEligible()).isFalse();assertThat(queued.pending()).isTrue();
        WorkHealthPolicy.Outcome result=queued;
        for(int i=0;i<100&&!"NORMAL".equals(result.state());i++){Thread.sleep(100);result=workInspection.inspect(owner,false);}
        assertThat(result.state()).as(result.message()).isEqualTo("NORMAL");
        UUID replacement=versions.findById(task.getContentVersionId()).orElseThrow().getCoverAttachmentId();
        assertThat(replacement).isNotEqualTo(old);
        assertThat(Files.exists(Path.of(attachments.findById(replacement).orElseThrow().getRelativePath()))).isTrue();
    }
    @Autowired com.unifiedmedia.cms.product.BookContentSaveStage fixedContentSave;

    @Test void fullReprocessingReusedBodyCommitsPendingMetadataAndHonorsCurrentLocks() throws Exception {
        var original=input("第一章\n同正文重处理资料落库回归");
        UUID versionId=service.store(asset.getId(),original.file(),original.doc(),original.catalog(),
                ResolvedMetadata.of(Map.of("title",FieldValue.of("原书名",Confidence.HIGH))));
        var task=taskForAsset();
        var draft=readTaskDraft(task);
        draft.asset().setSummaryDirect("本次联网核实的新简介");
        draft.asset().setTitleDirect("过时的标题提案");
        draft.book().setPublisherDirect("新出版社");
        reviews.saveAndFlush(MediaReview.builder().assetId(asset.getId()).author("评论者").content("已有评论").sourcePlatform("fixture").build());
        draft.asset().getPendingReviews().add(Map.of("author","评论者","content","已有评论","sourcePlatform","fixture"));
        commitTaskDraft(task,draft);
        // A human edit arrives after extraction: registration must reread the live lock.
        new TransactionTemplate(manager).executeWithoutResult(tx->{
            var version=versions.findById(versionId).orElseThrow();
            version.setTitleOverride("人工锁定书名");version.getLockedFields().add("title");versions.saveAndFlush(version);
        });
        var result=fixedContentSave.execute(new com.unifiedmedia.cms.product.BookContentSaveStage.Input(
                task.getId(),task.getRunId(),asset.getId(),original.file(),original.doc(),original.catalog(),
                ResolvedMetadata.of(Map.of("title",FieldValue.of("原书名",Confidence.HIGH)))),()->{});
        assertThat(result.versionId()).isEqualTo(versionId);
        assertThat(result.registered().asset().getTitle()).isEqualTo("人工锁定书名");
        assertThat(result.registered().asset().getSummary()).isEqualTo("本次联网核实的新简介");
        assertThat(result.registered().detail().getPublisher()).isEqualTo("新出版社");
        assertThat(tasks.findById(task.getId()).orElseThrow().getWorkingMetadata()).isNull();
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(1);
        assertThat(reviews.findByAssetIdOrderByCreatedAtDesc(asset.getId())).hasSize(1);
    }

    @Test void fixedContentSaveReplaysSameVersionAndReturnsCurrentManualValues() throws Exception {
        var original = input("第一章\n固定流程保存的自有测试正文");
        var task = taskForAsset();
        var command = new com.unifiedmedia.cms.product.BookContentSaveStage.Input(task.getId(), task.getRunId(), asset.getId(),
                original.file(), original.doc(), original.catalog(), ResolvedMetadata.of(Map.of("title", FieldValue.of("初始标题", Confidence.HIGH))));
        var first = fixedContentSave.execute(command, () -> {});
        var version = versions.findById(first.versionId()).orElseThrow();
        service.updateVersionMetadata(first.assetId(), first.versionId(), new BookContentService.VersionMetadataUpdate(
                version.getRowVersion(), "人工修改后的标题", "人工简介", version.getCoverAttachmentId()));
        var replay = fixedContentSave.execute(command, () -> {});
        assertThat(replay.versionId()).isEqualTo(first.versionId());
        assertThat(replay.registered().metadata().title()).isEqualTo("人工修改后的标题");
        assertThat(service.load(replay.assetId(), replay.versionId()).document().content()).isEqualTo(original.doc().content());
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(replay.assetId())).hasSize(1);
    }

    @Test void fixedContentSaveHonorsDatabaseCancellationWithoutWritingVersion() throws Exception {
        var original = input("第一章\n取消后不能保存"); var task = taskForAsset();
        jdbc.update("UPDATE pipeline_runs SET status='CANCELLING' WHERE id=?", task.getRunId());
        var command = new com.unifiedmedia.cms.product.BookContentSaveStage.Input(task.getId(), task.getRunId(), asset.getId(),
                original.file(), original.doc(), original.catalog(), ResolvedMetadata.of(Map.of()));
        assertThatThrownBy(() -> fixedContentSave.execute(command, () -> {}))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.run.PipelineCancellationException.class);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).isEmpty();
    }

    @Test void taskResultObservationsSurviveWorkEditsAndDeletion() throws Exception {
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,
                        "requiredFields",List.of("summary","tags","categories"))));
        Path file=Files.writeString(ROOT.resolve("《结果快照验收》隔离作者.txt"),"第一章\n独立样本正文，结果记录不应跟随作品修改。\n");
        byte[] original=Files.readAllBytes(file);
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("结果快照验收",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),file.toString()),Map.of()));
        jobService.executeRun(submitted.runId());
        assertThat(jdbc.queryForObject("SELECT graph_definition IS NULL AND book_request IS NOT NULL FROM pipeline_jobs WHERE id=?",
                Boolean.class,submitted.jobId())).isTrue();
        assertThat(jdbc.queryForObject("SELECT graph_definition_snapshot IS NULL AND compiled_plan_snapshot IS NULL AND book_plan IS NOT NULL FROM pipeline_runs WHERE id=?",
                Boolean.class,submitted.runId())).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE run_id=?",Long.class,submitted.runId())).isZero();
        assertThat(internetRunService.getRun(submitted.runId())).isNotNull();
        var task=tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
        assertThat(task.getStatus()).as(task.getErrorMessage()).isEqualTo("SUCCESS");
        var snapshot=task.getResultSummary();
        assertThat(snapshot).containsEntry("authors",List.of("隔离作者")).containsEntry("format","TXT")
                .containsEntry("savedContentVersionId",task.getContentVersionId().toString());
        assertThat(snapshot.get("title").toString()).contains("结果快照验收");
        jdbc.update("UPDATE assets SET title=? WHERE id=?","之后修改的作品名",task.getAssetId());
        assertThat(tasks.findById(task.getId()).orElseThrow().getResultSummary()).isEqualTo(snapshot);
        assetService.deleteAsset(task.getAssetId());
        var deleted=tasks.findById(task.getId()).orElseThrow();
        assertThat(deleted.getAssetId()).isNull();assertThat(deleted.getResultSummary()).isEqualTo(snapshot);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/pipeline/tasks/"+task.getId()+"/detail"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.task.resultSummary.authors[0]").value("隔离作者"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.task.resultSnapshots").doesNotExist());
        assertThat(Files.readAllBytes(file)).isEqualTo(original);
    }
    @Autowired com.unifiedmedia.cms.service.RecordDeletionService recordDeletion;
    @Autowired com.unifiedmedia.cms.service.RecordReprocessingService recordReprocessing;
    @Autowired com.unifiedmedia.cms.product.OrganizerDirectoryWatchService watches;
    @Autowired com.unifiedmedia.cms.product.OrganizerBatchSubmissionService automaticBatches;
    @Autowired com.unifiedmedia.cms.product.OrganizerDirectoryEvents directoryEvents;
    @Autowired com.unifiedmedia.cms.plugin.WebSearchProviderRegistry internetProviders;
    @Autowired com.unifiedmedia.cms.plugin.WebSearchSettingsService internetKeys;
    @Autowired com.unifiedmedia.cms.plugin.InternetMetadataSettingsService internetSettings;
    @Autowired com.unifiedmedia.cms.product.InternetMetadataReviewService internetReviews;
    @Autowired com.unifiedmedia.cms.pipeline.run.PipelineRunService internetRunService;
    @Autowired com.unifiedmedia.cms.product.BookTaskResumption internetLifecycle;
    @org.springframework.boot.test.web.server.LocalServerPort int internetBrowserPort;
    @Autowired com.unifiedmedia.cms.plugin.NodeDefaultSettingsService analysisDefaults;
    @Autowired com.unifiedmedia.cms.ai.AiMetadataMemoService analysisMemo;
    @Autowired com.unifiedmedia.cms.ai.AiCatalogService analysisCatalog;
    @Autowired com.unifiedmedia.cms.product.SourceFileOperations sourceOperations;
    @Autowired com.unifiedmedia.cms.product.OrganizerInternetService organizerInternet;
    @Autowired com.unifiedmedia.cms.plugin.SearchProviderRegistry metadataProviders;

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_METADATA_SELECTION_BROWSER",matches="1")
    void metadataSelectionActualBrowserFreezesChoicesWithoutRepeatedRequests()throws Exception{
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var oldProviders=List.copyOf(metadataProviders.getAllProviders());
        var regularCalls=new java.util.concurrent.atomic.AtomicInteger();var webCalls=new java.util.concurrent.atomic.AtomicInteger();var aiCalls=new java.util.concurrent.atomic.AtomicInteger();
        var source=new com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider(){
            public String getSource(){return "fixture-catalog";}public String getLabel(){return "隔离图书目录";}
            public Set<String> getSupportedMediaTypes(){return Set.of("BOOK");}public List<SearchFieldDef> getSearchFields(){return List.of();}
            public List<ScraperSearchResult> search(ScraperSearchRequest query){regularCalls.incrementAndGet();var results=new ArrayList<ScraperSearchResult>();
                for(int i=0;i<2;i++){var a=new AssetDraft();a.setTitle(query.getTitle());a.setMediaType("BOOK");a.setPublishYear(2024);a.addCreator(CreatorRole.AUTHOR,i==0?"候选作者甲":"候选作者乙");a.setSummary("这是隔离目录提供的候选简介，用于确认列表展示和采用链路。");results.add(new ScraperSearchResult(getSource(),"entry-"+i,"https://example.org/book/"+i,a,new BookDetailDraft(),Map.of()));}return results;}
        };
        metadataProviders.replaceAll(List.of(source));
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            aiCalls.incrementAndGet();String request=new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);boolean failure=request.contains("失败测试");
            String evidence="互联网选定书 网页作者 这是一段来自公开网页的测试简介。";
            String content=mapper.writeValueAsString(Map.of("candidates",List.of(Map.of("fields",List.of(
                Map.of("name","title","value","互联网选定书","evidence",List.of(Map.of("sourceId","s1","quote",evidence))),
                Map.of("name","author","value","网页作者","evidence",List.of(Map.of("sourceId","s1","quote",evidence))),
                Map.of("name","summary","value","这是一段来自公开网页的测试简介。","evidence",List.of(Map.of("sourceId","s1","quote",evidence))))))));
            byte[] response=failure?"{\"error\":{\"message\":\"isolated billing\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8):mapper.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",content),"finish_reason","stop"))));
            exchange.getResponseHeaders().add("Content-Type","application/json");exchange.sendResponseHeaders(failure?402:200,response.length);exchange.getResponseBody().write(response);exchange.close();
        });server.start();Process browser=null;
        try{
            var web=new com.unifiedmedia.cms.pipeline.spi.WebSearchProvider(){
                public String id(){return "selection-web";}public List<String> engines(){return List.of("fixture");}public boolean supportsConnectionCheck(){return true;}public AccountInfo checkConnection(byte[] key){return null;}
                public List<Result> search(Query query,byte[] key){webCalls.incrementAndGet();int end=query.text().indexOf('"',1);String title=end>1?query.text().substring(1,end):"互联网选定书";return List.of(new Result(title,"https://example.org/selection",title+" 网页作者 这是一段来自公开网页的测试简介。",List.of()));}
            };internetProviders.replaceAll(List.of(web));
            var key=new com.unifiedmedia.cms.security.resolve.SecretFieldUpdate(com.unifiedmedia.cms.security.resolve.SecretUpdateAction.REPLACE,"isolated-selection-key");
            var checked=internetKeys.check(web.id(),new com.unifiedmedia.cms.plugin.WebSearchSettingsService.CheckRequest(key));
            internetKeys.save(web.id(),new com.unifiedmedia.cms.plugin.WebSearchSettingsService.Update("fixture",10,key,checked.verificationToken()));
            UUID connection=UUID.randomUUID(),model=UUID.randomUUID();
            jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url) VALUES (?,?,'openai',?)",connection,"隔离资料模型","http://127.0.0.1:"+server.getAddress().getPort()+"/v1");
            jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name,context_window,max_output_tokens) VALUES (?,?,'selection','隔离资料模型',1000000,128000)",model,connection);
            internetSettings.save(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Configuration(internetSettings.configuration().revision(),model,com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Mode.SEQUENTIAL,List.of(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Choice(web.id(),true))));
            productService.saveOrganizerSettings(Map.of("capabilities",Map.of("metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",false),"retries",0,"exhausted","continue","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
            var settingsBefore=productService.organizerSettings();var internetBefore=internetSettings.configuration();
            Path directory=Files.createDirectory(ROOT.resolve("selection-browser")).toRealPath();
            for(String name:List.of("《原始书名》原始作者.txt","联网输入.txt","失败输入.txt"))Files.writeString(directory.resolve(name),"第一章\n隔离选择资料流程正文："+name);
            var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
            var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.metadata-selection-real.config.ts").directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-metadata-selection-browser.log").toFile());
            command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
            command.environment().put("CMS_METADATA_DIRECTORY",directory.toString());command.environment().put("CMS_METADATA_STORAGE",sourceNode.getName());command.environment().put("CMS_METADATA_NODE",sourceNode.getId().toString());
            browser=command.start();assertThat(browser.waitFor(150,java.util.concurrent.TimeUnit.SECONDS)).as("isolated browser completed").isTrue();assertThat(browser.exitValue()).isZero();
            assertThat(regularCalls.get()).isEqualTo(3);assertThat(webCalls.get()).isEqualTo(2);assertThat(aiCalls.get()).isEqualTo(2);
            assertThat(productService.organizerSettings()).isEqualTo(settingsBefore);assertThat(internetSettings.configuration()).isEqualTo(internetBefore);
            var tickets=jdbc.queryForList("SELECT id,source_path FROM organizer_metadata_choices WHERE storage_node_id=?",sourceNode.getId());assertThat(tickets).hasSize(5);
            // Create deterministic failure fixtures after submission has frozen the choice.
            // Only this test's files are temporarily moved; actual retry must be clicked in the browser.
            var retryChoices=new LinkedHashMap<String,Map<String,Object>>();
            jdbc.queryForList("SELECT id,source_path,metadata::text FROM organizer_metadata_choices WHERE storage_node_id=? AND (metadata->>'externalId'='entry-1' OR metadata->>'source'='internet')",sourceNode.getId())
                    .forEach(row->retryChoices.put(row.get("source_path").toString(),row));
            assertThat(retryChoices).hasSize(2);
            var retryCases=new ArrayList<Map<String,Object>>();
            for(var row:retryChoices.values()){
                Path original=Path.of(row.get("source_path").toString()),held=original.resolveSibling(original.getFileName()+".retry-held");
                // Different owned content avoids the valid duplicate-content fast path;
                // this scenario must actually run the frozen SelectedMetadataNode again.
                Files.writeString(original,"\n重试边界独立正文 "+retryCases.size(),StandardOpenOption.APPEND);
                String bytes=Files.readString(original);
                var chosen=mapper.readValue(row.get("metadata").toString(),com.unifiedmedia.cms.product.SelectedMetadata.class);
                var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("隔离选定资料重试-"+retryCases.size(),
                        new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),directory.toString()),Map.of(),Map.of(),List.of(original.toString()),Map.of(),null,(UUID)row.get("id")));
                Files.move(original,held);
                try{jobService.executeRun(submitted.runId());}finally{Files.move(held,original);}
                var failed=tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
                assertThat(failed.getStatus()).isEqualTo("FAILED");assertThat(failed.getAssetId()).isNull();
                assertThat(Files.readString(original)).isEqualTo(bytes);
                retryCases.add(Map.of("taskId",failed.getId().toString(),"runId",submitted.runId().toString(),"path",original.toString(),
                        "title",chosen.fields().get("title").value(),"author",chosen.fields().get("author").value()));
            }
            jdbc.update("UPDATE organizer_metadata_choices SET expires_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE storage_node_id=?",sourceNode.getId());
            var ticket=tickets.get(0);assertThatThrownBy(()->new com.unifiedmedia.cms.product.OrganizerMetadataChoices(null,null,jdbc,mapper).resolve((UUID)ticket.get("id"),sourceNode.getId(),ticket.get("source_path").toString())).hasMessageContaining("过期");
            command.environment().put("CMS_METADATA_RETRY_CASES",mapper.writeValueAsString(retryCases));
            command.redirectOutput(Path.of("/tmp/cms-metadata-retry-browser.log").toFile());
            browser=command.start();assertThat(browser.waitFor(100,java.util.concurrent.TimeUnit.SECONDS)).as("retry browser completed").isTrue();assertThat(browser.exitValue()).isZero();
            assertThat(regularCalls.get()).isEqualTo(3);assertThat(webCalls.get()).isEqualTo(2);assertThat(aiCalls.get()).isEqualTo(2);
            assertThat(productService.organizerSettings()).isEqualTo(settingsBefore);assertThat(internetSettings.configuration()).isEqualTo(internetBefore);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE organization_outcome#>>'{metadata,selected}'='true'",Integer.class)).isEqualTo(4);
        }finally{if(browser!=null&&browser.isAlive()){browser.descendants().forEach(ProcessHandle::destroyForcibly);browser.destroyForcibly();}server.stop(0);metadataProviders.replaceAll(oldProviders);}
    }

    @Test void confirmedSourceDeleteHttpChecksAndExecutesWithPartialFailuresAndRejectsReadonly()throws Exception{
        var body=input("第一章\n合并提交仍保护成果。\n");var version=save(body);var stored=versions.findById(version).orElseThrow();
        Path managed=Path.of(jdbc.queryForObject("SELECT remote_path FROM asset_files WHERE id=?",String.class,stored.getDocumentFileId()));byte[] published=Files.readAllBytes(managed);
        Path directory=Files.createDirectory(ROOT.resolve("confirmed-source-delete-"+UUID.randomUUID())).toRealPath();
        Path source=Files.writeString(directory.resolve("待删除.txt"),"disposable"),keep=Files.writeString(directory.resolve("保留.txt"),"keep");
        Path alias=Files.createLink(directory.resolve("成果硬链接.txt"),managed),missing=directory.resolve("不存在.txt");
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();var client=java.net.http.HttpClient.newHttpClient();var endpoint=java.net.URI.create("http://127.0.0.1:"+internetBrowserPort+"/api/files/operations/submit");
        var request=new com.unifiedmedia.cms.product.SourceFileOperations.Request(sourceNode.getId(),directory.toString(),List.of(source.toString(),alias.toString(),missing.toString()),com.unifiedmedia.cms.product.SourceFileOperations.Action.DELETE,null);
        var response=client.send(java.net.http.HttpRequest.newBuilder(endpoint).header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(request))).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);var results=mapper.readTree(response.body()).get("items");
        assertThat(results.size()).isEqualTo(3);assertThat(results.get(0).get("completed").asBoolean()).isTrue();
        assertThat(results.get(1).get("completed").asBoolean()).isFalse();assertThat(results.get(1).get("reason").asText()).contains("受管成果");assertThat(results.get(2).get("completed").asBoolean()).isFalse();
        assertThat(Files.exists(source)).isFalse();assertThat(Files.exists(keep)).isTrue();assertThat(Files.readAllBytes(alias)).isEqualTo(published);
        request=new com.unifiedmedia.cms.product.SourceFileOperations.Request(sourceNode.getId(),directory.toString(),List.of(keep.toString(),keep.toString()),com.unifiedmedia.cms.product.SourceFileOperations.Action.DELETE,null);
        response=client.send(java.net.http.HttpRequest.newBuilder(endpoint).header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(request))).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(409);assertThat(Files.readString(keep)).isEqualTo("keep");
        jdbc.update("UPDATE storage_nodes SET is_readonly=true WHERE id=?",sourceNode.getId());
        request=new com.unifiedmedia.cms.product.SourceFileOperations.Request(sourceNode.getId(),directory.toString(),List.of(keep.toString()),com.unifiedmedia.cms.product.SourceFileOperations.Action.DELETE,null);
        response=client.send(java.net.http.HttpRequest.newBuilder(endpoint).header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(request))).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(409);assertThat(Files.exists(keep)).isTrue();assertThat(Files.readAllBytes(managed)).isEqualTo(published);
    }
    @Test void sourceFileOperationsProtectPublishedAliasesAndRejectStaleConfirmation()throws Exception{
        var body=input("第一章\n成果不应受任何原件操作影响。\n");var version=save(body);
        var stored=versions.findById(version).orElseThrow();
        Path managed=Path.of(jdbc.queryForObject("SELECT remote_path FROM asset_files WHERE id=?",String.class,stored.getDocumentFileId()));
        byte[] published=Files.readAllBytes(managed);
        Path directory=Files.createDirectory(ROOT.resolve("source-operations-"+UUID.randomUUID())).toRealPath();
        Path one=Files.writeString(directory.resolve("原件.txt"),"source one"),two=Files.writeString(directory.resolve("待删除.txt"),"source two");
        Path alias=Files.createLink(directory.resolve("成果硬链接.txt"),managed),link=Files.createSymbolicLink(directory.resolve("原件软链接.txt"),one);
        var rename=sourceOperations.preview(new com.unifiedmedia.cms.product.SourceFileOperations.Request(sourceNode.getId(),directory.toString(),List.of(one.toString()),com.unifiedmedia.cms.product.SourceFileOperations.Action.RENAME,"新名称.txt"));
        assertThat(rename.items()).allMatch(com.unifiedmedia.cms.product.SourceFileOperations.Item::allowed);
        assertThat(sourceOperations.execute(rename.token()).items()).allMatch(com.unifiedmedia.cms.product.SourceFileOperations.Outcome::completed);
        assertThat(Files.exists(one)).isFalse();assertThat(Files.readString(directory.resolve("新名称.txt"))).isEqualTo("source one");
        assertThatThrownBy(()->sourceOperations.execute(rename.token())).hasMessageContaining("失效");
        var deletion=sourceOperations.preview(new com.unifiedmedia.cms.product.SourceFileOperations.Request(sourceNode.getId(),directory.toString(),List.of(two.toString(),alias.toString(),link.toString()),com.unifiedmedia.cms.product.SourceFileOperations.Action.DELETE,null));
        assertThat(deletion.items()).extracting(com.unifiedmedia.cms.product.SourceFileOperations.Item::allowed).containsExactly(true,false,false);
        assertThat(sourceOperations.execute(deletion.token()).items()).extracting(com.unifiedmedia.cms.product.SourceFileOperations.Outcome::completed).containsExactly(true,false,false);
        assertThat(Files.exists(two)).isFalse();assertThat(Files.exists(alias)).isTrue();assertThat(Files.isSymbolicLink(link)).isTrue();
        Path changed=Files.writeString(directory.resolve("已变化.txt"),"before");
        var stale=sourceOperations.preview(new com.unifiedmedia.cms.product.SourceFileOperations.Request(sourceNode.getId(),directory.toString(),List.of(changed.toString()),com.unifiedmedia.cms.product.SourceFileOperations.Action.DELETE,null));
        Files.writeString(changed,"after changed");assertThat(sourceOperations.execute(stale.token()).items()).allMatch(item->!item.completed());assertThat(Files.readString(changed)).isEqualTo("after changed");
        var readonly=sourceOperations.preview(new com.unifiedmedia.cms.product.SourceFileOperations.Request(sourceNode.getId(),directory.toString(),List.of(changed.toString()),com.unifiedmedia.cms.product.SourceFileOperations.Action.DELETE,null));
        jdbc.update("UPDATE storage_nodes SET is_readonly=true WHERE id=?",sourceNode.getId());
        assertThat(sourceOperations.execute(readonly.token()).items()).allMatch(item->!item.completed());assertThat(Files.exists(changed)).isTrue();
        assertThat(Files.readAllBytes(managed)).isEqualTo(published);assertThat(service.load(asset.getId(),version).document().content()).contains("成果不应受");
        assertThat(versions.findById(version)).isPresent();assertThat(assets.findById(asset.getId())).isPresent();
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_SOURCE_OPERATIONS_BROWSER",matches="1")
    void sourceFileOperationsActualBrowserKeepsPublishedResults()throws Exception{
        var body=input("第一章\n浏览器操作后成果依旧能正常读取。\n");var version=save(body);
        Path managed=Path.of(jdbc.queryForObject("SELECT remote_path FROM asset_files WHERE id=?",String.class,versions.findById(version).orElseThrow().getDocumentFileId()));
        byte[] published=Files.readAllBytes(managed);
        Path directory=Files.createDirectory(ROOT.resolve("source-browser-"+UUID.randomUUID())).toRealPath();
        for(String name:List.of("原件.txt","待删除甲.txt","待删除乙.bin","保留.txt","冲突.txt"))Files.writeString(directory.resolve(name),"隔离测试文件："+name);
        Files.createLink(directory.resolve("成果硬链接.txt"),managed);
        var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
        var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=tests/configs/playwright.source-operations-real.config.ts","--grep=真实文件操作").directory(frontend.toFile())
            .redirectErrorStream(true).redirectOutput(frontend.getParent().resolve("data/acceptance-20261022/source-operations-real-browser.log").toFile());
        command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
        command.environment().put("CMS_FILES_DIRECTORY",directory.toString());command.environment().put("CMS_FILES_NODE",sourceNode.getId().toString());
        var process=command.start();try{assertThat(process.waitFor(100,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(process.exitValue()).isZero();}
        finally{if(process.isAlive()){process.descendants().forEach(child->child.destroyForcibly());process.destroyForcibly();}}
        assertThat(Files.exists(directory.resolve("原件.txt"))).isFalse();assertThat(Files.exists(directory.resolve("新名称.txt"))).isFalse();
        for(String name:List.of("待删除甲.txt","待删除乙.bin"))assertThat(Files.exists(directory.resolve(name))).isFalse();
        for(String name:List.of("保留.txt","冲突.txt","成果硬链接.txt"))assertThat(Files.exists(directory.resolve(name))).isTrue();
        assertThat(Files.readAllBytes(managed)).isEqualTo(published);assertThat(service.load(asset.getId(),version).document().content()).contains("成果依旧能正常读取");
    }

    @Test void bodyAnalysisPluginRunsThroughOrdinaryOrganizerFreezesModelAndPersistsNewClassifications()throws Exception{
        bodyAnalysisFlow(false);
    }
    @Test void explicitlySelectedBatchNeverProcessesUnselectedOrNewSiblingFiles()throws Exception{
        selectedBatchFlow(false);
    }
    @Test void organizerPublishesCleanIdentityFromEditionAnnotatedFilenamesWithoutChangingSource()throws Exception{
        int beforeMemo=jdbc.queryForObject("SELECT count(*) FROM pipeline_ai_metadata",Integer.class);
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
        Path directory=Files.createDirectory(ROOT.resolve("identity-annotations-"+UUID.randomUUID())).toRealPath();
        var samples=Map.of("《桃李不言gl》（精校版全本+番外完）作者：一盏夜灯.txt",List.of("桃李不言gl","一盏夜灯"),
                "《全本人生》作者：蓝_汐.txt",List.of("全本人生","蓝_汐"));
        String text="第一章 初见\n这里只是合成正文，提到《无关作品》也不能据此改书名。\n";
        var chosen=new ArrayList<String>();
        // Distinct bodies: identical bytes intentionally reuse the existing content identity.
        for(String name:samples.keySet())chosen.add(Files.writeString(directory.resolve(name),text+samples.get(name).get(0)).toRealPath().toString());
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("文件名身份回归",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),directory.toString()),Map.of(),Map.of(),chosen));
        jobService.executeRun(submitted.runId());
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId())).hasSize(2).allSatisfy(task->{
            assertThat(task.getStatus()).as(task.getErrorMessage()).isEqualTo("SUCCESS");
            assertThat(task.getContentVersionId()).isNotNull();
            assertThat(task.getOrganizationOutcome()).containsKeys("information","metadata","content","publication");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=?",Integer.class,task.getId())).isZero();
            var expected=samples.get(Path.of(task.getFilePath()).getFileName().toString());
            var loaded=service.load(task.getAssetId(),task.getContentVersionId());
            assertThat(loaded.metadata().fields().get("title").value()).isEqualTo(expected.get(0));
            assertThat(loaded.metadata().fields().get("author").value()).isEqualTo(expected.get(1));
            assertThat(loaded.metadata().fields().get("title").locked()).isFalse();
            assertThat(loaded.document().content()).isEqualTo(text+expected.get(0));
            // The public book projection uses shared book metadata, not the legacy asset-title shadow.
            assertThat(assetService.getAssetDetail(task.getAssetId(),task.getContentVersionId()).getAsset().getTitle()).isEqualTo(expected.get(0));
        });
        for(String name:samples.keySet())assertThat(Files.readString(directory.resolve(name))).isEqualTo(text+samples.get(name).get(0));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_ai_metadata",Integer.class)).isEqualTo(beforeMemo);
    }
    @Test void basicExtractionUsesSelectedHostModelAndPreservesOriginalInput() throws Exception {
        var calls=new java.util.concurrent.atomic.AtomicInteger();var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            calls.incrementAndGet();var request=mapper.readTree(exchange.getRequestBody());
            assertThat(request.path("model").asText()).isEqualTo("identity-fixture");
            assertThat(request.toString()).doesNotContain("BODY-PRIVATE-TAIL");
            byte[] bytes=mapper.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content","{\"author\":\"林间\"}"),"finish_reason","stop"))));
            exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });server.start();
        try{
            UUID connection=UUID.randomUUID();
            jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url,model_catalog) VALUES (?,'identity-test','openai',?,CAST(? AS jsonb))",connection,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1","{\"models\":[\"identity-fixture\"],\"modelDetails\":{\"identity-fixture\":{\"contextWindow\":8192,\"maxOutputTokens\":512}},\"fetchedAt\":\"2026-10-19T00:00:00Z\"}");
            productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
            var configuration=analysisDefaults.save("book-metadata","BookIdentityExtractorNode",Map.of("aiModel",connection+"/identity-fixture"));
            assertThat(configuration.scopes()).isEmpty();assertThat(configuration.fields()).hasSize(1);
            Path source=ROOT.resolve("《清晨来信》.txt");String body="由林间创作。\n第一章 开始\nBODY-PRIVATE-TAIL";Files.writeString(source,body);
            var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("仅规则自动整理",new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),Map.of()));
            jobService.executeRun(submitted.runId());
            var task=tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
            assertThat(task.getStatus()).as(task.getErrorMessage()).isIn("SUCCESS","WARN");
            assertThat(calls.get()).isEqualTo(1);
            var summary=assetService.getAllAssetSummaries().stream().filter(item->item.getId().equals(task.getAssetId())).findFirst().orElseThrow();
            assertThat(summary.getCreatedAt()).isEqualTo(assets.findById(task.getAssetId()).orElseThrow().getCreatedAt());
            assertThat(summary.getTitle()).isEqualTo(service.load(task.getAssetId(),task.getContentVersionId()).metadata().fields().get("title").value());
            assertThat(runs.findById(submitted.runId()).orElseThrow().getJobConfigsSnapshot()).containsKey(com.unifiedmedia.cms.ai.AiCapabilityService.RUN_SNAPSHOTS);
            assertThat(service.load(task.getAssetId(),task.getContentVersionId()).metadata().fields().get("author").value()).isEqualTo("林间");
            assertThat(Files.readString(source)).isEqualTo(body);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_ai_metadata WHERE task_id=?",Integer.class,task.getId())).isEqualTo(1);
            assertThat(((Map<?,?>)task.getOrganizationOutcome().get("information")).get("assistanceFailed")).isEqualTo(false);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=?",Integer.class,task.getId())).isZero();
        }finally{server.stop(0);analysisDefaults.save("book-metadata","BookIdentityExtractorNode",Map.of());}
    }
    @Test void missingAiModelStillPublishesRuleMetadataAndOriginalContent()throws Exception{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
        try{
            UUID connection=UUID.randomUUID();
            jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url,model_catalog) VALUES (?,'disappearing-model','openai','http://127.0.0.1:1/v1',CAST(? AS jsonb))",connection,"{\"models\":[\"missing-model\"]}");
            analysisDefaults.save("book-metadata","BookIdentityExtractorNode",Map.of("aiModel",connection+"/missing-model"));
            // Simulate a lost service in this isolated DB; normal deletion is guarded by bindings.
            jdbc.update("DELETE FROM ai_plugin_model_bindings WHERE model_id IN (SELECT id FROM ai_models WHERE service_id=?)",connection);
            jdbc.update("DELETE FROM ai_service_connections WHERE id=?",connection);
            Path source=ROOT.resolve("《无模型也能处理》.txt");String body="未有规范署名。\n第一章\n原始正文保留。";Files.writeString(source,body);
            var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("模型不可用兜底",new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),Map.of()));
            jobService.executeRun(submitted.runId());
            var task=tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
            assertThat(task.getStatus()).as(task.getErrorMessage()).isIn("SUCCESS","WARN");
            assertThat(task.getAssetId()).isNotNull();assertThat(task.getContentVersionId()).isNotNull();
            assertThat(service.load(task.getAssetId(),task.getContentVersionId()).metadata().fields().get("title").value()).asString().contains("无模型也能处理");
            assertThat(Files.readString(source)).isEqualTo(body);
            assertThat(runs.findById(submitted.runId()).orElseThrow().getJobConfigsSnapshot()).doesNotContainKey(com.unifiedmedia.cms.ai.AiCapabilityService.RUN_SNAPSHOTS);
            assertThat(task.getOrganizationOutcome()).containsKey("information");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=?",Integer.class,task.getId())).isZero();
        }finally{analysisDefaults.save("book-metadata","BookIdentityExtractorNode",Map.of());}
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"402,BILLING","401,AUTHENTICATION","429,RATE_LIMITED","503,UNAVAILABLE","-1,CONNECTION","-2,TIMEOUT"})
    void optionalIdentityAiFailuresPublishNormallyAndKeepVisibleOutcome(int status,String code)throws Exception{
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var executor=java.util.concurrent.Executors.newCachedThreadPool();server.setExecutor(executor);
        server.createContext("/v1/chat/completions",exchange->{
            calls.incrementAndGet();exchange.getRequestBody().readAllBytes();
            try{
                if(status==-2)Thread.sleep(7000);
                byte[] raw="private-fixture-upstream-body".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status>0?status:503,raw.length);exchange.getResponseBody().write(raw);
            }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}catch(java.io.IOException closed){}finally{exchange.close();}
        });server.start();int port=server.getAddress().getPort();if(status==-1)server.stop(0);
        try{
            UUID connection=UUID.randomUUID();
            jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url,model_catalog) VALUES (?,'identity-failure-fixture','openai',?,CAST(? AS jsonb))",connection,"http://127.0.0.1:"+port+"/v1","{\"models\":[\"identity-failure\"],\"modelDetails\":{\"identity-failure\":{\"contextWindow\":8192,\"maxOutputTokens\":512}}}");
            productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
            analysisDefaults.save("book-metadata","BookIdentityExtractorNode",Map.of("aiModel",connection+"/identity-failure"));
            jdbc.update("UPDATE ai_models SET timeout_seconds=5 WHERE service_id=?",connection);
            Path source=ROOT.resolve("《辅助故障仍可整理"+status+"》.txt");String body="由林间创作。\n第一章\nPRIVATE-BODY-NOT-SENT";Files.writeString(source,body);
            var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("辅助故障保留原流程"+status,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),Map.of()));
            jobService.executeRun(submitted.runId());
            var task=tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
            assertThat(task.getStatus()).as(task.getErrorMessage()).isEqualTo("WARN");
            assertThat(task.getAssetId()).isNotNull();assertThat(task.getContentVersionId()).isNotNull();
            var loaded=service.load(task.getAssetId(),task.getContentVersionId());
            assertThat(loaded.metadata().fields().get("title").value()).asString().contains("辅助故障仍可整理");
            assertThat(loaded.document().content()).isEqualTo(body);assertThat(Files.readString(source)).isEqualTo(body);
            assertThat(calls.get()).isEqualTo(status==-1?0:1);
            assertThat(((Map<?,?>)task.getOrganizationOutcome().get("information")).get("assistanceFailed")).isEqualTo(true);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=?",Integer.class,task.getId())).isZero();
            var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/pipeline/tasks/"+task.getId()))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(response).contains("\"assistanceFailed\":true","\"status\":\"WARN\"").doesNotContain("private-fixture-upstream-body","PRIVATE-BODY-NOT-SENT");
            if(status==402&&"1".equals(System.getenv("CMS_AI_ASSISTANCE_BROWSER"))){
                var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
                var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.ai-assistance-real.config.ts").directory(frontend.toFile())
                    .redirectErrorStream(true).redirectOutput(frontend.getParent().resolve("data/acceptance-20261020/ai-assistance-real-browser.log").toFile());
                command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
                command.environment().put("CMS_AI_ASSISTANCE_TASK",task.getId().toString());
                var process=command.start();try{assertThat(process.waitFor(55,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(process.exitValue()).isZero();}
                finally{if(process.isAlive()){process.descendants().forEach(child->child.destroyForcibly());process.destroyForcibly();}}
                assertThat(calls.get()).isEqualTo(1);
            }
        }finally{if(status!=-1)server.stop(0);executor.shutdownNow();analysisDefaults.save("book-metadata","BookIdentityExtractorNode",Map.of());}
    }
    @Test void missingSelectedFileFailsOnlyItsOwnTaskWithoutScanningSibling()throws Exception{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
        Path directory=Files.createDirectory(ROOT.resolve("selected-missing-"+UUID.randomUUID())).toRealPath();
        Path chosen=Files.writeString(directory.resolve("《选后移动》隔离作者.txt"),"第一章\n只处理明确选择。\n");
        Path sibling=Files.writeString(directory.resolve("《不能误入》隔离作者.txt"),"第一章\n不允许处理。\n");
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("选择后原件移动",
            new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),directory.toString()),Map.of(),Map.of(),List.of(chosen.toString())));
        Files.move(chosen,directory.resolve("moved.txt"));
        jobService.executeRun(submitted.runId());
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId())).singleElement().satisfies(task->{
            assertThat(task.getStatus()).isEqualTo("FAILED");assertThat(task.getFilePath()).contains("选后移动");assertThat(task.getContentVersionId()).isNull();
        });
        assertThat(Files.readString(sibling)).isEqualTo("第一章\n不允许处理。\n");
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_INTERNET_PLAN_BROWSER",matches="1")
    void singleRunInternetPlanActualBrowserPreservesFrozenConnectionsThroughReview() throws Exception {
        singleRunInternetPlanBrowserFlow(false);
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_INTERNET_PLAN_BROWSER",matches="1")
    void singleRunInternetBillingFailureActualBrowserContinuesWithoutRetryAndKeepsVisibleReason() throws Exception {
        singleRunInternetPlanBrowserFlow(true);
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_INTERNET_PLAN_BROWSER",matches="1")
    void singleRunInternetOutputLimitActualBrowserUses32kAndShowsSafeDiagnostics() throws Exception {
        singleRunInternetPlanBrowserFlow("OUTPUT_LIMIT");
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_INTERNET_PLAN_BROWSER",matches="1")
    void singleRunInternetCancellationActualBrowserKeepsCancellationInsteadOfFailure()throws Exception{
        singleRunInternetPlanBrowserFlow("CANCELLED");
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_INTERNET_PLAN_BROWSER",matches="1")
    void singleRunInternetSearchCancellationActualBrowserStopsBeforeSecondSearchOrAi()throws Exception{
        singleRunInternetPlanBrowserFlow("SEARCH_CANCELLED");
    }
    void singleRunInternetPlanBrowserFlow(boolean billingFailure) throws Exception {
        singleRunInternetPlanBrowserFlow(billingFailure?"BILLING":null);
    }
    void singleRunInternetPlanBrowserFlow(String failureCode) throws Exception {
        boolean searchCancelled="SEARCH_CANCELLED".equals(failureCode),billingFailure="BILLING".equals(failureCode),truncated="OUTPUT_LIMIT".equals(failureCode),cancelled="CANCELLED".equals(failureCode)||searchCancelled,failed=failureCode!=null;
        String serviceName=(truncated?"截断隔离模型":billingFailure?"计费隔离模型":"浏览器隔离模型")+"-"+UUID.randomUUID().toString().substring(0,8);
        var originalProviders=internetProviders.ids().stream().map(internetProviders::require).toList();
        var originalConfiguration=internetSettings.configuration();
        var searches=new java.util.concurrent.ConcurrentHashMap<String,java.util.concurrent.atomic.AtomicInteger>();
        var modelsUsed=new java.util.concurrent.ConcurrentLinkedQueue<String>();
        var budgetsUsed=new java.util.concurrent.ConcurrentLinkedQueue<Integer>();
        var entered=new java.util.concurrent.CountDownLatch(1);var reply=new java.util.concurrent.CountDownLatch(1);
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        String title=searchCancelled?"单次搜索取消测试":cancelled?"单次模型取消测试":truncated?"单次配置截断测试":billingFailure?"单次配置计费测试":"单次配置冻结测试",author="隔离作者",evidence=title+" "+author+" 冻结简介 另一简介";
        var candidates=new ArrayList<Map<String,Object>>();
        for(String summary:List.of("冻结简介","另一简介")) {
            var fields=new ArrayList<Map<String,Object>>();
            for(var field:Map.of("title",title,"author",author,"summary",summary).entrySet())
                fields.add(Map.of("name",field.getKey(),"value",field.getValue(),"evidence",List.of(Map.of("sourceId","s1","quote",evidence))));
            candidates.add(Map.of("fields",fields));
        }
        String extracted=mapper.writeValueAsString(Map.of("candidates",candidates));
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            var sent=mapper.readTree(exchange.getRequestBody());modelsUsed.add(sent.path("model").asText());budgetsUsed.add(sent.path("max_tokens").intValue());entered.countDown();
            try {
                if(!reply.await(45,java.util.concurrent.TimeUnit.SECONDS))throw new java.io.IOException("Fixture release timed out");
                byte[] bytes=billingFailure?"{\"error\":{\"message\":\"fixture billing response must stay private\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8)
                        :truncated?mapper.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content","{\"candidates\":[","reasoning_content","fixture private reasoning must stay private"),"finish_reason","length")),"usage",Map.of("completion_tokens",32768)))
                        :mapper.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",extracted),"finish_reason","stop"))));
                exchange.sendResponseHeaders(billingFailure?402:200,bytes.length);exchange.getResponseBody().write(bytes);
            } catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}
            finally {exchange.close();}
        });
        server.createContext("/search",exchange->{entered.countDown();try{
            if(!reply.await(45,java.util.concurrent.TimeUnit.SECONDS))throw new java.io.IOException("Fixture search release timed out");
            byte[] bytes="{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}finally{exchange.close();}});
        server.createContext("/book",exchange->{
            byte[] bytes=("<html><head><title>"+title+" - "+author+"</title><meta property=\"og:title\" content=\""+title+"\"><meta name=author content=\""+author+"\"></head><body><h1>"+title+"</h1><p>作者："+author+"</p><div id=intro>冻结简介</div></body></html>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","text/html; charset=utf-8");exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });
        server.start();
        Process browser=null;
        try {
            var providers=new ArrayList<com.unifiedmedia.cms.pipeline.spi.WebSearchProvider>();
            for(String id:List.of("fixture-once-a","fixture-once-b")) {
                searches.put(id,new java.util.concurrent.atomic.AtomicInteger());
                providers.add(new com.unifiedmedia.cms.pipeline.spi.WebSearchProvider(){
                    public String id(){return id;}public List<String> engines(){return List.of("fixture");}
                    public boolean supportsConnectionCheck(){return true;}public AccountInfo checkConnection(byte[] key){return null;}
                    public List<Result> search(Query query,byte[] key){searches.get(id).incrementAndGet();
                        if(searchCancelled&&id.equals("fixture-once-b"))com.unifiedmedia.cms.pipeline.spi.WebSearchHttp.transport().get(java.net.URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/search"),Map.of());
                        return List.of(new Result(title,"http://127.0.0.1:"+server.getAddress().getPort()+"/book",evidence,List.of()));}
                });
            }
            internetProviders.replaceAll(providers);
            for(var provider:providers) {
                var key=new com.unifiedmedia.cms.security.resolve.SecretFieldUpdate(com.unifiedmedia.cms.security.resolve.SecretUpdateAction.REPLACE,"fixture-frozen-key");
                var checked=internetKeys.check(provider.id(),new com.unifiedmedia.cms.plugin.WebSearchSettingsService.CheckRequest(key));
                internetKeys.save(provider.id(),new com.unifiedmedia.cms.plugin.WebSearchSettingsService.Update("fixture",10,key,checked.verificationToken()));
            }
            UUID connection=UUID.randomUUID(),globalModel=UUID.randomUUID();
            jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url) VALUES (?,?,'openai',?)",connection,serviceName,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1");
            jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name,context_window,max_output_tokens) VALUES (?,?,'fixture-global','全局模型',1000000,128000)",globalModel,connection);
            jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name,context_window,max_output_tokens) VALUES (?,?,'fixture-once','单次模型',?,?)",UUID.randomUUID(),connection,truncated?null:Integer.valueOf(1000000),truncated?393216:128000);
            var choices=List.of(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Choice("fixture-once-a",true),new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Choice("fixture-once-b",false));
            internetSettings.save(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Configuration(internetSettings.configuration().revision(),globalModel,com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Mode.SEQUENTIAL,choices));
            var baseline=internetSettings.configuration();
            productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",false),"retries",0,"exhausted","continue","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
            Path directory=Files.createDirectory(ROOT.resolve("single-run-browser-"+UUID.randomUUID())).toRealPath(),file=directory.resolve("《"+title+"》"+author+".txt");
            String body="第一章\n这是自行编写的冻结配置验收正文，不是网页内容。"+title;Files.writeString(file,body);
            var browserReady=ROOT.resolve("internet-ready-"+UUID.randomUUID());
            var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
            var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.internet-review-real.config.ts").directory(frontend.toFile())
                    .redirectErrorStream(true).redirectOutput(Path.of(failed?"/tmp/cms-internet-"+failureCode+"-browser.log":"/tmp/cms-internet-plan-browser.log").toFile());
            command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);
            command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
            command.environment().put("CMS_INTERNET_PLAN_BROWSER","1");
            command.environment().put("CMS_INTERNET_PLAN_FAILURE",failed?failureCode:"");
            command.environment().put("CMS_INTERNET_PLAN_READY",browserReady.toString());
            command.environment().put("CMS_INTERNET_PLAN_MODEL",serviceName);
            command.environment().put("CMS_INTERNET_PLAN_FILE",file.toString());
            command.environment().put("CMS_INTERNET_PLAN_STORAGE",sourceNode.getName());
            browser=command.start();
            assertThat(entered.await(40,java.util.concurrent.TimeUnit.SECONDS)).as("browser must start the controlled search/model through the ordinary organizer").isTrue();
            assertThat(internetSettings.configuration()).isEqualTo(baseline);
            assertThat(productService.organizerSettings().get("internetSupplement")).isEqualTo(new MetadataSupplementPolicy(false,List.of("summary","tags","categories")));
            var changed=internetSettings.save(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Configuration(baseline.revision(),globalModel,baseline.mode(),List.of(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Choice("fixture-once-a",false),new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Choice("fixture-once-b",false)))).configuration();
            jdbc.update("UPDATE ai_service_connections SET base_url='http://127.0.0.1:1/v1' WHERE id=?",connection);
            for(var provider:providers)internetKeys.save(provider.id(),new com.unifiedmedia.cms.plugin.WebSearchSettingsService.Update("fixture",10,new com.unifiedmedia.cms.security.resolve.SecretFieldUpdate(com.unifiedmedia.cms.security.resolve.SecretUpdateAction.CLEAR,null)));
            Files.writeString(browserReady,"paid call entered; frozen global settings changed");
            if(!cancelled)reply.countDown();
            assertThat(browser.waitFor(60,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(browser.exitValue()).as("see /tmp/cms-internet-plan-browser.log").isZero();
            var task=tasks.findAll().stream().filter(t->file.toString().equals(t.getFilePath())).findFirst().orElseThrow();
            assertThat(task.getStatus()).as(task.getErrorMessage()).isEqualTo(cancelled?"CANCELLED":failed?"WARN":"SUCCESS");
            var run=runs.findById(task.getRunId()).orElseThrow();
            var snapshot=mapper.convertValue(run.getJobConfigsSnapshot().get(com.unifiedmedia.cms.product.OrganizerInternetService.SNAPSHOT),com.unifiedmedia.cms.product.OrganizerInternetService.Snapshot.class);
            assertThat(snapshot.plan().mode()).isEqualTo(com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Mode.ALL);
            assertThat(snapshot.plan().model().modelKey()).isEqualTo("fixture-once");
            assertThat(snapshot.plan().providers()).extracting(com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Choice::providerId).containsExactly("fixture-once-b","fixture-once-a");
            if(searchCancelled){assertThat(modelsUsed).isEmpty();assertThat(searches.get("fixture-once-b").get()).isEqualTo(1);assertThat(searches.get("fixture-once-a").get()).isZero();}
            else{assertThat(modelsUsed).containsExactly("fixture-once");searches.values().forEach(counter->assertThat(counter.get()).isEqualTo(1));}
            if(billingFailure&&"1".equals(System.getenv("CMS_INTERNET_RETRY_BROWSER"))){
                assertThatThrownBy(()->organizerInternet.supplement(run.getId(),task.getId(),new com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Identity("《"+title+"》",author),
                        new MetadataSupplementPolicy(true,List.of("summary")),Map.of("title","《"+title+"》","author",author),Set.of()))
                        .hasMessageContaining("此前互联网补充未完成，为避免重复消耗额度");
                assertThat(modelsUsed).hasSize(1);searches.values().forEach(counter->assertThat(counter.get()).isEqualTo(1));
            }
            if(searchCancelled)assertThat(budgetsUsed).isEmpty();else assertThat(budgetsUsed).containsExactly(32768);
            assertThat(internetSettings.configuration()).isEqualTo(changed);
            if(cancelled){
                // The engine may allocate an identity row before enrichment. Cancellation must
                // not publish a formal body/file or be relabelled as an ordinary failure.
                assertThat(task.getContentVersionId()).isNull();assertThat(run.getStatus().name()).isEqualTo("CANCELLED");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",Integer.class,task.getAssetId())).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE asset_id=?",Integer.class,task.getAssetId())).isZero();
                assertThat(task.getOrganizationOutcome()).containsEntry("status","CANCELLED");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=?",Integer.class,task.getId())).isZero();
            }else {
            var saved=service.load(task.getAssetId(),task.getContentVersionId()).metadata().fields();
            if(failed){
                assertThat(saved.get("title").value()).isEqualTo(title);assertThat(saved.get("author").value()).isEqualTo(author);
                assertThat(((Map<?,?>)task.getOrganizationOutcome().get("metadata")).get("internetFailure")).isEqualTo(failureCode);
                assertThat(jdbc.queryForObject("SELECT failure_code FROM pipeline_internet_supplements WHERE task_id=?",String.class,task.getId())).isEqualTo(failureCode);
                assertThatThrownBy(()->organizerInternet.supplement(run.getId(),task.getId(),new com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Identity(title,author),
                        new MetadataSupplementPolicy(true,List.of("summary")),Map.of("title",title,"author",author),Set.of()))
                        .isInstanceOf(com.unifiedmedia.cms.product.BookInternetFailure.class)
                        .satisfies(error->assertThat(((com.unifiedmedia.cms.product.BookInternetFailure)error).code().name()).isEqualTo(failureCode));
                assertThat(modelsUsed).hasSize(1);
                assertThat(saved.get("summary")==null||MetadataCompletenessChecker.isMissing(saved.get("summary").value())).isTrue();
            }else assertThat(saved.get("summary").value()).isEqualTo("冻结简介");
            }
            assertThat(Files.readString(file)).isEqualTo(body);
        } finally {
            reply.countDown();
            if(browser!=null&&browser.isAlive()){browser.descendants().forEach(child->child.destroyForcibly());browser.destroyForcibly();}
            for(int attempt=0;attempt<100&&runs.findAll().stream().anyMatch(run->Set.of("QUEUED","RUNNING","CANCELLING").contains(run.getStatus().name()));attempt++)Thread.sleep(50);
            productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false),"retries",3,"exhausted","continue","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
            internetProviders.replaceAll(originalProviders);
            internetSettings.save(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Configuration(internetSettings.configuration().revision(),originalConfiguration.modelId(),originalConfiguration.mode(),originalConfiguration.providers(),originalConfiguration.modelSelection()));
            server.stop(0);
        }
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_BROWSER_ACCEPTANCE",matches="1")
    void fileManagerActualBrowserSelectsBatchOrganizesAndReturnsToOriginalFolder()throws Exception{
        selectedBatchFlow(true);
    }
    void selectedBatchFlow(boolean browser)throws Exception{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
        Path directory=Files.createDirectory(ROOT.resolve("selected-batch-"+UUID.randomUUID())).toRealPath();
        Path one=directory.resolve("《显式批量甲》隔离作者.txt"),two=directory.resolve("《显式批量乙》隔离作者.txt"),other=directory.resolve("《未选择同级》隔离作者.txt");
        for(var file:List.of(one,two,other))Files.writeString(file,"第一章\n明确选中才处理，原件不动。\n");
        var input=new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),directory.toString());
        com.unifiedmedia.cms.product.ProductService.Submission submitted;
        if(browser){
            var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
            var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.files-real.config.ts").directory(frontend.toFile())
                .redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-files-real-browser.log").toFile());
            command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
            command.environment().put("CMS_FILES_DIRECTORY",directory.toString());command.environment().put("CMS_FILES_NODE",sourceNode.getId().toString());
            var process=command.start();
            try{assertThat(process.waitFor(55,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(process.exitValue()).isZero();}
            finally{if(process.isAlive()){process.descendants().forEach(child->child.destroyForcibly());process.destroyForcibly();}}
            UUID runId=jdbc.queryForObject("SELECT id FROM pipeline_runs WHERE input_path_snapshot=?",UUID.class,directory.toString());
            var run=runs.findById(runId).orElseThrow();submitted=new com.unifiedmedia.cms.product.ProductService.Submission(run.getJobId(),runId,run.getStatus().name(),List.of());
        }else{
            submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("显式批量测试",input,Map.of(),Map.of(),List.of(one.toRealPath().toString(),two.toRealPath().toString())));
            Files.writeString(directory.resolve("《提交后新文件》隔离作者.txt"),"第一章\n不得扫描进入这次运行。\n");
            jobService.executeRun(submitted.runId());
        }
        var actual=tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId());
        assertThat(actual).hasSize(2).allSatisfy(task->{assertThat(task.getStatus()).as(task.getErrorMessage()).isEqualTo("SUCCESS");assertThat(task.getContentVersionId()).isNotNull();});
        assertThat(actual).extracting(PipelineTask::getFilePath).allSatisfy(path->assertThat(path).doesNotContain("未选择同级","提交后新文件"));
        for(var file:List.of(one,two,other))assertThat(Files.readString(file)).isEqualTo("第一章\n明确选中才处理，原件不动。\n");
        assertThatThrownBy(()->productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("越界选择",input,Map.of(),Map.of(),List.of(ROOT.resolve("outside.txt").toString())))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_BROWSER_ACCEPTANCE",matches="1")
    void bodyAnalysisActualBrowserUsesPluginConfigurationAndPublishesThroughOrganizer()throws Exception{
        bodyAnalysisFlow(true);
    }
    @Test void declaredExtensionsChainWithoutAiAndPreserveInputsAcrossSkipAndFailure()throws Exception{
        var first=new ExtensionFirst();var second=new ExtensionSecond();
        var extensions=new LinkedHashMap<>(fixedPlugins.captureBookExtensions());
        var settings=new LinkedHashMap<>(fixedPlugins.captureBookSettings());
        for(var plugin:List.of(first,second)){
            extensions.put(plugin.declaration().id(),new com.unifiedmedia.cms.plugin.Pf4jPluginManager.ExtensionCapability("core","1",plugin,null,null,null));
            settings.put(plugin.settings().id(),new com.unifiedmedia.cms.plugin.Pf4jPluginManager.SettingsCapability("core","1",plugin.settings()));
        }
        org.mockito.Mockito.doReturn(Map.copyOf(extensions)).when(fixedPlugins).captureBookExtensions();
        org.mockito.Mockito.doReturn(Map.copyOf(settings)).when(fixedPlugins).captureBookSettings();
        for(String mode:List.of("success","skip","fail","condition-fail","invalid","fail-stop","invalid-stop","off")){
            first.mode=mode;second.sawSummary=false;
            Path file=ROOT.resolve("《扩展闭环"+mode+"》隔离作者.txt");String original="第一章\n普通正文，没有任何模型依赖。"+mode;Files.writeString(file,original);
            var submission=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("扩展串联"+mode,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),file.toString()),
                    Map.of("metadata.jjwxc",false,"metadata.douban",false,"extension.core.fixture-first",!mode.equals("off"),"extension.core.fixture-second",!mode.equals("off"),"extensionOrder",List.of("extension.core.fixture-first","extension.core.fixture-second"),"policyMode","custom","exhausted",mode.endsWith("-stop")?"stop":"continue")));
            jobService.executeRun(submission.runId());var task=tasks.findByRunIdOrderByCreatedAtAsc(submission.runId()).get(0);
            if(mode.endsWith("-stop")){assertThat(task.getStatus()).isEqualTo("FAILED");assertThat(task.getContentVersionId()).isNull();continue;}
            assertThat(task.getStatus()).as(task.getErrorMessage()).isIn("SUCCESS","WARN");assertThat(task.getContentVersionId()).isNotNull();
            var fields=service.load(task.getAssetId(),task.getContentVersionId()).metadata().fields();
            assertThat(fields.get("author").value()).isEqualTo("隔离作者");assertThat(Files.readString(file)).isEqualTo(original);
            if(mode.equals("off")){
                for(String key:List.of("tags","summary"))assertThat(fields.get(key)==null||MetadataCompletenessChecker.isMissing(fields.get(key).value())).isTrue();
            }
            else {assertThat(fields.get("tags").value()).isEqualTo(List.of("扩展标签"));assertThat(second.sawSummary).isEqualTo(mode.equals("success"));}
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_ai_metadata WHERE task_id=?",Integer.class,task.getId())).isZero();
        }
    }
    public static class ExtensionFirst implements com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin {
        String mode="success";
        public Declaration declaration(){return new Declaration("extension.core.fixture-first","补充简介","fixture",Set.of());}
        public com.unifiedmedia.cms.organizer.spi.BookPluginSettings settings(){return new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("ExtensionFixtureFirst",new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(),Set.of()));}
        public Result supplement(Input input){
            if(mode.equals("skip"))return new Result(Status.NO_ADDITIONS,null);
            if(mode.startsWith("fail")||mode.equals("condition-fail"))throw new IllegalStateException("fixture failure");
            if(mode.startsWith("invalid"))return new Result(Status.ENRICHED,new EnrichmentResult("fixture",Map.of("unknown",new FieldValue("unsupported",Confidence.HIGH,null,false)),0));
            return new Result(Status.ENRICHED,new EnrichmentResult("fixture",Map.of("summary",new FieldValue("扩展简介",Confidence.HIGH,null,true),"author",new FieldValue("错误替换",Confidence.HIGH,null,true)),1000));
        }
    }
    public static class ExtensionSecond implements com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin {
        boolean sawSummary;
        public Declaration declaration(){return new Declaration("extension.core.fixture-second","补充标签","fixture",Set.of());}
        public com.unifiedmedia.cms.organizer.spi.BookPluginSettings settings(){return new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("ExtensionFixtureSecond",new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(),Set.of()));}
        public Result supplement(Input input){
            sawSummary="扩展简介".equals(input.metadata().values().get("summary"));
            return new Result(Status.ENRICHED,new EnrichmentResult("fixture",Map.of("tags",new FieldValue(List.of("扩展标签"),Confidence.HIGH,null,false)),0));
        }
    }
    void bodyAnalysisFlow(boolean browser)throws Exception{
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        server.createContext("/v1/chat/completions",exchange->{
            calls.incrementAndGet();var request=mapper.readTree(exchange.getRequestBody());
            assertThat(request.path("model").asText()).isEqualTo("catalog-analysis");
            String result="{\"summary\":\"主角林舟从海边出发寻找失踪的朋友。\",\"categories\":[\"分析新分类\"],\"tags\":[\"分析新标签\",\" 分析新标签 \"],\"characters\":[\"林舟\",\"虚构未出现角色\"]}";
            byte[] bytes=mapper.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",result),"finish_reason","stop"))));
            exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });server.start();
        try{
            UUID connection=UUID.randomUUID();
            jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url,model_catalog) VALUES (?,'fixture-body-analysis','openai',?,CAST(? AS jsonb))",connection,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1","{\"models\":[\"catalog-analysis\"],\"modelDetails\":{\"catalog-analysis\":{\"contextWindow\":8192,\"maxOutputTokens\":1024}},\"fetchedAt\":\"2026-10-16T00:00:00Z\"}");
            // A cached but unselected model is usable without visiting the central AI page again.
            analysisDefaults.save("book-content-analysis","BookContentAnalysisNode",Map.of("model",connection+"/catalog-analysis","requiredFields",List.of("summary","tags","categories")));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_plugin_model_bindings WHERE plugin_id='book-content-analysis'",Integer.class)).isEqualTo(1);
            assertThatThrownBy(()->analysisCatalog.delete(connection)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",true,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
            Path file=ROOT.resolve("《正文分析闭环测试》隔离作者.txt");String content="书名：正文分析闭环测试\n作者：隔离作者\n第一章 海边\n林舟从海边出发寻找失踪的朋友。";Files.writeString(file,content);
            com.unifiedmedia.cms.product.ProductService.Submission submitted;
            if(browser){
                var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
                var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.body-analysis-real.config.ts").directory(frontend.toFile())
                        .redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-body-ai-real-browser.log").toFile());
                command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);
                command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
                command.environment().put("CMS_BODY_INPUT",file.toString());
                command.environment().put("CMS_BODY_STORAGE",sourceNode.getName());
                var process=command.start();
                try{assertThat(process.waitFor(55,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(process.exitValue()).isZero();}
                finally{if(process.isAlive()){process.descendants().forEach(child->child.destroyForcibly());process.destroyForcibly();}}
                UUID runId=jdbc.queryForObject("SELECT t.run_id FROM pipeline_tasks t JOIN pipeline_ai_metadata m ON m.task_id=t.id WHERE m.consumer='book-content-analysis'",UUID.class);
                var run=runs.findById(runId).orElseThrow();
                submitted=new com.unifiedmedia.cms.product.ProductService.Submission(run.getJobId(),runId,run.getStatus().name(),List.of());
            }else{
                submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("正文分析闭环测试",new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),file.toString()),Map.of()));
                assertThat(calls.get()).isZero();
                jdbc.update("UPDATE ai_service_connections SET base_url='http://127.0.0.1:1/v1' WHERE id=?",connection);
                jobService.executeRun(submitted.runId());
            }
            var task=tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
            assertThat(task.getStatus()).as(task.getErrorMessage()).isEqualTo("SUCCESS");assertThat(calls.get()).isEqualTo(1);
            var persisted=service.load(task.getAssetId(),task.getContentVersionId()).metadata().fields();
            assertThat(persisted.get("summary").value()).isEqualTo("主角林舟从海边出发寻找失踪的朋友。");
            assertThat(persisted.get("categories").value()).isEqualTo(List.of("分析新分类"));assertThat(persisted.get("tags").value()).isEqualTo(List.of("分析新标签"));
            assertThat(persisted.get("author").value()).isEqualTo("隔离作者");assertThat(Files.readString(file)).isEqualTo(content);
            assertThat(persisted.get("characters").value().toString()).contains("林舟").doesNotContain("虚构未出现角色");
            assertThat(jdbc.queryForObject("SELECT state FROM pipeline_ai_metadata WHERE task_id=?",String.class,task.getId())).isEqualTo("COMPLETED");
            String fingerprint=jdbc.queryForObject("SELECT request_fingerprint FROM pipeline_ai_metadata WHERE task_id=?",String.class,task.getId());
            String purpose=jdbc.queryForObject("SELECT execution_key FROM pipeline_ai_metadata WHERE task_id=?",String.class,task.getId());
            var replay=analysisMemo.forConsumer("book-content-analysis").once(new com.unifiedmedia.cms.pipeline.spi.AiCapability.Context(submitted.runId(),task.getId(),purpose),BookDocument.utf8(MediaFormat.TXT,file.getFileName().toString(),content).contentHash(),fingerprint,()->{throw new AssertionError("Completed analysis must not call again");});
            assertThat(replay.fields()).containsKey("summary");assertThat(calls.get()).isEqualTo(1);
            var otherPurpose=new com.unifiedmedia.cms.pipeline.spi.AiCapability.Context(submitted.runId(),task.getId(),"fixture-second-operation");
            var other=analysisMemo.forConsumer("book-content-analysis").once(otherPurpose,"a".repeat(64),"b".repeat(64),()->replay);
            assertThat(other.fields()).containsKey("summary");
            assertThat(analysisMemo.forConsumer("book-content-analysis").once(otherPurpose,"a".repeat(64),"b".repeat(64),()->{throw new AssertionError("Second purpose must also replay");}).fields()).containsKey("summary");
            var identity=new com.unifiedmedia.cms.pipeline.spi.AiCapability.Context(submitted.runId(),task.getId(),purpose);
            var failures=new java.util.concurrent.atomic.AtomicInteger();var failedMemo=analysisMemo.forConsumer("fixture-failed-analysis");
            assertThatThrownBy(()->failedMemo.once(identity,"a".repeat(64),"b".repeat(64),()->{failures.incrementAndGet();throw new IllegalStateException("fixture failure");})).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(()->failedMemo.once(identity,"a".repeat(64),"b".repeat(64),()->{failures.incrementAndGet();return replay;})).isInstanceOf(IllegalStateException.class).hasMessageContaining("未再次调用");
            assertThat(failures.get()).isEqualTo(1);
            assertThatThrownBy(()->analysisMemo.forConsumer("book-content-analysis").once(identity,"a".repeat(64),"c".repeat(64),()->{throw new AssertionError("Changed fingerprint must not spend");})).isInstanceOf(IllegalStateException.class).hasMessageContaining("条件已变化");
            assertThat(mapper.findAndRegisterModules().writeValueAsString(runs.findById(submitted.runId()).orElseThrow()))
                    .doesNotContain("bookPlan","bookOperation");
            Path off=ROOT.resolve("《正文分析关闭测试》隔离作者.txt");Files.writeString(off,"书名：正文分析关闭测试\n作者：隔离作者\n第一章\n不调用模型的内容。");
            var disabled=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("正文分析单次关闭-"+UUID.randomUUID(),new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),off.toString()),Map.of("analysis.ai",false)));
            jobService.executeRun(disabled.runId());assertThat(tasks.findByRunIdOrderByCreatedAtAsc(disabled.runId()).get(0).getStatus()).isEqualTo("SUCCESS");assertThat(calls.get()).isEqualTo(1);
        }finally{
            productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false),"retries",3,"exhausted","continue","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
            analysisDefaults.save("book-content-analysis","BookContentAnalysisNode",Map.of());server.stop(0);
        }
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_BROWSER_ACCEPTANCE",matches="1")
    void internetReviewActualBrowserAdoptsAndSkipsThroughRealHttpDatabaseAndOrganizer()throws Exception{
        internetOrganizerFlow(true,false,true);internetOrganizerFlow(true,true,true);
    }

    @Test void configuredInternetSupplementRunsThroughOrdinaryOrganizerAndPublishesMissingMetadata()throws Exception{
        internetOrganizerFlow(false,false);
    }
    @Test void internetReviewSelectionResumesOriginalOrganizerWithoutRepeatingSearchOrInference()throws Exception{
        internetOrganizerFlow(true,false);
    }
    @Test void internetReviewSkipPreservesExistingMetadataAndResumesWithoutRepeatingSearchOrInference()throws Exception{
        internetOrganizerFlow(true,true);
    }
    @Test void internetReviewPublishesSingleAuthorConflictThroughTaskDetail() throws Exception {
        internetOrganizerFlow(true,true,false,true);
    }
    void internetOrganizerFlow(boolean review,boolean skip)throws Exception{
        internetOrganizerFlow(review,skip,false);
    }
    void internetOrganizerFlow(boolean review,boolean skip,boolean browser)throws Exception{
        internetOrganizerFlow(review,skip,browser,false);
    }
    void internetOrganizerFlow(boolean review,boolean skip,boolean browser,boolean authorConflict)throws Exception{
        String bookTitle=authorConflict?"互联网作者冲突测试":(review?(skip?"互联网跳过测试":"互联网采用测试"):"联网整理测试")+(browser?"浏览器":"");
        String inputAuthor=authorConflict?"原件作者":"测试作者";
        var original=internetProviders.ids().stream().map(internetProviders::require).toList();
        var originalInternetConfiguration=internetSettings.configuration();
        var searches=new java.util.concurrent.atomic.AtomicInteger();var inferences=new java.util.concurrent.atomic.AtomicInteger();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var fields=new java.util.ArrayList<Map<String,Object>>();
        for(var entry:Map.<String,Object>of("title",bookTitle,"author","测试作者","summary","真实抽取简介","categories",List.of("现代"),"tags",List.of("闭环测试")).entrySet())
            fields.add(Map.of("name",entry.getKey(),"value",entry.getValue(),"evidence",List.of(Map.of("sourceId","s1","quote",bookTitle+" 测试作者 真实抽取简介 现代 闭环测试"))));
        var candidates=new ArrayList<Map<String,Object>>();candidates.add(Map.of("fields",fields));
        if(review&&!authorConflict){
            var alternative=new ArrayList<Map<String,Object>>();
            alternative.add(Map.of("name","title","value",bookTitle,"evidence",List.of(Map.of("sourceId","s1","quote",bookTitle+" 测试作者 另一份简介"))));
            alternative.add(Map.of("name","author","value","测试作者","evidence",List.of(Map.of("sourceId","s1","quote",bookTitle+" 测试作者 另一份简介"))));
            alternative.add(Map.of("name","summary","value","另一份简介","evidence",List.of(Map.of("sourceId","s1","quote",bookTitle+" 测试作者 另一份简介"))));
            candidates.add(Map.of("fields",alternative));
        }
        String extracted=mapper.writeValueAsString(Map.of("candidates",candidates));
        var detailRequests=new java.util.concurrent.atomic.AtomicInteger();
        var coverRequests=new java.util.concurrent.atomic.AtomicInteger();
        var internetImage=new java.awt.image.BufferedImage(600,900,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var internetOutput=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(internetImage,"png",internetOutput);byte[] internetCover=internetOutput.toByteArray();
        server.createContext("/fixture-book",exchange->{
            detailRequests.incrementAndGet();
            byte[] bytes=("<meta property='og:novel:book_name' content='"+bookTitle+"'><meta property='og:novel:author' content='测试作者'><meta name='description' content='真实抽取简介'><meta property='og:image' content='/fixture-cover.png'>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","text/html; charset=UTF-8");exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });
        server.createContext("/fixture-cover.png",exchange->{
            coverRequests.incrementAndGet();exchange.getResponseHeaders().set("Content-Type","image/png");
            exchange.sendResponseHeaders(200,internetCover.length);exchange.getResponseBody().write(internetCover);exchange.close();
        });
        server.createContext("/v1/chat/completions",exchange->{inferences.incrementAndGet();byte[] bytes=mapper.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",extracted),"finish_reason","stop"))));exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();});server.start();
        try{
            var provider=new com.unifiedmedia.cms.pipeline.spi.WebSearchProvider(){
                public String id(){return "fixture-organizer-search";}public List<String> engines(){return List.of("fixture");}
                public boolean supportsConnectionCheck(){return true;}public AccountInfo checkConnection(byte[] key){return null;}
                public List<Result> search(Query query,byte[] key){searches.incrementAndGet();return List.of(new Result(bookTitle,"http://127.0.0.1:"+server.getAddress().getPort()+"/fixture-book",bookTitle+" 测试作者 真实抽取简介 现代 闭环测试",review?List.of(bookTitle+" 测试作者 另一份简介"):List.of()));}
            };
            internetProviders.replaceAll(List.of(provider));
            var key=new com.unifiedmedia.cms.security.resolve.SecretFieldUpdate(com.unifiedmedia.cms.security.resolve.SecretUpdateAction.REPLACE,"fixture-loop-key");
            var checked=internetKeys.check(provider.id(),new com.unifiedmedia.cms.plugin.WebSearchSettingsService.CheckRequest(key));
            internetKeys.save(provider.id(),new com.unifiedmedia.cms.plugin.WebSearchSettingsService.Update("fixture",10,key,checked.verificationToken()));
            UUID connection=UUID.randomUUID(),model=UUID.randomUUID();
            jdbc.update("INSERT INTO ai_service_connections(id,name,protocol,base_url) VALUES (?,'fixture-loop-model','openai',?)",connection,"http://127.0.0.1:"+server.getAddress().getPort()+"/v1");
            jdbc.update("INSERT INTO ai_models(id,service_id,model_key,name) VALUES (?,?,'fixture','fixture')",model,connection);
            internetSettings.save(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Configuration(internetSettings.configuration().revision(),model,com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Mode.SEQUENTIAL,List.of(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Choice(provider.id(),true))));
            productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",true,"requiredFields",List.of("summary","tags","categories"))));
            assertThat(searches.get()+inferences.get()).isZero();
            Path file=ROOT.resolve("《"+bookTitle+"》"+inputAuthor+".txt");String content="书名："+bookTitle+"\n作者："+inputAuthor+"\n第一章\n隔离的测试正文。";Files.writeString(file,content);
            var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(bookTitle+"闭环测试",new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),file.toString()),Map.of()));
            assertThat(searches.get()+inferences.get()).isZero();
            jobService.executeRun(submitted.runId());var task=tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
            if(review){
                assertThat(task.getStatus()).as(task.getErrorMessage()).isEqualTo("PENDING_ARBITRATION");
                assertThat(task.getContentVersionId()).isNull();
                var pending=internetReviews.pending(task.getId()).orElseThrow();
                assertThat(pending.reason()).isEqualTo(authorConflict?"AUTHOR_CONFLICT":"FIELD_CONFLICT");
                assertThat(pending.candidates()).hasSize(authorConflict?1:2);
                if(authorConflict) {
                    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/pipeline/tasks/{id}/detail",task.getId()))
                            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.task.organizationOutcome.waiting.reason").value("AUTHOR_CONFLICT"))
                            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.task.organizationOutcome.waiting.candidates").value(1));
                }
                assertThat(searches.get()).isEqualTo(1);assertThat(inferences.get()).isEqualTo(1);
                var decision=new com.unifiedmedia.cms.product.InternetMetadataReviewService.Decision(pending.decisionId(),pending.fingerprint(),skip?null:0,skip);
                UUID reviewTaskId=task.getId();
                if(browser){
                    var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
                    var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.internet-review-real.config.ts").directory(frontend.toFile())
                            .redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-internet-review-browser-"+(skip?"skip":"adopt")+".log").toFile());
                    command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);
                    command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
                    command.environment().put("CMS_REVIEW_TASK_ID",reviewTaskId.toString());command.environment().put("CMS_REVIEW_SKIP",Boolean.toString(skip));
                    var process=command.start();
                    try{assertThat(process.waitFor(55,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(process.exitValue()).isZero();}
                    finally{if(process.isAlive()){process.descendants().forEach(child->child.destroyForcibly());process.destroyForcibly();}}
                    for(int attempt=0;attempt<100&&!Set.of("SUCCESS","FAILED","WARN","CANCELLED").contains(tasks.findById(reviewTaskId).orElseThrow().getStatus());attempt++)Thread.sleep(100);
                }else if(!skip){
                    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/scrape/tasks/"+reviewTaskId+"/internet-review"))
                            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.reason").value("FIELD_CONFLICT"));
                    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/scrape/tasks/"+reviewTaskId+"/internet-review")
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(decision)))
                            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.dispatchAccepted").value(true));
                    for(int attempt=0;attempt<100&&!Set.of("SUCCESS","FAILED","WARN","CANCELLED").contains(tasks.findById(reviewTaskId).orElseThrow().getStatus());attempt++)Thread.sleep(100);
                }else{
                    assertThat(internetReviews.decide(reviewTaskId,decision)).isEqualTo(submitted.runId());
                    internetRunService.activateRunForResume(reviewTaskId,current->current.setStatus("PENDING"));
                    internetLifecycle.resumeTaskSync(reviewTaskId,submitted.runId());
                }
                assertThatThrownBy(()->internetReviews.decide(reviewTaskId,decision)).isInstanceOf(IllegalStateException.class);
                task=tasks.findById(task.getId()).orElseThrow();
                assertThat(internetReviews.pending(task.getId())).isEmpty();
            }
            assertThat(task.getStatus()).as(task.getErrorMessage()).isEqualTo("SUCCESS");
            assertThat(task.getContentVersionId()).isNotNull();
            assertThat(versions.findById(task.getContentVersionId()).orElseThrow().getSummaryOverride()).isEqualTo(skip?null:"真实抽取简介");
            if(!skip){
                assertThat(detailRequests.get()).isEqualTo(1);assertThat(coverRequests.get()).isEqualTo(1);
                var version=versions.findById(task.getContentVersionId()).orElseThrow();
                assertThat(version.getCoverAttachmentId()).isNotNull();
                var cover=attachments.findById(version.getCoverAttachmentId()).orElseThrow();
                assertThat(Files.readAllBytes(Path.of(cover.getRelativePath()))).isEqualTo(internetCover);
                assertThat(cover.getContentHash()).isEqualTo(HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(internetCover)));
            }else{
                assertThat(detailRequests.get()).isEqualTo(1);assertThat(coverRequests.get()).isZero();
            }
            var persisted=service.load(task.getAssetId(),task.getContentVersionId()).metadata().fields();
            if(!skip){assertThat(persisted.get("categories").value()).isEqualTo(List.of("现代"));assertThat(persisted.get("tags").value()).isEqualTo(List.of("闭环测试"));}
            assertThat(searches.get()).isEqualTo(1);assertThat(inferences.get()).isEqualTo(1);assertThat(Files.readString(file)).isEqualTo(content);
            assertThat(jdbc.queryForObject("SELECT state FROM pipeline_internet_supplements WHERE task_id=?",String.class,task.getId())).isEqualTo("COMPLETED");
            organizerInternet.supplement(submitted.runId(),task.getId(),
                    new com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Identity(bookTitle,inputAuthor),
                    new MetadataSupplementPolicy(true,List.of("summary")),Map.of("title",bookTitle,"author",inputAuthor),Set.of());
            assertThat(detailRequests.get()).isEqualTo(1);assertThat(coverRequests.get()).isEqualTo(skip?0:1);
            assertThat(searches.get()).isEqualTo(1);assertThat(inferences.get()).isEqualTo(1);
            assertThat(runs.findById(submitted.runId()).orElseThrow().getJobConfigsSnapshot()).containsKey(com.unifiedmedia.cms.product.OrganizerInternetService.SNAPSHOT);
            assertThat(mapper.findAndRegisterModules().writeValueAsString(runs.findById(submitted.runId()).orElseThrow()))
                    .doesNotContain("bookPlan","bookOperation");
            Path local=ROOT.resolve("《关闭"+bookTitle+"》隔离作者.txt");Files.writeString(local,"书名：关闭"+bookTitle+"\n作者：隔离作者\n第一章\n另一份测试正文。");
            var off=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("单次关闭"+bookTitle,new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),local.toString()),Map.of("internetSupplement",false)));
            jobService.executeRun(off.runId());assertThat(tasks.findByRunIdOrderByCreatedAtAsc(off.runId()).get(0).getStatus()).isEqualTo("SUCCESS");
            assertThat(runs.findById(off.runId()).orElseThrow().getJobConfigsSnapshot()).doesNotContainKey(com.unifiedmedia.cms.product.OrganizerInternetService.SNAPSHOT);
            assertThat(searches.get()).isEqualTo(1);assertThat(inferences.get()).isEqualTo(1);
        }finally{
            productService.saveOrganizerSettings(Map.of("capabilities",Map.of(),"retries",3,"exhausted","continue","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
            internetProviders.replaceAll(original);
            internetSettings.save(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Configuration(internetSettings.configuration().revision(),originalInternetConfiguration.modelId(),originalInternetConfiguration.mode(),originalInternetConfiguration.providers(),originalInternetConfiguration.modelSelection()));
            server.stop(0);
        }
    }

    @Autowired com.unifiedmedia.cms.product.OrganizerManualExecutionService manualOrganizer;
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_SETTINGS_BROWSER",matches="1")
    void unifiedSettingsActualBrowserSavesOneTransactionAndKeepsFooterOutsideScroll()throws Exception{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",3,"exhausted","continue"));
        var initial=internetSettings.configuration();
        internetSettings.save(new com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Configuration(initial.revision(),initial.modelId(),com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Mode.SEQUENTIAL,initial.providers(),initial.modelSelection()));
        var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
        var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.settings-unified-real.config.ts").directory(frontend.toFile())
            .redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-settings-unified-real-browser.log").toFile());
        command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);
        command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
        var process=command.start();
        try{assertThat(process.waitFor(60,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(process.exitValue()).isZero();}
        finally{if(process.isAlive()){process.descendants().forEach(child->child.destroyForcibly());process.destroyForcibly();}}
        assertThat(productService.organizerSettings().get("retries")).isEqualTo(2);
        assertThat(internetSettings.configuration().mode()).isEqualTo(com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Mode.ALL);
    }
    @Test void unifiedOrganizerAndInternetSettingsCommitTogetherAndRollbackOnConflictOrValidation() {
        var before=internetSettings.configuration();
        var configuration=new LinkedHashMap<String,Object>();
        configuration.put("revision",before.revision());configuration.put("modelId",null);
        configuration.put("mode","ALL");configuration.put("providers",List.of());
        var request=new LinkedHashMap<String,Object>();
        request.put("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false));
        request.put("retries",2);request.put("exhausted","continue");request.put("internetConfiguration",configuration);
        var result=productService.saveOrganizerSettings(request);
        assertThat(result.get("internetConfiguration")).isInstanceOf(com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Configuration.class);
        var committed=internetSettings.configuration();
        assertThat(committed.mode()).isEqualTo(com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Mode.ALL);
        assertThat(committed.revision()).isEqualTo(before.revision()+1);
        assertThat(productService.organizerSettings().get("retries")).isEqualTo(2);
        request.put("retries",4);
        assertThatThrownBy(()->productService.saveOrganizerSettings(request)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(productService.organizerSettings().get("retries")).isEqualTo(2);
        assertThat(internetSettings.configuration()).isEqualTo(committed);
        configuration.put("revision",committed.revision());configuration.put("mode","SEQUENTIAL");
        request.put("retries",11);
        assertThatThrownBy(()->productService.saveOrganizerSettings(request)).isInstanceOf(IllegalArgumentException.class);
        assertThat(internetSettings.configuration()).isEqualTo(committed);
        assertThat(productService.organizerSettings().get("retries")).isEqualTo(2);
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_AUTO_MANUAL_BROWSER",matches="1")
    void manualExecutionActualBrowserKeepsPausedRuleAndPublishesExistingFiles()throws Exception{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
        Path directory=Files.createTempDirectory(ROOT,"manual-browser-").toRealPath();
        Files.writeString(directory.resolve("《暂停手动成品》隔离作者.txt"),"第一章\n原有文件通过暂停规则手动处理。");
        var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
        var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.manual-organizer-real.config.ts").directory(frontend.toFile())
            .redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-manual-organizer-real-browser.log").toFile());
        command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);
        command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
        command.environment().put("CMS_AUTO_DIRECTORY",directory.toString());command.environment().put("CMS_AUTO_NODE",sourceNode.getId().toString());
        var process=command.start();
        try{assertThat(process.waitFor(75,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(process.exitValue()).isZero();}
        finally{if(process.isAlive()){process.descendants().forEach(child->child.destroyForcibly());process.destroyForcibly();}}
        var rule=watches.list().stream().filter(w->w.path().equals(directory.toString())).findFirst().orElseThrow();
        assertThat(rule.enabled()).isFalse();assertThat(rule.initialized()).isFalse();
        assertThat(watches.history(rule.id())).hasSize(1);
        UUID run=watches.history(rule.id()).get(0).runId();
        assertThat(runs.findById(run).orElseThrow().getTriggerType()).isEqualTo(RunTriggerType.MANUAL);
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).singleElement().satisfies(task->{assertThat(task.getStatus()).isEqualTo("SUCCESS");assertThat(task.getContentVersionId()).isNotNull();});
        watches.remove(rule.id());
    }
    private void manualReady(UUID id) {
        jdbc.update("UPDATE organizer_directory_watches SET manual_due_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE id=?",id);
        jdbc.update("UPDATE organizer_manual_inputs SET observed_at=CURRENT_TIMESTAMP-INTERVAL '11 seconds' WHERE watch_id=?",id);
    }
    @Test void manualPausedRuleIncludesExistingFilesFreezesScopeAndDoesNotTouchSchedule() throws Exception {
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
        Path directory=Files.createTempDirectory(ROOT,"manual-").toRealPath();
        Path existing=Files.writeString(directory.resolve("《手动现有文件》隔离作者.txt"),"第一章\n手动整理现有文件。");
        UUID id=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),60,false));
        var schedule=jdbc.queryForMap("SELECT enabled,initialized,next_scan_at,next_check_at FROM organizer_directory_watches WHERE id=?",id);
        assertThat(manualOrganizer.request(id)).isEqualTo(1);
        assertThat(watches.list().stream().filter(w->w.id().equals(id)).findFirst().orElseThrow().manualRunning()).isTrue();
        assertThat(watches.list().stream().filter(w->w.id().equals(id)).findFirst().orElseThrow().waiting()).isEqualTo(1);
        assertThatThrownBy(()->manualOrganizer.request(id)).hasMessageContaining("正在执行");
        // Due-time alone cannot bypass the second observation window.
        jdbc.update("UPDATE organizer_directory_watches SET manual_due_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE id=?",id);
        manualOrganizer.process(id);assertThat(watches.history(id)).isEmpty();
        Files.writeString(directory.resolve("《点击后新增》隔离作者.txt"),"第一章\n不混入这次范围。");
        manualReady(id);watches.tick();
        assertThat(watches.history(id)).hasSize(1);
        UUID run=watches.history(id).get(0).runId();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        assertThat(runs.findById(run).orElseThrow().getTriggerType()).isEqualTo(RunTriggerType.MANUAL);
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).singleElement().satisfies(task->assertThat(task.getFilePath()).contains("手动现有文件"));
        assertThat(jdbc.queryForMap("SELECT enabled,initialized,next_scan_at,next_check_at FROM organizer_directory_watches WHERE id=?",id)).isEqualTo(schedule);
        assertThat(Files.readString(existing)).isEqualTo("第一章\n手动整理现有文件。");
        // A later explicit click can include the late sibling, but not the submitted file.
        assertThat(manualOrganizer.request(id)).isEqualTo(1);manualReady(id);manualOrganizer.process(id);
        assertThat(watches.history(id)).hasSize(2);
        UUID second=watches.history(id).get(0).runId();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->assertThat(runs.findById(second).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        assertThat(manualOrganizer.request(id)).isZero();watches.remove(id);
        assertThat(runs.existsById(run)).isTrue();
    }
    @Test void manualExecutionSkipsChangingAndMissingInputsButCanBeRequestedAgain() throws Exception {
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
        Path directory=Files.createTempDirectory(ROOT,"manual-change-").toRealPath();
        Path changing=Files.writeString(directory.resolve("《变化文件》作者.txt"),"第一章\n原内容。"),missing=Files.writeString(directory.resolve("missing.txt"),"原内容");
        UUID id=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),5,false));
        assertThat(manualOrganizer.request(id)).isEqualTo(2);
        Files.writeString(changing,"第一章\n内容已经改变，不能处理原快照。");Files.delete(missing);
        manualReady(id);manualOrganizer.process(id);
        var row=watches.list().stream().filter(w->w.id().equals(id)).findFirst().orElseThrow();
        assertThat(row.manualRunning()).isFalse();assertThat(row.manualError()).contains("发生变化");
        assertThat(watches.history(id)).isEmpty();assertThat(manualOrganizer.request(id)).isEqualTo(1);
        watches.remove(id);assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_manual_inputs WHERE watch_id=?",Integer.class,id)).isZero();
    }
    @Test void manualExecutionDoesNotReplayAutomaticBaselineOrAdvanceEnabledSchedule() throws Exception {
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
        Path directory=Files.createTempDirectory(ROOT,"manual-baseline-").toRealPath();
        Files.writeString(directory.resolve("《存量手动》作者.txt"),"第一章\n自动忽略存量但手动可整理。");
        UUID id=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),60,true,com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.WATCH,"02:00","Asia/Shanghai"));
        watches.scanOnce(id);assertThat(watches.history(id)).isEmpty();
        var schedule=jdbc.queryForMap("SELECT enabled,initialized,next_scan_at,next_check_at FROM organizer_directory_watches WHERE id=?",id);
        assertThat(manualOrganizer.request(id)).isEqualTo(1);manualReady(id);manualOrganizer.process(id);
        assertThat(jdbc.queryForMap("SELECT enabled,initialized,next_scan_at,next_check_at FROM organizer_directory_watches WHERE id=?",id)).isEqualTo(schedule);
        UUID run=watches.history(id).get(0).runId();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        watches.scanOnce(id);assertThat(watches.history(id)).hasSize(1);watches.remove(id);
    }
    @Test void directoryWatchIgnoresInitialBacklogWaitsForStableNewFilesAndPersistsDeduplication() throws Exception {
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
        Path directory=Files.createTempDirectory(ROOT,"watch-");Files.writeString(directory.resolve("已有文件.txt"),"第一章\n原有内容不追溯");
        UUID watch=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),5,true,com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.WATCH,"02:00","Asia/Shanghai"));
        watches.scanOnce(watch);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",Integer.class,watch)).isZero();
        Path fresh=directory.resolve("《自动整理实测》隔离作者.txt");Files.writeString(fresh,"书名：自动整理实测\n作者：隔离作者\n第一章\n新增完整内容。");
        watches.scanOnce(watch);
        assertThat(watches.list().stream().filter(w->watch.equals(w.id())).findFirst().orElseThrow().waiting()).isEqualTo(1);
        Files.writeString(fresh,Files.readString(fresh)+"新增一行");
        watches.scanOnce(watch);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",Integer.class,watch)).isZero();
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP-INTERVAL '11 seconds' WHERE watch_id=? AND state='WAITING'",watch);
        watches.scanOnce(watch);
        UUID run=jdbc.queryForObject("SELECT run_id FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",UUID.class,watch);
        for(int i=0;i<100&&!runs.findById(run).orElseThrow().getStatus().isTerminal();i++)Thread.sleep(100);
        assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(runs.findById(run).orElseThrow().getTriggerType()).isEqualTo(com.unifiedmedia.cms.entity.RunTriggerType.WATCH);
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).hasSize(1);
        Files.writeString(fresh,"已提交文件发生变化，但不自动重跑");watches.scanOnce(watch);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",Integer.class,watch)).isEqualTo(1);
        assertThat(nodes.hasResourceReferences(sourceNode.getId())).isTrue();
        watches.remove(watch);assertThat(runs.existsById(run)).isTrue();assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).hasSize(1);
        assertThat(Files.exists(fresh)).isTrue();
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_AUTOMATIC_BROWSER",matches="1")
    void automaticOrganizerActualBrowserCreatesNativeRuleAndPublishesNewFile()throws Exception{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
        Path directory=Files.createTempDirectory(ROOT,"automatic-browser-").toRealPath();
        Files.writeString(directory.resolve("已有文件.txt"),"第一章\n已有文件不追溯。");
        var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
        var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.automatic-real.config.ts").directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-auto-real-browser.log").toFile());
        command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
        command.environment().put("CMS_AUTO_DIRECTORY",directory.toString());command.environment().put("CMS_AUTO_NODE",sourceNode.getId().toString());
        var process=command.start();try{assertThat(process.waitFor(130,java.util.concurrent.TimeUnit.SECONDS)).isTrue();if(process.exitValue()!=0)System.out.println("AUTO_BROWSER_FAILURE_STATE background="+org.springframework.test.util.ReflectionTestUtils.getField(watches,"backgroundEnabled")+" rule="+watches.list().stream().filter(w->w.path().equals(directory.toString())).findFirst());assertThat(process.exitValue()).isZero();}finally{if(process.isAlive()){process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();}}
        var rule=watches.list().stream().filter(w->w.path().equals(directory.toString())).findFirst().orElseThrow();
        assertThat(rule.enabled()).isFalse();assertThat(rule.triggerMode()).isEqualTo(com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.WATCH);assertThat(watches.history(rule.id())).singleElement().satisfies(h->assertThat(h.fileCount()).isEqualTo(3));
        UUID run=watches.history(rule.id()).get(0).runId();var task=tasks.findByRunIdOrderByCreatedAtAsc(run).get(0);
        assertThat(task.getStatus()).isEqualTo("SUCCESS");assertThat(task.getContentVersionId()).isNotNull();
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).hasSize(3).allSatisfy(t->assertThat(t.getStatus()).isEqualTo("SUCCESS"));
        assertThat(Files.readString(directory.resolve("已有文件.txt"))).isEqualTo("第一章\n已有文件不追溯。");
        assertThat(Files.readString(directory.resolve("《自动目录成品》测试作者.txt"))).contains("自动监听的正文内容");
        watches.remove(rule.id());assertThat(runs.existsById(run)).isTrue();
    }

    @Test void nativeDirectoryEventsEnterOrdinaryOrganizerAndRecoverAfterListenerRestart()throws Exception{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
        Path directory=Files.createTempDirectory(ROOT,"native-rule-");Files.writeString(directory.resolve("存量.txt"),"第一章\n不追溯。");
        var update=new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),5,true,com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.WATCH,"02:00","Asia/Shanghai");
        UUID rule=watches.save(update);watches.tick();
        Path fresh=directory.resolve("《真实监听整理》测试作者.txt");Files.writeString(fresh,"书名：真实监听整理\n作者：测试作者\n第一章\n这是新增文件的完整内容。");
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(40)).pollInterval(java.time.Duration.ofMillis(250)).untilAsserted(()->{watches.tick();assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",Integer.class,rule)).isEqualTo(1);});
        UUID run=jdbc.queryForObject("SELECT run_id FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",UUID.class,rule);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        assertThat(runs.findById(run).orElseThrow().getTriggerType()).isEqualTo(com.unifiedmedia.cms.entity.RunTriggerType.WATCH);
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).hasSize(1);assertThat(watches.history(rule)).hasSize(1);
        assertThat(Files.readString(fresh)).contains("这是新增文件的完整内容");
        directoryEvents.close();
        watches.tick();assertThat(watches.history(rule)).hasSize(1);
        watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(rule,sourceNode.getId(),directory.toString(),5,false,com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.WATCH,"02:00","Asia/Shanghai"));
        Files.writeString(directory.resolve("暂停新增.txt"),"第一章\n暂停时不处理");watches.tick();assertThat(watches.history(rule)).hasSize(1);
        watches.remove(rule);assertThat(runs.existsById(run)).isTrue();
    }

    @Test void cronPersistsPreviewsAndSubmitsNewStableFileThroughOrdinaryFlow()throws Exception{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
        var mode=com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.CRON;
        Path directory=Files.createTempDirectory(ROOT,"cron-rule-").toRealPath();
        Files.writeString(directory.resolve("存量.txt"),"第一章\n到计划时间也接管已有文件");
        String expression="0 */5 * * * *";
        UUID rule=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),0,false,mode,"02:00","Asia/Shanghai",expression));
        var saved=watches.list().stream().filter(w->w.id().equals(rule)).findFirst().orElseThrow();
        assertThat(saved.cronExpression()).isEqualTo(expression);assertThat(saved.enabled()).isFalse();
        assertThatThrownBy(()->watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(rule,sourceNode.getId(),directory.toString(),5,true,mode,"02:00","Asia/Shanghai","bad"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(watches.list().stream().filter(w->w.id().equals(rule)).findFirst().orElseThrow().enabled()).isFalse();
        {var client=java.net.http.HttpClient.newHttpClient();
            var req=java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+internetBrowserPort+"/api/organizer-directory-watches/schedule-preview")).header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"expression\":\"0 */5 * * * *\",\"timeZone\":\"Asia/Shanghai\"}")).build();
            var response=client.send(req,java.net.http.HttpResponse.BodyHandlers.ofString());assertThat(response.statusCode()).isEqualTo(200);assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.body()).get("nextRuns")).hasSize(5);
        }
        watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(rule,sourceNode.getId(),directory.toString(),5,true,mode,"02:00","Asia/Shanghai",expression));
        Path input=Files.writeString(directory.resolve("《Cron新书》测试作者.txt"),"书名：Cron新书\n作者：测试作者\n第一章\n只处理新增稳定文件");var original=Files.readAllBytes(input);
        watches.tick();assertThat(watches.history(rule)).isEmpty();
        jdbc.update("UPDATE organizer_directory_watches SET next_scan_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE id=?",rule);watches.tick();
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP-INTERVAL '11 seconds' WHERE watch_id=? AND state='WAITING'",rule);
        jdbc.update("UPDATE organizer_directory_watches SET next_check_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE id=?",rule);watches.tick();
        UUID run=jdbc.queryForObject("SELECT run_id FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED' AND path=?",UUID.class,rule,input.toString());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        assertThat(runs.findById(run).orElseThrow().getTriggerType()).isEqualTo(com.unifiedmedia.cms.entity.RunTriggerType.CRON);
        watches.tick();assertThat(watches.history(rule)).singleElement().satisfies(h->assertThat(h.fileCount()).isEqualTo(2));assertThat(Files.readAllBytes(input)).isEqualTo(original);
        watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(rule,sourceNode.getId(),directory.toString(),5,false,mode,"02:00","Asia/Shanghai",expression));
        watches.tick();assertThat(watches.history(rule)).hasSize(1);
    }

    @Test void dailyScheduleAndWebdavCapabilityUseTheSameOrdinaryFlow()throws Exception{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
        var remote=nodes.saveAndFlush(StorageNode.builder().name("定时远端能力").providerType("WEBDAV").connectionConfig("{}").build());
        assertThat(watches.capabilities(remote.getId()).modes()).doesNotContain(com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.WATCH);
        assertThatThrownBy(()->watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,remote.getId(),"/books",5,true,com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.WATCH,"02:00","Asia/Shanghai"))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不支持目录监听");
        assertThat(watches.capabilities(sourceNode.getId()).modes()).contains(com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.WATCH);
        Path directory=Files.createTempDirectory(ROOT,"daily-rule-");
        UUID rule=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),5,true,com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.DAILY,"02:00","Asia/Shanghai"));
        Files.writeString(directory.resolve("《定时整理》测试作者.txt"),"书名：定时整理\n作者：测试作者\n第一章\n定时内容");
        watches.tick();assertThat(watches.history(rule)).isEmpty();
        jdbc.update("UPDATE organizer_directory_watches SET next_scan_at=CURRENT_TIMESTAMP-INTERVAL '1 minute' WHERE id=?",rule);watches.tick();
        assertThat(watches.history(rule)).isEmpty();
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP-INTERVAL '11 seconds' WHERE watch_id=? AND state='WAITING'",rule);
        jdbc.update("UPDATE organizer_directory_watches SET next_check_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE id=?",rule);watches.tick();
        UUID run=jdbc.queryForObject("SELECT run_id FROM organizer_directory_observations WHERE watch_id=? AND state='SUBMITTED'",UUID.class,rule);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        assertThat(runs.findById(run).orElseThrow().getTriggerType()).isEqualTo(com.unifiedmedia.cms.entity.RunTriggerType.CRON);
        assertThat(watches.list().stream().filter(w->w.id().equals(rule)).findFirst().orElseThrow().nextScanAt()).isAfter(java.time.Instant.now());
        watches.tick();assertThat(watches.history(rule)).hasSize(1);watches.remove(rule);
    }

    @Test void webdavIntervalSubmitsOnlyTheStableSelectedFileThroughRealHttp()throws Exception{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var visible=new java.util.concurrent.atomic.AtomicBoolean(false);
        byte[] body="书名：远端自动整理\n作者：隔离作者\n第一章\n通过真实WebDAV请求读取的新文件。".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        server.createContext("/dav/",exchange->{
            if(exchange.getRequestMethod().equals("PROPFIND")){
                String children=visible.get()?"<d:response><d:href>/dav/new.txt</d:href><d:propstat><d:prop><d:getcontentlength>"+body.length+"</d:getcontentlength><d:getlastmodified>Fri, 16 Oct 2026 08:00:00 GMT</d:getlastmodified><d:resourcetype/></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>":"";
                byte[] xml=("<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>/dav/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"+children+"</d:multistatus>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/xml; charset=utf-8");exchange.sendResponseHeaders(207,xml.length);exchange.getResponseBody().write(xml);
            }else if(visible.get()&&exchange.getRequestURI().getPath().equals("/dav/new.txt")&&Set.of("GET","HEAD").contains(exchange.getRequestMethod())){
                exchange.getResponseHeaders().set("Content-Type","text/plain; charset=utf-8");exchange.getResponseHeaders().set("Content-Length",String.valueOf(body.length));
                exchange.sendResponseHeaders(200,exchange.getRequestMethod().equals("HEAD")?-1:body.length);if(exchange.getRequestMethod().equals("GET"))exchange.getResponseBody().write(body);
            }else exchange.sendResponseHeaders(404,-1);
            exchange.close();
        });server.start();
        UUID rule=null;
        try{
            var remote=nodes.saveAndFlush(StorageNode.builder().name("隔离DAV自动整理").providerType("WEBDAV").connectionConfig("{\"url\":\"http://127.0.0.1:"+server.getAddress().getPort()+"/dav/\"}").build());
            rule=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,remote.getId(),"/",5,true));
            visible.set(true);watches.scanOnce(rule);assertThat(watches.history(rule)).isEmpty();
            jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP-INTERVAL '11 seconds' WHERE watch_id=? AND state='WAITING'",rule);watches.scanOnce(rule);
            assertThat(watches.history(rule)).hasSize(1);UUID run=watches.history(rule).get(0).runId();
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
            assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).singleElement().satisfies(task->{assertThat(task.getContentVersionId()).isNotNull();assertThat(task.getFilePath()).isEqualTo("/new.txt");});
            watches.scanOnce(rule);assertThat(watches.history(rule)).hasSize(1);assertThat(visible.get()).isTrue();
        }finally{if(rule!=null)watches.remove(rule);server.stop(0);}
    }

    @Test void automaticBatchKeepsSuccessfulFailedAndPendingFilesIndependent() throws Exception {
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",true,"metadata.douban",false,"extension.text-cover.generate",false),"retries",0,"exhausted","continue","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary"))));
        var available=new HashMap<>(fixedPlugins.captureBookMetadata());var original=available.get("jjwxc");
        var provider=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(provider.declaration()).thenReturn(original.plugin().declaration());
        org.mockito.Mockito.when(provider.sourceId()).thenReturn("jjwxc");
        org.mockito.Mockito.when(provider.lookup(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation->{
            var request=(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input)invocation.getArgument(0);
            if(request.title().contains("需确认"))return new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                    com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
                    new SourceArbitrationRequest("jjwxc",request.title(),null,2,List.of("候选甲","候选乙"),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED));
            return new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
        });
        available.put("jjwxc",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability(original.pluginId(),original.version(),provider));
        org.mockito.Mockito.doReturn(available).when(fixedPlugins).captureBookMetadata();
        Path directory=Files.createTempDirectory(ROOT,"grouped-rule-").toRealPath();
        for(String title:List.of("正常甲","需确认","正常乙"))Files.writeString(directory.resolve(title+".txt"),"第一章\n合批隔离正文 "+title);
        Files.writeString(directory.resolve("损坏.epub"),"not an epub archive");
        UUID rule=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),5,true,com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.WATCH,"02:00","Asia/Shanghai","0 */5 * * * *",true));
        watches.scanOnce(rule);assertThat(watches.history(rule)).isEmpty();
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP-INTERVAL '11 seconds' WHERE watch_id=?",rule);
        watches.scanOnce(rule);
        assertThat(watches.history(rule)).singleElement().satisfies(h->assertThat(h.fileCount()).isEqualTo(4));
        UUID run=watches.history(rule).get(0).runId();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
                assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).extracting(PipelineTask::getStatus)
                        .containsExactlyInAnyOrder("SUCCESS","SUCCESS","FAILED","PENDING_ARBITRATION"));
        var stats=watches.list().stream().filter(w->w.id().equals(rule)).findFirst().orElseThrow();
        assertThat(stats.completed()).isEqualTo(2);assertThat(stats.attention()).isEqualTo(2);assertThat(stats.processing()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT job_id) FROM organizer_directory_observations WHERE watch_id=?",Integer.class,rule)).isEqualTo(1);
        watches.scanOnce(rule);assertThat(watches.history(rule)).hasSize(1);
        // A later eligible wave is a new batch, never appended to a suspended batch.
        Files.writeString(directory.resolve("后到.txt"),"第一章\n下一批正文");watches.scanOnce(rule);
        jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP-INTERVAL '11 seconds' WHERE watch_id=? AND state='WAITING'",rule);watches.scanOnce(rule);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->assertThat(watches.history(rule)).hasSize(2));
        assertThat(watches.history(rule)).extracting(com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.History::fileCount).containsExactlyInAnyOrder(4L,1L);
        var later=watches.history(rule).stream().filter(h->h.fileCount()==1).findFirst().orElseThrow().runId();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->assertThat(runs.findById(later).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        watches.remove(rule);assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).hasSize(4);
    }

    @Test void automaticBatchAndAllDedupReceiptsRollBackTogether() throws Exception {
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",false),"retries",0,"exhausted","continue"));
        Path directory=Files.createTempDirectory(ROOT,"batch-rollback-").toRealPath();var inputs=new ArrayList<VfsFile>();
        for(int i=0;i<2;i++){
            var file=Files.writeString(directory.resolve("回滚合批"+i+".txt"),"第一章\n事务回滚正文 "+i);
            inputs.add(VfsFile.builder().storageNodeId(sourceNode.getId()).remotePath(file.toString()).fileName(file.getFileName().toString()).format(MediaFormat.TXT).size(Files.size(file)).lastModifiedTime(Files.getLastModifiedTime(file).toMillis()).build());
        }
        UUID rule=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),5,false));
        long before=jdbc.queryForObject("SELECT count(*) FROM pipeline_jobs",Long.class);
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(status->{
            nodes.lockResourceConnection(sourceNode.getId()).orElseThrow();jdbc.queryForList("SELECT id FROM organizer_directory_watches WHERE id=? FOR UPDATE",UUID.class,rule);
            var batch=automaticBatches.submit(rule,sourceNode,directory.toString(),inputs,RunTriggerType.MANUAL);
            // A suspended parent must not classify not-yet-created sibling tasks as awaiting selection.
            jdbc.update("UPDATE pipeline_runs SET status='PENDING_ARBITRATION' WHERE id=?",batch.runId());
            var counts=watches.list().stream().filter(w->w.id().equals(rule)).findFirst().orElseThrow();
            assertThat(counts.processing()).isEqualTo(2);assertThat(counts.attention()).isZero();
            throw new IllegalStateException("fixture fail after all receipts written");
        })).hasMessage("fixture fail after all receipts written");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_jobs",Long.class)).isEqualTo(before);
        assertThat(watches.history(rule)).isEmpty();assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_directory_observations WHERE watch_id=?",Integer.class,rule)).isZero();
        assertThat(manualOrganizer.request(rule)).isEqualTo(2);manualReady(rule);manualOrganizer.process(rule);
        assertThat(watches.history(rule)).singleElement().satisfies(h->assertThat(h.fileCount()).isEqualTo(2));
        UUID run=watches.history(rule).get(0).runId();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        watches.remove(rule);
    }

    @Test void manualDirectoryExecutionGroupsTheFrozenSnapshotIntoOneBatch() throws Exception {
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",false),"retries",0,"exhausted","continue"));
        Path directory=Files.createTempDirectory(ROOT,"manual-grouped-").toRealPath();
        for(int i=0;i<3;i++)Files.writeString(directory.resolve("手动合批"+i+".txt"),"第一章\n手动合批正文 "+i);
        UUID rule=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),60,false));
        var schedule=jdbc.queryForMap("SELECT enabled,next_scan_at,next_check_at FROM organizer_directory_watches WHERE id=?",rule);
        assertThat(manualOrganizer.request(rule)).isEqualTo(3);
        Files.writeString(directory.resolve("点击后新增.txt"),"第一章\n不属于本次点击范围");
        manualReady(rule);manualOrganizer.process(rule);
        assertThat(watches.history(rule)).singleElement().satisfies(h->assertThat(h.fileCount()).isEqualTo(3));
        UUID run=watches.history(rule).get(0).runId();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).hasSize(3).allSatisfy(t->assertThat(t.getStatus()).isEqualTo("SUCCESS")));
        // 任务先落 SUCCESS、运行行随后终结；再次点击前必须等到 RUN 终态——
        // 忙等守卫以 pipeline_runs 状态为准（全套重负载下任务与运行终结之间存在窗口）。
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).untilAsserted(()->assertThat(runs.findById(run).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        assertThat(jdbc.queryForMap("SELECT enabled,next_scan_at,next_check_at FROM organizer_directory_watches WHERE id=?",rule)).isEqualTo(schedule);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_manual_inputs WHERE watch_id=?",Integer.class,rule)).isZero();
        assertThat(manualOrganizer.request(rule)).isEqualTo(1);watches.remove(rule);
    }

    @Test void directoryWatchIsDisabledUntilExplicitlyEnabledAndDuplicateDirectoryIsRejected() throws Exception {
        Path directory=Files.createTempDirectory(ROOT,"paused-watch-");
        var watchMode=com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Mode.WATCH;
        UUID watch=watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),5,false,watchMode,"02:00","Asia/Shanghai"));
        Files.writeString(directory.resolve("暂停期间.txt"),"第一章\n暂停时的内容");watches.scanOnce(watch);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM organizer_directory_observations WHERE watch_id=?",Integer.class,watch)).isZero();
        assertThatThrownBy(()->watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(null,sourceNode.getId(),directory.toString(),5,true))).isInstanceOf(IllegalArgumentException.class);
        watches.save(new com.unifiedmedia.cms.product.OrganizerDirectoryWatchService.Update(watch,sourceNode.getId(),directory.toString(),5,true,watchMode,"02:00","Asia/Shanghai"));
        assertThat(jdbc.queryForObject("SELECT state FROM organizer_directory_observations WHERE watch_id=?",String.class,watch)).isEqualTo("BASELINE");
        watches.remove(watch);
    }

    @Test void manualReadingFlagsPersistInSystemAndRejectStaleOrInvalidUpdates() throws Exception {
        String endpoint="/api/assets/"+asset.getId()+"/reading-status";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(endpoint)
            .contentType("application/json").content("{\"status\":\"reading\",\"expectedStatus\":\"none\"}"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(assets.findById(asset.getId()).orElseThrow().getReadingStatus()).isEqualTo("reading");
        assertThat(assetService.getAssetDetail(asset.getId()).getAsset().getReadingStatus()).isEqualTo("reading");
        assertThat(assetService.getAllAssetSummaries().stream().filter(a->asset.getId().equals(a.getId())).findFirst().orElseThrow().getReadingStatus()).isEqualTo("reading");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(endpoint)
            .contentType("application/json").content("{\"status\":\"done\",\"expectedStatus\":\"none\"}"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(endpoint)
            .contentType("application/json").content("{\"status\":\"price\",\"expectedStatus\":\"reading\"}"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertThat(assets.findById(asset.getId()).orElseThrow().getReadingStatus()).isEqualTo("reading");
    }

    @Test void explicitReprocessingUsesLatestDefaultsFreezesNewRunAndExecutesWholePipeline() throws Exception {
        var original=generatedCoverFixture();var oldRun=runs.findById(original.getRunId()).orElseThrow();
        var oldConfig=new java.util.LinkedHashMap<>(oldRun.getJobConfigsSnapshot());
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",1,"exhausted","continue"));
        var submitted=recordReprocessing.start("task",original.getId());
        assertThat(submitted.jobId()).isNotEqualTo(original.getJobId());assertThat(submitted.runId()).isNotEqualTo(original.getRunId());
        var fresh=runs.findById(submitted.runId()).orElseThrow();
        assertThat(fresh.getJobConfigsSnapshot()).containsEntry("product.fullReprocess",true);
        assertThat(((Map<?,?>)fresh.getJobConfigsSnapshot().get(com.unifiedmedia.cms.pipeline.payload.PipelineKeys.PRODUCT_OPTIONS)).get("retries")).isEqualTo(1);
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",2,"exhausted","continue"));
        jobService.executeRun(submitted.runId());
        var processed=tasks.findByJobIdOrderByCreatedAtAsc(submitted.jobId()).get(0);
        assertThat(processed.getStatus()).isEqualTo("SUCCESS");assertThat(processed.getAssetId()).isEqualTo(original.getAssetId());
        assertThat(processed.getContentVersionId()).isEqualTo(original.getContentVersionId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=?",Integer.class,processed.getId())).isZero();
        assertThat(processed.getOrganizationOutcome()).containsKeys("information","metadata","content","publication").doesNotContainKey("reused");
        assertThat(runs.findById(original.getRunId()).orElseThrow().getJobConfigsSnapshot()).isEqualTo(oldConfig);
        assertThat(((Map<?,?>)runs.findById(submitted.runId()).orElseThrow().getJobConfigsSnapshot().get(com.unifiedmedia.cms.pipeline.payload.PipelineKeys.PRODUCT_OPTIONS)).get("retries")).isEqualTo(1);
    }

    @Test void reprocessingSelectedRunDoesNotExpandIntoUnselectedSiblingFiles() throws Exception {
        var original = generatedCoverFixture();
        var old = runs.findById(original.getRunId()).orElseThrow();
        var sourcePath = Path.of(original.getFilePath());
        var sibling = Files.createTempFile(sourcePath.getParent(), "unselected-sibling-", ".txt");
        Files.writeString(sibling, "第一章\n没有选中的文件，不应被重新处理。");
        old.setInputPathSnapshot(sourcePath.getParent().toString());
        var config = new LinkedHashMap<>(old.getJobConfigsSnapshot());
        var selected = com.unifiedmedia.cms.product.SelectedOrganizerInputs.freeze(List.of(VfsFile.builder()
                .storageNodeId(old.getInputStorageNodeIdSnapshot()).remotePath(sourcePath.toString())
                .fileName(sourcePath.getFileName().toString()).format(MediaFormat.TXT).size(Files.size(sourcePath)).build()));
        config.put(com.unifiedmedia.cms.product.SelectedOrganizerInputs.KEY, selected);
        old.setJobConfigsSnapshot(config); runs.saveAndFlush(old);
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","continue"));
        var submitted = recordReprocessing.start("run", old.getId());
        var frozenSelection = runs.findById(submitted.runId()).orElseThrow().getJobConfigsSnapshot()
                .get(com.unifiedmedia.cms.product.SelectedOrganizerInputs.KEY);
        assertThat(com.unifiedmedia.cms.product.SelectedOrganizerInputs.restore(sourceNode, frozenSelection))
                .extracting(VfsFile::getRemotePath).containsExactly(sourcePath.toString());
        jobService.executeRun(submitted.runId());
        var completed = tasks.findByJobIdOrderByCreatedAtAsc(submitted.jobId());
        assertThat(completed).hasSize(1);
        assertThat(completed.get(0).getFilePath()).isEqualTo(sourcePath.toString());
        assertThat(completed.get(0).getStatus()).isEqualTo("SUCCESS");
        assertThat(Files.readString(sibling)).contains("没有选中的文件");
    }

    @Test void workDeletionFromRecordMayKeepHistoryAndNeverDeletesOriginal() throws Exception {
        var input=input("第一章\n保留历史的作品删除");var body=save(input);var task=deletionTask(input,body);
        var preview=recordDeletion.preview("task",task.getId());
        var result=recordDeletion.delete("task",task.getId(),new com.unifiedmedia.cms.service.RecordDeletionService.Selection(preview.token(),false,"WORK",false));
        assertThat(result.completed()).isTrue();assertThat(assets.findById(asset.getId())).isEmpty();assertThat(versions.findById(body)).isEmpty();
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssetId()).isNull();assertThat(runs.existsById(task.getRunId())).isTrue();
        assertThat(Files.exists(Path.of(input.file().getRemotePath()))).isTrue();
    }

    @Test void pendingDecisionCannotLoseItsBodyOrOriginalWhileItsTaskRecordIsKept() throws Exception {
        var input=input("第一章\n待裁决保护");var body=save(input);var task=deletionTask(input,body);
        task.setStatus("PENDING_ARBITRATION");tasks.saveAndFlush(task);
        var preview=recordDeletion.preview("task",task.getId());
        assertThatThrownBy(()->recordDeletion.delete("task",task.getId(),new com.unifiedmedia.cms.service.RecordDeletionService.Selection(preview.token(),false,"WORK",true)))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(tasks.existsById(task.getId())).isTrue();assertThat(versions.existsById(body)).isTrue();
        assertThat(Files.readString(Path.of(task.getFilePath()))).contains("待裁决保护");
    }

    PipelineTask deletionTask(Input input,UUID version) {
        var task=taskForAsset();
        var run=runs.findById(task.getRunId()).orElseThrow();run.setStatus(PipelineRunStatus.SUCCESS);
        run.setInputStorageNodeIdSnapshot(sourceNode.getId());runs.saveAndFlush(run);
        task.setStatus("SUCCESS");task.setFilePath(input.file().getRemotePath());task.setContentVersionId(version);
        task.setInputContentHash(DigestUtil.computeContentHash(Path.of(task.getFilePath())));
        return tasks.saveAndFlush(task);
    }

    @Test void recordScopeDeletesSelectedBodyButKeepsSiblingAndHistory() throws Exception {
        var input=input("第一章\n当前正文");var first=save(input);var second=save(input("第一章\n另一个正文"));
        service.select(asset.getId(),first);var task=deletionTask(input,first);
        var preview=recordDeletion.preview("task",task.getId());assertThat(preview.versionCount()).isEqualTo(2);
        var result=recordDeletion.delete("task",task.getId(),new com.unifiedmedia.cms.service.RecordDeletionService.Selection(preview.token(),false,"VERSION",false));
        assertThat(result.completed()).isTrue();assertThat(versions.findById(first)).isEmpty();assertThat(versions.findById(second)).isPresent();
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(second);
        assertThat(tasks.findById(task.getId()).orElseThrow().getContentVersionId()).isNull();
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(Files.exists(Path.of(input.file().getRemotePath()))).isTrue();
    }

    @Test void changedDeletionPreviewRefusesAllWrites() throws Exception {
        var input=input("第一章\n确认保护");var first=save(input);var task=deletionTask(input,first);
        var preview=recordDeletion.preview("task",task.getId());save(input("第一章\n弹窗后新增正文"));
        assertThatThrownBy(()->recordDeletion.delete("task",task.getId(),new com.unifiedmedia.cms.service.RecordDeletionService.Selection(preview.token(),true,"WORK",false)))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(tasks.existsById(task.getId())).isTrue();assertThat(assets.existsById(asset.getId())).isTrue();assertThat(versions.existsById(first)).isTrue();
    }

    @Test void missingOriginalRequiresSecondConfirmationButDoesNotBlockRecordOnlyDeletion() throws Exception {
        var input=input("第一章\n原件缺失");var first=save(input);var task=deletionTask(input,first);
        var preview=recordDeletion.preview("task",task.getId());Files.delete(Path.of(task.getFilePath()));
        var firstTry=recordDeletion.delete("task",task.getId(),new com.unifiedmedia.cms.service.RecordDeletionService.Selection(preview.token(),true,"NONE",true));
        assertThat(firstTry.completed()).isFalse();assertThat(firstTry.originalFailures()).hasSize(1);assertThat(tasks.existsById(task.getId())).isTrue();
        var continued=recordDeletion.delete("task",task.getId(),new com.unifiedmedia.cms.service.RecordDeletionService.Selection(preview.token(),true,"NONE",false));
        assertThat(continued.completed()).isTrue();assertThat(tasks.existsById(task.getId())).isFalse();assertThat(versions.existsById(first)).isTrue();
    }

    @Test void originalDeletionChecksActualInputHashAndNeverScansSiblingFiles() throws Exception {
        var input=input("第一章\n精确原件删除");var first=save(input);var task=deletionTask(input,first);
        Path sibling=ROOT.resolve(UUID.randomUUID()+".txt");Files.writeString(sibling,"保留邻近文件");
        var preview=recordDeletion.preview("task",task.getId());
        var result=recordDeletion.delete("task",task.getId(),new com.unifiedmedia.cms.service.RecordDeletionService.Selection(preview.token(),false,"NONE",true));
        assertThat(result.completed()).isTrue();assertThat(result.originalsDeleted()).isEqualTo(1);
        assertThat(Files.exists(Path.of(task.getFilePath()))).isFalse();assertThat(Files.readString(sibling)).isEqualTo("保留邻近文件");
        assertThat(tasks.existsById(task.getId())).isTrue();assertThat(versions.existsById(first)).isTrue();
    }

    @Test void changedOriginalIsKeptEvenWhenDeletionWasRequested() throws Exception {
        var input=input("第一章\n原始内容");var first=save(input);var task=deletionTask(input,first);
        var preview=recordDeletion.preview("task",task.getId());Files.writeString(Path.of(task.getFilePath()),"替换的其他内容");
        var result=recordDeletion.delete("task",task.getId(),new com.unifiedmedia.cms.service.RecordDeletionService.Selection(preview.token(),true,"NONE",true));
        assertThat(result.completed()).isFalse();assertThat(result.originalsDeleted()).isZero();
        assertThat(Files.readString(Path.of(task.getFilePath()))).isEqualTo("替换的其他内容");assertThat(tasks.existsById(task.getId())).isTrue();
    }
    @Autowired ResourceHealthService resourceHealth;
    @Autowired BookWorkMetadataRepository workMetadata;
    @Autowired BookWorkGroupService workGroups;
    @Autowired com.unifiedmedia.cms.content.cover.CoverBackgroundService coverBackgrounds;
    @Autowired BookContentCleanup backgroundRecovery;
    @Autowired com.unifiedmedia.cms.service.StorageService backgroundConnections;
    @Autowired com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock backgroundTargets;
    @Autowired com.unifiedmedia.cms.content.cover.CoverBackgroundStorage backgroundStorage;

    @Test void existingRemoteBackgroundGetsVerifiedLocalCopyWithoutChangingReferencedIdentity() throws Exception {
        var row=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"已有背景.png");
        var prepared=coverBackgrounds.read(row.id());var local=nodes.findById(row.storageNodeId()).orElseThrow();
        var remote=nodes.saveAndFlush(StorageNode.builder().name("隔离传输桩").providerType("WEBDAV").connectionConfig("{}").build());
        UUID oldJournal=artifactJournal(Path.of(row.address()));
        jdbc.update("UPDATE cover_background_resources SET storage_node_id=?,resource_root='/remote',resource_address='/remote/background.png' WHERE id=?",remote.getId(),row.id());
        jdbc.update("UPDATE trash_files SET storage_node_id=?,file_path='/remote/background.png' WHERE id=?",remote.getId(),oldJournal);
        var transport=org.mockito.Mockito.spy(backgroundStorage);
        org.mockito.Mockito.doAnswer(invocation->{
            StorageNode node=invocation.getArgument(0);
            return remote.getId().equals(node.getId())?prepared:invocation.callRealMethod();
        }).when(transport).read(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyInt(),org.mockito.ArgumentMatchers.anyInt());
        var location=org.mockito.Mockito.mock(BookContentLocation.class);
        org.mockito.Mockito.when(location.localBackgroundTarget()).thenReturn(new BookContentLocation.Target(local,row.root()));
        var migration=new com.unifiedmedia.cms.content.cover.CoverBackgroundService(location,transport,backgroundTargets,nodes,jdbc,manager,new com.fasterxml.jackson.databind.ObjectMapper(),backgroundReferences);
        migration.ensureLocal(row.id());
        assertThat(jdbc.queryForObject("SELECT storage_node_id FROM cover_background_resources WHERE id=?",UUID.class,row.id())).isEqualTo(local.getId());
        assertThat(coverBackgrounds.read(row.id()).hash()).isEqualTo(row.hash());
        assertThat(Files.readAllBytes(Path.of(row.address()))).isEqualTo(prepared.png());
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,oldJournal)).isEqualTo("PENDING");
    }

    byte[] backgroundUpload() throws Exception {
        var image = new java.awt.image.BufferedImage(80,50,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try { graphics.setColor(java.awt.Color.BLUE);graphics.fillRect(0,0,80,50); }
        finally { graphics.dispose(); }
        var bytes = new java.io.ByteArrayOutputStream();
        assertThat(javax.imageio.ImageIO.write(image,"png",bytes)).isTrue();image.flush();
        return bytes.toByteArray();
    }

    @Test void backgroundUploadPersistsNormalizedBytesAndProtectsAgainstCleanup() throws Exception {
        byte[] original = backgroundUpload();
        var row = coverBackgrounds.upload(new java.io.ByteArrayInputStream(original),"自定义背景.png");
        var read = coverBackgrounds.read(row.id());
        assertThat(read.hash()).isEqualTo(row.hash());
        assertThat(read.png()).isEqualTo(Files.readAllBytes(Path.of(row.address())));
        assertThat(read.sourceWidth()).isEqualTo(80);assertThat(read.sourceHeight()).isEqualTo(50);
        assertThat(row.root()).isEqualTo(ROOT.resolve("managed").toString());
        UUID journal = artifactJournal(Path.of(row.address()));
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,journal)).isEqualTo("RETAINED");
        jdbc.update("UPDATE trash_files SET status='PENDING' WHERE id=?",journal);
        assertThat(resourceCleanup.reclaim(journal)).isFalse();
        assertThat(Files.exists(Path.of(row.address()))).isTrue();
        assertThat(original).isEqualTo(backgroundUpload());
        assertThat(row.toString()).doesNotContain(row.address(),row.displayName(),row.hash());
    }

    @Test void backgroundReadDistinguishesCorruptionMissingAndOfflineRoot() throws Exception {
        var row = coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"背景.png");
        Path path = Path.of(row.address());byte[] saved = Files.readAllBytes(path);
        Files.writeString(path,"broken");
        assertBackgroundState(row.id(),com.unifiedmedia.cms.content.cover.CoverBackgroundStorage.ResourceException.State.CORRUPT);
        Files.write(path,saved);
        jdbc.update("UPDATE cover_background_resources SET resource_root=? WHERE id=?",ROOT.resolve("unavailable-"+UUID.randomUUID()).toString(),row.id());
        assertBackgroundState(row.id(),com.unifiedmedia.cms.content.cover.CoverBackgroundStorage.ResourceException.State.UNAVAILABLE);
        jdbc.update("UPDATE cover_background_resources SET resource_root=? WHERE id=?",row.root(),row.id());
        Files.delete(path);
        assertBackgroundState(row.id(),com.unifiedmedia.cms.content.cover.CoverBackgroundStorage.ResourceException.State.MISSING);
    }

    void assertBackgroundState(UUID id,com.unifiedmedia.cms.content.cover.CoverBackgroundStorage.ResourceException.State state) {
        assertThatThrownBy(()->coverBackgrounds.read(id)).isInstanceOfSatisfying(
                com.unifiedmedia.cms.content.cover.CoverBackgroundStorage.ResourceException.class,
                failure->{assertThat(failure.state()).isEqualTo(state);assertThat(failure.toString()).doesNotContain(ROOT.toString());});
    }

    @Test void backgroundAssociationRollbackLeavesRecoverablePhysicalWrite() throws Exception {
        String name="rollback-"+UUID.randomUUID();
        jdbc.execute("ALTER TABLE cover_background_resources ADD CONSTRAINT fixture_background_rollback CHECK (display_name <> '"+name+"')");
        Set<UUID> before = new HashSet<>(jdbc.queryForList("SELECT id FROM trash_files",UUID.class));
        try {
            assertThatThrownBy(()->coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),name))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        } finally {jdbc.execute("ALTER TABLE cover_background_resources DROP CONSTRAINT fixture_background_rollback");}
        var journal = jdbc.queryForList("SELECT id FROM trash_files",UUID.class).stream().filter(id->!before.contains(id)).toList();
        assertThat(journal).hasSize(1);
        UUID id=journal.get(0);
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,id)).isEqualTo("PENDING");
        String address=jdbc.queryForObject("SELECT file_path FROM trash_files WHERE id=?",String.class,id);
        assertThat(Files.exists(Path.of(address))).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cover_background_resources WHERE resource_address=?",Long.class,address)).isZero();
        assertThat(resourceCleanup.reclaim(id)).isTrue();
        assertThat(Files.exists(Path.of(address))).isFalse();
    }

    @Test void backgroundStartupRecoveryKeepsOwnedResourceAndReclaimsOnlyOrphan() throws Exception {
        var row = coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"恢复背景.png");
        UUID owned=artifactJournal(Path.of(row.address()));
        jdbc.update("UPDATE trash_files SET status='STAGED' WHERE id=?",owned);
        Path orphan=artifact(".png");UUID pending=UUID.randomUUID();
        jdbc.update("INSERT INTO trash_files(id,storage_node_id,file_path,source,status,expected_content_hash,created_at) VALUES(?,?,?,'MANAGED_ARTIFACT','STAGED',?,CURRENT_TIMESTAMP)",
                pending,sourceNode.getId(),orphan.toString(),DigestUtil.computeContentHash(orphan));
        backgroundRecovery.recoverIncompleteWrites();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,owned)).isEqualTo("RETAINED");
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,pending)).isEqualTo("PENDING");
        assertThat(resourceCleanup.reclaim(pending)).isTrue();
        assertThat(Files.exists(Path.of(row.address()))).isTrue();assertThat(Files.exists(orphan)).isFalse();
    }

    @Test void localAliasToOwnedBackgroundCannotBeReclaimed() throws Exception {
        var row=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"别名背景.png");
        Path alias=ROOT.resolve("background-alias-"+UUID.randomUUID()+".png");Files.createLink(alias,Path.of(row.address()));
        UUID journal=UUID.randomUUID();
        jdbc.update("INSERT INTO trash_files(id,storage_node_id,file_path,source,status,expected_content_hash,created_at) VALUES(?,?,?,'MANAGED_ARTIFACT','PENDING',?,CURRENT_TIMESTAMP)",
                journal,sourceNode.getId(),alias.toString(),row.hash());
        assertThat(resourceCleanup.reclaim(journal)).isFalse();
        assertThat(Files.exists(alias)).isTrue();assertThat(Files.exists(Path.of(row.address()))).isTrue();
    }

    @Test void backgroundAloneProtectsStorageConnectionAndUploadRejectsOuterTransaction() throws Exception {
        var row=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"连接背景.png");
        var node=nodes.saveAndFlush(StorageNode.builder().name("background-only-"+UUID.randomUUID()).providerType("LOCAL")
                .connectionConfig("{}").isReadonly(false).isMaintaining(false).build());
        assertThat(nodes.hasResourceReferences(node.getId())).isFalse();
        jdbc.update("UPDATE cover_background_resources SET storage_node_id=? WHERE id=?",node.getId(),row.id());
        assertThat(nodes.hasResourceReferences(node.getId())).isTrue();
        assertThat(coverBackgrounds.read(row.id()).hash()).isEqualTo(row.hash());
        long count=jdbc.queryForObject("SELECT count(*) FROM trash_files",Long.class);
        byte[] upload=backgroundUpload();
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->{
            coverBackgrounds.upload(new java.io.ByteArrayInputStream(upload),"非法事务背景.png");
        })).isInstanceOf(IllegalStateException.class).hasMessageContaining("独立提交边界");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files",Long.class)).isEqualTo(count);
    }

    @Test void fixedPlansAloneProtectStorageConnectionsAndCoverBackgrounds() throws Exception {
        var node=nodes.saveAndFlush(StorageNode.builder().name("fixed-plan-only-"+UUID.randomUUID()).providerType("LOCAL")
                .connectionConfig("{}").isReadonly(false).isMaintaining(false).build());
        var background=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"固定计划引用.png");
        var job=jobs.saveAndFlush(PipelineJob.builder().name("固定计划引用检查").build());
        var run=runs.saveAndFlush(PipelineRun.builder().jobId(job.getId()).status(PipelineRunStatus.SUCCESS).build());
        assertThat(nodes.hasResourceReferences(node.getId())).isFalse();
        // Only these allowlisted columns are interpolated. Each case has no input/config/asset reference.
        for(var target:List.of(new String[]{"pipeline_jobs","book_request",job.getId().toString()},
                new String[]{"pipeline_jobs","book_operation",job.getId().toString()},
                new String[]{"pipeline_runs","book_plan",run.getId().toString()},
                new String[]{"pipeline_runs","book_operation",run.getId().toString()})) {
            UUID rowId=UUID.fromString(target[2]);
            String sql="UPDATE "+target[0]+" SET "+target[1]+"=?::jsonb WHERE id=?";
            String plan=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                    Map.of("publication",Map.of("outputStorage",node.getId(),"style",Map.of("backgroundId",background.id()))));
            try {
                jdbc.update(sql,plan,rowId);
                assertThat(nodes.hasResourceReferences(node.getId())).as(target[1]).isTrue();
                assertThat(backgroundReferences.usage(background.id()).inUse()).as(target[1]).isTrue();
                assertThatThrownBy(()->backgroundConnections.updateNode(node.getId(),null,"S3",Map.of(),null,null,null))
                        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("不能更换");
                assertThatThrownBy(()->backgroundConnections.deleteNode(node.getId()))
                        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("受管资源");
                assertThatThrownBy(()->coverBackgrounds.remove(background.id()))
                        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("仍被");
            } finally { jdbc.update(sql,null,rowId); }
            assertThat(nodes.hasResourceReferences(node.getId())).isFalse();
            assertThat(backgroundReferences.usage(background.id()).inUse()).isFalse();
        }
    }

    @Test void backgroundStagedWriteProtectsConnectionBeforeResourceAssociation() {
        var node=nodes.saveAndFlush(StorageNode.builder().name("staged-background-"+UUID.randomUUID()).providerType("LOCAL")
                .connectionConfig("{}").isReadonly(false).isMaintaining(false).build());
        UUID journal=UUID.randomUUID();
        jdbc.update("INSERT INTO trash_files(id,storage_node_id,file_path,source,status,expected_content_hash,created_at) VALUES(?,?,?,'MANAGED_ARTIFACT','STAGED',?,CURRENT_TIMESTAMP)",
                journal,node.getId(),ROOT.resolve("staged-background-"+journal+".png").toString(),"a".repeat(64));
        assertThat(nodes.hasResourceReferences(node.getId())).isTrue();
        assertThatThrownBy(()->backgroundConnections.updateNode(node.getId(),null,"S3",Map.of(),null,null,null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("不能更换");
        assertThatThrownBy(()->backgroundConnections.deleteNode(node.getId()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("受管资源");
        assertThat(nodes.findById(node.getId())).isPresent();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,journal)).isEqualTo("STAGED");
    }

    @Test void backgroundConnectionDriftBeforeJournalStopsPhysicalWrite() throws Exception {
        var node=nodes.saveAndFlush(StorageNode.builder().name("drift-background-"+UUID.randomUUID()).providerType("LOCAL")
                .connectionConfig("{}").isReadonly(false).isMaintaining(false).build());
        var chosen=org.mockito.Mockito.mock(BookContentLocation.class);
        Path target=ROOT.resolve("background-drift-"+UUID.randomUUID());
        org.mockito.Mockito.when(chosen.localBackgroundTarget()).thenReturn(new BookContentLocation.Target(node,target.toString()));
        jdbc.update("UPDATE storage_nodes SET connection_config='{" + "\"fixture\":\"changed\"}'::jsonb WHERE id=?",node.getId());
        var subject=new com.unifiedmedia.cms.content.cover.CoverBackgroundService(chosen,backgroundStorage,backgroundTargets,nodes,jdbc,manager,
                new com.fasterxml.jackson.databind.ObjectMapper(),backgroundReferences);
        assertThatThrownBy(()->subject.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"漂移背景.png"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("已改变");
        assertThat(Files.exists(target)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE storage_node_id=?",Long.class,node.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cover_background_resources WHERE storage_node_id=?",Long.class,node.getId())).isZero();
    }

    @Test void sameTitleAuthorSuggestionsNeverAssociateAndExcludeAmbiguousOrAlreadyGroupedBooks() throws Exception {
        String title="同原作候选"+UUID.randomUUID();
        var ids=new ArrayList<UUID>();
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(s->{
        var anchor=versionMetadata.ensure(assets.lockContentOwner(asset.getId()).orElseThrow());anchor.setTitle(title);anchor.setAuthors(List.of("作者甲","作者乙"));workMetadata.saveAndFlush(anchor);
        for(int i=0;i<4;i++) {
            var candidate=assets.saveAndFlush(Asset.builder().title(title).mediaType("BOOK").build());
            var data=versionMetadata.ensure(candidate);data.setTitle(i==2?title+"第二版":title);
            data.setAuthors(i==1?List.of("其他作者"):List.of("作者乙","作者甲"));data.setPublisher("独立出版社"+i);data.setIsbn(i==0?"9780306406157":"9780131103627");
            workMetadata.saveAndFlush(data);ids.add(candidate.getId());
        }
        });
        workGroups.associate(asset.getId(),ids.get(3),null,0);
        var before=workGroups.view(asset.getId());
        assertThat(workGroups.suggestions(asset.getId())).extracting(BookWorkGroupService.Member::id).containsExactly(ids.get(0));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/"+asset.getId()+"/work-group/suggestions"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].id").value(ids.get(0).toString()));
        assertThat(workGroups.view(asset.getId())).isEqualTo(before);assertThat(workGroups.view(ids.get(0)).id()).isNull();
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).isEmpty();
        var anchor=workMetadata.findById(asset.getId()).orElseThrow();anchor.setAuthors(List.of());workMetadata.saveAndFlush(anchor);
        assertThat(workGroups.suggestions(asset.getId())).isEmpty();
    }

    @Test void associatedPublicationWorksKeepIndependentMetadataAndRememberBothLevelsOfSelection() throws Exception {
        var first=save(input("第一章\n出版条目甲正文"));var second=save(input("第一章\n出版条目甲第二正文"));
        var other=assets.saveAndFlush(Asset.builder().title("同小说出版条目乙").mediaType("BOOK").build());
        var incoming=input("第一章\n出版条目乙正文");
        var otherBody=service.store(other.getId(),incoming.file(),incoming.doc(),incoming.catalog(),ResolvedMetadata.of(Map.of("publisher",FieldValue.of("出版社乙",Confidence.HIGH))));
        service.select(asset.getId(),second);
        var group=workGroups.associate(asset.getId(),other.getId(),null,0);
        assertThat(group.members()).extracting(BookWorkGroupService.Member::id).containsExactlyInAnyOrder(asset.getId(),other.getId());
        group=workGroups.select(asset.getId(),other.getId(),group.id(),group.revision());
        assertThat(workGroups.view(asset.getId()).selectedAssetId()).isEqualTo(other.getId());
        assertThat(assetService.getAllAssetSummaries()).extracting(summary->summary.getId()).contains(other.getId()).doesNotContain(asset.getId());
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(first);edit.setTitle("甲的人工名字");
        assetService.updateAssetFull(asset.getId(),edit);
        assertThat(assetService.getAssetDetail(other.getId(),otherBody).getEffectiveTitle()).isEqualTo("同小说出版条目乙");
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(second);
        assertThat(service.load(asset.getId(),first).document().content()).contains("条目甲正文");
        assertThat(service.load(other.getId(),otherBody).document().content()).contains("条目乙正文");
        assertThat(workGroups.view(asset.getId()).selectedAssetId()).isEqualTo(other.getId());
    }

    @Test void publicationGroupMergeIsFlatDetachAndDeletionNeverDeleteSiblingWorksOrBodies() throws Exception {
        var sourceBody=save(input("第一章\n归组仍独立"));
        var others=new ArrayList<Asset>();
        for(String title:List.of("出版条目乙","出版条目丙","出版条目丁")) others.add(assets.saveAndFlush(Asset.builder().title(title).mediaType("BOOK").build()));
        var first=workGroups.associate(asset.getId(),others.get(0).getId(),null,0);
        var second=workGroups.associate(others.get(1).getId(),others.get(2).getId(),null,0);
        var merged=workGroups.associate(asset.getId(),others.get(1).getId(),first.id(),first.revision());
        assertThat(merged.members()).hasSize(4);assertThat(merged.selectedAssetId()).isEqualTo(asset.getId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_work_groups WHERE id=?",Integer.class,second.id())).isZero();
        assertThatThrownBy(()->workGroups.detach(asset.getId(),first.id(),first.revision())).hasMessageContaining("已变化");
        workGroups.detach(others.get(0).getId(),merged.id(),merged.revision());
        assertThat(workGroups.view(others.get(0).getId()).id()).isNull();
        assetService.deleteAsset(asset.getId());
        for(var other:others) assertThat(assets.existsById(other.getId())).isTrue();
        assertThat(versions.existsById(sourceBody)).isFalse();
        assertThat(workGroups.view(others.get(1).getId()).members()).hasSize(2);
    }

    @Test void workGroupHttpRejectsMissingOrNegativeRevisionAndMissingTargetsWithoutMutation() throws Exception {
        var target=assets.saveAndFlush(Asset.builder().title("关联目标").mediaType("BOOK").build());
        String base="/api/assets/"+asset.getId()+"/work-group";
        var invalidRequests=Map.of(
                base,List.of("{\"targetId\":\""+target.getId()+"\"}",
                        "{\"targetId\":\""+target.getId()+"\",\"expectedRevision\":-1}","{\"expectedRevision\":0}"),
                base+"/selection",List.of("{\"assetId\":\""+asset.getId()+"\"}","{\"expectedRevision\":0}"),
                base+"/detach",List.of("{}","{\"expectedRevision\":-1}"));
        for(var entry:invalidRequests.entrySet()) for(String body:entry.getValue()) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(entry.getKey())
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        }
        assertThat(workGroups.view(asset.getId()).id()).isNull();
        assertThat(workGroups.view(target.getId()).id()).isNull();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"targetId\":\""+target.getId()+"\",\"expectedRevision\":0}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(workGroups.view(asset.getId()).members()).hasSize(2);
    }

    @Test void batchWorkAssociationIsFlatAtomicAndDoesNotChangeMetadataOrBodies() throws Exception {
        var body=save(input("第一章\n批量关联不迁移正文"));
        var second=assets.saveAndFlush(Asset.builder().title("出版图书乙").mediaType("BOOK").build());
        var third=assets.saveAndFlush(Asset.builder().title("出版图书丙").mediaType("BOOK").build());
        var fourth=assets.saveAndFlush(Asset.builder().title("出版图书丁").mediaType("BOOK").build());
        var otherGroup=workGroups.associate(third.getId(),fourth.getId(),null,0);
        var result=workGroups.associateBatch(asset.getId(),List.of(
                new BookWorkGroupService.RevisionSnapshot(asset.getId(),null,0),
                new BookWorkGroupService.RevisionSnapshot(second.getId(),null,0),
                new BookWorkGroupService.RevisionSnapshot(third.getId(),otherGroup.id(),otherGroup.revision())));
        assertThat(result.members()).extracting(BookWorkGroupService.Member::id).containsExactlyInAnyOrder(asset.getId(),second.getId(),third.getId(),fourth.getId());
        assertThat(versions.findById(body).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(assets.findById(second.getId()).orElseThrow().getTitle()).isEqualTo("出版图书乙");
        assertThat(service.load(asset.getId(),body).document().content()).contains("批量关联不迁移正文");
    }

    @Test void batchAssociationRejectsStaleTargetBeforeAssociatingAnyWorks() {
        var second=assets.saveAndFlush(Asset.builder().title("批量乙").mediaType("BOOK").build());
        var third=assets.saveAndFlush(Asset.builder().title("批量丙").mediaType("BOOK").build());
        var fourth=assets.saveAndFlush(Asset.builder().title("批量丁").mediaType("BOOK").build());
        workGroups.associate(third.getId(),fourth.getId(),null,0);
        assertThatThrownBy(()->workGroups.associateBatch(asset.getId(),List.of(
                new BookWorkGroupService.RevisionSnapshot(asset.getId(),null,0),
                new BookWorkGroupService.RevisionSnapshot(second.getId(),null,0),
                new BookWorkGroupService.RevisionSnapshot(third.getId(),null,0))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("已变化");
        assertThat(workGroups.view(asset.getId()).id()).isNull();assertThat(workGroups.view(second.getId()).id()).isNull();
        assertThat(workGroups.view(third.getId()).members()).hasSize(2);
    }

    @Test void batchAssociationHttpRequiresEveryMemberRevision() throws Exception {
        var other=assets.saveAndFlush(Asset.builder().title("批量接口目标").mediaType("BOOK").build());
        String endpoint="/api/assets/"+asset.getId()+"/work-group/batch";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(endpoint)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"members\":[{\"assetId\":\""+asset.getId()+"\",\"revision\":0},{\"assetId\":\""+other.getId()+"\"}]}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertThat(workGroups.view(asset.getId()).id()).isNull();assertThat(workGroups.view(other.getId()).id()).isNull();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(endpoint)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"members\":[{\"assetId\":\""+asset.getId()+"\",\"revision\":0},{\"assetId\":\""+other.getId()+"\",\"revision\":0}]}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(workGroups.view(asset.getId()).members()).hasSize(2);
    }

    @Test void addingAStandaloneWorkToAnExistingGroupKeepsItsManualWorkSelection() {
        var first=assets.saveAndFlush(Asset.builder().title("已有关联甲").mediaType("BOOK").build());
        var selected=assets.saveAndFlush(Asset.builder().title("人工选用乙").mediaType("BOOK").build());
        var original=workGroups.associate(first.getId(),selected.getId(),null,0);
        original=workGroups.select(first.getId(),selected.getId(),original.id(),original.revision());
        var enlarged=workGroups.associate(asset.getId(),first.getId(),null,0);
        assertThat(enlarged.id()).isEqualTo(original.id());assertThat(enlarged.selectedAssetId()).isEqualTo(selected.getId());
        assertThat(enlarged.members()).hasSize(3);
        assertThat(jdbc.queryForObject("SELECT selection_manual FROM book_work_groups WHERE id=?",Boolean.class,enlarged.id())).isTrue();
    }

    @Test void workMetadataIsSharedByBodiesButTheirContentAndSelectionStayIndependent() throws Exception {
        var first=save(input("第一章\n原始正文。"));var second=save(input("第一章\n另外一份更长正文。"));
        var firstBefore=versions.findById(first).orElseThrow();var secondBefore=versions.findById(second).orElseThrow();
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(first);
        edit.setExpectedRowVersion(firstBefore.getRowVersion());edit.setTitle("同一作品的新名字");edit.setSummary("共用简介");
        edit.setCreators(List.of(new com.unifiedmedia.cms.dto.AssetUpdateFullRequest.CreatorRef("共用作者","AUTHOR")));
        edit.setTagNames(List.of("共用标签"));edit.setLockedFields("[\"title\"]");
        assetService.updateAssetFull(asset.getId(),edit);
        for(UUID body:List.of(first,second)) {
            var detail=assetService.getAssetDetail(asset.getId(),body);
            assertThat(detail.getEffectiveTitle()).isEqualTo("同一作品的新名字");
            assertThat(detail.getEffectiveSummary()).isEqualTo("共用简介");
            assertThat(detail.getCreators()).extracting(c->c.getName()).containsExactly("共用作者");
            assertThat(detail.getTags()).extracting(t->t.getName()).containsExactly("共用标签");
            assertThat(detail.getAsset().getLockedFields()).contains("title");
        }
        assertThat(service.load(asset.getId(),first).document().content()).contains("原始正文");
        assertThat(service.load(asset.getId(),second).document().content()).contains("另外一份");
        assertThat(versions.findById(first).orElseThrow().getBodyRowVersion()).isEqualTo(firstBefore.getBodyRowVersion());
        assertThat(versions.findById(second).orElseThrow().getBodyRowVersion()).isEqualTo(secondBefore.getBodyRowVersion());
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(first);
        service.select(asset.getId(),second);
        assertThat(assetService.getAssetDetail(asset.getId()).getEffectiveTitle()).isEqualTo("同一作品的新名字");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_work_metadata WHERE asset_id=?",Integer.class,asset.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_name='asset_content_versions' AND column_name IN ('title_override','authors','isbn','publisher')",Integer.class)).isZero();
    }

    @Test void workEditInvalidatesSiblingEditorAndNeverChangesAnotherPublicationWork() throws Exception {
        var first=save(input("第一章\n同作品第一份"));var second=save(input("第一章\n同作品第二份"));
        var other=assets.saveAndFlush(Asset.builder().title("另一出版社的独立条目").mediaType("BOOK").build());
        var incoming=input("第一章\n独立出版正文");
        var otherBody=service.store(other.getId(),incoming.file(),incoming.doc(),incoming.catalog(),ResolvedMetadata.of(Map.of("publisher",FieldValue.of("出版社乙",Confidence.HIGH))));
        long siblingRevision=versions.findById(second).orElseThrow().getRowVersion();
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(first);edit.setTitle("本作品资料改了");edit.setPublisher("人工出版社");
        assetService.updateAssetFull(asset.getId(),edit);
        edit.setContentVersionId(second);edit.setExpectedRowVersion(siblingRevision);edit.setTitle("过期编辑不得覆盖");
        assertThatThrownBy(()->assetService.updateAssetFull(asset.getId(),edit)).hasMessageContaining("已变化");
        assertThat(assetService.getAssetDetail(other.getId(),otherBody).getEffectiveTitle()).isEqualTo("另一出版社的独立条目");
        assertThat(assetService.getAssetDetail(other.getId(),otherBody).getBookDetail().getPublisher()).isEqualTo("出版社乙");
        assertThat(assetService.getAssetDetail(asset.getId(),second).getEffectiveTitle()).isEqualTo("本作品资料改了");
    }

    @Test void metadataOnlyWorkCanBeEditedReadAndFoundWithoutCreatingABody() {
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setTitle("无正文但有资料");edit.setPublisher("出版社");edit.setIsbn("978-fixture");
        edit.setCreators(List.of(new com.unifiedmedia.cms.dto.AssetUpdateFullRequest.CreatorRef("作者","AUTHOR")));
        assetService.updateAssetFull(asset.getId(),edit);
        var detail=assetService.getAssetDetail(asset.getId());
        assertThat(detail.getContentVersionId()).isNull();assertThat(detail.getEffectiveTitle()).isEqualTo("无正文但有资料");
        assertThat(detail.getBookDetail().getPublisher()).isEqualTo("出版社");
        assertThat(detail.getCreators()).extracting(c->c.getName()).containsExactly("作者");
        assertThat(assets.findByVersionIdentifier("isbn","978-fixture",UUID.randomUUID())).extracting(Asset::getId).contains(asset.getId());
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).isEmpty();
        edit.setExpectedRowVersion(detail.getContentVersionRevision());edit.setSummary("新简介");assetService.updateAssetFull(asset.getId(),edit);
        assertThat(assetService.getAssetDetail(asset.getId()).getEffectiveSummary()).isEqualTo("新简介");
    }

    @Test void deletingOneBodyKeepsTheSharedCoverAndWorkMetadata() throws Exception {
        var task=generatedCoverFixture();UUID owner=task.getAssetId(),first=task.getContentVersionId();
        var incoming=input("第一章\n留下来的正文");
        var second=service.store(owner,incoming.file(),incoming.doc(),incoming.catalog(),ResolvedMetadata.of(Map.of()));
        var cover=versions.findById(first).orElseThrow().getCoverAttachmentId();
        assertThat(cover).isNotNull();service.select(owner,second);service.removeVersion(owner,first);
        assertThat(attachments.findById(cover)).isPresent();
        assertThat(assetService.getAssetDetail(owner,second).getAttachments()).extracting(a->a.getId()).contains(cover);
        assertThat(versions.findById(second).orElseThrow().getCoverAttachmentId()).isEqualTo(cover);
        assertThat(workMetadata.existsById(owner)).isTrue();assertThat(service.load(owner,second)).isNotNull();
    }

    @Test void workEditRefreshesAllExistingEpubsButDoesNotCreateFormatsForAnotherBody() throws Exception {
        var first=save(input("第一章\n正文甲"));var second=save(input("第一章\n正文乙"));var third=save(input("第一章\n正文丙"));
        var runIds=new HashMap<UUID,UUID>();
        for(UUID id:List.of(first,second)) {var run=conversions.convert(asset.getId(),id,"EPUB");conversionExecutor.executeRun(run.runId());awaitConversion(run.runId());runIds.put(id,run.runId());}
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(first);edit.setTitle("三份正文的统一书名");
        assetService.updateAssetFull(asset.getId(),edit);
        assertThat(conversionRefresh.pending()).filteredOn(i->i.assetId().equals(asset.getId())).extracting(BookConversionRefreshQueue.Intent::versionId)
                .containsExactlyInAnyOrder(first,second);
        assertThat(conversionRefresh.existingFormats(third)).isEmpty();
        assertThat(formatDownloads.status(asset.getId(),second,"EPUB",runIds.get(second)).status()).isEqualTo("OUTDATED");
    }

    @Test void centralMissingEpubRepairUsesExistingConversionRunAndKeepsEdition() throws Exception {
        var input=input("第一章\n派生文件缺失不丢正文。");var id=save(input);
        var initial=conversions.convert(asset.getId(),id,"EPUB");jobService.executeRun(initial.runId());
        var epub=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        Files.delete(Path.of(epub.getRemotePath()));
        var ref=new ResourceHealthService.Ref(asset.getId(),id,epub.getId(),"GENERATED");
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/resources/health/check")
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("repair",true,"resources",List.of(ref)))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        var result=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString()).path("results").get(0);
        assertThat(result.path("repaired").asBoolean()).isFalse();
        var runId=UUID.fromString(result.path("runId").asText());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
            assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        var repaired=resourceHealth.list("","ALL",0,100).items().stream().filter(i->id.equals(i.versionId())&&"GENERATED".equals(i.kind())).findFirst().orElseThrow();
        assertThat(resourceHealth.check(new ResourceHealthService.Ref(asset.getId(),id,repaired.resourceId(),"GENERATED"),false).state()).isEqualTo("AVAILABLE");
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(1);
        assertThat(service.load(asset.getId(),id).document()).isEqualTo(input.doc());
    }

    @Test void centralRepairRestoresMissingGeneratedCoverWithoutChangingItsStyleOrText() throws Exception {
        var task=generatedCoverFixture();var version=versions.findById(task.getContentVersionId()).orElseThrow();
        var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow();
        Files.delete(Path.of(image.getRelativePath()));
        var request=Map.of("repair",true,"resources",List.of(new ResourceHealthService.Ref(task.getAssetId(),version.getId(),image.getId(),"IMAGE")));
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/resources/health/check")
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(request)))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        var json=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        var runId=UUID.fromString(json.path("results").get(0).path("runId").asText());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
            assertThat(runs.findById(runId).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        var restored=attachments.findById(versions.findById(version.getId()).orElseThrow().getCoverAttachmentId()).orElseThrow();
        assertThat(restored.getContentHash()).isEqualTo(image.getContentHash());
        assertThat(restored.getGeneratedCoverLayout()).isEqualTo(image.getGeneratedCoverLayout());
        assertThat(Files.exists(Path.of(restored.getRelativePath()))).isTrue();
        assertThat(resourceHealth.check(new ResourceHealthService.Ref(task.getAssetId(),version.getId(),restored.getId(),"IMAGE"),false).state()).isEqualTo("AVAILABLE");
    }

    @Test void incompleteCrossPathResultKeepsEditionAndSchedulesMissingGeneratedCoverInsteadOfSkipping() throws Exception {
        var first=generatedCoverFixture();var version=versions.findById(first.getContentVersionId()).orElseThrow();
        var cover=attachments.findById(version.getCoverAttachmentId()).orElseThrow();Files.delete(Path.of(cover.getRelativePath()));
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(version.getId());
        edit.setTitle("锁定的人工名称");edit.setLockedFields("[\"title\"]");assetService.updateAssetFull(first.getAssetId(),edit);
        var target=ROOT.resolve(UUID.randomUUID()+"-alias.txt");Files.copy(Path.of(first.getFilePath()),target);
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("缺封面补救",
            new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),target.toString()),
            Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",true),Map.of("extension.text-cover.generate",Map.of("coverLayout","TOP_CENTER","coverPalette","SAND"))));
        jobService.executeRun(submitted.runId());var task=tasks.findByJobIdOrderByCreatedAtAsc(submitted.jobId()).get(0);
        assertThat(task.getContentVersionId()).isEqualTo(version.getId());assertThat(task.getStatus()).isEqualTo("WARN");
        assertThat(task.getErrorMessage()).contains("资源检查");assertThat(task.getContentVersionSnapshot()).containsEntry("reused",false);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(first.getAssetId())).hasSize(1);
        assertThat(versions.findById(version.getId()).orElseThrow().getTitleOverride()).isEqualTo("锁定的人工名称");
        assertThat(jdbc.queryForObject("SELECT requested>handled FROM book_cover_refresh WHERE asset_id=?",Boolean.class,version.getAssetId())).isTrue();
        generatedCoverWorker.drain();var intent=generatedCoverQueue.view(version.getId());assertThat(intent.runId()).isNotNull();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
            assertThat(runs.findById(intent.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS));
        generatedCoverWorker.drain();
        var replaced=attachments.findById(versions.findById(version.getId()).orElseThrow().getCoverAttachmentId()).orElseThrow();
        assertThat(Files.exists(Path.of(replaced.getRelativePath()))).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM version_attachments WHERE attachment_id=?",Integer.class,replaced.getId())).isZero();
        var conversion=conversions.convert(first.getAssetId(),version.getId(),"EPUB");
        jobService.executeRun(conversion.runId());
        assertThat(runs.findById(conversion.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
    }

    @Test void conversionRestoresMissingBodyFromExactSourceAndUsesLatestManualMetadata() throws Exception {
        var input=input("第一章\n正文补救后独立生成。");var id=save(input);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType("application/json").content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                        "contentVersionId",id,"expectedRowVersion",versions.findById(id).orElseThrow().getRowVersion(),
                        "title","恢复后的最新书名"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        Files.delete(body(id));
        var conversion=conversions.convert(asset.getId(),id,"EPUB");jobService.executeRun(conversion.runId());
        assertThat(runs.findById(conversion.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        var fixedRun=runs.findById(conversion.runId()).orElseThrow();
        assertThat(fixedRun.getBookOperation()).isNotNull();
        assertThat(fixedRun.getGraphDefinitionSnapshot()).isNull();
        assertThat(fixedRun.getCompiledPlanSnapshot()).isNull();
        var fixedTask=tasks.findById(conversion.taskId()).orElseThrow();
        assertThat(fixedTask.getOrganizationOutcome()).containsEntry("operation","CONVERSION").containsKey("publication");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=?",Integer.class,conversion.taskId())).isZero();
        assertThat(service.load(asset.getId(),id).document()).isEqualTo(input.doc());
        assertThat(versions.findById(id).orElseThrow().getTitleOverride()).isEqualTo("恢复后的最新书名");
        assertThat(Files.exists(Path.of(input.file().getRemotePath()))).isTrue();
    }

    @Test void resourceWorkKeepsAllEditionsInOneRow() throws Exception {
        var first=save(input("第一章\n同一作品第一版正文"));
        var second=save(input("第一章\n同一作品第二版正文"));
        String title="多版本检查-"+UUID.randomUUID();
        jdbc.update("UPDATE book_work_metadata SET title=? WHERE asset_id=?",title,asset.getId());
        var page=resourceHealth.listWorks(title,"ALL",0,1,"name","BODY");
        assertThat(page.total()).isEqualTo(1);assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).resources()).extracting(ResourceHealthService.Item::versionId).contains(first,second);
        assertThat(resourceHealth.listWorks(title,"ALL",1,1,"name","BODY").items()).isEmpty();
    }

    @Test void resourceWorksPageKeepsCompleteInventoryAndFiltersBeforePagination() throws Exception {
        var first=generatedCoverFixture();var second=generatedCoverFixture();
        String title="同名检查作品-"+UUID.randomUUID();
        jdbc.update("UPDATE book_work_metadata SET title=? WHERE asset_id IN (?,?)",title,first.getAssetId(),second.getAssetId());
        var firstVersion=versions.findById(first.getContentVersionId()).orElseThrow();
        var coverId=firstVersion.getCoverAttachmentId();
        jdbc.update("UPDATE asset_attachments SET resource_state='CORRUPT' WHERE id=?",coverId);
        var page=resourceHealth.listWorks(title,"ALL",0,1,"state","ALL");
        assertThat(page.total()).isEqualTo(2);assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).assetId()).isEqualTo(first.getAssetId());
        assertThat(page.items().get(0).resources()).extracting(ResourceHealthService.Item::kind).contains("BODY","IMAGE");
        var next=resourceHealth.listWorks(title,"ALL",1,1,"state","ALL");
        assertThat(next.items()).hasSize(1);assertThat(next.items().get(0).assetId()).isEqualTo(second.getAssetId());
        var filtered=resourceHealth.listWorks(title,"CORRUPT",0,1,"state","IMAGE");
        assertThat(filtered.total()).isEqualTo(1);
        assertThat(filtered.items().get(0).resources()).extracting(ResourceHealthService.Item::kind).contains("BODY","IMAGE");
        assertThat(resourceHealth.listWorks(title,"CORRUPT",0,1,"state","BODY").total()).isZero();
        assertThat(resourceHealth.listWorks(title,"ALL",2,1,"name","ALL").items()).isEmpty();
        var body=firstVersion.getDocumentFileId();
        String storedName=jdbc.queryForObject("SELECT logical_name FROM asset_content_versions WHERE id=?",String.class,firstVersion.getId());
        assertThat(resourceHealth.listWorks(storedName,"ALL",0,20,"name","BODY").items())
                .anySatisfy(work->{assertThat(work.assetId()).isEqualTo(first.getAssetId());
                    assertThat(work.resources()).extracting(ResourceHealthService.Item::resourceId).contains(body,coverId);});
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/resources/health/works")
                .param("search",title).param("size","1"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.total").value(2))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items.length()").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(ROOT.toString()))));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/resources/health/works").param("kind","INVALID"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        // Listing is metadata-only: the simulated status was neither probed nor repaired.
        assertThat(jdbc.queryForObject("SELECT resource_state FROM asset_attachments WHERE id=?",String.class,coverId)).isEqualTo("CORRUPT");
    }

    @Test void resourceInventoryChecksImagesGeneratedFilesAndIsolatesDeletedRowsInBatch() throws Exception {
        var task=generatedCoverFixture();var version=versions.findById(task.getContentVersionId()).orElseThrow();
        var conversion=conversions.convert(task.getAssetId(),version.getId(),"EPUB");jobService.executeRun(conversion.runId());
        var inventory=resourceHealth.list(version.getTitleOverride(),"ALL",0,100);
        assertThat(inventory.items()).extracting(ResourceHealthService.Item::kind).contains("BODY","IMAGE","GENERATED");
        var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow();
        Files.writeString(Path.of(image.getRelativePath()),"损坏的图片");
        var imageResult=resourceHealth.check(new ResourceHealthService.Ref(task.getAssetId(),version.getId(),image.getId(),"IMAGE"),true);
        assertThat(imageResult.state()).isEqualTo("CORRUPT");assertThat(imageResult.repaired()).isFalse();
        var generated=files.findByAssetId(task.getAssetId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        Files.delete(Path.of(generated.getRemotePath()));
        assertThat(resourceHealth.check(new ResourceHealthService.Ref(task.getAssetId(),version.getId(),generated.getId(),"GENERATED"),false).state()).isEqualTo("MISSING");
        var batch=Map.of("repair",true,"resources",List.of(
            new ResourceHealthService.Ref(task.getAssetId(),version.getId(),UUID.randomUUID(),"BODY"),
            new ResourceHealthService.Ref(task.getAssetId(),version.getId(),version.getDocumentFileId(),"BODY")));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/resources/health/check")
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(batch)))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.results[0].state").value("UNAVAILABLE"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.results[1].state").value("AVAILABLE"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/resources/health").param("search",version.getTitleOverride()))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(ROOT.toString()))));
    }

    @Test void healthCheckAutomaticallyRepairsExactSourceWithoutChangingManualEdition() throws Exception {
        var input=input("第一章\n明确来源自动补回正文。");var id=save(input);
        service.select(asset.getId(),id);
        var version=versions.findById(id).orElseThrow();version.setTitleOverride("人工名称");
        version.setLockedFields(new LinkedHashSet<>(Set.of("title")));workMetadata.saveAndFlush(version.getMetadata());
        Files.delete(body(id));
        var inspected=resourceHealth.check(new ResourceHealthService.Ref(asset.getId(),id,version.getDocumentFileId(),"BODY"),false);
        assertThat(inspected.state()).isEqualTo("MISSING");assertThat(inspected.message()).contains("可尝试").doesNotContain("未找到");
        var result=resourceHealth.check(new ResourceHealthService.Ref(asset.getId(),id,version.getDocumentFileId(),"BODY"),true);
        assertThat(result.state()).isEqualTo("AVAILABLE");assertThat(result.repaired()).isTrue();
        var fresh=versions.findById(id).orElseThrow();assertThat(fresh.getTitleOverride()).isEqualTo("人工名称");
        assertThat(fresh.getLockedFields()).containsExactly("title");assertThat(service.load(asset.getId(),id).document()).isEqualTo(input.doc());
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(id);
        assertThat(Files.readString(Path.of(input.file().getRemotePath()))).isEqualTo(input.doc().content());
    }

    @Test void changedOrDeletedSourceCannotRepairAnotherEditionAndMissingRemainsVisible() throws Exception {
        var input=input("第一章\n不可用新内容覆盖旧版本。");var id=save(input);
        Files.delete(body(id));Files.writeString(Path.of(input.file().getRemotePath()),"另一作品的正文");
        assertThat(service.checkAndRepair(asset.getId(),id)).isEqualTo(ContentResourceException.State.MISSING);
        var page=resourceHealth.list("", "MISSING",0,100);
        assertThat(page.items()).anySatisfy(item->{assertThat(item.versionId()).isEqualTo(id);assertThat(item.kind()).isEqualTo("BODY");});
        assertThat(service.listVersions(asset.getId()).get(0).bodyState()).isEqualTo("MISSING");
        Files.delete(Path.of(input.file().getRemotePath()));
        assertThat(service.checkAndRepair(asset.getId(),id)).isEqualTo(ContentResourceException.State.MISSING);
        assertThat(versions.findById(id)).isPresent();assertThat(assets.findById(asset.getId())).isPresent();
    }

    @Test void resourceCheckSeparatesOfflineFromMissingAndNeverAllocatesReplacement() throws Exception {
        var id=save(input("第一章\n离线不是丢失。"));var version=versions.findById(id).orElseThrow();
        var file=files.findById(version.getDocumentFileId()).orElseThrow();
        var node=nodes.findById(file.getStorageNodeId()).orElseThrow();node.setIsMaintaining(true);nodes.saveAndFlush(node);
        try {
            var result=resourceHealth.check(new ResourceHealthService.Ref(asset.getId(),id,file.getId(),"BODY"),true);
            assertThat(result.state()).isEqualTo("UNAVAILABLE");assertThat(result.repaired()).isFalse();
            assertThat(versions.findById(id).orElseThrow().getDocumentFileId()).isEqualTo(file.getId());
        } finally {node.setIsMaintaining(false);nodes.saveAndFlush(node);}
    }

    @Test void ordinaryCrossPathReusesCompleteResultWithoutExecutingAnyNodesAndPreservesEdits() throws Exception {
        var first=generatedCoverFixture();var version=versions.findById(first.getContentVersionId()).orElseThrow();
        var original=Path.of(first.getFilePath());var target=ROOT.resolve(UUID.randomUUID()+"-renamed.txt");Files.copy(original,target);
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(version.getId());edit.setTitle("人工修正不重刮");
        assetService.updateAssetFull(first.getAssetId(),edit);
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("跨路径复用",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),target.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",true),Map.of("extension.text-cover.generate",Map.of("coverLayout","TOP_CENTER","coverPalette","SAND"))));
        jobService.executeRun(submitted.runId());
        var task=tasks.findByJobIdOrderByCreatedAtAsc(submitted.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo("SUCCESS");assertThat(task.getContentVersionId()).isEqualTo(version.getId());
        assertThat(task.getContentVersionSnapshot()).containsEntry("reused",true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=? AND node_id<>'__precheck__'",Long.class,task.getId())).isZero();
        assertThat(task.getOrganizationOutcome()).containsEntry("reused",true);
        assertThat(task.getResultSummary()).containsEntry("title","人工修正不重刮");
        assertThat(versions.findById(version.getId()).orElseThrow().getTitleOverride()).isEqualTo("人工修正不重刮");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_source_bindings WHERE content_version_id=?",Long.class,version.getId())).isEqualTo(2L);
        assertThat(Files.exists(original)).isTrue();assertThat(Files.exists(target)).isTrue();
    }

    @Test void crossPathWithMissingBodyRepairsFromNewExactAliasBeforeReuse() throws Exception {
        var first=generatedCoverFixture();var version=versions.findById(first.getContentVersionId()).orElseThrow();
        var original=Path.of(first.getFilePath());var target=ROOT.resolve(UUID.randomUUID()+".txt");Files.copy(original,target);
        Files.delete(original);Files.delete(body(version.getId()));
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("跨路径补救",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),target.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",true),Map.of("extension.text-cover.generate",Map.of("coverLayout","TOP_CENTER","coverPalette","SAND"))));
        jobService.executeRun(submitted.runId());var task=tasks.findByJobIdOrderByCreatedAtAsc(submitted.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo("SUCCESS");assertThat(task.getContentVersionId()).isEqualTo(version.getId());
        assertThat(task.getContentVersionSnapshot()).containsEntry("reused",true);
        assertThat(Files.exists(body(version.getId()))).isTrue();assertThat(Files.exists(target)).isTrue();
    }

    @Test void crossPathChangedBytesRunNormalPipelineInsteadOfReusingOldSuccess() throws Exception {
        var first=generatedCoverFixture();var target=ROOT.resolve(UUID.randomUUID()+".txt");
        Files.writeString(target,Files.readString(Path.of(first.getFilePath()))+"\n第二章\n新增的正文。");
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("新内容",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),target.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of()));
        jobService.executeRun(submitted.runId());var task=tasks.findByJobIdOrderByCreatedAtAsc(submitted.jobId()).get(0);
        assertThat(task.getStatus()).isEqualTo("SUCCESS");assertThat(task.getContentVersionId()).isNotEqualTo(first.getContentVersionId());
        assertThat(task.getContentVersionSnapshot()).doesNotContainKey("reused");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=?",Long.class,task.getId())).isZero();
        assertThat(task.getOrganizationOutcome()).containsKeys("information","content","publication");
        assertThat(service.check(first.getAssetId(),first.getContentVersionId())).isEqualTo(ContentResourceException.State.AVAILABLE);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"COPY","MOVE","OTHER_EDITION","CHANGED_ARCHIVE"})
    void archiveCorrectionPublishesBeforeRetiringThePreviousEdition(String scenario) throws Exception {
        Path root = Files.createTempDirectory(ROOT, "archive-correction-").toRealPath();
        var library = reprocessLibraries.saveAndFlush(MediaLibrary.builder().name(root.getFileName().toString())
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(root.resolve("metadata-cache").toString()).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(library.getId())
                .storageNodeId(sourceNode.getId()).rootPath(root.toString()).role("MEDIA_FORMAL").displayName("正式位").build());
        String marker = UUID.randomUUID().toString().substring(0, 8);
        String previousTitle = "错归档" + marker;
        String correctTitle = "正确归档" + marker;
        Path input = ROOT.resolve(previousTitle + ".txt");
        String raw = "书名：" + previousTitle + "\n作者：测试作者\n第一章 开始\n这里是唯一的原始正文。";
        Files.writeString(input, raw);
        var target = new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), root.toString());
        var capabilities = Map.<String,Object>of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false);
        productService.saveOrganizerSettings(Map.of("capabilities",capabilities,"retries",0,"exhausted","continue"));
        var first = productService.submit("novel-organizer", new com.unifiedmedia.cms.product.ProductJobRequest(
                "归档纠错原任务" + marker, new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), input.toString()),
                capabilities, Map.of(), null, Map.of(), null, null, target, "MOVE".equals(scenario) ? "MOVE" : "COPY"));
        jobService.executeRun(first.runId());
        var oldTask = tasks.findByRunIdOrderByCreatedAtAsc(first.runId()).get(0);
        assertThat(oldTask.getStatus()).withFailMessage("%s", oldTask.getErrorMessage()).isIn("SUCCESS", "WARN");
        UUID oldAsset = oldTask.getAssetId();
        UUID oldVersion = oldTask.getContentVersionId();
        var oldArchive = files.findByAssetId(oldAsset).stream()
                .filter(file -> "ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole"))).findFirst().orElseThrow();
        var oldPath = Path.of(oldArchive.getRemotePath());
        assertThat(Files.readString(oldPath)).isEqualTo(raw);
        // 在旧作品目录放一个无关/未登记文件（非媒体格式，避免被当作同目录另一本书），验证纠错只清理可证明归属的伴生文件，绝不误删无关文件
        Path unownedNote = oldPath.getParent().resolve("user-note.md");
        Files.writeString(unownedNote, "用户自己的备注，不应被纠错清理");
        Path oldItemSidecar = Path.of(oldArchive.getRemotePath() + ".json");
        Path oldWorkSidecar = oldPath.getParent().resolve("work.json");
        UUID otherVersion = null;
        if ("OTHER_EDITION".equals(scenario)) {
            var other = input("第一章\n独立版本正文。");
            otherVersion = service.store(oldAsset, other.file(), other.doc(), other.catalog(), ResolvedMetadata.of(Map.of()));
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/reprocessing/task/{id}/options", oldTask.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.replaceAvailable").value(true));

        var request = new com.unifiedmedia.cms.service.RecordReprocessingService.Request(target, false, true,
                Map.of("title",correctTitle,"author","测试作者"));
        UUID correctionRun;
        if ("COPY".equals(scenario)) {
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .post("/api/reprocessing/task/{id}", oldTask.getId()).contentType("application/json")
                            .content(mapper.writeValueAsString(request)))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
            correctionRun = UUID.fromString(mapper.readTree(response.getResponse().getContentAsByteArray()).get("runId").asText());
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(25)).until(() ->
                    !PipelineRunStatus.isActive(runs.findById(correctionRun).orElseThrow().getStatus().name()));
        } else {
            correctionRun = recordReprocessing.start("task", oldTask.getId(), request).runId();
            assertThat(Files.exists(oldPath)).isTrue();
            assertThat(versions.existsById(oldVersion)).isTrue();
            if ("CHANGED_ARCHIVE".equals(scenario)) Files.writeString(oldPath, "归档被其他工具替换的文件");
            jobService.executeRun(correctionRun);
        }
        var corrected = tasks.findByRunIdOrderByCreatedAtAsc(correctionRun).get(0);
        if ("MOVE".equals(scenario)) assertThat(Files.exists(input)).isFalse();
        else assertThat(Files.readString(input)).isEqualTo(raw);
        assertThat(tasks.existsById(oldTask.getId())).isTrue();
        if ("CHANGED_ARCHIVE".equals(scenario)) {
            assertThat(corrected.getStatus()).isEqualTo("FAILED");
            assertThat(Files.readString(oldPath)).isEqualTo("归档被其他工具替换的文件");
            assertThat(versions.existsById(oldVersion)).isTrue();
            assertThat(files.existsById(oldArchive.getId())).isTrue();
            return;
        }

        assertThat(corrected.getStatus()).withFailMessage("%s, %s", corrected.getErrorMessage(), corrected.getOrganizationOutcome())
                .isIn("SUCCESS", "WARN");
        var stages = (Map<?,?>) corrected.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<?,?>) stages.get("archiveCorrection")).get("status")).isEqualTo("COMPLETED");
        assertThat(Files.exists(oldPath)).isFalse();
        assertThat(Files.exists(oldItemSidecar)).isFalse();
        assertThat(Files.readString(unownedNote)).isEqualTo("用户自己的备注，不应被纠错清理");
        if (otherVersion != null) {
            assertThat(service.load(oldAsset, otherVersion).document().content()).contains("独立版本正文");
            // 仍有另一版本时，work.json 不应被清理
            if (Files.exists(oldWorkSidecar)) assertThat(Files.exists(oldWorkSidecar)).isTrue();
        } else {
            assertThat(Files.exists(oldWorkSidecar)).isFalse();
        }
        assertThat(versions.existsById(oldVersion)).isFalse();
        assertThat(files.existsById(oldArchive.getId())).isFalse();
        var newArchive = files.findByAssetId(corrected.getAssetId()).stream()
                .filter(file -> "ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole"))).findFirst().orElseThrow();
        assertThat(newArchive.getRemotePath()).contains(correctTitle);
        assertThat(Files.readString(Path.of(newArchive.getRemotePath()))).isEqualTo(raw);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM collection_files cf JOIN collection_groups cg ON cf.group_id=cg.id
                WHERE cf.asset_file_id=? AND cg.library_id=?
                """, Long.class, newArchive.getId(), library.getId())).isEqualTo(1L);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"empty-directory", "keep-note", "stale-preview", "retry", "changed-while-pending", "shared", "cloud"})
    void formalArchiveDeletionOnlyRemovesConfirmedOwnedResources(String scenario) throws Exception {
        Path root = Files.createTempDirectory(ROOT, "formal-delete-").toRealPath();
        var library = reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("正式删除-" + UUID.randomUUID())
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(root.resolve("metadata").toString()).build());
        var formalDirectory = reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(library.getId())
                .storageNodeId(sourceNode.getId()).rootPath(root.toString()).role("MEDIA_FORMAL").displayName("正式目录").build());
        String title = "待删正式归档" + UUID.randomUUID().toString().substring(0, 8);
        Path input = ROOT.resolve(title + ".txt");
        String raw = "书名：" + title + "\n作者：测试作者\n第一章 开始\n正式归档删除验证正文。";
        Files.writeString(input, raw);
        var options = Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false);
        var submitted = productService.submit("novel-organizer", new com.unifiedmedia.cms.product.ProductJobRequest(
                title, new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), input.toString()),
                options, Map.of(), null, Map.of(), null, null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), root.toString()), "COPY"));
        jobService.executeRun(submitted.runId());
        var task = tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
        assertThat(task.getStatus()).isIn("SUCCESS", "WARN");
        UUID owner = task.getAssetId();
        var file = files.findByAssetId(owner).stream().filter(f -> "ORIGINAL_SOURCE".equals(f.getMediaDetails().get("assetRole")))
                .findFirst().orElseThrow();
        Path archive = Path.of(file.getRemotePath());
        Path workDir = archive.getParent();
        Path item = Path.of(file.getRemotePath() + ".json");
        Path work = workDir.resolve("work.json");
        Path note = workDir.resolve("user-note.md");
        assertThat(item).exists();
        assertThat(work).exists();
        if (scenario.equals("keep-note")) Files.writeString(note, "独立笔记");
        if (scenario.equals("shared")) {
            var other = assets.saveAndFlush(Asset.builder().title("共享归档" + title).mediaType("BOOK").build());
            files.saveAndFlush(AssetFile.builder().assetId(other.getId()).storageNodeId(sourceNode.getId())
                    .remotePath(file.getRemotePath()).fileName(file.getFileName()).contentHash(file.getContentHash())
                    .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").build());
        }

        if (scenario.equals("cloud")) {
            var remote = org.mockito.Mockito.mock(com.unifiedmedia.cms.pipeline.core.StorageAdapter.class);
            var cloud = nodes.saveAndFlush(StorageNode.builder().name("测试云盘").providerType("CLOUD115")
                    .connectionConfig("{}").build());
            org.mockito.Mockito.doReturn(remote).when(formalDeleteAdapters).getAdapter("CLOUD115");
            formalDirectory.setStorageNodeId(cloud.getId());
            formalDirectory.setRootPath("/Other/test");
            reprocessLibraryDirectories.saveAndFlush(formalDirectory);
            String remoteFile = "/700/701/702/801";
            jdbc.update("UPDATE trash_files SET storage_node_id=?,file_path=? WHERE publication_owner_asset_id=? AND publication_role='ORIGINAL_SOURCE' AND status='RETAINED'",
                    cloud.getId(), remoteFile, owner);
            jdbc.update("UPDATE asset_files SET storage_node_id=?,remote_path=? WHERE id=?", cloud.getId(), remoteFile, file.getId());
            var sampleWork = Files.writeString(workDir.resolve("remote-work.json"), Files.readString(work));
            Path cover = Files.writeString(workDir.resolve("cover.png"), "managed cover fixture");
            String coverHash = com.unifiedmedia.cms.pipeline.core.DigestUtil.computeBytesHash(Files.readAllBytes(cover));
            var workJson = (com.fasterxml.jackson.databind.node.ObjectNode) new com.fasterxml.jackson.databind.ObjectMapper().readTree(sampleWork.toFile());
            workJson.putObject("artwork").putObject("cover").put("file", "cover.png").put("sha256", coverHash);
            new com.fasterxml.jackson.databind.ObjectMapper().writeValue(sampleWork.toFile(), workJson);
            String remoteCover = "/700/701/702/804";
            trashRepo.saveAndFlush(TrashFile.builder().storageNode(cloud).filePath(remoteCover).source("MANAGED_ARTIFACT")
                    .status("RETAINED").fileSize(Files.size(cover)).publicationOwnerAssetId(owner).publicationRole("COVER")
                    .expectedContentHash(coverHash).publicationLocatorConfirmed(true).build());
            var samples = Map.of(remoteFile, archive, "/700/701/702/802", item, "/700/701/702/803", sampleWork, remoteCover, cover);
            var liveFiles = new java.util.HashSet<>(samples.keySet());
            org.mockito.Mockito.when(remote.supportsSourceMutation()).thenReturn(true);
            org.mockito.Mockito.when(remote.canonicalPath(cloud, "/Other/test")).thenReturn("/700/701");
            org.mockito.Mockito.when(remote.directoryBreadcrumbs(cloud, "/700/701/702")).thenReturn(List.of(
                    new com.unifiedmedia.cms.pipeline.core.StorageAdapter.DirectoryBreadcrumb("/700", "Other"),
                    new com.unifiedmedia.cms.pipeline.core.StorageAdapter.DirectoryBreadcrumb("/700/701", "test"),
                    new com.unifiedmedia.cms.pipeline.core.StorageAdapter.DirectoryBreadcrumb("/700/701/702", "作品目录")));
            org.mockito.Mockito.when(remote.listFiles(cloud, "/700/701/702", 256)).thenReturn(
                    com.unifiedmedia.cms.pipeline.core.ListingSample.complete(samples.entrySet().stream().map(entry ->
                            com.unifiedmedia.cms.pipeline.core.VfsFile.builder().storageNodeId(cloud.getId()).providerType("CLOUD115")
                                    .remotePath(entry.getKey()).fileName(entry.getValue().equals(sampleWork) ? "work.json" : entry.getValue().getFileName().toString()).build()).toList()));
            org.mockito.Mockito.when(remote.emptyDirectoryIdentity(cloud, "/700/701/702")).thenReturn(Optional.of(coverHash));
            org.mockito.Mockito.when(remote.deleteEmptyDirectory(cloud, "/700/701/702", coverHash))
                    .thenAnswer(call -> liveFiles.isEmpty());
            org.mockito.Mockito.when(remote.sourceRevision(org.mockito.ArgumentMatchers.eq(cloud), org.mockito.ArgumentMatchers.anyString()))
                    .thenAnswer(call -> new com.unifiedmedia.cms.pipeline.core.StorageAdapter.SourceRevision(call.getArgument(1)));
            org.mockito.Mockito.when(remote.exists(org.mockito.ArgumentMatchers.eq(cloud), org.mockito.ArgumentMatchers.anyString()))
                    .thenAnswer(call -> liveFiles.contains(call.getArgument(1)));
            org.mockito.Mockito.when(remote.downloadToSandbox(org.mockito.ArgumentMatchers.eq(cloud), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString()))
                    .thenAnswer(call -> samples.get(((com.unifiedmedia.cms.pipeline.core.VfsFile) call.getArgument(1)).getRemotePath()));
            org.mockito.Mockito.doAnswer(call -> { liveFiles.remove(call.getArgument(1)); return null; }).when(remote)
                    .deleteSource(org.mockito.ArgumentMatchers.eq(cloud), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());

            String endpoint = "/api/assets/" + owner + "/archive-deletion";
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            var preview = mapper.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(endpoint))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                    .andReturn().getResponse().getContentAsByteArray());
            assertThat(preview.toString()).contains("/Other/test/作品目录/" + file.getFileName(), "cover.png", "DIRECTORY").doesNotContain("/700/");
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(endpoint).contentType("application/json")
                            .content(mapper.writeValueAsString(Map.of("token", preview.get("token").asText()))))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.deletedFiles").value(4))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.pendingDirectories").value(0))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.retainedDirectories").value(0));
            assertThat(liveFiles).isEmpty();
            org.mockito.Mockito.verify(remote).deleteEmptyDirectory(cloud, "/700/701/702", coverHash);
            org.mockito.Mockito.verify(remote, org.mockito.Mockito.never()).delete(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());
            assertThat(Files.readString(input)).isEqualTo(raw);
            return;
        }

        String endpoint = "/api/assets/" + owner + "/archive-deletion";
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var preview = mapper.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(endpoint))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        assertThat(preview.toString()).doesNotContain(input.toString(), note.toString());
        assertThat(archive).exists();
        String confirmation = mapper.writeValueAsString(Map.of("token", preview.get("token").asText()));
        var confirm = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(endpoint)
                .contentType("application/json").content(confirmation);
        if (scenario.equals("stale-preview") || scenario.equals("shared")) {
            if (scenario.equals("stale-preview")) {
                Path replacement = Files.createTempFile(workDir, "replacement-", ".txt");
                Files.writeString(replacement, raw);
                Files.move(replacement, archive, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } else {
                assertThat(preview.get("entries").size()).isZero();
                assertThat(preview.get("preserved").toString()).contains("仍有其他引用");
            }
            mvc.perform(confirm).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
            assertThat(assets.existsById(owner)).isTrue();
            assertThat(archive).exists();
            assertThat(item).exists();
            return;
        }

        assertThat(preview.toString()).contains(archive.toString(), item.toString(), work.toString());
        if (scenario.equals("retry") || scenario.equals("changed-while-pending")) {
            org.mockito.Mockito.doThrow(new IllegalStateException("模拟存储暂时拒绝删除"))
                    .doCallRealMethod().when(localAdapter).deleteSource(org.mockito.ArgumentMatchers.any(),
                            org.mockito.ArgumentMatchers.eq(archive.toString()), org.mockito.ArgumentMatchers.any());
            mvc.perform(confirm).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.pendingFiles").value(3))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.problems[0]").value("模拟存储暂时拒绝删除"));
            assertThat(archive).exists();
            assertThat(work).exists();
            if (scenario.equals("changed-while-pending")) {
                Path replacement = Files.createTempFile(workDir, "replacement-", ".txt");
                Files.writeString(replacement, raw);
                Files.move(replacement, archive, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                mvc.perform(confirm).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.deletedFiles").value(0))
                        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.retainedFiles").value(3));
                assertThat(archive).exists();
                assertThat(item).exists();
                assertThat(work).exists();
                return;
            }
        }
        mvc.perform(confirm).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.deletedFiles").value(3))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.pendingFiles").value(0));
        assertThat(archive).doesNotExist();
        assertThat(item).doesNotExist();
        assertThat(work).doesNotExist();
        assertThat(Files.readString(input)).isEqualTo(raw);
        assertThat(assets.existsById(owner)).isFalse();
        assertThat(tasks.findById(task.getId())).isPresent();
        if (scenario.equals("keep-note")) assertThat(Files.readString(note)).isEqualTo("独立笔记");
        else assertThat(workDir).doesNotExist();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void archiveCorrectionAcrossLibrariesCleansProvenCompanionsAndRescanDoesNotResurrect(boolean unrelatedFileDeclaredAsCompanion) throws Exception {
        Path rootA = Files.createTempDirectory(ROOT, "corr-lib-a-").toRealPath();
        Path rootB = Files.createTempDirectory(ROOT, "corr-lib-b-").toRealPath();
        var libA = reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("纠错源库A-" + UUID.randomUUID())
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(rootA.resolve("meta-a").toString()).build());
        var libB = reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("纠错目标库B-" + UUID.randomUUID())
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(rootB.resolve("meta-b").toString()).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libA.getId())
                .storageNodeId(sourceNode.getId()).rootPath(rootA.toString()).role("MEDIA_FORMAL").displayName("A正式位").build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libB.getId())
                .storageNodeId(sourceNode.getId()).rootPath(rootB.toString()).role("MEDIA_FORMAL").displayName("B正式位").build());

        String marker = UUID.randomUUID().toString().substring(0, 8);
        String wrongTitle = "跨库错名" + marker;
        String rightTitle = "跨库正名" + marker;
        Path input = ROOT.resolve(wrongTitle + ".txt");
        String raw = "书名：" + wrongTitle + "\n作者：作者甲\n第一章 开始\n跨库纠错验证正文。";
        Files.writeString(input, raw);
        var capabilities = Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false);
        productService.saveOrganizerSettings(Map.of("capabilities", capabilities, "retries", 0, "exhausted", "continue"));

        var first = productService.submit("novel-organizer", new com.unifiedmedia.cms.product.ProductJobRequest(
                "跨库原任务" + marker, new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), input.toString()),
                capabilities, Map.of(), null, Map.of(), null, null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), rootA.toString()), "COPY"));
        jobService.executeRun(first.runId());
        var oldTask = tasks.findByRunIdOrderByCreatedAtAsc(first.runId()).get(0);
        assertThat(oldTask.getStatus()).isIn("SUCCESS", "WARN");
        var oldArchive = files.findByAssetId(oldTask.getAssetId()).stream()
                .filter(file -> "ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole"))).findFirst().orElseThrow();
        Path oldPath = Path.of(oldArchive.getRemotePath());
        Path oldWorkDir = oldPath.getParent();
        assertThat(oldPath.toString()).startsWith(rootA.toString());
        Path itemSidecar = oldWorkDir.resolve(oldPath.getFileName() + ".json");
        Path unrelatedFile = oldWorkDir.resolve("user-note.md");
        if (unrelatedFileDeclaredAsCompanion) {
            Files.writeString(unrelatedFile, "这是用户的独立笔记。");
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            var item = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(Files.readString(itemSidecar));
            item.putArray("companions").addObject().put("kind", "OCR_TEXT").put("file", "user-note.md")
                    .put("sha256", DigestUtil.computeContentHash(unrelatedFile));
            Files.writeString(itemSidecar, mapper.writeValueAsString(item));
        }

        // 跨库纠正到 B 库
        var targetB = new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), rootB.toString());
        var correctionSub = recordReprocessing.start("task", oldTask.getId(),
                new com.unifiedmedia.cms.service.RecordReprocessingService.Request(targetB, false, true,
                        Map.of("title", rightTitle, "author", "作者乙")));
        jobService.executeRun(correctionSub.runId());
        var corrected = tasks.findByRunIdOrderByCreatedAtAsc(correctionSub.runId()).get(0);
        assertThat(corrected.getStatus()).withFailMessage("%s", corrected.getErrorMessage()).isIn("SUCCESS", "WARN");
        var stages = (Map<?, ?>) corrected.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<?, ?>) stages.get("archiveCorrection")).get("status")).isEqualTo("COMPLETED");

        // 新归档落入 B 库、可浏览、可阅读
        var newArchive = files.findByAssetId(corrected.getAssetId()).stream()
                .filter(file -> "ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole"))).findFirst().orElseThrow();
        assertThat(newArchive.getRemotePath()).startsWith(rootB.toString()).contains(rightTitle);
        assertThat(Files.readString(Path.of(newArchive.getRemotePath()))).isEqualTo(raw);
        assertThat(service.load(corrected.getAssetId(), corrected.getContentVersionId()).document().content()).contains("跨库纠错验证正文");
        assertThat(collectionQuery.browse(libB.getId(), null))
                .extracting(com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary::assetId).contains(corrected.getAssetId());

        // A 库旧归档、已证明归属的伴生文件与空目录已清理，且 A 库已无登记；独立输入原件保留
        assertThat(Files.exists(oldPath)).isFalse();
        assertThat(Files.exists(Path.of(oldArchive.getRemotePath() + ".json"))).isFalse();
        assertThat(Files.exists(oldWorkDir.resolve("work.json"))).isFalse();
        if (unrelatedFileDeclaredAsCompanion) assertThat(Files.readString(unrelatedFile)).isEqualTo("这是用户的独立笔记。");
        else assertThat(Files.exists(oldWorkDir)).isFalse();
        assertThat(collectionQuery.browse(libA.getId(), null)).isEmpty();
        assertThat(Files.readString(input)).isEqualTo(raw);

        // 重扫 A 库不会把已退役的旧归档复活
        var rescan = libraryRestore.restore(libA.getId(), List.of(
                new com.unifiedmedia.cms.library.service.LibraryRestoreService.MediaAnchor(sourceNode.getName(), rootA.toString())));
        assertThat(rescan.restored()).isZero();
        assertThat(collectionQuery.browse(libA.getId(), null)).isEmpty();
        assertThat(collectionQuery.browse(libB.getId(), null)).hasSize(1);
    }

    @Test void archiveCorrectionHandlesIndependentSourceTargetSkippedAndCleanupPending() throws Exception {
        Path root = Files.createTempDirectory(ROOT, "corr-edge-").toRealPath();
        var library = reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("纠错边界库-" + UUID.randomUUID())
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(root.resolve("meta").toString()).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(library.getId())
                .storageNodeId(sourceNode.getId()).rootPath(root.toString()).role("MEDIA_FORMAL").displayName("正式位").build());

        var capabilities = Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false);
        productService.saveOrganizerSettings(Map.of("capabilities", capabilities, "retries", 0, "exhausted", "continue"));
        var target = new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), root.toString());

        // 1) 清理未完成（旧文件仍被额外登记引用时，新成果已落盘登记，旧清理留 PENDING 并在解除引用后可完成）
        String marker1 = UUID.randomUUID().toString().substring(0, 8);
        Path input1 = ROOT.resolve("待清理原件" + marker1 + ".txt");
        String raw1 = "书名：待清理错名" + marker1 + "\n作者：作者甲\n第一章 开始\n清理未完成场景正文。";
        Files.writeString(input1, raw1);
        var first1 = productService.submit("novel-organizer", new com.unifiedmedia.cms.product.ProductJobRequest(
                "清理未完成原任务" + marker1, new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), input1.toString()),
                capabilities, Map.of(), null, Map.of(), null, null, target, "COPY"));
        jobService.executeRun(first1.runId());
        var oldTask1 = tasks.findByRunIdOrderByCreatedAtAsc(first1.runId()).get(0);
        var oldArchive1 = files.findByAssetId(oldTask1.getAssetId()).stream()
                .filter(file -> "ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole"))).findFirst().orElseThrow();
        UUID oldPubId1 = jdbc.queryForObject("""
                SELECT id FROM trash_files WHERE source='MANAGED_ARTIFACT' AND status='RETAINED'
                  AND publication_role='ORIGINAL_SOURCE' AND publication_owner_version_id=?
                """, UUID.class, oldTask1.getContentVersionId());

        // 在纠错执行前，给另一独立作品增加对同一物理路径的引用，使 reclaim() 保护文件返回 false（PENDING）
        var otherAsset = assets.saveAndFlush(Asset.builder().title("共享引用作品" + marker1).mediaType("BOOK").build());
        var blockerRef = files.saveAndFlush(AssetFile.builder().assetId(otherAsset.getId()).storageNodeId(sourceNode.getId())
                .remotePath(oldArchive1.getRemotePath()).fileName(oldArchive1.getFileName()).contentHash(oldArchive1.getContentHash())
                .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain").build());

        var corr1 = recordReprocessing.start("task", oldTask1.getId(),
                new com.unifiedmedia.cms.service.RecordReprocessingService.Request(target, false, true,
                        Map.of("title", "待清理正名" + marker1, "author", "作者甲")));
        jobService.executeRun(corr1.runId());
        var corrected1 = tasks.findByRunIdOrderByCreatedAtAsc(corr1.runId()).get(0);
        assertThat(corrected1.getStatus()).isEqualTo("WARN");
        var stages1 = (Map<?, ?>) corrected1.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<?, ?>) stages1.get("archiveCorrection")).get("status")).isEqualTo("PENDING");
        assertThat(Files.exists(Path.of(oldArchive1.getRemotePath()))).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?", String.class, oldPubId1)).isEqualTo("PENDING");

        // 解除外部引用后，回收队列把旧归档物理清理完成，并自动补齐伴生清理与任务 archiveCorrection 状态收敛
        Path oldDir1 = Path.of(oldArchive1.getRemotePath()).getParent();
        files.delete(blockerRef);
        files.flush();
        Path oldItem1 = oldDir1.resolve(com.unifiedmedia.cms.library.service.WorkDirectoryLayout
                .itemSidecarPath(oldArchive1.getFileName()));
        assertThat(oldItem1).exists();
        org.mockito.Mockito.doThrow(new IllegalStateException("模拟伴生文件暂时无法删除"))
                .doCallRealMethod().when(localAdapter).deleteSource(org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.eq(oldItem1.toString()), org.mockito.ArgumentMatchers.any());
        assertThatThrownBy(() -> cleanup.reclaim(oldPubId1)).hasMessageContaining("模拟伴生文件暂时无法删除");
        assertThat(Path.of(oldArchive1.getRemotePath())).doesNotExist();
        assertThat(oldItem1).exists();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?", String.class, oldPubId1))
                .isEqualTo("PENDING");
        var pendingStages = (Map<?, ?>) tasks.findById(corrected1.getId()).orElseThrow()
                .getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<?, ?>) pendingStages.get("archiveCorrection")).get("status")).isEqualTo("PENDING");
        assertThat(cleanup.reclaim(oldPubId1)).isTrue();
        assertThat(Files.exists(Path.of(oldArchive1.getRemotePath()))).isFalse();
        var converged1 = tasks.findById(corrected1.getId()).orElseThrow();
        var convergedStages1 = (Map<?, ?>) converged1.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<?, ?>) convergedStages1.get("archiveCorrection")).get("status"))
                .as("archiveCorrection stages=%s", convergedStages1).isEqualTo("COMPLETED");
        assertThat(((Map<?, ?>) convergedStages1.get("archiveCorrection")).get("detail")).isNull();
        assertThat(((Map<?, ?>) convergedStages1.get("archiveCorrection")).get("error")).isNull();
        assertThat(Files.exists(oldDir1))
                .as("延迟回收后旧伴生与空作品目录应一并清理, remaining=%s", Files.isDirectory(oldDir1) ? Files.list(oldDir1).toList() : List.of())
                .isFalse();

        // 2) 目标跳过（目标同名文件由 SKIP 策略跳过 → archiveCorrection=SKIPPED，旧归档与原登记保留）
        String marker2 = UUID.randomUUID().toString().substring(0, 8);
        Path input2 = ROOT.resolve("跳过原件" + marker2 + ".txt");
        String raw2 = "书名：跳过错名" + marker2 + "\n作者：作者甲\n第一章 开始\n目标跳过场景正文。";
        Files.writeString(input2, raw2);
        var first2 = productService.submit("novel-organizer", new com.unifiedmedia.cms.product.ProductJobRequest(
                "目标跳过原任务" + marker2, new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), input2.toString()),
                capabilities, Map.of(), null, Map.of(), null, null, target, "COPY"));
        jobService.executeRun(first2.runId());
        var oldTask2 = tasks.findByRunIdOrderByCreatedAtAsc(first2.runId()).get(0);
        var oldArchive2 = files.findByAssetId(oldTask2.getAssetId()).stream()
                .filter(file -> "ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole"))).findFirst().orElseThrow();
        // 在新目标目录预置不同内容的同名文件，并把运行配置改为 SKIP 模拟目标跳过
        String skippedTitle = "跳过正名" + marker2;
        Path conflictDir = Files.createDirectories(root.resolve(skippedTitle));
        Files.writeString(conflictDir.resolve(oldArchive2.getFileName()), "目标位置已有不同内容的同名文件");
        var corr2 = recordReprocessing.start("task", oldTask2.getId(),
                new com.unifiedmedia.cms.service.RecordReprocessingService.Request(target, false, true,
                        Map.of("title", skippedTitle, "author", "作者甲")));
        var run2 = runs.findById(corr2.runId()).orElseThrow();
        var plan2 = new LinkedHashMap<>(run2.getBookPlan());
        @SuppressWarnings("unchecked")
        var pub2 = new LinkedHashMap<>((Map<String, Object>) plan2.get("publication"));
        pub2.put("conflictPolicy", "SKIP");
        plan2.put("publication", pub2);
        run2.setBookPlan(plan2);
        runs.saveAndFlush(run2);
        jobService.executeRun(corr2.runId());
        var corrected2 = tasks.findByRunIdOrderByCreatedAtAsc(corr2.runId()).get(0);
        assertThat(corrected2.getStatus()).isEqualTo("WARN");
        var stages2 = (Map<?, ?>) corrected2.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<?, ?>) stages2.get("archiveCorrection")).get("status")).isEqualTo("SKIPPED");
        assertThat(Files.exists(Path.of(oldArchive2.getRemotePath()))).isTrue();
        assertThat(versions.existsById(oldTask2.getContentVersionId())).isTrue();

        // 3) 独立来源与旧归档指向同一文件 → options 返回 replaceAvailable=false 并拒绝提交
        oldTask2.setFilePath(oldArchive2.getRemotePath());
        tasks.saveAndFlush(oldTask2);
        var optsResp = recordReprocessing.options("task", oldTask2.getId());
        assertThat(optsResp.replaceAvailable()).isFalse();
        assertThat(optsResp.replaceReason()).contains("独立来源");
    }

    @Test void sameLibraryArchiveCorrectionFollowedByRescanLeavesNoZeroFileGhostGroup() throws Exception {
        String marker = UUID.randomUUID().toString().substring(0, 8);
        Path libRoot = Files.createDirectories(ROOT.resolve("corr-same-lib-" + marker)).toRealPath();
        var lib = reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("同库纠错重扫库-" + marker)
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(libRoot.resolve(".umc").toString())
                .displayOrder(0).isDefault(false).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(lib.getId())
                .storageNodeId(sourceNode.getId()).rootPath(libRoot.toString()).role("MEDIA_FORMAL").displayName("同库正式位").build());

        var target = new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), libRoot.toString());
        var caps = Map.<String, Object>of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false);
        productService.saveOrganizerSettings(Map.of("capabilities", caps, "retries", 0, "exhausted", "continue"));

        // 模拟 A13 顺序：预置未登记同名文件 → SKIP → OVERWRITE → 同库纠错 → 二次重扫
        String wrongTitle = "同库错名" + marker;
        String rightTitle = "同库正名" + marker;
        Path preexistingDir = Files.createDirectories(libRoot.resolve(wrongTitle));
        Files.writeString(preexistingDir.resolve(wrongTitle + ".txt"), "预置未登记旧内容-" + marker);

        Path input = Files.writeString(ROOT.resolve(wrongTitle + ".txt"),
                "书名：" + wrongTitle + "\n作者：作者甲\n第一章 正文\n同库纠错重扫去重验证正文-" + marker);
        var skipSub = productService.submit("novel-organizer", new com.unifiedmedia.cms.product.ProductJobRequest("same-lib-skip-" + marker,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), input.toString()),
                Map.of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false, "targetConflictPolicy", "SKIP"),
                Map.of(), null, Map.of(), null, null, target, "COPY"));
        jobService.executeRun(skipSub.runId());

        var ovSub = productService.submit("novel-organizer", new com.unifiedmedia.cms.product.ProductJobRequest("same-lib-overwrite-" + marker,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(), input.toString()),
                Map.of("analysis.ai", false, "metadata.jjwxc", false, "metadata.douban", false, "targetConflictPolicy", "OVERWRITE"),
                Map.of(), null, Map.of(), null, null, target, "COPY"));
        jobService.executeRun(ovSub.runId());
        var ovTask = tasks.findByRunIdOrderByCreatedAtAsc(ovSub.runId()).get(0);
        assertThat(ovTask.getStatus()).isIn("SUCCESS", "WARN");

        var corrSub = recordReprocessing.start("task", ovTask.getId(),
                new com.unifiedmedia.cms.service.RecordReprocessingService.Request(target, false, true,
                        Map.of("title", rightTitle, "author", "作者乙")));
        jobService.executeRun(corrSub.runId());
        var corrTask = tasks.findByRunIdOrderByCreatedAtAsc(corrSub.runId()).get(0);
        assertThat(corrTask.getStatus()).isIn("SUCCESS", "WARN");
        var corrStages = (Map<?, ?>) corrTask.getOrganizationOutcome().get("archiveStages");
        assertThat(((Map<?, ?>) corrStages.get("archiveCorrection")).get("status")).isEqualTo("COMPLETED");

        // 同库二次重扫：旧清单即使在正式资料目录残留，也绝不得复活零文件 ACTIVE 空壳组
        var anchors = List.of(new com.unifiedmedia.cms.library.service.LibraryRestoreService.MediaAnchor(sourceNode.getName(), libRoot.toString()));
        var scan1 = libraryRestore.restore(lib.getId(), anchors);
        var scan2 = libraryRestore.restore(lib.getId(), anchors);
        assertThat(scan1.restored()).isZero();
        assertThat(scan2.restored()).isZero();
        var browsed = collectionQuery.browse(lib.getId(), null);
        assertThat(browsed).hasSize(1);
        assertThat(browsed.get(0).title()).isEqualTo(rightTitle);
        assertThat(browsed.get(0).fileCount()).isEqualTo(1);
    }

    @Test void retargetedReprocessMaterializesFreshEditionAndRegistersBothLibrariesWhileSameTargetReuses() throws Exception {
        // Two formal library roots on the same LOCAL node. The retargeted run must COPY a fresh
        // edition into B (collection_files.asset_file_id is globally unique, so the A edition can
        // never be double-linked), while A stays intact and a repeated B run stays idempotent.
        Path rootA=Files.createDirectories(ROOT.resolve("reprocess-"+UUID.randomUUID()+"-A")).toRealPath();
        Path rootB=Files.createDirectories(ROOT.resolve("reprocess-"+UUID.randomUUID()+"-B")).toRealPath();
        var libraryA=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("改投验证库A-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(rootA.resolve(".umc").toString())
                .displayOrder(0).isDefault(false).build());
        var libraryB=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("改投验证库B-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(rootB.resolve(".umc").toString())
                .displayOrder(1).isDefault(false).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libraryA.getId())
                .storageNodeId(sourceNode.getId()).rootPath(rootA.toString()).role("MEDIA_FORMAL").displayName("A正式位").build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libraryB.getId())
                .storageNodeId(sourceNode.getId()).rootPath(rootB.toString()).role("MEDIA_FORMAL").displayName("B正式位").build());

        String title="改投复用验证"+UUID.randomUUID();
        Path source=ROOT.resolve("《"+title+"》测试作者.txt");
        String content="书名："+title+"\n作者：测试作者\n第一章 开始\n改投目标库的正文。";
        Files.writeString(source,content);
        var first=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("首次整理入A-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",true),
                Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),rootA.toString()),"NONE"));
        jobService.executeRun(first.runId());
        assertThat(runs.findById(first.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        var taskA=tasks.findByRunIdOrderByCreatedAtAsc(first.runId()).get(0);
        UUID v1=taskA.getContentVersionId();
        var bodyA=files.findById(versions.findById(v1).orElseThrow().getDocumentFileId()).orElseThrow();
        assertThat(bodyA.getRemotePath()).startsWith(rootA.toString());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,libraryA.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,libraryB.getId())).isZero();

        // Mirror the reversible-text publication shape: an archived ORIGINAL_SOURCE under A carries
        // the same raw hash. It must not suppress the B edition when B gets its own formal body.
        String rawHash=String.valueOf(versions.findById(v1).orElseThrow().getRegistrationIdentity().get("rawHash"));
        Path archivedOriginal=Files.createDirectories(rootA.resolve(title)).resolve("source.txt");
        Files.writeString(archivedOriginal,content);
        files.saveAndFlush(AssetFile.builder().assetId(taskA.getAssetId()).storageNodeId(sourceNode.getId())
                .remotePath(archivedOriginal.toString()).resourceRoot(rootA.toString()).fileName("source.txt")
                .fileSize(Files.size(archivedOriginal)).mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain")
                .contentHash(rawHash).mediaDetails(Map.of("assetRole","ORIGINAL_SOURCE")).build());

        // Real entry point: reprocess the finished single-file task into B, with metadata reuse.
        var submission=recordReprocessing.start("task",taskA.getId(),
                new com.unifiedmedia.cms.service.RecordReprocessingService.Request(
                        new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),rootB.toString()),true));
        jobService.executeRun(submission.runId());
        var runB=runs.findById(submission.runId()).orElseThrow();
        assertThat(runB.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(runB.getJobConfigsSnapshot()).containsEntry("product.fullReprocess",true);
        var taskB=tasks.findByRunIdOrderByCreatedAtAsc(submission.runId()).get(0);
        UUID v2=taskB.getContentVersionId();
        assertThat(v2).isNotEqualTo(v1);
        var bodyB=files.findById(versions.findById(v2).orElseThrow().getDocumentFileId()).orElseThrow();
        assertThat(bodyB.getRemotePath()).startsWith(rootB.toString());
        // Reuse channel means no provider/internet/AI plan survives into the frozen run.
        @SuppressWarnings("unchecked")
        var optionsB=(Map<String,Object>)runB.getJobConfigsSnapshot().get("product.options");
        assertThat(optionsB).containsEntry("analysis.ai",false).containsEntry("internetSupplement",false);

        // Both libraries now browse the same work through their own physical edition.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,libraryA.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,libraryB.getId())).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT DISTINCT asset_id FROM collection_groups WHERE library_id IN (?,?)",
                libraryA.getId(),libraryB.getId())).hasSize(1);
        for(var row:jdbc.queryForList("SELECT cf.asset_file_id AS file_id, g.library_id AS library_id FROM collection_files cf "
                + "JOIN collection_groups g ON g.id=cf.group_id WHERE g.library_id IN (?,?)",libraryA.getId(),libraryB.getId())) {
            var linked=files.findById((UUID)row.get("file_id")).orElseThrow();
            assertThat(linked.getRemotePath()).startsWith((""+row.get("library_id")).equals(libraryA.getId().toString())?rootA.toString():rootB.toString());
        }
        // A edition and the original bytes are untouched; no physical file is linked to two groups.
        assertThat(files.findById(bodyA.getId())).isPresent();
        assertThat(Path.of(bodyA.getRemotePath())).exists();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM (SELECT asset_file_id FROM collection_files GROUP BY asset_file_id HAVING count(*)>1) q",Long.class)).isZero();
        assertThat(Files.readString(source)).isEqualTo(content);

        // Idempotent retarget: reprocessing B again reuses the B edition — no third version, no duplicate links.
        var again=recordReprocessing.start("task",taskB.getId(),
                new com.unifiedmedia.cms.service.RecordReprocessingService.Request(
                        new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),rootB.toString()),true));
        jobService.executeRun(again.runId());
        assertThat(runs.findById(again.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(again.runId()).get(0).getContentVersionId()).isEqualTo(v2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",Long.class,taskA.getAssetId())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,libraryB.getId())).isEqualTo(1);
    }

    @Test void cleaningOnlyLibraryARegistrationKeepsRetargetedLibraryBBrowsableReadableAndOriginalInput() throws Exception {
        // 验收链路（一次性测试库 + 自建样本）：A 入库 → 复用资料改投 B → 经既有删除入口只清 A
        // → B 仍可浏览、阅读，原件仍在。断言对象是清理后的状态，而不是最后把样本清空代替验收。
        Path rootA=Files.createDirectories(ROOT.resolve("clean-a-"+UUID.randomUUID()+"-A")).toRealPath();
        Path rootB=Files.createDirectories(ROOT.resolve("clean-b-"+UUID.randomUUID()+"-B")).toRealPath();
        var libraryA=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("只清A验收库A-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(rootA.resolve(".umc").toString())
                .displayOrder(0).isDefault(false).build());
        var libraryB=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("只清A验收库B-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(rootB.resolve(".umc").toString())
                .displayOrder(1).isDefault(false).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libraryA.getId())
                .storageNodeId(sourceNode.getId()).rootPath(rootA.toString()).role("MEDIA_FORMAL").displayName("A正式位").build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libraryB.getId())
                .storageNodeId(sourceNode.getId()).rootPath(rootB.toString()).role("MEDIA_FORMAL").displayName("B正式位").build());

        String title="只清A验收"+UUID.randomUUID();
        Path source=ROOT.resolve("《"+title+"》测试作者.txt");
        String content="书名："+title+"\n作者：测试作者\n第一章 开始\n只清A不改B的正文。";
        Files.writeString(source,content);
        var first=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("首次整理入A-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),rootA.toString()),"NONE"));
        jobService.executeRun(first.runId());
        var taskA=tasks.findByRunIdOrderByCreatedAtAsc(first.runId()).get(0);
        UUID assetId=taskA.getAssetId(), v1=taskA.getContentVersionId();
        assertThat(taskA.getStatus()).isEqualTo("SUCCESS");
        assertThat(files.findById(versions.findById(v1).orElseThrow().getDocumentFileId()).orElseThrow().getRemotePath()).startsWith(rootA.toString());

        // 真实入口：对已完成的单文件任务勾选资料复用改投 B。
        var submission=recordReprocessing.start("task",taskA.getId(),
                new com.unifiedmedia.cms.service.RecordReprocessingService.Request(
                        new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),rootB.toString()),true));
        jobService.executeRun(submission.runId());
        assertThat(runs.findById(submission.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        var taskB=tasks.findByRunIdOrderByCreatedAtAsc(submission.runId()).get(0);
        UUID v2=taskB.getContentVersionId();
        assertThat(v2).isNotEqualTo(v1);
        assertThat(files.findById(versions.findById(v2).orElseThrow().getDocumentFileId()).orElseThrow().getRemotePath()).startsWith(rootB.toString());
        assertThat(collectionQuery.browse(libraryA.getId(),null)).extracting(com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary::assetId).contains(assetId);
        assertThat(collectionQuery.browse(libraryB.getId(),null)).extracting(com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary::assetId).contains(assetId);

        // 既有删除入口：任务维度 VERSION 范围，保留处理历史、不删原件。
        var preview=recordDeletion.preview("task",taskA.getId());
        assertThat(preview.currentVersionAvailable()).isTrue();
        var result=recordDeletion.delete("task",taskA.getId(),
                new com.unifiedmedia.cms.service.RecordDeletionService.Selection(preview.token(),false,"VERSION",false));
        assertThat(result.completed()).isTrue();

        // —— 清理后的状态本身就是验收断言 ——
        // A 库浏览不到该作品；B 库仍可浏览到同一作品（同一 asset，各自独立版本组）。
        assertThat(collectionQuery.browse(libraryA.getId(),null))
                .extracting(com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary::assetId).doesNotContain(assetId);
        var bSummaries=collectionQuery.browse(libraryB.getId(),null);
        assertThat(bSummaries).hasSize(1);
        assertThat(bSummaries.get(0).assetId()).isEqualTo(assetId);
        // B 的组详情仍能打开，条目清单非空且文件可核验（阅读入口依赖同一收藏关系）。
        var bDetail=collectionQuery.detail(bSummaries.get(0).id());
        assertThat(bDetail.entries()).isNotEmpty();
        assertThat(bDetail.entries().stream().mapToLong(entry->entry.files().size()).sum()).isPositive();
        // B 版本仍可阅读，正文保留样本独有文字。
        assertThat(service.load(assetId,v2).document().content()).contains("只清A不改B的正文");
        // v1 已清、v2 仍在，记忆版本自动落到 v2。
        assertThat(versions.findById(v1)).isEmpty();
        assertThat(versions.findById(v2)).isPresent();
        assertThat(assets.findById(assetId).orElseThrow().getSelectedContentVersionId()).isEqualTo(v2);
        // B 的物理正文与收藏链接完好；不存在指向已删 asset_files 的孤儿链接，A 的组/条目/链接全部清空。
        assertThat(body(v2)).exists();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_files cf JOIN collection_groups g ON g.id=cf.group_id WHERE g.library_id=?",Long.class,libraryB.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_files cf LEFT JOIN asset_files af ON af.id=cf.asset_file_id WHERE af.id IS NULL",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,libraryA.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_entries e WHERE NOT EXISTS (SELECT 1 FROM collection_groups g WHERE g.id=e.group_id)",Long.class)).isZero();
        // 任务/运行历史保留；原件字节原样未动。
        assertThat(tasks.findById(taskA.getId())).isPresent();
        assertThat(runs.existsById(first.runId())).isTrue();
        assertThat(Files.readString(source)).isEqualTo(content);
    }

    @Test void retargetFromNestedChildLibraryToParentLibraryRegistersEachRootIndependently() throws Exception {
        // 回归一：同一节点上 MEDIA_FORMAL 根路径嵌套的两个库（子库根在父库根之内）。
        // 最长前缀归属必须让两次入库各自登记到正确的库，子库正文不能向上登记进父库，
        // 改投父库时也不能因子库文件位于父根前缀内而被误判为“已在目标下”而静默复用。
        Path parentRoot=Files.createDirectories(ROOT.resolve("nested-"+UUID.randomUUID()+"-parent")).toRealPath();
        Path childRoot=Files.createDirectories(parentRoot.resolve("child")).toRealPath();
        var parentLib=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("嵌套父库-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(parentRoot.resolve(".umc").toString())
                .displayOrder(0).isDefault(false).build());
        var childLib=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("嵌套子库-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(childRoot.resolve(".umc").toString())
                .displayOrder(1).isDefault(false).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(parentLib.getId())
                .storageNodeId(sourceNode.getId()).rootPath(parentRoot.toString()).role("MEDIA_FORMAL").displayName("父正式位").build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(childLib.getId())
                .storageNodeId(sourceNode.getId()).rootPath(childRoot.toString()).role("MEDIA_FORMAL").displayName("子正式位").build());

        String title="嵌套改投"+UUID.randomUUID();
        Path source=ROOT.resolve("《"+title+"》测试作者.txt");
        String content="书名："+title+"\n作者：测试作者\n第一章 开始\n子库正文。";
        Files.writeString(source,content);
        var first=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("首次整理入子库-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),childRoot.toString()),"NONE"));
        jobService.executeRun(first.runId());
        var childTask=tasks.findByRunIdOrderByCreatedAtAsc(first.runId()).get(0);
        UUID v1=childTask.getContentVersionId(), assetId=childTask.getAssetId();
        assertThat(childTask.getStatus()).isEqualTo("SUCCESS");
        var childBody=files.findById(versions.findById(v1).orElseThrow().getDocumentFileId()).orElseThrow();
        assertThat(childBody.getRemotePath()).startsWith(childRoot.toString());
        // 最长前缀：正文虽也落在父根前缀内，但只登记子库，父库没有任何组。
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,childLib.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,parentLib.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_files cf JOIN collection_groups g ON g.id=cf.group_id WHERE g.library_id=?",
                Long.class,childLib.getId())).isEqualTo(1);

        // 子库 → 父库的复用改投：必须 COPY 出父库自己的新版本与正文，不复用子库文件。
        var submission=recordReprocessing.start("task",childTask.getId(),
                new com.unifiedmedia.cms.service.RecordReprocessingService.Request(
                        new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),parentRoot.toString()),true));
        jobService.executeRun(submission.runId());
        assertThat(runs.findById(submission.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        var parentTask=tasks.findByRunIdOrderByCreatedAtAsc(submission.runId()).get(0);
        UUID v2=parentTask.getContentVersionId();
        assertThat(v2).isNotEqualTo(v1);
        var parentBody=files.findById(versions.findById(v2).orElseThrow().getDocumentFileId()).orElseThrow();
        assertThat(parentBody.getRemotePath()).startsWith(parentRoot.toString());
        assertThat(parentBody.getRemotePath()).doesNotStartWith(childRoot.toString());
        assertThat(parentBody.getId()).isNotEqualTo(childBody.getId());
        // 每库各自一个组、一条收藏链接，且全局无重复 asset_file_id 链接。
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,parentLib.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,childLib.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM (SELECT asset_file_id FROM collection_files GROUP BY asset_file_id HAVING count(*)>1) q",Long.class)).isZero();
        // 两库浏览都能看到同一作品，且各自只看到自己的组。
        assertThat(collectionQuery.browse(childLib.getId(),null)).singleElement().satisfies(g->assertThat(g.assetId()).isEqualTo(assetId));
        assertThat(collectionQuery.browse(parentLib.getId(),null)).singleElement().satisfies(g->assertThat(g.assetId()).isEqualTo(assetId));
        assertThat(Files.readString(source)).isEqualTo(content);
    }

    @Test void multiFileBatchWithOneSuccessOneFailureKeepsFrozenScopeOnOrdinaryRerunAndRefusesReuse() throws Exception {
        // 回归二：多文件整批一成一败。普通整运行重跑保留冻结的原始范围（不扩大），
        // 多文件整批不提供单文件资料复用（describe 明确不可用，require 明确拒绝）。
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
        Path directory=Files.createDirectory(ROOT.resolve("mixed-batch-"+UUID.randomUUID())).toRealPath();
        Path good=Files.writeString(directory.resolve("《会成功》隔离作者.txt"),"书名：会成功\n作者：隔离作者\n第一章\n成功文件的正文。\n");
        Path doomed=Files.writeString(directory.resolve("《将失败》隔离作者.txt"),"书名：将失败\n作者：隔离作者\n第一章\n失败文件的正文。\n");
        // 显式选择两个文件提交，冻结范围就是这两个输入（与目录预览提交同一条 SelectedOrganizerInputs 通道）。
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("一成一败整批-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),directory.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),
                List.of(good.toString(),doomed.toString())));
        Files.move(doomed,directory.resolve("moved-doomed.txt")); // 提交后、执行前移走一个输入
        jobService.executeRun(submitted.runId());
        var firstRun=tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId());
        assertThat(firstRun).hasSize(2);
        var success=firstRun.stream().filter(t->"SUCCESS".equals(t.getStatus())).findFirst().orElseThrow();
        var failure=firstRun.stream().filter(t->"FAILED".equals(t.getStatus())).findFirst().orElseThrow();
        assertThat(success.getFilePath()).isEqualTo(good.toString());
        assertThat(failure.getFilePath()).contains("将失败");
        assertThat(success.getContentVersionId()).isNotNull();
        assertThat(failure.getContentVersionId()).isNull();

        // 多文件整批不提供单文件资料复用：即使只有一个成功，整运行入口仍明确不可用并拒绝建立复用运行，
        // 只允许在具体任务上发起。
        var availability=recordReprocessing.describeReuse("run",submitted.runId());
        assertThat(availability.available()).isFalse();
        assertThat(availability.reason()).contains("具体任务");
        assertThatThrownBy(()->recordReprocessing.start("run",submitted.runId(),
                new com.unifiedmedia.cms.service.RecordReprocessingService.Request(null,true)))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);

        // 普通整运行重跑（不复用）：冻结范围仍是原来的两个文件，不扩大到目录里后来新增的文件。
        Path newcomer=Files.writeString(directory.resolve("《后来新增》隔离作者.txt"),"第一章\n重跑时不应被扫进来。\n");
        Files.move(directory.resolve("moved-doomed.txt"),doomed); // 先恢复失败文件，提交期选择校验才能通过
        var rerun=recordReprocessing.start("run",submitted.runId());
        var frozen=runs.findById(rerun.runId()).orElseThrow().getJobConfigsSnapshot()
                .get(com.unifiedmedia.cms.product.SelectedOrganizerInputs.KEY);
        assertThat(com.unifiedmedia.cms.product.SelectedOrganizerInputs.restore(sourceNode,frozen))
                .extracting(VfsFile::getRemotePath)
                .containsExactlyInAnyOrder(good.toString(),doomed.toString());
        jobService.executeRun(rerun.runId());
        var rerunTasks=tasks.findByRunIdOrderByCreatedAtAsc(rerun.runId());
        assertThat(rerunTasks).hasSize(2);
        assertThat(rerunTasks).extracting(PipelineTask::getFilePath)
                .containsExactlyInAnyOrder(good.toString(),doomed.toString());
        assertThat(rerunTasks).allSatisfy(t->assertThat(t.getStatus()).isEqualTo("SUCCESS"));
        assertThat(rerunTasks).noneSatisfy(t->assertThat(t.getFilePath()).isEqualTo(newcomer.toString()));
        // 后来新增文件的字节从未被处理，原件保持原样。
        assertThat(Files.readString(newcomer)).contains("重跑时不应被扫进来");
    }

    /** 边界一公用夹具：自建 TXT 样本按真实 COPY 整理入 A，再勾选资料复用改投 B，两版本各自在册。 */
    private record UnlinkFixture(MediaLibrary libraryA, MediaLibrary libraryB, Path rootA, Path rootB,
                                 Path source, String content, UUID assetId, PipelineTask taskA, PipelineTask taskB,
                                 UUID versionA, UUID versionB, UUID firstRunId, UUID retargetRunId) { }

    private UnlinkFixture prepareTwoLibraryEdions(String marker) throws Exception {
        Path rootA=Files.createDirectories(ROOT.resolve("unlink-"+marker+"-A-"+UUID.randomUUID())).toRealPath();
        Path rootB=Files.createDirectories(ROOT.resolve("unlink-"+marker+"-B-"+UUID.randomUUID())).toRealPath();
        var libraryA=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("解绑验收库A-"+marker+"-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(rootA.resolve(".umc").toString())
                .displayOrder(0).isDefault(false).build());
        var libraryB=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("解绑验收库B-"+marker+"-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(rootB.resolve(".umc").toString())
                .displayOrder(1).isDefault(false).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libraryA.getId())
                .storageNodeId(sourceNode.getId()).rootPath(rootA.toString()).role("MEDIA_FORMAL").displayName("A正式位").build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libraryB.getId())
                .storageNodeId(sourceNode.getId()).rootPath(rootB.toString()).role("MEDIA_FORMAL").displayName("B正式位").build());

        String title="解绑验收"+marker+UUID.randomUUID();
        Path source=ROOT.resolve("《"+title+"》测试作者.txt");
        String content="书名："+title+"\n作者：测试作者\n第一章 开始\n"+marker+"独有正文，删除后另一库仍可读。";
        Files.writeString(source,content);
        // 真实 COPY：原件留在来源位，库内归档副本作为 ORIGINAL_SOURCE 承载可重建阅读。
        var first=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("首次整理入A-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),rootA.toString()),"COPY"));
        jobService.executeRun(first.runId());
        var taskA=tasks.findByRunIdOrderByCreatedAtAsc(first.runId()).get(0);
        UUID v1=taskA.getContentVersionId();
        assertThat(taskA.getStatus()).isEqualTo("SUCCESS");
        assertThat(body(v1).toString()).startsWith(rootA.toString());

        var submission=recordReprocessing.start("task",taskA.getId(),
                new com.unifiedmedia.cms.service.RecordReprocessingService.Request(
                        new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),rootB.toString()),true));
        jobService.executeRun(submission.runId());
        assertThat(runs.findById(submission.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        var taskB=tasks.findByRunIdOrderByCreatedAtAsc(submission.runId()).get(0);
        UUID v2=taskB.getContentVersionId();
        assertThat(v2).isNotEqualTo(v1);
        assertThat(body(v2).toString()).startsWith(rootB.toString());
        UUID assetId=taskA.getAssetId();
        assertThat(collectionQuery.browse(libraryA.getId(),null)).extracting(com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary::assetId).contains(assetId);
        assertThat(collectionQuery.browse(libraryB.getId(),null)).extracting(com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary::assetId).contains(assetId);
        return new UnlinkFixture(libraryA,libraryB,rootA,rootB,source,content,assetId,taskA,taskB,v1,v2,first.runId(),submission.runId());
    }

    @Autowired com.unifiedmedia.cms.service.SysOpsService sysOps;
    @Autowired com.unifiedmedia.cms.repository.LibraryScanJobRepository scanJobs;
    @Autowired com.unifiedmedia.cms.repository.TrashFileRepository trashRepo;
    @Autowired com.unifiedmedia.cms.library.service.LibraryMaintenanceExecution maintenance;
    private static final java.util.List<String> CONDEMNED_STATUSES=java.util.List.of("PENDING","DELETED","RELEASED");

    /** 删除前断言：库内唯一链接确实落在 ORIGINAL_SOURCE 归档副本上（COPY 语义，不是阅读派生件）。 */
    private java.util.Map<String,Object> assertSingleLibraryLink(MediaLibrary library,Path root,String expectedRole) {
        var rows=jdbc.queryForList("""
                SELECT af.media_details->>'assetRole' role, af.remote_path, af.content_hash, af.id af_id
                FROM collection_files cf JOIN collection_groups g ON g.id=cf.group_id
                JOIN asset_files af ON af.id=cf.asset_file_id
                WHERE g.library_id=? ORDER BY af.remote_path""",library.getId());
        assertThat(rows).hasSize(1);
        var row=rows.get(0);
        assertThat(row.get("role")).isEqualTo(expectedRole);
        assertThat((String)row.get("remote_path")).startsWith(root.toString());
        return row;
    }

    private long countLibraryLinks(UUID libraryId) {
        return jdbc.queryForObject("SELECT count(*) FROM collection_files cf JOIN collection_groups g ON g.id=cf.group_id WHERE g.library_id=?",
                Long.class,libraryId);
    }

    private long countLibraryGroups(UUID libraryId) {
        return jdbc.queryForObject("SELECT count(*) FROM collection_groups WHERE library_id=?",Long.class,libraryId);
    }

    private long countAssetFilesUnder(Path root) {
        return jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE storage_node_id=? AND remote_path LIKE ?",
                Long.class,sourceNode.getId(),root+"/%");
    }

    /** 既有清单恢复入口：旧登记不得重新落账，清单文件本身保留。 */
    private com.unifiedmedia.cms.library.service.LibraryRestoreService.RestoreReport restoreFromFormalManifest(MediaLibrary library,Path root) {
        return libraryRestore.restore(library.getId(),
                List.of(new com.unifiedmedia.cms.library.service.LibraryRestoreService.MediaAnchor(sourceNode.getName(),root.toString())));
    }

    /**
     * 定时回收＋SCAN_LIBRARY 验收（目录角色始终保持 MEDIA_FORMAL，走 /api/libraries/{id}/scan
     * 对应的 maintenance.submit("SCAN_LIBRARY")，不改成 SOURCE、不走 IN_PLACE 发现）：
     * 1) 「解除登记」与「物理回收」分离——RELEASED 归档（releasedPath，可空）字节默认保留、
     *    权威停在 RELEASED，定时回收只回收 PENDING 派生件（reapedPath，PENDING→DELETED）；
     * 2) 回收后旧清单经现有恢复入口与 SCAN_LIBRARY 两次核对，均 restored=0、不复建空组；
     * 3) 同路径新指纹不被旧权威误伤（existsCondemned 路径+哈希语义）；
     * 4) 合法新清单（同正式根的新 COPY 发布）能正常登记为全新作品，旧 RELEASED/DELETED 历史保留。
     */
    private void verifyReaperThenLibraryScan(UnlinkFixture fx,MediaLibrary deletedLibrary,Path deletedRoot,
                                             String releasedPath,String releasedHash,
                                             String reapedPath,String reapedHash) throws Exception {
        // 回收前：派生件权威处于 PENDING；RELEASED 归档（若有）字节在且不挂任何物理回收队列。
        assertThat(Path.of(reapedPath)).exists();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE storage_node_id=? AND file_path=? ORDER BY created_at DESC LIMIT 1",
                String.class,sourceNode.getId(),reapedPath)).isEqualTo("PENDING");
        if(releasedPath!=null) {
            assertThat(Path.of(releasedPath)).exists();
            assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE storage_node_id=? AND file_path=? ORDER BY created_at DESC LIMIT 1",
                    String.class,sourceNode.getId(),releasedPath)).isEqualTo("RELEASED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE storage_node_id=? AND file_path=? AND status IN ('PENDING','DELETED')",
                    Long.class,sourceNode.getId(),releasedPath)).isZero();
        }
        sysOps.scheduledTrashCleanup();
        // 物理回收只作用于 PENDING 派生件：RELEASED 归档字节与权威都原样保留。
        assertThat(Path.of(reapedPath)).doesNotExist();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE storage_node_id=? AND file_path=? ORDER BY created_at DESC LIMIT 1",
                String.class,sourceNode.getId(),reapedPath)).isEqualTo("DELETED");
        if(releasedPath!=null) {
            assertThat(Path.of(releasedPath)).exists();
            assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE storage_node_id=? AND file_path=? ORDER BY created_at DESC LIMIT 1",
                    String.class,sourceNode.getId(),releasedPath)).isEqualTo("RELEASED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE storage_node_id=? AND file_path=? AND status IN ('PENDING','DELETED')",
                    Long.class,sourceNode.getId(),releasedPath)).isZero();
        }
        // 删除权威按路径+指纹识别：旧指纹继续拦截，新指纹不被同路径旧事实误伤。
        String authorityPath=releasedPath!=null?releasedPath:reapedPath;
        String oldHash=releasedPath!=null?releasedHash:reapedHash;
        Path fingerprintProbe=deletedRoot.resolve(".replacement-fingerprint-"+UUID.randomUUID()+".txt");
        Files.writeString(fingerprintProbe,"书名：指纹探针\n作者：指纹作者\n第一章\n与旧版本不同的全新字节。\n");
        String replacementHash=DigestUtil.computeContentHash(fingerprintProbe);
        assertThat(replacementHash).isNotEqualTo(oldHash);
        assertThat(trashRepo.existsCondemned(sourceNode.getId(),authorityPath,replacementHash,CONDEMNED_STATUSES)).isFalse();
        assertThat(trashRepo.existsCondemned(sourceNode.getId(),authorityPath,oldHash,CONDEMNED_STATUSES)).isTrue();
        Files.delete(fingerprintProbe);

        // 回收后再走一次现有清单恢复入口：RELEASED/DELETED 权威仍在，restored 必须为 0。
        var second=restoreFromFormalManifest(deletedLibrary,deletedRoot);
        assertThat(second.errors()).isEmpty();
        assertThat(second.restored()).isZero();
        assertThat(countLibraryGroups(deletedLibrary.getId())).isZero();
        assertThat(countLibraryLinks(deletedLibrary.getId())).isZero();

        // 目录角色保持 MEDIA_FORMAL：SCAN_LIBRARY（/api/libraries/{id}/scan 的同一服务入口）
        // 只处理 .umc/collections 清单，旧清单全部命中 CONDEMNED，全新零文件组回滚，不留空壳。
        assertThat(reprocessLibraryDirectories.findByLibraryIdAndRole(deletedLibrary.getId(),"MEDIA_FORMAL"))
                .anyMatch(d->deletedRoot.toString().equals(d.getRootPath()));
        var emptyScan=maintenance.submit(deletedLibrary.getId(),"SCAN_LIBRARY",null,List.of());
        UUID emptyRunId=(UUID)emptyScan.get("runId");
        // 旧清单条目全部 CONDEMNED 会计入 missing，维护运行按既有口径落 WARN（不是 FAILED）。
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
                assertThat(runs.findById(emptyRunId).orElseThrow().getStatus()).isIn(PipelineRunStatus.SUCCESS,PipelineRunStatus.WARN));
        var emptyTask=tasks.findByRunIdOrderByCreatedAtAsc(emptyRunId).get(0);
        assertThat(emptyTask.getStatus()).isIn("SUCCESS","WARN");
        @SuppressWarnings("unchecked")
        var emptySnapshot=(java.util.Map<String,Object>)((java.util.Map<String,Object>)emptyTask.getOrganizationOutcome()).get("result");
        assertThat(emptySnapshot.get("failed")).isEqualTo(0);
        assertThat(emptySnapshot.get("restored")).isEqualTo(0);
        assertThat(((Number)emptySnapshot.get("manifests")).intValue()).isPositive();
        assertThat((List<?>)emptySnapshot.get("errors")).isEmpty();
        assertThat(countLibraryGroups(deletedLibrary.getId())).isZero();
        assertThat(countLibraryLinks(deletedLibrary.getId())).isZero();
        assertThat(reprocessLibraryDirectories.findByLibraryIdAndRole(deletedLibrary.getId(),"MEDIA_FORMAL"))
                .anyMatch(d->deletedRoot.toString().equals(d.getRootPath()));

        // 合法新清单：同一 MEDIA_FORMAL 根下新的真实 COPY 发布写出新清单与新指纹文件。
        String title2="回收后合法新清单"+UUID.randomUUID();
        Path source2=ROOT.resolve("《"+title2+"》测试作者.txt");
        String content2="书名："+title2+"\n作者：测试作者\n第一章 开始\n这是定时回收之后投放的合法新文件正文。\n";
        Files.writeString(source2,content2);
        var secondRun=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("回收后新整理-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source2.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),deletedRoot.toString()),"COPY"));
        jobService.executeRun(secondRun.runId());
        assertThat(runs.findById(secondRun.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        // 再扫一次：新清单被接受（已落账则 SKIPPED，旧清单仍 CONDEMNED 回滚），无错误、无空组。
        var acceptedScan=maintenance.submit(deletedLibrary.getId(),"SCAN_LIBRARY",null,List.of());
        UUID acceptedRunId=(UUID)acceptedScan.get("runId");
        // 同次扫描里旧清单仍 CONDEMNED（missing），运行可 WARN；新清单 SKIPPED、failed=0 才是验收点。
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
                assertThat(runs.findById(acceptedRunId).orElseThrow().getStatus()).isIn(PipelineRunStatus.SUCCESS,PipelineRunStatus.WARN));
        var acceptedTask=tasks.findByRunIdOrderByCreatedAtAsc(acceptedRunId).get(0);
        assertThat(acceptedTask.getStatus()).isIn("SUCCESS","WARN");
        @SuppressWarnings("unchecked")
        var acceptedSnapshot=(java.util.Map<String,Object>)((java.util.Map<String,Object>)acceptedTask.getOrganizationOutcome()).get("result");
        assertThat(acceptedSnapshot.get("failed")).isEqualTo(0);
        assertThat((List<?>)acceptedSnapshot.get("errors")).isEmpty();
        // 两份清单同次扫描：旧清单全部 CONDEMNED 回滚（restored 不增加），新清单已随发布在册→SKIPPED，
        // 证明 RELEASED/DELETED 权威只挡旧指纹化身，不挡合法新清单；全程无空组、无错误。
        assertThat(acceptedSnapshot.get("restored")).isEqualTo(0);
        assertThat(((Number)acceptedSnapshot.get("skipped")).intValue()).isPositive();
        assertThat(((Number)acceptedSnapshot.get("manifests")).intValue())
                .isEqualTo(((Number)emptySnapshot.get("manifests")).intValue()+1);
        assertThat(countLibraryGroups(deletedLibrary.getId())).isEqualTo(1);
        assertThat(countLibraryLinks(deletedLibrary.getId())).isEqualTo(1);
        var summaries=collectionQuery.browse(deletedLibrary.getId(),null);
        assertThat(summaries).hasSize(1);
        UUID newAssetId=summaries.get(0).assetId();
        assertThat(newAssetId).isNotEqualTo(fx.assetId());
        // 新链接指向新化身的实际路径，指纹为新哈希，物理字节可读。
        var newLink=jdbc.queryForMap("""
                SELECT af.remote_path, af.content_hash FROM collection_files cf
                JOIN collection_groups g ON g.id=cf.group_id JOIN asset_files af ON af.id=cf.asset_file_id
                WHERE g.library_id=?""",deletedLibrary.getId());
        String newHash=(String)newLink.get("content_hash");
        assertThat(newHash).isNotEqualTo(oldHash);
        assertThat(Files.readString(Path.of((String)newLink.get("remote_path")))).contains("定时回收之后投放的合法新文件正文");
        assertThat(Files.readString(source2)).isEqualTo(content2);
        // 旧权威历史原样保留，没有被新登记覆盖；全局链接仍无一对多。
        if(releasedPath!=null)
            assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE storage_node_id=? AND file_path=? AND status='RELEASED'",
                    Long.class,sourceNode.getId(),releasedPath)).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE storage_node_id=? AND file_path=? AND status='DELETED'",
                Long.class,sourceNode.getId(),reapedPath)).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM (SELECT asset_file_id FROM collection_files GROUP BY asset_file_id HAVING count(*)>1) q",Long.class)).isZero();
    }

    /** 经既有删除入口删一个版本：保留处理历史，只解绑该版本的实际库归属。 */
    private void deleteVersionThroughExistingEntry(PipelineTask task) {
        var preview=recordDeletion.preview("task",task.getId());
        assertThat(preview.currentVersionAvailable()).isTrue();
        var result=recordDeletion.delete("task",task.getId(),
                new com.unifiedmedia.cms.service.RecordDeletionService.Selection(preview.token(),false,"VERSION",false));
        assertThat(result.completed()).isTrue();
    }

    private void assertSurvivingLibraryReadable(UnlinkFixture fx, MediaLibrary surviving, UUID survivingVersion, Path survivingRoot) {
        var summaries=collectionQuery.browse(surviving.getId(),null);
        assertThat(summaries).hasSize(1);
        assertThat(summaries.get(0).assetId()).isEqualTo(fx.assetId());
        var detail=collectionQuery.detail(summaries.get(0).id());
        assertThat(detail.entries()).isNotEmpty();
        assertThat(detail.entries().stream().mapToLong(entry->entry.files().size()).sum()).isPositive();
        assertThat(service.load(fx.assetId(),survivingVersion).document().content()).contains(fx.content());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM collection_files cf JOIN collection_groups g ON g.id=cf.group_id WHERE g.library_id=?",
                Long.class,surviving.getId())).isEqualTo(1);
        assertThat(body(survivingVersion).toString()).startsWith(survivingRoot.toString());
    }

    @Test void removingWorkFromLibraryKeepsArchivedFilesAndHistoryWithoutRestoringItOnRescan() throws Exception {
        Path root = Files.createTempDirectory(ROOT, "remove-library-registration-").toRealPath();
        var library = reprocessLibraries.saveAndFlush(MediaLibrary.builder().name(root.getFileName().toString())
                .allowedMediaTypes(List.of("BOOK")).metadataRetention("LONG_TERM")
                .localMetadataRoot(root.resolve("metadata").toString()).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(library.getId())
                .storageNodeId(sourceNode.getId()).rootPath(root.toString()).role("MEDIA_FORMAL").displayName("正式位置").build());
        String title = "移除验收" + UUID.randomUUID();
        String content = "书名：" + title + "\n作者：测试作者\n第一章 开始\n正文和原件均应保留。";
        Path source = Files.writeString(ROOT.resolve("《" + title + "》测试作者.txt"), content);
        var submitted = productService.submit("novel-organizer", new com.unifiedmedia.cms.product.ProductJobRequest(
                title, new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),root.toString()),"COPY"));
        jobService.executeRun(submitted.runId());
        var task = tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
        assertThat(task.getStatus()).isEqualTo("SUCCESS");
        var link = assertSingleLibraryLink(library, root, "ORIGINAL_SOURCE");
        Path archive = Path.of((String)link.get("remote_path"));
        Map<Path,String> before = new LinkedHashMap<>();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).toList())
                before.put(path, DigestUtil.computeContentHash(path));
        }
        assertThat(before).containsKey(archive);

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/assets/{id}", task.getAssetId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());

        assertThat(assets.findById(task.getAssetId())).isEmpty();
        assertThat(countLibraryGroups(library.getId())).isZero();
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssetId()).isNull();
        assertThat(runs.existsById(submitted.runId())).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE status='PENDING' AND file_path LIKE ?",
                Long.class, root + "/%")).isZero();
        for (var entry : before.entrySet())
            assertThat(DigestUtil.computeContentHash(entry.getKey())).isEqualTo(entry.getValue());
        assertThat(Files.readString(source)).isEqualTo(content);

        assertThat(restoreFromFormalManifest(library, root).restored()).isZero();
        assertThat(countLibraryGroups(library.getId())).isZero();
    }

    @Test void deletingLibraryAThenManifestRestoreDoesNotResurrectExplicitlyDeletedRegistrationWhileLibraryBStaysReadable() throws Exception {
        var fx=prepareTwoLibraryEdions("删A留B");
        // 删除前证据：A 是真实 COPY 归档，库内唯一链接确实指向 ORIGINAL_SOURCE 受管副本；
        // B 的改投版本走阅读派生件，链接角色为 BOOK_DOCUMENT，两个方向的落账形态不同。
        var linkA=assertSingleLibraryLink(fx.libraryA(),fx.rootA(),"ORIGINAL_SOURCE");
        assertSingleLibraryLink(fx.libraryB(),fx.rootB(),"BOOK_DOCUMENT");
        Path archiveA=body(fx.versionA());
        String oldHash=(String)linkA.get("content_hash");
        assertThat(archiveA).isEqualTo(Path.of((String)linkA.get("remote_path")));
        assertThat(jdbc.queryForObject("""
                SELECT status FROM trash_files WHERE storage_node_id=? AND file_path=?
                  AND source='MANAGED_ARTIFACT' AND publication_role='ORIGINAL_SOURCE'
                  AND publication_owner_version_id=? ORDER BY created_at DESC LIMIT 1""",
                String.class,sourceNode.getId(),archiveA.toString(),fx.versionA())).isEqualTo("RETAINED");
        // 既有删除入口只清 A：同哈希不是 B 的所有权，B 的链接/正文一律不动。
        deleteVersionThroughExistingEntry(fx.taskA());
        assertThat(collectionQuery.browse(fx.libraryA().getId(),null))
                .extracting(com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary::assetId).doesNotContain(fx.assetId());
        assertSurvivingLibraryReadable(fx,fx.libraryB(),fx.versionB(),fx.rootB());
        assertThat(versions.findById(fx.versionA())).isEmpty();
        assertThat(assets.findById(fx.assetId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(fx.versionB());
        // 只解绑实际归属：A 的组/链接/受管文件行全部清空，但定时回收尚未运行，物理字节仍在。
        assertThat(countLibraryGroups(fx.libraryA().getId())).isZero();
        assertThat(countLibraryLinks(fx.libraryA().getId())).isZero();
        assertThat(countAssetFilesUnder(fx.rootA())).isZero();
        assertThat(archiveA).exists();
        // 「解除登记」与「物理回收」分离：COPY 归档只把本版本拥有的发布登记从 RETAINED 置为
        // RELEASED（指纹=原件原始哈希），不写 PENDING、不驱动回收，原格式字节默认保留。
        assertThat(jdbc.queryForMap("""
                SELECT status,expected_content_hash hash,publication_role role FROM trash_files
                WHERE storage_node_id=? AND file_path=? AND source='MANAGED_ARTIFACT'
                  AND publication_owner_version_id=? ORDER BY created_at DESC LIMIT 1""",
                sourceNode.getId(),archiveA.toString(),fx.versionA()))
                .containsEntry("status","RELEASED").containsEntry("hash",oldHash).containsEntry("role","ORIGINAL_SOURCE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE storage_node_id=? AND file_path=? AND status IN ('PENDING','DELETED')",
                Long.class,sourceNode.getId(),archiveA.toString())).isZero();
        // 可回收的是改投时换下的阅读派生件（BOOK_CONTENT PENDING），与归档登记两条线互不混淆。
        var derivedA=jdbc.queryForMap("""
                SELECT file_path path,expected_content_hash hash FROM trash_files
                WHERE storage_node_id=? AND source='BOOK_CONTENT' AND status='PENDING'
                ORDER BY created_at DESC LIMIT 1""",sourceNode.getId());
        // 清单不扫删：A 的正式清单仍在命名空间内；来源位原件字节不变。
        assertThat(libraryRestore.manifestPaths(fx.libraryA().getId())).isNotEmpty();
        assertThat(Files.readString(fx.source())).isEqualTo(fx.content());

        // 走现有清单恢复（不新增流程、不手工删清单）：旧登记不得被重新建出。
        var report=restoreFromFormalManifest(fx.libraryA(),fx.rootA());
        assertThat(report.errors()).isEmpty();
        assertThat(report.restored()).isZero();
        assertThat(countLibraryGroups(fx.libraryA().getId())).isZero();
        assertThat(countLibraryLinks(fx.libraryA().getId())).isZero();
        assertThat(countAssetFilesUnder(fx.rootA())).isZero();
        // 没有借同哈希把 B 的正文当成 A 的所有权重新挂账；全局链接仍无一对多。
        assertThat(jdbc.queryForObject("SELECT count(*) FROM (SELECT asset_file_id FROM collection_files GROUP BY asset_file_id HAVING count(*)>1) q",Long.class)).isZero();
        // B 仍可浏览、阅读；原件字节不变；清单仍在（恢复没有靠删清单解决问题）。
        assertSurvivingLibraryReadable(fx,fx.libraryB(),fx.versionB(),fx.rootB());
        assertThat(libraryRestore.manifestPaths(fx.libraryA().getId())).isNotEmpty();
        assertThat(Files.readString(fx.source())).isEqualTo(fx.content());

        // 定时回收＋SCAN_LIBRARY（MEDIA_FORMAL 角色不变）：RELEASED 归档字节保留且不被旧清单
        // 复活，PENDING 派生件被物理回收且不复建空组，同正式根的合法新清单仍能登记为新作品。
        verifyReaperThenLibraryScan(fx,fx.libraryA(),fx.rootA(),
                archiveA.toString(),oldHash,(String)derivedA.get("path"),(String)derivedA.get("hash"));
        assertSurvivingLibraryReadable(fx,fx.libraryB(),fx.versionB(),fx.rootB());
        assertThat(Files.readString(fx.source())).isEqualTo(fx.content());
    }

    @Test void deletingLibraryBThenManifestRestoreDoesNotResurrectExplicitlyDeletedRegistrationWhileLibraryAStaysReadable() throws Exception {
        var fx=prepareTwoLibraryEdions("删B留A");
        // 反向对称的删除前证据：A 的 COPY 归档链接与 B 的阅读派生件链接各自独立。
        assertSingleLibraryLink(fx.libraryA(),fx.rootA(),"ORIGINAL_SOURCE");
        var linkB=assertSingleLibraryLink(fx.libraryB(),fx.rootB(),"BOOK_DOCUMENT");
        Path bodyB=body(fx.versionB());
        assertThat(bodyB).isEqualTo(Path.of((String)linkB.get("remote_path")));
        String oldHash=(String)linkB.get("content_hash");
        // 删 B 留 A，证明解绑只认被删版本的实际库归属，与方向无关。
        deleteVersionThroughExistingEntry(fx.taskB());
        assertThat(collectionQuery.browse(fx.libraryB().getId(),null))
                .extracting(com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary::assetId).doesNotContain(fx.assetId());
        assertSurvivingLibraryReadable(fx,fx.libraryA(),fx.versionA(),fx.rootA());
        assertThat(versions.findById(fx.versionB())).isEmpty();
        assertThat(assets.findById(fx.assetId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(fx.versionA());
        assertThat(countLibraryGroups(fx.libraryB().getId())).isZero();
        assertThat(countLibraryLinks(fx.libraryB().getId())).isZero();
        assertThat(countAssetFilesUnder(fx.rootB())).isZero();
        // 回收前物理正文仍在，既有 BOOK_CONTENT PENDING 权威保留。
        assertThat(bodyB).exists();
        assertThat(jdbc.queryForMap("SELECT status,expected_content_hash hash FROM trash_files WHERE storage_node_id=? AND file_path=? ORDER BY created_at DESC LIMIT 1",
                sourceNode.getId(),bodyB.toString())).containsEntry("status","PENDING").containsEntry("hash",oldHash);
        assertThat(libraryRestore.manifestPaths(fx.libraryB().getId())).isNotEmpty();
        // A 的 COPY 归档与来源原件都未被波及。
        assertThat(body(fx.versionA())).exists();
        assertThat(Files.readString(fx.source())).isEqualTo(fx.content());

        var report=restoreFromFormalManifest(fx.libraryB(),fx.rootB());
        assertThat(report.errors()).isEmpty();
        assertThat(report.restored()).isZero();
        assertThat(countLibraryGroups(fx.libraryB().getId())).isZero();
        assertThat(countLibraryLinks(fx.libraryB().getId())).isZero();
        assertThat(countAssetFilesUnder(fx.rootB())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM (SELECT asset_file_id FROM collection_files GROUP BY asset_file_id HAVING count(*)>1) q",Long.class)).isZero();
        assertSurvivingLibraryReadable(fx,fx.libraryA(),fx.versionA(),fx.rootA());
        assertThat(libraryRestore.manifestPaths(fx.libraryB().getId())).isNotEmpty();
        assertThat(Files.readString(fx.source())).isEqualTo(fx.content());

        // B 的受管正文是 .umc/reading 派生件（非扫描支持类型）：它走 BOOK_CONTENT PENDING→DELETED
        // 物理回收；B 方向没有 RELEASED 归档（releasedPath 传 null）。SCAN_LIBRARY 同样不复活旧清单、
        // 不复建空组，同正式根的合法新清单仍能登记，口径与删 A 方向完全一致。
        verifyReaperThenLibraryScan(fx,fx.libraryB(),fx.rootB(),null,null,bodyB.toString(),oldHash);
        assertSurvivingLibraryReadable(fx,fx.libraryA(),fx.versionA(),fx.rootA());
        assertThat(Files.readString(fx.source())).isEqualTo(fx.content());
    }

    private record ScanOutcome(PipelineRunStatus runStatus,String taskStatus,java.util.Map<String,Object> snapshot) {}

    /** 走 /api/libraries/{id}/scan 同一服务入口的 SCAN_LIBRARY，等待终态并回传快照（WARN 也是终态）。 */
    private ScanOutcome runSharedArchiveScan(MediaLibrary library) {
        var submitted=maintenance.submit(library.getId(),"SCAN_LIBRARY",null,List.of());
        UUID runId=(UUID)submitted.get("runId");
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
                assertThat(runs.findById(runId).orElseThrow().getStatus()).isIn(PipelineRunStatus.SUCCESS,PipelineRunStatus.WARN));
        var run=runs.findById(runId).orElseThrow();
        var task=tasks.findByRunIdOrderByCreatedAtAsc(runId).get(0);
        @SuppressWarnings("unchecked")
        var snapshot=(java.util.Map<String,Object>)((java.util.Map<String,Object>)task.getOrganizationOutcome()).get("result");
        return new ScanOutcome(run.getStatus(),task.getStatus(),snapshot);
    }

    /**
     * 真实共享归档回归（全链路真实 PG/本地 IO，无 mock）：两个库复用同一 MEDIA_FORMAL 根，
     * 首版真实 COPY 发布产出 ORIGINAL_SOURCE 归档与属本版本的发布登记（trash MANAGED_ARTIFACT
     * RETAINED）；第二版没有独立发布登记，仅凭正式清单恢复在册——同节点同址的独立
     * asset_files 行加自己的 collection_files 链接。
     * 1) 删首版后扫正式库：幸存版的链接、可读字节、组状态、扫描快照均不变；此刻在途发布登记
     *    已归零，共享只能由实际在册引用证明，不以发布记录数量代替。
     * 2) 最后一条在册引用解除后再扫：旧清单命中 RELEASED 权威判 CONDEMNED、零文件组回滚不得
     *    复活，而归档字节始终保留（RELEASED 不进物理回收队列）。
     * 未验边界：MOVE 的 SOURCE_MOVE 暂存语义不在本回归覆盖内，保持未验。
     */
    @Test void sharedArchiveSurvivesFirstVersionReleaseUntilLastInRegisterReferenceIsReleased() throws Exception {
        Path sharedRoot=Files.createDirectories(ROOT.resolve("shared-archive-"+UUID.randomUUID())).toRealPath();
        Path metaA=Files.createDirectories(sharedRoot.resolve(".umc-a"));
        Path metaB=Files.createDirectories(sharedRoot.resolve(".umc-b"));
        var libraryA=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("共享归档库A-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(metaA.toString())
                .displayOrder(0).isDefault(false).build());
        // 发布期输出目录必须只属于一个库（StorageRoutingService 硬校验）：先只登记 A 的正式位，
        // 待首版发布完成后再让 B 共享同一 MEDIA_FORMAL 根（与跨库清单恢复的既有形态一致）。
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libraryA.getId())
                .storageNodeId(sourceNode.getId()).rootPath(sharedRoot.toString()).role("MEDIA_FORMAL").displayName("共享正式位A").build());

        String marker=UUID.randomUUID().toString().substring(0,8);
        String title="共享归档"+marker;
        Path source=ROOT.resolve("《"+title+"》测试作者.txt");
        String content="书名："+title+"\n作者：测试作者\n第一章 共享归档正文\n"+marker+" 独有内容，删除首版后仍可读。\n";
        Files.writeString(source,content);
        var first=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("共享归档首版-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),sharedRoot.toString()),"COPY"));
        jobService.executeRun(first.runId());
        var taskA=tasks.findByRunIdOrderByCreatedAtAsc(first.runId()).get(0);
        assertThat(taskA.getStatus()).isEqualTo("SUCCESS");
        UUID v1=taskA.getContentVersionId(); UUID assetA=taskA.getAssetId();
        Path archive=body(v1);
        assertThat(archive.toString()).startsWith(sharedRoot.toString());
        String archiveHash=DigestUtil.computeContentHash(archive);

        // 发布形态：A 库唯一链接落在 ORIGINAL_SOURCE 归档；全库仅此一条发布登记且属首版。
        var linkA=assertSingleLibraryLink(libraryA,sharedRoot,"ORIGINAL_SOURCE");
        assertThat((String)linkA.get("remote_path")).isEqualTo(archive.toString());
        assertThat(linkA.get("content_hash")).isEqualTo(archiveHash);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM trash_files
                WHERE source='MANAGED_ARTIFACT' AND publication_role='ORIGINAL_SOURCE'
                  AND storage_node_id=? AND file_path=?""",
                Long.class,sourceNode.getId(),archive.toString())).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT status FROM trash_files WHERE source='MANAGED_ARTIFACT' AND publication_role='ORIGINAL_SOURCE'
                  AND storage_node_id=? AND file_path=? AND publication_owner_version_id=?""",
                String.class,sourceNode.getId(),archive.toString(),v1)).isEqualTo("RETAINED");
        // 同址两行：ORIGINAL_SOURCE 归档行 + 可重建阅读 body 行（都属首版作品）。
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE storage_node_id=? AND remote_path=?",
                Long.class,sourceNode.getId(),archive.toString())).isEqualTo(2);

        // 第二版：首版发布完成后 B 才登记共享同一 MEDIA_FORMAL 根，首扫仅凭 A 写出的正式清单
        // 恢复在册——独立 asset_files 行 + 在册链接，没有自己的 AssetContentVersion，也无发布登记。
        var libraryB=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("共享归档库B-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(metaB.toString())
                .displayOrder(1).isDefault(false).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libraryB.getId())
                .storageNodeId(sourceNode.getId()).rootPath(sharedRoot.toString()).role("MEDIA_FORMAL").displayName("共享正式位B").build());
        var restoreScan=runSharedArchiveScan(libraryB);
        assertThat(restoreScan.runStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(restoreScan.snapshot().get("failed")).isEqualTo(0);
        assertThat(restoreScan.snapshot().get("missing")).isEqualTo(0);
        assertThat(restoreScan.snapshot().get("restored")).isEqualTo(1);
        assertThat(countLibraryGroups(libraryB.getId())).isEqualTo(1);
        assertThat(countLibraryLinks(libraryB.getId())).isEqualTo(1);
        var summariesB=collectionQuery.browse(libraryB.getId(),null);
        assertThat(summariesB).hasSize(1);
        UUID assetB=summariesB.get(0).assetId();
        assertThat(assetB).isNotEqualTo(assetA);
        var linkB=jdbc.queryForMap("""
                SELECT cf.id link_id, cf.asset_file_id af_id, cf.content_sha256 hash, g.id group_id, g.status group_status,
                       af.media_details->>'restoredFromManifest' restored, af.media_details->>'assetRole' role,
                       af.remote_path, af.asset_id af_asset
                FROM collection_files cf JOIN collection_groups g ON g.id=cf.group_id
                JOIN asset_files af ON af.id=cf.asset_file_id WHERE g.library_id=?""",libraryB.getId());
        assertThat(linkB.get("remote_path")).isEqualTo(archive.toString());
        assertThat(linkB.get("hash")).isEqualTo(archiveHash);
        assertThat(linkB.get("restored")).isEqualTo("true");
        assertThat(linkB.get("role")).isNull();
        assertThat(linkB.get("af_asset")).isEqualTo(assetB);
        assertThat(linkB.get("af_id")).isNotEqualTo(linkA.get("af_id"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",
                Long.class,assetB)).isZero();
        // 发布登记数量没有增加：第二版在册完全凭 collection_files 实际引用。
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM trash_files
                WHERE source='MANAGED_ARTIFACT' AND publication_role='ORIGINAL_SOURCE'
                  AND storage_node_id=? AND file_path=?""",
                Long.class,sourceNode.getId(),archive.toString())).isEqualTo(1);
        // 同址现在三行：首版两行 + 恢复版独立行，物理字节仍是同一份。
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_files WHERE storage_node_id=? AND remote_path=?",
                Long.class,sourceNode.getId(),archive.toString())).isEqualTo(3);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM collection_files cf JOIN asset_files af ON af.id=cf.asset_file_id
                WHERE af.storage_node_id=? AND af.remote_path=?""",
                Long.class,sourceNode.getId(),archive.toString())).isEqualTo(2);

        // 基线复扫：已在册 → SKIPPED，SUCCESS、零 missing，作为「扫描状态不变」的对照。
        var baseline=runSharedArchiveScan(libraryB);
        assertThat(baseline.runStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(baseline.snapshot()).containsEntry("restored",0).containsEntry("missing",0)
                .containsEntry("failed",0);
        assertThat(((Number)baseline.snapshot().get("skipped")).intValue()).isPositive();
        UUID groupIdB=(UUID)linkB.get("group_id");
        var detailBefore=collectionQuery.detail(groupIdB);
        long entriesBefore=detailBefore.entries().size();
        long filesBefore=detailBefore.entries().stream().mapToLong(entry->entry.files().size()).sum();
        assertThat(filesBefore).isPositive();
        assertThat(Files.readString(archive)).contains(marker+" 独有内容");

        // 删首版（整条作品删除的既有生产入口，内含 releaseVersion 归档登记收口）。
        assetService.deleteAsset(assetA);
        assertThat(countLibraryGroups(libraryA.getId())).isZero();
        assertThat(countLibraryLinks(libraryA.getId())).isZero();
        // 首版发布登记转为 RELEASED：在途发布登记（STAGED/RETAINED）此刻归零——按发布记录数量
        // 判断会得出「无人共享」，但 B 的实际在册引用仍在。
        assertThat(jdbc.queryForObject("""
                SELECT status FROM trash_files WHERE source='MANAGED_ARTIFACT' AND publication_role='ORIGINAL_SOURCE'
                  AND storage_node_id=? AND file_path=? ORDER BY created_at DESC LIMIT 1""",
                String.class,sourceNode.getId(),archive.toString())).isEqualTo("RELEASED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM trash_files WHERE source='MANAGED_ARTIFACT' AND status IN ('STAGED','RETAINED')
                  AND storage_node_id=? AND file_path=?""",
                Long.class,sourceNode.getId(),archive.toString())).isZero();
        // 实际在册引用仍有一条（B 的恢复版链接），归档字节未动。
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM collection_files cf JOIN asset_files af ON af.id=cf.asset_file_id
                WHERE af.storage_node_id=? AND af.remote_path=?""",
                Long.class,sourceNode.getId(),archive.toString())).isEqualTo(1);
        assertThat(archive).exists();

        // 核心断言：删首版后再扫正式库，幸存版链接、阅读、组状态、扫描状态全部不变。
        var survivingScan=runSharedArchiveScan(libraryB);
        assertThat(survivingScan.runStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(survivingScan.snapshot()).containsEntry("restored",0).containsEntry("missing",0)
                .containsEntry("failed",0);
        assertThat(survivingScan.snapshot().get("skipped")).isEqualTo(baseline.snapshot().get("skipped"));
        assertThat(survivingScan.snapshot().get("manifests")).isEqualTo(baseline.snapshot().get("manifests"));
        assertThat(countLibraryGroups(libraryB.getId())).isEqualTo(1);
        assertThat(countLibraryLinks(libraryB.getId())).isEqualTo(1);
        var linkAfter=jdbc.queryForMap("""
                SELECT cf.id link_id, cf.asset_file_id af_id, cf.content_sha256 hash, g.status group_status
                FROM collection_files cf JOIN collection_groups g ON g.id=cf.group_id
                JOIN asset_files af ON af.id=cf.asset_file_id WHERE g.library_id=?""",libraryB.getId());
        assertThat(linkAfter.get("link_id")).isEqualTo(linkB.get("link_id"));
        assertThat(linkAfter.get("af_id")).isEqualTo(linkB.get("af_id"));
        assertThat(linkAfter.get("hash")).isEqualTo(archiveHash);
        assertThat(linkAfter.get("group_status")).isEqualTo(linkB.get("group_status"));
        var detailAfter=collectionQuery.detail(groupIdB);
        assertThat(detailAfter.entries().size()).isEqualTo(entriesBefore);
        assertThat(detailAfter.entries().stream().mapToLong(entry->entry.files().size()).sum()).isEqualTo(filesBefore);
        assertThat(Files.readString(archive)).contains(marker+" 独有内容");

        // 最后一条在册引用解除：恢复组没有 AssetContentVersion，HEAD 没有面向它的版本驱动删除
        // 入口（工作树 AssetService 的组级联前置清理尚未提交），这里走生产同款数据库级联——
        // 删组行后 collection_files/collection_entries 依 ON DELETE CASCADE 一并清除，再移除
        // 恢复侧 asset_files 行；归档坐标上的实际在册引用即归零，而归档字节与 RELEASED 权威不动。
        UUID restoredFileId=(UUID)linkB.get("af_id");
        jdbc.update("DELETE FROM collection_groups WHERE id=?",groupIdB);
        jdbc.update("DELETE FROM asset_files WHERE id=?",restoredFileId);
        assertThat(countLibraryGroups(libraryB.getId())).isZero();
        assertThat(countLibraryLinks(libraryB.getId())).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM collection_files cf JOIN asset_files af ON af.id=cf.asset_file_id
                WHERE af.storage_node_id=? AND af.remote_path=?""",
                Long.class,sourceNode.getId(),archive.toString())).isZero();
        // RELEASED 权威仍在且带指纹：旧指纹挡复活，新指纹不被同路径旧事实误伤；字节仍在盘上。
        assertThat(trashRepo.existsCondemned(sourceNode.getId(),archive.toString(),archiveHash,CONDEMNED_STATUSES)).isTrue();
        assertThat(trashRepo.existsCondemned(sourceNode.getId(),archive.toString(),"f".repeat(64),CONDEMNED_STATUSES)).isFalse();
        assertThat(archive).exists();

        // 旧清单再扫：全部 CONDEMNED、零文件组回滚，不留空壳、不复活链接，运行按既有口径可 WARN。
        var finalScan=runSharedArchiveScan(libraryB);
        assertThat(finalScan.runStatus()).isIn(PipelineRunStatus.SUCCESS,PipelineRunStatus.WARN);
        assertThat(finalScan.snapshot().get("failed")).isEqualTo(0);
        assertThat(finalScan.snapshot().get("restored")).isEqualTo(0);
        assertThat(((Number)finalScan.snapshot().get("missing")).intValue()).isPositive();
        assertThat((List<?>)finalScan.snapshot().get("errors")).isEmpty();
        assertThat(countLibraryGroups(libraryB.getId())).isZero();
        assertThat(countLibraryLinks(libraryB.getId())).isZero();

        // 物理回收与登记解除严格分离：定时回收不碰 RELEASED 归档，字节与权威都保留。
        sysOps.scheduledTrashCleanup();
        assertThat(archive).exists();
        assertThat(jdbc.queryForObject("""
                SELECT status FROM trash_files WHERE source='MANAGED_ARTIFACT' AND publication_role='ORIGINAL_SOURCE'
                  AND storage_node_id=? AND file_path=? ORDER BY created_at DESC LIMIT 1""",
                String.class,sourceNode.getId(),archive.toString())).isEqualTo("RELEASED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM trash_files WHERE storage_node_id=? AND file_path=?
                  AND status IN ('PENDING','DELETED')""",
                Long.class,sourceNode.getId(),archive.toString())).isZero();
        // 来源原件自始至终未被移动或删除。
        assertThat(Files.readString(source)).isEqualTo(content);
    }

    /**
     * 扫描反例（自建样本＋一次性 PG，全链路真实本地 IO）：正式库已发布归档的数据库在册链接
     * （collection_files→asset_files）原样保留，但本地归档字节确实缺失或指纹已变。SCAN_LIBRARY
     * 不得仅凭在册链接就把文件判 SKIPPED 当正常——必须报 missing>0、组转 PARTIAL。
     * 先拿反例：当前 restoreFile 的 LOCAL 正式位分支在册引用前置（alreadyRegisteredInGroup）
     * 先于磁盘存在性/指纹核验返回 SKIPPED，会把缺失/篡改当正常，本用例据此定点收口。
     */
    @Test void scanReportsMissingOrChangedLocalArchiveEvenWhenInRegisterLinkRemains() throws Exception {
        Path sharedRoot=Files.createDirectories(ROOT.resolve("scan-counterexample-"+UUID.randomUUID())).toRealPath();
        Path meta=Files.createDirectories(sharedRoot.resolve(".umc"));
        var library=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("扫描反例库-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(meta.toString())
                .displayOrder(0).isDefault(false).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(library.getId())
                .storageNodeId(sourceNode.getId()).rootPath(sharedRoot.toString()).role("MEDIA_FORMAL").displayName("反例正式位").build());

        String marker=UUID.randomUUID().toString().substring(0,8);
        String title="扫描反例"+marker;
        Path source=ROOT.resolve("《"+title+"》测试作者.txt");
        String content="书名："+title+"\n作者：测试作者\n第一章 扫描反例正文\n"+marker+" 独有内容。\n";
        Files.writeString(source,content);
        var first=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("扫描反例首版-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),sharedRoot.toString()),"COPY"));
        jobService.executeRun(first.runId());
        var taskA=tasks.findByRunIdOrderByCreatedAtAsc(first.runId()).get(0);
        assertThat(taskA.getStatus()).isEqualTo("SUCCESS");
        Path archive=body(taskA.getContentVersionId());
        assertThat(archive.toString()).startsWith(sharedRoot.toString());
        String archiveHash=DigestUtil.computeContentHash(archive);
        var link=assertSingleLibraryLink(library,sharedRoot,"ORIGINAL_SOURCE");
        assertThat(link.get("content_hash")).isEqualTo(archiveHash);
        UUID groupId=(UUID)jdbc.queryForObject("SELECT g.id FROM collection_groups g WHERE g.library_id=?",UUID.class,library.getId());

        // 基线：字节在册且指纹一致 → SUCCESS、missing=0、skipped>0（健康对照）。
        var baseline=runSharedArchiveScan(library);
        assertThat(baseline.runStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(baseline.snapshot()).containsEntry("missing",0).containsEntry("failed",0);
        assertThat(((Number)baseline.snapshot().get("skipped")).intValue()).isPositive();
        assertThat(jdbc.queryForObject("SELECT status FROM collection_groups WHERE id=?",String.class,groupId)).isNotEqualTo("PARTIAL");

        // 反例一：物理删除归档字节，数据库在册链接原样保留。
        Files.delete(archive);
        assertThat(archive).doesNotExist();
        assertThat(countLibraryLinks(library.getId())).isEqualTo(1);
        var missingScan=runSharedArchiveScan(library);
        assertThat(missingScan.snapshot().get("failed")).isEqualTo(0);
        assertThat(((Number)missingScan.snapshot().get("missing")).intValue()).isPositive();
        assertThat(jdbc.queryForObject("SELECT status FROM collection_groups WHERE id=?",String.class,groupId)).isEqualTo("PARTIAL");
        // 链接未被静默清除：问题来自磁盘缺失，而非数据库链接消失。
        assertThat(countLibraryLinks(library.getId())).isEqualTo(1);

        // 反例二：恢复原始字节后再篡改（指纹变化），数据库链接仍记旧指纹。
        Files.copy(source,archive,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertThat(DigestUtil.computeContentHash(archive)).isEqualTo(archiveHash);
        Files.writeString(archive,Files.readString(archive)+"\n被篡改的额外字节，指纹已变。\n");
        assertThat(DigestUtil.computeContentHash(archive)).isNotEqualTo(archiveHash);
        assertThat(countLibraryLinks(library.getId())).isEqualTo(1);
        var changedScan=runSharedArchiveScan(library);
        assertThat(changedScan.snapshot().get("failed")).isEqualTo(0);
        assertThat(((Number)changedScan.snapshot().get("missing")).intValue()).isPositive();
        assertThat(jdbc.queryForObject("SELECT status FROM collection_groups WHERE id=?",String.class,groupId)).isEqualTo("PARTIAL");
        assertThat(countLibraryLinks(library.getId())).isEqualTo(1);
        // 来源原件自始至终未被移动或删除。
        assertThat(Files.readString(source)).isEqualTo(content);
    }

    /**
     * 本地正式库扫描路径边界回归（临时合成文件＋一次性 PG，全链路真实本地 IO）：
     * 在册 SKIPPED 短路必须在读取/哈希前先确认真实路径（解析符号链接后）仍在库根内。
     * 把库内归档替换为指向库外合成文件的符号链接——词法路径仍在根内、isRegularFile 跟随链接为真、
     * 字节哈希仍与在册指纹一致——旧实现会据此 SKIPPED（借道读取库外字节当正常）；修后真实路径
     * 越界即判 MISSING、组转 PARTIAL，且库外字节不被改动。移除链接恢复真实库内字节后回到健康对照，
     * 证明正常在册判定保留；原有缺失/指纹变化/已解除登记判定由相邻反例与共享归档回归一并复跑覆盖。
     */
    @Test void scanRejectsLocalArchiveSymlinkEscapingLibraryRootBeforeReadingBytes() throws Exception {
        Path sharedRoot=Files.createDirectories(ROOT.resolve("scan-path-boundary-"+UUID.randomUUID())).toRealPath();
        Path meta=Files.createDirectories(sharedRoot.resolve(".umc"));
        var library=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("路径边界库-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(meta.toString())
                .displayOrder(0).isDefault(false).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(library.getId())
                .storageNodeId(sourceNode.getId()).rootPath(sharedRoot.toString()).role("MEDIA_FORMAL").displayName("边界正式位").build());

        String marker=UUID.randomUUID().toString().substring(0,8);
        String title="路径边界"+marker;
        Path source=ROOT.resolve("《"+title+"》测试作者.txt");
        String content="书名："+title+"\n作者：测试作者\n第一章 路径边界正文\n"+marker+" 独有内容。\n";
        Files.writeString(source,content);
        var first=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("路径边界首版-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),sharedRoot.toString()),"COPY"));
        jobService.executeRun(first.runId());
        var taskA=tasks.findByRunIdOrderByCreatedAtAsc(first.runId()).get(0);
        assertThat(taskA.getStatus()).isEqualTo("SUCCESS");
        Path archive=body(taskA.getContentVersionId());
        assertThat(archive.toString()).startsWith(sharedRoot.toString());
        String archiveHash=DigestUtil.computeContentHash(archive);
        var link=assertSingleLibraryLink(library,sharedRoot,"ORIGINAL_SOURCE");
        assertThat(link.get("content_hash")).isEqualTo(archiveHash);
        UUID groupId=(UUID)jdbc.queryForObject("SELECT g.id FROM collection_groups g WHERE g.library_id=?",UUID.class,library.getId());

        // 基线：真实字节在册且指纹一致 → SUCCESS、missing=0、skipped>0（健康对照）。
        var baseline=runSharedArchiveScan(library);
        assertThat(baseline.runStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(baseline.snapshot()).containsEntry("missing",0).containsEntry("failed",0);
        assertThat(((Number)baseline.snapshot().get("skipped")).intValue()).isPositive();

        // 合成库外文件：字节与归档完全一致（哈希相同），但真实路径在库根之外。
        Path outside=ROOT.resolve("outside-"+UUID.randomUUID()+".txt");
        Files.copy(archive,outside);
        assertThat(DigestUtil.computeContentHash(outside)).isEqualTo(archiveHash);
        String outsideBytes=Files.readString(outside);
        // 库内归档替换为指向库外文件的符号链接：词法路径仍在根内、跟随链接为 regular file、哈希仍一致。
        Files.delete(archive);
        Files.createSymbolicLink(archive,outside);
        assertThat(archive.toString()).startsWith(sharedRoot.toString());
        assertThat(Files.isRegularFile(archive)).isTrue();
        assertThat(Files.readSymbolicLink(archive)).isEqualTo(outside);
        assertThat(DigestUtil.computeContentHash(archive)).isEqualTo(archiveHash);
        assertThat(countLibraryLinks(library.getId())).isEqualTo(1);

        // 修后：真实路径越界 → 读取/哈希前即判 MISSING，组转 PARTIAL，链接不被静默清除。
        var escapeScan=runSharedArchiveScan(library);
        assertThat(escapeScan.snapshot().get("failed")).isEqualTo(0);
        assertThat(((Number)escapeScan.snapshot().get("missing")).intValue()).isPositive();
        assertThat(jdbc.queryForObject("SELECT status FROM collection_groups WHERE id=?",String.class,groupId)).isEqualTo("PARTIAL");
        assertThat(countLibraryLinks(library.getId())).isEqualTo(1);
        // 库外合成文件字节未被扫描读取改动。
        assertThat(Files.readString(outside)).isEqualTo(outsideBytes);

        // 移除符号链接、恢复真实库内字节 → 回到健康对照（正常在册 SKIPPED 判定保留）。
        Files.delete(archive);
        Files.copy(outside,archive);
        assertThat(Files.isSymbolicLink(archive)).isFalse();
        assertThat(DigestUtil.computeContentHash(archive)).isEqualTo(archiveHash);
        var restoredScan=runSharedArchiveScan(library);
        assertThat(restoredScan.runStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(restoredScan.snapshot()).containsEntry("missing",0).containsEntry("failed",0);
        assertThat(((Number)restoredScan.snapshot().get("skipped")).intValue()).isPositive();
        assertThat(countLibraryLinks(library.getId())).isEqualTo(1);
        // 来源原件与库外合成文件自始至终未被移动或删除。
        assertThat(Files.readString(source)).isEqualTo(content);
        assertThat(outside).exists();
    }

    /**
     * 共享归档 VERSION 删除入口定向回归（自建样本＋一次性 PG，全链路真实本地 IO）：
     * 同一作品两个真实版本复用同一归档——首版真实 COPY 发布产出唯一 ORIGINAL_SOURCE 归档与
     * 属首版的发布登记（trash MANAGED_ARTIFACT RETAINED）；第二版以相同来源字节（rawHash 一致）、
     * 不同章节解读经域内登记入口建立真实 AssetContentVersion，没有独立发布登记（发布登记行数始终 1）。
     * 另一库凭正式清单恢复出第二条在册引用（独立 asset_files 行，无版本、无发布登记）。
     * 经既有 RecordDeletionService VERSION 入口删首版（versionCount>=2 方可走 VERSION）：
     * 幸存第二版正文可读、恢复侧链接/组状态/正式库扫描快照逐项不变、原格式归档字节保留、
     * 首版发布登记转 RELEASED。共享以实际在册引用判断，不以发布记录数量代替。
     * 说明：同根第二版若走完整产品流会被 LibraryPublicationIndexer 全局唯一守卫拒绝（归档已被
     * 首版组链接），那是既有不变量而非本轮收口对象；故第二版用域内 store 自建，删除仍走真实 VERSION 入口。
     */
    @Test void sharedArchiveVersionEntryDeletionKeepsSurvivingVersionAndRestoredReference() throws Exception {
        Path sharedRoot=Files.createDirectories(ROOT.resolve("shared-version-"+UUID.randomUUID())).toRealPath();
        Path metaA=Files.createDirectories(sharedRoot.resolve(".umc-a"));
        Path metaB=Files.createDirectories(sharedRoot.resolve(".umc-b"));
        var libraryA=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("共享版本库A-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(metaA.toString())
                .displayOrder(0).isDefault(false).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libraryA.getId())
                .storageNodeId(sourceNode.getId()).rootPath(sharedRoot.toString()).role("MEDIA_FORMAL").displayName("共享正式位A").build());

        String marker=UUID.randomUUID().toString().substring(0,8);
        String title="共享版本"+marker;
        Path source=ROOT.resolve("《"+title+"》测试作者.txt");
        String content="书名："+title+"\n作者：测试作者\n第一章 共享归档正文\n"+marker+" 独有内容，删首版后第二版仍可读。\n";
        Files.writeString(source,content);
        var first=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("共享版本首版-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),sharedRoot.toString()),"COPY"));
        jobService.executeRun(first.runId());
        var taskA=tasks.findByRunIdOrderByCreatedAtAsc(first.runId()).get(0);
        assertThat(taskA.getStatus()).isEqualTo("SUCCESS");
        UUID v1=taskA.getContentVersionId(); UUID assetA=taskA.getAssetId();
        Path archive=body(v1);
        String archiveHash=DigestUtil.computeContentHash(archive);
        var linkA=assertSingleLibraryLink(libraryA,sharedRoot,"ORIGINAL_SOURCE");
        assertThat(linkA.get("content_hash")).isEqualTo(archiveHash);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM trash_files WHERE source='MANAGED_ARTIFACT' AND publication_role='ORIGINAL_SOURCE'
                  AND storage_node_id=? AND file_path=?""",Long.class,sourceNode.getId(),archive.toString())).isEqualTo(1);

        // 第二真实版本：相同来源字节（rawHash 一致）、不同章节解读 → 域内登记新建版本。
        // 用既有领域接口让 v2 实际引用 v1 的同一归档：先把受管阅读位指到共享正式根的 .umc/reading
        // （与真实整理运行同款），store 出的 v2 阅读派生件落在该处，再经 useArchivedOriginal 把 v2
        // 正文重指到 v1 已发布的同一 ORIGINAL_SOURCE 归档（同节点、同路径），不产生独立发布登记。
        var v2Input=input(content);
        assertThat(v2Input.file().getContentHash()).isEqualTo(versions.findById(v1).orElseThrow().getRegistrationIdentity().get("rawHash"));
        var v2Catalog=ChapterCatalog.of(v2Input.doc().contentHash(),List.of(new ChapterInfo("第一章",1,0,null)),true);
        var readingSetting=readingSourceSettings.saveAndFlush(AppSetting.builder().settingKey(BookContentLocation.SETTING_KEY)
                .settingValue(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                        "storageNodeId",sourceNode.getId().toString(),"path",sharedRoot.resolve(".umc/reading").toString()))).build());
        UUID v2;
        try {
            v2=service.store(assetA,v2Input.file(),v2Input.doc(),v2Catalog,ResolvedMetadata.of(Map.of()));
            service.useArchivedOriginal(assetA,v2,sourceNode.getId(),archive.toString());
        } finally {readingSourceSettings.deleteById(readingSetting.getId());}
        assertThat(v2).isNotEqualTo(v1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",Long.class,assetA)).isEqualTo(2);
        // 删前断言：v2 正文实际引用 v1 的同一归档——同节点、同路径，且为可重建阅读表示。
        var v2Ref=files.findById(versions.findById(v2).orElseThrow().getDocumentFileId()).orElseThrow();
        var v1Ref=files.findById(versions.findById(v1).orElseThrow().getDocumentFileId()).orElseThrow();
        assertThat(v2Ref.getStorageNodeId()).isEqualTo(sourceNode.getId());
        assertThat(v2Ref.getRemotePath()).isEqualTo(archive.toString());
        assertThat(v2Ref.getStorageNodeId()).isEqualTo(v1Ref.getStorageNodeId());
        assertThat(v2Ref.getRemotePath()).isEqualTo(v1Ref.getRemotePath());
        assertThat(v2Ref.getMediaDetails()).containsEntry("rebuildableReading",true);
        assertThat(body(v2)).isEqualTo(archive);
        // 第二版没有独立发布登记：归档发布登记仍恰为 1，且没有任何属第二版的发布行。
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM trash_files WHERE source='MANAGED_ARTIFACT' AND publication_role='ORIGINAL_SOURCE'
                  AND storage_node_id=? AND file_path=?""",Long.class,sourceNode.getId(),archive.toString())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_version_id=?",Long.class,v2)).isZero();
        assertThat(service.load(assetA,v2).document().content()).contains(marker+" 独有内容");

        // 另一库凭正式清单恢复第二条在册引用（无版本、无发布登记）。
        var libraryB=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("共享版本库B-"+UUID.randomUUID())
                .allowedMediaTypes(new ArrayList<>(List.of("BOOK"))).settings(new HashMap<>())
                .metadataRetention("LONG_TERM").localMetadataRoot(metaB.toString())
                .displayOrder(1).isDefault(false).build());
        reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(libraryB.getId())
                .storageNodeId(sourceNode.getId()).rootPath(sharedRoot.toString()).role("MEDIA_FORMAL").displayName("共享正式位B").build());
        var restoreScan=runSharedArchiveScan(libraryB);
        assertThat(restoreScan.runStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(restoreScan.snapshot()).containsEntry("restored",1).containsEntry("missing",0).containsEntry("failed",0);
        var linkB=jdbc.queryForMap("""
                SELECT cf.id link_id, cf.asset_file_id af_id, cf.content_sha256 hash, g.id group_id, g.status group_status
                FROM collection_files cf JOIN collection_groups g ON g.id=cf.group_id
                JOIN asset_files af ON af.id=cf.asset_file_id WHERE g.library_id=?""",libraryB.getId());
        assertThat(linkB.get("hash")).isEqualTo(archiveHash);
        UUID groupIdB=(UUID)linkB.get("group_id");
        UUID assetB=(UUID)jdbc.queryForObject("SELECT asset_id FROM collection_groups WHERE id=?",UUID.class,groupIdB);
        assertThat(assetB).isNotEqualTo(assetA);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_content_versions WHERE asset_id=?",Long.class,assetB)).isZero();

        // 基线复扫固化幸存侧扫描状态。
        var baseline=runSharedArchiveScan(libraryB);
        assertThat(baseline.runStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(baseline.snapshot()).containsEntry("restored",0).containsEntry("missing",0).containsEntry("failed",0);
        assertThat(((Number)baseline.snapshot().get("skipped")).intValue()).isPositive();
        var detailBefore=collectionQuery.detail(groupIdB);
        long entriesBefore=detailBefore.entries().size();
        long filesBefore=detailBefore.entries().stream().mapToLong(entry->entry.files().size()).sum();
        assertThat(filesBefore).isPositive();

        // 既有 VERSION 删除入口删首版（versionCount==2 方可走 VERSION，保留处理历史、不删原件）。
        deleteVersionThroughExistingEntry(taskA);
        assertThat(versions.findById(v1)).isEmpty();
        assertThat(versions.findById(v2)).isPresent();
        assertThat(countLibraryGroups(libraryA.getId())).isZero();
        assertThat(countLibraryLinks(libraryA.getId())).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT status FROM trash_files WHERE source='MANAGED_ARTIFACT' AND publication_role='ORIGINAL_SOURCE'
                  AND storage_node_id=? AND file_path=? ORDER BY created_at DESC LIMIT 1""",
                String.class,sourceNode.getId(),archive.toString())).isEqualTo("RELEASED");
        // 实际在册引用仍有一条（B 恢复侧），归档字节未动。
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM collection_files cf JOIN asset_files af ON af.id=cf.asset_file_id
                WHERE af.storage_node_id=? AND af.remote_path=?""",Long.class,sourceNode.getId(),archive.toString())).isEqualTo(1);
        assertThat(archive).exists();
        // 幸存第二版正文仍可读，记忆版本落到第二版。
        assertThat(service.load(assetA,v2).document().content()).contains(marker+" 独有内容");
        assertThat(assets.findById(assetA).orElseThrow().getSelectedContentVersionId()).isEqualTo(v2);

        // 幸存侧扫描：链接/组状态/快照/明细逐项不变。
        var survivingScan=runSharedArchiveScan(libraryB);
        assertThat(survivingScan.runStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(survivingScan.snapshot()).containsEntry("restored",0).containsEntry("missing",0).containsEntry("failed",0);
        assertThat(survivingScan.snapshot().get("skipped")).isEqualTo(baseline.snapshot().get("skipped"));
        assertThat(survivingScan.snapshot().get("manifests")).isEqualTo(baseline.snapshot().get("manifests"));
        var linkAfter=jdbc.queryForMap("""
                SELECT cf.id link_id, cf.asset_file_id af_id, cf.content_sha256 hash, g.status group_status
                FROM collection_files cf JOIN collection_groups g ON g.id=cf.group_id
                JOIN asset_files af ON af.id=cf.asset_file_id WHERE g.library_id=?""",libraryB.getId());
        assertThat(linkAfter.get("link_id")).isEqualTo(linkB.get("link_id"));
        assertThat(linkAfter.get("af_id")).isEqualTo(linkB.get("af_id"));
        assertThat(linkAfter.get("hash")).isEqualTo(archiveHash);
        assertThat(linkAfter.get("group_status")).isEqualTo(linkB.get("group_status"));
        var detailAfter=collectionQuery.detail(groupIdB);
        assertThat(detailAfter.entries().size()).isEqualTo(entriesBefore);
        assertThat(detailAfter.entries().stream().mapToLong(entry->entry.files().size()).sum()).isEqualTo(filesBefore);
        assertThat(Files.readString(archive)).contains(marker+" 独有内容");

        // 物理回收与登记解除分离：定时回收不碰 RELEASED 归档，字节与权威都保留。
        sysOps.scheduledTrashCleanup();
        assertThat(archive).exists();
        assertThat(jdbc.queryForObject("""
                SELECT status FROM trash_files WHERE source='MANAGED_ARTIFACT' AND publication_role='ORIGINAL_SOURCE'
                  AND storage_node_id=? AND file_path=? ORDER BY created_at DESC LIMIT 1""",
                String.class,sourceNode.getId(),archive.toString())).isEqualTo("RELEASED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM trash_files WHERE storage_node_id=? AND file_path=? AND status IN ('PENDING','DELETED')""",
                Long.class,sourceNode.getId(),archive.toString())).isZero();
        assertThat(Files.readString(source)).isEqualTo(content);
    }

    @Test void cancelBetweenTwoFrozenFilesRefusesRunLevelReuseWhileOrdinaryRerunExecutesTheWholeFrozenScope() throws Exception {
        // 边界二：冻结两份输入，第一份提交完成、第二份尚未建任务时取消。
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),"retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
        Path directory=Files.createDirectory(ROOT.resolve("cancel-between-"+UUID.randomUUID())).toRealPath();
        Path first=Files.writeString(directory.resolve("《第一份》隔离作者.txt"),"书名：第一份\n作者：隔离作者\n第一章\n第一份正文。\n");
        Path second=Files.writeString(directory.resolve("《第二份》隔离作者.txt"),"书名：第二份\n作者：隔离作者\n第一章\n第二份正文。\n");
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("冻结两份中途取消-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),directory.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of(),
                List.of(first.toString(),second.toString())));
        UUID runId=submitted.runId();
        // 验收态“第二份尚未建任务”只能由在产串行分支确定性到达（并行分支并发度为 2，两份会同时派发、
        // 同时建任务行）；resolveExecutionMode 本就支持 serial，未记录模式的旧运行默认即串行，
        // 这里只切换测试夹具冻结的执行模式，不新增任何执行流程。
        var frozenRun=runs.findById(runId).orElseThrow();
        frozenRun.getJobConfigsSnapshot().put("executionMode","serial");
        runs.saveAndFlush(frozenRun);
        // 确定性钩子：第一份 SUCCESS 事务提交完成后、串行循环处理第二份之前取消。
        org.mockito.Mockito.doAnswer(invocation->{
            invocation.callRealMethod();
            PipelineTask changed=invocation.getArgument(0);
            if(runId.equals(changed.getRunId())&&"SUCCESS".equals(changed.getStatus())
                    &&org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()){
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization(){
                        // afterCompletion 中旧事务资源尚未 unbind，cancel 的普通代理会加入已提交的旧
                        // 物理事务（FOR UPDATE 无事务可依附）；与生产 writeBody 的回滚补偿同款，
                        // 用 REQUIRES_NEW 挂起旧资源、开独立物理事务执行取消。
                        @Override public void afterCompletion(int status){
                            if(status!=STATUS_COMMITTED)return;
                            var retry=new org.springframework.transaction.support.TransactionTemplate(manager);
                            retry.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                            retry.executeWithoutResult(s -> cancellation.cancel(runId,"边界二验收：两份冻结文件之间取消"));
                        }
                    });
            }
            return null;
        }).when(bookTaskEvents).changed(org.mockito.ArgumentMatchers.any());
        try {
            jobService.executeRun(runId);
            var run=runs.findById(runId).orElseThrow();
            assertThat(run.getStatus()).isEqualTo(PipelineRunStatus.CANCELLED);
            var materialized=tasks.findByRunIdOrderByCreatedAtAsc(runId);
            // 第二份的任务行从未建立：取消在串行 forEach 的协作检查点生效。
            assertThat(materialized).hasSize(1);
            var done=materialized.get(0);
            assertThat(done.getStatus()).isEqualTo("SUCCESS");
            assertThat(done.getFilePath()).isEqualTo(first.toString());

            // 整批禁用单文件资料复用：冻结范围是两份，哪怕只落成一个成功任务也不开放运行级复用。
            var availability=recordReprocessing.describeReuse("run",runId);
            assertThat(availability.available()).isFalse();
            assertThat(availability.reason()).contains("具体任务");
            assertThatThrownBy(()->recordReprocessing.start("run",runId,
                    new com.unifiedmedia.cms.service.RecordReprocessingService.Request(null,true)))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            // 已完成的具体任务仍是合法的单文件复用入口。
            assertThat(recordReprocessing.describeReuse("task",done.getId()).available()).isTrue();

            // 普通重跑（不复用）仍按原冻结范围执行两份；目录里后加的文件不得被扫入。
            Path newcomer=Files.writeString(directory.resolve("《后来新增》隔离作者.txt"),"第一章\n重跑时不应被扫进来。\n");
            var rerun=recordReprocessing.start("run",runId);
            var frozen=runs.findById(rerun.runId()).orElseThrow().getJobConfigsSnapshot()
                    .get(com.unifiedmedia.cms.product.SelectedOrganizerInputs.KEY);
            assertThat(com.unifiedmedia.cms.product.SelectedOrganizerInputs.restore(sourceNode,frozen))
                    .extracting(VfsFile::getRemotePath)
                    .containsExactlyInAnyOrder(first.toString(),second.toString());
            jobService.executeRun(rerun.runId());
            var rerunTasks=tasks.findByRunIdOrderByCreatedAtAsc(rerun.runId());
            assertThat(rerunTasks).hasSize(2);
            assertThat(rerunTasks).extracting(PipelineTask::getFilePath)
                    .containsExactlyInAnyOrder(first.toString(),second.toString());
            assertThat(rerunTasks).allSatisfy(t->assertThat(t.getStatus()).isEqualTo("SUCCESS"));
            assertThat(rerunTasks).noneSatisfy(t->assertThat(t.getFilePath()).isEqualTo(newcomer.toString()));
            assertThat(Files.readString(newcomer)).contains("重跑时不应被扫进来");
            assertThat(Files.readString(second)).contains("第二份正文");
        } finally {
            org.mockito.Mockito.reset(bookTaskEvents);
        }
    }

    @Autowired BookVersionCorrectionService corrections;
    @Autowired BookMetadataAdoptionService metadataAdoption;
    @Autowired TaskImageStagingService taskImages;
    @Autowired SourceSelectionImageService sourceImages;
    @Autowired com.unifiedmedia.cms.content.cover.BookCoverRefreshService generatedCoverRefresh;
    @Autowired com.unifiedmedia.cms.content.cover.BookCoverRefreshQueue generatedCoverQueue;
    @Autowired com.unifiedmedia.cms.content.cover.BookCoverRefreshWorker generatedCoverWorker;

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_BROWSER_ACCEPTANCE",matches="1")
    void imagePluginActualBrowserConfiguresAndOrganizes()throws Exception{
        sourceNode.setName("图片插件来源-"+UUID.randomUUID());nodes.saveAndFlush(sourceNode);
        var originalSettings=new com.fasterxml.jackson.databind.ObjectMapper().convertValue(productService.organizerSettings(),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});originalSettings.remove("inputFormats");
        var originalStyle=coverStyleSettings.configuration();
        try{
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",false),
            "retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary","tags","categories"))));
        Path source=ROOT.resolve("《图片插件实测》隔离作者.txt");String original="书名：图片插件实测\n作者：隔离作者\n第一章\n图片插件真实页面闭环。";Files.writeString(source,original);
        Path frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
        var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.image-plugins-real.config.ts")
            .directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-image-plugin-real-browser.log").toFile());
        command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
        command.environment().put("CMS_IMAGE_INPUT",source.toString());command.environment().put("CMS_IMAGE_STORAGE",sourceNode.getName());
        var process=command.start();
        try{assertThat(process.waitFor(60,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(process.exitValue()).isZero();}
        finally{if(process.isAlive()){process.descendants().forEach(child->child.destroyForcibly());process.destroyForcibly();}}
        var marker=java.util.regex.Pattern.compile("IMAGE_PLUGIN_RESULT=([a-f0-9-]{36})").matcher(Files.readString(Path.of("/tmp/cms-image-plugin-real-browser.log")));assertThat(marker.find()).isTrue();
        var produced=assets.findById(UUID.fromString(marker.group(1))).orElseThrow();
        var image=attachments.findById(versions.findById(produced.getSelectedContentVersionId()).orElseThrow().getCoverAttachmentId()).orElseThrow();
        assertThat(image.getGeneratedCoverRecipe().pluginId()).isEqualTo("text-cover");assertThat(image.getGeneratedCoverLayout()).isEqualTo("TOP_CENTER");
        assertThat(Files.readString(source)).isEqualTo(original);
        }finally{coverStyleSettings.saveConfiguration(originalStyle);productService.saveOrganizerSettings(originalSettings);}
    }

    @Test void imagePluginSwitchGatesNewGenerationAndActualProducerRecipeSurvivesPersistence()throws Exception{
        Path source=ROOT.resolve("《不选用图片插件》隔离作者-"+UUID.randomUUID()+".txt");Files.writeString(source,"第一章\n不选插件不生成封面。");
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("不选用图片补充",
            new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
            Map.of("metadata.jjwxc",false,"metadata.douban",false,"analysis.ai",false,"extension.text-cover.generate",false)));
        jobService.executeRun(submitted.runId());assertThat(runs.findById(submitted.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        var task=tasks.findByRunIdOrderByCreatedAtAsc(submitted.runId()).get(0);
        assertThat(versions.findById(task.getContentVersionId()).orElseThrow().getCoverAttachmentId()).isNull();
        assertThat(runs.findById(submitted.runId()).orElseThrow().getGraphDefinitionSnapshot()).isNull();
        assertThat(runs.findById(submitted.runId()).orElseThrow().getBookPlan().toString()).doesNotContain("text-cover");
        var generated=generatedCoverFixture(Map.of("layout","RANDOM","palette","RANDOM"));
        var image=attachments.findById(versions.findById(generated.getContentVersionId()).orElseThrow().getCoverAttachmentId()).orElseThrow();
        assertThat(image.getGeneratedCoverRecipe().pluginId()).isEqualTo("text-cover");assertThat(image.getGeneratedCoverRecipe().pluginVersion()).isEqualTo(fixedPlugins.getPlugin("text-cover").getDescriptor().getVersion());
        assertThat(image.getGeneratedCoverRecipe().parameters().get("coverLayout")).isNotEqualTo("RANDOM");
        assertThat(jdbc.queryForObject("SELECT generated_cover_recipe->>'pluginId' FROM asset_attachments WHERE id=?",String.class,image.getId())).isEqualTo("text-cover");
        assertThat(runs.findById(generated.getRunId()).orElseThrow().getCompiledPlanSnapshot()).isNull();
        assertThat(runs.findById(generated.getRunId()).orElseThrow().getBookPlan().toString()).contains("text-cover");
        assertThat(Files.exists(source)).isTrue();
    }

    @Test void missingImagePluginKeepsExistingFileAndRejectsNewRefreshWithoutFallback()throws Exception{
        var task=generatedCoverFixture();var image=attachments.findById(versions.findById(task.getContentVersionId()).orElseThrow().getCoverAttachmentId()).orElseThrow();
        byte[] original=Files.readAllBytes(Path.of(image.getRelativePath()));
        fixedPlugins.stopPlugin("text-cover");
        try{
            assertThat(productService.organizerSettings().get("capabilities").toString()).doesNotContain("extension.text-cover.generate");
            assertThatThrownBy(()->generatedCoverRefresh.prepare(task.getContentVersionId())).isInstanceOf(IllegalStateException.class).hasMessageContaining("封面生成能力缺失");
            assertThat(Files.readAllBytes(Path.of(image.getRelativePath()))).isEqualTo(original);
            assertThat(attachments.findById(image.getId())).isPresent();
        }finally{fixedPlugins.startPlugin("text-cover");}
    }

    private Map<String,Object> imagePluginSettings(boolean enabled){
        var original=new com.fasterxml.jackson.databind.ObjectMapper().convertValue(productService.organizerSettings(),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});original.remove("inputFormats");
        var capabilities=new LinkedHashMap<>((Map<String,Object>)original.get("capabilities"));capabilities.put("extension.text-cover.generate",enabled);
        var changed=new LinkedHashMap<>(original);changed.put("capabilities",capabilities);productService.saveOrganizerSettings(changed);return original;
    }

    @Test void conversionDoesNotGenerateWhenImagePluginIsOffButUsesFrozenPluginWhenSelected()throws Exception{
        var previous=imagePluginSettings(false);
        try{
            var version=save(input("第一章\n插件开关应控制转换封面生成。"));
            var first=conversions.convert(asset.getId(),version,"EPUB");conversionExecutor.executeRun(first.runId());awaitConversion(first.runId());
            var file=files.findByAssetId(asset.getId()).stream().filter(f->version.equals(f.getContentVersionId())&&"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
            try(var zip=new java.util.zip.ZipFile(file.getRemotePath())){assertThat(zip.getEntry("OEBPS/cover.png")).isNull();}
            imagePluginSettings(true);
            var next=conversions.convert(asset.getId(),version,"EPUB");
            assertThat(runs.findById(next.runId()).orElseThrow().getBookOperation().toString()).contains("text-cover");
            conversionExecutor.executeRun(next.runId());awaitConversion(next.runId());
            file=files.findByAssetId(asset.getId()).stream().filter(f->version.equals(f.getContentVersionId())&&"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
            try(var zip=new java.util.zip.ZipFile(file.getRemotePath())){assertThat(zip.getEntry("OEBPS/cover.png")).isNotNull();}
        }finally{productService.saveOrganizerSettings(previous);}
    }

    PipelineTask generatedCoverFixture() throws Exception {
        return generatedCoverFixture(Map.of("layout","TOP_CENTER","palette","SAND"));
    }
    PipelineTask generatedCoverFixture(Map<String,Object> style) throws Exception {
        String title="封面刷新测试"+UUID.randomUUID();
        Path source=ROOT.resolve("《"+title+"》测试作者.txt");
        Files.writeString(source,"书名："+title+"\n作者：测试作者\n第一章 开始\n测试正文。");
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("封面刷新准备-"+UUID.randomUUID(),
            new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
            Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",true),
            Map.of("extension.text-cover.generate",style.entrySet().stream().collect(java.util.stream.Collectors.toMap(
                e->switch(e.getKey()){case "layout"->"coverLayout";case "palette"->"coverPalette";case "backgroundId"->"coverBackgroundId";default->e.getKey();},Map.Entry::getValue)))));
        jobService.executeRun(submitted.runId());
        assertThat(runs.findById(submitted.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        return tasks.findByJobIdOrderByCreatedAtAsc(submitted.jobId()).get(0);
    }

    @Autowired com.unifiedmedia.cms.content.cover.CoverBackgroundReferences backgroundReferences;

    @Test void backgroundHttpReportsMissingAndCorruptFilesAndRecoversWithoutChangingIdentity() throws Exception {
        var background=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"异常恢复.png");
        Path path=Path.of(background.address());byte[] normalized=Files.readAllBytes(path);
        String endpoint="/api/cover-backgrounds/"+background.id()+"/image";
        try {
            Files.delete(path);
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(endpoint))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("COVER_BACKGROUND_MISSING"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.message").value("封面背景文件缺失，请重新上传图片"));
            Files.writeString(path,"损坏的自有夹具");
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(endpoint))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("COVER_BACKGROUND_CORRUPT"));
        } finally {Files.write(path,normalized);}
        try {
            jdbc.update("UPDATE storage_nodes SET is_maintaining=true WHERE id=?",background.storageNodeId());
            var unavailable=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(endpoint))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isServiceUnavailable())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("COVER_BACKGROUND_UNAVAILABLE")).andReturn();
            assertThat(unavailable.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).doesNotContain(background.address(),ROOT.toString());
        } finally {jdbc.update("UPDATE storage_nodes SET is_maintaining=false WHERE id=?",background.storageNodeId());}
        var recovered=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(endpoint))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        assertThat(recovered.getResponse().getContentAsByteArray()).isEqualTo(normalized);
        assertThat(coverBackgrounds.read(background.id()).hash()).isEqualTo(background.hash());
    }

    @Test void backgroundHttpUploadPreviewCatalogAndRemovalUseManagedResourceOnly() throws Exception {
        var upload=new org.springframework.mock.web.MockMultipartFile("file","页面背景.png","image/png",backgroundUpload());
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/cover-backgrounds").file(upload))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated()).andReturn();
        var json=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        UUID id=UUID.fromString(json.path("id").asText());
        assertThat(json.path("name").asText()).isEqualTo("页面背景.png");
        assertThat(json.has("address")).isFalse();assertThat(json.has("root")).isFalse();assertThat(json.has("storageNodeId")).isFalse();
        var catalog=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/cover-backgrounds"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        assertThat(catalog.getResponse().getContentAsString()).contains(id.toString()).doesNotContain(ROOT.toString());
        var image=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/cover-backgrounds/"+id+"/image"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control","no-store")).andReturn();
        assertThat(image.getResponse().getContentAsByteArray()).isEqualTo(coverBackgrounds.read(id).png());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/cover-backgrounds/"+id))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/cover-backgrounds/"+id+"/image"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().is4xxClientError());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/cover-backgrounds")
            .file(new org.springframework.mock.web.MockMultipartFile("file","bad.svg","image/svg+xml","<svg/>".getBytes(java.nio.charset.StandardCharsets.UTF_8))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().is4xxClientError());
    }

    @Test void unusedBackgroundDeletionQueuesVerifiedCleanupAndRejectsLaterReferences() throws Exception {
        var resource=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"可删除背景.png");
        UUID journal=coverBackgrounds.remove(resource.id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cover_background_resources WHERE id=?",Long.class,resource.id())).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,journal)).isEqualTo("PENDING");
        assertThat(Files.exists(Path.of(resource.address()))).isTrue();
        assertThat(resourceCleanup.reclaim(journal)).isTrue();
        assertThat(Files.exists(Path.of(resource.address()))).isFalse();
        UUID setting=UUID.randomUUID();
        assertThatThrownBy(()->jdbc.update("INSERT INTO app_settings(id,setting_key,setting_value) VALUES(?,?,?::jsonb)",setting,
            "deleted-background-"+setting,"{\"backgroundId\":\""+resource.id()+"\"}"))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test void backgroundDeletionRollsBackWhenDurableCleanupIntentCannotBeSaved() throws Exception {
        var resource=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"回滚保护.png");
        String constraint="background_delete_"+UUID.randomUUID().toString().replace("-","");
        jdbc.execute("ALTER TABLE trash_files ADD CONSTRAINT "+constraint+" CHECK(file_path <> '"
            +resource.address().replace("'","''")+"' OR status <> 'PENDING')");
        try {
            assertThatThrownBy(()->coverBackgrounds.remove(resource.id())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(coverBackgrounds.read(resource.id()).hash()).isEqualTo(resource.hash());
            assertThat(Files.exists(Path.of(resource.address()))).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=? AND status='PENDING'",Long.class,resource.address())).isZero();
        } finally {jdbc.execute("ALTER TABLE trash_files DROP CONSTRAINT "+constraint);}
    }

    @Test void backgroundConfigurationWriteRejectsMissingAndMalformedReferencesAtomically() {
        for(String value:List.of("\""+UUID.randomUUID()+"\"","\"not-a-uuid\"","42")) {
            UUID template=UUID.randomUUID();
            assertThatThrownBy(()->jdbc.update("INSERT INTO templates(id,name,graph_definition) VALUES(?,?,?::jsonb)",
                template,"背景拒绝"+template,"{\"nodes\":[{\"config\":{\"coverBackgroundId\":"+value+"}}]}"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM templates WHERE id=?",Long.class,template)).isZero();
        }
    }

    @Test void backgroundConfigurationWritePinsResourceUntilItsTransactionCommits() throws Exception {
        var resource=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"并发保护.png");
        String key="background-concurrency-"+UUID.randomUUID();
        var written=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
        var writer=executor.submit(()->new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(status->{
            jdbc.update("INSERT INTO app_settings(id,setting_key,setting_value,created_at,updated_at) VALUES(?,?,?::jsonb,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                UUID.randomUUID(),key,"{\"backgroundId\":\""+resource.id()+"\"}");
            written.countDown();
            try {if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("测试未释放写入事务");}
            catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
        }));
        try {
            assertThat(written.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            // The future deletion transaction must obtain this exclusive lock before inspecting references.
            assertThatThrownBy(()->new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(status->{
                jdbc.execute("SET LOCAL lock_timeout='250ms'");
                jdbc.queryForList("SELECT id FROM cover_background_resources WHERE id=? FOR UPDATE",resource.id());
            })).rootCause().isInstanceOfSatisfying(java.sql.SQLException.class,
                failure->assertThat(failure.getSQLState()).isEqualTo("55P03"));
            var removal=executor.submit(()->coverBackgrounds.remove(resource.id()));
            release.countDown();writer.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertThatThrownBy(()->removal.get(10,java.util.concurrent.TimeUnit.SECONDS))
                .hasCauseInstanceOf(IllegalArgumentException.class);
            assertThat(coverBackgrounds.read(resource.id()).hash()).isEqualTo(resource.hash());
            assertThat(backgroundReferences.usage(resource.id()).settings()).isEqualTo(1);
        } finally {
            release.countDown();
            try {writer.get(10,java.util.concurrent.TimeUnit.SECONDS);} finally {executor.shutdownNow();}
            jdbc.update("DELETE FROM app_settings WHERE setting_key=?",key);
        }
    }

    @Test void backgroundReferenceInspectionDistinguishesConfigurationFromUnrelatedUuid() throws Exception {
        var background=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"引用检查.png");
        UUID id=background.id();
        assertThat(backgroundReferences.usage(id).inUse()).isFalse();
        String unrelated="background-test-unrelated-"+UUID.randomUUID(),configured="background-test-configured-"+UUID.randomUUID();
        try {
            jdbc.update("INSERT INTO app_settings(id,setting_key,setting_value,created_at,updated_at) VALUES(?,?,?::jsonb,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",UUID.randomUUID(),unrelated,
                "{\"description\":\""+id+"\"}");
            assertThat(backgroundReferences.usage(id).inUse()).isFalse();
            jdbc.update("INSERT INTO app_settings(id,setting_key,setting_value,created_at,updated_at) VALUES(?,?,?::jsonb,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",UUID.randomUUID(),configured,
                "{\"nested\":[{\"backgroundId\":\""+id+"\"},{\"coverBackgroundId\":\""+id+"\"}]}");
            assertThat(backgroundReferences.usage(id).settings()).isEqualTo(1);
            assertThat(backgroundReferences.usage(id).inUse()).isTrue();
            assertThatThrownBy(()->coverBackgrounds.remove(id)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("仍被");
            assertThat(Files.exists(Path.of(background.address()))).isTrue();
        } finally {
            jdbc.update("DELETE FROM app_settings WHERE setting_key IN (?,?)",unrelated,configured);
        }
        assertThat(backgroundReferences.usage(id).inUse()).isFalse();
    }

    @Test void managedBackgroundIsFrozenForOrganizingAndRetainedWhenTitleChanges() throws Exception {
        var previous=coverStyleSettings.configuration();
        var background=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"冻结背景.png");
        var selected=new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
            com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.TOP_CENTER,
            com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.SAND,background.id());
        try {
            coverStyleSettings.save(selected);
            String title="背景冻结"+UUID.randomUUID();Path source=ROOT.resolve("《"+title+"》测试作者.txt");
            Files.writeString(source,"书名："+title+"\n作者：测试作者\n第一章 开始\n背景验证正文。");
            var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(title,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",true),Map.of()));
            var snapshot=runs.findById(submitted.runId()).orElseThrow().getBookPlan();
            assertThat(snapshot.toString()).contains(background.id().toString());
            coverStyleSettings.save(com.unifiedmedia.cms.content.cover.CoverStyleSettings.defaults());
            jobService.executeRun(submitted.runId());
            assertThat(runs.findById(submitted.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
            var task=tasks.findByJobIdOrderByCreatedAtAsc(submitted.jobId()).get(0);
            var image=attachments.findById(versions.findById(task.getContentVersionId()).orElseThrow().getCoverAttachmentId()).orElseThrow();
            assertThat(image.getGeneratedCoverBackgroundId()).isEqualTo(background.id());
            var usage=backgroundReferences.usage(background.id());
            assertThat(usage.settings()).isZero();
            // The job inherits current settings; only the submitted run pins this background.
            assertThat(usage.jobs()).isZero();
            assertThat(usage.runs()).isEqualTo(1);
            assertThat(usage.covers()).isEqualTo(1);
            assertThatThrownBy(()->coverBackgrounds.remove(background.id())).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("仍被");
            var rendering=new com.unifiedmedia.cms.content.cover.ManagedCoverRendering(coverRenderer,coverBackgrounds);
            var metadata=service.describe(task.getAssetId(),task.getContentVersionId()).metadata();
            assertThat(Files.readAllBytes(Path.of(image.getRelativePath())))
                .isEqualTo(rendering.render(metadata.title(),metadata.author(),task.getContentVersionId(),selected));
            var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setTitle("新书名"+UUID.randomUUID());
            edit.setContentVersionId(task.getContentVersionId());assetService.updateAssetFull(task.getAssetId(),edit);
            var refresh=generatedCoverRefresh.prepare(task.getContentVersionId());jobService.executeRun(refresh.runId());
            assertThat(runs.findById(refresh.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
            var updated=attachments.findById(versions.findById(task.getContentVersionId()).orElseThrow().getCoverAttachmentId()).orElseThrow();
            assertThat(updated.getGeneratedCoverBackgroundId()).isEqualTo(background.id());
            assertThat(updated.getGeneratedCoverLayout()).isEqualTo("TOP_CENTER");
            assertThat(updated.getGeneratedCoverPalette()).isEqualTo("SAND");
            var changed=service.describe(task.getAssetId(),task.getContentVersionId()).metadata();
            assertThat(Files.readAllBytes(Path.of(updated.getRelativePath())))
                .isEqualTo(rendering.render(changed.title(),changed.author(),task.getContentVersionId(),selected));
            assertThat(updated.getContentHash()).isNotEqualTo(image.getContentHash());
            assertThat(backgroundReferences.usage(background.id()).runs()).isEqualTo(2);
            assertThat(backgroundReferences.usage(background.id()).covers()).isEqualTo(1);
            assertThat(Files.exists(source)).isTrue();
        } finally {coverStyleSettings.saveConfiguration(previous);}
    }

    @Test void conversionFreezesManagedBackgroundAndEmbedsItsActualPixels() throws Exception {
        var previous=coverStyleSettings.configuration();
        var previousPlugins=imagePluginSettings(true);
        var background=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"转换背景.png");
        var selected=new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
            com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.TOP_CENTER,
            com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.SAND,background.id());
        try {
            coverStyleSettings.saveConfiguration(new com.unifiedmedia.cms.content.cover.CoverStyleSettingsService.Configuration(
                selected,null));
            var version=save(input("第一章\n背景实际进入转换。"));
            var description=service.describe(asset.getId(),version);
            byte[] expected=new com.unifiedmedia.cms.content.cover.ManagedCoverRendering(coverRenderer,coverBackgrounds)
                .render(description.metadata().title(),description.metadata().author(),version,selected);
            var pending=conversions.convert(asset.getId(),version,"EPUB");
            assertThat(runs.findById(pending.runId()).orElseThrow().getBookOperation().toString())
                .contains(background.id().toString());
            coverStyleSettings.saveConfiguration(new com.unifiedmedia.cms.content.cover.CoverStyleSettingsService.Configuration(
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.defaults(),null));
            conversionExecutor.executeRun(pending.runId());awaitConversion(pending.runId());
            var file=files.findByAssetId(asset.getId()).stream().filter(f->version.equals(f.getContentVersionId())
                && "CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
            try(var zip=new java.util.zip.ZipFile(file.getRemotePath())) {
                assertThat(zip.getInputStream(zip.getEntry("OEBPS/cover.png")).readAllBytes()).isEqualTo(expected);
            }
            assertThat(formatDownloads.status(asset.getId(),version,"EPUB",pending.runId()).status()).isEqualTo("OUTDATED");
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                "/api/assets/"+asset.getId()+"/content-versions/"+version+"/formats/EPUB/status")
                .param("runId",pending.runId().toString()).param("coverLayout","TOP_CENTER").param("coverPalette","SAND")
                .param("coverBackgroundId",background.id().toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("READY"));
            assertThat(backgroundReferences.usage(background.id()).runs()).isEqualTo(1);
            // The fixed operation pins resources independently of auxiliary connection settings.
            String configs=jdbc.queryForObject("SELECT job_configs_snapshot::text FROM pipeline_runs WHERE id=?",String.class,pending.runId());
            try {
                jdbc.update("UPDATE pipeline_runs SET job_configs_snapshot=NULL WHERE id=?",pending.runId());
                assertThat(backgroundReferences.usage(background.id()).runs()).isEqualTo(1);
            } finally {jdbc.update("UPDATE pipeline_runs SET job_configs_snapshot=?::jsonb WHERE id=?",configs,pending.runId());}
        } finally {coverStyleSettings.saveConfiguration(previous);productService.saveOrganizerSettings(previousPlugins);}
    }

    @Test void missingBackgroundCannotBecomeGlobalConfiguration() {
        var previous=coverStyleSettings.configuration();
        var invalid=new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
            com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.CLASSIC,
            com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.INK,UUID.randomUUID());
        assertThatThrownBy(()->coverStyleSettings.save(invalid)).isInstanceOf(IllegalArgumentException.class);
        assertThat(coverStyleSettings.configuration()).isEqualTo(previous);
    }

    @Test void organizerInheritedCoverConfigurationIsFrozenBeforeFirstExecution() throws Exception {
        assertOrganizerCoverFreeze(Map.of(),"FRAME","FOREST");
    }

    @Test void organizerPartialCoverOverrideFreezesTheInheritedPalette() throws Exception {
        assertOrganizerCoverFreeze(Map.of("layout","TOP_CENTER"),"TOP_CENTER","FOREST");
    }

    private void assertOrganizerCoverFreeze(Map<String,Object> override,String layout,String palette) throws Exception {
        var saved=coverStyleSettings.current();
        try {
            coverStyleSettings.save(new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.FRAME,
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.FOREST));
            String title="配置冻结验收"+UUID.randomUUID();
            Path source=ROOT.resolve("《"+title+"》测试作者.txt");
            Files.writeString(source,"书名："+title+"\n作者：测试作者\n第一章 开始\n正文内容。");
            var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(title,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,
                    "extension.text-cover.generate",true,"policyMode","custom","retries",1,"exhausted","continue"),
                override.isEmpty()?Map.of():Map.of("extension.text-cover.generate",override.entrySet().stream().collect(java.util.stream.Collectors.toMap(
                    e->switch(e.getKey()){case "layout"->"coverLayout";case "palette"->"coverPalette";case "backgroundId"->"coverBackgroundId";default->e.getKey();},Map.Entry::getValue)))));
            var snapshot=runs.findById(submitted.runId()).orElseThrow().getBookPlan();
            coverStyleSettings.save(new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.MINIMAL,
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.INK));
            jobService.executeRun(submitted.runId());
            var completed=runs.findById(submitted.runId()).orElseThrow();
            assertThat(completed.getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
            assertThat(completed.getBookPlan()).isEqualTo(snapshot);
            var task=tasks.findByJobIdOrderByCreatedAtAsc(submitted.jobId()).get(0);
            var version=versions.findById(task.getContentVersionId()).orElseThrow();
            var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow();
            assertThat(image.getGeneratedCoverLayout()).isEqualTo(layout);
            assertThat(image.getGeneratedCoverPalette()).isEqualTo(palette);
            assertThat(Files.exists(source)).isTrue();
            assertThat(files.findByAssetId(task.getAssetId())).noneMatch(f->"EPUB".equals(f.getMediaFormat()));
        } finally {coverStyleSettings.save(saved);}
    }

    @Test void generatedCoverRefreshKeepsOriginalStyleWithoutSourceOrBodyAndReclaimsOnlyOldReference() throws Exception {
        var task=generatedCoverFixture();UUID versionId=task.getContentVersionId();
        var before=versions.findById(versionId).orElseThrow();var old=attachments.findById(before.getCoverAttachmentId()).orElseThrow();
        assertThat(old.getGeneratedCoverLayout()).isEqualTo("TOP_CENTER");assertThat(old.getGeneratedCoverPalette()).isEqualTo("SAND");
        Files.delete(Path.of(task.getFilePath()));
        var body=files.findById(before.getDocumentFileId()).orElseThrow();Files.delete(Path.of(body.getRemotePath()));
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(versionId);edit.setTitle("更新后的封面书名");
        assetService.updateAssetFull(task.getAssetId(),edit);
        assertThat(generatedCoverQueue.pending()).anyMatch(intent->intent.assetId().equals(task.getAssetId()));
        var savedGlobal=coverStyleSettings.current();
        try {
            coverStyleSettings.save(new com.unifiedmedia.cms.content.cover.CoverStyleSettings(com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.FRAME,com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.INK));
            var submitted=generatedCoverRefresh.prepare(versionId);jobService.executeRun(submitted.runId());
            assertThat(runs.findById(submitted.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
            var current=versions.findById(versionId).orElseThrow();var image=attachments.findById(current.getCoverAttachmentId()).orElseThrow();
            assertThat(image.getId()).isNotEqualTo(old.getId());assertThat(image.getGeneratedCoverLayout()).isEqualTo("TOP_CENTER");assertThat(image.getGeneratedCoverPalette()).isEqualTo("SAND");
            var metadata=service.describe(task.getAssetId(),versionId).metadata();
            byte[] expected=com.unifiedmedia.cms.content.cover.CoverPluginFixture.renderer().render(metadata.title(),metadata.author(),versionId,
                new com.unifiedmedia.cms.content.cover.CoverStyleSettings(com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.TOP_CENTER,com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.SAND));
            assertThat(Files.readAllBytes(Path.of(image.getRelativePath()))).isEqualTo(expected);
            assertThat(attachments.findById(old.getId())).isEmpty();
            assertThat(workMetadata.findById(task.getAssetId()).orElseThrow().getCoverAttachmentId()).isEqualTo(image.getId());
            assertThat(files.findByAssetId(task.getAssetId())).noneMatch(f->"EPUB".equals(f.getMediaFormat()));
        } finally {coverStyleSettings.save(savedGlobal);}
    }

    @Test void generatedCoverRefreshWithoutAnyBodyUsesWorkDataAndRemainsRepairable() throws Exception {
        var original=generatedCoverFixture();UUID owner=original.getAssetId();
        var old=workMetadata.findById(owner).orElseThrow().getCoverAttachmentId();
        var target=generatedCoverFixture();
        corrections.moveToExistingWork(owner,original.getContentVersionId(),target.getAssetId(),
                versions.findById(original.getContentVersionId()).orElseThrow().getRowVersion());
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setTitle("没有正文也能更新封面");
        assetService.updateAssetFull(owner,edit);
        var prepared=generatedCoverRefresh.prepareWork(owner);jobService.executeRun(prepared.runId());
        assertThat(runs.findById(prepared.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(runs.findById(prepared.runId()).orElseThrow().getBookOperation()).isNotNull();
        assertThat(runs.findById(prepared.runId()).orElseThrow().getGraphDefinitionSnapshot()).isNull();
        assertThat(runs.findById(prepared.runId()).orElseThrow().getCompiledPlanSnapshot()).isNull();
        var task=tasks.findByRunIdOrderByCreatedAtAsc(prepared.runId()).get(0);
        assertThat(task.getOrganizationOutcome()).containsEntry("operation","COVER_REFRESH").containsKey("publication");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=?",Integer.class,task.getId())).isZero();
        assertThat(task.getAssetId()).isEqualTo(owner);assertThat(task.getContentVersionId()).isNull();
        assertThat(task.getContentVersionSnapshot()).isNull();
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(owner)).isEmpty();
        var image=attachments.findById(workMetadata.findById(owner).orElseThrow().getCoverAttachmentId()).orElseThrow();
        assertThat(image.getId()).isNotEqualTo(old);assertThat(image.getGeneratedCoverLayout()).isEqualTo("TOP_CENTER");
        assertThat(Files.exists(Path.of(original.getFilePath()))).isTrue();
        var health=resourceHealth;
        var ref=new ResourceHealthService.Ref(owner,null,image.getId(),"IMAGE");
        assertThat(health.check(ref,false).state()).isEqualTo("AVAILABLE");
        assertThat(health.list("没有正文也能更新封面","ALL",0,20).items()).anyMatch(i->i.resourceId().equals(image.getId())&&i.versionId()==null);
        Files.delete(Path.of(image.getRelativePath()));
        assertThat(health.check(ref,false).state()).isEqualTo("MISSING");
        var repair=generatedCoverRefresh.prepareRepair(owner,null,image.getId());jobService.executeRun(repair.runId());
        assertThat(runs.findById(repair.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(owner)).isEmpty();
        var selected=generatedCoverRefresh.viewWork(owner);assertThat(selected.coverId()).isNotEqualTo(image.getId());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/{asset}/generated-cover",owner))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.coverId").value(selected.coverId().toString()));
        assertThatThrownBy(()->generatedCoverRefresh.prepareManualWork(owner,selected.coverId(),selected.rowVersion()-1,
            new com.unifiedmedia.cms.content.cover.CoverStyleSettings(com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.FRAME,com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.FOREST)))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("已变化");
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/assets/{asset}/generated-cover/style",owner)
            .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                "expectedCoverId",selected.coverId(),"expectedRowVersion",selected.rowVersion(),"options",Map.of("layout","FRAME","palette","FOREST")))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        UUID manualRun=UUID.fromString(new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString()).get("runId").asText());
        awaitConversion(manualRun);
        assertThat(generatedCoverRefresh.viewWork(owner).layout()).isEqualTo("FRAME");assertThat(versions.findByAssetIdOrderByCreatedAtAsc(owner)).isEmpty();
    }

    @Test void pendingGeneratedCoverRefreshDoesNotMoveWithBodyToAnotherWork() throws Exception {
        var source=generatedCoverFixture();var target=generatedCoverFixture();
        UUID old=workMetadata.findById(source.getAssetId()).orElseThrow().getCoverAttachmentId();
        UUID targetCover=workMetadata.findById(target.getAssetId()).orElseThrow().getCoverAttachmentId();
        String targetTitle=workMetadata.findById(target.getAssetId()).orElseThrow().getTitle();
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setTitle("原图书待更新文字");
        assetService.updateAssetFull(source.getAssetId(),edit);
        corrections.moveToExistingWork(source.getAssetId(),source.getContentVersionId(),target.getAssetId(),
                versions.findById(source.getContentVersionId()).orElseThrow().getRowVersion());
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(source.getAssetId())).isEmpty();
        var prepared=generatedCoverRefresh.prepareWork(source.getAssetId());jobService.executeRun(prepared.runId());
        assertThat(runs.findById(prepared.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(workMetadata.findById(source.getAssetId()).orElseThrow().getCoverAttachmentId()).isNotEqualTo(old);
        assertThat(workMetadata.findById(target.getAssetId()).orElseThrow().getCoverAttachmentId()).isEqualTo(targetCover);
        assertThat(workMetadata.findById(target.getAssetId()).orElseThrow().getTitle()).isEqualTo(targetTitle);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(target.getAssetId())).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_cover_refresh WHERE asset_id=?",Integer.class,source.getAssetId())).isEqualTo(1);
    }

    @Test void generatedCoverRefreshDoesNotReplaceManualSelectionOrLockedCover() throws Exception {
        var task=generatedCoverFixture();var version=versions.findById(task.getContentVersionId()).orElseThrow();
        var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow();
        var prepared=generatedCoverRefresh.prepare(version.getId());
        new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(assets.lockContentOwner(task.getAssetId()).orElseThrow(),version.getId(),image.getId()));
        assertThatThrownBy(()->generatedCoverRefresh.prepare(version.getId())).isInstanceOf(com.unifiedmedia.cms.content.cover.BookCoverRefreshService.RefreshLockedException.class);
        jobService.executeRun(prepared.runId());
        assertThat(runs.findById(prepared.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(versions.findById(version.getId()).orElseThrow().getCoverAttachmentId()).isEqualTo(image.getId());
        assertThat(attachments.findById(image.getId())).isPresent();
    }

    @Test void workCoverRefreshRechecksHumanChoiceAfterBytesArePublished() throws Exception {
        var source=generatedCoverFixture();UUID owner=source.getAssetId();
        UUID selected=workMetadata.findById(owner).orElseThrow().getCoverAttachmentId();
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setTitle("准备文字刷新");assetService.updateAssetFull(owner,edit);
        var prepared=generatedCoverRefresh.prepareWork(owner);
        var written=new java.util.concurrent.atomic.AtomicReference<Path>();
        org.mockito.Mockito.doAnswer(call->{
            Object result=call.callRealMethod();String address=call.getArgument(2);
            if(address.contains("covers/"+owner+"/") && written.compareAndSet(null,Path.of(address)))
                new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(assets.lockContentOwner(owner).orElseThrow(),null,selected));
            return result;
        }).when(localAdapter).uploadFromSandbox(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString());
        try {
            jobService.executeRun(prepared.runId());
            assertThat(written.get()).isNotNull();
            assertThat(runs.findById(prepared.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
            assertThat(workMetadata.findById(owner).orElseThrow().getCoverAttachmentId()).isEqualTo(selected);
            assertThat(attachments.findByAssetId(owner)).hasSize(1);
            UUID journal=artifactJournal(written.get());
            assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,journal)).isEqualTo("PENDING");
            assertThat(resourceCleanup.reclaim(journal)).isTrue();assertThat(Files.exists(written.get())).isFalse();
            assertThat(Files.exists(Path.of(attachments.findById(selected).orElseThrow().getRelativePath()))).isTrue();
        } finally {org.mockito.Mockito.reset(localAdapter);}
    }

    @Test void generatedCoverRefreshUpdatesSharedImageForAllBodies() throws Exception {
        var task=generatedCoverFixture();var first=versions.findById(task.getContentVersionId()).orElseThrow();
        var old=attachments.findById(first.getCoverAttachmentId()).orElseThrow();
        var input=input("第一章\n另一个保留的版本正文。");
        UUID sibling=service.store(task.getAssetId(),input.file(),input.doc(),input.catalog(),ResolvedMetadata.of(Map.of("title",FieldValue.of("兄弟版本",Confidence.HIGH))));
        new TransactionTemplate(manager).executeWithoutResult(s->versionImages.link(assets.lockContentOwner(task.getAssetId()).orElseThrow(),sibling,old,false));
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(first.getId());edit.setTitle("只修改第一个版本");assetService.updateAssetFull(task.getAssetId(),edit);
        var run=generatedCoverRefresh.prepare(first.getId());jobService.executeRun(run.runId());
        assertThat(runs.findById(run.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        var updated=versions.findById(first.getId()).orElseThrow().getCoverAttachmentId();
        assertThat(updated).isNotEqualTo(old.getId());
        assertThat(versions.findById(sibling).orElseThrow().getCoverAttachmentId()).isEqualTo(updated);
        assertThat(versions.findById(sibling).orElseThrow().getTitleOverride()).isEqualTo("只修改第一个版本");
        assertThat(attachments.findById(old.getId())).isEmpty();
        assertThat(service.load(task.getAssetId(),sibling).document().content()).contains("另一个保留的版本正文");
    }

    @Test void generatedCoverRefreshQueueCoalescesEditsAndRunsOnceThroughExistingExecutor() throws Exception {
        var task=generatedCoverFixture();UUID version=task.getContentVersionId();
        for(String title:List.of("第一轮编辑","最终编辑")) {
            var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(version);edit.setTitle(title);assetService.updateAssetFull(task.getAssetId(),edit);
        }
        assertThat(jdbc.queryForObject("SELECT requested FROM book_cover_refresh WHERE asset_id=?",Long.class,task.getAssetId())).isEqualTo(2);
        generatedCoverWorker.drain();
        UUID run=jdbc.queryForObject("SELECT run_id FROM book_cover_refresh WHERE asset_id=?",UUID.class,task.getAssetId());
        awaitConversion(run);generatedCoverWorker.drain();
        assertThat(jdbc.queryForObject("SELECT handled=requested AND failure_code IS NULL FROM book_cover_refresh WHERE asset_id=?",Boolean.class,task.getAssetId())).isTrue();
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run)).hasSize(1);
        assertThat(versions.findById(version).orElseThrow().getTitleOverride()).isEqualTo("最终编辑");
        generatedCoverWorker.drain();
        assertThat(jdbc.queryForObject("SELECT run_id FROM book_cover_refresh WHERE asset_id=?",UUID.class,task.getAssetId())).isEqualTo(run);
    }

    @Test void manualGeneratedCoverStyleIsAllowedUnderAutomationLockAndFreezesNewStyle() throws Exception {
        var task=generatedCoverFixture();var version=versions.findById(task.getContentVersionId()).orElseThrow();
        new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(assets.lockContentOwner(task.getAssetId()).orElseThrow(),version.getId(),version.getCoverAttachmentId()));
        var owner=assets.findById(task.getAssetId()).orElseThrow();owner.setAutomationLocked(true);assets.saveAndFlush(owner);
        var locked=versions.findById(version.getId()).orElseThrow();
        String body=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("expectedCoverId",locked.getCoverAttachmentId(),"expectedRowVersion",locked.getRowVersion(),"options",Map.of("layout","FRAME","palette","FOREST")));
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/assets/{asset}/content-versions/{version}/generated-cover/style",owner.getId(),version.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        UUID run=UUID.fromString(new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString()).get("runId").asText());awaitConversion(run);
        var current=versions.findById(version.getId()).orElseThrow();var image=attachments.findById(current.getCoverAttachmentId()).orElseThrow();
        assertThat(image.getGeneratedCoverLayout()).isEqualTo("FRAME");assertThat(image.getGeneratedCoverPalette()).isEqualTo("FOREST");
        assertThat(current.getLockedFields()).contains("coverUrl");assertThat(assets.findById(owner.getId()).orElseThrow().getAutomationLocked()).isTrue();
    }

    @Test void unknownLegacyGeneratedStyleIsNotGuessedAndExplicitChoiceRepairsIt() throws Exception {
        var task=generatedCoverFixture();var version=versions.findById(task.getContentVersionId()).orElseThrow();
        var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow();image.setGeneratedCoverLayout(null);image.setGeneratedCoverPalette(null);attachments.saveAndFlush(image);
        assertThatThrownBy(()->generatedCoverRefresh.prepare(version.getId())).isInstanceOf(com.unifiedmedia.cms.content.cover.BookCoverRefreshService.StyleUnavailableException.class);
        var submission=generatedCoverRefresh.prepareManual(task.getAssetId(),version.getId(),image.getId(),version.getRowVersion(),
                new com.unifiedmedia.cms.content.cover.CoverStyleSettings(com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.MINIMAL,com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.INK));
        jobService.executeRun(submission.runId());assertThat(runs.findById(submission.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(attachments.findById(versions.findById(version.getId()).orElseThrow().getCoverAttachmentId()).orElseThrow().getGeneratedCoverLayout()).isEqualTo("MINIMAL");
    }

    @Test void sourceCoverCannotBeReplacedByGeneratedStyleEndpoint() throws Exception {
        var task=generatedCoverFixture();var version=versions.findById(task.getContentVersionId()).orElseThrow();
        var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow();image.setGeneratedCover(false);attachments.saveAndFlush(image);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/assets/{asset}/content-versions/{version}/generated-cover/style",task.getAssetId(),version.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                    Map.of("expectedCoverId",image.getId(),"expectedRowVersion",version.getRowVersion(),"options",Map.of("layout","FRAME","palette","FOREST")))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertThat(versions.findById(version.getId()).orElseThrow().getCoverAttachmentId()).isEqualTo(image.getId());
    }

    @Test void randomGeneratedStyleStoresActualAppearanceNotAnInstructionToReroll() throws Exception {
        var task=generatedCoverFixture(Map.of("layout","RANDOM","palette","RANDOM"));
        var version=versions.findById(task.getContentVersionId()).orElseThrow();var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow();
        assertThat(image.getGeneratedCoverLayout()).isNotEqualTo("RANDOM");assertThat(image.getGeneratedCoverPalette()).isNotEqualTo("RANDOM");
        var metadata=service.describe(task.getAssetId(),version.getId()).metadata();
        var actual=new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
            com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.valueOf(image.getGeneratedCoverLayout()),
            com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.valueOf(image.getGeneratedCoverPalette()));
        byte[] shared=com.unifiedmedia.cms.content.cover.CoverPluginFixture.renderer().render(metadata.title(),metadata.author(),UUID.randomUUID(),actual);
        assertThat(shared).isEqualTo(Files.readAllBytes(Path.of(image.getRelativePath())));
    }

    @Test void failedCoverRefreshRetriesThroughOriginalTaskWithLatestMetadataAndNoBody() throws Exception {
        var task=generatedCoverFixture();UUID version=task.getContentVersionId();
        var body=files.findById(versions.findById(version).orElseThrow().getDocumentFileId()).orElseThrow();Files.delete(Path.of(body.getRemotePath()));
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(version);edit.setTitle("长".repeat(1025));assetService.updateAssetFull(task.getAssetId(),edit);
        var refresh=generatedCoverRefresh.prepare(version);jobService.executeRun(refresh.runId());
        assertThat(runs.findById(refresh.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        assertThat(tasks.findById(refresh.taskId()).orElseThrow().getCurrentAttemptNo()).isEqualTo(1);
        edit.setTitle("修正后重新生成");assetService.updateAssetFull(task.getAssetId(),edit);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/pipeline/tasks/{id}/retry",refresh.taskId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        awaitConversion(refresh.runId());
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(refresh.runId())).hasSize(1);
        assertThat(tasks.findById(refresh.taskId()).orElseThrow().getCurrentAttemptNo()).isEqualTo(2);
        assertThat(attachments.findById(versions.findById(version).orElseThrow().getCoverAttachmentId()).orElseThrow().getGeneratedCoverLayout()).isEqualTo("TOP_CENTER");
    }

    @Test void generatedCoverLockPauseDoesNotClaimUpdatedAndContinuesAfterUnlock() throws Exception {
        var task=generatedCoverFixture();UUID version=task.getContentVersionId();
        var owner=assets.findById(task.getAssetId()).orElseThrow();owner.setAutomationLocked(true);assets.saveAndFlush(owner);
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(version);edit.setTitle("锁定期间人工编辑");assetService.updateAssetFull(owner.getId(),edit);
        var old=versions.findById(version).orElseThrow().getCoverAttachmentId();generatedCoverWorker.drain();
        assertThat(generatedCoverQueue.view(version).status()).isEqualTo("PAUSED");
        assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isEqualTo(old);
        owner=assets.findById(owner.getId()).orElseThrow();owner.setAutomationLocked(false);assets.saveAndFlush(owner);
        generatedCoverWorker.drain();UUID run=generatedCoverQueue.view(version).runId();awaitConversion(run);generatedCoverWorker.drain();
        assertThat(generatedCoverQueue.view(version).status()).isEqualTo("UPDATED");
        assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isNotEqualTo(old);
    }

    static class TaskImagePendingSource implements com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin {
        public String sourceId(){return "jjwxc";}
        public Declaration declaration(){return new Declaration("TaskImagePendingSource","图片恢复测试来源",true,new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(ConfigFieldDef.sourcePriority()),Set.of()),Set.of());}
        public Result lookup(Input input){
            return new Result(Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
                    new SourceArbitrationRequest("jjwxc","恢复测试书","测试作者",2,List.of("候选甲","候选乙")));
        }
    }

    @Test void taskImageHttpApplyResumesRealWorkerAndRegistersBodyAndCover() throws Exception {
        var provider=new TaskImagePendingSource();
        var sources=new LinkedHashMap<>(fixedPlugins.captureBookMetadata());
        sources.put("jjwxc",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("jjwxc-scraper","1",provider));
        org.mockito.Mockito.doReturn(Map.copyOf(sources)).when(fixedPlugins).captureBookMetadata();
        var settings=new LinkedHashMap<>(fixedPlugins.captureBookSettings());
        settings.put("TaskImagePendingSource",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.SettingsCapability("jjwxc-scraper","1",
                new com.unifiedmedia.cms.organizer.spi.BookPluginSettings("TaskImagePendingSource",provider.declaration().globalConfiguration())));
        org.mockito.Mockito.doReturn(Map.copyOf(settings)).when(fixedPlugins).captureBookSettings();
        Path directory=Files.createDirectory(ROOT.resolve("source-image-worker-"+UUID.randomUUID()));
        Path original=directory.resolve("《恢复测试书》_测试作者.txt");
        String text="第一章 开始\n恢复之后仍是同一份原始正文。\n第二章 继续\n人工封面与正文一起登记。";
        Files.writeString(original,text);
        var submission=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                "来源图片完整恢复验证",new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),original.toString()),
                Map.of("metadata.jjwxc",true,"metadata.douban",false)));
        jobService.executeRun(submission.runId());
        var run=runs.findById(submission.runId()).orElseThrow();
        var task=tasks.findByRunIdOrderByCreatedAtAsc(submission.runId()).get(0);
        assertThat(task.getStatus()).isEqualTo("PENDING_ARBITRATION");
        assertThat(task.getContentVersionId()).isNull();
        UUID decision=jdbc.queryForObject("SELECT id FROM pipeline_source_arbitrations WHERE task_id=? AND status='PENDING' AND NOT input_retired",UUID.class,task.getId());
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var output=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(3,4,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",output);
        byte[] png=output.toByteArray();
        var requests=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/cover",exchange->{requests.incrementAndGet();exchange.sendResponseHeaders(200,png.length);
            try(var stream=exchange.getResponseBody()){stream.write(png);}finally{exchange.close();}});
        server.start();
        try {
            var request=Map.of("taskId",task.getId().toString(),"assetId",task.getAssetId().toString(),
                    "expectedDecisionId",decision.toString(),"source","jjwxc",
                    "result",Map.of("source","jjwxc","externalId","worker-proof",
                            "assetDraft",Map.of("title","人工确认书名","coverUrl",
                                    "http://127.0.0.1:"+server.getAddress().getPort()+"/cover?token=worker-fixture")));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/scrape/apply")
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(request)))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
                    assertThat(tasks.findById(task.getId()).orElseThrow().getStatus()).isEqualTo("SUCCESS"));
            var completed=tasks.findById(task.getId()).orElseThrow();
            var version=versions.findById(completed.getContentVersionId()).orElseThrow();
            assertThat(version.getCoverAttachmentId()).isNotNull();
            var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow();
            assertThat(jdbc.queryForObject("SELECT asset_id FROM asset_attachments WHERE id=?",UUID.class,image.getId()))
                    .isEqualTo(completed.getAssetId());
            assertThat(Files.readAllBytes(Path.of(image.getRelativePath()))).isEqualTo(png);
            assertThat(service.load(completed.getAssetId(),version.getId()).document().content()).isEqualTo(text);
            assertThat(service.load(completed.getAssetId(),version.getId()).metadata().fields().get("title").value())
                    .isEqualTo("人工确认书名");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM task_image_staging WHERE task_id=?",Long.class,task.getId())).isZero();
            assertThat(requests.get()).isEqualTo(1);
            assertThat(Files.readString(original)).isEqualTo(text);
            assertThat(runs.findById(run.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        } finally { server.stop(0); }
    }

    @Test void taskImageSelectionRestoresAndTransfersOnlyToRegisteredEdition() throws Exception {
        var original=input("第一章\n来源人工选定封面在恢复后仍属于这一输入");
        var task=taskForAsset();task.setInputContentHash(original.file().getContentHash());task.setFilePath(original.file().getRemotePath());tasks.saveAndFlush(task);
        sourceCommands.recordPendingAndSuspend(task.getId(),task.getRunId(),"jjwxc","来源待复核");
        UUID decision=jdbc.queryForObject("SELECT id FROM pipeline_source_arbitrations WHERE task_id=? AND NOT input_retired",UUID.class,task.getId());
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var output=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",output);
        byte[] png=output.toByteArray();
        server.createContext("/cover",exchange->{exchange.sendResponseHeaders(200,png.length);try(var stream=exchange.getResponseBody()){stream.write(png);}exchange.close();});server.start();
        try {
            var draft=new AssetDraft();draft.setTitleLock("采用书名");
            draft.setCoverUrlLock("http://127.0.0.1:"+server.getAddress().getPort()+"/cover?token=task-cover-fixture");
            sourceImages.apply(new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(
                    task.getId(),asset.getId(),"jjwxc",draft,new BookDetailDraft(),decision));
            UUID imageId=jdbc.queryForObject("SELECT attachment_id FROM task_image_staging WHERE task_id=?",UUID.class,task.getId());
            var image=attachments.findById(imageId).orElseThrow();Path imagePath=Path.of(image.getRelativePath());
            assertThat(Files.readAllBytes(imagePath)).isEqualTo(png);
            assertThat(assets.findById(asset.getId()).orElseThrow().getCoverUrl()).isNull();
            UUID stagedTaskId=task.getId();
            var restored=new TransactionTemplate(manager).execute(status->taskMetadata.read(
                    tasks.findById(stagedTaskId).orElseThrow(),assets.findById(asset.getId()).orElseThrow(),null));
            String reference=new TransactionTemplate(manager).execute(status->attachments.findById(imageId).orElseThrow().getVfsUri());
            assertThat(restored.asset().getCoverUrl()).isEqualTo(reference).doesNotContain("task-cover-fixture");
            assertThat(restored.asset().getLockedFields()).contains("coverUrl");
            task=tasks.findById(task.getId()).orElseThrow();task.setStatus("RUNNING");tasks.saveAndFlush(task);
            var run=runs.findById(task.getRunId()).orElseThrow();run.setStatus(PipelineRunStatus.RUNNING);runs.saveAndFlush(run);
            UUID version=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),original.file(),original.doc(),original.catalog(),ResolvedMetadata.of(Map.of("title",FieldValue.of("采用书名",Confidence.HIGH))));
            assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isEqualTo(imageId);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM task_image_staging WHERE task_id=?",Long.class,task.getId())).isZero();
            assertThat(Files.exists(imagePath)).isTrue();
            assertThat(taskImages.recover()).isZero();
        } finally { server.stop(0); }
    }

    @Test void taskImageCancellationDeletionAndChangedInputReleaseOnlyOwnedStaging() throws Exception {
        var original=input("第一章\n待处理来源图片");var task=taskForAsset();task.setInputContentHash(original.file().getContentHash());tasks.saveAndFlush(task);
        var path=ROOT.resolve(UUID.randomUUID()+".png");Files.write(path,new byte[]{1,2,3});
        var file=VfsFile.builder().remotePath(path.toString()).fileName("cover.png").size(3L).contentHash(DigestUtil.computeContentHash(path)).mimeType("image/png").build();
        UUID taskId=task.getId();
        new TransactionTemplate(manager).executeWithoutResult(status->taskImages.accept(tasks.findById(taskId).orElseThrow(),file,sourceNode));
        assertThat(taskImages.recover()).isZero(); // pending/failed input stays retryable
        task=tasks.findById(taskId).orElseThrow();task.setStatus("CANCELLED");tasks.saveAndFlush(task);
        assertThat(taskImages.recover()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM task_image_staging WHERE task_id=?",Long.class,taskId)).isZero();
        UUID intent=jdbc.queryForObject("SELECT id FROM trash_files WHERE source='MANAGED_ARTIFACT' AND file_path=?",UUID.class,path.toString());
        assertThat(Files.exists(path)).isTrue(); // durable intent, no deletion inside the source transaction
        assertThat(resourceCleanup.reclaim(intent)).isTrue();
        assertThat(Files.exists(path)).isFalse();assertThat(Files.exists(Path.of(original.file().getRemotePath()))).isTrue();
    }

    @Test void taskImageChangedInputAndDeletedTaskHaveDurableReleaseAndDoNotEnterLibrary() throws Exception {
        var task=taskForAsset();task.setInputContentHash("a".repeat(64));tasks.saveAndFlush(task);
        var owner=assets.findById(asset.getId()).orElseThrow();owner.setTitleProvisional(true);assets.saveAndFlush(owner);
        var path=ROOT.resolve(UUID.randomUUID()+".png");Files.write(path,new byte[]{1,2,3});
        var image=VfsFile.builder().remotePath(path.toString()).fileName("cover.png").size(3L).contentHash(DigestUtil.computeContentHash(path)).mimeType("image/png").build();
        UUID taskId=task.getId();
        new TransactionTemplate(manager).executeWithoutResult(status->taskImages.accept(tasks.findById(taskId).orElseThrow(),image,sourceNode));
        assertThat(assets.findLibraryAssetIds()).doesNotContain(asset.getId());
        task=tasks.findById(taskId).orElseThrow();task.setInputContentHash("b".repeat(64));tasks.saveAndFlush(task);
        assertThat(taskImages.recover()).isEqualTo(1);
        assertThat(Files.exists(path)).isTrue();
        var second=ROOT.resolve(UUID.randomUUID()+".png");Files.write(second,new byte[]{4,5,6});
        var another=VfsFile.builder().remotePath(second.toString()).fileName("cover.png").size(3L).contentHash(DigestUtil.computeContentHash(second)).mimeType("image/png").build();
        new TransactionTemplate(manager).executeWithoutResult(status->taskImages.accept(tasks.findById(taskId).orElseThrow(),another,sourceNode));
        tasks.deleteById(taskId);tasks.flush();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM task_image_staging WHERE task_id IS NULL",Long.class)).isEqualTo(1);
        assertThat(taskImages.recover()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE source='MANAGED_ARTIFACT' AND file_path IN (?,?)",Long.class,path.toString(),second.toString())).isEqualTo(2);
    }

    @Test void taskImageDownloadFailurePreservesPendingDecisionAndCancellationStopsNetwork() throws Exception {
        var original=input("第一章\n来源图失败不得误报采用完成");var task=taskForAsset();task.setInputContentHash(original.file().getContentHash());tasks.saveAndFlush(task);
        sourceCommands.recordPendingAndSuspend(task.getId(),task.getRunId(),"jjwxc","待选来源");
        UUID decision=jdbc.queryForObject("SELECT id FROM pipeline_source_arbitrations WHERE task_id=? AND NOT input_retired",UUID.class,task.getId());
        var count=new java.util.concurrent.atomic.AtomicInteger();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/failure",exchange->{count.incrementAndGet();exchange.sendResponseHeaders(500,-1);exchange.close();});server.start();
        try {
            var draft=new AssetDraft();draft.setTitleLock("不应被写入");draft.setCoverUrlLock("http://127.0.0.1:"+server.getAddress().getPort()+"/failure?token=private-source-test");
            var command=new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(task.getId(),asset.getId(),"jjwxc",draft,new BookDetailDraft(),decision);
            assertThatThrownBy(()->sourceImages.apply(command)).isInstanceOf(com.unifiedmedia.cms.pipeline.fetch.RemoteFetchException.class);
            assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
            assertThat(jdbc.queryForObject("SELECT status FROM pipeline_source_arbitrations WHERE id=?",String.class,decision)).isEqualTo("PENDING");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM task_image_staging WHERE task_id=?",Long.class,task.getId())).isZero();
            var run=runs.findById(task.getRunId()).orElseThrow();run.setStatus(PipelineRunStatus.CANCELLED);runs.saveAndFlush(run);
            int previous=count.get();
            assertThatThrownBy(()->sourceImages.apply(command)).isInstanceOf(IllegalStateException.class);
            assertThat(count.get()).isEqualTo(previous);
        } finally { server.stop(0); }
    }

    @Test void stagedCoverIsPrivateUntilRegistrationThenSharedWithoutChangingBodySelection() throws Exception {
        var another=input("第一章\n第二份正文输入");var task=taskForAsset();task.setInputContentHash(another.file().getContentHash());tasks.saveAndFlush(task);
        var path=ROOT.resolve(UUID.randomUUID()+".png");Files.write(path,new byte[]{1,2,3});
        var image=VfsFile.builder().remotePath(path.toString()).fileName("cover.png").size(3L).contentHash(DigestUtil.computeContentHash(path)).mimeType("image/png").build();
        UUID taskId=task.getId();
        new TransactionTemplate(manager).executeWithoutResult(status->taskImages.accept(tasks.findById(taskId).orElseThrow(),image,sourceNode));
        UUID imageId=jdbc.queryForObject("SELECT attachment_id FROM task_image_staging WHERE task_id=?",UUID.class,taskId);
        UUID first=save(input("第一章\n第一份独立正文输入"));service.select(asset.getId(),first);
        assertThat(versions.findById(first).orElseThrow().getCoverAttachmentId()).isNull();
        UUID second=service.storeForTask(taskId,task.getRunId(),asset.getId(),another.file(),another.doc(),another.catalog(),ResolvedMetadata.of(Map.of()));
        assertThat(versions.findById(second).orElseThrow().getCoverAttachmentId()).isEqualTo(imageId);
        assertThat(versions.findById(first).orElseThrow().getCoverAttachmentId()).isEqualTo(imageId);
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(first);
        assertThat(taskImages.recover()).isZero();assertThat(Files.exists(path)).isTrue();
    }

    @Test void productSourcePrivateImageDoesNotBlockUniqueIdentityJoiningExistingWork() throws Exception {
        var prior=input("第一章\n目标的已有版本");
        var target=assets.saveAndFlush(Asset.builder().title("目标作品").mediaType("BOOK").build());
        var priorVersion=service.store(target.getId(),prior.file(),prior.doc(),prior.catalog(),ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("目标旧版资料",Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source","jjwxc","identifier","known-source-123")),Confidence.HIGH))));
        service.select(target.getId(),priorVersion);
        var provisional=assets.findById(asset.getId()).orElseThrow();provisional.setTitleProvisional(true);assets.saveAndFlush(provisional);
        var incoming=input("第一章\n用户输入的新版本正文");var task=taskForAsset();task.setInputContentHash(incoming.file().getContentHash());tasks.saveAndFlush(task);
        var run=runs.findById(task.getRunId()).orElseThrow();run.setJobConfigsSnapshot(Map.of(PipelineKeys.PRODUCT_ID,"novel-organizer"));runs.saveAndFlush(run);
        sourceCommands.recordPendingAndSuspend(task.getId(),task.getRunId(),"jjwxc","明确来源身份待人工采用");
        var decision=jdbc.queryForObject("SELECT id FROM pipeline_source_arbitrations WHERE task_id=? AND NOT input_retired",UUID.class,task.getId());
        var path=ROOT.resolve(UUID.randomUUID()+".png");Files.write(path,new byte[]{1,2,3});
        var picture=VfsFile.builder().remotePath(path.toString()).fileName("cover.png").size(3L).contentHash(DigestUtil.computeContentHash(path)).mimeType("image/png").build();
        var draft=new AssetDraft();draft.setTitleLock("用户当前版本的书名");draft.addExternalId("jjwxc","known-source-123",null);
        sourceCommands.applySourceSelectionWithCover(new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(
                task.getId(),asset.getId(),"jjwxc",draft,new BookDetailDraft(),decision),picture,sourceNode);
        assertThat(assets.findById(asset.getId()).orElseThrow().isTitleProvisional()).isTrue();
        assertThat(tasks.findById(task.getId()).orElseThrow().getWorkingMetadata()).isNotNull();
        var imageId=jdbc.queryForObject("SELECT attachment_id FROM task_image_staging WHERE task_id=?",UUID.class,task.getId());
        task=tasks.findById(task.getId()).orElseThrow();task.setStatus("RUNNING");tasks.saveAndFlush(task);
        run=runs.findById(run.getId()).orElseThrow();run.setStatus(PipelineRunStatus.RUNNING);runs.saveAndFlush(run);
        var version=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),incoming.file(),incoming.doc(),incoming.catalog(),ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("用户当前版本的书名",Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source","jjwxc","identifier","known-source-123")),Confidence.HIGH))));
        assertThat(versions.findById(version).orElseThrow().getAssetId()).isEqualTo(target.getId());
        assertThat(attachments.findById(imageId).orElseThrow().getAsset().getId()).isEqualTo(target.getId());
        assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isEqualTo(imageId);
        assertThat(versions.findById(priorVersion).orElseThrow().getTitleOverride()).isEqualTo("目标旧版资料");
        assertThat(assets.findById(target.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(priorVersion);
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssetId()).isEqualTo(target.getId());
        assertThat(assets.findById(asset.getId())).isEmpty();
    }

    @Test void taskImageLateCancellationRollsBackSelectionAndLeavesOwnedCleanupIntent() throws Exception {
        var original=input("第一章\n网络完成之后也必须检查取消");var task=taskForAsset();task.setInputContentHash(original.file().getContentHash());tasks.saveAndFlush(task);
        sourceCommands.recordPendingAndSuspend(task.getId(),task.getRunId(),"jjwxc","待采用来源");
        UUID decision=jdbc.queryForObject("SELECT id FROM pipeline_source_arbitrations WHERE task_id=? AND NOT input_retired",UUID.class,task.getId());
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var output=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",output);
        byte[] png=output.toByteArray();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/cover",exchange->{entered.countDown();try {if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new java.io.IOException("test synchronization timeout");
            exchange.sendResponseHeaders(200,png.length);try(var stream=exchange.getResponseBody()){stream.write(png);}
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}finally{exchange.close();}});server.start();
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var draft=new AssetDraft();draft.setTitleLock("迟到采用不得写入");draft.setCoverUrlLock("http://127.0.0.1:"+server.getAddress().getPort()+"/cover");
            var command=new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(task.getId(),asset.getId(),"jjwxc",draft,new BookDetailDraft(),decision);
            var future=pool.submit(()->sourceImages.apply(command));
            assertThat(entered.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var run=runs.findById(task.getRunId()).orElseThrow();run.setStatus(PipelineRunStatus.CANCELLED);runs.saveAndFlush(run);release.countDown();
            assertThatThrownBy(()->future.get(10,java.util.concurrent.TimeUnit.SECONDS)).isInstanceOf(java.util.concurrent.ExecutionException.class);
            assertThat(jdbc.queryForObject("SELECT status FROM pipeline_source_arbitrations WHERE id=?",String.class,decision)).isEqualTo("PENDING");
            assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM task_image_staging WHERE task_id=?",Long.class,task.getId())).isZero();
            var receipts=jdbc.queryForList("SELECT id FROM trash_files WHERE publication_owner_asset_id=? AND status='PENDING'",UUID.class,asset.getId());
            assertThat(receipts).hasSize(1);assertThat(resourceCleanup.reclaim(receipts.get(0))).isTrue();
        } finally {release.countDown();server.stop(0);pool.shutdownNow();}
    }
    @Autowired BookContentCleanup cleanup;
    @Autowired AssetRepository assets;
    @Autowired AssetContentVersionRepository versions;
    @Autowired AssetFileRepository files;
    @Autowired AssetAttachmentRepository attachments;
    @Autowired StorageNodeRepository nodes;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired AssetService assetService;
    @Autowired BookDetailRepository details;
    @Autowired ManagedResourceCleanup resourceCleanup;
    @Autowired ManagedFileReadService managedReads;
    @Autowired com.unifiedmedia.cms.pipeline.executor.handlers.AssetAttachmentDbHandler attachmentHandler;
    @Autowired com.unifiedmedia.cms.pipeline.executor.handlers.AssetFileDbHandler fileHandler;
    @Autowired com.unifiedmedia.cms.pipeline.executor.SourceMovePublication movePublication;
    @Autowired com.unifiedmedia.cms.pipeline.executor.VerifiedFilePublication verifiedPublication;
    @Autowired com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor executor;
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @Autowired com.unifiedmedia.cms.service.PipelineJobService jobService;
    @Autowired PipelineJobRepository jobs;
    @Autowired PipelineRunRepository runs;
    @Autowired PipelineTaskRepository tasks;
    @Autowired com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper draftMapper;
    @org.springframework.boot.test.mock.mockito.SpyBean com.unifiedmedia.cms.plugin.Pf4jPluginManager fixedPlugins;
    @Autowired com.unifiedmedia.cms.product.BookConversionWorkflow fixedConversion;
    @Autowired com.unifiedmedia.cms.pipeline.spi.TemporaryFileService temporaryFiles;
    @Autowired BookVersionDraftService versionDrafts;
    @Autowired com.unifiedmedia.cms.product.BookTaskDrafts fixedTaskDrafts;
    @Autowired com.unifiedmedia.cms.product.BookSupplementCheckpointStore supplementCheckpoints;
    @Autowired com.unifiedmedia.cms.product.BookTaskExecution fixedExecution;
    @Autowired com.unifiedmedia.cms.product.BookTaskExecutionStore fixedExecutionStore;
    @Autowired com.unifiedmedia.cms.product.BookTaskInformationStage fixedTaskInformation;
    @Autowired com.unifiedmedia.cms.product.BookTaskCovers fixedTaskCovers;
    @Autowired com.unifiedmedia.cms.product.BookTaskPublicationWorkflow fixedTaskPublication;
    @Autowired com.unifiedmedia.cms.product.BookImageConfiguration fixedImageConfiguration;
    @Autowired com.unifiedmedia.cms.product.BookInformationConfiguration fixedInformationConfiguration;
    @Autowired com.unifiedmedia.cms.service.SourceArbitrationCommandService sourceCommands;
    @Autowired com.unifiedmedia.cms.service.MetadataDecisionCommandService metadataCommands;
    @Autowired PipelineSourceArbitrationRepository sourceDecisions;
    @Autowired PipelineMetadataDecisionRepository metadataDecisions;
    @Autowired PipelineAssetDecisionRepository imageDecisions;
    @Autowired com.unifiedmedia.cms.service.AssetDecisionService imageDecisionService;
    @Autowired MediaRatingRepository ratings;
    @Autowired MediaReviewRepository reviews;
    @Autowired AssetCharacterRepository characters;
    @Autowired MediaLibraryRepository reprocessLibraries;
    @Autowired MediaLibraryDirectoryRepository reprocessLibraryDirectories;
    @Autowired com.unifiedmedia.cms.library.service.CollectionQueryService collectionQuery;
    @Autowired com.unifiedmedia.cms.library.service.LibraryRestoreService libraryRestore;
    @Autowired com.unifiedmedia.cms.pipeline.run.PipelineRunCancellationService cancellation;
    @org.springframework.boot.test.mock.mockito.SpyBean com.unifiedmedia.cms.product.BookTaskEvents bookTaskEvents;
    @Autowired BookVersionAttachmentService versionImages;
    @Autowired BookVersionMetadataService versionMetadata;
    @Autowired TaskMetadataStagingService taskMetadata;
    @org.springframework.boot.test.mock.mockito.SpyBean com.unifiedmedia.cms.pipeline.storage.LocalStorageAdapter localAdapter;
    @org.springframework.boot.test.mock.mockito.SpyBean com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry formalDeleteAdapters;

    ScraperSearchResult adopted(String title) {
        var draft=new AssetDraft();draft.setTitleDirect(title);draft.setMediaType("BOOK");
        draft.addCreator(CreatorRole.AUTHOR,"采用作者");
        return new ScraperSearchResult("jjwxc","adoption-"+UUID.randomUUID(),null,draft,new BookDetailDraft(),Map.of());
    }

    ScraperSearchResult publicationCandidate(String title) {
        var result=adopted(title);
        ((BookDetailDraft)result.getDetailDraft()).setPublisherDirect("新出版图书出版社");
        result.getAssetDraft().setSummaryDirect("此次选定出版简介");
        return result;
    }

    @Test void newInputWithEquivalentIsbnJoinsExistingPublicationWithoutReplacingManualMetadata() throws Exception {
        // Give this case its own valid ISBN pair; other cases share the same test DB.
        String stem=String.format(java.util.Locale.ROOT,"%09d",java.util.concurrent.ThreadLocalRandom.current().nextInt(1_000_000_000));
        String base="978"+stem;int thirteenSum=0,tenSum=0;
        for(int i=0;i<12;i++)thirteenSum+=(base.charAt(i)-'0')*(i%2==0?1:3);
        for(int i=0;i<9;i++)tenSum+=(stem.charAt(i)-'0')*(10-i);
        int tenCheck=(11-tenSum%11)%11;
        String isbn13=base+(10-thirteenSum%10)%10;
        String isbn10=stem+(tenCheck==10?"X":Integer.toString(tenCheck));
        assertThat(com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(isbn10)).isEqualTo(isbn13);
        var target=assets.saveAndFlush(Asset.builder().title("明确出版身份的图书").mediaType("BOOK").build());
        var targetInput=input("第一章\n目标出版原正文");
        var targetBody=service.store(target.getId(),targetInput.file(),targetInput.doc(),targetInput.catalog(),ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("保留目标人工名称",Confidence.HIGH),"isbn",FieldValue.of(isbn10,Confidence.HIGH))));
        var provisional=assets.findById(asset.getId()).orElseThrow();provisional.setTitleProvisional(true);assets.saveAndFlush(provisional);
        var task=taskForAsset();var incoming=input("第一章\n同出版另一份正文");
        var body=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),incoming.file(),incoming.doc(),incoming.catalog(),ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("来源不会覆盖人工名称",Confidence.HIGH),"isbn",FieldValue.of(isbn13,Confidence.HIGH))));
        assertThat(versions.findById(body).orElseThrow().getAssetId()).isEqualTo(target.getId());
        assertThat(versions.findById(body).orElseThrow().getTitleOverride()).isEqualTo("保留目标人工名称");
        assertThat(assets.findById(target.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(targetBody);
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssetId()).isEqualTo(target.getId());
        assertThat(assets.existsById(asset.getId())).isFalse();assertThat(versions.findByAssetIdOrderByCreatedAtAsc(target.getId())).hasSize(2);
    }

    @Test void conflictingSourceAndIsbnEvidenceDoesNotChooseFirstOrRegisterAnotherBody() throws Exception {
        var firstOwner=assets.saveAndFlush(Asset.builder().title("ISBN目标").mediaType("BOOK").build());
        var firstInput=input("第一章\nISBN目标正文");service.store(firstOwner.getId(),firstInput.file(),firstInput.doc(),firstInput.catalog(),ResolvedMetadata.of(Map.of("isbn",FieldValue.of("9780131103627",Confidence.HIGH))));
        var other=assets.saveAndFlush(Asset.builder().title("来源ID目标").mediaType("BOOK").build());
        var otherInput=input("第一章\n来源ID目标正文");service.store(other.getId(),otherInput.file(),otherInput.doc(),otherInput.catalog(),ResolvedMetadata.of(Map.of("externalIds",FieldValue.of(List.of(Map.of("source","douban","identifier","conflict-record")),Confidence.HIGH))));
        var provisional=assets.findById(asset.getId()).orElseThrow();provisional.setTitleProvisional(true);assets.saveAndFlush(provisional);
        var task=taskForAsset();var incoming=input("第一章\n证据冲突不写入");long count=versions.count();
        assertThatThrownBy(()->service.storeForTask(task.getId(),task.getRunId(),asset.getId(),incoming.file(),incoming.doc(),incoming.catalog(),ResolvedMetadata.of(Map.of(
                "isbn",FieldValue.of("9780131103627",Confidence.HIGH),"externalIds",FieldValue.of(List.of(Map.of("source","douban","identifier","conflict-record")),Confidence.HIGH)))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("出版身份对应多个图书");
        assertThat(versions.count()).isEqualTo(count);assertThat(tasks.findById(task.getId()).orElseThrow().getContentVersionId()).isNull();
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssetId()).isEqualTo(asset.getId());
    }

    @Test void publicationMetadataWithPartialDateAndSourceRatingPromotesWithoutReprocessingBody() throws Exception {
        UUID body=save(input("第一章\n出版资料采用的隔离正文夹具"));
        var before=versions.findById(body).orElseThrow();UUID file=before.getDocumentFileId();String hash=before.getContentHash();
        var candidate=adopted("出版资料完整采用");candidate.setSource("douban");candidate.setExternalId("fixture-"+UUID.randomUUID());
        var detail=(BookDetailDraft)candidate.getDetailDraft();detail.setPublisher("作家出版社");detail.setPublishedDate("2012-08");
        detail.setPages(191);detail.setExtraData(Map.of("isbn","9787506365437","sourcePublishedDateText","2012-8"));
        candidate.getAssetDraft().addRating("douban",9.4,10.0,123L);
        var result=metadataAdoption.adopt(asset.getId(),body,before.getRowVersion(),BookMetadataAdoptionService.Mode.PROMOTE,null,candidate);
        var data=workMetadata.findById(result.assetId()).orElseThrow();
        assertThat(data.getPublisher()).isEqualTo("作家出版社");assertThat(data.getPublishedDate()).isEqualTo("2012-08");
        assertThat(data.getIsbn()).isEqualTo("9787506365437");assertThat(data.getPages()).isEqualTo(191);
        assertThat(versions.findById(body).orElseThrow().getDocumentFileId()).isEqualTo(file);
        assertThat(versions.findById(body).orElseThrow().getContentHash()).isEqualTo(hash);
        assertThat(ratings.findByAssetId(result.assetId())).anyMatch(r->"douban".equals(r.getSourcePlatform())&&r.getRatingCount()==123L&&r.getContentVersionId()==null);
    }

    @Test void promotionRecognizesSameIsbnAcrossSourcesWithoutOverwritingDestination() throws Exception {
        var body=save(input("第一章\n跨来源出版身份晋升"));
        var target=assets.saveAndFlush(Asset.builder().title("ISBN已知出版图书").mediaType("BOOK").build());var existing=input("第一章\n已有ISBN正文");
        service.store(target.getId(),existing.file(),existing.doc(),existing.catalog(),ResolvedMetadata.of(Map.of("isbn",FieldValue.of("9780804429573",Confidence.HIGH))));
        var candidate=publicationCandidate("跨来源标题");((BookDetailDraft)candidate.getDetailDraft()).setExtraData(Map.of("isbn","080442957X"));
        var result=metadataAdoption.adopt(asset.getId(),body,versions.findById(body).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.PROMOTE,null,candidate);
        assertThat(result.assetId()).isEqualTo(target.getId());assertThat(versions.findById(body).orElseThrow().getTitleOverride()).isEqualTo("ISBN已知出版图书");
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(target.getId())).hasSize(2);
    }

    @Test void promotionCreatesIndependentPublicationWithoutCopyingOldManualDataOrBodyBytes() throws Exception {
        var original=input("第一章\n晋升保留正式正文");var body=save(original);
        var sibling=save(input("第一章\n原图书其他正文"));
        var oldCover=cover(artifact(".jpg"));
        new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(assets.lockContentOwner(asset.getId()).orElseThrow(),body,oldCover.getId()));
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(body);
        edit.setTitle("原人工书名");edit.setSummary("原人工简介");edit.setLockedFields("[\"title\",\"summary\",\"coverUrl\"]");
        assetService.updateAssetFull(asset.getId(),edit);
        var before=versions.findById(body).orElseThrow();var fileBefore=files.findById(before.getDocumentFileId()).orElseThrow();
        var bytes=Files.readAllBytes(Path.of(fileBefore.getRemotePath()));
        var result=metadataAdoption.adopt(asset.getId(),body,before.getRowVersion(),BookMetadataAdoptionService.Mode.PROMOTE,null,publicationCandidate("新的出版书名"));
        assertThat(result.assetId()).isNotEqualTo(asset.getId());assertThat(result.sourceDeleted()).isFalse();
        var promoted=versions.findById(body).orElseThrow();
        assertThat(promoted.getTitleOverride()).isEqualTo("新的出版书名");assertThat(promoted.getSummaryOverride()).isEqualTo("此次选定出版简介");
        assertThat(promoted.getPublisher()).isEqualTo("新出版图书出版社");assertThat(promoted.getLockedFields()).doesNotContain("title","summary","coverUrl");
        assertThat(promoted.getCoverAttachmentId()).isNull();assertThat(promoted.getDocumentFileId()).isEqualTo(before.getDocumentFileId());
        assertThat(files.findById(before.getDocumentFileId()).orElseThrow().getAssetId()).isEqualTo(result.assetId());
        assertThat(Files.readAllBytes(Path.of(fileBefore.getRemotePath()))).isEqualTo(bytes);
        assertThat(service.load(result.assetId(),body).document().content()).isEqualTo(original.doc().content());
        var retained=versions.findById(sibling).orElseThrow();assertThat(retained.getTitleOverride()).isEqualTo("原人工书名");
        assertThat(retained.getSummaryOverride()).isEqualTo("原人工简介");assertThat(retained.getCoverAttachmentId()).isEqualTo(oldCover.getId());
        assertThat(retained.getLockedFields()).contains("title","summary","coverUrl");
        assertThat(jdbc.queryForObject("SELECT asset_id FROM asset_source_bindings WHERE content_version_id=?",UUID.class,body)).isEqualTo(result.assetId());
        assetService.deleteAsset(result.assetId());
        assertThat(versions.existsById(sibling)).isTrue();assertThat(attachments.existsById(oldCover.getId())).isTrue();
        assertThat(Files.exists(Path.of(original.file().getLocalPath()))).isTrue();
    }

    @Test void promotionToExistingPublicationPreservesItsMetadataLocksAndBothBodies() throws Exception {
        var body=save(input("第一章\n晋升到已存在图书"));var candidate=publicationCandidate("不覆盖目标的来源标题");
        var target=assets.saveAndFlush(Asset.builder().title("已有出版图书").mediaType("BOOK").build());
        var targetInput=input("第一章\n已有出版正文");
        var targetBody=service.store(target.getId(),targetInput.file(),targetInput.doc(),targetInput.catalog(),ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("已有人工标题",Confidence.HIGH),"externalIds",FieldValue.of(List.of(Map.of("source",candidate.getSource(),"identifier",candidate.getExternalId())),Confidence.HIGH))));
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(targetBody);edit.setLockedFields("[\"title\"]");assetService.updateAssetFull(target.getId(),edit);
        var result=metadataAdoption.adopt(asset.getId(),body,versions.findById(body).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.PROMOTE,null,candidate);
        assertThat(result.assetId()).isEqualTo(target.getId());assertThat(result.sourceDeleted()).isTrue();
        assertThat(versions.findById(body).orElseThrow().getTitleOverride()).isEqualTo("已有人工标题");
        assertThat(versions.findById(body).orElseThrow().getLockedFields()).contains("title");
        assertThat(assets.findById(target.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(targetBody);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(target.getId())).hasSize(2);
    }

    @Test void failedPromotionRollsBackNewWorkAndLeavesBodyAndHistoryUntouched() throws Exception {
        var task=taskForAsset();var input=input("第一章\n活动任务阻止归属迁移");
        var body=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),input.file(),input.doc(),input.catalog(),ResolvedMetadata.of(Map.of()));
        long count=assets.count();long revision=versions.findById(body).orElseThrow().getRowVersion();
        assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),body,revision,BookMetadataAdoptionService.Mode.PROMOTE,null,publicationCandidate("不能留下空的新图书")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(assets.count()).isEqualTo(count);assertThat(versions.findById(body).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        jdbc.update("UPDATE pipeline_tasks SET status='SUCCESS' WHERE id=?",task.getId());
        var result=metadataAdoption.adopt(asset.getId(),body,revision,BookMetadataAdoptionService.Mode.PROMOTE,null,publicationCandidate("任务已结束后晋升"));
        var history=tasks.findById(task.getId()).orElseThrow();
        assertThat(history.getAssetId()).isEqualTo(result.assetId());assertThat(history.getContentVersionId()).isEqualTo(body);
        assertThat(history.getRunId()).isEqualTo(task.getRunId());assertThat(history.getStatus()).isEqualTo("SUCCESS");
    }

    @Test void promotionRejectsStaleRevisionAndMissingPublicationEvidenceWithoutCreatingWorks() throws Exception {
        var body=save(input("第一章\n明确身份和修订号"));long count=assets.count();
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(body);edit.setTitle("新的人工修改");assetService.updateAssetFull(asset.getId(),edit);
        assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),body,0,BookMetadataAdoptionService.Mode.PROMOTE,null,publicationCandidate("过期晋升")))
                .isInstanceOf(BookMetadataAdoptionService.Conflict.class);
        assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),body,versions.findById(body).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.PROMOTE,null,adopted("无出版信息")))
                .isInstanceOf(IllegalArgumentException.class);
        var invalidIsbn=adopted("无效出版标识");((BookDetailDraft)invalidIsbn.getDetailDraft()).setExtraData(Map.of("isbn","9780306406158"));
        invalidIsbn.getAssetDraft().getPendingExternalIds().add(Map.of("source","isbn","identifier","not-an-isbn"));
        assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),body,versions.findById(body).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.PROMOTE,null,invalidIsbn))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(assets.count()).isEqualTo(count);assertThat(versions.findById(body).orElseThrow().getTitleOverride()).isEqualTo("新的人工修改");
    }

    @Test void promotionSourceCoverAndDurableReceiptFollowNewOwnerAndDownloadUsesNewData() throws Exception {
        var original=input("第一章\n晋升后可独立转换下载");var body=save(original);
        var output=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8,12,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",output);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/cover",exchange->{var bytes=output.toByteArray();exchange.sendResponseHeaders(200,bytes.length);try(var stream=exchange.getResponseBody()){stream.write(bytes);}});server.start();
        try {
            var candidate=publicationCandidate("独立出版后下载书名");candidate.getAssetDraft().setCoverUrlDirect("http://127.0.0.1:"+server.getAddress().getPort()+"/cover");
            var result=metadataAdoption.adopt(asset.getId(),body,versions.findById(body).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.PROMOTE,null,candidate);
            assertThat(result.sourceDeleted()).isTrue();
            var coverId=versions.findById(body).orElseThrow().getCoverAttachmentId();assertThat(coverId).isNotNull();
            var attachment=attachments.findById(coverId).orElseThrow();
            UUID attachmentOwner=new TransactionTemplate(manager).execute(s->attachments.findById(coverId).orElseThrow().getAsset().getId());
            assertThat(attachmentOwner).isEqualTo(result.assetId());
            assertThat(Files.readAllBytes(Path.of(attachment.getRelativePath()))).isEqualTo(output.toByteArray());
            assertThat(jdbc.queryForObject("SELECT publication_owner_asset_id FROM trash_files WHERE file_path=? AND status='RETAINED'",UUID.class,attachment.getRelativePath())).isEqualTo(result.assetId());
            assertThat(jdbc.queryForObject("SELECT publication_owner_version_id FROM trash_files WHERE file_path=? AND status='RETAINED'",UUID.class,attachment.getRelativePath())).isEqualTo(body);
            Files.delete(Path.of(original.file().getLocalPath()));
            String base="/api/assets/"+result.assetId()+"/content-versions/"+body+"/formats/EPUB";
            awaitConversion(prepareFormatDownload(base));
            var converted=files.findByAssetId(result.assetId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
            try(var zip=new java.util.zip.ZipFile(converted.getRemotePath())) {
                assertThat(new String(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).contains("独立出版后下载书名","采用作者");
            }
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base+"/download"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        } finally {server.stop(0);}
    }

    @Test void promotionLateCoverCannotMoveNewerEditedBodyAndFailedArtifactHasCleanupReceipt() throws Exception {
        var body=save(input("第一章\n晋升封面下载期间编辑"));long revision=versions.findById(body).orElseThrow().getRowVersion();long count=assets.count();
        var output=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8,12,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",output);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/cover",exchange->{
            jdbc.update("UPDATE book_work_metadata SET title=?,row_version=row_version+1 WHERE asset_id=?","下载期间新的人工名称",asset.getId());
            var bytes=output.toByteArray();exchange.sendResponseHeaders(200,bytes.length);try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });server.start();
        try {
            var candidate=publicationCandidate("过期的新图书");candidate.getAssetDraft().setCoverUrlDirect("http://127.0.0.1:"+server.getAddress().getPort()+"/cover");
            assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),body,revision,BookMetadataAdoptionService.Mode.PROMOTE,null,candidate)).isInstanceOf(BookMetadataAdoptionService.Conflict.class);
            assertThat(assets.count()).isEqualTo(count);assertThat(versions.findById(body).orElseThrow().getAssetId()).isEqualTo(asset.getId());
            assertThat(versions.findById(body).orElseThrow().getTitleOverride()).isEqualTo("下载期间新的人工名称");
            assertThat(attachments.findByAssetId(asset.getId())).isEmpty();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=? AND status='PENDING' AND file_path LIKE '%promoted-cover-%'",Integer.class,asset.getId())).isEqualTo(1);
        } finally {server.stop(0);}
    }

    @Test void metadataSearchUpdatesCurrentBookSharedBodiesButNotAssociatedPublication() throws Exception {
        var body=save(input("第一章\n当前出版书正文一"));
        var sibling=save(input("第一章\n当前出版书正文二"));
        service.select(asset.getId(),sibling);
        var other=assets.saveAndFlush(Asset.builder().title("同作品另一个出版版本").mediaType("BOOK").build());
        var otherInput=input("第一章\n另一个出版版本内容");
        var otherBody=service.store(other.getId(),otherInput.file(),otherInput.doc(),otherInput.catalog(),ResolvedMetadata.of(Map.of(
                "publisher",FieldValue.of("出版社乙",Confidence.HIGH),"isbn",FieldValue.of("9780131103627",Confidence.HIGH))));
        var related=workGroups.associate(asset.getId(),other.getId(),null,0);
        var otherBefore=versions.findById(otherBody).orElseThrow();
        var otherRevision=otherBefore.getRowVersion();var otherTitle=otherBefore.getTitleOverride();
        var owner=assets.findById(asset.getId()).orElseThrow();owner.setAutomationLocked(true);assets.saveAndFlush(owner);
        new TransactionTemplate(manager).executeWithoutResult(s->{
            var row=versions.findById(body).orElseThrow();row.setLockedFields(new LinkedHashSet<>(Set.of("title")));
        });
        var candidate=adopted("当前出版版本更新后的书名");
        var detail=(BookDetailDraft)candidate.getDetailDraft();detail.setPublisherDirect("出版社甲修订");
        detail.setExtraData(Map.of("isbn","9780306406157"));
        long books=assets.count(),bodies=versions.count();
        var result=metadataAdoption.adopt(asset.getId(),body,versions.findById(body).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.UPDATE,null,candidate);
        assertThat(result.assetId()).isEqualTo(asset.getId());assertThat(result.sourceDeleted()).isFalse();
        for(var id:List.of(body,sibling)) {
            var row=versions.findById(id).orElseThrow();
            assertThat(row.getAssetId()).isEqualTo(asset.getId());
            assertThat(row.getTitleOverride()).isEqualTo(candidate.getAssetDraft().getTitle());
            assertThat(row.getPublisher()).isEqualTo("出版社甲修订");
            assertThat(row.getLockedFields()).contains("title");
        }
        var afterOther=versions.findById(otherBody).orElseThrow();
        assertThat(afterOther.getTitleOverride()).isEqualTo(otherTitle);assertThat(afterOther.getRowVersion()).isEqualTo(otherRevision);
        assertThat(afterOther.getPublisher()).isEqualTo("出版社乙");assertThat(afterOther.getIsbn()).isEqualTo("9780131103627");
        assertThat(workGroups.view(asset.getId()).revision()).isEqualTo(related.revision());
        assertThat(assets.count()).isEqualTo(books);assertThat(versions.count()).isEqualTo(bodies);
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(sibling);
        assertThat(assets.findById(asset.getId()).orElseThrow().getAutomationLocked()).isTrue();
        assertThat(service.load(asset.getId(),body).document().content()).contains("当前出版书正文一");
        assertThat(service.load(other.getId(),otherBody).document().content()).contains("另一个出版版本内容");
        var next=adopted("第二次选同来源的另一条资料");
        metadataAdoption.adopt(asset.getId(),body,versions.findById(body).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.UPDATE,null,next);
        assertThat(versions.findById(body).orElseThrow().getExternalIdentifiers()).filteredOn(id->"jjwxc".equals(id.source()))
                .extracting(AssetContentVersion.Identifier::identifier).containsExactly(next.getExternalId());
        assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),body,0,BookMetadataAdoptionService.Mode.UPDATE,null,next))
                .isInstanceOf(BookMetadataAdoptionService.Conflict.class);
    }

    @Test void metadataSearchCollisionLeavesBooksBodiesAndImagesUnchanged() throws Exception {
        var body=save(input("第一章\n撞库不迁移正文"));
        var other=assets.saveAndFlush(Asset.builder().title("已经存在的另一图书").mediaType("BOOK").build());
        var otherInput=input("第一章\n另一图书已有正文");
        var otherBody=service.store(other.getId(),otherInput.file(),otherInput.doc(),otherInput.catalog(),ResolvedMetadata.of(Map.of(
                "isbn",FieldValue.of("9780804429573",Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source","jjwxc","identifier","search-collision")),Confidence.HIGH))));
        var candidate=adopted("不应写入的书名");var row=versions.findById(body).orElseThrow();
        String title=row.getTitleOverride();long revision=row.getRowVersion(),books=assets.count();
        for(boolean isbn:List.of(false,true)) {
            candidate.setExternalId(isbn?"not-owned-record":"search-collision");
            ((BookDetailDraft)candidate.getDetailDraft()).setExtraData(isbn?Map.of("isbn","080442957X"):Map.of());
            assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),body,revision,BookMetadataAdoptionService.Mode.UPDATE,null,candidate))
                    .isInstanceOf(BookMetadataAdoptionService.Conflict.class).hasMessageContaining("所选");
        }
        assertThat(versions.findById(body).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(versions.findById(body).orElseThrow().getTitleOverride()).isEqualTo(title);
        assertThat(versions.findById(body).orElseThrow().getRowVersion()).isEqualTo(revision);
        assertThat(versions.findById(otherBody).orElseThrow().getAssetId()).isEqualTo(other.getId());
        assertThat(assets.count()).isEqualTo(books);assertThat(attachments.findByAssetId(asset.getId())).isEmpty();
    }

    @Test void metadataAdoptionSupplementsExplicitVersionAndIgnoresAutomationLocks() throws Exception {
        var first=save(input("第一章\n采用目标版本"));var sibling=save(input("第一章\n另一个版本"));
        service.select(asset.getId(),sibling);
        var lockedOwner=assets.findById(asset.getId()).orElseThrow();lockedOwner.setAutomationLocked(true);assets.saveAndFlush(lockedOwner);
        var before=versions.findById(first).orElseThrow();
        var result=metadataAdoption.adopt(asset.getId(),first,before.getRowVersion(),BookMetadataAdoptionService.Mode.SUPPLEMENT,null,adopted("人工采用名称"));
        var after=versions.findById(first).orElseThrow();
        assertThat(result.versionId()).isEqualTo(first);assertThat(after.getTitleOverride()).isEqualTo("人工采用名称");
        assertThat(after.getPublisher()).isEqualTo("出版社甲");assertThat(after.getAuthors()).containsExactly("采用作者");
        assertThat(versions.findById(sibling).orElseThrow().getTitleOverride()).isEqualTo("人工采用名称");
        assertThat(service.load(asset.getId(),first).document().content()).contains("采用目标版本");
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(sibling);
    }

    @Test void metadataAdoptionCorrectionReplacesSharedWrongFieldsButPreservesEveryBody() throws Exception {
        var original=input("第一章\n不能丢失的正文");var first=save(original);var sibling=save(input("第一章\n兄弟版本"));
        var result=adopted("纠正后的书名");
        metadataAdoption.adopt(asset.getId(),first,versions.findById(first).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.CORRECT,null,result);
        var corrected=versions.findById(first).orElseThrow();
        assertThat(corrected.getPublisher()).isNull();assertThat(corrected.getTitleOverride()).isEqualTo("纠正后的书名");
        assertThat(corrected.getExternalIdentifiers()).anySatisfy(id->assertThat(id.identifier()).isEqualTo(result.getExternalId()));
        assertThat(versions.findById(sibling).orElseThrow().getPublisher()).isNull();
        assertThat(versions.findById(sibling).orElseThrow().getTitleOverride()).isEqualTo("纠正后的书名");
        assertThat(service.load(asset.getId(),sibling).document().content()).contains("兄弟版本");
        assertThat(service.load(asset.getId(),first).document().content()).isEqualTo(original.doc().content());
        assertThat(corrected.getChapterCatalog().chapters()).hasSize(1);
        assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),first,0,BookMetadataAdoptionService.Mode.SUPPLEMENT,null,adopted("过期覆盖")))
                .isInstanceOf(BookMetadataAdoptionService.Conflict.class);
        assertThat(versions.findById(first).orElseThrow().getTitleOverride()).isEqualTo("纠正后的书名");
    }

    private static final class DedupCoverSource implements AutoCloseable {
        final java.util.concurrent.atomic.AtomicReference<byte[]> bytes=new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicInteger requests=new java.util.concurrent.atomic.AtomicInteger();
        final com.sun.net.httpserver.HttpServer server;
        DedupCoverSource() throws Exception {
            replace(0x123456);
            server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/cover",exchange->{requests.incrementAndGet();var data=bytes.get();exchange.sendResponseHeaders(200,data.length);
                try(var out=exchange.getResponseBody()){out.write(data);}});
            server.start();
        }
        void replace(int color) throws Exception {
            var image=new java.awt.image.BufferedImage(8,12,java.awt.image.BufferedImage.TYPE_INT_RGB);image.setRGB(0,0,color);
            var output=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",output);bytes.set(output.toByteArray());
        }
        String url(String query){return "http://127.0.0.1:"+server.getAddress().getPort()+"/cover?"+query;}
        public void close(){server.stop(0);}
    }

    private BookMetadataAdoptionService.Result adoptDedupCover(UUID owner,UUID version,DedupCoverSource source,String title) {
        var candidate=adopted(title);candidate.getAssetDraft().setCoverUrlDirect(source.url(title));
        return metadataAdoption.adopt(owner,version,versions.findById(version).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.UPDATE,null,candidate);
    }

    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="CMS_COVER_DEDUP_BROWSER",matches="1")
    void coverDedupActualBrowserRepeatedAdoptionKeepsOneAttachmentAndOnePhysicalFile() throws Exception {
        var body=save(input("第一章\n封面去重实测正文"));
        var previous=List.copyOf(metadataProviders.getAllProviders());
        Path evidence=Optional.ofNullable(System.getenv("CMS_COVER_DEDUP_EVIDENCE")).map(Path::of).orElseGet(()->Path.of(System.getProperty("user.dir")).getParent().resolve("data/local-preview/evidence/cover-dedup-20261027"));
        Files.createDirectories(evidence);
        try(var source=new DedupCoverSource()) {
            var provider=new com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider(){
                public String getSource(){return "dedup-fixture";}public String getLabel(){return "隔离封面目录";}
                public Set<String> getSupportedMediaTypes(){return Set.of("BOOK");}public List<SearchFieldDef> getSearchFields(){return List.of();}
                public List<ScraperSearchResult> search(ScraperSearchRequest query){
                    var draft=new AssetDraft();draft.setTitleDirect("封面去重实测");draft.setMediaType("BOOK");draft.addCreator(CreatorRole.AUTHOR,"隔离作者");
                    draft.setCoverUrlDirect(source.url("same-content"));
                    return List.of(new ScraperSearchResult(getSource(),"same-book",null,draft,new BookDetailDraft(),Map.of()));
                }
            };
            metadataProviders.replaceAll(List.of(provider));
            var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
            var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=playwright.cover-dedup-real.config.ts")
                    .directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(Path.of("/tmp/cms-cover-dedup-browser.log").toFile());
            command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);
            command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
            command.environment().put("CMS_COVER_DEDUP_ASSET",asset.getId().toString());
            command.environment().put("CMS_COVER_DEDUP_EVIDENCE",evidence.toString());
            var browser=command.start();
            try {assertThat(browser.waitFor(90,java.util.concurrent.TimeUnit.SECONDS)).as("owned browser completed").isTrue();assertThat(browser.exitValue()).isZero();}
            finally {if(browser.isAlive()){browser.destroy();if(!browser.waitFor(5,java.util.concurrent.TimeUnit.SECONDS))browser.destroyForcibly();}}
            var rows=attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER");assertThat(rows).hasSize(1);
            assertThat(source.requests.get()).isEqualTo(3);
            // The same directory also contains the explicitly deleted NFO awaiting durable reclamation.
            try(var paths=Files.list(Path.of(rows.get(0).getRelativePath()).getParent())){assertThat(paths.filter(p->p.getFileName().toString().endsWith(".png")).count()).isEqualTo(1);}
            assertThat(Files.readAllBytes(Path.of(rows.get(0).getRelativePath()))).isEqualTo(source.bytes.get());
            assertThat(service.load(asset.getId(),body).document().content()).contains("去重实测正文");
            Files.writeString(evidence.resolve("browser-database-result.json"),"{\"adoptions\":3,\"coverAttachments\":1,\"physicalFiles\":1,\"sourceRequests\":3}");
        } finally {metadataProviders.replaceAll(previous);}
    }


    @Test void coverDedupPipelinePublisherReturnsActualReusedLocatorAcrossBodyVersions() throws Exception {
        UUID first=save(input("第一章\n来源发布首次正文")),second=save(input("第一章\n来源发布第二份正文"));
        try(var source=new DedupCoverSource()) {
            Path input=ROOT.resolve("pipeline-cover-"+UUID.randomUUID()+".png");Files.write(input,source.bytes.get());
            String selected=null;UUID imageId=null;
            for(int i=0;i<3;i++) {
                String relative="incoming-"+UUID.randomUUID()+".png";
                Path target=ROOT.resolve("pipeline-cover-output").resolve(relative);
                var cmd=VfsSaveCommand.fromSandbox(input.toFile(),MediaCategory.IMAGE,AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,"source.png").withTargetRelativePath(relative);
                UUID version=i==0?first:second;
                var published=verifiedPublication.publishFile(cmd,sourceNode,target.toString(),new PublicationOwner(asset.getId(),version,null,null,Set.of(relative)),attachmentHandler);
                var rows=attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER");assertThat(rows).hasSize(1);
                if(i==0){selected=rows.get(0).getRelativePath();imageId=rows.get(0).getId();}
                else {assertThat(Files.exists(target)).isFalse();assertThat(rows.get(0).getId()).isEqualTo(imageId);}
                assertThat(published.getRemotePath()).isEqualTo(selected);
                assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isEqualTo(imageId);
            }
            assertThat(Files.readAllBytes(Path.of(selected))).isEqualTo(source.bytes.get());
        }
    }
    @Test void coverDedupBoundSourceDecisionReusesExistingVerifiedCoverWithoutPrivateStaging() throws Exception {
        var original=input("第一章\n已注册正文再次裁决来源");UUID version=save(original);
        try(var source=new DedupCoverSource()) {
            adoptDedupCover(asset.getId(),version,source,"首次来源封面");
            UUID cover=versions.findById(version).orElseThrow().getCoverAttachmentId();
            var task=taskForAsset();task.setContentVersionId(version);task.setInputContentHash(original.file().getContentHash());task.setFilePath(original.file().getRemotePath());tasks.saveAndFlush(task);
            sourceCommands.recordPendingAndSuspend(task.getId(),task.getRunId(),"jjwxc","再次确认来源");
            UUID decision=jdbc.queryForObject("SELECT id FROM pipeline_source_arbitrations WHERE task_id=? AND NOT input_retired",UUID.class,task.getId());
            var draft=new AssetDraft();draft.setTitleLock("人工复核来源");draft.setCoverUrlLock(source.url("same-bytes"));
            sourceImages.apply(new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(task.getId(),asset.getId(),"jjwxc",draft,new BookDetailDraft(),decision));
            assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).hasSize(1);
            assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isEqualTo(cover);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM task_image_staging WHERE task_id=?",Long.class,task.getId())).isZero();
        }
    }

    @Test void coverDedupReusesActualContentAcrossUrlsModesAndBodiesWithoutNewFiles() throws Exception {
        var original=input("第一章\n同作品封面去重原件");var first=save(original);var second=save(input("第一章\n同作品另一正文"));
        byte[] originalBytes=Files.readAllBytes(Path.of(original.file().getRemotePath()));
        try(var source=new DedupCoverSource()) {
            adoptDedupCover(asset.getId(),first,source,"去重首次采用");
            var image=attachments.findById(versions.findById(first).orElseThrow().getCoverAttachmentId()).orElseThrow();
            long journals=jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=?",Long.class,asset.getId());
            for(var mode:List.of(BookMetadataAdoptionService.Mode.SUPPLEMENT,BookMetadataAdoptionService.Mode.CORRECT,BookMetadataAdoptionService.Mode.UPDATE)) {
                var candidate=adopted("去重再次采用"+mode);candidate.getAssetDraft().setCoverUrlDirect(source.url("different-url="+mode));
                metadataAdoption.adopt(asset.getId(),second,versions.findById(second).orElseThrow().getRowVersion(),mode,null,candidate);
                assertThat(versions.findById(second).orElseThrow().getCoverAttachmentId()).isEqualTo(image.getId());
                assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).extracting(AssetAttachment::getId).containsExactly(image.getId());
                assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=?",Long.class,asset.getId())).isEqualTo(journals);
            }
            try(var paths=Files.list(Path.of(image.getRelativePath()).getParent())){assertThat(paths.toList()).containsExactly(Path.of(image.getRelativePath()));}
            assertThat(Files.readAllBytes(Path.of(image.getRelativePath()))).isEqualTo(source.bytes.get());
            assertThat(Files.readAllBytes(Path.of(original.file().getRemotePath()))).isEqualTo(originalBytes);
            assertThat(service.load(asset.getId(),first).document().content()).contains("去重原件");
            assertThat(service.load(asset.getId(),second).document().content()).contains("另一正文");
        }
    }

    @Test void coverDedupKeepsDifferentBytesEvenAtSameUrlAndCanSelectOlderMatchingCover() throws Exception {
        var body=save(input("第一章\n不同封面共存"));
        try(var source=new DedupCoverSource()) {
            adoptDedupCover(asset.getId(),body,source,"相同网址");
            var first=attachments.findById(versions.findById(body).orElseThrow().getCoverAttachmentId()).orElseThrow();byte[] before=source.bytes.get();
            source.replace(0xabcdef);adoptDedupCover(asset.getId(),body,source,"相同网址");
            var second=attachments.findById(versions.findById(body).orElseThrow().getCoverAttachmentId()).orElseThrow();
            assertThat(second.getId()).isNotEqualTo(first.getId());assertThat(second.getContentHash()).isNotEqualTo(first.getContentHash());
            source.bytes.set(before);adoptDedupCover(asset.getId(),body,source,"重新选择旧图");
            assertThat(versions.findById(body).orElseThrow().getCoverAttachmentId()).isEqualTo(first.getId());
            assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).hasSize(2);
            assertThat(Files.readAllBytes(Path.of(first.getRelativePath()))).isEqualTo(before);
            try(var paths=Files.list(Path.of(first.getRelativePath()).getParent())){assertThat(paths.count()).isEqualTo(2);}
        }
    }

    @Test void coverDedupNeverSharesAttachmentRowsAcrossDifferentWorks() throws Exception {
        var first=save(input("第一章\n第一部作品"));
        var other=assets.saveAndFlush(Asset.builder().title("另一本作品").mediaType("BOOK").build());var original=input("第一章\n第二部作品");
        var second=service.store(other.getId(),original.file(),original.doc(),original.catalog(),ResolvedMetadata.of(Map.of()));
        try(var source=new DedupCoverSource()) {
            adoptDedupCover(asset.getId(),first,source,"第一部封面");adoptDedupCover(other.getId(),second,source,"第二部封面");
            var image=attachments.findById(versions.findById(first).orElseThrow().getCoverAttachmentId()).orElseThrow();
            var sibling=attachments.findById(versions.findById(second).orElseThrow().getCoverAttachmentId()).orElseThrow();
            assertThat(image.getId()).isNotEqualTo(sibling.getId());assertThat(image.getRelativePath()).isNotEqualTo(sibling.getRelativePath());
            assertThat(image.getContentHash()).isEqualTo(sibling.getContentHash());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void coverDedupDoesNotReuseMissingOrCorruptBytes(boolean missing) throws Exception {
        var body=save(input("第一章\n核对实际封面"));
        try(var source=new DedupCoverSource()) {
            adoptDedupCover(asset.getId(),body,source,"原封面");
            var old=attachments.findById(versions.findById(body).orElseThrow().getCoverAttachmentId()).orElseThrow();Path path=Path.of(old.getRelativePath());
            if(missing)Files.delete(path);else Files.writeString(path,"不属于原封面的外部改动");
            adoptDedupCover(asset.getId(),body,source,"重新获取有效封面");
            var current=attachments.findById(versions.findById(body).orElseThrow().getCoverAttachmentId()).orElseThrow();
            assertThat(current.getId()).isNotEqualTo(old.getId());assertThat(current.getRelativePath()).isNotEqualTo(old.getRelativePath());
            assertThat(Files.readAllBytes(Path.of(current.getRelativePath()))).isEqualTo(source.bytes.get());
            assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).hasSize(2);
            if(missing)assertThat(path).doesNotExist();else assertThat(Files.readString(path)).isEqualTo("不属于原封面的外部改动");
        }
    }

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void coverDedupDoesNotAdoptGeneratedRecipesOrTaskOwnedStaging(boolean generated) throws Exception {
        var body=save(input("第一章\n封面归属边界"));
        try(var source=new DedupCoverSource()) {
            adoptDedupCover(asset.getId(),body,source,"原封面");
            var old=attachments.findById(versions.findById(body).orElseThrow().getCoverAttachmentId()).orElseThrow();
            if(generated)jdbc.update("UPDATE asset_attachments SET generated_cover=true,generated_cover_layout='CLASSIC',generated_cover_palette='INK' WHERE id=?",old.getId());
            else {
                var task=taskForAsset();
                jdbc.update("INSERT INTO task_image_staging(attachment_id,task_id,input_content_hash) VALUES(?,?,?)",old.getId(),task.getId(),old.getContentHash());
                jdbc.update("UPDATE book_work_metadata SET cover_attachment_id=NULL,row_version=row_version+1 WHERE asset_id=?",asset.getId());
            }
            adoptDedupCover(asset.getId(),body,source,"来源封面独立归属");
            var current=attachments.findById(versions.findById(body).orElseThrow().getCoverAttachmentId()).orElseThrow();
            assertThat(current.getId()).isNotEqualTo(old.getId());assertThat(current.getGeneratedCover()).isFalse();
            assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).hasSize(2);
            assertThat(Files.readAllBytes(Path.of(old.getRelativePath()))).isEqualTo(source.bytes.get());
            if(!generated)assertThat(jdbc.queryForObject("SELECT count(*) FROM task_image_staging WHERE attachment_id=?",Long.class,old.getId())).isEqualTo(1);
        }
    }

    @Test void coverDedupPrefersCurrentHistoricalDuplicateAndStillRejectsStaleAdoption() throws Exception {
        var body=save(input("第一章\n历史重复记录保护"));
        try(var source=new DedupCoverSource()) {
            adoptDedupCover(asset.getId(),body,source,"初次采用");
            var first=attachments.findById(versions.findById(body).orElseThrow().getCoverAttachmentId()).orElseThrow();
            Path copy=Path.of(first.getRelativePath()).resolveSibling("historical-duplicate.png");Files.copy(Path.of(first.getRelativePath()),copy);
            var historical=attachments.saveAndFlush(AssetAttachment.builder().asset(asset).storageNode(first.getStorageNode()).attachmentRole("COVER")
                    .fileName(copy.getFileName().toString()).relativePath(copy.toString()).fileSize(first.getFileSize()).mimeType(first.getMimeType())
                    .contentHash(first.getContentHash()).isPrimary(false).build());
            new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(assets.findById(asset.getId()).orElseThrow(),body,historical.getId()));
            long oldRevision=versions.findById(body).orElseThrow().getRowVersion();
            adoptDedupCover(asset.getId(),body,source,"再次采用仍选当前图");
            assertThat(versions.findById(body).orElseThrow().getCoverAttachmentId()).isEqualTo(historical.getId());
            var stale=adopted("过期请求不能采用");stale.getAssetDraft().setCoverUrlDirect(source.url("stale"));
            assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),body,oldRevision,BookMetadataAdoptionService.Mode.UPDATE,null,stale))
                    .isInstanceOf(BookMetadataAdoptionService.Conflict.class);
            assertThat(versions.findById(body).orElseThrow().getTitleOverride()).isEqualTo("再次采用仍选当前图");
            assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).hasSize(2);
            assertThat(copy).exists();assertThat(Path.of(first.getRelativePath())).exists();
        }
    }

    @Autowired BookCoverReuse existingCoverReuse;
    @Test void coverDedupRejectsStorageLocatorChangesAfterReadingExistingBytes() throws Exception {
        var body=save(input("第一章\n存储地址变更保护"));
        try(var source=new DedupCoverSource()) {
            adoptDedupCover(asset.getId(),body,source,"先保存有效封面");
            var image=attachments.findById(versions.findById(body).orElseThrow().getCoverAttachmentId()).orElseThrow();
            UUID nodeId=image.getStorageNode().getId();String beforeConfig=nodes.findById(nodeId).orElseThrow().getConnectionConfig();
            try {
                boolean reused=existingCoverReuse.apply(asset.getId(),image.getContentHash(),image.getFileSize(),
                    ()->jdbc.update("UPDATE storage_nodes SET connection_config=?::jsonb WHERE id=?","{\"testLocatorRevision\":2}",image.getStorageNode().getId()),
                    ignored->fail("Changed storage locator was reused"));
            assertThat(reused).isFalse();assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).hasSize(1);
            assertThat(Files.readAllBytes(Path.of(image.getRelativePath()))).isEqualTo(source.bytes.get());
            } finally {jdbc.update("UPDATE storage_nodes SET connection_config=?::jsonb WHERE id=?",beforeConfig,nodeId);}
        }
    }

    @Test void coverDedupContentReservationRejectsConcurrentNewNamesWithoutWriting() throws Exception {
        var body=save(input("第一章\n并发封面保存保护"));
        try(var source=new DedupCoverSource()) {
            var acquired=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
            String hash=DigestUtil.computeContentHash(Files.write(ROOT.resolve(UUID.randomUUID()+".png"),source.bytes.get()));
            var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
            var holding=pool.submit(()->backgroundTargets.runCoverContent(asset.getId(),hash,()->{
                acquired.countDown();try {if(!release.await(15,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("验收互斥未释放");}
                catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
            }));
            try {
                assertThat(acquired.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(()->adoptDedupCover(asset.getId(),body,source,"并发不得新增"))
                        .isInstanceOf(IllegalStateException.class).hasMessageContaining("正在发布");
                assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).isEmpty();
            } finally {release.countDown();holding.get(10,java.util.concurrent.TimeUnit.SECONDS);pool.shutdownNow();}
            adoptDedupCover(asset.getId(),body,source,"释放后正常采用");adoptDedupCover(asset.getId(),body,source,"重复后只留一份");
            assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).hasSize(1);
        }
    }

    @Test void metadataAdoptionCoverIsManagedAndDownloadFailureLeavesMetadataUnchanged() throws Exception {
        var version=save(input("第一章\n采用图片"));
        var output=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8,12,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",output);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/cover",exchange->{var bytes=output.toByteArray();exchange.sendResponseHeaders(200,bytes.length);try(var stream=exchange.getResponseBody()){stream.write(bytes);}});
        server.createContext("/failure",exchange->{exchange.sendResponseHeaders(500,-1);exchange.close();});server.start();
        try {
            var result=adopted("图片已采用");result.getAssetDraft().setCoverUrlDirect("http://127.0.0.1:"+server.getAddress().getPort()+"/cover?token=adoption-secret-fixture");
            metadataAdoption.adopt(asset.getId(),version,versions.findById(version).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.SUPPLEMENT,null,result);
            var updated=versions.findById(version).orElseThrow();assertThat(updated.getCoverAttachmentId()).isNotNull();
            var image=attachments.findById(updated.getCoverAttachmentId()).orElseThrow();
            assertThat(Files.readAllBytes(Path.of(image.getRelativePath()))).isEqualTo(output.toByteArray());
            assertThat(image.getRelativePath()).doesNotContain("token","adoption-secret-fixture");
            var rejected=adopted("失败不能修改");rejected.getAssetDraft().setCoverUrlDirect("http://127.0.0.1:"+server.getAddress().getPort()+"/failure");
            assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),version,updated.getRowVersion(),BookMetadataAdoptionService.Mode.CORRECT,null,rejected)).isInstanceOf(RuntimeException.class);
            assertThat(versions.findById(version).orElseThrow().getTitleOverride()).isEqualTo("图片已采用");
            assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isEqualTo(image.getId());
        } finally { server.stop(0); }
    }

    @Test void metadataAdoptionCorrectionMovesOnlyThisEditionToKnownWork() throws Exception {
        var incoming=save(input("第一章\n待纠错的独立版本正文"));
        var target=assets.saveAndFlush(Asset.builder().title("已知作品").mediaType("BOOK").build());
        var source=input("第一章\n已知作品的原有版本");
        var candidate=adopted("纠正后的版本资料");
        var existing=service.store(target.getId(),source.file(),source.doc(),source.catalog(),ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("已有正确版本",Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source",candidate.getSource(),"identifier",candidate.getExternalId())),Confidence.HIGH))));
        var result=metadataAdoption.adopt(asset.getId(),incoming,versions.findById(incoming).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.CORRECT,null,candidate);
        assertThat(result.assetId()).isEqualTo(target.getId());assertThat(result.sourceDeleted()).isTrue();
        assertThat(assets.existsById(asset.getId())).isFalse();
        assertThat(versions.findById(existing).orElseThrow().getTitleOverride()).isEqualTo("已有正确版本");
        assertThat(versions.findById(incoming).orElseThrow().getTitleOverride()).isEqualTo("已有正确版本");
        assertThat(service.load(target.getId(),incoming).document().content()).contains("待纠错的独立版本正文");
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(target.getId())).hasSize(2);
    }

    @Test void metadataAdoptionThenFormatDownloadUsesNewMetadataWithoutSourceOrScraping() throws Exception {
        var original=input("第一章\n正文在正式资源中即可转换");var version=save(original);
        Files.delete(Path.of(original.file().getLocalPath()));
        metadataAdoption.adopt(asset.getId(),version,versions.findById(version).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.SUPPLEMENT,null,adopted("采用后实际EPUB书名"));
        String base="/api/assets/"+asset.getId()+"/content-versions/"+version+"/formats/EPUB";
        var run=prepareFormatDownload(base);awaitConversion(run);
        var converted=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        try(var zip=new java.util.zip.ZipFile(converted.getRemotePath())) {
            assertThat(new String(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).contains("采用后实际EPUB书名","采用作者");
        }
        var bytes=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base+"/download"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(bytes).isEqualTo(Files.readAllBytes(Path.of(converted.getRemotePath())));
    }

    @Test void metadataAdoptionLateCoverCannotOverwriteNewerEditAndFailedFileIsCleanupOwned() throws Exception {
        var version=save(input("第一章\n并发采用"));long revision=versions.findById(version).orElseThrow().getRowVersion();
        var output=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(4,6,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",output);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/cover",exchange->{
            jdbc.update("UPDATE book_work_metadata SET title=?,row_version=row_version+1 WHERE asset_id=?","下载期间人工修改",asset.getId());
            var bytes=output.toByteArray();exchange.sendResponseHeaders(200,bytes.length);try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });server.start();
        try {
            var candidate=adopted("过期资料不能覆盖");candidate.getAssetDraft().setCoverUrlDirect("http://127.0.0.1:"+server.getAddress().getPort()+"/cover");
            assertThatThrownBy(()->metadataAdoption.adopt(asset.getId(),version,revision,BookMetadataAdoptionService.Mode.CORRECT,null,candidate)).isInstanceOf(BookMetadataAdoptionService.Conflict.class);
            assertThat(versions.findById(version).orElseThrow().getTitleOverride()).isEqualTo("下载期间人工修改");
            assertThat(attachments.findByAssetId(asset.getId())).isEmpty();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE publication_owner_asset_id=? AND status='PENDING' AND file_path LIKE '%adopted-cover-%'",Integer.class,asset.getId())).isEqualTo(1);
        } finally {server.stop(0);}
    }

    @Test void metadataAdoptionHttpWorksWithoutTaskAndRejectsStaleRevision() throws Exception {
        var version=save(input("第一章\n普通作品无需Task"));var candidate=adopted("API已采用");
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        String url="/api/assets/"+asset.getId()+"/content-versions/"+version+"/metadata-adoption";
        var request=new com.unifiedmedia.cms.controller.BookMetadataAdoptionController.Request(versions.findById(version).orElseThrow().getRowVersion(),BookMetadataAdoptionService.Mode.SUPPLEMENT,null,candidate);
        String json=mapper.writeValueAsString(request);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url).contentType("application/json").content(json))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.versionId").value(version.toString()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url).contentType("application/json").content(json))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        assertThat(versions.findById(version).orElseThrow().getTitleOverride()).isEqualTo("API已采用");
    }

    @Test void changedInputRetryStartsFreshAndRetiresOnlyOldInputDecisions() throws Exception {
        var original=input("第一章\n原来那本书的正文");var task=taskForAsset();
        task.setFilePath(original.file().getRemotePath());tasks.saveAndFlush(task);
        var oldVersion=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),original.file(),original.doc(),original.catalog(),
                ResolvedMetadata.of(Map.of("title",FieldValue.of("旧书人工资料",Confidence.HIGH))));
        sourceDecisions.saveAndFlush(PipelineSourceArbitration.builder().taskId(task.getId()).runId(task.getRunId())
                .sourceId("jjwxc").status("RESOLVED").build());
        metadataDecisions.saveAndFlush(PipelineMetadataDecision.builder().taskId(task.getId()).runId(task.getRunId())
                .status("WAIVED").missingFieldsJson("[\"title\"]").build());
        jdbc.update("UPDATE pipeline_tasks SET source_arbitration_mode='SKIP_ALL',ai_requested=true WHERE id=?",task.getId());
        Files.writeString(Path.of(original.file().getLocalPath()),"第一章\n同一路径现在是完全不同的书");
        original.file().setContentHash(DigestUtil.computeContentHash(Path.of(original.file().getLocalPath())));
        var fresh=prepareFixedFixture(task,original.file());
        assertThat(fresh.assetId()).isNotEqualTo(asset.getId());assertThat(fresh.versionId()).isNull();
        assertThat(tasks.findById(task.getId()).orElseThrow().getWorkingMetadata()).isNotEmpty();
        assertThat(fresh.asset().getTitle()).isNotEqualTo("旧书人工资料");
        assertThat(versions.findById(oldVersion).orElseThrow().getTitleOverride()).isEqualTo("旧书人工资料");
        assertThat(service.load(asset.getId(),oldVersion).document().content()).isEqualTo(original.doc().content());
        assertThat(sourceDecisions.findByTaskIdOrderByCreatedAtAsc(task.getId())).isEmpty();
        assertThat(metadataDecisions.findByTaskId(task.getId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_source_arbitrations WHERE task_id=? AND input_retired",Integer.class,task.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_metadata_decisions WHERE task_id=? AND input_retired",Integer.class,task.getId())).isEqualTo(1);
        var current=tasks.findById(task.getId()).orElseThrow();
        assertThat(current.getInputHistory()).hasSize(1);
        assertThat(current.getInputHistory().get(0)).containsEntry("assetId",asset.getId().toString());
        assertThat(current.getSourceArbitrationMode()).isEqualTo("NONE");assertThat(current.getAiRequested()).isFalse();
        sourceDecisions.saveAndFlush(PipelineSourceArbitration.builder().taskId(task.getId()).runId(task.getRunId())
                .sourceId("jjwxc").status("PENDING").build());
        assertThat(sourceDecisions.findByTaskIdOrderByCreatedAtAsc(task.getId())).hasSize(1);
        var repeated=prepareFixedFixture(task,original.file());
        assertThat(repeated.assetId()).isEqualTo(fresh.assetId());
        assertThat(tasks.findById(task.getId()).orElseThrow().getInputHistory()).hasSize(1);
    }

    @Test void unchangedInputRetryKeepsManualEditionAndDecisionEvidence() throws Exception {
        var original=input("第一章\n内容完全未变");var task=taskForAsset();
        task.setFilePath(original.file().getRemotePath());tasks.saveAndFlush(task);
        var version=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),original.file(),original.doc(),original.catalog(),
                ResolvedMetadata.of(Map.of("title",FieldValue.of("保持人工书名",Confidence.HIGH))));
        sourceDecisions.saveAndFlush(PipelineSourceArbitration.builder().taskId(task.getId()).runId(task.getRunId())
                .sourceId("jjwxc").status("RESOLVED").build());
        var context=prepareFixedFixture(task,original.file());
        assertThat(context.assetId()).isEqualTo(asset.getId());assertThat(context.versionId()).isEqualTo(version);
        assertThat(context.asset().getTitle()).isEqualTo("保持人工书名");
        assertThat(sourceDecisions.findByTaskIdOrderByCreatedAtAsc(task.getId())).hasSize(1);
        assertThat(tasks.findById(task.getId()).orElseThrow().getInputHistory()).isNull();
    }

    @Test void changedInputIdentifiedAsSameWorkKeepsBothIndependentVersions() throws Exception {
        var original=input("第一章\n同一本书的旧内容");var task=taskForAsset();
        task.setFilePath(original.file().getRemotePath());tasks.saveAndFlush(task);
        var identity=FieldValue.of(List.of(Map.of("source","jjwxc","identifier","fixture-same-work")),Confidence.HIGH);
        var oldVersion=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),original.file(),original.doc(),original.catalog(),
                ResolvedMetadata.of(Map.of("title",FieldValue.of("旧版本人工名称",Confidence.HIGH),"externalIds",identity)));
        String changedText="第一章\n重新识别后确定为同一作品的新内容";
        Files.writeString(Path.of(original.file().getLocalPath()),changedText);
        original.file().setContentHash(DigestUtil.computeContentHash(Path.of(original.file().getLocalPath())));
        var context=prepareFixedFixture(task,original.file());
        assertThat(context.assetId()).isNotEqualTo(asset.getId()); // no pre-identification binding
        var doc=BookDocument.utf8(MediaFormat.TXT,"book.txt",changedText);
        var chapters=ChapterCatalog.of(doc.contentHash(),List.of(new ChapterInfo("第一章",1,0,null)),false);
        var saved=fixedContentSave.execute(new com.unifiedmedia.cms.product.BookContentSaveStage.Input(
                task.getId(),task.getRunId(),context.assetId(),original.file(),doc,chapters,
                ResolvedMetadata.of(Map.of("title",FieldValue.of("本次识别名称",Confidence.HIGH),"externalIds",identity))),()->{});
        assertThat(saved.assetId()).isEqualTo(asset.getId());
        assertThat(saved.versionId()).isNotEqualTo(oldVersion);
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(2);
        assertThat(service.load(asset.getId(),oldVersion).document().content()).isEqualTo(original.doc().content());
        assertThat(versions.findById(oldVersion).orElseThrow().getTitleOverride()).isEqualTo("旧版本人工名称");
        assertThat(service.load(asset.getId(),saved.versionId()).document().content()).isEqualTo(changedText);
        assertThat(saved.registered().asset().getTitle()).isEqualTo("旧版本人工名称");
        assertThat(service.load(asset.getId(),saved.versionId()).metadata().fields().get("title").value())
                .isEqualTo("旧版本人工名称");
    }

    @Test void changedInputResumeDiscardsOldResolvedSourceAndPrivateDraft() throws Exception {
        var original=input("第一章\n待裁决时的内容");var task=taskForAsset();
        task.setInputContentHash(original.file().getContentHash());task.setFilePath(original.file().getRemotePath());tasks.saveAndFlush(task);
        var run=runs.findById(task.getRunId()).orElseThrow();var job=jobs.findById(task.getJobId()).orElseThrow();
        run.setJobConfigsSnapshot(Map.of(PipelineKeys.METADATA_PERSISTENCE_SCOPE,"TASK"));runs.saveAndFlush(run);
        var previous=prepareFixedFixture(task,original.file());
        previous.asset().setTitleDirect("只适用于旧输入的人工标题");
        fixedTaskDrafts.commit(previous);
        sourceDecisions.saveAndFlush(PipelineSourceArbitration.builder().taskId(task.getId()).runId(task.getRunId())
                .sourceId("jjwxc").status("RESOLVED").build());
        Files.writeString(Path.of(original.file().getLocalPath()),"第一章\n新的作品内容");
        original.file().setContentHash(DigestUtil.computeContentHash(Path.of(original.file().getLocalPath())));
        var refreshed=prepareFixedFixture(task,original.file());
        assertThat(refreshed).isNotSameAs(previous);
        assertThat(refreshed.assetId()).isNotEqualTo(asset.getId());
        assertThat(refreshed.asset().getTitle()).isNotEqualTo("只适用于旧输入的人工标题");
        assertThat(tasks.findById(task.getId()).orElseThrow().getInputContentHash()).isEqualTo(original.file().getContentHash());
        assertThat(sourceDecisions.findByTaskIdOrderByCreatedAtAsc(task.getId())).isEmpty();
        var history=tasks.findById(task.getId()).orElseThrow().getInputHistory();
        assertThat(history).hasSize(1);assertThat(history.get(0)).containsKey("workingMetadata");
    }

    @Test void changedInputCanBeReadBeforeRestoringADeletedOldEdition() throws Exception {
        var original=input("第一章\n已删除版本的旧输入");var task=taskForAsset();
        task.setFilePath(original.file().getRemotePath());tasks.saveAndFlush(task);
        var old=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),original.file(),original.doc(),original.catalog(),ResolvedMetadata.of(Map.of()));
        var other=save(input("第一章\n仍存在的另一版本"));service.select(asset.getId(),other);
        jdbc.update("UPDATE pipeline_tasks SET status='SUCCESS' WHERE id=?",task.getId());
        jdbc.update("UPDATE pipeline_runs SET status='SUCCESS' WHERE id=?",task.getRunId());
        service.removeVersion(asset.getId(),old);
        var run=runs.findById(task.getRunId()).orElseThrow();var job=jobs.findById(task.getJobId()).orElseThrow();
        Files.writeString(Path.of(original.file().getLocalPath()),"第一章\n新的书应当正常识别");
        original.file().setContentHash(DigestUtil.computeContentHash(Path.of(original.file().getLocalPath())));
        jdbc.update("UPDATE pipeline_runs SET status='RUNNING' WHERE id=?",task.getRunId());
        jdbc.update("UPDATE pipeline_tasks SET status='RUNNING' WHERE id=?",task.getId());
        var fresh=prepareFixedFixture(task,original.file());
        assertThat(fresh.versionId()).isNull();
        assertThat(fresh.assetId()).isNotEqualTo(asset.getId());
        assertThat(tasks.findById(task.getId()).orElseThrow().getInputHistory()).hasSize(1);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(1);
    }

    @Test void changedInputCannotBypassReidentificationAtBodySaveBoundary() throws Exception {
        var original=input("第一章\n旧书");var task=taskForAsset();
        var version=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),original.file(),original.doc(),original.catalog(),ResolvedMetadata.of(Map.of()));
        var changed=input("第一章\n不能凭旧绑定写入的新书");
        assertThatThrownBy(()->service.storeForTask(task.getId(),task.getRunId(),asset.getId(),changed.file(),changed.doc(),changed.catalog(),ResolvedMetadata.of(Map.of())))
                .hasMessage("来源内容已变化，需要按新输入重新识别后登记");
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).extracting(AssetContentVersion::getId).containsExactly(version);
    }

    @Test void formalContentConversionDoesNotRetargetFromSourceHash() throws Exception {
        var original=input("第一章\n转换必须使用正式正文");var task=taskForAsset();
        task.setFilePath(original.file().getRemotePath());tasks.saveAndFlush(task);
        var version=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),original.file(),original.doc(),original.catalog(),ResolvedMetadata.of(Map.of()));
        Files.writeString(Path.of(original.file().getLocalPath()),"第一章\n原件已变成别的书");
        String base="/api/assets/"+asset.getId()+"/content-versions/"+version+"/formats/EPUB";
        var conversion=prepareFormatDownload(base);awaitConversion(conversion);
        var converted=files.findByAssetId(asset.getId()).stream()
                .filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        try(var zip=new java.util.zip.ZipFile(converted.getRemotePath())) {
            String content=zip.stream().filter(e->e.getName().endsWith(".xhtml"))
                    .map(e->{try{return new String(zip.getInputStream(e).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}
                        catch(java.io.IOException error){throw new java.io.UncheckedIOException(error);}})
                    .collect(java.util.stream.Collectors.joining());
            assertThat(content).contains("转换必须使用正式正文").doesNotContain("原件已变成别的书");
        }
        assertThat(service.load(asset.getId(),version).document().content()).isEqualTo(original.doc().content());
    }

    @Test void previousInputFormsCannotApplySkipOrWaiveCurrentDecisions() {
        var task=taskForAsset();task.setStatus("PENDING_ARBITRATION");
        task.setInputHistory(List.of(Map.of("inputHash","a".repeat(64))));tasks.saveAndFlush(task);
        var row=sourceDecisions.saveAndFlush(PipelineSourceArbitration.builder().taskId(task.getId()).runId(task.getRunId())
                .sourceId("jjwxc").status("PENDING").build());
        assertThatThrownBy(()->sourceCommands.skipCurrentSource(task.getId(),"jjwxc"))
                .hasMessage("本次输入或待处理事项已变化，请刷新后重新确认");
        assertThatThrownBy(()->sourceCommands.skipAllSources(task.getId(),UUID.randomUUID()))
                .hasMessage("本次输入或待处理事项已变化，请刷新后重新确认");
        assertThatThrownBy(()->sourceCommands.applySourceSelection(new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(
                task.getId(),null,"jjwxc",null,null,UUID.randomUUID())))
                .hasMessage("本次输入或待处理事项已变化，请刷新后重新确认");
        assertThat(sourceDecisions.findById(row.getId()).orElseThrow().getStatus()).isEqualTo("PENDING");
        sourceCommands.applySourceSelection(new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(
                task.getId(),null,"jjwxc",null,null,row.getId()));
        assertThat(sourceDecisions.findById(row.getId()).orElseThrow().getStatus()).isEqualTo("RESOLVED");
        var decision=metadataDecisions.saveAndFlush(PipelineMetadataDecision.builder().taskId(task.getId()).runId(task.getRunId())
                .status("PENDING").missingFieldsJson("[\"title\"]").build());
        assertThatThrownBy(()->metadataCommands.waiveFields(task.getId()))
                .hasMessage("本次输入或待处理事项已变化，请刷新后重新确认");
        assertThatThrownBy(()->metadataCommands.supplyFields(new com.unifiedmedia.cms.service.MetadataDecisionCommandService.SupplyCommand(
                task.getId(),Map.of("title","旧表单内容"),UUID.randomUUID())))
                .hasMessage("本次输入或待处理事项已变化，请刷新后重新确认");
        metadataCommands.waiveFields(task.getId(),decision.getId());
        assertThat(metadataDecisions.findById(decision.getId()).orElseThrow().getStatus()).isEqualTo("WAIVED");
        var image=imageDecisions.saveAndFlush(PipelineAssetDecision.builder().taskId(task.getId()).runId(task.getRunId())
                .decisionId("same-cover-slot").slotKey("cover").roleName("COVER").roleKind(PipelineAssetDecision.RoleKind.STANDARD)
                .slotCardinality(PipelineAssetDecision.SlotCardinality.OPTIONAL_ONE)
                .status(PipelineAssetDecision.DecisionStatus.PENDING).requiredSlot(false).build());
        for(UUID stale:Arrays.asList(null,UUID.randomUUID())) {
            assertThatThrownBy(()->imageDecisionService.resolveBatch(task.getId(),List.of(
                    new com.unifiedmedia.cms.service.AssetDecisionService.ResolveRequest(image.getDecisionId(),List.of(),true,stale))))
                    .isInstanceOf(com.unifiedmedia.cms.service.AssetDecisionService.DecisionConflictException.class)
                    .hasMessage("本次输入或待处理事项已变化，请刷新后重新确认");
        }
        assertThat(imageDecisions.findById(image.getId()).orElseThrow().getStatus()).isEqualTo(PipelineAssetDecision.DecisionStatus.PENDING);
    }

    @Test void versionRemovalAndCorrectionRejectInFlightImagePublicationAndFinishedReceiptsDoNotKeepEmptyWork() throws Exception {
        var first=save(input("第一章\n正在发布图片的版本"));
        var second=save(input("第一章\n保留的版本"));service.select(asset.getId(),second);
        var staged=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO trash_files(id,storage_node_id,file_path,source,status,expected_content_hash,publication_owner_asset_id,publication_owner_version_id)
                VALUES(?,?,?,'MANAGED_ARTIFACT','STAGED',?,?,?)
                """,staged,sourceNode.getId(),ROOT.resolve("inflight-image.jpg").toString(),"a".repeat(64),asset.getId(),first);
        assertThatThrownBy(()->service.removeVersion(asset.getId(),first)).hasMessage("版本资源仍在发布，请完成或恢复发布后再操作");
        var target=assets.saveAndFlush(Asset.builder().title("已有目标").mediaType("BOOK").build());
        assertThatThrownBy(()->corrections.moveToExistingWork(asset.getId(),first,target.getId(),versions.findById(first).orElseThrow().getRowVersion()))
                .hasMessage("版本资源仍在发布，请完成或恢复发布后再操作");
        assertThat(versions.findById(first).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        jdbc.update("UPDATE trash_files SET status='RETAINED' WHERE id=?",staged);
        service.removeVersion(asset.getId(),first);
        var result=corrections.moveToExistingWork(asset.getId(),second,target.getId(),versions.findById(second).orElseThrow().getRowVersion());
        assertThat(result.sourceDeleted()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE id=?",Integer.class,staged)).isEqualTo(1);
        assertThat(versions.findById(second).orElseThrow().getAssetId()).isEqualTo(target.getId());
    }

    @Test void emptyFieldLocksSurviveTaskRegistrationWithoutInventingValues() throws Exception {
        var task=taskForAsset();
        var update=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();update.setTaskId(task.getId());
        update.setLockedFields("[\"isbn\",\"translator\"]");update.setIsbn("");update.setTranslator("");
        assetService.updateAssetFull(asset.getId(),update);
        var input=input("第一章\n锁空值也不能丢保护");
        var version=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),input.file(),input.doc(),input.catalog(),ResolvedMetadata.of(Map.of()));
        assertThat(versions.findById(version).orElseThrow().getLockedFields()).contains("isbn","translator");
        assertThat(versions.findById(version).orElseThrow().getIsbn()).isNull();
        assertThat(versions.findById(version).orElseThrow().getTranslator()).isNull();
    }

    @Test void manualCoverPriorityBlocksAutomaticWritesButExplicitManualPlanCanReplaceIt() throws Exception {
        var version=save(input("第一章\n人工封面优先"));var chosen=cover(artifact(".jpg"));
        new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(assets.lockContentOwner(asset.getId()).orElseThrow(),version,chosen.getId()));
        var bytes=artifact(".jpg");Files.writeString(bytes,"new-manual-candidate-bytes");
        String target="manual-priority-"+UUID.randomUUID()+".jpg";
        var command=VfsSaveCommand.fromSandbox(bytes.toFile(),MediaCategory.BOOK,AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,"cover.jpg").withTargetRelativePath(target);
        var automatic=executePublication(publicationOwner(version),List.of(command));
        assertThat(automatic.hasFailures()).isFalse();assertThat(automatic.successRoles()).isEmpty();
        assertThat(Files.exists(ROOT.resolve(target))).isFalse();
        assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isEqualTo(chosen.getId());
        // This test bypasses only the planner; its explicit authorization mirrors
        // MANUAL_ARBITRATION, whose generation is separately verified by planner tests.
        var manual=new PublicationOwner(asset.getId(),version,null,null,Set.of(target));
        assertThat(executePublication(manual,List.of(command)).hasFailures()).isFalse();
        assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isNotEqualTo(chosen.getId());
        assertThat(Files.readAllBytes(ROOT.resolve(target))).isEqualTo(Files.readAllBytes(bytes));
        assertThat(Files.exists(Path.of(chosen.getRelativePath()))).isTrue();
    }

    @Test void coverLockAddedDuringPhysicalPublicationIsRecheckedAndOnlyNewBytesAreReclaimable() throws Exception {
        var version=save(input("第一章\n图片落盘期间的人工锁"));var human=cover(artifact(".jpg"));
        var source=artifact(".jpg");Files.writeString(source,"automatic-new-image");
        var target=ROOT.resolve("late-lock-"+UUID.randomUUID()+".jpg");
        var command=VfsSaveCommand.fromSandbox(source.toFile(),MediaCategory.BOOK,AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,"cover.jpg")
                .withTargetRelativePath(target.getFileName().toString());
        var once=new java.util.concurrent.atomic.AtomicBoolean();
        org.mockito.Mockito.doAnswer(call->{
            Object result=call.callRealMethod();
            if(target.toString().equals(call.getArgument(2)) && once.compareAndSet(false,true))
                new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(assets.lockContentOwner(asset.getId()).orElseThrow(),version,human.getId()));
            return result;
        }).when(localAdapter).uploadFromSandbox(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString());
        try {
            var result=executePublication(publicationOwner(version),List.of(command));
            assertThat(once.get()).isTrue();assertThat(result.hasFailures()).isFalse();
            assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isEqualTo(human.getId());
            assertThat(attachments.findByAssetId(asset.getId())).hasSize(1);
            assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,artifactJournal(target))).isEqualTo("PENDING");
            assertThat(resourceCleanup.reclaim(artifactJournal(target))).isTrue();assertThat(Files.exists(target)).isFalse();
            assertThat(Files.exists(Path.of(human.getRelativePath()))).isTrue();
        } finally { org.mockito.Mockito.reset(localAdapter); }
    }

    @Test void productTaskStagingIsIndependentEvenBeforeFirstEditionRegistration() throws Exception {
        var first=taskForAsset();var second=taskForAsset();
        var firstRun=runs.findById(first.getRunId()).orElseThrow();var secondRun=runs.findById(second.getRunId()).orElseThrow();
        firstRun.setJobConfigsSnapshot(Map.of(PipelineKeys.METADATA_PERSISTENCE_SCOPE,"TASK"));
        secondRun.setJobConfigsSnapshot(Map.of(PipelineKeys.METADATA_PERSISTENCE_SCOPE,"TASK"));
        runs.saveAndFlush(firstRun);runs.saveAndFlush(secondRun);
        var a=readTaskDraft(first);
        a.asset().setTitleDirect("任务甲自己的名称");a.book().setPublisherDirect("任务甲自己的出版社");
        commitTaskDraft(first,a);
        var b=readTaskDraft(second);
        assertThat(b.asset().getTitle()).isEqualTo("fixture-body");
        assertThat(b.book().getPublisher()).isNull();
        b.asset().setTitleDirect("任务乙自己的名称");b.book().setPublisherDirect("任务乙自己的出版社");
        commitTaskDraft(second,b);
        var metadataA=com.unifiedmedia.cms.product.BookMetadataResolution.resolve(List.of(),a.asset(),a.book(),List.of(),false).metadata();
        var metadataB=com.unifiedmedia.cms.product.BookMetadataResolution.resolve(List.of(),b.asset(),b.book(),List.of(),false).metadata();
        var inputA=input("第一章\n两个任务在第一份版本出现前都已运行甲");
        var inputB=input("第一章\n两个任务在第一份版本出现前都已运行乙");
        var versionA=service.storeForTask(first.getId(),first.getRunId(),asset.getId(),inputA.file(),inputA.doc(),inputA.catalog(),metadataA);
        assertThat(commitTaskDraft(second,b).asset().getTitle()).isEqualTo("任务乙自己的名称");
        var versionB=service.storeForTask(second.getId(),second.getRunId(),asset.getId(),inputB.file(),inputB.doc(),inputB.catalog(),metadataB);
        assertThat(versions.findById(versionA).orElseThrow().getTitleOverride()).isEqualTo("任务甲自己的名称");
        // Once both inputs are explicitly registered to the same book, its established data wins.
        assertThat(versions.findById(versionB).orElseThrow().getPublisher()).isEqualTo("任务甲自己的出版社");
        assertThat(service.load(asset.getId(),versionB).document()).isEqualTo(inputB.doc());
        assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
        assertThat(details.findByAssetId(asset.getId())).isEmpty();
    }

    @Test void taskDetailAndEditorStayOnBoundVersionAcrossSelectionChangeAndDeletion() throws Exception {
        var task=taskForAsset();var input=input("第一章\n任务详情必须绑定版本");
        var first=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),input.file(),input.doc(),input.catalog(),
                ResolvedMetadata.of(Map.of("title",FieldValue.of("任务版本名称",Confidence.HIGH))));
        var second=save(input("第一章\n当前展示的别的版本"),Map.of("title",FieldValue.of("当前选用名称",Confidence.HIGH)));
        service.select(asset.getId(),second);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/{id}/detail",asset.getId()).param("contentVersionId",first.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.asset.title").value("任务版本名称"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.contentVersionId").value(first.toString()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/pipeline/tasks/{id}/detail",task.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.asset.title").value("任务版本名称"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.contentVersionId").value(first.toString()));
        long revision=versions.findById(first).orElseThrow().getRowVersion();
        String edit=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("taskId",task.getId(),"contentVersionId",first,
                "expectedRowVersion",revision,"title","人工改任务对应版本","originalTitle","Original edition"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(edit))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(versions.findById(second).orElseThrow().getTitleOverride()).isEqualTo("人工改任务对应版本");
        assertThat(versions.findById(first).orElseThrow().getOriginalTitle()).isEqualTo("Original edition");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(edit))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        jdbc.update("UPDATE pipeline_tasks SET status='SUCCESS' WHERE id=?",task.getId());
        service.removeVersion(asset.getId(),first);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/pipeline/tasks/{id}/detail",task.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.task.status").value("SUCCESS"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.contentVersionUnavailable").value(true))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.asset").doesNotExist());
    }

    @Test void ordinaryEditorTargetsTaskStagingBeforeRegistrationAndCannotRetargetAfterwards() throws Exception {
        var existing=save(input("第一章\n已有版本不受新输入编辑影响"),Map.of("title",FieldValue.of("已有版本",Confidence.HIGH)));
        var task=taskForAsset();
        String editor=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                "taskId",task.getId(),"title","新输入人工名称","originalTitle","Original new input",
                "publisher","新输入出版社","creators",List.of(Map.of("name","新输入作者","role","AUTHOR"),Map.of("name","新译者","role","TRANSLATOR")),
                "externalIds",List.of(Map.of("source","isbn13","identifier","staging-fixture-isbn")),
                "tagNames",List.of("暂存标签"),"categoryNames",List.of("暂存分类"),"lockedFields","[\"title\",\"originalTitle\"]"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(editor))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/pipeline/tasks/{id}/detail",task.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.asset.title").value("新输入人工名称"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.asset.originalTitle").value("Original new input"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.bookDetail.publisher").value("新输入出版社"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.contentVersionPending").value(true));
        assertThat(versions.findById(existing).orElseThrow().getTitleOverride()).isEqualTo("已有版本");
        var draft=readTaskDraft(task);
        var metadata=com.unifiedmedia.cms.product.BookMetadataResolution.resolve(List.of(),draft.asset(),draft.book(),List.of(),false).metadata();
        var incoming=input("第一章\n编辑后的输入正式形成版本");
        var id=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),incoming.file(),incoming.doc(),incoming.catalog(),metadata);
        // This fixture explicitly adopts the existing book, rather than creating a new publication.
        assertThat(versions.findById(id).orElseThrow().getTitleOverride()).isEqualTo("已有版本");
        assertThat(versions.findById(id).orElseThrow().getOriginalTitle()).isNull();
        assertThat(versions.findById(id).orElseThrow().getTranslator()).isNull();
        assertThat(versions.findById(id).orElseThrow().getIsbn()).isNull();
        assertThat(service.load(asset.getId(),id).document()).isEqualTo(incoming.doc());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(editor))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(existing);
    }

    @Test void fixedInformationReadsBindsAndSavesContentWithoutGraphExecution() throws Exception {
        var task=taskForAsset();
        var path=Files.createTempFile(ROOT,"fixed-information-",".txt");
        String text="第一章 开始\n固定流程直接读取、提取、保存。";
        Files.writeString(path,text);
        var run=runs.findById(task.getRunId()).orElseThrow();
        run.setInputStorageNodeIdSnapshot(sourceNode.getId());runs.saveAndFlush(run);
        var source=VfsFile.builder().remotePath(task.getFilePath()).localPath(path.toString())
                .storageNodeId(sourceNode.getId()).fileName("直接整理测试.txt").format(MediaFormat.TXT).build();
        var frozen=fixedInformationConfiguration.freeze(MediaFormat.TXT,false);
        // Persist/read the plan, then change today's defaults. Execution must still use its own snapshot.
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        frozen=json.readValue(json.writeValueAsString(frozen),com.unifiedmedia.cms.product.BookInformationConfiguration.Plan.class);
        nodeDefaults.save("text-reader","TxtDocumentReaderNode",Map.of("maxDocumentBytes",1));
        com.unifiedmedia.cms.product.BookTaskInformationStage.Result result;
        try { result=fixedTaskInformation.execute(task.getRunId(),task.getId(),frozen,source,null,null,()->{}); }
        finally { nodeDefaults.save("text-reader","TxtDocumentReaderNode",Map.of()); }
        assertThat(result.drafts().inputHash()).isEqualTo(source.getContentHash());
        assertThat(tasks.findById(task.getId()).orElseThrow().getInputContentHash()).isEqualTo(source.getContentHash());
        assertThat(result.drafts().asset().getTitle()).isEqualTo("直接整理测试");
        assertThat(result.information().chapters().chapters()).hasSize(1);
        var saved=fixedContentSave.execute(new com.unifiedmedia.cms.product.BookContentSaveStage.Input(
                task.getId(),task.getRunId(),result.drafts().assetId(),source,result.information().file().document(),
                result.information().chapters(),ResolvedMetadata.of(result.information().identity().fields())),()->{});
        assertThat(tasks.findById(task.getId()).orElseThrow().getContentVersionId()).isEqualTo(saved.versionId());
        assertThat(service.load(saved.assetId(),saved.versionId()).document().content()).isEqualTo(text);
        assertThat(Files.readString(path)).isEqualTo(text);
    }

    @Test void fixedInformationMetadataRecoveryAndContentSaveShareTaskDraftWithoutGraph() throws Exception {
        var task=taskForAsset();
        var path=Files.createTempFile(ROOT,"fixed-metadata-chain-",".txt");
        Files.writeString(path,"第一章 起点\n无节点整理链路测试正文。");
        var run=runs.findById(task.getRunId()).orElseThrow();
        run.setInputStorageNodeIdSnapshot(sourceNode.getId());runs.saveAndFlush(run);
        var source=VfsFile.builder().remotePath(task.getFilePath()).localPath(path.toString())
                .storageNodeId(sourceNode.getId()).fileName("文件标题.txt").format(MediaFormat.TXT).build();
        var information=fixedTaskInformation.execute(task.getRunId(),task.getId(),
                fixedInformationConfiguration.freeze(MediaFormat.TXT,false),source,null,null,()->{});
        var manager=org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.Pf4jPluginManager.class);
        var provider=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(manager.captureBookMetadata()).thenReturn(Map.of("fixture",
                new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("fixture","1",provider)));
        org.mockito.Mockito.when(provider.lookup(org.mockito.ArgumentMatchers.any())).thenReturn(
                new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                        com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND,
                        Map.of("title",FieldValue.of("资料书名",Confidence.HIGH),"author",FieldValue.of("资料作者",Confidence.HIGH)),
                        null,true,List.of(),null));
        var lookup=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(List.of(
                new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(
                        new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("fixture","fixture","1"),
                        information.drafts().asset().getTitle(),null,null,null,8,Map.of())));
        var metadata=new com.unifiedmedia.cms.product.BookTaskMetadataStage(
                new com.unifiedmedia.cms.product.BookMetadataRecovery(new com.unifiedmedia.cms.product.BookMetadataStage(manager),
                        fixedCheckpoints,com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),
                        reference->{throw new AssertionError("anonymous source");}),fixedTaskDrafts);
        var first=metadata.execute(information.drafts(),lookup,List.of("title","author"),false,()->{});
        var reloaded=fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source);
        assertThat(reloaded.asset().getTitle()).isEqualTo("资料书名");
        assertThat(reloaded.asset().getAuthor()).isEqualTo("资料作者");
        var resumed=metadata.execute(reloaded,lookup,List.of("title","author"),false,()->{});
        assertThat(resumed.resolution().metadata().fields()).isEqualTo(first.resolution().metadata().fields());
        assertThat(resumed.resolution().missing()).isEqualTo(first.resolution().missing());
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).lookup(org.mockito.ArgumentMatchers.any());
        var analyzer=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookAnalysisPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(analyzer.settings()).thenReturn(new com.unifiedmedia.cms.organizer.spi.BookPluginSettings(
                "Analysis",new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(),Set.of())));
        org.mockito.Mockito.when(analyzer.declaration()).thenReturn(new com.unifiedmedia.cms.organizer.spi.BookExtension.Declaration(
                "extension.analysis","正文分析","fixture",Set.of()));
        org.mockito.Mockito.when(manager.captureBookExtensions()).thenReturn(Map.of("extension.analysis",
                new com.unifiedmedia.cms.plugin.Pf4jPluginManager.ExtensionCapability("analysis","1",analyzer,null,null,null)));
        org.mockito.Mockito.when(analyzer.analyze(org.mockito.ArgumentMatchers.any())).thenReturn(
                new com.unifiedmedia.cms.organizer.spi.BookAnalysisPlugin.Result(
                        com.unifiedmedia.cms.organizer.spi.BookAnalysisPlugin.Status.ENRICHED,
                        new EnrichmentResult("analysis",Map.of("title",FieldValue.of("不应覆盖资料书名",Confidence.HIGH),
                                "summary",FieldValue.of("固定阶段补充简介",Confidence.HIGH)))));
        var analysis=new com.unifiedmedia.cms.product.BookTaskSupplementStage(
                new com.unifiedmedia.cms.product.BookSupplementConfiguration(manager,
                        org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.class)),fixedTaskDrafts,supplementCheckpoints);
        var analyzed=analysis.execute(resumed.drafts(),new com.unifiedmedia.cms.product.BookSupplementConfiguration.Plan(
                "extension.analysis",new com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.FrozenBookSettings(
                        "analysis","1","Analysis",Map.of("requiredFields",List.of("summary")),Map.of()),Set.of()),
                information.information().file().document(),()->{});
        assertThat(analyzed.adoptedFields()).containsExactly("summary");
        var afterAnalysis=fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source);
        assertThat(afterAnalysis.asset().getTitle()).isEqualTo("资料书名");
        assertThat(afterAnalysis.asset().getSummary()).isEqualTo("固定阶段补充简介");
        var effective=com.unifiedmedia.cms.product.BookMetadataResolution.effectiveMetadata(
                afterAnalysis.asset(),afterAnalysis.book(),ResolvedMetadata.of(Map.of()));
        var saved=fixedContentSave.execute(new com.unifiedmedia.cms.product.BookContentSaveStage.Input(
                task.getId(),task.getRunId(),resumed.drafts().assetId(),source,information.information().file().document(),
                information.information().chapters(),effective),()->{});
        assertThat(saved.registered().asset().getSummary()).isEqualTo("固定阶段补充简介");
        assertThat(service.load(saved.assetId(),saved.versionId()).document().content()).contains("无节点整理链路测试正文");
        assertThat(Files.readString(path)).isEqualTo("第一章 起点\n无节点整理链路测试正文。");
    }

    @Autowired com.unifiedmedia.cms.product.BookTaskResumption fixedResumption;

    @Test void fixedRequiredMetadataResumeUsesSameVersionAndNeverScansSiblingFiles() throws Exception {
        productService.saveOrganizerSettings(Map.of("capabilities",Map.of("metadata.jjwxc",false,"metadata.douban",false),
                "retries",0,"exhausted","stop","internetSupplement",Map.of("enabled",false,"requiredFields",List.of("summary"))));
        var directory=Files.createTempDirectory(ROOT,"fixed-resume-");
        var path=Files.writeString(directory.resolve("恢复验收.txt"),"第一章\n恢复任务的原文不变。");
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("固定恢复验收",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),directory.toString()),Map.of()));
        var run=runs.findById(submitted.runId()).orElseThrow();
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        var original=json.convertValue(run.getBookPlan(),com.unifiedmedia.cms.product.BookRunConfiguration.Plan.class);
        var plans=original.content().stream().map(p->new com.unifiedmedia.cms.product.BookTaskContentWorkflow.Plan(
                p.information(),p.sources(),p.correction(),p.selected(),p.internetEnabled(),p.supplements(),List.of("title","summary"))).toList();
        run.setBookPlan(json.convertValue(new com.unifiedmedia.cms.product.BookRunConfiguration.Plan(1,plans,original.publication(),original.continueOnFailure()),Map.class));
        runs.saveAndFlush(run);
        jobService.executeRun(run.getId());
        var task=tasks.findByRunIdOrderByCreatedAtAsc(run.getId()).get(0);
        assertThat(task.getStatus()).as(task.getErrorMessage()).isEqualTo("PENDING_ARBITRATION");
        UUID version=task.getContentVersionId();assertThat(version).isNotNull();
        Files.writeString(directory.resolve("不属于本次恢复.txt"),"第一章\n不得被单文件恢复扫描。");
        metadataCommands.supplyFields(new com.unifiedmedia.cms.service.MetadataDecisionCommandService.SupplyCommand(
                task.getId(),Map.of("summary","人工补充的介绍")));
        internetRunService.activateRunForResume(task.getId(),t->t.setStatus("PENDING"));
        var resumed=fixedResumption.resumeTaskSync(task.getId(),run.getId());
        assertThat(resumed.success()).as(resumed.message()).isTrue();
        var finalTask=tasks.findById(task.getId()).orElseThrow();
        assertThat(finalTask.getContentVersionId()).isEqualTo(version);
        assertThat(finalTask.getOrganizationOutcome()).doesNotContainKey("waiting");
        assertThat(tasks.findByRunIdOrderByCreatedAtAsc(run.getId())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE run_id=?",Long.class,run.getId())).isZero();
        assertThat(Files.readString(path)).isEqualTo("第一章\n恢复任务的原文不变。");
    }

    @Test void resumedWorkerRetainsDecisionQueryPointerButReplacesAttemptReceipts() {
        var task = taskForAsset();
        var run = runs.findById(task.getRunId()).orElseThrow();
        UUID worker = UUID.randomUUID();
        run.setExecutionOwner(worker); run.setInputStorageNodeIdSnapshot(sourceNode.getId()); runs.saveAndFlush(run);
        var pointer = Map.of("inputHash", "a".repeat(64), "configurationHash", "b".repeat(64));
        task.setStatus("FAILED"); task.setOrganizationOutcome(Map.of("metadataRecovery", pointer, "information", Map.of("old",true)));
        tasks.saveAndFlush(task);
        var input = VfsFile.builder().storageNodeId(sourceNode.getId()).remotePath(task.getFilePath()).fileName("测试.txt").format(MediaFormat.TXT).build();
        assertThat(fixedExecutionStore.begin(run.getId(), worker, input)).isPresent();
        assertThat(tasks.findById(task.getId()).orElseThrow().getOrganizationOutcome())
                .containsEntry("metadataRecovery", pointer).doesNotContainKey("information");
    }

    @Test void fixedTaskLifecyclePersistsActualReceiptsWithoutNodeAttempts() throws Exception {
        var fixture=taskForAsset();var run=runs.findById(fixture.getRunId()).orElseThrow();
        UUID worker=UUID.randomUUID();run.setExecutionOwner(worker);run.setInputStorageNodeIdSnapshot(sourceNode.getId());runs.saveAndFlush(run);
        var path=Files.createTempFile(ROOT,"fixed-lifecycle-",".txt");
        String original="第一章 起点\n固定单文件执行不经过任何图或节点。";Files.writeString(path,original);
        var input=VfsFile.builder().storageNodeId(sourceNode.getId()).remotePath(path.toString()).localPath(path.toString())
                .fileName("直接任务.txt").format(MediaFormat.TXT).build();
        var contentPlan=new com.unifiedmedia.cms.product.BookTaskContentWorkflow.Plan(
                fixedInformationConfiguration.freeze(MediaFormat.TXT,false),new com.unifiedmedia.cms.product.BookMetadataConfiguration.Plan(List.of()),
                null,null,false,List.of(),List.of("title"));
        var publicationPlan=new com.unifiedmedia.cms.product.BookTaskPublicationWorkflow.Plan(
                List.of(fixedImageConfiguration.freeze("TextCoverNode",Map.of())),PublicationPolicy.defaultPolicy(),sourceNode.getId(),ROOT.toString(),Map.of());
        var plan=new com.unifiedmedia.cms.product.BookRunConfiguration.Plan(1,List.of(contentPlan),publicationPlan,true);
        var result=fixedExecution.execute(run.getId(),worker,plan,input);
        var completed=tasks.findById(result.taskId()).orElseThrow();
        assertThat(result.status()).withFailMessage("%s",completed.getErrorMessage()).isEqualTo("SUCCESS");
        assertThat(completed.getOrganizationOutcome()).containsKeys("information","metadata","content","publication");
        assertThat(completed.getResultSummary()).containsEntry("title","直接任务");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/pipeline/tasks/"+result.taskId()+"/detail"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.task.organizationOutcome.information.chapters").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.task.organizationOutcome.content").exists())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.nodeLogs").isEmpty())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.stageProgress").doesNotExist());
        assertThat(completed.getContentVersionId()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=?",Long.class,result.taskId())).isZero();
        assertThat(fixedExecution.execute(run.getId(),worker,plan,input).status()).isEqualTo("UNCHANGED");
        assertThat(Files.readString(path)).isEqualTo(original);
        var stale=new com.unifiedmedia.cms.product.BookTaskExecutionStore.Lease(run.getId(),result.taskId(),UUID.randomUUID());
        assertThatThrownBy(()->fixedExecutionStore.finish(stale,"FAILED","迟到工作器")).isInstanceOf(IllegalStateException.class);
        assertThat(tasks.findById(result.taskId()).orElseThrow().getStatus()).isEqualTo("SUCCESS");
    }

    @Test void fixedSupplementReservationNeverRepeatsAnUncertainCall() throws Exception {
        var task=taskForAsset();
        var path=Files.createTempFile(ROOT,"supplement-checkpoint-",".txt");
        Files.writeString(path,"第一章\n补充结果恢复测试");
        var run=runs.findById(task.getRunId()).orElseThrow();
        run.setInputStorageNodeIdSnapshot(sourceNode.getId());runs.saveAndFlush(run);
        var source=VfsFile.builder().remotePath(task.getFilePath()).localPath(path.toString())
                .storageNodeId(sourceNode.getId()).fileName("恢复测试.txt").format(MediaFormat.TXT).build();
        var state=fixedTaskInformation.execute(task.getRunId(),task.getId(),
                fixedInformationConfiguration.freeze(MediaFormat.TXT,false),source,null,null,()->{}).drafts();
        var settings=new com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.FrozenBookSettings(
                "fixture","1","Fixture",Map.of(),Map.of());
        var plan=new com.unifiedmedia.cms.product.BookSupplementConfiguration.Plan("extension.fixture",settings,Set.of());
        var reservation=supplementCheckpoints.reserve(state,plan);
        assertThat(reservation.completed()).isNull();
        assertThatThrownBy(()->supplementCheckpoints.reserve(state,plan)).isInstanceOf(IllegalStateException.class);
        var result=new com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin.Result(
                com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin.Status.ENRICHED,
                new EnrichmentResult("fixture",Map.of("summary",FieldValue.of("持久保存的结果",Confidence.HIGH))));
        supplementCheckpoints.complete(state,plan,reservation,result);
        var restored=supplementCheckpoints.reserve(state,plan);
        assertThat(restored.callId()).isEqualTo(reservation.callId());
        assertThat(restored.completed().metadata().fields()).isEqualTo(result.metadata().fields());
        assertThatThrownBy(()->supplementCheckpoints.complete(state,plan,reservation,result)).isInstanceOf(IllegalStateException.class);
        var changed=new com.unifiedmedia.cms.product.BookSupplementConfiguration.Plan("extension.fixture",
                new com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.FrozenBookSettings("fixture","2","Fixture",Map.of(),Map.of()),Set.of());
        assertThatThrownBy(()->supplementCheckpoints.reserve(state,changed)).isInstanceOf(IllegalStateException.class);
        var failedPlan=new com.unifiedmedia.cms.product.BookSupplementConfiguration.Plan("extension.failed",settings,Set.of());
        var failed=supplementCheckpoints.reserve(state,failedPlan);
        supplementCheckpoints.failed(state,failedPlan,failed);
        assertThatThrownBy(()->supplementCheckpoints.reserve(state,failedPlan)).isInstanceOf(IllegalStateException.class);
    }

    @Test void skippingOneSourceContinuesIntoInternetWhereasSkippingAllDoesNot() throws Exception {
        for(boolean skipAll:List.of(false,true)) {
            var task=taskForAsset();var run=runs.findById(task.getRunId()).orElseThrow();
            run.setGraphDefinitionSnapshot(null);run.setCompiledPlanSnapshot(null);run.setBookPlan(Map.of("fixture",true));run.setInputStorageNodeIdSnapshot(sourceNode.getId());runs.saveAndFlush(run);
            var path=Files.createTempFile(ROOT,"source-skip-chain-",".txt");Files.writeString(path,"第一章\n隔离跳过来源到保存正文的链路 "+skipAll);
            var source=VfsFile.builder().remotePath(task.getFilePath()).localPath(path.toString()).storageNodeId(sourceNode.getId()).fileName("跳过链路"+skipAll+".txt").format(MediaFormat.TXT).build();
            var manager=org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.Pf4jPluginManager.class);
            var provider=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
            org.mockito.Mockito.when(manager.captureBookMetadata()).thenReturn(Map.of("fixture",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("fixture","1",provider)));
            org.mockito.Mockito.when(provider.lookup(org.mockito.ArgumentMatchers.any())).thenReturn(new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                    com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
                    new SourceArbitrationRequest("fixture","跳过链路"+skipAll,null,2,List.of("甲","乙"),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED)));
            var metadata=new com.unifiedmedia.cms.product.BookTaskMetadataStage(new com.unifiedmedia.cms.product.BookMetadataRecovery(
                    new com.unifiedmedia.cms.product.BookMetadataStage(manager),fixedCheckpoints,com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),reference->{throw new AssertionError("anonymous source");}),fixedTaskDrafts);
            var online=org.mockito.Mockito.mock(com.unifiedmedia.cms.product.OrganizerInternetService.class);
            var report=new com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Report(com.unifiedmedia.cms.plugin.InternetEvidenceExtractor.Status.NEEDS_REVIEW,List.of(),null,"FIELD_CONFLICT",Set.of("summary"),List.of(),1,0,0,null);
            org.mockito.Mockito.when(online.supplement(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyMap(),org.mockito.ArgumentMatchers.anySet()))
                    .thenReturn(new com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Supplement(new com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Result(report,List.of(),List.of(),null),new EnrichmentResult("internet-metadata",Map.of("summary",FieldValue.of("互联网补充的简介",Confidence.HIGH))),true));
            var workflow=new com.unifiedmedia.cms.product.BookTaskContentWorkflow(fixedTaskInformation,metadata,new com.unifiedmedia.cms.product.BookInternetStage(online),
                    org.mockito.Mockito.mock(com.unifiedmedia.cms.product.BookTaskSupplementStage.class),fixedTaskDrafts,fixedContentSave,fixedTaskCovers);
            var plan=new com.unifiedmedia.cms.product.BookTaskContentWorkflow.Plan(fixedInformationConfiguration.freeze(MediaFormat.TXT,false),
                    new com.unifiedmedia.cms.product.BookMetadataConfiguration.Plan(List.of(new com.unifiedmedia.cms.product.BookMetadataConfiguration.Source(new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("fixture","fixture","1"),8,Map.of(),Map.of()))),null,null,true,List.of(),List.of("title"));
            assertThat(workflow.execute(run.getId(),task.getId(),plan,source,null,new ArtifactSourceRegistry(),false,()->{})).isInstanceOf(com.unifiedmedia.cms.product.BookTaskContentWorkflow.AwaitingSource.class);
            org.mockito.Mockito.verifyNoInteractions(online);
            sourceCommands.recordPendingAndSuspend(task.getId(),run.getId(),"fixture","隔离候选待选");
            if(skipAll)sourceCommands.skipAllSources(task.getId());else sourceCommands.skipCurrentSource(task.getId(),"fixture");
            internetRunService.activateRunForResume(task.getId(),t->t.setStatus("RUNNING")); // This test calls the workflow after the worker's claim boundary.
            var changedLookup = plan.sources().lookup("修复后重新识别的书名", "修复后作者", null, Map.of());
            var changedScope = changedLookup.scope(run.getId(), task.getId(), tasks.findById(task.getId()).orElseThrow().getInputContentHash());
            var resumed = new com.unifiedmedia.cms.product.BookMetadataRecovery(
                    new com.unifiedmedia.cms.product.BookMetadataStage(manager), fixedCheckpoints,
                    com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(), reference -> { throw new AssertionError("anonymous source"); })
                    .execute(changedLookup, changedScope, () -> {});
            assertThat(resumed.needsSelection()).isFalse();
            var saved=(com.unifiedmedia.cms.product.BookTaskContentWorkflow.Saved)workflow.execute(run.getId(),task.getId(),plan,source,null,new ArtifactSourceRegistry(),skipAll,()->{});
            assertThat(saved.content().versionId()).isNotNull();
            if(skipAll){assertThat(saved.observations().internet().status()).isEqualTo(com.unifiedmedia.cms.product.BookInternetStage.Status.USER_SKIPPED);org.mockito.Mockito.verifyNoInteractions(online);}
            else {assertThat(saved.observations().internet().status()).isEqualTo(com.unifiedmedia.cms.product.BookInternetStage.Status.FOUND);org.mockito.Mockito.verify(online).supplement(org.mockito.ArgumentMatchers.eq(run.getId()),org.mockito.ArgumentMatchers.eq(task.getId()),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyMap(),org.mockito.ArgumentMatchers.anySet());}
            org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).lookup(org.mockito.ArgumentMatchers.any());
            assertThat(service.load(saved.content().assetId(),saved.content().versionId()).document().content()).contains("隔离跳过来源到保存正文的链路");
        }
    }

    @Test void fixedContentWorkflowRegistersAndReusesProviderResultWithoutGraph() throws Exception {
        var task=taskForAsset();
        var path=Files.createTempFile(ROOT,"fixed-workflow-",".txt");
        Files.writeString(path,"第一章 起点\n固定流程直接调度插件并保存正文。");
        var run=runs.findById(task.getRunId()).orElseThrow();
        run.setInputStorageNodeIdSnapshot(sourceNode.getId());runs.saveAndFlush(run);
        var source=VfsFile.builder().remotePath(task.getFilePath()).localPath(path.toString())
                .storageNodeId(sourceNode.getId()).fileName("原始书名.txt").format(MediaFormat.TXT).build();
        var manager=org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.Pf4jPluginManager.class);
        var provider=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(manager.captureBookMetadata()).thenReturn(Map.of("fixture",
                new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("fixture","1",provider)));
        org.mockito.Mockito.when(provider.lookup(org.mockito.ArgumentMatchers.any())).thenReturn(
                new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                        com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND,
                        Map.of("title",FieldValue.of("来源确认书名",Confidence.HIGH),"author",FieldValue.of("来源作者",Confidence.HIGH)),
                        null,true,List.of(),null));
        var metadata=new com.unifiedmedia.cms.product.BookTaskMetadataStage(
                new com.unifiedmedia.cms.product.BookMetadataRecovery(new com.unifiedmedia.cms.product.BookMetadataStage(manager),
                        fixedCheckpoints,com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),
                        reference->{throw new AssertionError("anonymous source");}),fixedTaskDrafts);
        var online=org.mockito.Mockito.mock(com.unifiedmedia.cms.product.OrganizerInternetService.class);
        var analyzer=org.mockito.Mockito.mock(com.unifiedmedia.cms.product.BookTaskSupplementStage.class);
        var workflow=new com.unifiedmedia.cms.product.BookTaskContentWorkflow(fixedTaskInformation,metadata,
                new com.unifiedmedia.cms.product.BookInternetStage(online),analyzer,fixedTaskDrafts,fixedContentSave,fixedTaskCovers);
        var plan=new com.unifiedmedia.cms.product.BookTaskContentWorkflow.Plan(
                fixedInformationConfiguration.freeze(MediaFormat.TXT,false),
                new com.unifiedmedia.cms.product.BookMetadataConfiguration.Plan(List.of(
                        new com.unifiedmedia.cms.product.BookMetadataConfiguration.Source(
                                new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("fixture","fixture","1"),8,Map.of(),Map.of()))),
                null,null,true,List.of(),List.of("title","author"));
        var first=(com.unifiedmedia.cms.product.BookTaskContentWorkflow.Saved)workflow.execute(
                task.getRunId(),task.getId(),plan,source,null,new ArtifactSourceRegistry(),false,()->{});
        assertThat(first.content().registered().asset().getTitle()).isEqualTo("来源确认书名");
        assertThat(tasks.findById(task.getId()).orElseThrow().getResultSummary())
                .containsEntry("title","来源确认书名").containsEntry("authors",List.of("来源作者"));
        assertThat(first.observations().internet().status()).isEqualTo(com.unifiedmedia.cms.product.BookInternetStage.Status.SOURCE_MATCHED);
        var replay=(com.unifiedmedia.cms.product.BookTaskContentWorkflow.Saved)workflow.execute(
                task.getRunId(),task.getId(),plan,source,null,new ArtifactSourceRegistry(),false,()->{});
        assertThat(replay.content().versionId()).isEqualTo(first.content().versionId());
        assertThat(replay.observations().metadata().metadata().title()).isEqualTo("来源确认书名");
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).lookup(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verifyNoInteractions(online,analyzer);
        assertThat(service.load(first.content().assetId(),first.content().versionId()).document().content()).contains("固定流程直接调度插件");
        var publicationPlan=new com.unifiedmedia.cms.product.BookTaskPublicationWorkflow.Plan(
                List.of(fixedImageConfiguration.freeze("TextCoverNode",Map.of())),PublicationPolicy.defaultPolicy(),
                sourceNode.getId(),ROOT.toString(),Map.of());
        var work=Files.createTempDirectory(ROOT,"fixed-publication-");
        var published=(com.unifiedmedia.cms.product.BookPublicationStage.Executed)fixedTaskPublication.execute(
                replay,publicationPlan,Map.of(),new ArtifactSourceRegistry(),name-> {
                    try {return Files.createTempFile(work,"cover-",".png");}
                    catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
                },(level,message)->{},()->{});
        assertThat(published.execution().hasFailures()).isFalse();
        assertThat(published.execution().successRoles()).containsExactly("COVER");
        assertThat(published.execution().savedFiles()).hasSize(1);
        assertThat(published.execution().savedFiles().get(0).storageNodeId()).isEqualTo(sourceNode.getId());
        assertThat(Files.isRegularFile(Path.of(published.execution().savedFiles().get(0).path()))).isTrue();
        var registered=versions.findById(first.content().versionId()).orElseThrow();
        assertThat(registered.getCoverAttachmentId()).isNotNull();
        assertThat(Files.isRegularFile(ROOT.resolve(published.planning().plan().entries().get(0).targetPath()))).isTrue();
        fixedTaskPublication.execute(replay,publicationPlan,Map.of(),new ArtifactSourceRegistry(),
                name->{throw new AssertionError("published cover must be reused");},(level,message)->{},()->{});
        assertThat(versions.findById(first.content().versionId()).orElseThrow().getCoverAttachmentId())
                .isEqualTo(registered.getCoverAttachmentId());
        assertThat(attachments.findByAssetIdAndAttachmentRole(first.content().assetId(),"COVER")).hasSize(1);
        assertThat(Files.readString(path)).isEqualTo("第一章 起点\n固定流程直接调度插件并保存正文。");
    }

    @Test void fixedInformationRejectsStaleCorrectionBeforeBindingOrModel() throws Exception {
        var task=taskForAsset();
        var path=Files.createTempFile(ROOT,"fixed-correction-",".txt");Files.writeString(path,"第一章\n新文件内容");
        var source=VfsFile.builder().remotePath(task.getFilePath()).localPath(path.toString())
                .fileName("测试.txt").format(MediaFormat.TXT).build();
        var correction=new com.unifiedmedia.cms.product.BookTaskInformationStage.Correction(task.getFilePath(),"a".repeat(64),Map.of("title","人工书名"));
        assertThatThrownBy(()->fixedTaskInformation.execute(task.getRunId(),task.getId(),fixedInformationConfiguration.freeze(MediaFormat.TXT,false),
                source,correction,null,()->{}))
                .isInstanceOf(IllegalStateException.class).hasMessage("文件内容已变化，请重新确认人工资料");
        assertThat(tasks.findById(task.getId()).orElseThrow().getInputContentHash()).isNull();
        assertThat(tasks.findById(task.getId()).orElseThrow().getWorkingMetadata()).isNullOrEmpty();
    }

    @Test void fixedInformationChecksCancellationBeforeOpeningSource() {
        var task=taskForAsset();
        var source=VfsFile.builder().remotePath(task.getFilePath()).localPath(ROOT.resolve("does-not-exist.txt").toString())
                .fileName("测试.txt").format(MediaFormat.TXT).build();
        assertThatThrownBy(()->fixedTaskInformation.execute(task.getRunId(),task.getId(),fixedInformationConfiguration.freeze(MediaFormat.TXT,false),
                source,null,null,()->{throw new java.util.concurrent.CancellationException();}))
                .isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThat(tasks.findById(task.getId()).orElseThrow().getInputContentHash()).isNull();
    }

    @Test void fixedTaskPreparationBindsEvidenceAndRejectsStaleStageOutput() {
        var task=taskForAsset();
        var source=VfsFile.builder().remotePath(task.getFilePath()).fileName("fixture-body.txt")
                .contentHash("a".repeat(64)).build();
        var initial=fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source);
        initial.asset().setTitleDirect("旧输入自动资料");
        var saved=fixedTaskDrafts.commit(initial);
        assertThat(saved.asset().getTitle()).isEqualTo("旧输入自动资料");
        assertThat(tasks.findById(task.getId()).orElseThrow().getWorkingMetadata()).isNotEmpty();
        source.setContentHash("b".repeat(64));
        var replaced=fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source);
        assertThat(replaced.assetId()).isNotEqualTo(initial.assetId());
        assertThat(replaced.inputHash()).isEqualTo("b".repeat(64));
        assertThat(replaced.asset().getTitle()).isNotEqualTo("旧输入自动资料");
        assertThatThrownBy(()->fixedTaskDrafts.commit(initial)).isInstanceOf(IllegalStateException.class)
                .hasMessage("任务输入或资料归属已变化，请重新读取");
        var persisted=tasks.findById(task.getId()).orElseThrow();
        assertThat(persisted.getInputHistory()).hasSize(1);
        assertThat(persisted.getAssetId()).isEqualTo(replaced.assetId());
    }

    @Test void fixedTaskPreparationRejectsWrongPathDeletedBindingAndCancelledRun() {
        var task=taskForAsset();
        var source=VfsFile.builder().remotePath("other.txt").fileName("other.txt").contentHash("a".repeat(64)).build();
        assertThatThrownBy(()->fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source))
                .isInstanceOf(IllegalStateException.class).hasMessage("输入文件不属于本次任务");
        source.setRemotePath(task.getFilePath());source.setStorageNodeId(UUID.randomUUID());
        assertThatThrownBy(()->fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source))
                .isInstanceOf(IllegalStateException.class).hasMessage("输入文件不属于本次任务");
        source.setStorageNodeId(null);source.setContentHash(null);
        assertThatThrownBy(()->fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("无法核实");
        source.setContentHash("a".repeat(64));
        task.setContentVersionSnapshot(Map.of("versionId",UUID.randomUUID().toString()));tasks.saveAndFlush(task);
        assertThatThrownBy(()->fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source))
                .isInstanceOf(IllegalStateException.class).hasMessage("本次记录对应的正文版本已删除");
        assertThat(tasks.findById(task.getId()).orElseThrow().getInputContentHash()).isNull();
        task.setContentVersionSnapshot(null);tasks.saveAndFlush(task);
        var prepared=fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source);
        var run=runs.findById(task.getRunId()).orElseThrow();run.setStatus(PipelineRunStatus.CANCELLED);runs.saveAndFlush(run);
        assertThatThrownBy(()->fixedTaskDrafts.commit(prepared))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.run.PipelineCancellationException.class);
        assertThatThrownBy(()->fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.run.PipelineCancellationException.class);
        run.setStatus(PipelineRunStatus.SUCCESS);runs.saveAndFlush(run);
        assertThatThrownBy(()->fixedTaskDrafts.commit(prepared))
                .isInstanceOf(IllegalStateException.class).hasMessage("运行尚未执行或已经结束");
    }

    @Test void fixedTaskDraftsKeepRegisteredBindingAndRejectCrossRunOutput() throws Exception {
        var version=save(input("第一章\n绑定版本资料"),Map.of("title",FieldValue.of("版本标题",Confidence.HIGH)));
        var task=taskForAsset();task.setContentVersionId(version);task.setInputContentHash("a".repeat(64));tasks.saveAndFlush(task);
        var source=VfsFile.builder().remotePath(task.getFilePath()).fileName("fixture-body.txt")
                .contentHash("a".repeat(64)).build();
        var prepared=fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source);
        assertThat(prepared.versionId()).isEqualTo(version);
        assertThat(prepared.asset().getTitle()).isEqualTo("版本标题");
        prepared.book().setPublisherDirect("固定流程出版社");
        var committed=fixedTaskDrafts.commit(prepared);
        assertThat(committed.book().getPublisher()).isEqualTo("固定流程出版社");
        assertThat(versions.findById(version).orElseThrow().getPublisher()).isEqualTo("固定流程出版社");
        var other=taskForAsset();
        assertThatThrownBy(()->fixedTaskDrafts.prepare(other.getRunId(),task.getId(),source))
                .isInstanceOf(IllegalStateException.class).hasMessage("任务不属于本次运行");
    }

    @Test void fixedTaskDraftsRestoreAndCommitWithoutExecutionContext() {
        var task=taskForAsset();
        var incoming=new TransactionTemplate(manager).execute(s->taskMetadata.read(task,asset,null));
        incoming.asset().setTitleDirect("自动候选名称");incoming.book().setPublisherDirect("自动出版社");
        new TransactionTemplate(manager).executeWithoutResult(s->{
            var manual=new AssetDraft();manual.setTitleLock("人工确认名称");
            var detail=new BookDetailDraft();detail.setPublisherLock("人工出版社");
            taskMetadata.applyManual(tasks.lockById(task.getId()).orElseThrow(),assets.lockContentOwner(asset.getId()).orElseThrow(),manual,detail);
        });
        var committed=new TransactionTemplate(manager).execute(s->taskMetadata.commit(task.getId(),task.getRunId(),asset.getId(),null,incoming));
        assertThat(committed.asset().getTitle()).isEqualTo("人工确认名称");
        assertThat(committed.book().getPublisher()).isEqualTo("人工出版社");
        var restored=new TransactionTemplate(manager).execute(s->taskMetadata.read(tasks.findById(task.getId()).orElseThrow(),asset,null));
        assertThat(restored.asset().getTitle()).isEqualTo("人工确认名称");
        assertThat(restored.book().getLockedFields()).contains("publisher");
        assertThatThrownBy(()->new TransactionTemplate(manager).execute(s->taskMetadata.commit(task.getId(),UUID.randomUUID(),asset.getId(),null,incoming)))
                .isInstanceOf(IllegalStateException.class).hasMessage("任务资料归属已变化");
        assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
    }

    @Test void taskStagingCommitRechecksConcurrentManualLocksAndRollbackIsAtomic() throws Exception {
        save(input("第一章\n独立暂存所关联的已有作品"));
        var task=taskForAsset();
        var context=readTaskDraft(task);
        context.asset().setTitleDirect("旧执行的候选名");
        context.book().setPublisherDirect("旧执行的候选出版社");
        var manual=new AssetDraft();manual.setTitleLock("执行期间人工名称");
        var detail=new BookDetailDraft();detail.setPublisherLock("执行期间人工出版社");
        new TransactionTemplate(manager).executeWithoutResult(s->{
            var lockedTask=tasks.lockById(task.getId()).orElseThrow();
            taskMetadata.applyManual(lockedTask,assets.lockContentOwner(asset.getId()).orElseThrow(),manual,detail);
        });
        var committed=commitTaskDraft(task,context);
        assertThat(committed.asset().getTitle()).isEqualTo("执行期间人工名称");
        assertThat(committed.book().getPublisher()).isEqualTo("执行期间人工出版社");
        String before=jdbc.queryForObject("SELECT working_metadata::text FROM pipeline_tasks WHERE id=?",String.class,task.getId());
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->{
            var lockedTask=tasks.lockById(task.getId()).orElseThrow();
            var changed=new AssetDraft();changed.setTitleDirect("不能提交的人工名称");
            taskMetadata.applyManual(lockedTask,assets.lockContentOwner(asset.getId()).orElseThrow(),changed,null);
            throw new IllegalStateException("fixture rollback");
        })).hasMessage("fixture rollback");
        assertThat(jdbc.queryForObject("SELECT working_metadata::text FROM pipeline_tasks WHERE id=?",String.class,task.getId())).isEqualTo(before);
        assertThatThrownBy(()->jdbc.update("UPDATE pipeline_tasks SET working_metadata='[]' WHERE id=?",task.getId()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test void unboundTaskDraftsAreIsolatedAndRecoveryDoesNotReadRegisteredEdition() throws Exception {
        var existing=save(input("第一章\n不能被待处理输入污染的已有版本"),Map.of("title",FieldValue.of("已有版本名称",Confidence.HIGH),
                "publisher",FieldValue.of("已有版本出版社",Confidence.HIGH),"tags",FieldValue.of(List.of("已有标签"),Confidence.HIGH)));
        var first=taskForAsset();var second=taskForAsset();
        var firstContext=readTaskDraft(first);
        assertThat(first.getContentVersionId()).isNull();
        assertThat(firstContext.asset().getTitle()).isEqualTo("fixture-body");
        assertThat(firstContext.asset().getCurrentTags()).isEmpty();
        firstContext.asset().setTitleDirect("第一个任务暂存名称");firstContext.asset().addCreator(CreatorRole.AUTHOR,"任务甲作者");
        firstContext.asset().setCoverUrlDirect("https://example.com/image?token=fixture-snapshot-must-not-persist");
        firstContext.book().setPublisherDirect("任务甲出版社");
        commitTaskDraft(first,firstContext);
        var secondContext=readTaskDraft(second);
        assertThat(secondContext.asset().getTitle()).isEqualTo("fixture-body");
        secondContext.asset().setTitleDirect("第二个任务暂存名称");
        commitTaskDraft(second,secondContext);
        var recovered=readTaskDraft(first);
        assertThat(recovered.asset().getTitle()).isEqualTo("第一个任务暂存名称");
        assertThat(recovered.asset().getAuthor()).isEqualTo("任务甲作者");
        assertThat(recovered.book().getPublisher()).isEqualTo("任务甲出版社");
        String snapshot=jdbc.queryForObject("SELECT working_metadata::text FROM pipeline_tasks WHERE id=?",String.class,first.getId());
        assertThat(snapshot).doesNotContain("fixture-snapshot-must-not-persist","https://example.com");
        assertThat(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(tasks.findById(first.getId()).orElseThrow()))
                .doesNotContain("workingMetadata","第一个任务暂存名称");
        assertThat(versions.findById(existing).orElseThrow().getTitleOverride()).isEqualTo("已有版本名称");
        assertThat(versions.findById(existing).orElseThrow().getPublisher()).isEqualTo("已有版本出版社");
        assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
        var incoming=input("第一章\n待处理输入正式登记自己的版本");
        var registered=service.storeForTask(first.getId(),first.getRunId(),asset.getId(),incoming.file(),incoming.doc(),incoming.catalog(),
                ResolvedMetadata.of(Map.of("title",FieldValue.of(recovered.asset().getTitle(),Confidence.HIGH),
                        "author",FieldValue.of(recovered.asset().getAuthor(),Confidence.HIGH),
                        "publisher",FieldValue.of(recovered.book().getPublisher(),Confidence.HIGH))));
        assertThat(registered).isNotEqualTo(existing);
        assertThat(tasks.findById(first.getId()).orElseThrow().getWorkingMetadata()).isNull();
        assertThat(service.describe(asset.getId(),registered).metadata().fields().get("title").value()).isEqualTo("已有版本名称");
        assertThat(service.load(asset.getId(),registered).document()).isEqualTo(incoming.doc());
        assertThat(versions.findById(existing).orElseThrow().getTitleOverride()).isEqualTo("已有版本名称");
    }

    @Test void unboundManualArbitrationWritesOnlyItsTaskAndInvalidStagingFailsClosed() throws Exception {
        var existing=save(input("第一章\n保留已有正确资料"),Map.of("title",FieldValue.of("已有名称",Confidence.HIGH)));
        var task=taskForAsset();task.setStatus("PENDING_ARBITRATION");tasks.saveAndFlush(task);
        sourceDecisions.saveAndFlush(PipelineSourceArbitration.builder().taskId(task.getId()).runId(task.getRunId())
                .sourceId("jjwxc").status("PENDING").build());
        var selected=new AssetDraft();selected.setTitleDirect("仅当前新输入的人工名称");selected.getLockedFields().add("title");
        selected.addExternalId("fixture","input-id","https://example.com/item?token=fixture-omit");
        selected.addReview("人工选中的评论者",null,null,"不能丢掉的评论","fixture");
        selected.addRating("fixture",8.0,10.0,4L);
        selected.addCharacter("人工选中的角色","PROTAGONIST","fixture");
        sourceCommands.applySourceSelection(new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(
                task.getId(),asset.getId(),"jjwxc",selected,null));
        metadataDecisions.saveAndFlush(PipelineMetadataDecision.builder().taskId(task.getId()).runId(task.getRunId())
                .status("PENDING").missingFieldsJson("[{\"field\":\"publisher\",\"label\":\"出版社\"}]").build());
        metadataCommands.supplyFields(new com.unifiedmedia.cms.service.MetadataDecisionCommandService.SupplyCommand(task.getId(),Map.of("publisher","新输入出版社")));
        var recovered=readTaskDraft(task);
        assertThat(recovered.asset().getTitle()).isEqualTo("仅当前新输入的人工名称");
        assertThat(recovered.asset().getLockedFields()).contains("title");
        assertThat(recovered.book().getPublisher()).isEqualTo("新输入出版社");
        assertThat(versions.findById(existing).orElseThrow().getTitleOverride()).isEqualTo("已有名称");
        assertThat(versions.findById(existing).orElseThrow().getPublisher()).isNull();
        var effective=com.unifiedmedia.cms.product.BookMetadataResolution.resolve(List.of(),recovered.asset(),recovered.book(),List.of(),false).metadata();
        assertThat(effective.fields()).containsKeys("externalIds","reviews","ratings","characters");
        jdbc.update("UPDATE pipeline_tasks SET status='RUNNING' WHERE id=?",task.getId());
        var incoming=input("第一章\n人工采用后资料随登记进入版本");
        var id=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),incoming.file(),incoming.doc(),incoming.catalog(),effective);
        assertThat(reviews.findByAssetIdOrderByCreatedAtDesc(asset.getId())).singleElement().satisfies(r->{
            assertThat(r.getContent()).isEqualTo("不能丢掉的评论");assertThat(r.getRating()).isNull();
            assertThat(r.getContentVersionId()).isNull();
        });
        assertThat(characters.findByAssetIdOrderBySortOrder(asset.getId())).extracting(AssetCharacter::getCharacterName).containsExactly("人工选中的角色");
        assertThat(ratings.findByAssetId(asset.getId())).hasSize(1);
        assertThat(service.describe(asset.getId(),id).metadata().fields()).doesNotContainKey("externalIds");
        assertThat(service.describe(asset.getId(),id).metadata().fields().toString()).doesNotContain("fixture-omit");
        // Corrupt a different still-unbound task to prove there is no common fallback.
        var invalidTask=taskForAsset();
        jdbc.update("UPDATE pipeline_tasks SET working_metadata='{\"schemaVersion\":99}' WHERE id=?",invalidTask.getId());
        assertThatThrownBy(()->readTaskDraft(invalidTask))
                .hasMessage("任务暂存资料格式无效");
    }

    @Test void duplicateSignalsWithoutBodiesUseWorkIdentityInsteadOfStaleLegacyIdentifiers() {
        String current=UUID.randomUUID().toString(),stale=UUID.randomUUID().toString();
        var matching=assets.saveAndFlush(Asset.builder().title("不同标题的同出版条目"+current).mediaType("BOOK").build());
        var obsolete=assets.saveAndFlush(Asset.builder().title("不应匹配的旧条目"+stale).mediaType("BOOK").build());
        jdbc.update("INSERT INTO external_ids(id,asset_id,source,identifier) VALUES(?,?,'fixture',?)",UUID.randomUUID(),asset.getId(),stale);
        jdbc.update("INSERT INTO external_ids(id,asset_id,source,identifier) VALUES(?,?,'fixture',?)",UUID.randomUUID(),obsolete.getId(),stale);
        new TransactionTemplate(manager).executeWithoutResult(s->{
            for(var owner:List.of(asset,matching)) {
                var data=versionMetadata.ensure(assets.lockContentOwner(owner.getId()).orElseThrow());
                if(owner.getId().equals(asset.getId()))data.setTitle("唯一锚点"+current);
                data.setExternalIdentifiers(List.of(new AssetContentVersion.Identifier("fixture",current,null,Map.of())));
                workMetadata.saveAndFlush(data);
            }
        });
        assertThat(assetService.findDuplicates(asset.getId())).singleElement().satisfies(signal->
                assertThat(signal).containsEntry("assetId",matching.getId().toString()).containsEntry("identifier",current));
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).isEmpty();
        new TransactionTemplate(manager).executeWithoutResult(s->{
            var data=workMetadata.findById(asset.getId()).orElseThrow();data.setExternalIdentifiers(List.of());workMetadata.saveAndFlush(data);
        });
        assertThat(assetService.findDuplicates(asset.getId())).isEmpty();
    }

    @Test void duplicateSignalsFollowSharedWorkEditsAndNotBodySelectionOrLegacyIdentifiers() throws Exception {
        var a=save(input("第一章\n当前作品独立匹配依据"),Map.of("title",FieldValue.of("当前选用名称",Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source","fixture","identifier","shared-id")),Confidence.HIGH)));
        var other=assets.saveAndFlush(Asset.builder().title("无关旧公共名称").mediaType("BOOK").build());
        jdbc.update("INSERT INTO external_ids(id,asset_id,source,identifier) VALUES(?,?,'fixture','shared-id')",UUID.randomUUID(),other.getId());
        var inputB=input("第一章\n另一作品版本甲");
        var b=service.store(other.getId(),inputB.file(),inputB.doc(),inputB.catalog(),ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("不相同的选用名称",Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source","fixture","identifier","different-id")),Confidence.HIGH))));
        assertThat(assetService.findDuplicates(asset.getId())).isEmpty();
        var inputC=input("第一章\n另一作品版本乙");
        var c=service.store(other.getId(),inputC.file(),inputC.doc(),inputC.catalog(),ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("当前选用名称",Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source","fixture","identifier","shared-id")),Confidence.HIGH))));
        service.select(other.getId(),c);
        // Another body cannot replace this work's existing bibliographic identity.
        assertThat(assetService.findDuplicates(asset.getId())).isEmpty();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",other.getId())
                .contentType("application/json").content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                        "contentVersionId",c,"expectedRowVersion",versions.findById(c).orElseThrow().getRowVersion(),
                        "title","当前选用名称","externalIds",List.of(Map.of("source","fixture","identifier","shared-id"))))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(assetService.findDuplicates(asset.getId())).anySatisfy(signal->{
            assertThat(signal).containsEntry("assetId",other.getId().toString()).containsEntry("title","当前选用名称")
                    .containsEntry("signal","fixture");
        });
        service.select(other.getId(),b);
        assertThat(assetService.findDuplicates(asset.getId())).anySatisfy(signal->
                assertThat(signal).containsEntry("assetId",other.getId().toString()).containsEntry("signal","fixture"));
        assertThat(versions.findById(b).orElseThrow().getTitleOverride()).isEqualTo("当前选用名称");
        assertThat(versions.findById(a).orElseThrow().getTitleOverride()).isEqualTo("当前选用名称");
    }

    @Test void realImagePlanPublishesIndependentBytesAndExactReplayKeepsManualSelection() throws Exception {
        var first=save(input("第一章\n真实图片发布甲"));var second=save(input("第一章\n真实图片发布乙"));
        var prior=cover(artifact(".jpg"));
        var source=artifact(".jpg");Files.writeString(source,"generated-image-unique-bytes");
        var taskId=UUID.randomUUID();
        var sources=new ArtifactSourceRegistry();sources.registerSandbox("cover-fixture",source.toFile());
        var entry=new ResolvedAssetEntry("cover",AssetRoleRef.standard(AssetRole.COVER),PortCardinality.ONE,
                List.of("cover-fixture"),null,"fixture",MediaFormat.JPG,"cover.jpg",ResolvedAssetEntry.SelectionReason.AUTO_SINGLE_CANDIDATE,false);
        var manifest=new ResolvedAssetManifest(UUID.randomUUID(),taskId,"fixture",null,List.of(entry),List.of(),Map.of(),null);
        var planner=new com.unifiedmedia.cms.product.BookPublicationPlanning(com.unifiedmedia.cms.support.PathRenderingTestSupport.renderer());
        var plan=planner.plan(new com.unifiedmedia.cms.product.BookPublicationPlanning.Input(manifest,PublicationPolicy.defaultPolicy(),
                asset.getId(),first,new AssetDraft(),null,null,null)).plan();
        assertThat(plan.entries().get(0).targetPath()).startsWith("versions/"+first+"/images/"+taskId+"/");
        var commands=com.unifiedmedia.cms.product.BookPublicationCommands.prepare(plan,sources,SourceFileAction.NONE);
        assertThat(executePublication(publicationOwner(first),commands).hasFailures()).isFalse();
        var image=attachments.findById(versions.findById(first).orElseThrow().getCoverAttachmentId()).orElseThrow();
        assertThat(Files.readAllBytes(Path.of(image.getRelativePath()))).isEqualTo(Files.readAllBytes(source));
        assertThat(versions.findById(second).orElseThrow().getCoverAttachmentId()).isEqualTo(image.getId());
        assertThat(Files.readString(Path.of(prior.getRelativePath()))).isEqualTo("fixture-managed-bytes");
        new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(assets.lockContentOwner(asset.getId()).orElseThrow(),second,prior.getId()));
        new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(assets.lockContentOwner(asset.getId()).orElseThrow(),first,null));
        long count=attachments.count();
        assertThat(executePublication(publicationOwner(first),commands).hasFailures()).isFalse();
        assertThat(attachments.count()).isEqualTo(count);
        assertThat(versions.findById(first).orElseThrow().getCoverAttachmentId()).isNull();
    }

    @Test void sharedWorkCoversSurviveBodyDeletionAndAreReclaimedWithWork() throws Exception {
        var first=save(input("第一章\n共享图片的甲版本"));var second=save(input("第一章\n共享图片的乙版本"));
        var path=artifact(".jpg");var shared=cover(path);
        new TransactionTemplate(manager).executeWithoutResult(s->{
            var owner=assets.lockContentOwner(asset.getId()).orElseThrow();
            versionImages.selectCover(owner,first,shared.getId());versionImages.selectCover(owner,second,shared.getId());
        });
        var independent=cover(artifact(".jpg"));
        new TransactionTemplate(manager).executeWithoutResult(s->{
            var owner=assets.lockContentOwner(asset.getId()).orElseThrow();
            versionImages.link(owner,first,independent,false);versionImages.setPrimary(owner,first,independent);
        });
        assertThat(service.describe(asset.getId(),first).metadata().fields().get("coverUrl").value()).isEqualTo(independent.getVfsUri());
        assertThat(service.describe(asset.getId(),second).metadata().fields().get("coverUrl").value()).isEqualTo(independent.getVfsUri());
        service.select(asset.getId(),second);
        service.removeVersion(asset.getId(),first);
        assertThat(attachments.existsById(shared.getId())).isTrue();assertThat(Files.exists(path)).isTrue();
        assertThat(attachments.existsById(independent.getId())).isTrue();
        assetService.deleteAsset(asset.getId());
        assertThat(attachments.existsById(shared.getId())).isFalse();
        var id=artifactJournal(path);assertThat(resourceCleanup.reclaim(id)).isTrue();
        assertThat(Files.exists(path)).isFalse();
    }

    @Test void manualCoverMetadataAndDeletionApplyToTheWholeWork() throws Exception {
        var first=save(input("第一章\n人工图片甲"));var second=save(input("第一章\n人工图片乙"));
        var path=artifact(".jpg");var shared=cover(path);
        new TransactionTemplate(manager).executeWithoutResult(s->{
            var owner=assets.lockContentOwner(asset.getId()).orElseThrow();
            versionImages.selectCover(owner,first,shared.getId());versionImages.selectCover(owner,second,shared.getId());
        });
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/attachments/{id}",shared.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"language\":\"zh\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        UUID copied=versions.findById(first).orElseThrow().getCoverAttachmentId();
        assertThat(copied).isEqualTo(shared.getId());
        assertThat(versions.findById(second).orElseThrow().getCoverAttachmentId()).isEqualTo(shared.getId());
        assertThat(attachments.findById(shared.getId()).orElseThrow().getLanguage()).isEqualTo("zh");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/attachments/{id}",copied))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(resourceCleanup.reclaim(artifactJournal(path))).isTrue();
        assertThat(Files.exists(path)).isFalse();
        assertThat(service.describe(asset.getId(),first).metadata().fields()).doesNotContainKey("coverUrl");
        service.select(asset.getId(),second);
        assertThat(assetService.getAssetDetail(asset.getId()).getCoverProxyUrl()).isNull();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/attachments/asset/{id}",asset.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$").isEmpty());
    }

    @Test void automaticImagePublicationCannotReplaceSharedManualCover() throws Exception {
        var first=save(input("第一章\n自动图片甲"));var second=save(input("第一章\n自动图片乙"));
        var before=cover(artifact(".jpg"));
        new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(assets.lockContentOwner(asset.getId()).orElseThrow(),second,before.getId()));
        var generated=artifact(".jpg");Files.writeString(generated,"different-cover-bytes");
        var command=VfsSaveCommand.fromSandbox(generated.toFile(),MediaCategory.BOOK,AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,"cover.jpg");
        var context=publicationOwner(first);
        var saved=VfsFile.builder().storageNodeId(sourceNode.getId()).remotePath(generated.toString()).fileName("cover.jpg")
                .contentHash(DigestUtil.computeContentHash(generated)).size(Files.size(generated)).build();
        assertThatThrownBy(()->attachmentHandler.savePublication(command,saved,context))
                .isInstanceOf(BookVersionAttachmentService.AutomaticImageLockedException.class);
        UUID result=versions.findById(first).orElseThrow().getCoverAttachmentId();
        assertThat(result).isEqualTo(before.getId());
        assertThat(attachments.findById(before.getId()).orElseThrow().getRelativePath()).isEqualTo(before.getRelativePath());
        assertThat(versions.findById(second).orElseThrow().getCoverAttachmentId()).isEqualTo(before.getId());
        var vfsUri=new TransactionTemplate(manager).execute(s->attachments.findById(result).orElseThrow().getVfsUri());
        assertThat(service.describe(asset.getId(),first).metadata().fields().get("coverUrl").value()).isEqualTo(vfsUri);
    }

    @Test void firstBodyRegistrationRespectsExistingWorkAutomationLock() throws Exception {
        var owner=assets.findById(asset.getId()).orElseThrow();
        owner.setAutomationLocked(true);assets.saveAndFlush(owner);
        var id=save(input("第一章\n锁定作品仍可保存正式正文"),Map.of(
                "ratings",FieldValue.of(List.of(Map.of("sourcePlatform","fixture","value",8.5,"maxValue",10)),Confidence.HIGH),
                "reviews",FieldValue.of(List.of(Map.of("author","自动评论者","comment","不应写入的自动评论","source","fixture")),Confidence.HIGH),
                "characters",FieldValue.of(List.of(Map.of("name","自动角色","role","PROTAGONIST")),Confidence.HIGH)));
        assertThat(service.load(asset.getId(),id).document().content()).contains("锁定作品仍可保存正式正文");
        assertThat(ratings.findByAssetId(asset.getId())).isEmpty();
        assertThat(reviews.findByAssetIdOrderByCreatedAtDesc(asset.getId())).isEmpty();
        assertThat(characters.findByAssetIdOrderBySortOrder(asset.getId())).isEmpty();
        assertThat(assets.findById(asset.getId()).orElseThrow().getAutomationLocked()).isTrue();
    }

    @Test void sourceRelationsAreSharedWithinWorkAndIndependentAcrossPublicationsThroughReplayAndDeletion() throws Exception {
        var inputA=input("第一章\n来源关联甲");
        var metadataA=Map.of("ratings",FieldValue.of(List.of(Map.of("sourcePlatform","fixture","value",8.5,"maxValue",10,"count",12)),Confidence.HIGH),
                "reviews",FieldValue.of(List.of(Map.of("author","评论者甲","rating10",8,"comment","甲版本评论","source","fixture")),Confidence.HIGH),
                "characters",FieldValue.of(List.of(Map.of("name","角色甲","role","PROTAGONIST","source","fixture")),Confidence.HIGH));
        var a=save(inputA,metadataA);
        var sibling=save(input("第一章\n同作品另一正文"));
        var other=assets.saveAndFlush(Asset.builder().title("独立出版图书乙").mediaType("BOOK").build());
        var inputB=input("第一章\n来源关联乙");
        var b=service.store(other.getId(),inputB.file(),inputB.doc(),inputB.catalog(),ResolvedMetadata.of(Map.of("ratings",FieldValue.of(List.of(Map.of("sourcePlatform","fixture","value",5,"maxValue",10)),Confidence.HIGH),
                "reviews",FieldValue.of(List.of(Map.of("author","评论者乙","rating10",5,"comment","乙版本评论","source","fixture")),Confidence.HIGH),
                "characters",FieldValue.of(List.of(Map.of("name","角色乙","role","PROTAGONIST")),Confidence.HIGH))));
        assertThat(ratings.findByAssetId(asset.getId())).singleElement().satisfies(r->{
            assertThat(r.getRatingValue()).isEqualByComparingTo("8.5");assertThat(r.getContentVersionId()).isNull();
        });
        assertThat(ratings.findByAssetId(other.getId())).singleElement().satisfies(r->assertThat(r.getRatingValue()).isEqualByComparingTo("5"));
        assertThat(assetService.getAssetDetail(asset.getId()).getMediaReviews()).extracting(MediaReview::getContent).containsExactly("甲版本评论");
        service.select(asset.getId(),sibling);
        assertThat(assetService.getAssetDetail(asset.getId()).getMediaReviews()).extracting(MediaReview::getContent).containsExactly("甲版本评论");
        assertThat(assetService.getAssetDetail(other.getId()).getMediaReviews()).extracting(MediaReview::getContent).containsExactly("乙版本评论");
        var registered=new TransactionTemplate(manager).execute(s->versionDrafts.readRegistered(asset.getId(),a));
        assertThat(registered.asset().getCurrentCharacters()).extracting(c->c.get("name")).containsExactly("角色甲");
        registered.asset().addRating("fixture",9.0,10.0,22L);
        registered.asset().addReview("新评论者",null,9,"甲新增评论","fixture");
        registered.asset().addCharacter("甲新角色","SUPPORTING","fixture");
        new TransactionTemplate(manager).execute(s->versionDrafts.commitRegistered(asset.getId(),a,registered.asset(),registered.detail()));
        assertThat(ratings.findByAssetId(asset.getId())).singleElement().satisfies(r->assertThat(r.getRatingValue()).isEqualByComparingTo("9"));
        assertThat(reviews.findByAssetIdOrderByCreatedAtDesc(asset.getId())).hasSize(2);
        assertThat(characters.findByAssetIdOrderBySortOrder(asset.getId())).extracting(AssetCharacter::getCharacterName).containsExactly("甲新角色");
        assertThat(characters.findByAssetIdOrderBySortOrder(other.getId())).extracting(AssetCharacter::getCharacterName).containsExactly("角色乙");
        assertThat(save(inputA,metadataA)).isEqualTo(a);
        assertThat(reviews.findByAssetIdOrderByCreatedAtDesc(asset.getId())).hasSize(2);
        assertThat(service.describe(asset.getId(),a).metadata().fields()).containsKeys("ratings","reviews","characters");
        service.removeVersion(asset.getId(),a);
        assertThat(ratings.findByContentVersionId(a)).isEmpty();assertThat(reviews.findByContentVersionIdOrderByCreatedAtDesc(a)).isEmpty();
        assertThat(characters.findByContentVersionIdOrderBySortOrder(a)).isEmpty();
        assertThat(reviews.findByAssetIdOrderByCreatedAtDesc(asset.getId())).hasSize(2);
        assertThat(service.describe(asset.getId(),sibling).metadata().fields()).containsKeys("ratings","reviews","characters");
        assertThat(reviews.findByAssetIdOrderByCreatedAtDesc(other.getId())).hasSize(1);
        assertThat(service.load(other.getId(),b).document().content()).contains("来源关联乙");
    }

    @Test void correctionUsesTargetWorkSourceRelationsWithoutImportingWrongSourceData() throws Exception {
        var incoming=save(input("第一章\n错书来源记录"),Map.of("reviews",FieldValue.of(List.of(
                Map.of("author","错书评论者","rating10",1,"comment","错书评论","source","fixture")),Confidence.HIGH)));
        var target=assets.saveAndFlush(Asset.builder().title("正确作品").mediaType("BOOK").build());
        var targetInput=input("第一章\n目标原有版本");
        var targetVersion=service.store(target.getId(),targetInput.file(),targetInput.doc(),targetInput.catalog(),ResolvedMetadata.of(Map.of(
                "reviews",FieldValue.of(List.of(Map.of("author","正确评论者","rating10",9,"comment","正确评论","source","fixture")),Confidence.HIGH))));
        corrections.moveToExistingWork(asset.getId(),incoming,target.getId(),versions.findById(incoming).orElseThrow().getRowVersion());
        assertThat(reviews.findByContentVersionIdOrderByCreatedAtDesc(incoming)).isEmpty();
        assertThat(reviews.findByAssetIdOrderByCreatedAtDesc(target.getId())).extracting(MediaReview::getContent).containsExactly("正确评论");
        assertThat(service.describe(target.getId(),incoming).metadata().fields()).containsKey("reviews").doesNotContainKeys("ratings","characters");
        assertThat(service.describe(target.getId(),incoming).metadata().fields().get("reviews").value())
                .isEqualTo(service.describe(target.getId(),targetVersion).metadata().fields().get("reviews").value());
    }

    @Test void boundTaskReplayDoesNotCreateEditionAfterManualPublicationEdit() throws Exception {
        var task=taskForAsset();var input=input("第一章\n原输入重放不因资料修改产生新版本");
        var first=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),input.file(),input.doc(),input.catalog(),ResolvedMetadata.of(Map.of()));
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setPublisher("人工新出版社");
        assetService.updateAssetFull(asset.getId(),edit);
        var after=service.describe(asset.getId(),first).metadata();
        assertThat(service.storeForTask(task.getId(),task.getRunId(),asset.getId(),input.file(),input.doc(),input.catalog(),after)).isEqualTo(first);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(1);
        assertThat(service.describe(asset.getId(),first).metadata().fields().get("publisher").value()).isEqualTo("人工新出版社");
        var changed=input("第一章\n原来源内容变化，保留旧版本，不覆盖旧成果");
        assertThatThrownBy(()->service.storeForTask(task.getId(),task.getRunId(),asset.getId(),changed.file(),changed.doc(),changed.catalog(),after))
                .hasMessage("来源内容已变化，需要按新输入重新识别后登记");
        assertThat(service.load(asset.getId(),first).document().content()).isEqualTo(input.doc().content());
    }

    @Test void arbitrationUsesBoundBodyAndUpdatesItsSharedWorkRegardlessOfSelection() throws Exception {
        var first=save(input("第一章\n待裁决任务对应版本"),Map.of("title",FieldValue.of("甲原名",Confidence.HIGH)));
        var task=taskForAsset();task.setContentVersionId(first);task.setStatus("PENDING_ARBITRATION");tasks.saveAndFlush(task);
        sourceDecisions.saveAndFlush(PipelineSourceArbitration.builder().taskId(task.getId()).runId(task.getRunId())
                .sourceId("jjwxc").status("PENDING").build());
        var second=save(input("第一章\n展示中的兄弟版本"),Map.of("title",FieldValue.of("乙原名",Confidence.HIGH)));
        service.select(asset.getId(),second);
        var draft=new AssetDraft();draft.setTitleDirect("人工采用到甲");draft.getLockedFields().add("title");
        sourceCommands.applySourceSelection(new com.unifiedmedia.cms.service.SourceArbitrationCommandService.ApplyCommand(
                task.getId(),asset.getId(),"jjwxc",draft,null));
        assertThat(versions.findById(first).orElseThrow().getTitleOverride()).isEqualTo("人工采用到甲");
        assertThat(versions.findById(second).orElseThrow().getTitleOverride()).isEqualTo("人工采用到甲");
        metadataDecisions.saveAndFlush(PipelineMetadataDecision.builder().taskId(task.getId()).runId(task.getRunId())
                .status("PENDING").missingFieldsJson("[{\"field\":\"publisher\",\"label\":\"出版社\"}]").build());
        metadataCommands.supplyFields(new com.unifiedmedia.cms.service.MetadataDecisionCommandService.SupplyCommand(
                task.getId(),Map.of("publisher","人工补到甲的出版社")));
        assertThat(versions.findById(first).orElseThrow().getPublisher()).isEqualTo("人工补到甲的出版社");
        assertThat(versions.findById(first).orElseThrow().getLockedFields()).contains("title","publisher");
        assertThat(versions.findById(second).orElseThrow().getPublisher()).isEqualTo("人工补到甲的出版社");
        assertThat(details.findByAssetId(asset.getId()).map(BookDetail::getPublisher)).isEmpty();
    }

    @Test void directCommitUsesBoundBodyAndRechecksSharedWorkLocks() throws Exception {
        var first=save(input("第一章\n固定流程提交版本甲"),Map.of("title",FieldValue.of("甲名称",Confidence.HIGH)));
        var second=save(input("第一章\n版本乙"),Map.of("title",FieldValue.of("乙名称",Confidence.HIGH)));
        service.select(asset.getId(),second);
        var drafts=versionDrafts.readRegistered(asset.getId(),first);
        drafts.detail().setPublisherDirect("固定流程提交出版社");
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        edit.setTitle("并发人工锁定的甲名称");edit.setLockedFields("[\"title\"]");
        assetService.updateAssetFull(asset.getId(),edit);
        var committed=new TransactionTemplate(manager).execute(status->versionDrafts.commitRegistered(
                asset.getId(),first,drafts.asset(),drafts.detail()));
        assertThat(versions.findById(first).orElseThrow().getPublisher()).isEqualTo("固定流程提交出版社");
        assertThat(versions.findById(second).orElseThrow().getPublisher()).isEqualTo("固定流程提交出版社");
        assertThat(committed.asset().getTitle()).isEqualTo("并发人工锁定的甲名称");
        assertThat(committed.metadata().fields().get("title").value()).isEqualTo("并发人工锁定的甲名称");
        assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
    }

    @Test void workLocksApplyToAllBodiesAndManualEditsBypassThem() throws Exception {
        var first=save(input("第一章\n锁属于这个版本"),Map.of("title",FieldValue.of("版本甲",Confidence.HIGH)));
        var second=save(input("第一章\n另一个版本自己的资料"),Map.of("title",FieldValue.of("版本乙",Confidence.HIGH)));
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        edit.setLockedFields("[\"title\",\"publisher\"]");edit.setTitle("人工锁定名称");
        assetService.updateAssetFull(asset.getId(),edit);
        edit.setTitle("锁定后仍允许人工修改");edit.setPublisher("人工出版社");
        assetService.updateAssetFull(asset.getId(),edit);
        assertThat(versions.findById(first).orElseThrow().getLockedFields()).containsExactlyInAnyOrder("title","publisher");
        assertThat(versions.findById(second).orElseThrow().getLockedFields()).containsExactlyInAnyOrder("title","publisher");
        assertThat(assets.findById(asset.getId()).orElseThrow().getLockedFields()).isEmpty();
        assertThat(assetService.getAssetDetail(asset.getId()).getBookDetail().getLockedFields()).containsExactlyInAnyOrder("title","publisher");
        assertThat(service.describe(asset.getId(),first).metadata().fields().get("title").locked()).isTrue();
        service.select(asset.getId(),second);
        assertThat(assetService.getAsset(asset.getId()).orElseThrow().getLockedFields()).containsExactlyInAnyOrder("title","publisher");
        edit.setLockedFields("[]");edit.setTitle("乙版本人工改名");assetService.updateAssetFull(asset.getId(),edit);
        assertThat(versions.findById(first).orElseThrow().getTitleOverride()).isEqualTo("乙版本人工改名");
        assertThat(versions.findById(first).orElseThrow().getLockedFields()).isEmpty();
    }

    @Test void taskBoundDraftRestoresItsOwnVersionInsteadOfDisplaySelection() throws Exception {
        var first=save(input("第一章\n任务甲"),Map.of("title",FieldValue.of("任务版本甲",Confidence.HIGH),
                "author",FieldValue.of("作者甲",Confidence.HIGH),"publishedDate",FieldValue.of("2025-06-21",Confidence.HIGH),
                "tags",FieldValue.of(List.of("甲标签"),Confidence.HIGH)));
        var task=taskForAsset();task.setContentVersionId(first);tasks.saveAndFlush(task);
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setLockedFields("[\"title\"]");assetService.updateAssetFull(asset.getId(),edit);
        var second=save(input("第一章\n任务乙"),Map.of("title",FieldValue.of("展示版本乙",Confidence.HIGH),"author",FieldValue.of("作者乙",Confidence.HIGH)));
        service.select(asset.getId(),second);
        var context=versionDrafts.readRegistered(task.getAssetId(),task.getContentVersionId());
        assertThat(context.asset().getTitle()).isEqualTo("任务版本甲");
        assertThat(context.asset().getAuthor()).isEqualTo("作者甲");
        assertThat(context.asset().getCurrentTags()).containsExactly("甲标签");
        assertThat(context.asset().getLockedFields()).containsExactly("title");
        assertThat(context.detail().getPublishedDate()).isEqualTo("2025-06-21");
        context.asset().getLockedFields().clear();
        assertThat(versions.findById(first).orElseThrow().getLockedFields()).containsExactly("title");
    }

    @Test void fixedRegisteredCommitRechecksLocksAndRejectsWrongOwnerWithoutContext() throws Exception {
        var version=save(input("第一章\n固定流程直接保存资料"),Map.of("title",FieldValue.of("原名",Confidence.HIGH)));
        var incoming=versionDrafts.readRegistered(asset.getId(),version);
        incoming.asset().setTitleDirect("过期自动名称");
        incoming.detail().setPublisherDirect("自动出版社");
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        edit.setTitle("人工确认名称");edit.setLockedFields("[\"title\"]");
        assetService.updateAssetFull(asset.getId(),edit);
        var committed=new TransactionTemplate(manager).execute(s->versionDrafts.commitRegistered(
                asset.getId(),version,incoming.asset(),incoming.detail()));
        assertThat(committed.asset().getTitle()).isEqualTo("人工确认名称");
        assertThat(committed.detail().getPublisher()).isEqualTo("自动出版社");
        assertThat(committed.metadata().fields().get("title").locked()).isTrue();
        var owner=assets.findById(asset.getId()).orElseThrow();owner.setAutomationLocked(true);assets.saveAndFlush(owner);
        incoming.detail().setPublisherDirect("锁定后不允许自动更新");
        var locked=new TransactionTemplate(manager).execute(s->versionDrafts.commitRegistered(
                asset.getId(),version,incoming.asset(),incoming.detail()));
        assertThat(locked.detail().getPublisher()).isEqualTo("自动出版社");
        assertThatThrownBy(()->new TransactionTemplate(manager).execute(s->versionDrafts.commitRegistered(
                asset.getId(),UUID.randomUUID(),incoming.asset(),incoming.detail())))
                .isInstanceOf(IllegalStateException.class).hasMessage("任务版本不存在或归属已变化");
        assertThatThrownBy(()->new TransactionTemplate(manager).execute(s->versionDrafts.commitRegistered(
                UUID.randomUUID(),version,incoming.asset(),incoming.detail())))
                .isInstanceOf(IllegalStateException.class).hasMessage("作品不存在");
    }

    @Test void bodyBoundAutomaticCommitRechecksSharedWorkLocks() throws Exception {
        var first=save(input("第一章\n执行绑定版本"),Map.of("title",FieldValue.of("甲原名",Confidence.HIGH),"publisher",FieldValue.of("甲出版社",Confidence.HIGH)));
        var second=save(input("第一章\n不应改变的兄弟版本"),Map.of("title",FieldValue.of("乙原名",Confidence.HIGH)));
        var registered=new TransactionTemplate(manager).execute(s->versionDrafts.readRegistered(asset.getId(),first));
        registered.asset().setTitleDirect("过期自动改名");
        registered.detail().setPublisherDirect("自动出版社");
        service.select(asset.getId(),first);
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setLockedFields("[\"title\"]");
        edit.setTitle("执行期间人工改名并锁定");assetService.updateAssetFull(asset.getId(),edit);
        service.select(asset.getId(),second);
        var committed=new TransactionTemplate(manager).execute(s->versionDrafts.commitRegistered(asset.getId(),first,registered.asset(),registered.detail()));
        assertThat(versions.findById(first).orElseThrow().getTitleOverride()).isEqualTo("执行期间人工改名并锁定");
        assertThat(versions.findById(first).orElseThrow().getPublisher()).isEqualTo("自动出版社");
        assertThat(versions.findById(second).orElseThrow().getTitleOverride()).isEqualTo("执行期间人工改名并锁定");
        assertThat(versions.findById(second).orElseThrow().getPublisher()).isEqualTo("自动出版社");
        assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
        assertThat(committed.asset().getTitle()).isEqualTo("执行期间人工改名并锁定");
        var owner=assets.findById(asset.getId()).orElseThrow();owner.setAutomationLocked(true);assets.saveAndFlush(owner);
        committed.detail().setPublisherDirect("全本锁后不能写入");
        new TransactionTemplate(manager).execute(s->versionDrafts.commitRegistered(asset.getId(),first,committed.asset(),committed.detail()));
        assertThat(versions.findById(first).orElseThrow().getPublisher()).isEqualTo("自动出版社");
        var manual=new AssetDraft();manual.setTitleDirect("全本锁下人工采用");manual.getLockedFields().add("title");
        new TransactionTemplate(manager).executeWithoutResult(s->versionDrafts.applyManual(assets.lockContentOwner(asset.getId()).orElseThrow(),first,manual,null));
        assertThat(versions.findById(first).orElseThrow().getTitleOverride()).isEqualTo("全本锁下人工采用");
        assertThat(versions.findById(second).orElseThrow().getTitleOverride()).isEqualTo("全本锁下人工采用");
    }

    @Test void fixedConversionRejectsCorruptBodyWithoutOriginalFallback() throws Exception {
        var input=input("第一章\n原文件仍存在也不能替代损坏的正式正文。");
        var version=save(input);Files.writeString(body(version),"corrupt managed body");
        var task=taskForAsset();
        var plan=fixedConversion.freeze(Map.of(),sourceNode.getId(),ROOT.resolve("managed").toString(),"corrupt.epub");
        try {
            assertThatThrownBy(()->fixedConversion.execute(task.getId(),asset.getId(),version,plan,()->{}))
                    .isInstanceOf(ContentResourceException.class)
                    .hasMessageNotContaining(input.doc().content()).hasMessageNotContaining(input.file().getRemotePath());
            assertThat(files.findByAssetId(asset.getId()).stream().filter(file->"CONVERSION".equals(file.getPublicationPurpose()))).isEmpty();
            assertThat(Files.readString(Path.of(input.file().getRemotePath()))).isEqualTo(input.doc().content());
        } finally { temporaryFiles.releaseWorkspace(task.getId()); }
    }

    @Test void blankPdfCanBeOrganizedAndDownloadedWithoutInventedText()throws Exception {
        Assumptions.assumeTrue("1".equals(System.getenv("CMS_REAL_BOOK_FORMATS")));
        Path source=ROOT.resolve("blank-pages.pdf");
        var process=new ProcessBuilder(System.getenv("CMS_PDF_PYTHON"),"-c",
                "import pikepdf,sys; p=pikepdf.new(); p.add_blank_page(); p.save(sys.argv[1])",source.toString()).start();
        assertThat(process.waitFor()).isZero();
        var previous=nodeDefaults.view("format-converter","PdfBookReader").values();
        nodeDefaults.save("format-converter","PdfBookReader",Map.of("ocrMode","保留原页（不识别）"));
        com.unifiedmedia.cms.product.ProductService.Submission submission;
        try {submission=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("原页PDF测试",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of()));
        } finally {nodeDefaults.save("format-converter","PdfBookReader",previous);}
        jobService.executeRun(submission.runId());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
                assertThat(runs.findById(submission.runId()).orElseThrow().getStatus().name()).isEqualTo("WARN"));
        var task=tasks.findByJobIdOrderByCreatedAtAsc(submission.jobId()).get(0);
        assertThat(task.getStatus()).withFailMessage("%s",task.getErrorMessage()).isEqualTo("WARN");
        UUID owner=task.getAssetId(),version=task.getContentVersionId();
        assertThat(service.load(owner,version).document().content()).isBlank();
        var prepare=formatDownloads.prepare(owner,version,"PDF");
        conversionExecutor.executeRun(prepare.runId());awaitConversion(prepare.runId());
        assertThat(formatDownloads.status(owner,version,"PDF",prepare.runId()).status()).isEqualTo("READY");
        var downloaded=formatDownloads.download(owner,version,"PDF");
        assertThat(Files.size(downloaded.copy())).isPositive();
        temporaryFiles.releaseFile(downloaded.copy());
        var epub=formatDownloads.prepare(owner,version,"EPUB");
        conversionExecutor.executeRun(epub.runId());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
                assertThat(runs.findById(epub.runId()).orElseThrow().getStatus().name()).isEqualTo("FAILED"));
        assertThat(formatDownloads.status(owner,version,"EPUB",epub.runId()).status()).isEqualTo("FAILED");
        assertThat(formatDownloads.prepare(owner,version,"PDF").status()).isEqualTo("READY");
    }

    @Test void nativePdfOrganizerRecoversExportsAndDeletesOnlyItsOwnedVersion()throws Exception {
        Assumptions.assumeTrue("1".equals(System.getenv("CMS_REAL_BOOK_FORMATS")));
        var options=Map.<String,Object>of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false);
        for(String fixture:List.of("sample.pdf","scanned.pdf")) {
            Path source=ROOT.resolve("native-"+UUID.randomUUID()+".pdf");
            Files.copy(Path.of("/tmp/cms-format-roundtrip",fixture),source);
            var previous=nodeDefaults.view("format-converter","PdfBookReader").values();
            nodeDefaults.save("format-converter","PdfBookReader",Map.of("ocrLanguage","scanned.pdf".equals(fixture)?"英文":"简体中文与英文"));
            com.unifiedmedia.cms.product.ProductService.Submission submission;
            try {submission=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("PDF真实整理"+fixture,
                    new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),options,Map.of()));
            } finally {nodeDefaults.save("format-converter","PdfBookReader",previous);}
            jobService.executeRun(submission.runId());awaitConversion(submission.runId());
            var task=tasks.findByJobIdOrderByCreatedAtAsc(submission.jobId()).get(0);
            assertThat(task.getStatus()).withFailMessage("%s: %s",fixture,task.getErrorMessage()).isIn("SUCCESS","WARN");
            UUID owner=task.getAssetId(),version=task.getContentVersionId();
            var originalVersion=versions.findById(version).orElseThrow();
            assertThat(originalVersion.getSourceFormat()).isEqualTo("PDF");
            assertThat(service.load(owner,version).document().content()).contains("scanned.pdf".equals(fixture)?"English remains readable":"月亮");
            assertThat(conversionWorkflow.formats(owner,version)).contains("PDF","TXT","EPUB","AZW3","MOBI");
            UUID bodyId=originalVersion.getDocumentFileId();
            Files.delete(body(version));
            assertThat(service.checkAndRepair(owner,version)).isEqualTo(ContentResourceException.State.AVAILABLE);
            assertThat(versions.findById(version).orElseThrow().getContentHash()).isEqualTo(originalVersion.getContentHash());
            assertThat(versions.findById(version).orElseThrow().getDocumentFileId()).isNotEqualTo(bodyId);
            Files.delete(source);
            Path evidence=Files.createDirectories(Path.of("/tmp/cms-format-roundtrip/published/native-"+fixture));
            for(String format:fixture.equals("scanned.pdf")?List.of("PDF","TXT"):List.of("PDF","TXT","EPUB","AZW3","MOBI")) {
                var prepare=formatDownloads.prepare(owner,version,format);
                conversionExecutor.executeRun(prepare.runId());awaitConversion(prepare.runId());
                assertThat(formatDownloads.status(owner,version,format,prepare.runId()).status()).isEqualTo("READY");
                var file=formatDownloads.download(owner,version,format);
                Files.copy(file.copy(),evidence.resolve("result."+format.toLowerCase(Locale.ROOT)),StandardCopyOption.REPLACE_EXISTING);
                temporaryFiles.releaseFile(file.copy());
                assertThat(formatDownloads.prepare(owner,version,format).status()).isEqualTo("READY");
            }
            var remaining=input("第一章\n另一版本仍应可读。");
            UUID sibling=service.store(owner,remaining.file(),remaining.doc(),remaining.catalog(),ResolvedMetadata.of(Map.of()));
            var ownedFiles=files.findByAssetId(owner).stream().filter(f->version.equals(f.getContentVersionId())).map(AssetFile::getRemotePath).toList();
            service.select(owner,sibling);service.removeVersion(owner,version);
            assertThat(versions.findById(version)).isEmpty();
            assertThat(files.findByAssetId(owner).stream().filter(f->version.equals(f.getContentVersionId()))).isEmpty();
            assertThat(service.load(owner,sibling).document().content()).contains("另一版本仍应可读");
            for(String path:ownedFiles)for(UUID id:jdbc.queryForList("SELECT id FROM trash_files WHERE file_path=? AND status='PENDING'",UUID.class,path))trashReclamation.reclaim(id);
            for(String path:ownedFiles)assertThat(Path.of(path)).doesNotExist();
        }
    }

    @Test void multiFormatDownloadsPublishSeparateFilesAndReimportAmazonThroughOrganizer()throws Exception {
        Assumptions.assumeTrue("1".equals(System.getenv("CMS_REAL_BOOK_FORMATS")));
        var input=input("第一章\n海边的月亮照亮归途。\n第二章\n中文与 English 都应保留。");
        UUID version=save(input);Files.delete(Path.of(input.file().getRemotePath()));
        Path imagePath=ROOT.resolve("format-cover-"+UUID.randomUUID()+".png");
        var picture=new java.awt.image.BufferedImage(60,90,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var paint=picture.createGraphics();paint.setColor(java.awt.Color.BLUE);paint.fillRect(0,0,60,90);paint.setColor(java.awt.Color.YELLOW);paint.fillOval(10,10,40,40);paint.dispose();
        javax.imageio.ImageIO.write(picture,"png",imagePath.toFile());var selectedImage=cover(imagePath);
        new TransactionTemplate(manager).executeWithoutResult(state->versionImages.selectCover(assets.lockContentOwner(asset.getId()).orElseThrow(),version,selectedImage.getId()));
        Path evidence=Files.createDirectories(Path.of("/tmp/cms-format-roundtrip/published"));
        for(String format:List.of("EPUB","TXT","AZW3","MOBI","PDF")) {
            var prepare=formatDownloads.prepare(asset.getId(),version,format);
            assertThat(prepare.status()).isEqualTo("WAITING");
            conversionExecutor.executeRun(prepare.runId());awaitConversion(prepare.runId());
            assertThat(formatDownloads.status(asset.getId(),version,format,prepare.runId()).status()).isEqualTo("READY");
            var downloaded=formatDownloads.download(asset.getId(),version,format);
            Path target=evidence.resolve("published."+format.toLowerCase(Locale.ROOT));
            Files.copy(downloaded.copy(),target,StandardCopyOption.REPLACE_EXISTING);temporaryFiles.releaseFile(downloaded.copy());
            assertThat(formatDownloads.prepare(asset.getId(),version,format).status()).isEqualTo("READY");
            if("TXT".equals(format))assertThat(Files.readString(target)).isEqualTo(input.doc().content());
        }
        assertThat(files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).map(AssetFile::getMediaFormat))
                .containsExactlyInAnyOrder("EPUB","TXT","AZW3","MOBI","PDF");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE content_version_id=?",Long.class,version)).isEqualTo(5L);
        var ids=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).map(AssetFile::getId).toList();
        editRefreshTitle(version,"更新后的多格式书名");
        for(int poll=0;poll<12&&!"UPDATED".equals(conversionRefresh.view(version).status());poll++) {
            conversionRefreshWorker.drain();var run=conversionRefresh.view(version).runId();
            if(run!=null)awaitConversion(run);
        }
        assertThat(conversionRefresh.view(version).status()).isEqualTo("UPDATED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE content_version_id=?",Long.class,version)).isEqualTo(9L);
        assertThat(files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).map(AssetFile::getId)).containsExactlyInAnyOrderElementsOf(ids);
        for(String format:List.of("EPUB","TXT","AZW3","MOBI","PDF"))assertThat(formatDownloads.prepare(asset.getId(),version,format).status()).isEqualTo("READY");
        var pdf=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())&&"PDF".equals(f.getMediaFormat())).findFirst().orElseThrow();
        Files.delete(Path.of(pdf.getRemotePath()));
        var repairRequest=Map.of("repair",true,"resources",List.of(new ResourceHealthService.Ref(asset.getId(),version,pdf.getId(),"GENERATED")));
        var repair=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/resources/health/check")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(repairRequest)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        UUID repairRun=UUID.fromString(new com.fasterxml.jackson.databind.ObjectMapper().readTree(repair.getResponse().getContentAsString()).path("results").get(0).path("runId").asText());
        assertThat(formatDownloads.runFormat(repairRun)).isEqualTo("PDF");awaitConversion(repairRun);
        assertThat(Files.isRegularFile(Path.of(pdf.getRemotePath()))).isTrue();
        var mobi=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())&&"MOBI".equals(f.getMediaFormat())).findFirst().orElseThrow();
        var regenerated=conversions.reprocess(asset.getId(),mobi.getId());assertThat(regenerated.success()).isTrue();
        conversionExecutor.executeRun(regenerated.runId());awaitConversion(regenerated.runId());
        assertThat(formatDownloads.runFormat(regenerated.runId())).isEqualTo("MOBI");
        var amazonVersions=new HashMap<String,UUID>();
        for(String format:List.of("AZW3","MOBI","AZW")) {
            Path source=ROOT.resolve("reimport-"+UUID.randomUUID()+"."+format.toLowerCase(Locale.ROOT));
            Files.copy(evidence.resolve("published."+("AZW".equals(format)?"azw3":format.toLowerCase(Locale.ROOT))),source);
            var submission=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("真实亚马逊格式重导入"+format,
                    new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                    Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of()));
            jobService.executeRun(submission.runId());
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).until(()->!Set.of("RUNNING","QUEUED").contains(runs.findById(submission.runId()).orElseThrow().getStatus().name()));
            var task=tasks.findByJobIdOrderByCreatedAtAsc(submission.jobId()).get(0);
            assertThat(task.getStatus()).withFailMessage("%s: %s",format,task.getErrorMessage()).isIn("SUCCESS","WARN");
            var loaded=service.load(task.getAssetId(),task.getContentVersionId());
            assertThat(loaded.document().sourceFormat()).isEqualTo(MediaFormat.valueOf("AZW".equals(format)?"AZW3":format));
            if("AZW".equals(format))assertThat(task.getContentVersionId()).isEqualTo(amazonVersions.get("AZW3"));
            amazonVersions.put(format,task.getContentVersionId());
            assertThat(loaded.document().content()).contains("月亮照亮归途","English");
            Path illustrated=ROOT.resolve("illustrated-"+UUID.randomUUID()+".epub");loaded.document().packageReference().copyTo(illustrated);
            try(var archive=new java.util.zip.ZipFile(illustrated.toFile())) {assertThat(archive.stream().anyMatch(entry->entry.getName().matches("(?i).*\\.(png|jpe?g|svg)")&&entry.getSize()>100)).isTrue();}
            Files.delete(source);
            var converted=conversions.convert(task.getAssetId(),task.getContentVersionId(),"EPUB");
            conversionExecutor.executeRun(converted.runId());awaitConversion(converted.runId());
            assertThat(formatDownloads.status(task.getAssetId(),task.getContentVersionId(),"EPUB",converted.runId()).status()).isEqualTo("READY");
        }
    }

    @Test void multiFormatActualBrowserDownloadsUseRealBackend()throws Exception {
        Assumptions.assumeTrue("1".equals(System.getenv("CMS_REAL_BOOK_FORMATS")));
        var version=save(input("第一章\n浏览器下载应保留中文与 English。"));
        Path source=ROOT.resolve("browser-native-"+UUID.randomUUID()+".pdf");Files.copy(Path.of("/tmp/cms-format-roundtrip/sample.pdf"),source);
        var submission=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("浏览器PDF整理验收",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of()));
        jobService.executeRun(submission.runId());awaitConversion(submission.runId());
        var pdfTask=tasks.findByJobIdOrderByCreatedAtAsc(submission.jobId()).get(0);
        assertThat(pdfTask.getStatus()).isIn("SUCCESS","WARN");Files.delete(source);
        var frontend=Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
        var evidence=Files.createDirectories(frontend.getParent().resolve("data/local-preview/evidence/book-formats-20261029"));
        var command=new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test","--config=tests/configs/playwright.source-operations-real.config.ts","--grep=真实多格式下载")
                .directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(evidence.resolve("real-browser.log").toFile());
        command.environment().put("GRAPH01C_BACKEND","http://127.0.0.1:"+internetBrowserPort);command.environment().put("GRAPH01C_WS","ws://127.0.0.1:"+internetBrowserPort);
        command.environment().put("CMS_BOOK_ASSET",asset.getId().toString());command.environment().put("CMS_BOOK_VERSION",version.toString());
        command.environment().put("CMS_PDF_ASSET",pdfTask.getAssetId().toString());command.environment().put("CMS_PDF_VERSION",pdfTask.getContentVersionId().toString());
        var process=command.start();try{assertThat(process.waitFor(180,java.util.concurrent.TimeUnit.SECONDS)).isTrue();if(process.exitValue()!=0)System.out.println("Disposable format diagnostics: "+jdbc.queryForList("SELECT r.job_configs_snapshot->'product.options'->>'format' AS format,t.status,t.error_message FROM pipeline_tasks t JOIN pipeline_runs r ON r.id=t.run_id WHERE t.asset_id=?",asset.getId()));
            assertThat(process.exitValue()).isZero();}
        finally{if(process.isAlive()){process.descendants().forEach(child->child.destroyForcibly());process.destroyForcibly();}}
        assertThat(conversionRefresh.existingFormats(version)).containsExactly("AZW3","EPUB","MOBI","PDF","TXT");
        assertThat(conversionRefresh.existingFormats(pdfTask.getContentVersionId())).containsExactly("PDF","TXT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE content_version_id=?",Long.class,version)).isEqualTo(5L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks t JOIN pipeline_runs r ON r.id=t.run_id WHERE t.content_version_id=? AND r.job_configs_snapshot->>'product.id'='book-conversion'",Long.class,pdfTask.getContentVersionId())).isEqualTo(2L);
    }

    @Test void fixedConversionUsesBoundManagedBodyAndLatestMetadataAfterSourceRemoval() throws Exception {
        var input=input("第一章\n正式正文可独立转换，不重新刮削。");
        var recordedVersion=save(input);Files.delete(Path.of(input.file().getRemotePath()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"title\":\"最新人工书名\",\"publisher\":\"最新出版社\",\"language\":\"en\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var otherVersion=save(input("第一章\n另外一个版本，不应被此次转换消费"));
        service.select(asset.getId(),otherVersion);
        var submitted=conversions.convert(asset.getId(),recordedVersion,"EPUB");
        jobService.executeRun(submitted.runId());awaitConversion(submitted.runId());
        var output=files.findByAssetId(asset.getId()).stream()
                .filter(file->"CONVERSION".equals(file.getPublicationPurpose())).toList();
        assertThat(output).hasSize(1);
        assertThat(output.get(0).getContentVersionId()).isEqualTo(recordedVersion);
        try(var zip=new java.util.zip.ZipFile(output.get(0).getRemotePath())) {
            assertThat(new String(zip.getInputStream(zip.getEntry("mimetype")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8))
                    .isEqualTo("application/epub+zip");
            var opf=zip.stream().filter(entry->entry.getName().endsWith(".opf")).findFirst().orElseThrow();
            assertThat(new String(zip.getInputStream(opf).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8))
                    .contains("最新人工书名","最新出版社","en");
            var bodyText=new StringBuilder();
            for(var entry:zip.stream().filter(entry->entry.getName().endsWith(".xhtml")).toList())
                bodyText.append(new String(zip.getInputStream(entry).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            assertThat(bodyText.toString()).contains("正式正文可独立转换").doesNotContain("另外一个版本");
        }
        assertThat(runs.findById(submitted.runId()).orElseThrow().getGraphDefinitionSnapshot()).isNull();
    }

    @Test void provisionalTitleSurvivesDraftRoundTripUntilAcceptedOrEdited() throws Exception {
        asset.setTitle("书名_作者");asset.setTitleProvisional(true);assets.saveAndFlush(asset);
        var draft=new TransactionTemplate(manager).execute(s->draftMapper.createDraftFromEntity(assets.findById(asset.getId()).orElseThrow()));
        assertThat(draft.isTitleProvisional()).isTrue();
        new TransactionTemplate(manager).executeWithoutResult(s->{
            var current=assets.findById(asset.getId()).orElseThrow();draftMapper.mergeDraftToEntity(draft,current);assets.flush();
        });
        assertThat(assets.findById(asset.getId()).orElseThrow().isTitleProvisional()).isTrue();
        com.unifiedmedia.cms.dto.AssetUpdateFullRequest edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        edit.setTitle("人工书名");assetService.updateAssetFullTyped(asset.getId(),edit);
        var edited=assets.findById(asset.getId()).orElseThrow();
        String effectiveTitle=new TransactionTemplate(manager).execute(s->versionMetadata.displayAsset(assets.findById(asset.getId()).orElseThrow()).getTitle());
        assertThat(effectiveTitle).isEqualTo("人工书名");
        assertThat(workMetadata.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("人工书名");
        assertThat(edited.isTitleProvisional()).isFalse();
        var rebuilt=new TransactionTemplate(manager).execute(s->draftMapper.createDraftFromEntity(assets.findById(asset.getId()).orElseThrow()));
        assertThat(rebuilt.isTitleProvisional()).isFalse();
    }

    VfsSaveCommand derivedCommand(Path source,Path target) {
        return VfsSaveCommand.fromSandbox(source.toFile(),MediaCategory.BOOK,AssetRole.EPUB_CONVERTED,
                TargetEntityType.ASSET_FILE,"book.epub").withTargetRelativePath(target.getFileName().toString());
    }

    UUID latestPublicationIntent(Path target) {
        return jdbc.queryForObject("SELECT id FROM trash_files WHERE file_path=? AND source='MANAGED_ARTIFACT' ORDER BY created_at DESC LIMIT 1",UUID.class,target.toString());
    }

    @Test void convertedFilesFollowTheirExplicitVersionAndOnlyThatVersionsDeletion() throws Exception {
        var first=save(input("第一章\n第一个版本"));
        var second=save(input("第一章\n第二个版本"));service.select(asset.getId(),second);
        Path generated=ROOT.resolve(UUID.randomUUID()+".epub"),a=ROOT.resolve(UUID.randomUUID()+".epub"),b=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(generated,"fixture converted bytes");
        var firstContext=publicationOwner(first);
        var secondContext=publicationOwner(second);
        var command=derivedCommand(generated,a);
        verifiedPublication.publishFile(command,sourceNode,a.toString(),firstContext,fileHandler::savePublication);
        var row=files.findAllByRemotePathAndStorageNodeId(a.toString(),sourceNode.getId()).get(0);
        assertThat(row.getContentVersionId()).isEqualTo(first);assertThat(row.getPublicationPurpose()).isEqualTo("CONVERSION");
        verifiedPublication.publishFile(command,sourceNode,a.toString(),firstContext,fileHandler::savePublication);
        assertThat(files.findAllByRemotePathAndStorageNodeId(a.toString(),sourceNode.getId())).singleElement()
                .extracting(AssetFile::getId).isEqualTo(row.getId());
        assertThatThrownBy(()->verifiedPublication.publishFile(command,sourceNode,a.toString(),secondContext,fileHandler::savePublication))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.executor.VerifiedFilePublication.ExistingTargetProtectedException.class);
        verifiedPublication.publishFile(derivedCommand(generated,b),sourceNode,b.toString(),secondContext,fileHandler::savePublication);
        service.removeVersion(asset.getId(),first);
        assertThat(files.findById(row.getId())).isEmpty();
        var intent=latestPublicationIntent(a);
        assertThat(resourceCleanup.reclaim(intent)).isTrue();assertThat(Files.exists(a)).isFalse();
        assertThat(Files.readString(b)).isEqualTo("fixture converted bytes");
        assertThat(service.load(asset.getId(),second).document().content()).contains("第二个版本");
    }

    @Test void derivedAssociationUpdateKeepsStableIdAndRollsBackAtomically() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"), target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"fixture first generated document");
        var cmd=derivedCommand(input,target);
        verifiedPublication.publishFile(cmd,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        var original=files.findAllByRemotePathAndStorageNodeId(target.toString(),sourceNode.getId()).get(0);
        // Association boundary proof only: no claim that changed physical-target publication is enabled.
        var result=VfsFile.builder().storageNodeId(sourceNode.getId()).remotePath(target.toString())
                .fileName("book.epub").size(99L).format(MediaFormat.EPUB).contentHash("b".repeat(64)).build();
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->{
            fileHandler.savePublication(cmd,result,publicationOwner()); files.flush();
            throw new IllegalStateException("fixture association rollback");
        })).hasMessage("fixture association rollback");
        var unchanged=files.findById(original.getId()).orElseThrow();
        assertThat(unchanged.getContentHash()).isEqualTo(original.getContentHash());
        assertThat(unchanged.getFileSize()).isEqualTo(original.getFileSize());
        fileHandler.savePublication(cmd,result,publicationOwner());
        var rows=files.findAllByRemotePathAndStorageNodeId(target.toString(),sourceNode.getId());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getId()).isEqualTo(original.getId());
        assertThat(rows.get(0).getContentHash()).isEqualTo("b".repeat(64));
        assertThat(rows.get(0).getFileSize()).isEqualTo(99L);
        assertThat(Files.readString(target)).isEqualTo("fixture first generated document");
    }

    @Test void concurrentDerivedAssociationsSerializeAndDifferentAddressesRemainSeparate() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"), target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"fixture generated bytes");
        var cmd=derivedCommand(input,target);
        var result=VfsFile.builder().storageNodeId(sourceNode.getId()).remotePath(target.toString())
                .fileName("book.epub").size(Files.size(input)).format(MediaFormat.EPUB)
                .contentHash(DigestUtil.computeContentHash(input)).build();
        var start=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first=pool.submit(()->{start.await();fileHandler.savePublication(cmd,result,publicationOwner());return true;});
            var second=pool.submit(()->{start.await();fileHandler.savePublication(cmd,result,publicationOwner());return true;});
            start.countDown();
            assertThat(first.get(15,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(15,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        } finally { pool.shutdownNow(); }
        var rows=files.findAllByRemotePathAndStorageNodeId(target.toString(),sourceNode.getId());
        assertThat(rows).hasSize(1);
        UUID stableId=rows.get(0).getId();
        result.setRemotePath(ROOT.resolve(UUID.randomUUID()+".epub").toString());
        fileHandler.savePublication(cmd,result,publicationOwner());
        assertThat(files.findByAssetId(asset.getId())).hasSize(2);
        assertThat(files.findAllByRemotePathAndStorageNodeId(target.toString(),sourceNode.getId()).get(0).getId())
                .isEqualTo(stableId);
    }

    @Autowired com.unifiedmedia.cms.product.BookFileSaveStage fixedFileSave;
    @Autowired com.unifiedmedia.cms.product.BookPublicationStage fixedPublicationStage;

    @Test void fixedGeneratedImageSelectsPlansPublishesAndReplaysWithoutNodes() throws Exception {
        var version = save(input("第一章\n独立图片发布链路"));
        var renderer = com.unifiedmedia.cms.content.cover.CoverPluginFixture.renderer();
        var stage = new com.unifiedmedia.cms.product.BookImageGenerationStage(renderer,
                new com.unifiedmedia.cms.content.cover.ManagedCoverRendering(renderer, coverBackgrounds), conversionCovers);
        var taskId = UUID.randomUUID();
        var metadata = ResolvedMetadata.of(Map.of("title", FieldValue.of("独立图片测试", Confidence.HIGH)));
        var recipe = renderer.recipe("TextCoverNode", version, Map.of());
        var generated = (com.unifiedmedia.cms.product.BookImageGenerationStage.Generated) stage.execute(
                new com.unifiedmedia.cms.product.BookImageGenerationStage.Input(taskId, asset.getId(), version, metadata, false, recipe),
                name -> Files.createFile(ROOT.resolve(name)), () -> {});
        var sources = new ArtifactSourceRegistry();
        sources.registerSandbox(generated.candidate().candidateId(), generated.file().toFile());
        var selection = new com.unifiedmedia.cms.product.BookAssetSelection.Input(UUID.randomUUID(), taskId, asset.getId(), version,
                metadata, List.of(generated.candidate()), AssetSlots.defaultSlots(), Map.of(), Map.of(), null,
                false, false, generated.proof());
        var command = new com.unifiedmedia.cms.product.BookPublicationStage.Input(selection, PublicationPolicy.defaultPolicy(),
                new AssetDraft(), null, null, null, sourceNode.getId().toString(), ROOT.toString(), SourceFileAction.NONE, sources);
        var result = (com.unifiedmedia.cms.product.BookPublicationStage.Executed) fixedPublicationStage.execute(command, (level, text) -> {}, () -> {});
        assertThat(result.execution().hasFailures()).isFalse();
        assertThat(result.execution().successRoles()).containsExactly("COVER");
        var published = ROOT.resolve(result.planning().plan().entries().get(0).targetPath());
        assertThat(Files.readAllBytes(published)).isEqualTo(Files.readAllBytes(generated.file()));
        var savedVersion = versions.findById(version).orElseThrow();
        assertThat(savedVersion.getCoverAttachmentId()).isNotNull();
        var image = attachments.findById(savedVersion.getCoverAttachmentId()).orElseThrow();
        assertThat(image.getGeneratedCoverRecipe()).isEqualTo(recipe);
        var replay = (com.unifiedmedia.cms.product.BookPublicationStage.Executed) fixedPublicationStage.execute(command, (level, text) -> {}, () -> {});
        assertThat(replay.execution().hasFailures()).isFalse();
        assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isEqualTo(image.getId());
        assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(), "COVER")).hasSize(1);
    }

    @Test void fixedFileStageRoutesWritesAndAssociatesWithoutNodeContext() throws Exception {
        Path input = artifact(".epub"), target = ROOT.resolve(UUID.randomUUID()+".epub");
        var owner = new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(asset.getId(), null, null, null, java.util.Set.of());
        var batch = new com.unifiedmedia.cms.pipeline.executor.PublicationBatch(UUID.randomUUID(), owner,
                new AssetDraft(), null, sourceNode.getId().toString(), ROOT.toString(), (level, message) -> {}, () -> {});
        var command = derivedCommand(input, target).withTargetRelativePath(target.getFileName().toString());
        var result = fixedFileSave.execute(List.of(command), batch);
        assertThat(result.hasFailures()).isFalse();
        assertThat(result.successRoles()).containsExactly("EPUB_CONVERTED");
        assertThat(Files.readString(target)).isEqualTo(Files.readString(input));
        assertThat(files.findAllByRemotePathAndStorageNodeId(target.toString(), sourceNode.getId())).hasSize(1);
        assertThat(fixedFileSave.execute(List.of(command), batch).hasFailures()).isFalse();
        assertThat(files.findAllByRemotePathAndStorageNodeId(target.toString(), sourceNode.getId())).hasSize(1);
    }

    @Test void fixedFileStageCancellationPreventsPhysicalWrites() throws Exception {
        Path input = artifact(".epub"), target = ROOT.resolve(UUID.randomUUID()+".epub");
        var owner = new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(asset.getId(), null, null, null, java.util.Set.of());
        var batch = new com.unifiedmedia.cms.pipeline.executor.PublicationBatch(UUID.randomUUID(), owner,
                new AssetDraft(), null, sourceNode.getId().toString(), ROOT.toString(), (level, message) -> {},
                () -> { throw new java.util.concurrent.CancellationException("fixture cancellation"); });
        var command = derivedCommand(input, target).withTargetRelativePath(target.getFileName().toString());
        assertThatThrownBy(() -> fixedFileSave.execute(List.of(command), batch))
                .isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThat(Files.exists(target)).isFalse();
        assertThat(Files.exists(input)).isTrue();
        assertThat(files.findByAssetId(asset.getId())).isEmpty();
    }

    @Test void fixedPublicationKeepsCoverLockAndAllowsOnlyExplicitManualPath() throws Exception {
        var version = save(input("第一章\n独立发布封面保护"));
        var current = assets.findById(asset.getId()).orElseThrow();
        current.setAutomationLocked(true); assets.saveAndFlush(current);
        Path input = artifact(".jpg"), target = ROOT.resolve(UUID.randomUUID()+".jpg");
        var command = VfsSaveCommand.fromSandbox(input.toFile(), MediaCategory.IMAGE, AssetRole.COVER,
                TargetEntityType.ASSET_ATTACHMENT, "cover.jpg").withTargetRelativePath(target.getFileName().toString());
        var automatic = new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(asset.getId(), version, null, null, java.util.Set.of());
        assertThatThrownBy(() -> verifiedPublication.publishFile(command, sourceNode, target.toString(),
                automatic, attachmentHandler::savePublication))
                .isInstanceOf(BookVersionAttachmentService.AutomaticImageLockedException.class);
        assertThat(Files.exists(target)).isFalse();
        var manual = new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(asset.getId(), version, null, null,
                java.util.Set.of(command.targetRelativePath()));
        verifiedPublication.publishFile(command, sourceNode, target.toString(), manual, attachmentHandler::savePublication);
        assertThat(Files.readString(target)).isEqualTo(Files.readString(input));
        assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(), "COVER")).singleElement();
        assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isNotNull();
    }

    @Test void fixedPublicationWritesAndReplaysWithoutNodeContext() throws Exception {
        Path input = artifact(".epub"), target = ROOT.resolve(UUID.randomUUID()+".epub");
        var command = derivedCommand(input, target);
        var owner = new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(asset.getId(), null, null, null, java.util.Set.of());
        verifiedPublication.publishFile(command, sourceNode, target.toString(), owner, fileHandler::savePublication);
        var first = files.findAllByRemotePathAndStorageNodeId(target.toString(), sourceNode.getId()).get(0);
        verifiedPublication.publishFile(command, sourceNode, target.toString(), owner, fileHandler::savePublication);
        assertThat(files.findAllByRemotePathAndStorageNodeId(target.toString(), sourceNode.getId()))
                .singleElement().extracting(AssetFile::getId).isEqualTo(first.getId());
        assertThat(Files.readString(target)).isEqualTo(Files.readString(input));
        assertThat(Files.exists(input)).isTrue();
    }

    @Test void fixedPublicationProtectsUnownedTargetWithoutNodeContext() throws Exception {
        Path input = artifact(".epub"), target = ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(target, "existing unrelated bytes");
        var owner = new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(asset.getId(), null, null, null, java.util.Set.of());
        assertThatThrownBy(() -> verifiedPublication.publishFile(derivedCommand(input, target), sourceNode,
                target.toString(), owner, fileHandler::savePublication))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.executor.VerifiedFilePublication.ExistingTargetProtectedException.class);
        assertThat(Files.readString(target)).isEqualTo("existing unrelated bytes");
        assertThat(Files.exists(input)).isTrue();
        assertThat(files.findByAssetId(asset.getId())).isEmpty();
    }

    @Test void fixedMoveDatabaseFailureRetainsSourceWithoutNodeContext() throws Exception {
        Path input = artifact(".txt"), target = ROOT.resolve(UUID.randomUUID()+".txt");
        var owner = new com.unifiedmedia.cms.pipeline.executor.PublicationOwner(asset.getId(), null, null, null, java.util.Set.of());
        assertThatThrownBy(() -> movePublication.publishFile(moveCommand(input,target), sourceNode,
                target.toString(), owner, (command, file, identity) -> {
                    fileHandler.savePublication(command, file, identity);
                    throw new IllegalStateException("fixture transaction rollback");
                })).isInstanceOf(IllegalStateException.class);
        assertThat(Files.readString(input)).isEqualTo("fixture-managed-bytes");
        assertThat(files.findByAssetId(asset.getId())).isEmpty();
        assertThat(resourceCleanup.reclaim(artifactJournal(target))).isTrue();
        assertThat(Files.exists(target)).isFalse();
    }

    @Test void derivedExecutorUsesVerifiedPublication() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"fixture-derived-book");
        assertThat(executePublication(publicationOwner(),List.of(derivedCommand(input,target))).hasFailures()).isFalse();
        assertThat(Files.readString(target)).isEqualTo("fixture-derived-book");
        assertThat(Files.exists(input)).isTrue();
        assertThat(files.findByAssetId(asset.getId())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,latestPublicationIntent(target))).isEqualTo("RETAINED");
    }

    @Test void derivedDatabaseRollbackLeavesOnlyReclaimableNewTarget() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"fixture-derived-rollback");
        PublicationRecordWriter failure=new PublicationRecordWriter() {

            public void savePublication(VfsSaveCommand cmd,VfsFile file,PublicationOwner context){fileHandler.savePublication(cmd,file,context);throw new IllegalStateException("fixture rollback");}
        };
        assertThatThrownBy(()->verifiedPublication.publishFile(derivedCommand(input,target),sourceNode,target.toString(),publicationOwner(),failure))
                .isInstanceOf(IllegalStateException.class);
        assertThat(files.findByAssetId(asset.getId())).isEmpty();
        assertThat(Files.readString(input)).isEqualTo("fixture-derived-rollback");
        UUID intent=latestPublicationIntent(target);
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,intent)).isEqualTo("PENDING");
        assertThat(resourceCleanup.reclaim(intent)).isTrue();
        assertThat(Files.exists(target)).isFalse();
        assertThat(Files.exists(input)).isTrue();
    }

    @Test void derivedUnknownTargetIsNeverOverwritten() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"new derived");Files.writeString(target,"user original");
        assertThatThrownBy(()->verifiedPublication.publishFile(derivedCommand(input,target),sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("保留现有文件");
        assertThat(Files.readString(target)).isEqualTo("user original");
        assertThat(files.findByAssetId(asset.getId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=?",Long.class,target.toString())).isZero();
    }

    @Test void identicalConversionBytesRefreshAnOutdatedInputFingerprintWithoutDuplicatingFiles() throws Exception {
        var version=save(input("第一章\n升级后重新生成相同字节也应能下载。"));
        String base="/api/assets/"+asset.getId()+"/content-versions/"+version+"/formats/EPUB";
        UUID first=prepareFormatDownload(base);awaitConversion(first);
        var file=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        String originalHash=file.getContentHash(),oldFingerprint="0".repeat(64);
        jdbc.update("UPDATE asset_files SET media_details=jsonb_set(media_details,'{conversion.inputHash}',to_jsonb(?::text)) WHERE id=?",oldFingerprint,file.getId());

        UUID regenerated=prepareFormatDownload(base);awaitConversion(regenerated);
        assertThat(formatDownloads.status(asset.getId(),version,"EPUB",regenerated).status()).isEqualTo("READY");
        assertThat(files.findByAssetId(asset.getId())).filteredOn(f->"CONVERSION".equals(f.getPublicationPurpose())).singleElement().satisfies(current->{
            assertThat(current.getId()).isEqualTo(file.getId());
            assertThat(current.getContentHash()).isEqualTo(originalHash);
            assertThat(current.getMediaDetails().get(ConversionInputIdentity.KEY)).isNotEqualTo(oldFingerprint);
        });
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base+"/download"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
    }

    @Test void identicalDerivedReplayReusesFileAssociation() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"same bytes");
        var cmd=derivedCommand(input,target);
        verifiedPublication.publishFile(cmd,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        UUID id=files.findByAssetId(asset.getId()).get(0).getId();
        verifiedPublication.publishFile(cmd,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        assertThat(files.findByAssetId(asset.getId())).singleElement().extracting(AssetFile::getId).isEqualTo(id);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=?",Long.class,target.toString())).isEqualTo(1);
    }

    @Test void identicalAttachmentReplayKeepsSingleAssociationAndManualPrimary() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".jpg"),target=ROOT.resolve(UUID.randomUUID()+".jpg");
        Files.writeString(input,"fixture image bytes");
        var cmd=VfsSaveCommand.fromSandbox(input.toFile(),MediaCategory.IMAGE,AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,"cover.jpg");
        verifiedPublication.publishFile(cmd,sourceNode,target.toString(),publicationOwner(),attachmentHandler::savePublication);
        UUID original=attachments.findByAssetId(asset.getId()).get(0).getId();
        jdbc.update("UPDATE asset_attachments SET is_primary=false WHERE id=?",original);
        verifiedPublication.publishFile(cmd,sourceNode,target.toString(),publicationOwner(),attachmentHandler::savePublication);
        assertThat(attachments.findByAssetId(asset.getId())).singleElement().satisfies(row->{
            assertThat(row.getId()).isEqualTo(original);assertThat(row.getIsPrimary()).isFalse();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=?",Long.class,target.toString())).isEqualTo(1);
    }

    @Test void ownedGeneratedTargetUpdatesBytesAndStableAssociation() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"old bytes");var cmd=derivedCommand(input,target);
        verifiedPublication.publishFile(cmd,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        String oldHash=files.findByAssetId(asset.getId()).get(0).getContentHash();
        UUID stableId=files.findByAssetId(asset.getId()).get(0).getId();
        Files.writeString(input,"new bytes");
        verifiedPublication.publishFile(cmd,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        assertThat(Files.readString(target)).isEqualTo("new bytes");
        var current=files.findById(stableId).orElseThrow();
        assertThat(current.getContentHash()).isEqualTo(DigestUtil.computeContentHash(input)).isNotEqualTo(oldHash);
        assertThat(current.getPublicationState()).isEqualTo("VALID");
        assertThat(files.findByAssetId(asset.getId())).hasSize(1);
    }

    @Test void failedGeneratedUpdateCannotDownloadAndRetryRepairsSameRecord() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"first bytes");var command=derivedCommand(input,target);
        var context=publicationOwner();verifiedPublication.publishFile(command,sourceNode,target.toString(),context,fileHandler::savePublication);
        var original=files.findByAssetId(asset.getId()).get(0);
        var requested=VfsFile.builder().remotePath(target.toString()).storageNodeId(sourceNode.getId()).providerType("LOCAL").build();
        Path download=managedReads.borrow(sourceNode,requested).orElseThrow();
        var broken=new PublicationRecordWriter() {

            public void savePublication(VfsSaveCommand command,VfsFile file,PublicationOwner ctx){fileHandler.savePublication(command,file,ctx);files.flush();throw new IllegalStateException("fixture update rollback");}
        };
        Files.writeString(input,"latest generated bytes");
        assertThatThrownBy(()->verifiedPublication.publishFile(command,sourceNode,target.toString(),context,broken)).hasMessage("fixture update rollback");
        var failed=files.findById(original.getId()).orElseThrow();
        assertThat(failed.getPublicationState()).isEqualTo("UPDATE_FAILED");
        assertThat(failed.getContentHash()).isEqualTo(original.getContentHash());
        assertThatThrownBy(()->managedReads.borrow(sourceNode,requested)).isInstanceOf(IllegalStateException.class);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/vfs/proxy")
                .param("uri","local://"+sourceNode.getId()+"/"+target))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        assertThat(Files.readString(download)).isEqualTo("first bytes");
        verifiedPublication.publishFile(command,sourceNode,target.toString(),context,fileHandler::savePublication);
        assertThat(files.findById(original.getId()).orElseThrow().getPublicationState()).isEqualTo("VALID");
        Path latest=managedReads.borrow(sourceNode,requested).orElseThrow();
        try { assertThat(Files.readString(latest)).isEqualTo("latest generated bytes"); }
        finally { temporaryFiles.releaseFile(latest);temporaryFiles.releaseFile(download); }
        assertThat(files.findByAssetId(asset.getId())).hasSize(1);
    }

    @Test void externalChangeIsNotMistakenForOurInterruptedGeneratedUpdate() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"initial bytes");var command=derivedCommand(input,target);
        String initialHash=DigestUtil.computeContentHash(input);
        verifiedPublication.publishFile(command,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        Files.writeString(target,"externally replaced bytes");Files.writeString(input,"new generated bytes");
        assertThatThrownBy(()->verifiedPublication.publishFile(command,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.executor.VerifiedFilePublication.ExistingTargetProtectedException.class);
        assertThat(Files.readString(target)).isEqualTo("externally replaced bytes");
        assertThat(files.findByAssetId(asset.getId())).singleElement().extracting(AssetFile::getContentHash)
                .isEqualTo(initialHash);
    }

    @Test void missingGeneratedObjectCanBeRebuiltWithoutDuplicatingItsRecord() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"initial generated bytes");var command=derivedCommand(input,target);
        verifiedPublication.publishFile(command,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        UUID id=files.findByAssetId(asset.getId()).get(0).getId();
        Files.delete(target);Files.writeString(input,"rebuilt from managed body");
        verifiedPublication.publishFile(command,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        assertThat(Files.readString(target)).isEqualTo("rebuilt from managed body");
        assertThat(files.findByAssetId(asset.getId())).singleElement().satisfies(file->{
            assertThat(file.getId()).isEqualTo(id);
            assertThat(file.getContentHash()).isEqualTo(DigestUtil.computeContentHash(input));
            assertThat(file.getPublicationState()).isEqualTo("VALID");
        });
    }

    @Test void missingPhysicalObjectDoesNotAuthorizeWritingAnotherWorksAddress() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"another works generated bytes");var command=derivedCommand(input,target);
        verifiedPublication.publishFile(command,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        UUID id=files.findByAssetId(asset.getId()).get(0).getId();
        Files.delete(target);
        var other=assets.saveAndFlush(Asset.builder().title("另一作品").mediaType("BOOK").build());
        var context=new PublicationOwner(other.getId(),null,null,null,Set.of());
        assertThatThrownBy(()->verifiedPublication.publishFile(command,sourceNode,target.toString(),context,fileHandler::savePublication))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.executor.VerifiedFilePublication.ExistingTargetProtectedException.class);
        assertThat(Files.exists(target)).isFalse();
        assertThat(files.findById(id).orElseThrow().getPublicationState()).isEqualTo("VALID");
        assertThat(files.findByAssetId(other.getId())).isEmpty();
    }

    @Test void originalCopyPreservesSourceAndSameLocationCanBeReused() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".txt"),target=ROOT.resolve(UUID.randomUUID()+".txt");
        Files.writeString(input,"copy original");
        var cmd=VfsSaveCommand.fromUri("local://"+sourceNode.getId()+"/"+input,MediaCategory.BOOK,AssetRole.ORIGINAL_SOURCE,
                TargetEntityType.ASSET_FILE,"book.txt",SourceFileAction.COPY);
        verifiedPublication.publishFile(cmd,sourceNode,input.toString(),publicationOwner(),fileHandler::savePublication);
        verifiedPublication.publishFile(cmd,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        assertThat(Files.readString(input)).isEqualTo("copy original");
        assertThat(Files.readString(target)).isEqualTo("copy original");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=? AND source='SOURCE_MOVE'",Long.class,input.toString())).isZero();
    }

    @Test void derivedVfsPublicationNeverRenamesItsSource() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"vfs derived");
        var cmd=VfsSaveCommand.fromUri("local://"+sourceNode.getId()+"/"+input,MediaCategory.BOOK,AssetRole.EPUB_CONVERTED,
                TargetEntityType.ASSET_FILE,"book.epub");
        verifiedPublication.publishFile(cmd,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        assertThat(Files.readString(input)).isEqualTo("vfs derived");
        assertThat(Files.readString(target)).isEqualTo("vfs derived");
    }

    @Test void uncommittedOuterTransactionCannotPublishDerivedBytes() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"outer transaction");
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->
                verifiedPublication.publishFile(derivedCommand(input,target),sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("独立提交");
        assertThat(Files.exists(target)).isFalse();
    }

    @Test void publicationDatabaseConstraintFailureIsObservedBeforeRetainingTarget() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(input,"constraint rollback");
        PublicationRecordWriter broken=new PublicationRecordWriter() {

            public void savePublication(VfsSaveCommand cmd,VfsFile file,PublicationOwner context){
                fileHandler.savePublication(cmd,file,context);files.flush();
                jdbc.update("UPDATE asset_files SET file_name=NULL WHERE asset_id=?",asset.getId());
            }
        };
        assertThatThrownBy(()->verifiedPublication.publishFile(derivedCommand(input,target),sourceNode,target.toString(),publicationOwner(),broken))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(files.findByAssetId(asset.getId())).isEmpty();
        UUID intent=latestPublicationIntent(target);
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,intent)).isEqualTo("PENDING");
        assertThat(resourceCleanup.reclaim(intent)).isTrue();assertThat(Files.exists(input)).isTrue();
    }

    @Test void publicationReservationProtectsUploadFromOldPendingCleanupAndMove() throws Exception {
        Path input=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub"),moveSource=ROOT.resolve(UUID.randomUUID()+".txt");
        Files.writeString(input,"reserved upload");Files.writeString(moveSource,"other move bytes");
        UUID stale=jdbc.queryForObject("INSERT INTO trash_files(id,storage_node_id,file_path,file_size,source,status,expected_content_hash,created_at) VALUES(gen_random_uuid(),?,?,?,?,'PENDING',?,now()) RETURNING id",
                UUID.class,sourceNode.getId(),target.toString(),Files.size(input),"MANAGED_ARTIFACT",DigestUtil.computeContentHash(input));
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        PublicationRecordWriter waiting=new PublicationRecordWriter(){

            public void savePublication(VfsSaveCommand cmd,VfsFile file,PublicationOwner context){
                entered.countDown();
                try{if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("test gate timeout");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException("test gate interrupted");}
                fileHandler.savePublication(cmd,file,context);
            }
        };
        try {
            var future=pool.submit(()->verifiedPublication.publishFile(derivedCommand(input,target),sourceNode,target.toString(),publicationOwner(),waiting));
            try {
                assertThat(entered.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(Files.readString(target)).isEqualTo("reserved upload");
                assertThat(resourceCleanup.reclaim(stale)).isFalse();
                assertThatThrownBy(()->movePublication.publishFile(moveCommand(moveSource,target),sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication))
                        .isInstanceOf(IllegalStateException.class).hasMessageContaining("正在发布");
                assertThat(Files.readString(moveSource)).isEqualTo("other move bytes");
            } finally {release.countDown();}
            future.get(15,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(resourceCleanup.reclaim(stale)).isFalse();
            assertThat(files.findByAssetId(asset.getId())).hasSize(1);
        } finally {release.countDown();pool.shutdownNow();pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS);}
    }
    StorageNode sourceNode;
    Asset asset;
    @Autowired com.unifiedmedia.cms.product.ProductService productService;
    @Autowired com.unifiedmedia.cms.pipeline.reprocess.ReprocessService conversions;
    @Autowired BookFormatDownloadService formatDownloads;
    @Autowired com.unifiedmedia.cms.product.BookConversionWorkflow conversionWorkflow;
    @Autowired com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor conversionExecutor;
    @Autowired BookConversionRefreshQueue conversionRefresh;
    @Autowired BookConversionRefreshWorker conversionRefreshWorker;

    @Test void sharedMetadataEditsCoalesceAndRefreshOnlyAlreadyGeneratedFormats() throws Exception {
        var version=save(input("第一章\n自动更新仍从正式正文读取。"));
        var sibling=save(input("第一章\n没有转换的另一个版本。"));
        var initial=conversions.convert(asset.getId(),version,"EPUB");
        conversionExecutor.executeRun(initial.runId());awaitConversion(initial.runId());
        var existing=files.findByAssetId(asset.getId()).stream().filter(f->version.equals(f.getContentVersionId())
                && "CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        editRefreshTitle(version,"第一次修改");editRefreshTitle(version,"最终修改");
        editRefreshTitle(sibling,"另一个版本修改");
        assertThat(jdbc.queryForObject("SELECT requested FROM book_conversion_refresh WHERE version_id=?",Long.class,version)).isEqualTo(3L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_conversion_refresh WHERE version_id=?",Long.class,sibling)).isZero();
        conversionRefreshWorker.drain();
        UUID refresh=jdbc.queryForObject("SELECT run_id FROM book_conversion_refresh WHERE version_id=?",UUID.class,version);
        awaitConversion(refresh);conversionRefreshWorker.drain();
        assertThat(jdbc.queryForObject("SELECT handled=requested FROM book_conversion_refresh WHERE version_id=?",Boolean.class,version)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE content_version_id=?",Long.class,version)).isEqualTo(2L);
        assertThat(files.findById(existing.getId())).isPresent();
        try(var zip=new java.util.zip.ZipFile(existing.getRemotePath())) {
            assertThat(new String(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).contains("另一个版本修改");
        }
        assertThat(files.findByAssetId(asset.getId()).stream().filter(f->sibling.equals(f.getContentVersionId())
                && "CONVERSION".equals(f.getPublicationPurpose()))).isEmpty();
        conversionRefreshWorker.drain();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE content_version_id=?",Long.class,version)).isEqualTo(2L);
    }

    @Test void refreshIntentRollsBackWithEditAndUnconsumedFieldChangesDoNotGenerate() throws Exception {
        var version=save(input("第一章\n回滚不能留下更新请求。"));
        var initial=conversions.convert(asset.getId(),version,"EPUB");
        conversionExecutor.executeRun(initial.runId());awaitConversion(initial.runId());
        String title=versions.findById(version).orElseThrow().getTitleOverride();
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->{
            var owner=assets.lockContentOwner(asset.getId()).orElseThrow();
            var update=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();update.setTitle("不能提交的书名");
            versionMetadata.update(versionMetadata.explicit(owner,version),update);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(versions.findById(version).orElseThrow().getTitleOverride()).isEqualTo(title);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_conversion_refresh WHERE version_id=?",Long.class,version)).isZero();
        new TransactionTemplate(manager).executeWithoutResult(s->{
            var owner=assets.lockContentOwner(asset.getId()).orElseThrow();
            var update=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();update.setRating(new java.math.BigDecimal("8.5"));
            versionMetadata.update(versionMetadata.explicit(owner,version),update);
        });
        conversionRefreshWorker.drain();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_conversion_refresh WHERE version_id=?",Long.class,version)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE content_version_id=?",Long.class,version)).isEqualTo(1L);
    }

    @Test void refreshDuringQueuedConversionReusesRunThenObservesLatestInputs() throws Exception {
        var version=save(input("第一章\n更新请求不能制造并发转换。"));
        var initial=conversions.convert(asset.getId(),version,"EPUB");
        conversionExecutor.executeRun(initial.runId());awaitConversion(initial.runId());
        var queued=conversions.convert(asset.getId(),version,"EPUB");
        editRefreshTitle(version,"排队后最新资料");
        conversionRefreshWorker.drain();
        assertThat(jdbc.queryForObject("SELECT run_id FROM book_conversion_refresh WHERE version_id=?",UUID.class,version)).isEqualTo(queued.runId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE content_version_id=?",Long.class,version)).isEqualTo(2L);
        conversionExecutor.executeRun(queued.runId());awaitConversion(queued.runId());conversionRefreshWorker.drain();
        assertThat(formatDownloads.status(asset.getId(),version,"EPUB",queued.runId()).status()).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT handled=requested FROM book_conversion_refresh WHERE version_id=?",Boolean.class,version)).isTrue();
    }

    @Test void failedAutomaticRefreshKeepsEditAndDoesNotLoop() throws Exception {
        var version=save(input("第一章\n失败不回滚用户修改。"));
        var initial=conversions.convert(asset.getId(),version,"EPUB");
        conversionExecutor.executeRun(initial.runId());awaitConversion(initial.runId());
        var queued=conversions.convert(asset.getId(),version,"EPUB");
        editRefreshTitle(version,"失败后保留的资料");conversionRefreshWorker.drain();
        jdbc.update("UPDATE pipeline_runs SET status='FAILED' WHERE id=?",queued.runId());
        jdbc.update("UPDATE pipeline_tasks SET status='FAILED' WHERE run_id=?",queued.runId());
        conversionRefreshWorker.drain();conversionRefreshWorker.drain();
        assertThat(versions.findById(version).orElseThrow().getTitleOverride()).isEqualTo("失败后保留的资料");
        assertThat(jdbc.queryForObject("SELECT failure_code FROM book_conversion_refresh WHERE version_id=?",String.class,version)).isEqualTo("CONVERSION_FAILED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_tasks WHERE content_version_id=?",Long.class,version)).isEqualTo(2L);
        var retry=conversions.convert(asset.getId(),version,"EPUB");
        conversionExecutor.executeRun(retry.runId());awaitConversion(retry.runId());conversionRefreshWorker.drain();
        assertThat(conversionRefresh.view(version).status()).isEqualTo("UPDATED");
        assertThat(conversionRefresh.view(version).failureCode()).isNull();
    }

    private void editRefreshTitle(UUID version,String title) {
        var current=versions.findById(version).orElseThrow();
        service.updateVersionMetadata(asset.getId(),version,new BookContentService.VersionMetadataUpdate(
                current.getRowVersion(),title,current.getSummaryOverride(),current.getCoverAttachmentId()));
    }

    @Test void selectingSharedCoverRefreshesExistingEpubWithoutCreatingMissingSiblingFormat() throws Exception {
        var version=save(input("第一章\n已生成文件随后改封面。"));
        var sibling=save(input("第一章\n兄弟版本保持独立。"));
        var initial=conversions.convert(asset.getId(),version,"EPUB");
        conversionExecutor.executeRun(initial.runId());awaitConversion(initial.runId());
        Path imagePath=ROOT.resolve("auto-cover-"+UUID.randomUUID()+".png");
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(4,6,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",imagePath.toFile());
        var image=cover(imagePath);
        new TransactionTemplate(manager).executeWithoutResult(s->
                versionImages.selectCover(assets.lockContentOwner(asset.getId()).orElseThrow(),version,image.getId()));
        conversionRefreshWorker.drain();
        UUID run=jdbc.queryForObject("SELECT run_id FROM book_conversion_refresh WHERE version_id=?",UUID.class,version);
        awaitConversion(run);conversionRefreshWorker.drain();
        var generated=files.findByAssetId(asset.getId()).stream().filter(f->version.equals(f.getContentVersionId())
                && "CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        try(var zip=new java.util.zip.ZipFile(generated.getRemotePath())) {
            assertThat(zip.getInputStream(zip.getEntry("OEBPS/cover.png")).readAllBytes()).isEqualTo(Files.readAllBytes(imagePath));
        }
        assertThat(versions.findById(sibling).orElseThrow().getCoverAttachmentId()).isEqualTo(image.getId());
        assertThat(files.findByAssetId(asset.getId())).noneMatch(f->sibling.equals(f.getContentVersionId()) && "CONVERSION".equals(f.getPublicationPurpose()));
        assertThat(conversionRefresh.view(version).status()).isEqualTo("UPDATED");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/{id}/content-versions",asset.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[?(@.id=='"+version+"')].conversionRefresh.status").value(org.hamcrest.Matchers.contains("UPDATED")));
    }

    @Test void conversionAssemblyIsReadOnlyAndDoesNotRewriteVersionMetadata() throws Exception {
        var version=save(input("第一章\n转换仅消费已保存的资料。"));
        var before=versions.findById(version).orElseThrow();
        long revision=before.getRowVersion();String title=before.getTitleOverride();
        var result=conversions.convert(asset.getId(),version,"EPUB");
        conversionExecutor.executeRun(result.runId());awaitConversion(result.runId());
        var after=versions.findById(version).orElseThrow();
        assertThat(after.getRowVersion()).isEqualTo(revision);
        assertThat(after.getTitleOverride()).isEqualTo(title);
        assertThat(conversionRefresh.view(version)).isNull();
    }

    @Test void formatDownloadFingerprintDescribesExecutionInputsNotEarlierSubmissionMetadata() throws Exception {
        var version=save(input("第一章\n排队后修改资料也应使用实际执行输入。"));
        var pending=formatDownloads.prepare(asset.getId(),version,"EPUB");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"title\":\"排队后修改的书名\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        conversionExecutor.executeRun(pending.runId());awaitConversion(pending.runId());
        assertThat(formatDownloads.status(asset.getId(),version,"EPUB",pending.runId()).status()).isEqualTo("READY");
        var file=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        try(var zip=new java.util.zip.ZipFile(file.getRemotePath())) {
            assertThat(new String(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).contains("排队后修改的书名");
        }
    }

    @Autowired com.unifiedmedia.cms.content.cover.CoverStyleSettingsService coverStyleSettings;
    @Autowired com.unifiedmedia.cms.content.cover.BookCoverRenderer coverRenderer;
    @Autowired com.unifiedmedia.cms.plugin.NodeDefaultSettingsService nodeDefaults;

    @Test void productFreezesSourceGlobalDefaultsWithoutNetworkAndLaterChangesDoNotAlterRun() throws Exception {
        Path source=ROOT.resolve("global-source-"+UUID.randomUUID()+".txt");Files.writeString(source,"第一章\n配置快照不发起来源请求。");
        var savedPriority=jdbc.queryForList("SELECT setting_value FROM app_settings WHERE setting_key='organizer_source_priorities'",String.class);
        jdbc.update("DELETE FROM app_settings WHERE setting_key='organizer_source_priorities'");
        try {
        nodeDefaults.save("douban-scraper","DoubanScraperNode",Map.of("sourcePriority",77));
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("默认值冻结",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",true)));
        var run=runs.findById(submitted.runId()).orElseThrow();
        var original=run.getBookPlan();
        assertThat(original.toString()).contains("sourcePriority=77");
        nodeDefaults.save("douban-scraper","DoubanScraperNode",Map.of("sourcePriority",-9));
        assertThat(runs.findById(run.getId()).orElseThrow().getBookPlan()).isEqualTo(original);
        var next=productService.createJob("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("新默认值",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",true)));
        var nextRun=internetRunService.createRun(next.id(),RunTriggerType.MANUAL);
        assertThat(nextRun.getBookPlan().toString()).contains("sourcePriority=-9");
        nodeDefaults.save("douban-scraper","DoubanScraperNode",Map.of());
        // Do not dispatch either run: freezing configuration never requires a source request.
        } finally {
            jdbc.update("DELETE FROM app_settings WHERE setting_key='organizer_source_priorities'");
            if(!savedPriority.isEmpty())regressionSettings.saveSetting("organizer_source_priorities",new com.fasterxml.jackson.databind.ObjectMapper().readValue(savedPriority.get(0),Map.class));
        }
    }
    @Autowired BookConversionCoverService conversionCovers;

    @Test void conversionUsesFrozenCommonStyleAndDetectsLaterDefaultChanges() throws Exception {
        var previous = coverStyleSettings.configuration();
        var previousPlugins=imagePluginSettings(true);
        var common = new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.CLASSIC,
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.INK);
        var selected = new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.TOP_CENTER,
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.SAND);
        try {
            coverStyleSettings.saveConfiguration(new com.unifiedmedia.cms.content.cover.CoverStyleSettingsService.Configuration(selected, null));
            var version = save(input("第一章\n封面配置必须真正进入转换。"));
            var description = service.describe(asset.getId(), version);
            byte[] expected = coverRenderer.render(description.metadata().title(), description.metadata().author(), version, selected);
            var pending = conversions.convert(asset.getId(), version, "EPUB");
            assertThat(runs.findById(pending.runId()).orElseThrow().getBookOperation().toString())
                    .contains("conversionCoverLayout", "TOP_CENTER", "SAND");
            // Change global configuration while the Run is queued: it must keep the submitted choice.
            coverStyleSettings.saveConfiguration(new com.unifiedmedia.cms.content.cover.CoverStyleSettingsService.Configuration(common, null));
            conversionExecutor.executeRun(pending.runId()); awaitConversion(pending.runId());
            var file = files.findByAssetId(asset.getId()).stream().filter(f -> version.equals(f.getContentVersionId())
                    && "CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
            try (var zip = new java.util.zip.ZipFile(file.getRemotePath())) {
                assertThat(zip.getInputStream(zip.getEntry("OEBPS/cover.png")).readAllBytes()).isEqualTo(expected);
            }
            assertThat(formatDownloads.status(asset.getId(), version, "EPUB", pending.runId()).status()).isEqualTo("OUTDATED");
            var next = formatDownloads.prepare(asset.getId(), version, "EPUB");
            conversionExecutor.executeRun(next.runId()); awaitConversion(next.runId());
            assertThat(formatDownloads.status(asset.getId(), version, "EPUB", next.runId()).status()).isEqualTo("READY");
            assertThat(files.findByAssetId(asset.getId()).stream().filter(f -> version.equals(f.getContentVersionId())
                    && "CONVERSION".equals(f.getPublicationPurpose())).toList()).hasSize(1);
            // This phase produces a conversion input, not a fake formal library attachment.
            assertThat(versions.findById(version).orElseThrow().getCoverAttachmentId()).isNull();
        } finally { coverStyleSettings.saveConfiguration(previous);productService.saveOrganizerSettings(previousPlugins); }
    }

    @Test void singleDownloadOverrideIsFrozenAndDoesNotChangeGlobalDefaults() throws Exception {
        var original = coverStyleSettings.configuration();
        var version = save(input("第一章\n单次下载只覆盖此次配置。"));
        var selected = new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.TOP_CENTER,
                com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.FOREST);
        var metadata = service.describe(asset.getId(), version).metadata();
        var expected = coverRenderer.render(metadata.title(), metadata.author(), version, selected);
        var pending = formatDownloads.prepare(asset.getId(), version, "EPUB", selected);
        conversionExecutor.executeRun(pending.runId()); awaitConversion(pending.runId());
        assertThat(coverStyleSettings.configuration()).isEqualTo(original);
        assertThat(runs.findById(pending.runId()).orElseThrow().getBookOperation().toString())
                .contains("TOP_CENTER", "FOREST");
        assertThat(formatDownloads.status(asset.getId(), version, "EPUB", pending.runId(), selected).status()).isEqualTo("READY");
        var download = formatDownloads.download(asset.getId(), version, "EPUB", selected);
        try (var zip = new java.util.zip.ZipFile(download.copy().toFile())) {
            assertThat(zip.getInputStream(zip.getEntry("OEBPS/cover.png")).readAllBytes()).isEqualTo(expected);
        } finally { temporaryFiles.releaseFile(download.copy()); }
        // Controller query options use the same validation, not just service tests.
        String path = "/api/assets/" + asset.getId() + "/content-versions/" + version + "/formats/EPUB";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path + "/status")
                .param("runId", pending.runId().toString()).param("coverLayout", "TOP_CENTER").param("coverPalette", "FOREST"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("READY"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path + "/status")
                .param("runId", pending.runId().toString()).param("coverLayout", "TOP_CENTER"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertThat(formatDownloads.prepare(asset.getId(), version, "EPUB", selected).status()).isEqualTo("READY");
    }

    @Test void organizerPublishesDefaultCoverThroughExistingChainAndCleansItWithVersion() throws Exception {
        Path source=ROOT.resolve("《无封面真实流程》测试作者-"+UUID.randomUUID()+".txt");
        String text="书名：无封面真实流程\n作者：测试作者\n第一章 开始\n正文一。\n第二章 继续\n正文二。";
        Files.writeString(source,text);
        var submitted=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("默认封面闭环",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",true)));
        jobService.executeRun(submitted.runId());
        assertThat(runs.findById(submitted.runId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        var task=tasks.findByJobIdOrderByCreatedAtAsc(submitted.jobId()).get(0);
        var version=versions.findById(task.getContentVersionId()).orElseThrow();
        assertThat(version.getCoverAttachmentId()).isNotNull();
        var image=attachments.findById(version.getCoverAttachmentId()).orElseThrow();
        assertThat(image.getAttachmentRole()).isEqualTo("COVER");
        assertThat(image.getGeneratedCover()).isTrue();
        Path imagePath=Path.of(image.getRelativePath());
        assertThat(javax.imageio.ImageIO.read(imagePath.toFile())).isNotNull();
        assertThat(image.getContentHash()).isEqualTo(DigestUtil.computeContentHash(imagePath));
        assertThat(files.findByAssetId(task.getAssetId())).noneMatch(f->"EPUB".equals(f.getMediaFormat()));
        assertThat(version.getLockedFields()).doesNotContain("coverUrl");
        var again=jobService.startRun(submitted.jobId());jobService.executeRun(again.getId());
        assertThat(runs.findById(again.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(versions.findById(version.getId()).orElseThrow().getCoverAttachmentId()).isEqualTo(image.getId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM version_attachments WHERE version_id=?",Integer.class,version.getId())).isEqualTo(1);
        assertThat(conversionCovers.describe(task.getAssetId(),version.getId()).generated()).isTrue();
        new TransactionTemplate(manager).executeWithoutResult(s->
                versionImages.selectCover(assets.lockContentOwner(task.getAssetId()).orElseThrow(),version.getId(),image.getId()));
        assertThat(conversionCovers.describe(task.getAssetId(),version.getId()).generated()).isFalse();
        assetService.deleteAsset(task.getAssetId());
        UUID cleanupId=jdbc.queryForObject("SELECT id FROM trash_files WHERE file_path=? AND status='PENDING'",UUID.class,imagePath.toString());
        assertThat(resourceCleanup.reclaim(cleanupId)).isTrue();
        assertThat(Files.exists(imagePath)).isFalse();
        assertThat(Files.readString(source)).isEqualTo(text);
    }

    @Test void epubUsesSharedWorkCoverAndManualRemovalInvalidatesGeneratedFile() throws Exception {
        var version=save(input("第一章\n实际封面转换测试。"));
        var sibling=save(input("第一章\n另一版本不能借用此封面。"));
        Path pngPath=ROOT.resolve("conversion-"+UUID.randomUUID()+".png");
        var bytes=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(3,4,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",bytes);
        byte[] png=bytes.toByteArray();Files.write(pngPath,png);
        var image=cover(pngPath);
        new TransactionTemplate(manager).executeWithoutResult(s->
                versionImages.selectCover(assets.lockContentOwner(asset.getId()).orElseThrow(),version,image.getId()));
        var pending=conversions.convert(asset.getId(),version,"EPUB");
        conversionExecutor.executeRun(pending.runId());awaitConversion(pending.runId());
        assertThat(formatDownloads.status(asset.getId(),version,"EPUB",pending.runId()).status()).isEqualTo("READY");
        var generated=files.findByAssetId(asset.getId()).stream().filter(f->version.equals(f.getContentVersionId()) && "CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        try(var zip=new java.util.zip.ZipFile(generated.getRemotePath())) {
            assertThat(zip.getInputStream(zip.getEntry("OEBPS/cover.png")).readAllBytes()).isEqualTo(png);
            assertThat(new String(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).contains("properties=\"cover-image\"");
        }
        assertThat(versions.findById(sibling).orElseThrow().getCoverAttachmentId()).isEqualTo(image.getId());
        new TransactionTemplate(manager).executeWithoutResult(s->
                versionImages.selectCover(assets.lockContentOwner(asset.getId()).orElseThrow(),version,null));
        assertThat(formatDownloads.status(asset.getId(),version,"EPUB",pending.runId()).status()).isEqualTo("OUTDATED");
        var refresh=conversions.convert(asset.getId(),version,"EPUB");
        conversionExecutor.executeRun(refresh.runId());awaitConversion(refresh.runId());
        generated=files.findById(generated.getId()).orElseThrow();
        try(var zip=new java.util.zip.ZipFile(generated.getRemotePath())) {
            // No generator is enabled: removing the shared cover must not synthesize another.
            assertThat(zip.getEntry("OEBPS/cover.png")).isNull();
            assertThat(zip.getEntry("OEBPS/chapter1.xhtml")).isNotNull();
        }
        assertThat(Files.readAllBytes(pngPath)).isEqualTo(png);
    }

    @Test void formatDownloadGeneratesReusesRefreshesAndRepairsMissingEpubWithoutRescraping() throws Exception {
        var i=input("第一章\n格式下载消费正式内容。");var version=save(i);
        Files.delete(Path.of(i.file().getRemotePath()));
        String base="/api/assets/"+asset.getId()+"/content-versions/"+version+"/formats/EPUB";
        UUID runId=prepareFormatDownload(base);
        awaitConversion(runId);
        var file=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        UUID fileId=file.getId(); long jobsBefore=jobs.count();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base+"/prepare"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("READY"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.fileId").value(fileId.toString()));
        assertThat(formatDownloads.status(asset.getId(), version, "EPUB", runId).fileId()).isEqualTo(fileId);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/assets/{assetId}/content-versions/{versionId}/convert", asset.getId(), version)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"format\":\"EPUB\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("READY"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.fileId").value(fileId.toString()));
        assertThat(jobs.count()).isEqualTo(jobsBefore);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/api/assets/{assetId}/reader-source/{fileId}/{name}", asset.getId(), fileId, file.getFileName()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(Files.readAllBytes(Path.of(file.getRemotePath()))));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base+"/download"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control","no-store"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(Files.readAllBytes(Path.of(file.getRemotePath()))));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"title\":\"下载时最新书名\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base+"/download"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        UUID refreshed=prepareFormatDownload(base);awaitConversion(refreshed);
        assertThat(files.findById(fileId)).isPresent();
        try(var zip=new java.util.zip.ZipFile(file.getRemotePath())) {
            assertThat(new String(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).contains("下载时最新书名");
        }
        Files.delete(Path.of(file.getRemotePath()));
        UUID repaired=prepareFormatDownload(base);awaitConversion(repaired);
        assertThat(files.findById(fileId)).isPresent();assertThat(Files.isRegularFile(Path.of(file.getRemotePath()))).isTrue();
        assertThat(service.load(asset.getId(),version).document().content()).isEqualTo(i.doc().content());
        assertThat(runs.findById(repaired).orElseThrow().getBookOperation().toString()).doesNotContain("ScraperNode","FileSourceNode");
    }

    @Test void formatDownloadReusesActualLoadedMetadataFingerprintEvenAfterFormalBodyIsMissing() throws Exception {
        var version=save(input("第一章\n已有转换结果可独立下载。"));
        String base="/api/assets/"+asset.getId()+"/content-versions/"+version+"/formats/EPUB";
        UUID runId=prepareFormatDownload(base);awaitConversion(runId);
        var file=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        Files.delete(body(version));long before=jobs.count();
        assertThat(formatDownloads.prepare(asset.getId(),version,"EPUB").status()).isEqualTo("READY");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base+"/download"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(Files.readAllBytes(Path.of(file.getRemotePath()))));
        assertThat(jobs.count()).isEqualTo(before);
    }

    @Test void formatDownloadAttachesToExistingTaskAndStatusNeverRetriesFailures() throws Exception {
        var version=save(input("第一章\n等待和失败不能偷偷重建任务。"));
        long jobsBefore=jobs.count();
        var first=java.util.concurrent.CompletableFuture.supplyAsync(()->formatDownloads.prepare(asset.getId(),version,"EPUB"));
        var second=formatDownloads.prepare(asset.getId(),version,"EPUB");
        var parallel=first.get(15,java.util.concurrent.TimeUnit.SECONDS);
        assertThat(parallel.runId()).isEqualTo(second.runId());
        assertThat(List.of(parallel.dispatchRequired(), second.dispatchRequired())).containsExactlyInAnyOrder(true, false);
        var pending=parallel.dispatchRequired() ? parallel : second;
        long before=jobs.count();
        assertThat(before).isEqualTo(jobsBefore+1);
        var same=formatDownloads.prepare(asset.getId(),version,"EPUB");
        assertThat(same.runId()).isEqualTo(pending.runId());assertThat(same.dispatchRequired()).isFalse();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/assets/{assetId}/content-versions/{versionId}/convert", asset.getId(), version)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"format\":\"EPUB\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.runId").value(pending.runId().toString()));
        jdbc.update("UPDATE pipeline_runs SET status='FAILED' WHERE id=?",pending.runId());
        for (int n=0;n<3;n++) assertThat(formatDownloads.status(asset.getId(),version,"EPUB",pending.runId()).status()).isEqualTo("FAILED");
        assertThat(jobs.count()).isEqualTo(before);
        assertThatThrownBy(()->formatDownloads.status(UUID.randomUUID(),version,"EPUB",pending.runId())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->formatDownloads.prepare(asset.getId(),version,"PDF")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void formatDownloadRejectedDispatchConvergesTaskAndAllowsExplicitNewPreparation() throws Exception {
        var version=save(input("第一章\n拒绝派发不可留下永远等待的任务。"));
        var pending=formatDownloads.prepare(asset.getId(),version,"EPUB");
        UUID taskId=formatDownloads.dispatchTask(pending.runId());
        boolean accepted=conversionExecutor.dispatch("start",pending.runId(),taskId,()-> {
            throw new org.springframework.core.task.TaskRejectedException("fixture dispatcher unavailable");
        });
        assertThat(accepted).isFalse();assertThat(tasks.findById(taskId).orElseThrow().getStatus()).isEqualTo("FAILED");
        assertThat(formatDownloads.status(asset.getId(),version,"EPUB",pending.runId()).status()).isEqualTo("FAILED");
        var retry=formatDownloads.prepare(asset.getId(),version,"EPUB");
        assertThat(retry.dispatchRequired()).isTrue();assertThat(retry.runId()).isNotEqualTo(pending.runId());
    }

    @Test void formatDownloadRejectsDamagedExistingOutputWithoutDeletingOrServingWrongBytes() throws Exception {
        var version=save(input("第一章\n损坏产物不能作为可用下载。"));
        String base="/api/assets/"+asset.getId()+"/content-versions/"+version+"/formats/EPUB";
        UUID runId=prepareFormatDownload(base);awaitConversion(runId);
        var file=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        Files.writeString(Path.of(file.getRemotePath()),"externally replaced bytes");long before=jobs.count();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base+"/prepare"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(base+"/download"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        assertThat(Files.readString(Path.of(file.getRemotePath()))).isEqualTo("externally replaced bytes");
        assertThat(jobs.count()).isEqualTo(before);
    }

    UUID prepareFormatDownload(String base) throws Exception {
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(base+"/prepare"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("WAITING")).andReturn();
        return UUID.fromString(new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString()).get("runId").asText());
    }
    void awaitConversion(UUID runId) {
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->
                assertThat(runs.findById(runId).orElseThrow().getStatus().name()).isEqualTo("SUCCESS"));
    }

    @Test void firstIndependentEpubConversionUsesManagedVersionAndDownloadsWithoutSource() throws Exception {
        var i=input("第一章\n首次转换只消费正式内容。");var version=save(i);
        Files.delete(Path.of(i.file().getRemotePath()));
        var currentOwner=assets.findById(asset.getId()).orElseThrow();
        currentOwner.setAutomationLocked(true);assets.saveAndFlush(currentOwner);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"title\":\"首次转换最新书名\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/assets/{asset}/content-versions/{version}/convert",asset.getId(),version)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"format\":\"EPUB\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        UUID runId=UUID.fromString(new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString()).get("runId").asText());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->assertThat(runs.findById(runId).orElseThrow().getStatus().name()).isEqualTo("SUCCESS"));
        var generated=files.findByAssetId(asset.getId()).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).toList();
        assertThat(generated).hasSize(1);
        var file=generated.get(0);
        assertThat(file.getContentVersionId()).isEqualTo(version);
        assertThat(Path.of(file.getRemotePath())).startsWith(ROOT.resolve("managed"));
        try(var zip=new java.util.zip.ZipFile(file.getRemotePath())) {
            assertThat(new String(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).contains("首次转换最新书名");
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/vfs/proxy")
                .param("uri","local://"+file.getStorageNodeId()+"/"+file.getRemotePath()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(Files.readAllBytes(Path.of(file.getRemotePath()))));
        assertThat(runs.findById(runId).orElseThrow().getGraphDefinitionSnapshot()).isNull();
        assertThat(runs.findById(runId).orElseThrow().getBookOperation()).containsKey("conversion");
        assertThat(tasks.findAll().stream().filter(t->runId.equals(t.getRunId()))).singleElement().extracting(PipelineTask::getContentVersionId).isEqualTo(version);
        assertThat(service.load(asset.getId(),version).document().content()).isEqualTo(i.doc().content());
    }

    @Test void independentConversionRejectsDuplicateActiveWorkWrongVersionAndUnsupportedFormat() throws Exception {
        var version=save(input("第一章\n待转换的正式内容。"));
        var submitted=conversions.convert(asset.getId(),version,"EPUB");
        long jobCount=jobs.count(),runCount=runs.count();
        assertThatThrownBy(()->conversions.convert(asset.getId(),version,"EPUB")).isInstanceOf(IllegalStateException.class);
        for (var body:List.of("{\"format\":\"PDF\"}","{\"format\":\"EPUB\"}")) {
            UUID owner=body.contains("PDF") ? asset.getId() : UUID.randomUUID();
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                            "/api/assets/{asset}/content-versions/{version}/convert",owner,version)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        }
        assertThat(jobs.count()).isEqualTo(jobCount);assertThat(runs.count()).isEqualTo(runCount);
        assertThat(submitted.runId()).isNotNull();
        assertThat(files.findByAssetId(asset.getId())).hasSize(1);
    }

    @Test void missingFormalBodyCannotUseChangedOriginalAsAnotherEdition() throws Exception {
        var i=input("第一章\n原件仍在，但变化后的内容不能替换旧版本。");var version=save(i);
        Files.delete(body(version));long jobCount=jobs.count(),runCount=runs.count();
        Files.writeString(Path.of(i.file().getRemotePath()),"不同作品的内容");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/assets/{asset}/content-versions/{version}/convert",asset.getId(),version)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"format\":\"EPUB\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        assertThat(jobs.count()).isEqualTo(jobCount);assertThat(runs.count()).isEqualTo(runCount);
        assertThat(Files.readString(Path.of(i.file().getRemotePath()))).isEqualTo("不同作品的内容");
    }

    @Test void manualRegenerationHasRealRunUsesLatestMetadataAndKeepsFileIdentityWithoutSource() throws Exception {
        var i=input("第一章\n只读取正式正文，不重新搜索。");var version=save(i);
        Path generated=ROOT.resolve(UUID.randomUUID()+".epub"),target=ROOT.resolve(UUID.randomUUID()+".epub");
        Files.writeString(generated,"old generated bytes");
        var ctx=publicationOwner(version);
        var generatedCommand=VfsSaveCommand.fromSandbox(generated.toFile(),MediaCategory.BOOK,AssetRole.CONVERTED_DOCUMENT,
                TargetEntityType.ASSET_FILE,target.getFileName().toString()).withTargetRelativePath(target.getFileName().toString());
        verifiedPublication.publishFile(generatedCommand,sourceNode,target.toString(),ctx,fileHandler::savePublication);
        var original=files.findAllByRemotePathAndStorageNodeId(target.toString(),sourceNode.getId()).get(0);
        Files.delete(Path.of(i.file().getRemotePath()));
        // Body registration updates selectedContentVersionId. Do not merge the pre-registration fixture
        // back over that authority merely to set the automation lock.
        asset=assets.findById(asset.getId()).orElseThrow();
        asset.setAutomationLocked(true);assets.saveAndFlush(asset);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"title\":\"重新生成用最新书名\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/assets/{asset}/files/{file}/reprocess",asset.getId(),original.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        UUID runId=UUID.fromString(new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString()).get("runId").asText());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->assertThat(runs.findById(runId).orElseThrow().getStatus().name()).isEqualTo("SUCCESS"));
        var refreshed=files.findById(original.getId()).orElseThrow();
        assertThat(refreshed.getRemotePath()).isEqualTo(original.getRemotePath());
        assertThat(refreshed.getContentVersionId()).isEqualTo(version);
        try(var zip=new java.util.zip.ZipFile(target.toFile())) {
            String opf=new String(zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertThat(opf).contains("重新生成用最新书名");
        }
        assertThat(runs.findById(runId).orElseThrow().getGraphDefinitionSnapshot()).isNull();
        assertThat(runs.findById(runId).orElseThrow().getBookOperation()).containsKey("conversion");
        assertThat(tasks.findAll().stream().filter(t->runId.equals(t.getRunId()))).singleElement().extracting(PipelineTask::getContentVersionId).isEqualTo(version);
    }

    @Test void organizerSubmissionSavesOnlyManagedContentThroughRealExecutor() throws Exception {
        organizerRun(false);
    }
    @Test void organizerReadonlyInputStillSavesLibraryWithoutCopyingOrMovingSource() throws Exception {
        sourceNode.setIsReadonly(true);nodes.saveAndFlush(sourceNode);
        organizerRun(true);
    }
    void organizerRun(boolean readonly) throws Exception {
        Path input=Files.createDirectory(ROOT.resolve("organizer-input-"+UUID.randomUUID()));
        String title=readonly ? "只读来源整理测试" : "整理闭环测试";
        Path source=input.resolve(title+".txt");
        String text="书名："+title+"\n作者：试用作者\n第一章 初见\n这是正常流程的正文。\n第二章 再会\n第二章的正文。\n";
        Files.writeString(source,text);
        Path unsupported=input.resolve("不是当前读入格式.pdf"); Files.writeString(unsupported,"%PDF-1.4\n");
        var body=Map.of("input",Map.of("storageNodeId",sourceNode.getId().toString(),"path",input.toString()),
                "options",Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,
                        "policyMode","custom","retries",5,"exhausted","continue"));
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/products/novel-organizer/start")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(body)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        var json=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsByteArray());
        assertThat(json.get("warnings").size()).isEqualTo(1);
        assertThat(json.get("warnings").get(0).asText()).contains("当前不支持的图书输入格式");
        UUID runId=UUID.fromString(json.get("runId").asText());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()-> {
            assertThat(runs.findById(runId).orElseThrow().getStatus().name()).isIn("SUCCESS","WARN");
        });
        var task=tasks.findAll().stream().filter(t->runId.equals(t.getRunId())).findFirst().orElseThrow();
        assertThat(tasks.findAll().stream().filter(t->runId.equals(t.getRunId()))).hasSize(1);
        assertThat(Files.readString(unsupported)).isEqualTo("%PDF-1.4\n");
        assertThat(task.getContentVersionId()).isNotNull();
        assertThat(Files.readString(source)).isEqualTo(text);
        var loaded=service.load(task.getAssetId(),task.getContentVersionId());
        assertThat(loaded.document().content()).isEqualTo(text);
        assertThat(loaded.chapters().chapters()).hasSize(2);
        assertThat(assets.findById(task.getAssetId()).orElseThrow().getTitle()).isEqualTo(title);
        var produced=files.findByAssetId(task.getAssetId());
        assertThat(produced).singleElement().satisfies(file -> {
            assertThat(file.getPublicationPurpose()).isEqualTo("BOOK_DOCUMENT");
            assertThat(file.getStorageNodeId()).isNotEqualTo(sourceNode.getId());
        });
        assertThat(runs.findById(runId).orElseThrow().getBookPlan().toString()).doesNotContain("TxtToEpubNode","out_primary_candidate");
        assertThat(runs.findById(runId).orElseThrow().getSourceFileActionSnapshot()).isEqualTo("NONE");
        assertThat(jobs.findById(task.getJobId()).orElseThrow().getSourceFileAction()).isEqualTo("NONE");
        long fileCount=produced.size();
        var repeat=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/pipeline/jobs/{id}/start",task.getJobId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
        UUID repeatId=UUID.fromString(new com.fasterxml.jackson.databind.ObjectMapper().readTree(repeat.getResponse().getContentAsString()).get("runId").asText());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()->assertThat(runs.findById(repeatId).orElseThrow().getStatus().name()).isIn("SUCCESS","WARN"));
        assertThat(files.findByAssetId(task.getAssetId())).hasSize((int)fileCount);
        var repeatTask=tasks.findAll().stream().filter(t->repeatId.equals(t.getRunId())).findFirst().orElseThrow();
        assertThat(repeatTask.getContentVersionId()).isEqualTo(task.getContentVersionId());
        if(!readonly) {
            String newText="书名：这是另一部作品\n作者：另一位作者\n第一章 新的开始\n完全不同的正文。\n第二章 新的故事\n新的第二章。\n";
            Files.writeString(source,newText);
            int previousAttempt=repeatTask.getCurrentAttemptNo();
            var retryResponse=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/pipeline/tasks/{id}/retry",repeatTask.getId()))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andReturn();
            UUID newRun=UUID.fromString(new com.fasterxml.jackson.databind.ObjectMapper().readTree(retryResponse.getResponse().getContentAsString()).path("runId").asText());
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30)).untilAsserted(()-> {
                assertThat(tasks.findByRunIdOrderByCreatedAtAsc(newRun)).hasSize(1);
                var current=tasks.findByRunIdOrderByCreatedAtAsc(newRun).get(0);
                assertThat(current.getStatus()).isIn("SUCCESS","WARN");
                assertThat(current.getContentVersionId()).isNotNull().isNotEqualTo(task.getContentVersionId());
            });
            var current=tasks.findByRunIdOrderByCreatedAtAsc(newRun).get(0);
            assertThat(tasks.findById(repeatTask.getId()).orElseThrow().getCurrentAttemptNo()).isEqualTo(previousAttempt);
            assertThat(current.getAssetId()).isNotEqualTo(task.getAssetId());
            assertThat(service.load(current.getAssetId(),current.getContentVersionId()).document().content()).isEqualTo(newText);
            assertThat(service.load(task.getAssetId(),task.getContentVersionId()).document().content()).isEqualTo(text);
            assertThat(current.getId()).isNotEqualTo(repeatTask.getId());
            assertThat(current.getInputContentHash()).isEqualTo(DigestUtil.computeContentHash(source));
            assertThat(Files.readString(source)).isEqualTo(newText);
        }
        Files.delete(source); // Only this test's own input: formal content must remain usable.
        assertThat(service.load(task.getAssetId(),task.getContentVersionId()).document().content()).isEqualTo(text);
        assertThat(runs.findById(runId).orElseThrow().getJobConfigsSnapshot().toString()).contains("retries=5");
        var snapshot=runs.findById(runId).orElseThrow().getJobConfigsSnapshot();
        assertThat(snapshot).containsEntry(PipelineKeys.PREFERRED_OUTPUT_DIRECTORY,ROOT.resolve("managed").toString());
        UUID resourceNode=UUID.fromString(snapshot.get(PipelineKeys.PREFERRED_OUTPUT_STORAGE_NODE_ID).toString());
        assertThat(resourceNode).isEqualTo(produced.get(0).getStorageNodeId());
        assertThat(snapshot.get(PipelineKeys.PRODUCT_OPTIONS).toString()).doesNotContain("sourceAction","generation.epub");
    }

    @Test void organizerRejectsRemovedConversionAndTransferOptionsWithoutCreatingJobs() throws Exception {
        var i=input("书名：旧配置拒绝测试\n第一章\n正文。");
        long beforeJobs=jobs.count(), beforeRuns=runs.count();
        for (var option:List.of(Map.<String,Object>of("sourceAction","MOVE"),Map.<String,Object>of("generation.epub",true))) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/products/novel-organizer/start")
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of(
                            "input",Map.of("storageNodeId",sourceNode.getId(),"path",ROOT.toString()),"options",option))))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        }
        assertThat(jobs.count()).isEqualTo(beforeJobs);assertThat(runs.count()).isEqualTo(beforeRuns);
        assertThat(Files.readString(Path.of(i.file().getRemotePath()))).isEqualTo(i.doc().content());
    }

    @Test void organizerMissingDirectoryCreatesNoJobOrRun() throws Exception {
        long beforeJobs=jobs.count(), beforeRuns=runs.count();
        assertThatThrownBy(()->productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),ROOT.resolve("not-created").toString()),
                Map.of()))).isInstanceOf(IllegalArgumentException.class);
        assertThat(jobs.count()).isEqualTo(beforeJobs); assertThat(runs.count()).isEqualTo(beforeRuns);
    }
    @Test void sharedWorkIdentityEditUpdatesAllBodyConversionsAndSurvivesReplay() throws Exception {
        var inputA=input("第一章\n原版的正式正文");
        var first=save(inputA,Map.of("title",FieldValue.of("原版标题",Confidence.HIGH),
                "author",FieldValue.of(List.of("作者甲","作者乙"),Confidence.HIGH),
                "summary",FieldValue.of("原版简介",Confidence.HIGH),
                "publisher",FieldValue.of("原版出版社",Confidence.HIGH)));
        var second=save(input("第一章\n译本的正式正文"),Map.of(
                "title",FieldValue.of("译本标题",Confidence.HIGH),"author",FieldValue.of("译本署名",Confidence.HIGH),
                "summary",FieldValue.of("译本简介",Confidence.HIGH),"language",FieldValue.of("en",Confidence.HIGH)));
        var secondBefore=service.describe(asset.getId(),second);
        String secondFingerprint=ConversionInputIdentity.epub(secondBefore.bodyHash(),secondBefore.chapters(),secondBefore.metadata());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("""
                    {"title":"人工版标题","summary":"人工版简介","originalTitle":"Original title",
                     "tagline":"版本短简介","publishYear":2026,"publisher":"人工出版社",
                     "creators":[{"name":"人工署名","role":"AUTHOR"}]}
                    """))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var firstFields=service.describe(asset.getId(),first).metadata().fields();
        assertThat(firstFields.get("title").value()).isEqualTo("人工版标题");
        assertThat(firstFields.get("author").value()).isEqualTo("人工署名");
        assertThat(firstFields.get("originalTitle").value()).isEqualTo("Original title");
        assertThat(firstFields.get("publishYear").value()).isEqualTo(2026);
        var after=service.describe(asset.getId(),second);
        assertThat(after.metadata().fields().get("title").value()).isEqualTo("人工版标题");
        assertThat(ConversionInputIdentity.epub(after.bodyHash(),after.chapters(),after.metadata())).isNotEqualTo(secondFingerprint);
        assertThat(after.bodyHash()).isEqualTo(secondBefore.bodyHash());
        assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
        assertThat(assetService.getAssetDetail(asset.getId()).getAsset().getTitle()).isEqualTo("人工版标题");
        assertThat(assetService.getAsset(asset.getId()).orElseThrow().getTitle()).isEqualTo("人工版标题");
        assertThat(assetService.getAssetDetail(asset.getId()).getCreators()).extracting(c->c.getName()).contains("人工署名").doesNotContain("译本署名");
        assertThat(assetService.getAllAssetSummaries()).filteredOn(a->a.getId().equals(asset.getId())).singleElement()
                .satisfies(a->{assertThat(a.getTitle()).isEqualTo("人工版标题");assertThat(a.getAuthors()).isEqualTo("人工署名");});
        assertThat(save(inputA,Map.of("title",FieldValue.of("原版标题",Confidence.HIGH),
                "author",FieldValue.of(List.of("作者甲","作者乙"),Confidence.HIGH),
                "summary",FieldValue.of("原版简介",Confidence.HIGH),"publisher",FieldValue.of("原版出版社",Confidence.HIGH)))).isEqualTo(first);
        assertThat(service.describe(asset.getId(),first).metadata().fields().get("title").value()).isEqualTo("人工版标题");
        service.select(asset.getId(),second);
        var selected=assetService.getAssetDetail(asset.getId());
        assertThat(selected.getAsset().getTitle()).isEqualTo("人工版标题");
        assertThat(selected.getCreators()).extracting(c->c.getName()).contains("人工署名").doesNotContain("译本署名");
        assertThat(selected.getBookDetail().getPublisher()).isEqualTo("人工出版社");
    }

    @Test void correctionAdoptsTargetWorkMetadataWithoutPollutingItWithWrongBookFields() throws Exception {
        var incoming=save(input("第一章\n需要纠正的正文"),Map.of("publisher",FieldValue.of("错误出版社",Confidence.HIGH),
                "subtitle",FieldValue.of("错误副标题",Confidence.HIGH),"seriesName",FieldValue.of("错误系列",Confidence.HIGH),
                "rating",FieldValue.of("1.5",Confidence.HIGH),"extraData",FieldValue.of(Map.of("wrongNote","错书扩展"),Confidence.HIGH),
                "tags",FieldValue.of(List.of("错书标签"),Confidence.HIGH),"categories",FieldValue.of(List.of("错书分类"),Confidence.HIGH),
                "creators",FieldValue.of(List.of(Map.of("name","错误编者","role","EDITOR")),Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source","wrong-fixture","identifier","wrong-id")),Confidence.HIGH)));
        var target=assets.saveAndFlush(Asset.builder().title("目标初始标题").mediaType("BOOK").build());
        var targetInput=input("第一章\n目标已有的正文");
        var targetVersion=service.store(target.getId(),targetInput.file(),targetInput.doc(),targetInput.catalog(),
                ResolvedMetadata.of(Map.of("title",FieldValue.of("正确名称",Confidence.HIGH),
                        "author",FieldValue.of("正确作者",Confidence.HIGH),"publisher",FieldValue.of("不能猜给另一个版本的出版社",Confidence.HIGH),
                        "tags",FieldValue.of(List.of("目标版本自己的标签"),Confidence.HIGH))));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                "/api/assets/{id}/content-versions/correction-targets",asset.getId()).param("search","正确作者"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].id").value(target.getId().toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].title").value("正确名称"));
        corrections.moveToExistingWork(asset.getId(),incoming,target.getId(),versions.findById(incoming).orElseThrow().getRowVersion());
        var copied=service.describe(target.getId(),incoming).metadata().fields();
        assertThat(copied.get("title").value()).isEqualTo("正确名称");
        assertThat(copied.get("author").value()).isEqualTo("正确作者");
        assertThat(copied.get("publisher").value()).isEqualTo("不能猜给另一个版本的出版社");
        assertThat(copied.get("tags").value()).isEqualTo(List.of("目标版本自己的标签"));
        assertThat(copied).doesNotContainKeys("subtitle","seriesName","rating","extraData","categories","creators","externalIds");
        assertThat(service.describe(target.getId(),targetVersion).metadata().fields().get("tags").value()).isEqualTo(List.of("目标版本自己的标签"));
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setTitle("目标版本之后的独立修改");
        assetService.updateAssetFull(target.getId(),edit);
        assertThat(service.describe(target.getId(),targetVersion).metadata().fields().get("title").value()).isEqualTo("目标版本之后的独立修改");
        assertThat(service.describe(target.getId(),incoming).metadata().fields().get("title").value()).isEqualTo("目标版本之后的独立修改");
        assertThat(service.describe(target.getId(),incoming).metadata().fields())
                .isEqualTo(service.describe(target.getId(),targetVersion).metadata().fields());
    }

    @Test void workDetailsStaySharedThroughBodySelectionAndReplayWithoutOverridingContentCounts() throws Exception {
        var common=details.saveAndFlush(BookDetail.builder().assetId(asset.getId()).subtitle("旧公共副标题")
                .seriesName("旧公共系列").rating(new java.math.BigDecimal("1.0"))
                .extraData(Map.of("commonOnly","不应带入新版本")).build());
        var inputA=input("第一章\n版本甲正文");
        Map<String,FieldValue> metadataA=Map.of("subtitle",FieldValue.of("甲副标题",Confidence.HIGH),
                "seriesName",FieldValue.of("甲系列",Confidence.HIGH),"seriesNumber",FieldValue.of("1.25",Confidence.HIGH),
                "totalBooks",FieldValue.of(20,Confidence.HIGH),"rating",FieldValue.of("8.8",Confidence.HIGH),
                "extraData",FieldValue.of(Map.of("editionNote",Map.of("text","甲注释")),Confidence.HIGH));
        var a=save(inputA,metadataA);
        var b=save(input("第一章\n版本乙正文"),Map.of("subtitle",FieldValue.of("乙副标题",Confidence.HIGH),
                "rating",FieldValue.of(9,Confidence.HIGH)));
        var bBefore=service.describe(asset.getId(),b).metadata().fields();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("""
                    {"subtitle":"人工副标题","seriesName":"人工系列","seriesNumber":2.5,"totalBooks":30,"rating":9.6,
                     "wordCount":999999,"chapterCount":9999}
                    """))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var edited=assetService.getAssetDetail(asset.getId()).getBookDetail();
        assertThat(edited.getSubtitle()).isEqualTo("人工副标题");
        assertThat(edited.getSeriesName()).isEqualTo("人工系列");
        assertThat(edited.getSeriesNumber()).isEqualByComparingTo("2.5");
        assertThat(edited.getTotalBooks()).isEqualTo(30);
        assertThat(edited.getRating()).isEqualByComparingTo("9.6");
        assertThat(edited.getWordCount()).isEqualTo((long)inputA.doc().nonWhitespaceCharCount());
        assertThat(edited.getChapterCount()).isEqualTo(1);
        assertThat(edited.getExtraData()).containsKey("editionNote").doesNotContainKey("commonOnly");
        var longTitle=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        longTitle.setSubtitle("较长的版本副标题".repeat(500));
        assetService.updateAssetFull(asset.getId(),longTitle);
        assertThat(assetService.getAssetDetail(asset.getId()).getBookDetail().getSubtitle()).isEqualTo(longTitle.getSubtitle());
        assertThat(details.findById(common.getId()).orElseThrow().getSubtitle()).isEqualTo("旧公共副标题");
        assertThat(service.describe(asset.getId(),b).metadata().fields().get("subtitle").value()).isEqualTo(longTitle.getSubtitle());
        assertThat(service.describe(asset.getId(),b).metadata().fields().get("rating").value().toString()).isEqualTo("9.6");
        assertThat(save(inputA,metadataA)).isEqualTo(a);
        assertThat(service.describe(asset.getId(),a).metadata().fields().get("subtitle").value()).isEqualTo(longTitle.getSubtitle());
        service.select(asset.getId(),b);
        var selected=assetService.getAssetDetail(asset.getId()).getBookDetail();
        assertThat(selected.getSubtitle()).isEqualTo(longTitle.getSubtitle());
        assertThat(selected.getSeriesName()).isEqualTo("人工系列");
        assertThat(selected.getSeriesNumber()).isEqualByComparingTo("2.5");
        assertThat(selected.getTotalBooks()).isEqualTo(30);
        assertThat(selected.getRating()).isEqualByComparingTo("9.6");
        assertThat(selected.getExtraData()).containsKey("editionNote").doesNotContainKey("commonOnly");
    }

    @Test void invalidDetailInputRollsBackWithoutAllocatingVersionOrChangingOtherVersions() throws Exception {
        var a=save(input("第一章\n已登记正文"),Map.of("rating",FieldValue.of("8.5",Confidence.HIGH)));
        long count=versions.count(),fileCount=files.count();
        var before=service.describe(asset.getId(),a).metadata().fields();
        var invalidInput=input("第一章\n不能登记的正文");
        assertThatThrownBy(()->save(invalidInput,Map.of("rating",FieldValue.of("invalid fixture value",Confidence.HIGH))))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("版本数值资料格式无效");
        assertThatThrownBy(()->save(invalidInput,Map.of("extraData",FieldValue.of(List.of("invalid"),Confidence.HIGH))))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("版本扩展资料格式无效");
        assertThat(versions.count()).isEqualTo(count);
        assertThat(files.count()).isEqualTo(fileCount);
        assertThat(service.describe(asset.getId(),a).metadata().fields()).isEqualTo(before);
    }

    @Test void workRelationsEditAndClearApplyToAllBodiesAndSurviveReplay() throws Exception {
        var inputA=input("第一章\n独立关联的正文甲");
        var metadataA=Map.of("tags",FieldValue.of(List.of("标签甲"),Confidence.HIGH),
                "categories",FieldValue.of(List.of("分类甲"),Confidence.HIGH),
                "creators",FieldValue.of(List.of(Map.of("name","编者甲","role","EDITOR")),Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source","fixture-a","identifier","a-1","url","https://example.com/a",
                        "metadata",Map.of("note","保留来源扩展"))),Confidence.HIGH));
        var a=save(inputA,metadataA);
        var b=save(input("第一章\n独立关联的正文乙"),Map.of("tags",FieldValue.of(List.of("标签乙"),Confidence.HIGH),
                "categories",FieldValue.of(List.of("分类乙"),Confidence.HIGH),
                "creators",FieldValue.of(List.of(Map.of("name","画师乙","role","ILLUSTRATOR")),Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source","fixture-b","identifier","b-1")),Confidence.HIGH)));
        var bBefore=service.describe(asset.getId(),b).metadata().fields();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("""
                    {"tagNames":["人工标签"],"categoryNames":["人工分类|BOOK"],
                     "creators":[{"name":"人工编者","role":"EDITOR"}],
                     "externalIds":[{"source":"fixture-a","identifier":"a-1"}]}
                    """))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var detail=assetService.getAssetDetail(asset.getId());
        assertThat(detail.getTags()).extracting(t->t.getName()).containsExactly("人工标签");
        assertThat(detail.getCategories()).extracting(c->c.getName()).containsExactly("人工分类");
        assertThat(detail.getCreators()).extracting(c->c.getName()).containsExactly("人工编者");
        assertThat(detail.getExternalIds()).singleElement().satisfies(e->{assertThat(e.getIdentifier()).isEqualTo("a-1");assertThat(e.getUrl()).isEqualTo("https://example.com/a");});
        assertThat(service.describe(asset.getId(),a).metadata().fields().get("externalIds").value().toString()).contains("保留来源扩展");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book_work_tags WHERE asset_id=?",Integer.class,asset.getId())).isEqualTo(1);
        assertThat(service.describe(asset.getId(),b).metadata().fields().get("tags").value()).isEqualTo(List.of("人工标签"));
        assertThat(save(inputA,metadataA)).isEqualTo(a);
        assertThat(assetService.getAssetDetail(asset.getId()).getTags()).extracting(t->t.getName()).containsExactly("人工标签");
        var clear=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();clear.setTagIds(List.of());clear.setCategoryIds(List.of());
        clear.setCreators(List.of());clear.setExternalIds(List.of());
        assetService.updateAssetFull(asset.getId(),clear);
        assertThat(service.describe(asset.getId(),a).metadata().fields()).doesNotContainKeys("tags","categories","creators","externalIds");
        service.select(asset.getId(),b);
        detail=assetService.getAssetDetail(asset.getId());
        assertThat(detail.getTags()).isEmpty();
        assertThat(detail.getCreators()).isEmpty();
        assertThat(detail.getExternalIds()).isEmpty();
        assertThat(assetService.getAllAssetSummaries()).filteredOn(s->s.getId().equals(asset.getId())).singleElement()
                .satisfies(s->{assertThat(s.getTagNames()).isNullOrEmpty();assertThat(s.getCategoryNames()).isNullOrEmpty();});
    }

    @Test void removingBodyPreservesWorkRelationsAndSharedDictionaries() throws Exception {
        var a=save(input("第一章\n共用字典版本甲"),Map.of("tags",FieldValue.of(List.of("共用标签"),Confidence.HIGH),
                "categories",FieldValue.of(List.of("共用分类"),Confidence.HIGH)));
        var b=save(input("第一章\n共用字典版本乙"),Map.of("tags",FieldValue.of(List.of("共用标签"),Confidence.HIGH),
                "categories",FieldValue.of(List.of("共用分类"),Confidence.HIGH)));
        service.removeVersion(asset.getId(),b);
        assertThat(versions.existsById(b)).isFalse();
        assertThat(versions.existsById(a)).isTrue();
        assertThat(assetService.getAssetDetail(asset.getId(),a).getCategories()).extracting(c->c.getName()).containsExactly("共用分类");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tags WHERE name='共用标签'",Integer.class)).isEqualTo(1);
        UUID tag=jdbc.queryForObject("SELECT id FROM tags WHERE name='共用标签'",UUID.class);
        UUID category=jdbc.queryForObject("SELECT id FROM categories WHERE name='共用分类' AND media_type='BOOK'",UUID.class);
        assertThat(assets.existsByTagId(tag)).isTrue();
        assertThat(assets.existsByCategoryId(category)).isTrue();
        assertThat(assetService.getAssetDetail(asset.getId()).getTags()).extracting(t->t.getName()).containsExactly("共用标签");
    }

    @Test void relatedWorksUseEffectiveAuthorsSeriesAndVisibleLibraryOnly() throws Exception {
        save(input("第一章\n关联资料入口"),Map.of("author",FieldValue.of(List.of("关联独立作者"),Confidence.HIGH),
                "seriesName",FieldValue.of("关联独立系列",Confidence.HIGH)));
        var sameAuthor=assets.saveAndFlush(Asset.builder().title("作者的另一本书").mediaType("BOOK").build());
        var authorInput=input("第一章\n作者另一本正文");
        service.store(sameAuthor.getId(),authorInput.file(),authorInput.doc(),authorInput.catalog(),ResolvedMetadata.of(Map.of(
                "author",FieldValue.of(List.of("关联独立作者"),Confidence.HIGH))));
        var series=assets.saveAndFlush(Asset.builder().title("系列的另一本书").mediaType("BOOK").build());
        details.saveAndFlush(BookDetail.builder().assetId(series.getId()).seriesName("关联独立系列").build());
        var hidden=assets.saveAndFlush(Asset.builder().title("未入库的临时记录").titleProvisional(true).mediaType("BOOK").build());
        details.saveAndFlush(BookDetail.builder().assetId(hidden.getId()).seriesName("关联独立系列").build());
        var video=assets.saveAndFlush(Asset.builder().title("其他媒体类型").mediaType("VIDEO").build());
        details.saveAndFlush(BookDetail.builder().assetId(video.getId()).seriesName("关联独立系列").build());
        var projected=assetService.getAllAssetSummaries().stream().filter(a->a.getId().equals(asset.getId())).findFirst().orElseThrow();
        assertThat(projected.getAuthorNames()).containsExactly("关联独立作者");assertThat(projected.getSeriesName()).isEqualTo("关联独立系列");
        var matches=assetService.getRecommendations(asset.getId(),10);
        assertThat(matches).extracting(r->r.getId()).containsExactly(series.getId(),sameAuthor.getId());
        assertThat(matches.get(0).getReasons()).singleElement().satisfies(r->assertThat(r.kind()).isEqualTo("SERIES"));
        assertThat(matches.get(1).getReasons()).singleElement().satisfies(r->assertThat(r.kind()).isEqualTo("AUTHOR"));
        assertThat(assetService.getRecommendations(hidden.getId(),10)).isEmpty();
    }

    @Test void recommendationUsesWorkTagsRegardlessOfSelectedBody() throws Exception {
        save(input("第一章\n推荐入口正文"),Map.of("tags",FieldValue.of(List.of("推荐共同标签"),Confidence.HIGH)));
        var target=assets.saveAndFlush(Asset.builder().title("旧公共目标名").mediaType("BOOK").build());
        var firstInput=input("第一章\n目标第一版本");
        service.store(target.getId(),firstInput.file(),firstInput.doc(),firstInput.catalog(),ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("被选用的目标版本名",Confidence.HIGH),"tags",FieldValue.of(List.of("推荐共同标签"),Confidence.HIGH))));
        var secondInput=input("第一章\n目标另一版本");
        UUID second=service.store(target.getId(),secondInput.file(),secondInput.doc(),secondInput.catalog(),ResolvedMetadata.of(Map.of(
                "title",FieldValue.of("无共同标签的目标版本",Confidence.HIGH),"tags",FieldValue.of(List.of("无关标签"),Confidence.HIGH))));
        assertThat(assetService.getRecommendations(asset.getId(),10)).filteredOn(r->r.getId().equals(target.getId())).singleElement()
                .satisfies(r->assertThat(r.getTitle()).isEqualTo("被选用的目标版本名"));
        service.select(target.getId(),second);
        assertThat(assetService.getRecommendations(asset.getId(),10)).filteredOn(r->r.getId().equals(target.getId())).singleElement()
                .satisfies(r->assertThat(r.getTitle()).isEqualTo("被选用的目标版本名"));
    }

    @Test void invalidRelationEditRollsBackAllFieldsAndNewDictionaryEntries() throws Exception {
        var a=save(input("第一章\n版本关联回滚"));
        var before=service.describe(asset.getId(),a).metadata().fields();
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setTitle("不应保存的标题");
        edit.setTagNames(List.of("应回滚的新标签"));edit.setCategoryIds(List.of(UUID.randomUUID().toString()));
        assertThatThrownBy(()->assetService.updateAssetFull(asset.getId(),edit)).isInstanceOf(IllegalArgumentException.class);
        assertThat(service.describe(asset.getId(),a).metadata().fields()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tags WHERE name='应回滚的新标签'",Integer.class)).isZero();
    }

    @Test void structuredContributorAndIdentifierInputUsesDedicatedVersionAuthorities() throws Exception {
        var id=save(input("第一章\n结构化来源关联"),Map.of("creators",FieldValue.of(List.of(
                Map.of("name","结构化作者","role","AUTHOR"),Map.of("name","结构化译者","role","TRANSLATOR"),
                Map.of("name","结构化编者","role","EDITOR")),Confidence.HIGH),
                "externalIds",FieldValue.of(List.of(Map.of("source","isbn13","identifier","fixture-isbn"),
                        Map.of("source","fixture","identifier","fixture-id")),Confidence.HIGH)));
        var fields=service.describe(asset.getId(),id).metadata().fields();
        assertThat(fields.get("author").value()).isEqualTo("结构化作者");
        assertThat(fields.get("translator").value()).isEqualTo("结构化译者");
        assertThat(fields.get("isbn").value()).isEqualTo("fixture-isbn");
        assertThat(fields.get("creators").value()).isEqualTo(List.of(Map.of("name","结构化编者","role","EDITOR")));
        assertThat(fields.get("externalIds").value().toString()).contains("fixture-id").doesNotContain("fixture-isbn");
        assertThat(assetService.getAssetDetail(asset.getId()).getCreators()).extracting(c->c.getName())
                .containsExactlyInAnyOrder("结构化作者","结构化译者","结构化编者");
    }

    @Test void missingSelectionCannotSilentlyWriteWorkFieldsInsteadOfAnExistingVersion() throws Exception {
        var id=save(input("第一章\n缺少选用指针的版本"));
        jdbc.update("UPDATE assets SET selected_content_version_id=NULL WHERE id=?",asset.getId());
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setTitle("不应写入公共资料的名称");
        assertThatThrownBy(()->assetService.updateAssetFull(asset.getId(),edit)).isInstanceOf(IllegalStateException.class)
                .hasMessage("作品选用版本缺失，请重新选用版本");
        assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
        service.select(asset.getId(),id);
        assertThat(assetService.getAssetDetail(asset.getId()).getAsset().getTitle()).isEqualTo("共同书名");
    }

    @org.junit.jupiter.api.AfterEach void stopBackgroundFixture(){org.springframework.test.util.ReflectionTestUtils.setField(watches,"backgroundEnabled",false);}
    @BeforeEach void seed(org.junit.jupiter.api.TestInfo info) {
        // Only real automation browser cases use the actual scheduler. Other lifecycle tests drive tick explicitly.
        boolean scheduled=info.getTestMethod().map(method->Set.of("automaticOrganizerActualBrowserCreatesNativeRuleAndPublishesNewFile",
                "manualExecutionActualBrowserKeepsPausedRuleAndPublishesExistingFiles").contains(method.getName())).orElse(false);
        if(scheduled)for(UUID id:jdbc.queryForList("SELECT id FROM organizer_directory_watches",UUID.class))watches.remove(id);
        // Previous tests deliberately leave paused manual requests. They must not run in this browser fixture.
        org.springframework.test.util.ReflectionTestUtils.setField(watches,"backgroundEnabled",scheduled);
        // This suite proves file/transaction behavior, not the host's production reserve margin.
        sourceNode=nodes.saveAndFlush(StorageNode.builder().name("隔离来源-"+UUID.randomUUID()).providerType("LOCAL")
                .connectionConfig("{}").autoSwitchThreshold(0L).build());
        asset=assets.saveAndFlush(Asset.builder().title("共同书名").summary("共同简介").mediaType("BOOK").build());
    }
    record Input(VfsFile file,BookDocument doc,ChapterCatalog catalog) { }
    Input richInput() throws Exception {
        Path path=ROOT.resolve(UUID.randomUUID()+".epub");
        var entries=new LinkedHashMap<String,byte[]>();
        var xml=Map.of(
                "mimetype","application/epub+zip",
                "META-INF/container.xml","<container><rootfiles><rootfile full-path='Book/book.opf'/></rootfiles></container>",
                "Book/book.opf","<package version='3.0' unique-identifier='uid' xmlns:dc='http://purl.org/dc/elements/1.1/'><metadata><dc:identifier id='uid'>rich-fixture</dc:identifier><dc:title>结构化实测</dc:title><dc:creator>作者</dc:creator><dc:language>zh</dc:language></metadata><manifest><item id='body' href='body.xhtml' media-type='application/xhtml+xml'/><item id='notes' href='notes.xhtml' media-type='application/xhtml+xml'/><item id='picture' href='image.png' media-type='image/png'/><item id='css' href='style.css' media-type='text/css'/></manifest><spine><itemref idref='body'/></spine></package>",
                "Book/body.xhtml","<html xmlns:epub='http://www.idpf.org/2007/ops'><head><title>第一章</title><link rel='stylesheet' href='style.css'/></head><body><h1>第一章</h1><p>保存完整正文<img src='image.png'/><a epub:type='noteref' href='notes.xhtml#note'>注释</a></p><table><tr><td>表格内容</td></tr></table></body></html>",
                "Book/notes.xhtml","<html xmlns:epub='http://www.idpf.org/2007/ops'><body><aside id='note' epub:type='footnote'>脚注内容</aside></body></html>",
                "Book/style.css","table { border: 1px solid; }");
        xml.forEach((key,value)->entries.put(key,value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        entries.put("Book/image.png",new byte[]{1,2,3,4});
        try(var zip=new java.util.zip.ZipOutputStream(Files.newOutputStream(path))) {
            for(var entry:entries.entrySet()){zip.putNextEntry(new java.util.zip.ZipEntry(entry.getKey()));zip.write(entry.getValue());zip.closeEntry();}
        }
        String hash=DigestUtil.computeContentHash(path);
        var parsed=com.unifiedmedia.cms.document.epub.EpubDocumentCodec.read(path);
        var document=parsed.document("rich.epub",new BookPackageReference(hash,Files.size(path),()->Files.newInputStream(path)));
        var file=VfsFile.builder().storageNodeId(sourceNode.getId()).providerType("LOCAL").format(MediaFormat.EPUB)
                .remotePath(path.toString()).localPath(path.toString()).fileName("rich.epub").contentHash(hash).build();
        return new Input(file,document,parsed.chapters(document));
    }

    @Test void richEpubRemainsIndependentOfOriginalAndExportsCurrentMetadataWithoutLosingResources() throws Exception {
        var input=richInput();byte[] original=Files.readAllBytes(Path.of(input.file().getRemotePath()));var version=save(input);
        var managed=files.findById(versions.findById(version).orElseThrow().getDocumentFileId()).orElseThrow();
        assertThat(managed.getContentEncoding()).isEqualTo("EPUB_PACKAGE_V1");assertThat(Files.readAllBytes(body(version))).isEqualTo(original);
        Files.delete(Path.of(input.file().getRemotePath()));
        var loaded=service.load(asset.getId(),version).document();assertThat(loaded.contentHash()).isEqualTo(input.doc().contentHash());assertThat(loaded.packageReference()).isNotNull();
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setContentVersionId(version);edit.setTitle("修改后的完整图书");edit.setSummary("最新简介");assetService.updateAssetFull(asset.getId(),edit);
        var conversion=conversions.convert(asset.getId(),version,"EPUB");conversionExecutor.executeRun(conversion.runId());awaitConversion(conversion.runId());
        var download=formatDownloads.download(asset.getId(),version,"EPUB");
        try(var before=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(original));var after=new java.util.zip.ZipFile(download.copy().toFile())) {
            java.util.zip.ZipEntry entry;while((entry=before.getNextEntry())!=null) {
                byte[] bytes=before.readAllBytes();if(List.of("Book/body.xhtml","Book/notes.xhtml","Book/style.css","Book/image.png").contains(entry.getName()))
                    assertThat(after.getInputStream(after.getEntry(entry.getName())).readAllBytes()).isEqualTo(bytes);
            }
            assertThat(new String(after.getInputStream(after.getEntry("Book/book.opf")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).contains("修改后的完整图书","最新简介");
        } finally {temporaryFiles.releaseFile(download.copy());}
    }

    @Test void richEpubMissingBodyRecoversOnlyExactPackageAndNeverAChangedIllustration() throws Exception {
        var input=richInput();var version=save(input);byte[] original=Files.readAllBytes(body(version));Files.delete(body(version));
        var recovered=resourceHealth.check(new ResourceHealthService.Ref(asset.getId(),version,versions.findById(version).orElseThrow().getDocumentFileId(),"BODY"),true);
        assertThat(recovered.state()).isEqualTo("AVAILABLE");assertThat(recovered.repaired()).isTrue();assertThat(Files.readAllBytes(body(version))).isEqualTo(original);
        Files.delete(body(version));Files.write(Path.of(input.file().getRemotePath()),new byte[]{99});
        var rejected=resourceHealth.check(new ResourceHealthService.Ref(asset.getId(),version,versions.findById(version).orElseThrow().getDocumentFileId(),"BODY"),true);
        assertThat(rejected.state()).isEqualTo("MISSING");assertThat(rejected.repaired()).isFalse();assertThat(Files.exists(body(version))).isFalse();
    }

    @Test void organizerAndLibraryScanKeepLongEpubTitlesApartFromProse() throws Exception {
        var base=Files.createTempDirectory(ROOT,"title-evidence-");
        var scanRoot=Files.createDirectory(base.resolve("scan"));
        var input=Files.createDirectory(base.resolve("input"));
        var output=Files.createDirectory(base.resolve("output"));
        String fullTitle="大明 - 朱元璋，朱棣与帝国的形成";
        String provenStem="大明 - 朱元璋与帝国的历史起点";
        String blurb="公告：欢迎收藏。";
        String summary="独立简介，同题名和正文分开。";
        var cases=List.of(List.of("大明.epub",fullTitle,fullTitle),
                List.of(provenStem+".epub",provenStem+" - "+blurb,provenStem));
        var providers=new HashMap<>(fixedPlugins.captureBookMetadata());
        var original=providers.get("jjwxc");
        var provider=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(provider.declaration()).thenReturn(original.plugin().declaration());
        org.mockito.Mockito.when(provider.sourceId()).thenReturn("jjwxc");
        var queries=new java.util.concurrent.CopyOnWriteArrayList<String>();
        org.mockito.Mockito.when(provider.lookup(org.mockito.ArgumentMatchers.any())).thenAnswer(call->{
            com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input request=call.getArgument(0);
            queries.add(request.title());
            return new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                    com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
        });
        providers.put("jjwxc",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability(original.pluginId(),original.version(),provider));
        org.mockito.Mockito.doReturn(Map.copyOf(providers)).when(fixedPlugins).captureBookMetadata();
        var options=Map.<String,Object>of("analysis.ai",false,"metadata.jjwxc",true,"metadata.douban",false);
        PipelineTask exported=null;
        for(var sample:cases){
            String expectedTitle=sample.get(2);
            Path source=titleEvidenceEpub(input.resolve(sample.get(0)),sample.get(1),summary,"整理测试正文");
            titleEvidenceEpub(scanRoot.resolve(sample.get(0)),sample.get(1),summary,"扫描测试正文");
            var organized=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                    "独立题名整理 "+sample.get(0),new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),source.toString()),
                    options,Map.of(),null,Map.of(),null,null,
                    new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),output.toString()),"COPY"));
            jobService.executeRun(organized.runId());
            var task=tasks.findByRunIdOrderByCreatedAtAsc(organized.runId()).get(0);
            assertThat(task.getStatus()).withFailMessage("%s",task.getErrorMessage()).isIn("SUCCESS","WARN");
            assertThat(task.getResultSummary()).containsEntry("title",expectedTitle);
            assertThat(assetService.getAssetDetail(task.getAssetId()).getEffectiveSummary()).isEqualTo(summary);
            assertThat(service.load(task.getAssetId(),task.getContentVersionId()).document().content()).contains("整理测试正文").doesNotContain(blurb);
            var copied=files.findByAssetId(task.getAssetId()).stream()
                    .filter(file->"ORIGINAL_SOURCE".equals(file.getMediaDetails().get("assetRole"))).findFirst().orElseThrow();
            assertThat(Path.of(copied.getRemotePath()).getParent().getFileName().toString())
                    .isEqualTo(expectedTitle);
            assertThat(DigestUtil.computeContentHash(Path.of(copied.getRemotePath()))).isEqualTo(DigestUtil.computeContentHash(source));
            exported=task;
        }
        assertThat(queries).containsExactly(fullTitle,provenStem);

        var ambiguous=titleEvidenceEpub(input.resolve("不相干文件名.epub"),"另一本作品 - "+blurb,summary,"不确定题名正文");
        var awaiting=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                "题名待裁决",new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),ambiguous.toString()),
                options,Map.of(),null,Map.of(),null,null,
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),output.toString()),"COPY"));
        jobService.executeRun(awaiting.runId());
        var pending=tasks.findByRunIdOrderByCreatedAtAsc(awaiting.runId()).get(0);
        assertThat(pending.getStatus()).isEqualTo("PENDING_ARBITRATION");
        assertThat(pending.getContentVersionId()).isNull();
        assertThat(queries).containsExactly(fullTitle,provenStem);

        var conversion=conversions.convert(exported.getAssetId(),exported.getContentVersionId(),"EPUB");
        conversionExecutor.executeRun(conversion.runId());awaitConversion(conversion.runId());
        var download=formatDownloads.download(exported.getAssetId(),exported.getContentVersionId(),"EPUB");
        var exportedPath=Files.createDirectory(base.resolve("exported")).resolve(provenStem+".epub");
        try{Files.copy(download.copy(),exportedPath);}finally{temporaryFiles.releaseFile(download.copy());}
        var reimport=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest(
                "导出 EPUB 重导",new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),exportedPath.toString()),options,Map.of()));
        jobService.executeRun(reimport.runId());
        var imported=tasks.findByRunIdOrderByCreatedAtAsc(reimport.runId()).get(0);
        assertThat(imported.getStatus()).withFailMessage("%s",imported.getErrorMessage()).isIn("SUCCESS","WARN");
        assertThat(assetService.getAssetDetail(imported.getAssetId()).getAsset().getTitle()).isEqualTo(provenStem);
        assertThat(assetService.getAssetDetail(imported.getAssetId()).getEffectiveSummary()).isEqualTo(summary);
        assertThat(service.load(imported.getAssetId(),imported.getContentVersionId()).document().content()).contains("整理测试正文");

        var library=reprocessLibraries.saveAndFlush(MediaLibrary.builder().name("题名扫描-"+UUID.randomUUID())
                .allowedMediaTypes(List.of("BOOK")).settings(Map.of()).metadataRetention("LONG_TERM")
                .localMetadataRoot(base.resolve("library-metadata").toString()).build());
        var sourceDir=reprocessLibraryDirectories.saveAndFlush(MediaLibraryDirectory.builder().libraryId(library.getId())
                .storageNodeId(sourceNode.getId()).rootPath(scanRoot.toString()).role("SOURCE").displayName("扫描来源").build());
        Files.copy(ambiguous,scanRoot.resolve(ambiguous.getFileName()));
        var scan=com.unifiedmedia.cms.library.LibraryScanTestSupport.runScan(jobService,scanJobs,library.getId(),sourceDir.getId(),
                null,"IN_PLACE","MANUAL");
        assertThat(scan.getStatus()).isEqualTo("PARTIAL");
        assertThat(runs.findById(scan.getPipelineRunId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.FAILED);
        var flagged=tasks.findByRunIdOrderByCreatedAtAsc(scan.getPipelineRunId()).stream()
                .filter(task->task.getFilePath().endsWith("不相干文件名.epub")).findFirst().orElseThrow();
        assertThat(flagged.getStatus()).isEqualTo("FAILED");
        assertThat(flagged.getErrorMessage()).contains("请用整理入口确认题名");
        assertThat(collectionQuery.browse(library.getId(),null))
                .extracting(com.unifiedmedia.cms.library.dto.LibraryViews.GroupSummary::title)
                .containsExactlyInAnyOrder(fullTitle,provenStem);
    }

    private static Path titleEvidenceEpub(Path path,String title,String summary,String text) throws Exception {
        var entries=Map.of(
                "mimetype","application/epub+zip",
                "META-INF/container.xml","<container><rootfiles><rootfile full-path=\"Book/book.opf\"/></rootfiles></container>",
                "Book/book.opf","""
                        <package version="3.0" unique-identifier="uid" xmlns:dc="http://purl.org/dc/elements/1.1/">
                        <metadata><dc:identifier id="uid">title-evidence</dc:identifier><dc:title>%s</dc:title>
                        <dc:creator>合成作者</dc:creator><dc:language>zh</dc:language><dc:description>%s</dc:description></metadata>
                        <manifest><item id="body" href="body.xhtml" media-type="application/xhtml+xml"/></manifest>
                        <spine><itemref idref="body"/></spine></package>
                        """.formatted(title,summary),
                "Book/body.xhtml","<html><head><title>第一章</title></head><body><h1>第一章</h1><p>"+text+"</p></body></html>");
        try(var zip=new java.util.zip.ZipOutputStream(Files.newOutputStream(path))){
            for(var entry:entries.entrySet()){
                zip.putNextEntry(new java.util.zip.ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return path;
    }

    @Test void normalOrganizerRoutesTxtAndRichEpubThroughSameManagedProductWithoutPublishingOriginals() throws Exception {
        var rich=richInput();Path folder=ROOT.resolve(UUID.randomUUID().toString());Files.createDirectory(folder);
        Files.copy(Path.of(rich.file().getRemotePath()),folder.resolve("rich.epub"));Files.writeString(folder.resolve("小说 作者：测试作者.txt"),"第一章\n正常TXT同时处理。");
        var submission=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("混合图书读取",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),folder.toString()),Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false),Map.of()));
        jobService.executeRun(submission.runId());awaitConversion(submission.runId());
        var completed=tasks.findAll().stream().filter(task->submission.runId().equals(task.getRunId())).toList();assertThat(completed).hasSize(2);
        for(var task:completed) {
            assertThat(task.getStatus()).isEqualTo("SUCCESS");assertThat(task.getContentVersionId()).isNotNull();
            var body=service.load(task.getAssetId(),task.getContentVersionId()).document();
            if(task.getFilePath().endsWith(".epub")){assertThat(body.packageReference()).isNotNull();assertThat(body.content()).contains("表格内容","脚注内容");}
            else assertThat(body.content()).contains("正常TXT同时处理");
            assertThat(files.findByAssetId(task.getAssetId())).noneMatch(file->"ORIGINAL_SOURCE".equals(file.getPublicationPurpose()));
        }
    }

    @Test void richEpubCrossPathReuseSkipsProcessingButChangedIllustrationRunsAgain() throws Exception {
        var input=richInput();
        var options=Map.<String,Object>of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false);
        var first=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("完整包首次整理",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),input.file().getRemotePath()),options,Map.of()));
        jobService.executeRun(first.runId());awaitConversion(first.runId());
        var firstTask=tasks.findByJobIdOrderByCreatedAtAsc(first.jobId()).get(0);
        assertThat(firstTask.getStatus()).isEqualTo("SUCCESS");
        Path alias=ROOT.resolve(UUID.randomUUID()+"-alias.epub");Files.copy(Path.of(input.file().getRemotePath()),alias);
        var second=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("完整包跨路径复用",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),alias.toString()),options,Map.of()));
        jobService.executeRun(second.runId());awaitConversion(second.runId());
        var reused=tasks.findByJobIdOrderByCreatedAtAsc(second.jobId()).get(0);
        assertThat(reused.getStatus()).isEqualTo("SUCCESS");assertThat(reused.getContentVersionId()).isEqualTo(firstTask.getContentVersionId());
        assertThat(reused.getContentVersionSnapshot()).containsEntry("reused",true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pipeline_task_node_logs WHERE task_id=? AND node_id<>'__precheck__'",Long.class,reused.getId())).isZero();
        Path changed=ROOT.resolve(UUID.randomUUID()+"-changed.epub");
        try(var zip=new java.util.zip.ZipFile(alias.toFile());var output=new java.util.zip.ZipOutputStream(Files.newOutputStream(changed))) {
            var entries=zip.entries();while(entries.hasMoreElements()) {var entry=entries.nextElement();output.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));
                try(var stream=zip.getInputStream(entry)){output.write(entry.getName().equals("Book/image.png")?new byte[]{9,8,7}:stream.readAllBytes());}output.closeEntry();}
        }
        var third=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("插图变化重新处理",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),changed.toString()),options,Map.of()));
        jobService.executeRun(third.runId());awaitConversion(third.runId());
        var processed=tasks.findByJobIdOrderByCreatedAtAsc(third.jobId()).get(0);
        assertThat(processed.getStatus()).isEqualTo("SUCCESS");assertThat(processed.getContentVersionId()).isNotEqualTo(firstTask.getContentVersionId());
        assertThat(processed.getContentVersionSnapshot()).doesNotContainKey("reused");
        assertThat(service.load(processed.getAssetId(),processed.getContentVersionId()).document().content()).isEqualTo(input.doc().content());
        assertThat(service.check(firstTask.getAssetId(),firstTask.getContentVersionId())).isEqualTo(ContentResourceException.State.AVAILABLE);
    }

    @Test void realEpubWithExistingCoverIgnoresCustomDefaultBackgroundAndPreservesItsPackage() throws Exception {
        var previous=coverStyleSettings.configuration();
        var background=coverBackgrounds.upload(new java.io.ByteArrayInputStream(backgroundUpload()),"实书背景优先级.png");
        try {
            coverStyleSettings.saveConfiguration(new com.unifiedmedia.cms.content.cover.CoverStyleSettingsService.Configuration(
                new com.unifiedmedia.cms.content.cover.CoverStyleSettings(
                    com.unifiedmedia.cms.content.cover.CoverStyleSettings.Layout.TOP_CENTER,
                    com.unifiedmedia.cms.content.cover.CoverStyleSettings.Palette.FOREST,background.id()),null));
            realEpubOrganizesThenConvertsFromManagedPackageWithEveryOriginalBodyResourceIntact();
            var task=tasks.findAll().stream().filter(row->row.getFilePath().endsWith("实书 导入.epub")).max(Comparator.comparing(PipelineTask::getCreatedAt)).orElseThrow();
            var image=attachments.findById(versions.findById(task.getContentVersionId()).orElseThrow().getCoverAttachmentId()).orElseThrow();
            assertThat(image.getGeneratedCoverBackgroundId()).isNull();
            assertThat(image.getGeneratedCoverLayout()).isNull();
        } finally {coverStyleSettings.saveConfiguration(previous);}
    }

    @Test void realEpubOrganizesThenConvertsFromManagedPackageWithEveryOriginalBodyResourceIntact() throws Exception {
        String configured=System.getenv("IT_REAL_EPUB");org.junit.jupiter.api.Assumptions.assumeTrue(configured!=null&&!configured.isBlank(),"需要只读实书路径IT_REAL_EPUB");
        Path original=Path.of(configured);String originalHash=DigestUtil.computeContentHash(original);
        Path copy=ROOT.resolve("实书 导入.epub");Files.copy(original,copy);
        var submission=productService.submit("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("实书 EPUB 正文导入-"+UUID.randomUUID(),
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),copy.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false)));
        jobService.executeRun(submission.runId());awaitConversion(submission.runId());
        var task=tasks.findAll().stream().filter(row->submission.runId().equals(row.getRunId())).findFirst().orElseThrow();assertThat(task.getStatus()).isEqualTo("SUCCESS");
        var version=task.getContentVersionId();assertThat(version).isNotNull();assertThat(DigestUtil.computeContentHash(body(version))).isEqualTo(originalHash);
        Files.delete(copy);assertThat(service.load(task.getAssetId(),version).document().packageReference()).isNotNull();
        var conversion=conversions.convert(task.getAssetId(),version,"EPUB");conversionExecutor.executeRun(conversion.runId());awaitConversion(conversion.runId());
        var downloaded=formatDownloads.download(task.getAssetId(),version,"EPUB");
        try(var before=new java.util.zip.ZipFile(original.toFile());var after=new java.util.zip.ZipFile(downloaded.copy().toFile())) {
            var declaredCoverPages=new HashSet<String>();
            for(var opf:Collections.list(before.entries()))if(opf.getName().endsWith(".opf")) {
                var packageXml=org.jsoup.Jsoup.parse(new String(before.getInputStream(opf).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8),"",org.jsoup.parser.Parser.xmlParser());
                for(var reference:packageXml.getElementsByTag("reference"))if(reference.attr("type").equals("cover"))
                    declaredCoverPages.add(java.net.URI.create("/"+opf.getName()).resolve(reference.attr("href")).normalize().getPath().substring(1));
            }
            int verified=0;
            for(var entry:Collections.list(before.entries()))if(!entry.isDirectory()&&!entry.getName().endsWith(".opf")&&!entry.getName().endsWith(".ncx")&&!entry.getName().equals("META-INF/signatures.xml")) {
                assertThat(after.getEntry(entry.getName())).isNotNull();
                try(var a=before.getInputStream(entry);var b=after.getInputStream(after.getEntry(entry.getName()))) {
                    byte[] oldBytes=a.readAllBytes(),newBytes=b.readAllBytes();
                    if(declaredCoverPages.contains(entry.getName())) {
                        var oldPage=org.jsoup.Jsoup.parse(new String(oldBytes,java.nio.charset.StandardCharsets.UTF_8));
                        var newPage=org.jsoup.Jsoup.parse(new String(newBytes,java.nio.charset.StandardCharsets.UTF_8));
                        assertThat(newPage.body().text()).as("封面页面只替换选用图片，不丢正文").isEqualTo(oldPage.body().text());
                        assertThat(newPage.getElementsByTag("img")).hasSameSizeAs(oldPage.getElementsByTag("img"));
                    } else assertThat(DigestUtil.computeBytesHash(newBytes)).as(entry.getName()).isEqualTo(DigestUtil.computeBytesHash(oldBytes));
                }
                verified++;
            }
            assertThat(verified).isGreaterThan(10);
        } finally {temporaryFiles.releaseFile(downloaded.copy());}
        assertThat(DigestUtil.computeContentHash(original)).isEqualTo(originalHash);
    }
    Input input(String text) throws Exception {
        var path=ROOT.resolve(UUID.randomUUID()+".txt"); Files.writeString(path,text);
        var doc=BookDocument.utf8(MediaFormat.TXT,"book.txt",text);
        var file=VfsFile.builder().storageNodeId(sourceNode.getId()).providerType("LOCAL")
                .remotePath(path.toString()).localPath(path.toString()).fileName("book.txt")
                .contentHash(DigestUtil.computeContentHash(path)).build();
        return new Input(file,doc,ChapterCatalog.of(doc.contentHash(),List.of(new ChapterInfo("第一章",1,0,null)),false));
    }
    UUID save(Input i) { return service.store(asset.getId(),i.file(),i.doc(),i.catalog(),ResolvedMetadata.of(Map.of("publisher",FieldValue.of("出版社甲",Confidence.HIGH)))); }

    @Test void confirmedWorkReusesExactCrossPathVersionAndAddsBothSources() throws Exception {
        String text="第一章\n相同正文与相同解读，仅来源地址不同。";
        var first=input(text);var second=input(text);
        var metadata=ResolvedMetadata.of(Map.of("title",FieldValue.of("确定作品",Confidence.HIGH),
                "author",FieldValue.of("确定作者",Confidence.HIGH),"publisher",FieldValue.of("同一出版社",Confidence.HIGH)));
        var version=service.store(asset.getId(),first.file(),first.doc(),first.catalog(),metadata);
        var before=versions.findById(version).orElseThrow();long revision=before.getRowVersion();
        long fileCount=files.count();
        var repeated=service.store(asset.getId(),second.file(),second.doc(),second.catalog(),metadata);
        assertThat(repeated).isEqualTo(version);assertThat(files.count()).isEqualTo(fileCount);
        assertThat(versions.findById(version).orElseThrow().getRowVersion()).isEqualTo(revision);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_source_bindings WHERE content_version_id=?",Integer.class,version)).isEqualTo(2);
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(version);
        Files.delete(body(version));
        assertThat(service.store(asset.getId(),second.file(),second.doc(),second.catalog(),metadata)).isEqualTo(version);
        assertThat(service.load(asset.getId(),version).document().content()).isEqualTo(text);
        var task=taskForAsset();
        assertThat(service.storeForTask(task.getId(),task.getRunId(),asset.getId(),second.file(),second.doc(),second.catalog(),metadata)).isEqualTo(version);
        assertThat(service.storeForTask(task.getId(),task.getRunId(),asset.getId(),second.file(),second.doc(),second.catalog(),metadata)).isEqualTo(version);
        var unknownAddress=input(text);
        assertThatThrownBy(()->service.storeForTask(task.getId(),task.getRunId(),asset.getId(),unknownAddress.file(),unknownAddress.doc(),unknownAddress.catalog(),metadata))
                .hasMessage("来源内容已变化，需要按新输入重新识别后登记");
    }

    @Test void sameHashDoesNotMergeDifferentEditionEvidenceOrWorks() throws Exception {
        String text="第一章\n相同正文不单独证明版本相同。";
        var a=input(text);var b=input(text);
        var first=ResolvedMetadata.of(Map.of("title",FieldValue.of("确定作品",Confidence.HIGH),"publisher",FieldValue.of("出版社甲",Confidence.HIGH)));
        var second=ResolvedMetadata.of(Map.of("title",FieldValue.of("确定作品",Confidence.HIGH),"publisher",FieldValue.of("出版社乙",Confidence.HIGH)));
        var one=service.store(asset.getId(),a.file(),a.doc(),a.catalog(),first);
        // Different publications are independent books, not bibliographic overrides on bodies.
        var publication=assets.saveAndFlush(Asset.builder().title("确定作品").mediaType("BOOK").build());
        var two=service.store(publication.getId(),b.file(),b.doc(),b.catalog(),second);
        assertThat(two).isNotEqualTo(one);
        assertThat(service.load(asset.getId(),one).metadata().fields().get("publisher").value()).isEqualTo("出版社甲");
        assertThat(service.load(publication.getId(),two).metadata().fields().get("publisher").value()).isEqualTo("出版社乙");
        var other=assets.saveAndFlush(Asset.builder().title("其他作品").mediaType("BOOK").build());
        var separate=service.store(other.getId(),b.file(),b.doc(),b.catalog(),first);
        assertThat(separate).isNotIn(one,two);
        assertThat(versions.findById(separate).orElseThrow().getAssetId()).isEqualTo(other.getId());
    }

    @Test void crossPathReusePreservesSharedManualMetadataAndSeparatesPublications() throws Exception {
        String text="第一章\n副标题和人工资料差异不能被地址去重忽略。";
        var one=input(text);var two=input(text);var three=input(text);
        var first=ResolvedMetadata.of(Map.of("title",FieldValue.of("确定作品",Confidence.HIGH),
                "subtitle",FieldValue.of("原版说明",Confidence.HIGH)));
        var second=ResolvedMetadata.of(Map.of("title",FieldValue.of("确定作品",Confidence.HIGH),
                "subtitle",FieldValue.of("收藏版说明",Confidence.HIGH)));
        var initial=service.store(asset.getId(),one.file(),one.doc(),one.catalog(),first);
        assertThat(service.store(asset.getId(),two.file(),two.doc(),two.catalog(),second)).isEqualTo(initial);
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        edit.setContentVersionId(initial);edit.setTitle("人工确认的书名");
        assetService.updateAssetFullTyped(asset.getId(),edit);
        assertThat(service.store(asset.getId(),three.file(),three.doc(),three.catalog(),first)).isEqualTo(initial);
        assertThat(versions.findById(initial).orElseThrow().getTitleOverride()).isEqualTo("人工确认的书名");
        assertThat(service.load(asset.getId(),initial).metadata().fields().get("subtitle").value()).isEqualTo("原版说明");
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(1);
        var publication=assets.saveAndFlush(Asset.builder().title("确定作品").mediaType("BOOK").build());
        var separate=service.store(publication.getId(),two.file(),two.doc(),two.catalog(),second);
        assertThat(separate).isNotEqualTo(initial);
        assertThat(service.load(publication.getId(),separate).metadata().fields().get("subtitle").value()).isEqualTo("收藏版说明");
    }
    Path body(UUID id) { return Path.of(files.findById(versions.findById(id).orElseThrow().getDocumentFileId()).orElseThrow().getRemotePath()); }
    UUID journal(Path p) { return jdbc.queryForObject("SELECT id FROM trash_files WHERE source='BOOK_CONTENT' AND file_path=?",UUID.class,p.toString()); }

    @Test void bodyAndChaptersSurviveOriginalRemovalAndMetadataChanges() throws Exception {
        var i=input("第一章\n正文内容，不应进入数据库全文字段。"); var id=save(i); var path=body(id);
        var stored=files.findById(versions.findById(id).orElseThrow().getDocumentFileId()).orElseThrow();
        assertThat(stored.getContentEncoding()).isEqualTo("GZIP");
        assertThat(stored.getContentHash()).isEqualTo(DigestUtil.computeContentHash(path));
        assertThat(versions.findById(id).orElseThrow().getContentHash()).isEqualTo(i.doc().contentHash());
        assertThat(service.load(asset.getId(),id).document().content()).isEqualTo(i.doc().content());
        Files.delete(Path.of(i.file().getRemotePath()));
        // Only perturb the obsolete title shadow; preserve the registered body's selection.
        asset=assets.findById(asset.getId()).orElseThrow();
        asset.setTitle("人工新书名"); assets.saveAndFlush(asset);
        var loaded=service.load(asset.getId(),id);
        assertThat(loaded.document()).isEqualTo(i.doc()); assertThat(loaded.chapters()).isEqualTo(i.catalog());
        assertThat(loaded.metadata().fields().get("title").value()).isEqualTo("共同书名");
        assertThat(jdbc.queryForObject("SELECT chapter_catalog::text FROM asset_content_versions WHERE id=?",String.class,id)).doesNotContain("正文内容");
        assertThat(loaded.toString()).doesNotContain("正文内容","人工新书名");
    }
    @Test void correctedVersionMovesItsLiveOwnershipWithoutTouchingOtherVersionsOrPhysicalFiles() throws Exception {
        var incoming=input("第一章\n误识别版本的正文");var moved=save(incoming);var oldPath=body(moved);
        var remaining=save(input("第一章\n作品甲的正确版本"));
        var target=assets.saveAndFlush(Asset.builder().title("正确作品乙").summary("乙的正确简介").mediaType("BOOK").automationLocked(true).build());
        var other=input("第一章\n作品乙原有版本");
        var targetVersion=service.store(target.getId(),other.file(),other.doc(),other.catalog(),ResolvedMetadata.of(Map.of()));
        service.select(target.getId(),targetVersion);
        details.saveAndFlush(BookDetail.builder().assetId(target.getId()).publisher("乙的出版社").language("en").build());
        var task=taskForAsset();task.setStatus("SUCCESS");task.setContentVersionId(moved);
        task.setContentVersionSnapshot(Map.of("versionId",moved.toString(),"contentHash",incoming.doc().contentHash()));tasks.saveAndFlush(task);
        var snapshot=task.getContentVersionSnapshot();var runBefore=runs.findById(task.getRunId()).orElseThrow().getGraphDefinitionSnapshot();
        var derivedPath=ROOT.resolve(UUID.randomUUID()+".epub");Files.writeString(derivedPath,"old generated bytes");
        var derived=files.saveAndFlush(AssetFile.builder().assetId(asset.getId()).storageNodeId(sourceNode.getId())
                .remotePath(derivedPath.toString()).fileName("old.epub").fileSize(Files.size(derivedPath)).mimeType("application/epub+zip")
                .mediaCategory("BOOK").mediaFormat("EPUB").contentVersionId(moved).publicationPurpose("CONVERSION")
                .contentHash(DigestUtil.computeContentHash(derivedPath)).build());
        var result=corrections.moveToExistingWork(asset.getId(),moved,target.getId(),versions.findById(moved).orElseThrow().getRowVersion());
        assertThat(result.sourceHasNoVersions()).isFalse();
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).extracting(AssetContentVersion::getId).containsExactly(remaining);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(target.getId())).extracting(AssetContentVersion::getId).containsExactlyInAnyOrder(targetVersion,moved);
        assertThat(assets.findById(target.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(targetVersion);
        assertThat(assets.findById(target.getId()).orElseThrow().isContentSelectionManual()).isTrue();
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(remaining);
        var loaded=service.load(target.getId(),moved);
        assertThat(loaded.document()).isEqualTo(incoming.doc());assertThat(loaded.chapters()).isEqualTo(incoming.catalog());
        assertThat(loaded.metadata().fields().get("title").value()).isEqualTo("正确作品乙");
        assertThat(loaded.metadata().fields()).doesNotContainKey("publisher");
        assertThat(body(moved)).isEqualTo(oldPath);assertThat(Files.readString(derivedPath)).isEqualTo("old generated bytes");
        assertThat(files.findById(derived.getId()).orElseThrow().getAssetId()).isEqualTo(target.getId());
        assertThat(jdbc.queryForObject("SELECT asset_id FROM asset_source_bindings WHERE content_version_id=?",UUID.class,moved)).isEqualTo(target.getId());
        var historical=tasks.findById(task.getId()).orElseThrow();
        assertThat(historical.getAssetId()).isEqualTo(target.getId());assertThat(historical.getStatus()).isEqualTo("SUCCESS");
        assertThat(historical.getContentVersionSnapshot()).isEqualTo(snapshot);
        assertThat(runs.findById(task.getRunId()).orElseThrow().getGraphDefinitionSnapshot()).isEqualTo(runBefore);
        assertThatThrownBy(()->service.load(asset.getId(),moved)).isInstanceOf(IllegalArgumentException.class);
        service.removeVersion(target.getId(),moved);
        assertThat(versions.findById(targetVersion)).isPresent();assertThat(versions.findById(remaining)).isPresent();
        assertThat(tasks.findById(task.getId()).orElseThrow().getContentVersionId()).isNull();
        assertThat(tasks.findById(task.getId()).orElseThrow().getContentVersionSnapshot()).isEqualTo(snapshot);
        assertThat(resourceCleanup.reclaim(journal(oldPath))).isTrue();
        assertThat(Files.exists(oldPath)).isFalse();assertThat(Files.exists(body(targetVersion))).isTrue();assertThat(Files.exists(body(remaining))).isTrue();
        assertThat(Files.exists(Path.of(incoming.file().getRemotePath()))).isTrue();
    }

    @Test void correctionRetainsIdenticalRegistrationVersionsAndRegistrationReplayRemainsIdempotent() throws Exception {
        var incoming=input("第一章\n相同登记证据仍保留两个版本");var moved=save(incoming);
        var target=assets.saveAndFlush(Asset.builder().title("已有目标作品").mediaType("BOOK").build());
        var metadata=ResolvedMetadata.of(Map.of("publisher",FieldValue.of("出版社甲",Confidence.HIGH)));
        var previous=service.store(target.getId(),incoming.file(),incoming.doc(),incoming.catalog(),metadata);
        assertThat(versions.findById(previous).orElseThrow().getRegistrationHash()).isEqualTo(versions.findById(moved).orElseThrow().getRegistrationHash());
        assertThat(corrections.moveToExistingWork(asset.getId(),moved,target.getId(),0).sourceHasNoVersions()).isTrue();
        assertThat(assets.findById(asset.getId())).isEmpty();
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(target.getId())).hasSize(2);
        UUID reused=service.store(target.getId(),incoming.file(),incoming.doc(),incoming.catalog(),metadata);
        assertThat(reused).isIn(moved,previous);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(target.getId())).hasSize(2);
        assertThat(service.load(target.getId(),previous).document()).isEqualTo(incoming.doc());
        assertThat(service.load(target.getId(),moved).document()).isEqualTo(incoming.doc());
    }

    @Test void correctionRejectsActiveWorkAndStaleRevisionBeforeAnyOwnershipChanges() throws Exception {
        var moved=save(input("第一章\n不能边执行边改归属"));
        var target=assets.saveAndFlush(Asset.builder().title("目标作品").mediaType("BOOK").build());
        var task=taskForAsset();task.setContentVersionId(moved);tasks.saveAndFlush(task);
        assertThatThrownBy(()->corrections.moveToExistingWork(asset.getId(),moved,target.getId(),0)).isInstanceOf(IllegalStateException.class).hasMessageContaining("未结束");
        task.setStatus("SUCCESS");tasks.saveAndFlush(task);
        assertThatThrownBy(()->corrections.moveToExistingWork(asset.getId(),moved,target.getId(),99)).isInstanceOf(IllegalStateException.class).hasMessageContaining("已变化");
        assertThat(versions.findById(moved).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(target.getId())).isEmpty();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/assets/{asset}/content-versions/{version}/correction",asset.getId(),moved)
                .contentType("application/json").content("{\"targetAssetId\":\""+target.getId()+"\",\"expectedRowVersion\":99}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/assets/{asset}/content-versions/{version}/correction",asset.getId(),moved)
                .contentType("application/json").content("{\"targetAssetId\":\""+target.getId()+"\",\"expectedRowVersion\":0}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.assetId").value(target.getId().toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.versionId").value(moved.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.sourceHasNoVersions").value(true))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.sourceDeleted").value(true));
    }

    @Test void correctionPrunesEmptyWorkButRetainsHistoryAndMovedBody() throws Exception {
        var moved=save(input("第一章\n空条目清理不删正文或历史"));var path=body(moved);
        var target=assets.saveAndFlush(Asset.builder().title("正确目标").mediaType("BOOK").build());
        var historical=taskForAsset();historical.setStatus("SUCCESS");
        historical.setContentVersionSnapshot(Map.of("recordedIdentity","historical fixture"));tasks.saveAndFlush(historical);
        var taskBefore=jdbc.queryForMap("SELECT * FROM pipeline_tasks WHERE id=?",historical.getId());
        taskBefore.remove("asset_id");
        var runBefore=jdbc.queryForMap("SELECT * FROM pipeline_runs WHERE id=?",historical.getRunId());
        details.saveAndFlush(BookDetail.builder().assetId(asset.getId()).publisher("错误出版社").build());
        var result=corrections.moveToExistingWork(asset.getId(),moved,target.getId(),0);
        assertThat(result.sourceDeleted()).isTrue();assertThat(assets.findById(asset.getId())).isEmpty();
        assertThat(details.findByAssetId(asset.getId())).isEmpty();
        assertThat(tasks.findById(historical.getId()).orElseThrow().getAssetId()).isNull();
        var taskAfter=jdbc.queryForMap("SELECT * FROM pipeline_tasks WHERE id=?",historical.getId());
        taskAfter.remove("asset_id");assertThat(taskAfter).isEqualTo(taskBefore);
        assertThat(jdbc.queryForMap("SELECT * FROM pipeline_runs WHERE id=?",historical.getRunId())).isEqualTo(runBefore);
        assertThat(Files.exists(path)).isTrue();assertThat(service.load(target.getId(),moved)).isNotNull();
    }

    @Test void correctionTargetLookupIsBoundedBookOnlyAndSearchesAuthorWithoutMutating() throws Exception {
        String prefix="target-"+UUID.randomUUID();
        for (int index=0;index<21;index++) assets.saveAndFlush(Asset.builder().title(prefix+String.format("-%02d",index)).mediaType("BOOK").build());
        assets.saveAndFlush(Asset.builder().title(prefix+"-not-book").mediaType("MOVIE").build());
        asset.setTitle(prefix+"-source");assets.saveAndFlush(asset);
        long before=assets.count();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/{asset}/content-versions/correction-targets",asset.getId()).param("search",prefix))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items.length()").value(20))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.hasMore").value(true))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].title").value(prefix+"-00"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/{asset}/content-versions/correction-targets",asset.getId()).param("search",prefix).param("page","1"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items.length()").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.hasMore").value(false));
        var target=assets.saveAndFlush(Asset.builder().title("作者检索目标").mediaType("BOOK").build());
        UUID creator=UUID.randomUUID();String author="author%_"+UUID.randomUUID();
        jdbc.update("INSERT INTO creators(id,name) VALUES (?,?)",creator,author);
        jdbc.update("INSERT INTO asset_creators(id,asset_id,creator_id,role) VALUES (?,?,?,'AUTHOR')",UUID.randomUUID(),target.getId(),creator);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/{asset}/content-versions/correction-targets",asset.getId()).param("search",author))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items.length()").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].id").value(target.getId().toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].authors").value(author));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/{asset}/content-versions/correction-targets",asset.getId()).param("page","-1"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertThat(assets.count()).isEqualTo(before+1);
        assertThat(assets.findById(asset.getId())).isPresent();
    }

    @Test void correctionRetainsSourceWithIndependentFileOrAttachment() throws Exception {
        for (boolean image:List.of(false,true)) {
            asset=assets.saveAndFlush(Asset.builder().title("仍有独立成果").mediaType("BOOK").build());
            var moved=save(input("第一章\n独立成果不得连带删除"));
            var path=artifact(image?".jpg":".epub");
            if (image) cover(path);
            else files.saveAndFlush(AssetFile.builder().assetId(asset.getId()).storageNodeId(sourceNode.getId())
                    .remotePath(path.toString()).fileName("independent.epub").fileSize(Files.size(path))
                    .mimeType("application/epub+zip").mediaCategory("BOOK").mediaFormat("EPUB").build());
            var target=assets.saveAndFlush(Asset.builder().title("正确目标").mediaType("BOOK").build());
            var result=corrections.moveToExistingWork(asset.getId(),moved,target.getId(),0);
            assertThat(result.sourceHasNoVersions()).isTrue();assertThat(result.sourceDeleted()).isFalse();
            assertThat(assets.findById(asset.getId())).isPresent();assertThat(Files.exists(path)).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=?",Integer.class,path.toString())).isZero();
            assertThat(service.load(target.getId(),moved)).isNotNull();
        }
    }

    @Test void correctionRetainsUnsettledPublicationButNotCompletedCleanupHistory() throws Exception {
        for (String status:List.of("PENDING","DELETED")) {
            asset=assets.saveAndFlush(Asset.builder().title("发布记录边界").mediaType("BOOK").build());
            var moved=save(input("第一章\n清理记录不能造成误删或永久空条目"));
            var target=assets.saveAndFlush(Asset.builder().title("正确目标").mediaType("BOOK").build());
            UUID journalId=UUID.randomUUID();
            jdbc.update("INSERT INTO trash_files(id,storage_node_id,file_path,source,status,publication_owner_asset_id) VALUES (?,?,?,?,?,?)",
                    journalId,sourceNode.getId(),ROOT.resolve(UUID.randomUUID()+".tmp").toString(),"MANAGED_ARTIFACT",status,asset.getId());
            var result=corrections.moveToExistingWork(asset.getId(),moved,target.getId(),0);
            assertThat(result.sourceDeleted()).isEqualTo("DELETED".equals(status));
            assertThat(assets.existsById(asset.getId())).isEqualTo("PENDING".equals(status));
            assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,journalId)).isEqualTo(status);
            assertThat(service.load(target.getId(),moved)).isNotNull();
        }
    }

    @Test void correctionRollsBackEveryOwnershipReferenceAndSelectionOnFailure() throws Exception {
        var moved=save(input("第一章\n纠错失败仍可读取原成果"));var oldPath=body(moved);
        var target=assets.saveAndFlush(Asset.builder().title("目标作品").mediaType("BOOK").build());
        var task=taskForAsset();task.setStatus("SUCCESS");task.setContentVersionId(moved);tasks.saveAndFlush(task);
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(tx->{
            corrections.moveToExistingWork(asset.getId(),moved,target.getId(),0);
            throw new IllegalStateException("fixture correction rollback");
        })).hasMessage("fixture correction rollback");
        assertThat(versions.findById(moved).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(moved);
        assertThat(assets.findById(target.getId()).orElseThrow().getSelectedContentVersionId()).isNull();
        assertThat(files.findById(versions.findById(moved).orElseThrow().getDocumentFileId()).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(tasks.findById(task.getId()).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(jdbc.queryForObject("SELECT asset_id FROM asset_source_bindings WHERE content_version_id=?",UUID.class,moved)).isEqualTo(asset.getId());
        assertThat(Files.exists(oldPath)).isTrue();assertThat(service.load(asset.getId(),moved)).isNotNull();
    }

    @Test void concurrentCorrectionsHaveOnlyOneWinnerAndLeaveTheOtherTargetUntouched() throws Exception {
        var moved=save(input("第一章\n并发纠错不能拆散归属"));
        var first=assets.saveAndFlush(Asset.builder().title("目标甲").mediaType("BOOK").build());
        var second=assets.saveAndFlush(Asset.builder().title("目标乙").mediaType("BOOK").build());
        var start=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.function.Function<UUID,java.util.concurrent.Callable<Boolean>> command=target->()->{
                if (!start.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("fixture timeout");
                try { corrections.moveToExistingWork(asset.getId(),moved,target,0);return true; }
                catch (IllegalStateException conflict) { return false; }
            };
            var a=pool.submit(command.apply(first.getId()));var b=pool.submit(command.apply(second.getId()));start.countDown();
            assertThat(List.of(a.get(15,java.util.concurrent.TimeUnit.SECONDS),b.get(15,java.util.concurrent.TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true,false);
            UUID owner=versions.findById(moved).orElseThrow().getAssetId();
            assertThat(owner).isIn(first.getId(),second.getId());
            UUID loser=owner.equals(first.getId())?second.getId():first.getId();
            assertThat(versions.findByAssetIdOrderByCreatedAtAsc(loser)).isEmpty();
            assertThat(assets.findById(loser).orElseThrow().getSelectedContentVersionId()).isNull();
            assertThat(service.load(owner,moved)).isNotNull();
        } finally { start.countDown();pool.shutdownNow();assertThat(pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue(); }
    }

    @Test void correctedVersionRebuildsOldEpubFromTargetMetadataWithoutReadingOriginal() throws Exception {
        var incoming=input("第一章\n纠错后仍能独立转换的正文");var moved=save(incoming);
        var old=conversions.convert(asset.getId(),moved,"EPUB");conversionExecutor.executeRun(old.runId());awaitConversion(old.runId());
        var file=files.findByContentVersionId(moved).stream().filter(f->"CONVERSION".equals(f.getPublicationPurpose())).findFirst().orElseThrow();
        UUID originalFileId=file.getId();String address=file.getRemotePath();
        Files.delete(Path.of(incoming.file().getRemotePath()));
        var target=assets.saveAndFlush(Asset.builder().title("纠正后的正确书名").summary("纠正后的简介").mediaType("BOOK").build());
        corrections.moveToExistingWork(asset.getId(),moved,target.getId(),versions.findById(moved).orElseThrow().getRowVersion());
        assertThat(formatDownloads.status(target.getId(),moved,"EPUB",old.runId()).status()).isEqualTo("OUTDATED");
        var pending=formatDownloads.prepare(target.getId(),moved,"EPUB");
        assertThat(pending.dispatchRequired()).isTrue();conversionExecutor.executeRun(pending.runId());awaitConversion(pending.runId());
        assertThat(formatDownloads.status(target.getId(),moved,"EPUB",pending.runId()).status()).isEqualTo("READY");
        file=files.findById(originalFileId).orElseThrow();
        assertThat(file.getAssetId()).isEqualTo(target.getId());assertThat(file.getRemotePath()).isEqualTo(address);
        try(var zip=new java.util.zip.ZipFile(address)) {
            var opf=zip.stream().filter(e->e.getName().endsWith(".opf")).findFirst().orElseThrow();
            String metadata=new String(zip.getInputStream(opf).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertThat(metadata).contains("纠正后的正确书名","纠正后的简介").doesNotContain("共同书名");
        }
        var download=formatDownloads.download(target.getId(),moved,"EPUB");
        try { assertThat(Files.readAllBytes(download.copy())).isEqualTo(Files.readAllBytes(Path.of(address))); }
        finally { temporaryFiles.releaseFile(download.copy()); }
    }

    @Test void sameContentReusesVerifiedVersionAndSourceBinding() throws Exception {
        var i=input("第一章\n重复正文"); var first=save(i); var second=save(i);
        assertThat(second).isEqualTo(first);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_source_bindings WHERE asset_id=?",Integer.class,asset.getId())).isEqualTo(1);
    }
    @Autowired com.unifiedmedia.cms.product.BookMetadataCheckpointStore fixedCheckpoints;

    @Test void fixedMetadataCheckpointSurvivesReloadWithoutRepeatingCompletedSource() throws Exception {
        var task=taskForAsset();task.setInputContentHash("a".repeat(64));tasks.saveAndFlush(task);
        var manager=org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.Pf4jPluginManager.class);
        var a=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        var b=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(manager.captureBookMetadata()).thenReturn(Map.of(
                "a",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("a","1",a),
                "b",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("b","1",b)));
        var stage=new com.unifiedmedia.cms.product.BookMetadataStage(manager);
        var plan=new com.unifiedmedia.cms.product.BookMetadataStage.Plan(List.of(
                new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("a","a","1",1,false),
                new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("b","b","1",2,false)));
        var lookup=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(plan.sources().stream().map(source ->
                new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(source,"作品",null,null,null,0,Map.of())).toList());
        var scope=lookup.scope(task.getRunId(),task.getId(),"a".repeat(64));
        var found=new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND,
                Map.of("title",FieldValue.of("已查询的作品",Confidence.HIGH)),"https://example.test/cover?token=private-fixture",true,List.of(),null);
        org.mockito.Mockito.when(a.lookup(org.mockito.ArgumentMatchers.any())).thenReturn(found);
        org.mockito.Mockito.when(b.lookup(org.mockito.ArgumentMatchers.any())).thenThrow(new IllegalStateException("fixture interruption"));
        com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolver secrets=reference->{throw new AssertionError("anonymous source must not lease credentials");};
        var recovery=new com.unifiedmedia.cms.product.BookMetadataRecovery(stage,fixedCheckpoints,
                com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),secrets);
        assertThatThrownBy(()->recovery.execute(lookup,scope,()->{})).hasMessage("fixture interruption");
        assertThat(fixedCheckpoints.loadOrCreate(scope,lookup).sources()).hasSize(1);
        var missing=new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
        org.mockito.Mockito.doReturn(missing).when(b).lookup(org.mockito.ArgumentMatchers.any());
        var resumed=new com.unifiedmedia.cms.product.BookMetadataRecovery(new com.unifiedmedia.cms.product.BookMetadataStage(manager),fixedCheckpoints,
                com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),secrets).resume(scope,()->{});
        assertThat(resumed.sources()).hasSize(2);
        assertThat(resumed.sources().get(0).result()).isEqualTo(found);
        fixedCheckpoints.record(scope,lookup,plan.sources().get(0),found);
        assertThatThrownBy(()->fixedCheckpoints.record(scope,lookup,plan.sources().get(0),missing))
                .isInstanceOf(IllegalStateException.class);
        assertThat(fixedCheckpoints.loadOrCreate(scope,lookup).sources().get(0).result()).isEqualTo(found);
        assertThat(fixedCheckpoints.load(scope).lookup()).isEqualTo(lookup);
        org.mockito.Mockito.verify(a,org.mockito.Mockito.times(1)).lookup(org.mockito.ArgumentMatchers.any());
        var calls=org.mockito.ArgumentCaptor.forClass(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Input.class);
        org.mockito.Mockito.verify(b,org.mockito.Mockito.times(2)).lookup(calls.capture());
        assertThat(calls.getAllValues()).allSatisfy(value -> assertThat(value.title()).isEqualTo("作品"));
        byte[] encrypted=jdbc.queryForObject("SELECT ciphertext FROM organizer_metadata_checkpoints WHERE task_id=?",byte[].class,task.getId());
        assertThat(new String(encrypted,java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("private-fixture","example.test","作品");
    }

    @Test void fixedMetadataCheckpointRetainsFailurePolicyAndDoesNotRepeatExhaustedSource() throws Exception {
        var task=taskForAsset();task.setInputContentHash("a".repeat(64));tasks.saveAndFlush(task);
        var source=new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("fixture","fixture","1",2,false);
        var lookup=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(List.of(
                new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(source,"作品",null,null,null,0,Map.of())));
        var scope=lookup.scope(task.getRunId(),task.getId(),task.getInputContentHash());
        var manager=org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.Pf4jPluginManager.class);
        var plugin=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(manager.captureBookMetadata()).thenReturn(Map.of("fixture",
                new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("fixture","1",plugin)));
        org.mockito.Mockito.when(plugin.lookup(org.mockito.ArgumentMatchers.any())).thenThrow(
                new com.unifiedmedia.cms.pipeline.spi.MetadataSourceException(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.TIMEOUT));
        var recovery=new com.unifiedmedia.cms.product.BookMetadataRecovery(new com.unifiedmedia.cms.product.BookMetadataStage(manager),
                fixedCheckpoints,com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),reference->{throw new AssertionError();});
        assertThatThrownBy(()->recovery.execute(lookup,scope,()->{}))
                .isInstanceOf(com.unifiedmedia.cms.product.BookMetadataStage.SourceFailedException.class);
        org.mockito.Mockito.verify(plugin,org.mockito.Mockito.times(2)).lookup(org.mockito.ArgumentMatchers.any());
        var saved=fixedCheckpoints.load(scope);
        assertThat(saved.lookup()).isEqualTo(lookup);
        assertThat(saved.checkpoint().sources().get(0).result().status())
                .isEqualTo(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.ERROR);
        org.mockito.Mockito.clearInvocations(plugin);
        assertThatThrownBy(()->recovery.resume(scope,()->{}))
                .isInstanceOf(com.unifiedmedia.cms.product.BookMetadataStage.SourceFailedException.class);
        org.mockito.Mockito.verifyNoInteractions(plugin);
    }

    @Test void fixedMetadataCheckpointReservationSurvivesCrashBeforeResult() throws Exception {
        var task=taskForAsset();task.setInputContentHash("a".repeat(64));tasks.saveAndFlush(task);
        var source=new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("fixture","fixture","1",1,true);
        var lookup=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(List.of(
                new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(source,"作品",null,null,null,0,Map.of())));
        var scope=lookup.scope(task.getRunId(),task.getId(),task.getInputContentHash());
        fixedCheckpoints.loadOrCreate(scope,lookup);
        assertThat(fixedCheckpoints.reserveAttempt(scope,lookup,source)).isTrue();
        assertThat(fixedCheckpoints.load(scope).attempts()).containsEntry("fixture",1);
        var manager=org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.Pf4jPluginManager.class);
        var plugin=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(manager.captureBookMetadata()).thenReturn(Map.of("fixture",
                new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("fixture","1",plugin)));
        var result=new com.unifiedmedia.cms.product.BookMetadataRecovery(new com.unifiedmedia.cms.product.BookMetadataStage(manager),
                fixedCheckpoints,com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),ref->{throw new AssertionError();}).resume(scope,()->{});
        assertThat(result.sources().get(0).result().status()).isEqualTo(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.ERROR);
        org.mockito.Mockito.verifyNoInteractions(plugin);
    }

    @Test void fixedMetadataCheckpointRestoresPendingSelectionAndBlocksFollowingSource() throws Exception {
        var task=taskForAsset();task.setInputContentHash("a".repeat(64));tasks.saveAndFlush(task);
        var a=new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("a","a","1");
        var b=new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("b","b","1");
        var plan=new com.unifiedmedia.cms.product.BookMetadataStage.Plan(List.of(a,b));
        var lookup=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(plan.sources().stream().map(source ->
                new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(source,"作品","作者",null,null,0,Map.of())).toList());
        var scope=lookup.scope(task.getRunId(),task.getId(),"a".repeat(64));
        var pending=new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
                new com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest("a","作品","作者",2,List.of("作品甲","作品乙"),
                        com.unifiedmedia.cms.pipeline.core.TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED));
        fixedCheckpoints.loadOrCreate(scope,lookup);fixedCheckpoints.record(scope,lookup,a,pending);
        var restored=fixedCheckpoints.loadOrCreate(scope,lookup);
        assertThat(restored.sources().get(0).result()).isEqualTo(pending);
        var missing=new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
        assertThatThrownBy(()->fixedCheckpoints.record(scope,lookup,b,missing)).hasMessage("资料选择尚未完成");
        var manager=org.mockito.Mockito.mock(com.unifiedmedia.cms.plugin.Pf4jPluginManager.class);
        var pluginA=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        var pluginB=org.mockito.Mockito.mock(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(manager.captureBookMetadata()).thenReturn(Map.of(
                "a",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("a","1",pluginA),
                "b",new com.unifiedmedia.cms.plugin.Pf4jPluginManager.MetadataCapability("b","1",pluginB)));
        var result=new com.unifiedmedia.cms.product.BookMetadataRecovery(new com.unifiedmedia.cms.product.BookMetadataStage(manager),fixedCheckpoints,
                com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),reference->{throw new AssertionError("must not repeat pending search");})
                .resume(scope,()->{});
        assertThat(result.needsSelection()).isTrue();
        assertThat(result.sources().get(0).result()).isEqualTo(pending);
        org.mockito.Mockito.verifyNoInteractions(pluginA,pluginB);
        var chosen=new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.FOUND,
                Map.of("title",FieldValue.of("作品甲",Confidence.HIGH)),null,true,List.of(),null);
        assertThatThrownBy(()->fixedCheckpoints.resolveSelection(scope,"b",chosen)).isInstanceOf(IllegalStateException.class);
        fixedCheckpoints.resolveSelection(scope,"a",chosen);
        fixedCheckpoints.resolveSelection(scope,"a",chosen);
        assertThatThrownBy(()->fixedCheckpoints.resolveSelection(scope,"a",missing)).isInstanceOf(IllegalStateException.class);
        org.mockito.Mockito.when(pluginB.lookup(org.mockito.ArgumentMatchers.any())).thenReturn(missing);
        var resumed=new com.unifiedmedia.cms.product.BookMetadataRecovery(new com.unifiedmedia.cms.product.BookMetadataStage(manager),fixedCheckpoints,
                com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache.none(),reference->{throw new AssertionError();}).resume(scope,()->{});
        assertThat(resumed.needsSelection()).isFalse();
        assertThat(resumed.sources()).hasSize(2);
        assertThat(resumed.sources().get(0).result()).isEqualTo(chosen);
        org.mockito.Mockito.verifyNoInteractions(pluginA);
        org.mockito.Mockito.verify(pluginB).lookup(org.mockito.ArgumentMatchers.any());
    }

    @Test void fixedSourceDecisionCommitsQueryCheckpointAtomicallyAndSkipAllDoesNotQuery() {
        var task=taskForAsset();task.setInputContentHash("a".repeat(64));tasks.saveAndFlush(task);
        var run=runs.findById(task.getRunId()).orElseThrow();
        run.setGraphDefinitionSnapshot(null);run.setCompiledPlanSnapshot(null);run.setBookPlan(Map.of("fixture",true));runs.saveAndFlush(run);
        var a=new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("a","a","1");
        var b=new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("b","b","1");
        var lookup=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(List.of(a,b).stream().map(source->
                new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(source,"作品",null,null,null,0,Map.of())).toList());
        var scope=lookup.scope(task.getRunId(),task.getId(),task.getInputContentHash());
        fixedCheckpoints.loadOrCreate(scope,lookup);
        fixedCheckpoints.record(scope,lookup,a,new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
                new SourceArbitrationRequest("a","作品",null,2,List.of("甲","乙"),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED)));
        sourceCommands.recordPendingAndSuspend(task.getId(),run.getId(),"a","等待选择");
        // A decision cannot become resolved if its durable query checkpoint cannot be updated.
        jdbc.update("UPDATE pipeline_tasks SET input_content_hash=? WHERE id=?","b".repeat(64),task.getId());
        assertThatThrownBy(()->sourceCommands.skipAllSources(task.getId())).isInstanceOf(IllegalStateException.class);
        assertThat(sourceDecisions.findByTaskIdAndSourceId(task.getId(),"a").orElseThrow().getStatus()).isEqualTo("PENDING");
        jdbc.update("UPDATE pipeline_tasks SET input_content_hash=? WHERE id=?","a".repeat(64),task.getId());
        sourceCommands.skipAllSources(task.getId());
        var checkpoint=fixedCheckpoints.load(scope);
        assertThat(checkpoint.checkpoint().sources()).hasSize(2).allSatisfy(source->
                assertThat(source.result().status()).isEqualTo(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NOT_FOUND));
        assertThat(checkpoint.attempts()).isEmpty();
        assertThat(tasks.findById(task.getId()).orElseThrow().getSourceArbitrationMode()).isEqualTo("SKIP_ALL");
    }

    @Test void retriedSourceDecisionIgnoresCompletedLookupButRejectsTwoPendingLookups() {
        for(boolean ambiguous:List.of(false,true)) {
            var task=taskForAsset();task.setInputContentHash("a".repeat(64));tasks.saveAndFlush(task);
            var run=runs.findById(task.getRunId()).orElseThrow();
            run.setGraphDefinitionSnapshot(null);run.setCompiledPlanSnapshot(null);run.setBookPlan(Map.of("fixture",true));runs.saveAndFlush(run);
            var source=new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("a","a","1");
            var scopes=new ArrayList<com.unifiedmedia.cms.product.BookMetadataStage.RecoveryScope>();
            for(String author:List.of("旧查询作者","重试作者")) {
                var lookup=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(List.of(
                    new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(source,"作品",author,null,null,0,Map.of())));
                var scope=lookup.scope(run.getId(),task.getId(),task.getInputContentHash());scopes.add(scope);
                fixedCheckpoints.loadOrCreate(scope,lookup);
                boolean pending=ambiguous||author.equals("重试作者");
                fixedCheckpoints.record(scope,lookup,source,new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                    pending?com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NEEDS_SELECTION:com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NOT_FOUND,
                    Map.of(),null,false,List.of(),pending?new SourceArbitrationRequest("a","作品",author,2,List.of("甲","乙"),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED):null));
            }
            sourceCommands.recordPendingAndSuspend(task.getId(),run.getId(),"a","等待选择");
            if(ambiguous) {
                assertThatThrownBy(()->sourceCommands.skipAllSources(task.getId())).hasMessage("待选资料的冻结查询不存在或不唯一");
                assertThat(sourceDecisions.findByTaskIdAndSourceId(task.getId(),"a").orElseThrow().getStatus()).isEqualTo("PENDING");
            } else {
                sourceCommands.skipAllSources(task.getId());
                assertThat(sourceDecisions.findByTaskIdAndSourceId(task.getId(),"a").orElseThrow().getStatus()).isEqualTo("SKIPPED");
                assertThat(fixedCheckpoints.load(scopes.get(1)).checkpoint().sources().get(0).result().status())
                    .isEqualTo(com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NOT_FOUND);
            }
        }
    }

    @Test void legacySourceChoiceWithoutPointerRestoresOnlyUniqueCompletedQuery() {
        for(boolean ambiguous:List.of(false,true)) {
            var task=taskForAsset();task.setInputContentHash("a".repeat(64));tasks.saveAndFlush(task);
            var run=runs.findById(task.getRunId()).orElseThrow();
            run.setGraphDefinitionSnapshot(null);run.setCompiledPlanSnapshot(null);run.setBookPlan(Map.of("fixture",true));runs.saveAndFlush(run);
            var source=new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("a","a","1");
            var original=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(List.of(
                new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(source,"作品","旧作者备注",null,null,0,Map.of())));
            var scope=original.scope(run.getId(),task.getId(),task.getInputContentHash());
            fixedCheckpoints.loadOrCreate(scope,original);
            fixedCheckpoints.record(scope,original,source,new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
                new SourceArbitrationRequest("a","作品","旧作者备注",2,List.of("甲","乙"),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED)));
            sourceCommands.recordPendingAndSuspend(task.getId(),run.getId(),"a","等待选择");
            sourceCommands.skipAllSources(task.getId());
            // Reproduce a decision saved by the version predating the recovery pointer.
            jdbc.update("UPDATE pipeline_tasks SET organization_outcome=organization_outcome-'metadataRecovery' WHERE id=?",task.getId());
            var changed=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(List.of(
                new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(source,"作品","修正作者",null,null,0,Map.of())));
            var current=changed.scope(run.getId(),task.getId(),task.getInputContentHash());
            fixedCheckpoints.loadOrCreate(current,changed);
            fixedCheckpoints.record(current,changed,source,new com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Result(
                ambiguous?com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NOT_FOUND:com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin.Status.NEEDS_SELECTION,
                Map.of(),null,false,List.of(),ambiguous?null:new SourceArbitrationRequest("a","作品","修正作者",2,List.of("甲","乙"),TitleMatchUtil.MatchReason.PUBLICATION_UNVERIFIED)));
            if(ambiguous) {
                assertThatThrownBy(()->fixedCheckpoints.decisionResume(current)).hasMessage("已完成的来源选择无法唯一对应原查询，请重新处理此文件");
            } else {
                assertThat(fixedCheckpoints.decisionResume(current).orElseThrow().lookup()).isEqualTo(original);
                assertThat(fixedCheckpoints.decisionResume(current).orElseThrow().checkpoint().scope()).isEqualTo(scope);
                var persisted=jdbc.queryForObject("SELECT organization_outcome->'metadataRecovery'->>'configurationHash' FROM pipeline_tasks WHERE id=?",String.class,task.getId());
                assertThat(persisted).isEqualTo(scope.configurationHash());
            }
            assertThat(sourceDecisions.findByTaskIdAndSourceId(task.getId(),"a").orElseThrow().getStatus()).isEqualTo("SKIPPED");
        }
    }

    @Test void fixedMetadataCheckpointRejectsChangedFileAndFrozenPlugin() {
        var task=taskForAsset();task.setInputContentHash("a".repeat(64));tasks.saveAndFlush(task);
        var plan=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(List.of(new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(
                new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("a","a","1"),"作品",null,null,null,0,Map.of())));
        var scope=plan.scope(task.getRunId(),task.getId(),"a".repeat(64));
        fixedCheckpoints.loadOrCreate(scope,plan);
        var changed=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(List.of(new com.unifiedmedia.cms.product.BookMetadataLookupPlan.Query(
                new com.unifiedmedia.cms.product.BookMetadataStage.SourcePlan("a","a","2"),"作品",null,null,null,0,Map.of())));
        assertThatThrownBy(()->fixedCheckpoints.loadOrCreate(scope,changed)).isInstanceOf(IllegalStateException.class);
        task.setInputContentHash("c".repeat(64));tasks.saveAndFlush(task);
        assertThatThrownBy(()->fixedCheckpoints.loadOrCreate(scope,plan)).isInstanceOf(IllegalStateException.class);
    }

    @Test void fixedMetadataCheckpointRejectsCiphertextMovedBetweenTasks() {
        var first=taskForAsset();first.setInputContentHash("a".repeat(64));tasks.saveAndFlush(first);
        var second=taskForAsset();second.setInputContentHash("a".repeat(64));tasks.saveAndFlush(second);
        var plan=new com.unifiedmedia.cms.product.BookMetadataLookupPlan(List.of());
        var a=plan.scope(first.getRunId(),first.getId(),"a".repeat(64));
        var b=plan.scope(second.getRunId(),second.getId(),"a".repeat(64));
        fixedCheckpoints.loadOrCreate(a,plan);fixedCheckpoints.loadOrCreate(b,plan);
        jdbc.update("UPDATE organizer_metadata_checkpoints target SET nonce=source.nonce,ciphertext=source.ciphertext FROM organizer_metadata_checkpoints source WHERE target.task_id=? AND source.task_id=?",second.getId(),first.getId());
        assertThatThrownBy(()->fixedCheckpoints.loadOrCreate(b,plan)).isInstanceOf(com.unifiedmedia.cms.security.SecretDecryptionException.class);
    }

    private TaskMetadataStagingService.Drafts readTaskDraft(PipelineTask task) {
        return new TransactionTemplate(manager).execute(s->taskMetadata.read(
                tasks.findById(task.getId()).orElseThrow(),assets.findById(task.getAssetId()).orElseThrow(),null));
    }
    private TaskMetadataStagingService.Drafts commitTaskDraft(PipelineTask task,TaskMetadataStagingService.Drafts draft) {
        return new TransactionTemplate(manager).execute(s->taskMetadata.commit(task.getId(),task.getRunId(),task.getAssetId(),null,draft));
    }

    private com.unifiedmedia.cms.product.BookTaskDrafts.State prepareFixedFixture(PipelineTask task,VfsFile source) {
        jdbc.update("UPDATE pipeline_runs SET input_storage_node_id_snapshot=? WHERE id=?",source.getStorageNodeId(),task.getRunId());
        return fixedTaskDrafts.prepare(task.getRunId(),task.getId(),source);
    }

    @Test void failureCodesCannotBecomeSuccessfulResultsOrContainUnknownDiagnostics(){
        var task=taskForAsset();
        jdbc.update("INSERT INTO pipeline_internet_supplements(task_id,input_fingerprint,state,failure_code) VALUES (?,?,'FAILED','BILLING')",task.getId(),"b".repeat(64));
        assertThat(jdbc.queryForObject("SELECT failure_code FROM pipeline_internet_supplements WHERE task_id=?",String.class,task.getId())).isEqualTo("BILLING");
        assertThatThrownBy(()->jdbc.update("UPDATE pipeline_internet_supplements SET failure_code='RAW_DIAGNOSTIC' WHERE task_id=?",task.getId()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->jdbc.update("UPDATE pipeline_internet_supplements SET state='COMPLETED',result='{}'::jsonb WHERE task_id=?",task.getId()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->jdbc.update("UPDATE pipeline_internet_supplements SET result='{}'::jsonb WHERE task_id=?",task.getId()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    PipelineTask taskForAsset() {
        var job=jobs.saveAndFlush(PipelineJob.builder().name("版本归属事务夹具").graphDefinition(Map.of("schemaVersion",2,"nodes",List.of(),"edges",List.of())).build());
        var run=runs.saveAndFlush(PipelineRun.builder().jobId(job.getId()).status(PipelineRunStatus.RUNNING)
                .graphDefinitionSnapshot(job.getGraphDefinition()).compiledPlanSnapshot(Map.of("fixture",true)).build());
        return tasks.saveAndFlush(PipelineTask.builder().jobId(job.getId()).runId(run.getId()).assetId(asset.getId())
                .filePath("fixture-body.txt").status("RUNNING").build());
    }
    @Test void taskRegistrationRollsBackWithBodyAndRejectsCancelledRun() throws Exception {
        var task=taskForAsset();var input=input("第一章\n任务与正文同事务");
        var savedPath=new java.util.concurrent.atomic.AtomicReference<Path>();
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->{
            var id=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),input.file(),input.doc(),input.catalog(),ResolvedMetadata.of(Map.of()));
            savedPath.set(body(id));throw new IllegalStateException("fixture task rollback");
        })).hasMessage("fixture task rollback");
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).isEmpty();
        assertThat(tasks.findById(task.getId()).orElseThrow().getContentVersionSnapshot()).isNull();
        assertThat(cleanup.reclaim(journal(savedPath.get()))).isTrue();
        var run=runs.findById(task.getRunId()).orElseThrow();run.setStatus(PipelineRunStatus.CANCELLING);runs.saveAndFlush(run);
        assertThatThrownBy(()->service.storeForTask(task.getId(),task.getRunId(),asset.getId(),input.file(),input.doc(),input.catalog(),ResolvedMetadata.of(Map.of())))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.run.PipelineCancellationException.class);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).isEmpty();
        assertThat(tasks.findById(task.getId()).orElseThrow().getContentVersionId()).isNull();
    }
    @Test void taskVersionOwnershipIsEnforcedAndDeletionKeepsHistoricalEvidence() throws Exception {
        var task=taskForAsset();var input=input("第一章\n任务版本删除闭环");
        var first=service.storeForTask(task.getId(),task.getRunId(),asset.getId(),input.file(),input.doc(),input.catalog(),ResolvedMetadata.of(Map.of()));
        var second=save(input("第一章\n保持存在的另一个版本"));service.select(asset.getId(),second);
        var snapshot=tasks.findById(task.getId()).orElseThrow().getContentVersionSnapshot();
        assertThat(snapshot).containsEntry("versionId",first.toString()).containsEntry("contentHash",input.doc().contentHash());
        var run=runs.findById(task.getRunId()).orElseThrow();var job=jobs.findById(task.getJobId()).orElseThrow();
        var restored=versionDrafts.readRegistered(task.getAssetId(),first);
        assertThat(tasks.findById(task.getId()).orElseThrow().getContentVersionId()).isEqualTo(first);
        assertThatThrownBy(()->service.removeVersion(asset.getId(),first)).hasMessageContaining("未结束");
        var unrelated=assets.saveAndFlush(Asset.builder().title("其他作品").mediaType("BOOK").build());
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->
                jdbc.update("UPDATE pipeline_tasks SET asset_id=? WHERE id=?",unrelated.getId(),task.getId())))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        jdbc.update("UPDATE pipeline_tasks SET status='SUCCESS' WHERE id=?",task.getId());
        service.removeVersion(asset.getId(),first);
        var history=tasks.findById(task.getId()).orElseThrow();
        assertThat(history.getContentVersionId()).isNull();assertThat(history.getContentVersionSnapshot()).isEqualTo(snapshot);
        assertThat(history.getStatus()).isEqualTo("SUCCESS");
        assertThatThrownBy(()->fixedTaskDrafts.prepare(history.getRunId(),history.getId(),VfsFile.builder()
                .remotePath(history.getFilePath()).fileName("fixture-body.txt").contentHash(history.getInputContentHash()).build()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("正文版本已删除");
        assertThat(service.load(asset.getId(),second).document().content()).contains("另一个版本");
    }
    UUID save(Input input,Map<String,FieldValue> metadata) {
        return service.store(asset.getId(),input.file(),input.doc(),input.catalog(),ResolvedMetadata.of(metadata));
    }
    @Test void bodyHttpSummaryIsReadOnlyAndSelectionChangesChaptersButNotWorkMetadata() throws Exception {
        var first=save(input("第一章\n正文甲，不得出现在版本摘要里"),Map.of(
                "publisher",FieldValue.of("出版社甲",Confidence.HIGH),"language",FieldValue.of("zh",Confidence.HIGH)));
        var secondInput=input("第一章 修订\n正文乙，不得出现在版本摘要里");
        var second=save(new Input(secondInput.file(),secondInput.doc(),ChapterCatalog.of(secondInput.doc().contentHash(),
                List.of(new ChapterInfo("第一章 修订",1,0,null)),false)),Map.of(
                "publisher",FieldValue.of("出版社乙",Confidence.HIGH),"language",FieldValue.of("en",Confidence.HIGH)));
        long firstRowVersion=versions.findById(first).orElseThrow().getRowVersion();
        String summary=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/api/assets/{id}/content-versions",asset.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].selected").value(true))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[1].selected").value(false))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(summary).doesNotContain(secondInput.doc().content(),ROOT.toString(),"registrationIdentity","contentHash","documentFileId","$secretRef");
        assertThat(versions.findById(first).orElseThrow().getRowVersion()).isEqualTo(firstRowVersion);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                        "/api/assets/{id}/content-versions/{version}/selection",asset.getId(),second))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[1].selected").value(true));
        assertThat(assets.findById(asset.getId()).orElseThrow().isContentSelectionManual()).isTrue();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/{id}/detail",asset.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.bookDetail.publisher").value("出版社甲"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.bookDetail.language").value("zh"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.mediaTracks[0].title").value("第一章 修订"));
        assertThat(service.load(asset.getId(),first).metadata().fields().get("publisher").value()).isEqualTo("出版社甲");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM media_tracks WHERE asset_id=?",Long.class,asset.getId())).isZero();
    }

    @Test void readerProgressFollowsTheActualFileAndRejectsObsoletePositions() throws Exception {
        var older = save(input("第一章\n阅读进度样本甲。"));
        var newer = save(input("第一章\n阅读进度样本乙。"));
        var first = files.findById(versions.findById(older).orElseThrow().getDocumentFileId()).orElseThrow();
        var second = files.findById(versions.findById(newer).orElseThrow().getDocumentFileId()).orElseThrow();
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/reader-progress")
                .param("assetId", asset.getId().toString());
        saveReadingPosition(first, older, 12, "2026-11-20T10:00:00Z");
        saveReadingPosition(second, newer, 21, "2026-11-20T11:00:00Z");
        saveReadingPosition(second, newer, 8, "2026-11-20T10:30:00Z");
        saveReadingPosition(second, older, 1, "2026-11-20T12:00:00Z");

        mvc.perform(request).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].fileId").value(second.getId().toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].location.position.offset").value(21));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/reader-progress/{fileId}", first.getId())
                        .param("assetId", asset.getId().toString()).param("versionId", older.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.position.offset").value(12));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/reader-progress/{fileId}", second.getId())
                        .param("assetId", UUID.randomUUID().toString()).param("versionId", newer.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());

        jdbc.update("UPDATE asset_files SET content_hash=? WHERE id=?", "f".repeat(64), second.getId());
        saveReadingPosition(second, newer, 2, "2026-11-20T12:00:00Z");
        mvc.perform(request).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].fileId").value(first.getId().toString()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/reader-progress")
                        .param("library", UUID.randomUUID().toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$").isEmpty());
    }

    private void saveReadingPosition(AssetFile file, UUID versionId, int offset, String updatedAt) throws Exception {
        String body = """
                {"position":{"kind":"txt-offset","offset":%d},"renditionFingerprint":"%s","updatedAt":"%s"}
                """.formatted(offset, file.getContentHash(), updatedAt);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/reader-progress/{fileId}", file.getId())
                        .param("assetId", asset.getId().toString()).param("versionId", versionId.toString())
                        .contentType("application/json").content(body))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNoContent());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "CMS_C04_REAL", matches = "1")
    void readerProgressRestoresInFreshBrowserThroughRealBackend() throws Exception {
        String firstChapter = "第一章 开始阅读\n隔离样本正文。\n\n";
        var sample = input(firstChapter + "第二章 继续阅读\n" + "隔离续读样本，可滚动到后面的正文。\n".repeat(180));
        var catalog = ChapterCatalog.of(sample.doc().contentHash(), List.of(
                new ChapterInfo("第一章 开始阅读", 1, 0, null),
                new ChapterInfo("第二章 继续阅读", 4, firstChapter.length(), null)), false);
        var alternate = save(new Input(sample.file(), sample.doc(), catalog));
        var alternateFile = versions.findById(alternate).orElseThrow().getDocumentFileId();
        var selected = save(input("第一章 另一版本\n这是另外明确选择的版本。"));
        var selectedFile = versions.findById(selected).orElseThrow().getDocumentFileId();
        service.select(asset.getId(), selected);
        var frontend = Path.of(System.getProperty("user.dir")).getParent().resolve("frontend");
        var browserLog = ROOT.resolve("reader-progress-browser.log");
        var command = new ProcessBuilder("node", "node_modules/@playwright/test/cli.js", "test",
                "--config=tests/configs/playwright.c03.config.ts", "--grep=C04 真实浏览器", "--output=" + ROOT.resolve("browser"))
                .directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(browserLog.toFile());
        command.environment().putAll(Map.of("GRAPH01C_BACKEND", "http://127.0.0.1:" + internetBrowserPort,
                "GRAPH01C_WS", "ws://127.0.0.1:" + internetBrowserPort, "CMS_C04_ASSET", asset.getId().toString(),
                "CMS_C04_VERSION", alternate.toString(), "CMS_C04_FILE", alternateFile.toString(),
                "CMS_C04_OTHER_VERSION", selected.toString(), "CMS_C04_OTHER_FILE", selectedFile.toString()));
        var browser = command.start();
        try {
            assertThat(browser.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(browser.exitValue()).withFailMessage("%s", Files.readString(browserLog)).isZero();
            var epubFiles = files.findByContentVersionId(alternate).stream()
                    .filter(file -> "EPUB".equals(file.getMediaFormat()) && "CONVERSION".equals(file.getPublicationPurpose())).toList();
            assertThat(epubFiles).hasSize(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_progress WHERE file_id=?", Long.class, epubFiles.get(0).getId())).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_progress WHERE file_id=?", Long.class, alternateFile)).isZero();
        } finally {
            if (browser.isAlive()) {
                browser.descendants().forEach(ProcessHandle::destroyForcibly);
                browser.destroyForcibly();
            }
        }
    }

    @Test void versionHttpSelectionRejectsForeignOrCorruptBodyAndKeepsPreviousSelection() throws Exception {
        var first=save(input("第一章\n有效正文"));var second=save(input("第一章\n后续损坏的正文"));
        var other=assets.saveAndFlush(Asset.builder().title("另一作品").mediaType("BOOK").build());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                        "/api/assets/{id}/content-versions/{version}/selection",other.getId(),second))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
        Files.writeString(body(second),"not the recorded body");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                        "/api/assets/{id}/content-versions/{version}/selection",asset.getId(),second))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(first);
        assertThat(assets.findById(other.getId()).orElseThrow().getSelectedContentVersionId()).isNull();
    }

    private org.springframework.test.web.servlet.ResultActions editVersion(UUID versionId, Long revision,
            String title, String summary, UUID cover) throws Exception {
        var payload = new LinkedHashMap<String,Object>();
        payload.put("expectedRowVersion", revision);
        // Cover-only helpers preserve the version's own title; null is not inheritance.
        payload.put("titleOverride", title==null ? versions.findById(versionId).orElseThrow().getTitleOverride() : title);
        payload.put("summaryOverride", summary);
        payload.put("coverAttachmentId", cover);
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                "/api/assets/{id}/content-versions/{version}/metadata", asset.getId(), versionId)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(payload)));
    }

    @Test void workMetadataHttpEditIsManualAndSharedWithoutChangingBodyOrAnotherPublication() throws Exception {
        var first=save(input("第一章\n第一份版本正文"));
        var second=save(input("第一章\n第二份版本正文"));
        var before=versions.findById(first).orElseThrow();
        String registration=before.getRegistrationHash(), hash=before.getContentHash();
        byte[] bytes=Files.readAllBytes(body(first));
        var publication=assets.saveAndFlush(Asset.builder().title("独立出版条目").mediaType("BOOK").build());
        var publicationInput=input("第一章\n另一个出版条目的正文");
        var publicationBody=service.store(publication.getId(),publicationInput.file(),publicationInput.doc(),publicationInput.catalog(),ResolvedMetadata.of(Map.of("publisher",FieldValue.of("出版社乙",Confidence.HIGH))));
        var owner=assets.findById(asset.getId()).orElseThrow();
        owner.setAutomationLocked(true); owner.setLockedFields(Set.of("title","summary")); assets.saveAndFlush(owner);
        editVersion(first,before.getRowVersion(),"版本专用名称","版本专用简介",null)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var changed=versions.findById(first).orElseThrow();
        assertThat(changed.getRegistrationHash()).isEqualTo(registration);
        assertThat(changed.getContentHash()).isEqualTo(hash);
        assertThat(Files.readAllBytes(body(first))).containsExactly(bytes);
        assertThat(versions.findById(second).orElseThrow().getTitleOverride()).isEqualTo("版本专用名称");
        assertThat(versions.findById(publicationBody).orElseThrow().getTitleOverride()).isEqualTo("独立出版条目");
        assertThat(service.load(publication.getId(),publicationBody).metadata().fields().get("publisher").value()).isEqualTo("出版社乙");
        assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
        assertThat(assets.findById(asset.getId()).orElseThrow().getLockedFields()).containsExactlyInAnyOrder("title","summary");
        assertThat(service.load(asset.getId(),first).metadata().fields().get("title").value()).isEqualTo("版本专用名称");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/{id}/detail",asset.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.effectiveTitle").value("版本专用名称"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.effectiveSummary").value("版本专用简介"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.asset.title").value("版本专用名称"));
    }

    @Test void versionMetadataCanClearDescriptionWithoutRestoringSharedValues() throws Exception {
        var id=save(input("第一章\n继承测试正文"));
        var owner=assets.findById(asset.getId()).orElseThrow(); owner.setSummary("共用简介"); assets.saveAndFlush(owner);
        editVersion(id,versions.findById(id).orElseThrow().getRowVersion(),"独立名称","",null)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(assetService.getAssetDetail(asset.getId()).getEffectiveSummary()).isEmpty();
        editVersion(id,versions.findById(id).orElseThrow().getRowVersion(),null,null,null)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(assetService.getAssetDetail(asset.getId()).getEffectiveTitle()).isEqualTo("独立名称");
        assertThat(assetService.getAssetDetail(asset.getId()).getEffectiveSummary()).isNull();
        assertThat(service.load(asset.getId(),id).metadata().fields()).doesNotContainKey("summary");
    }

    @Test void versionMetadataRejectsStaleOrMissingRevisionWithoutOverwriting() throws Exception {
        var id=save(input("第一章\n并发编辑测试正文"));
        long revision=versions.findById(id).orElseThrow().getRowVersion();
        editVersion(id,revision,"先保存的名称","先保存的简介",null)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        editVersion(id,revision,"迟到的名称",null,null)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        editVersion(id,null,"缺少修订",null,null)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertThat(versions.findById(id).orElseThrow().getTitleOverride()).isEqualTo("先保存的名称");
        assertThat(versions.findById(id).orElseThrow().getSummaryOverride()).isEqualTo("先保存的简介");
    }

    @Test void versionMetadataRejectsCrossWorkTargetAndBlankTitle() throws Exception {
        var id=save(input("第一章\n归属编辑测试正文"));
        var other=assets.saveAndFlush(Asset.builder().title("其他作品").mediaType("BOOK").build());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
                        "/api/assets/{id}/content-versions/{version}/metadata",other.getId(),id)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"expectedRowVersion\":0,\"titleOverride\":\"错误跨作品修改\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        editVersion(id,versions.findById(id).orElseThrow().getRowVersion()," ",null,null)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        assertThat(versions.findById(id).orElseThrow().getTitleOverride()).isEqualTo("共同书名");
    }

    @Test void coverChoiceIsSharedByBodiesAndClearingDoesNotFallBackToLegacyPrimary() throws Exception {
        var first=save(input("第一章\n带封面版本"));
        var second=save(input("第一章\n另一份版本正文"));
        var common=cover(artifact(".jpg"));
        var edition=cover(artifact(".jpg"));
        common.setIsPrimary(true); attachments.saveAndFlush(common);
        editVersion(first,versions.findById(first).orElseThrow().getRowVersion(),null,null,edition.getId())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(service.load(asset.getId(),first).metadata().fields().get("coverUrl").value()).isEqualTo(edition.getVfsUri());
        assertThat(service.load(asset.getId(),second).metadata().fields().get("coverUrl").value()).isEqualTo(edition.getVfsUri());
        assertThat(assetService.getAssetDetail(asset.getId()).getCoverProxyUrl()).isEqualTo(edition.getVfsUri());
        assertThat(attachments.findById(common.getId()).orElseThrow().getIsPrimary()).isTrue();
        editVersion(first,versions.findById(first).orElseThrow().getRowVersion(),null,null,null)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(assetService.getAssetDetail(asset.getId()).getCoverProxyUrl()).isNull();
        assertThat(service.load(asset.getId(),second).metadata().fields()).doesNotContainKey("coverUrl");
        assertThat(attachments.existsById(edition.getId())).isTrue();
    }

    @Test void invalidCoverRejectsAllVersionFieldsAtomically() throws Exception {
        var id=save(input("第一章\n封面归属检查"));
        var other=assets.saveAndFlush(Asset.builder().title("其他作品").mediaType("BOOK").build());
        var foreign=attachments.saveAndFlush(AssetAttachment.builder().asset(other).storageNode(sourceNode)
                .attachmentRole("COVER").fileName("foreign.jpg").relativePath(artifact(".jpg").toString()).build());
        long revision=versions.findById(id).orElseThrow().getRowVersion();
        editVersion(id,revision,"不应保存的标题","不应保存的简介",foreign.getId())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        var untouched=versions.findById(id).orElseThrow();
        assertThat(untouched.getTitleOverride()).isEqualTo("共同书名"); assertThat(untouched.getSummaryOverride()).isEqualTo("共同简介");
        assertThat(untouched.getRowVersion()).isEqualTo(revision); assertThat(untouched.getCoverAttachmentId()).isNull();
    }
    @Test void sameBodyInDifferentPublicationWorksCoexistsAndOwnsIndependentResource() throws Exception {
        var input=input("第一章\n同正文不同出版版本");
        var first=save(input);
        var other=Map.of("publisher",FieldValue.of("出版社乙",Confidence.HIGH));
        var publication=assets.saveAndFlush(Asset.builder().title("另一出版条目").mediaType("BOOK").build());
        var second=service.store(publication.getId(),input.file(),input.doc(),input.catalog(),ResolvedMetadata.of(other));
        assertThat(second).isNotEqualTo(first);
        assertThat(service.store(publication.getId(),input.file(),input.doc(),input.catalog(),ResolvedMetadata.of(other))).isEqualTo(second);
        assertThat(body(first)).isNotEqualTo(body(second));
        assertThat(service.load(asset.getId(),first).metadata().fields().get("publisher").value()).isEqualTo("出版社甲");
        assertThat(service.load(publication.getId(),second).metadata().fields().get("publisher").value()).isEqualTo("出版社乙");
        var removed=body(second);var cleanupId=journal(removed);
        assetService.deleteAsset(publication.getId());
        assertThat(cleanup.reclaim(cleanupId)).isTrue();
        assertThat(Files.exists(removed)).isFalse();
        assertThat(service.load(asset.getId(),first).document()).isEqualTo(input.doc());
        assertThat(Files.exists(Path.of(input.file().getRemotePath()))).isTrue();
    }
    @Test void exactSameBodyWithinAnEstablishedWorkReusesItsResourceAcrossSources() throws Exception {
        var firstInput=input("第一章\n相同正文但来源不同");var otherInput=input(firstInput.doc().content());
        var first=save(firstInput,Map.of());var second=save(otherInput,Map.of());
        assertThat(second).isEqualTo(first);
        assertThat(save(firstInput,Map.of())).isEqualTo(first);
        assertThat(save(otherInput,Map.of())).isEqualTo(second);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM asset_source_bindings WHERE content_version_id=?",Integer.class,first)).isEqualTo(2);
    }
    @Test void concurrentIdenticalRegistrationCreatesOnlyOneVersion() throws Exception {
        var input=input("第一章\n并发相同来源");
        var start=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first=pool.submit(()->{start.await();return save(input);});
            var second=pool.submit(()->{start.await();return save(input);});
            start.countDown();
            assertThat(first.get(15,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(second.get(15,java.util.concurrent.TimeUnit.SECONDS));
            assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(1);
        } finally { pool.shutdownNow(); }
    }
    @Test void manualApiEditsSharedPublicationAndReplayKeepsCorrection() throws Exception {
        var original=input("第一章\n人工修正不被重复导入覆盖");var first=save(original);
        var second=save(original,Map.of("publisher",FieldValue.of("出版社乙",Confidence.HIGH)));
        details.saveAndFlush(BookDetail.builder().assetId(asset.getId()).publisher("公共出版社")
                .language("zh").pages(50).build());
        var owner=assets.findById(asset.getId()).orElseThrow();owner.setAutomationLocked(true);assets.saveAndFlush(owner);
        service.select(asset.getId(),first);
        var registration=versions.findById(first).orElseThrow().getRegistrationHash();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"title\":\"人工通用名称\",\"publisher\":\"人工出版社\",\"language\":\"en\",\"translator\":\"译者甲\",\"isbn\":\"fixture-isbn\",\"publishedDate\":\"2025-06\",\"pages\":123,\"completionStatus\":\"FINISHED\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        var detail=assetService.getAssetDetail(asset.getId()).getBookDetail();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/assets/{id}/detail",asset.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.bookDetail.publisher").value("人工出版社"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.bookDetail.extraData.publishedDateText").value("2025-06"));
        assertThat(detail.getPublisher()).isEqualTo("人工出版社");assertThat(detail.getLanguage()).isEqualTo("en");
        assertThat(detail.getExtraData()).containsEntry("translator","译者甲").containsEntry("isbn","fixture-isbn")
                .containsEntry("publishedDateText","2025-06");
        assertThat(details.findByAssetId(asset.getId()).orElseThrow().getPublisher()).isEqualTo("公共出版社");
        assertThat(service.load(asset.getId(),first).metadata().fields()).containsEntry("publisher",FieldValue.of("人工出版社",Confidence.HIGH));
        assertThat(service.load(asset.getId(),first).metadata().fields().get("publishedDate").value()).isEqualTo("2025-06");
        assertThat(second).isEqualTo(first);
        assertThat(service.load(asset.getId(),second).metadata().fields().get("publisher").value()).isEqualTo("人工出版社");
        assertThat(save(original)).isEqualTo(first);
        assertThat(versions.findById(first).orElseThrow().getRegistrationHash()).isEqualTo(registration);
        assertThat(service.load(asset.getId(),first).metadata().fields().get("publisher").value()).isEqualTo("人工出版社");
        service.select(asset.getId(),second);
        assertThat(assetService.getAssetDetail(asset.getId()).getBookDetail().getPublisher()).isEqualTo("人工出版社");
    }
    @Test void missingFieldsStayMissingInDetailAndConversionAndEditsRollbackTogether() throws Exception {
        var version=save(input("第一章\n继承资料"),Map.of());
        details.saveAndFlush(BookDetail.builder().assetId(asset.getId()).publisher("公共出版社").language("zh").build());
        assertThat(service.load(asset.getId(),version).metadata().fields()).doesNotContainKey("language");
        assertThat(assetService.getAssetDetail(asset.getId()).getBookDetail().getLanguage()).isNull();
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();edit.setPublisher("未提交出版社");edit.setTitle("未提交书名");
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->{
            assetService.updateAssetFullTyped(asset.getId(),edit);throw new IllegalStateException("fixture rollback");
        })).hasMessage("fixture rollback");
        assertThat(versions.findById(version).orElseThrow().getPublisher()).isNull();
        assertThat(assets.findById(asset.getId()).orElseThrow().getTitle()).isEqualTo("共同书名");
        assertThat(service.load(asset.getId(),version).metadata().fields()).doesNotContainKey("publisher");
    }
    @Test void existingEditorRelationPayloadUpdatesSharedTranslatorAndIsbn() throws Exception {
        var initial=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        initial.setCreators(List.of(new com.unifiedmedia.cms.dto.AssetUpdateFullRequest.CreatorRef("公共译者","TRANSLATOR")));
        initial.setExternalIds(List.of(new com.unifiedmedia.cms.dto.AssetUpdateFullRequest.ExternalIdRef("isbn13","common-fixture")));
        assetService.updateAssetFullTyped(asset.getId(),initial);
        var editionMetadata=Map.of("translator",FieldValue.of("公共译者",Confidence.HIGH),
                "isbn",FieldValue.of("common-fixture",Confidence.HIGH));
        var first=save(input("第一章\n版本一"),editionMetadata);var second=save(input("第一章\n版本二"),editionMetadata);
        assertThat(service.load(asset.getId(),second).metadata().fields().get("translator").value()).isEqualTo("公共译者");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"creators\":[{\"name\":\"当前译者\",\"role\":\"TRANSLATOR\"}],\"externalIds\":[{\"source\":\"isbn13\",\"identifier\":\"version-fixture\"}]}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(service.load(asset.getId(),first).metadata().fields().get("translator").value()).isEqualTo("当前译者");
        assertThat(service.load(asset.getId(),second).metadata().fields().get("translator").value()).isEqualTo("当前译者");
        assertThat(service.load(asset.getId(),second).metadata().fields().get("isbn").value()).isEqualTo("version-fixture");
        var detail=assetService.getAssetDetail(asset.getId());
        assertThat(detail.getCreators()).extracting(c->c.getName()).contains("当前译者").doesNotContain("公共译者");
        assertThat(detail.getExternalIds()).extracting(e->e.getIdentifier()).contains("version-fixture").doesNotContain("common-fixture");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",asset.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"creators\":[],\"externalIds\":[]}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(service.load(asset.getId(),first).metadata().fields().get("translator").value()).isEqualTo("");
        assertThat(service.load(asset.getId(),second).metadata().fields().get("translator").value()).isEqualTo("");
        assertThat(assetService.getAssetDetail(asset.getId()).getCreators()).isEmpty();
    }
    @Test void coexistingContentDoesNotOverrideManualSelection() throws Exception {
        var a=save(input("第一章\n原版")); service.select(asset.getId(),a);
        var b=save(input("第一章\n译本"));
        assertThat(b).isNotEqualTo(a); assertThat(Files.exists(body(a))).isTrue();
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(a);
        assertThat(assets.findById(asset.getId()).orElseThrow().isContentSelectionManual()).isTrue();
        var v=versions.findById(b).orElseThrow(); v.setTitleOverride("版本专用名称"); v.setSummaryOverride("版本简介"); v.setLanguage("en"); versions.saveAndFlush(v);
        // Legacy per-body fields must not override the work-owned bibliographic data.
        assertThat(service.load(asset.getId(),b).metadata().fields().get("title").value()).isEqualTo("共同书名");
        assertThat(service.load(asset.getId(),a).metadata().fields().get("title").value()).isEqualTo("共同书名");
    }
    @Test void databaseRejectsCrossWorkSelectedVersion() throws Exception {
        var id=save(input("第一章\n归属检查"));
        var other=assets.saveAndFlush(Asset.builder().title("另一作品").mediaType("BOOK").build());
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->jdbc.update("UPDATE assets SET selected_content_version_id=? WHERE id=?",id,other.getId()))).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(()->service.load(other.getId(),id)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void corruptionFailsClosedWithoutReadingSourceFallback() throws Exception {
        var i=input("第一章\n可信正文"); var id=save(i); Files.writeString(body(id),"另一个内容");
        assertThatThrownBy(()->service.load(asset.getId(),id)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->save(i)).isInstanceOf(IllegalStateException.class);
        assertThat(Files.readString(Path.of(i.file().getRemotePath()))).isEqualTo(i.doc().content());
    }

    @Test void missingBodyIsRecordedAndExactInputRepairsSameVersionWithoutLosingManualData() throws Exception {
        var input=input("第一章\n丢失的正文由精确输入自动补齐。");var id=save(input);
        service.select(asset.getId(),id);
        var version=versions.findById(id).orElseThrow();
        var edit=new com.unifiedmedia.cms.dto.AssetUpdateFullRequest();
        edit.setContentVersionId(id);edit.setTitle("人工保留书名");edit.setSummary("人工保留简介");
        assetService.updateAssetFullTyped(asset.getId(),edit);
        version=versions.findById(id).orElseThrow();
        var owner=assets.findById(asset.getId()).orElseThrow();owner.setAutomationLocked(true);assets.saveAndFlush(owner);
        Path old=body(id);UUID oldJournal=journal(old),oldFile=version.getDocumentFileId();
        Files.delete(old);
        assertThat(service.check(asset.getId(),id)).isEqualTo(ContentResourceException.State.MISSING);
        assertThat(files.findById(oldFile).orElseThrow().getResourceState()).isEqualTo("MISSING");
        assertThat(save(input)).isEqualTo(id);
        var repaired=versions.findById(id).orElseThrow();
        assertThat(repaired.getDocumentFileId()).isNotEqualTo(oldFile);
        assertThat(repaired.getTitleOverride()).isEqualTo("人工保留书名");
        assertThat(repaired.getSummaryOverride()).isEqualTo("人工保留简介");
        assertThat(service.load(asset.getId(),id).document()).isEqualTo(input.doc());
        assertThat(service.load(asset.getId(),id).chapters()).isEqualTo(input.catalog());
        assertThat(assets.findById(asset.getId()).orElseThrow().getSelectedContentVersionId()).isEqualTo(id);
        assertThat(assets.findById(asset.getId()).orElseThrow().isContentSelectionManual()).isTrue();
        assertThat(assets.findById(asset.getId()).orElseThrow().getAutomationLocked()).isTrue();
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(1);
        assertThat(files.findById(repaired.getDocumentFileId()).orElseThrow().getResourceState()).isEqualTo("AVAILABLE");
        assertThat(cleanup.reclaim(oldJournal)).isTrue();
        assertThat(save(input)).isEqualTo(id);
        assertThat(versions.findById(id).orElseThrow().getDocumentFileId()).isEqualTo(repaired.getDocumentFileId());
    }

    @Test void failedLoadHealthSurvivesRollbackAndDoesNotReadTheSource() throws Exception {
        var input=input("第一章\n正式副本损坏需要明确标记。");var id=save(input);
        Files.writeString(body(id),"fixture-corrupt");
        assertThatThrownBy(()->service.load(asset.getId(),id)).isInstanceOf(ContentResourceException.class);
        var file=files.findById(versions.findById(id).orElseThrow().getDocumentFileId()).orElseThrow();
        assertThat(file.getResourceState()).isEqualTo("CORRUPT");assertThat(file.getResourceCheckedAt()).isNotNull();
        assertThatThrownBy(()->save(input)).isInstanceOf(ContentResourceException.class);
        assertThat(Files.readString(Path.of(input.file().getRemotePath()))).isEqualTo(input.doc().content());
    }

    @Test void unavailableStorageDoesNotRepairOrRegisterMoreVersions() throws Exception {
        var input=input("第一章\n维护中的存储不是正文丢失。");var id=save(input);
        var file=files.findById(versions.findById(id).orElseThrow().getDocumentFileId()).orElseThrow();
        var node=nodes.findById(file.getStorageNodeId()).orElseThrow();
        node.setIsMaintaining(true);nodes.saveAndFlush(node);
        try {
            assertThat(service.check(asset.getId(),id)).isEqualTo(ContentResourceException.State.UNAVAILABLE);
            assertThatThrownBy(()->save(input)).isInstanceOf(ContentResourceException.class);
            assertThat(versions.findById(id).orElseThrow().getDocumentFileId()).isEqualTo(file.getId());
            assertThat(files.findById(file.getId()).orElseThrow().getResourceState()).isEqualTo("UNAVAILABLE");
        } finally { node.setIsMaintaining(false);nodes.saveAndFlush(node); }
        assertThat(service.check(asset.getId(),id)).isEqualTo(ContentResourceException.State.AVAILABLE);
        assertThat(files.findById(file.getId()).orElseThrow().getResourceState()).isEqualTo("AVAILABLE");
    }

    @Test void repairRollbackKeepsVersionAndMakesReplacementReclaimable() throws Exception {
        var input=input("第一章\n修复提交失败不能留下无归属的新正文。");var id=save(input);
        UUID originalFile=versions.findById(id).orElseThrow().getDocumentFileId();
        Files.delete(body(id));var staged=new java.util.concurrent.atomic.AtomicReference<Path>();
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->{
            save(input);staged.set(body(id));throw new IllegalStateException("fixture repair rollback");
        })).hasMessage("fixture repair rollback");
        assertThat(versions.findById(id).orElseThrow().getDocumentFileId()).isEqualTo(originalFile);
        assertThat(files.existsById(originalFile)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,journal(staged.get()))).isEqualTo("PENDING");
        assertThat(cleanup.reclaim(journal(staged.get()))).isTrue();
        assertThat(Files.exists(staged.get())).isFalse();
        assertThat(save(input)).isEqualTo(id);
    }

    @Test void concurrentMissingRepairCreatesOnlyOneReplacement() throws Exception {
        var input=input("第一章\n并发修复由作品锁串行保护。");var id=save(input);Files.delete(body(id));
        var start=new java.util.concurrent.CountDownLatch(1);var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var a=pool.submit(()->{start.await();return save(input);});
            var b=pool.submit(()->{start.await();return save(input);});start.countDown();
            assertThat(a.get(15,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(id);
            assertThat(b.get(15,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(id);
        } finally { pool.shutdownNow(); }
        assertThat(files.findByContentVersionId(id)).singleElement().satisfies(f->assertThat(f.getResourceState()).isEqualTo("AVAILABLE"));
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).hasSize(1);
        assertThat(service.load(asset.getId(),id).document()).isEqualTo(input.doc());
    }

    @Test void compressionCanChangeForNewWritesWithoutChangingExistingReadSemantics() throws Exception {
        var input=input("第一章\n旧的未压缩表示仍按自身记录读取。");var id=save(input);
        var version=versions.findById(id).orElseThrow();var file=files.findById(version.getDocumentFileId()).orElseThrow();
        // Construct an IDENTITY representation, as persisted before V19; do not change logical identity.
        Files.writeString(body(id),input.doc().content());
        file.setContentEncoding("IDENTITY");file.setContentHash(DigestUtil.computeContentHash(body(id)));
        file.setFileSize(Files.size(body(id)));file.setLogicalSize(Files.size(body(id)));files.saveAndFlush(file);
        jdbc.update("UPDATE trash_files SET expected_content_hash=? WHERE id=?",file.getContentHash(),journal(body(id)));
        assertThat(service.load(asset.getId(),id).document()).isEqualTo(input.doc());
        var other=save(input("第一章\n新的压缩正文。"));
        assertThat(files.findById(versions.findById(other).orElseThrow().getDocumentFileId()).orElseThrow().getContentEncoding()).isEqualTo("GZIP");
    }

    @Test void versionAndChapterQueriesDoNotRequireAnAvailableBody() throws Exception {
        var input=input("第一章\n查询目录和资料无需读取全文。");var id=save(input);Files.delete(body(id));
        assertThat(service.listVersions(asset.getId())).singleElement().satisfies(v->assertThat(v.chapterCount()).isEqualTo(1));
        assertThat(versions.findById(id).orElseThrow().getChapterCatalog()).isEqualTo(input.catalog());
    }

    @Test void compressedFormalBodyDownloadsAsTextAndResponseSurvivesVersionDeletion() throws Exception {
        var input=input("第一章\n下载应得到正常中文文本，而不是内部压缩文件。\r\n");var id=save(input);
        var file=files.findById(versions.findById(id).orElseThrow().getDocumentFileId()).orElseThrow();
        var node=nodes.findById(file.getStorageNodeId()).orElseThrow();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/vfs/proxy")
                .param("uri","local://"+node.getId()+"/"+file.getRemotePath()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .bytes(input.doc().content().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Path response=managedReads.borrow(node,VfsFile.builder().storageNodeId(node.getId()).providerType("LOCAL")
                .remotePath(file.getRemotePath()).build()).orElseThrow();
        try {
            var other=save(input("第一章\n另一个版本用于切换"));service.select(asset.getId(),other);
            var intent=journal(body(id));service.removeVersion(asset.getId(),id);assertThat(cleanup.reclaim(intent)).isTrue();
            assertThat(Files.readString(response)).isEqualTo(input.doc().content());
        } finally { temporaryFiles.releaseFile(response); }
    }
    @Test void removeVersionQueuesDurableLocatorAndPreservesOtherVersion() throws Exception {
        var a=save(input("第一章\n保留版本")); var b=save(input("第一章\n删除版本")); var path=body(b); var journal=journal(path);
        service.removeVersion(asset.getId(),b);
        assertThat(Files.exists(path)).isTrue(); assertThat(versions.existsById(b)).isFalse();
        assertThat(cleanup.reclaim(journal)).isTrue(); assertThat(Files.exists(path)).isFalse();
        assertThat(Files.exists(body(a))).isTrue(); assertThat(cleanup.reclaim(journal)).isFalse();
        assertThatThrownBy(()->service.removeVersion(asset.getId(),a)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void workDeletionReclaimsBodyButNotOriginal() throws Exception {
        var i=input("第一章\n作品删除");var id=save(i);var path=body(id);var journal=journal(path);
        assetService.deleteAsset(asset.getId());
        assertThat(assets.existsById(asset.getId())).isFalse(); assertThat(versions.existsById(id)).isFalse();
        assertThat(cleanup.reclaim(journal)).isTrue(); assertThat(Files.exists(path)).isFalse();
        assertThat(Files.exists(Path.of(i.file().getRemotePath()))).isTrue();
    }
    @Test void rollbackLeavesRecoverableJournalInsteadOfOrphanFile() throws Exception {
        var i=input("第一章\n回滚正文");
        var written=new java.util.concurrent.atomic.AtomicReference<Path>();
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->{
            var id=save(i);written.set(body(id));throw new IllegalStateException("测试回滚");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).isEmpty();
        var rows=jdbc.queryForList("SELECT id,file_path,status FROM trash_files WHERE source='BOOK_CONTENT' AND status='PENDING' AND expected_content_hash=? AND file_path=?",
                DigestUtil.computeContentHash(written.get()),written.get().toString());
        assertThat(rows).hasSize(1);
        for(var row:rows) { var path=Path.of((String)row.get("file_path")); cleanup.reclaim((UUID)row.get("id"));assertThat(Files.exists(path)).isFalse(); }
    }
    @Test void cleanupRefusesChangedBytesAndReferencedFile() throws Exception {
        var id=save(input("第一章\n受管正文"));var path=body(id);var j=journal(path);
        jdbc.update("UPDATE trash_files SET status='PENDING' WHERE id=?",j);
        assertThat(cleanup.reclaim(j)).isFalse();
        jdbc.update("UPDATE trash_files SET status='RETAINED' WHERE id=?",j);
        service.releaseAllForAsset(asset.getId()); Files.writeString(path,"其他内容");
        assertThatThrownBy(()->cleanup.reclaim(j)).isInstanceOf(IllegalStateException.class);
        assertThat(Files.readString(path)).isEqualTo("其他内容");
    }

    @Test void fixedContentSaveAndLoadDoNotRequireSourceOrScraperFallback() throws Exception {
        var i=input("第一章\n固定流程读写正文");
        var task=taskForAsset();
        var current=ResolvedMetadata.of(Map.of("title",FieldValue.of("本轮新草稿",Confidence.HIGH)));
        var saved=fixedContentSave.execute(new com.unifiedmedia.cms.product.BookContentSaveStage.Input(
                task.getId(),task.getRunId(),asset.getId(),i.file(),i.doc(),i.catalog(),current),()->{});
        assertThat(saved.registered().metadata().title()).isEqualTo("本轮新草稿");
        assertThat(saved.versionId()).isNotNull();
        Files.delete(Path.of(i.file().getRemotePath()));
        var loaded=service.loadRecovering(saved.assetId(),saved.versionId());
        assertThat(loaded.document()).isEqualTo(i.doc());
        assertThat(loaded.metadata().fields().get("title").value()).isEqualTo("本轮新草稿");
    }

    @Test void coverOverrideMustBelongToSameWork() throws Exception {
        var id=save(input("第一章\n封面归属"));
        var other=assets.saveAndFlush(Asset.builder().title("另一作品").mediaType("BOOK").build());
        var cover=attachments.saveAndFlush(AssetAttachment.builder().asset(other).storageNode(sourceNode)
                .attachmentRole("COVER").fileName("cover.jpg").relativePath(ROOT.resolve("not-created.jpg").toString()).build());
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->jdbc.update(
                "UPDATE asset_content_versions SET cover_attachment_id=? WHERE id=?",cover.getId(),id))).isInstanceOf(RuntimeException.class);
        assertThat(versions.findById(id).orElseThrow().getCoverAttachmentId()).isNull();
    }

    @Test void invalidChapterOffsetIsRejectedBeforeFileOrJournalWrite() throws Exception {
        var i=input("第一章\n章节位置");
        var invalid=ChapterCatalog.of(i.doc().contentHash(),List.of(new ChapterInfo("第一章",1,1,null)),false);
        var count=jdbc.queryForObject("SELECT count(*) FROM trash_files",Integer.class);
        assertThatThrownBy(()->service.store(asset.getId(),i.file(),i.doc(),invalid,ResolvedMetadata.of(Map.of())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files",Integer.class)).isEqualTo(count);
    }

    @Test void restartRecoversStagedLocatorWithoutDeletingRetainedContent() throws Exception {
        var id=save(input("第一章\n启动恢复"));var kept=body(id);var j=journal(kept);
        jdbc.update("UPDATE trash_files SET status='STAGED' WHERE id=?",j);
        var failed=ROOT.resolve(UUID.randomUUID()+".txt"); Files.writeString(failed,"未完成正文");
        var orphan=UUID.randomUUID(); jdbc.update("INSERT INTO trash_files(id,storage_node_id,file_path,source,status,expected_content_hash,created_at) VALUES(?,?,?,'BOOK_CONTENT','STAGED',?,CURRENT_TIMESTAMP)",
                orphan,sourceNode.getId(),failed.toString(),DigestUtil.computeContentHash(failed));
        cleanup.recoverIncompleteWrites();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,j)).isEqualTo("RETAINED");
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,orphan)).isEqualTo("PENDING");
        assertThat(cleanup.reclaim(orphan)).isTrue(); assertThat(Files.exists(failed)).isFalse();
        assertThat(Files.exists(kept)).isTrue();
    }

    AssetAttachment cover(Path path) {
        return attachments.saveAndFlush(AssetAttachment.builder().asset(asset).storageNode(sourceNode)
                .attachmentRole("COVER").fileName("cover.jpg").relativePath(path.toString())
                .contentHash(DigestUtil.computeContentHash(path)).build());
    }
    Path artifact(String suffix) throws Exception {
        var path=ROOT.resolve(UUID.randomUUID()+suffix); Files.writeString(path,"fixture-managed-bytes"); return path;
    }
    UUID artifactJournal(Path path) {
        return jdbc.queryForObject("SELECT id FROM trash_files WHERE source='MANAGED_ARTIFACT' AND file_path=?",UUID.class,path.toString());
    }
    @Test void workDeletionQueuesCoverAndEpubAndPreservesOriginalFormat() throws Exception {
        var image=artifact(".jpg");cover(image);var epub=artifact(".epub");var original=artifact(".txt");
        files.saveAndFlush(AssetFile.builder().assetId(asset.getId()).storageNodeId(sourceNode.getId())
                .remotePath(epub.toString()).fileName("book.epub").mediaCategory("BOOK").mediaFormat("EPUB").mimeType("application/epub+zip")
                .contentHash(DigestUtil.computeContentHash(epub))
                .mediaDetails(Map.of("assetRole","CONVERTED_DOCUMENT")).build());
        files.saveAndFlush(AssetFile.builder().assetId(asset.getId()).storageNodeId(sourceNode.getId())
                .remotePath(original.toString()).fileName("original.txt").mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain")
                .contentHash(DigestUtil.computeContentHash(original))
                .mediaDetails(Map.of("assetRole","ORIGINAL_SOURCE")).build());
        assetService.deleteAsset(asset.getId());
        assertThat(Files.exists(image)).isTrue();assertThat(Files.exists(epub)).isTrue();
        assertThat(resourceCleanup.reclaim(artifactJournal(image))).isTrue();
        assertThat(resourceCleanup.reclaim(artifactJournal(epub))).isTrue();
        assertThat(Files.exists(image)).isFalse();assertThat(Files.exists(epub)).isFalse();
        assertThat(Files.exists(original)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=?",Integer.class,original.toString())).isZero();
    }
    @Test void deleteRollbackDoesNotDeleteBytesOrLeaveDeletionIntent() throws Exception {
        var image=artifact(".jpg");var att=cover(image);
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->{assetService.deleteAsset(asset.getId());throw new IllegalStateException("测试回滚");}))
                .isInstanceOf(IllegalStateException.class);
        assertThat(assets.existsById(asset.getId())).isTrue();assertThat(attachments.existsById(att.getId())).isTrue();
        assertThat(Files.exists(image)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=?",Integer.class,image.toString())).isZero();
    }
    @Test void sharedArtifactCannotBeReclaimedWhileAnotherWorkReferencesIt() throws Exception {
        var image=artifact(".jpg");cover(image);
        var other=assets.saveAndFlush(Asset.builder().title("另一作品").mediaType("BOOK").build());
        // Different LOCAL connection ID, same actual address must still count as a reference.
        var otherNode=nodes.saveAndFlush(StorageNode.builder().name("第二本地连接").providerType("LOCAL").connectionConfig("{}").build());
        attachments.saveAndFlush(AssetAttachment.builder().asset(other).storageNode(otherNode).attachmentRole("COVER")
                .fileName("cover.jpg").relativePath(image.toString()).contentHash(DigestUtil.computeContentHash(image)).build());
        assetService.deleteAsset(asset.getId());
        assertThat(resourceCleanup.reclaim(artifactJournal(image))).isFalse();assertThat(Files.exists(image)).isTrue();
    }
    @Test void changedArtifactAddressIsNotDeleted() throws Exception {
        var image=artifact(".jpg");cover(image);assetService.deleteAsset(asset.getId());
        Files.writeString(image,"new-unrelated-bytes");
        assertThatThrownBy(()->resourceCleanup.reclaim(artifactJournal(image))).isInstanceOf(IllegalStateException.class);
        assertThat(Files.readString(image)).isEqualTo("new-unrelated-bytes");
    }
    @Test void parentDirectoryAliasReferenceProtectsSamePhysicalFile() throws Exception {
        var dir=Files.createDirectory(ROOT.resolve(UUID.randomUUID().toString()));
        var image=dir.resolve("cover.jpg");Files.writeString(image,"alias-fixture");cover(image);
        var alias=ROOT.resolve(UUID.randomUUID().toString());Files.createSymbolicLink(alias,dir);
        var other=assets.saveAndFlush(Asset.builder().title("别名作品").mediaType("BOOK").build());
        attachments.saveAndFlush(AssetAttachment.builder().asset(other).storageNode(sourceNode).attachmentRole("COVER")
                .fileName("cover.jpg").relativePath(alias.resolve("cover.jpg").toString()).contentHash(DigestUtil.computeContentHash(image)).build());
        assetService.deleteAsset(asset.getId());
        assertThat(resourceCleanup.reclaim(artifactJournal(image))).isFalse();
        assertThat(Files.readString(alias.resolve("cover.jpg"))).isEqualTo("alias-fixture");
    }
    @Test void failedDeleteRetainsLocatorAndCanBeRetried() throws Exception {
        var image=artifact(".jpg");cover(image);assetService.deleteAsset(asset.getId());var journal=artifactJournal(image);
        sourceNode.setIsReadonly(true);nodes.saveAndFlush(sourceNode);
        assertThatThrownBy(()->resourceCleanup.reclaim(journal)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,journal)).isEqualTo("PENDING");
        assertThat(Files.exists(image)).isTrue();sourceNode.setIsReadonly(false);nodes.saveAndFlush(sourceNode);
        assertThat(resourceCleanup.reclaim(journal)).isTrue();assertThat(Files.exists(image)).isFalse();
    }
    @Test void attachmentDeleteHttpUsesSameDurableCleanup() throws Exception {
        var image=artifact(".jpg");var att=cover(image);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/attachments/{id}",att.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(attachments.existsById(att.getId())).isFalse();assertThat(assets.existsById(asset.getId())).isTrue();
        assertThat(Files.exists(image)).isTrue();assertThat(resourceCleanup.reclaim(artifactJournal(image))).isTrue();
        assertThat(Files.exists(image)).isFalse();
    }

    @Test void fixedRealRunStoresAndReloadsBookWithoutConversion() throws Exception {
        var inputDir=Files.createDirectory(ROOT.resolve("run-"+UUID.randomUUID()));
        var source=inputDir.resolve("《整理之书》_作者测试员.txt");
        String text="第一章 开始\n不生成 EPUB 也必须留下正式整理成果。\n第二章 继续\n内容二。";
        Files.writeString(source,text);
        var created=productService.createJob("novel-organizer",new com.unifiedmedia.cms.product.ProductJobRequest("无转换整理验证",
                new com.unifiedmedia.cms.product.ProductJobRequest.StoragePath(sourceNode.getId(),inputDir.toString()),
                Map.of("analysis.ai",false,"metadata.jjwxc",false,"metadata.douban",false,"extension.text-cover.generate",false)));
        var job=jobs.findById(created.id()).orElseThrow();
        var run=jobService.startRun(job.getId());jobService.executeRun(run.getId());
        var terminal=runs.findById(run.getId()).orElseThrow();
        assertThat(terminal.getStatus()).as("真实 Run 结果: %s",terminal.getErrorMessage()).isEqualTo(PipelineRunStatus.SUCCESS);
        var task=tasks.findByJobIdOrderByCreatedAtAsc(job.getId()).get(0);
        assertThat(task.getStatus()).isEqualTo("SUCCESS");
        var owner=assets.findById(task.getAssetId()).orElseThrow();
        assertThat(owner.getSelectedContentVersionId()).isNotNull();
        assertThat(task.getContentVersionId()).isEqualTo(owner.getSelectedContentVersionId());
        assertThat(task.getContentVersionSnapshot()).containsEntry("versionId",task.getContentVersionId().toString());
        var loaded=service.load(owner.getId(),owner.getSelectedContentVersionId());
        assertThat(loaded.document().content()).isEqualTo(text);assertThat(loaded.chapters().chapters()).hasSize(2);
        assertThat(files.findByAssetId(owner.getId())).noneMatch(f->"EPUB".equalsIgnoreCase(f.getMediaFormat()));
        assertThat(Files.exists(source)).isTrue();
        var repeated=jobService.startRun(job.getId());jobService.executeRun(repeated.getId());
        assertThat(runs.findById(repeated.getId()).orElseThrow().getStatus()).isEqualTo(PipelineRunStatus.SUCCESS);
        assertThat(tasks.findByJobIdOrderByCreatedAtAsc(job.getId())).hasSize(2)
                .allMatch(t->owner.getId().equals(t.getAssetId()) && owner.getSelectedContentVersionId().equals(t.getContentVersionId()));
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(owner.getId())).hasSize(1);
        assertThat(files.findByAssetId(owner.getId())).hasSize(1);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/assets/{id}/full",owner.getId())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"publisher\":\"当前版本出版社\",\"creators\":[{\"name\":\"当前版本译者\",\"role\":\"TRANSLATOR\"}]}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/pipeline/tasks/{id}/detail",task.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.bookDetail.publisher").value("当前版本出版社"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.creators[?(@.role == 'TRANSLATOR')].name").value(org.hamcrest.Matchers.contains("当前版本译者")));
        assertThat(service.load(owner.getId(),owner.getSelectedContentVersionId()).metadata().fields().get("publisher").value())
                .isEqualTo("当前版本出版社");
    }
    @Test void legacyMergeRejectsVersionOwnershipBeforeAnyChange() throws Exception {
        var id=save(input("第一章\n合并保护"));var originalBody=body(id);
        var target=assets.saveAndFlush(Asset.builder().title("合并目标").mediaType("BOOK").build());
        assertThatThrownBy(()->assetService.autoMerge(target.getId(),List.of(asset.getId())))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("本次未修改资料或文件");
        assertThat(versions.findById(id).orElseThrow().getAssetId()).isEqualTo(asset.getId());
        assertThat(assets.existsById(asset.getId())).isTrue();assertThat(Files.exists(originalBody)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,journal(originalBody))).isEqualTo("RETAINED");
        assertThat(assets.findById(target.getId()).orElseThrow().getTitle()).isEqualTo("合并目标");
    }
    @Test void mergeWithoutContentVersionsRemainsAvailable() {
        var target=assets.saveAndFlush(Asset.builder().title("无正文目标").mediaType("BOOK").build());
        assetService.autoMerge(target.getId(),List.of(asset.getId()));
        assertThat(assets.existsById(target.getId())).isTrue();
        assertThat(assets.existsById(asset.getId())).isFalse();
    }

    void publishCover(Path path) throws Exception {
        publishCover(path,"cover.jpg");
    }
    void publishCover(Path path,String fileName) throws Exception {
        var context=publicationOwner();
        var command=VfsSaveCommand.fromUri("https://example.com/cover.jpg",MediaCategory.IMAGE,
                AssetRole.COVER,TargetEntityType.ASSET_ATTACHMENT,fileName);
        attachmentHandler.savePublication(command,VfsFile.builder().storageNodeId(sourceNode.getId())
                .providerType("LOCAL").remotePath(path.toString()).localPath(path.toString())
                .fileName(fileName).mimeType("image/jpeg").size(Files.size(path))
                .contentHash(DigestUtil.computeContentHash(path)).build(),context);
    }

    @Test void attachmentReplacementQueuesOldLocatorAndCommitsCoverProjectionTogether() throws Exception {
        var oldPath=artifact(".jpg");var existing=cover(oldPath);
        var newPath=artifact(".jpg");Files.writeString(newPath,"replacement-cover-bytes");
        publishCover(newPath);
        var updated=attachments.findById(existing.getId()).orElseThrow();
        assertThat(updated.getRelativePath()).isEqualTo(newPath.toString());
        assertThat(updated.getContentHash()).isEqualTo(DigestUtil.computeContentHash(newPath));
        assertThat(assets.findById(asset.getId()).orElseThrow().getCoverUrl())
                .isEqualTo("local://"+sourceNode.getId()+"/"+newPath);
        assertThat(Files.exists(oldPath)).isTrue();
        assertThat(resourceCleanup.reclaim(artifactJournal(oldPath))).isTrue();
        assertThat(Files.exists(oldPath)).isFalse();assertThat(Files.exists(newPath)).isTrue();
    }

    @Test void attachmentReplacementRollbackPreservesOldAssociationAndNoCleanupIntent() throws Exception {
        var oldPath=artifact(".jpg");var existing=cover(oldPath);
        asset.setCoverUrl(existing.getVfsUri());assets.saveAndFlush(asset);
        var newPath=artifact(".jpg");
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->{
            try { publishCover(newPath); } catch(Exception e) { throw new RuntimeException(e); }
            throw new IllegalStateException("fixture-rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(attachments.findById(existing.getId()).orElseThrow().getRelativePath()).isEqualTo(oldPath.toString());
        assertThat(assets.findById(asset.getId()).orElseThrow().getCoverUrl()).isEqualTo(existing.getVfsUri());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=?",Integer.class,oldPath.toString())).isZero();
        assertThat(Files.exists(oldPath)).isTrue();assertThat(Files.exists(newPath)).isTrue();
        // New physical publication compensation is a separate unfinished boundary;
        // this record-level transaction cannot pretend to roll back the new bytes.
    }

    @Test void repeatedSameAttachmentAddressDoesNotQueueItsCurrentFile() throws Exception {
        var path=artifact(".jpg");var existing=cover(path);
        publishCover(path);publishCover(path);
        assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).hasSize(1);
        assertThat(attachments.findById(existing.getId()).orElseThrow().getRelativePath()).isEqualTo(path.toString());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=?",Integer.class,path.toString())).isZero();
        assertThat(Files.exists(path)).isTrue();
    }

    @Test void differentFilenameCoverBecomesPrimaryWithoutDeletingRetainedOldAttachment() throws Exception {
        var oldPath=artifact(".jpg");var old=cover(oldPath);old.setIsPrimary(true);attachments.saveAndFlush(old);
        var newPath=artifact(".jpg");publishCover(newPath,"new-cover.jpg");
        var rows=attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER");
        assertThat(rows).hasSize(2);
        assertThat(rows.stream().filter(a->Boolean.TRUE.equals(a.getIsPrimary())).map(AssetAttachment::getRelativePath).toList())
                .containsExactly(newPath.toString());
        assertThat(assets.findById(asset.getId()).orElseThrow().getCoverUrl()).isEqualTo("local://"+sourceNode.getId()+"/"+newPath);
        assertThat(Files.exists(oldPath)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path=?",Integer.class,oldPath.toString())).isZero();
    }

    @Test void replacedSharedCoverStillProtectsOtherWork() throws Exception {
        var oldPath=artifact(".jpg");cover(oldPath);
        var other=assets.saveAndFlush(Asset.builder().title("共享旧封面作品").mediaType("BOOK").build());
        attachments.saveAndFlush(AssetAttachment.builder().asset(other).storageNode(sourceNode)
                .attachmentRole("COVER").fileName("cover.jpg").relativePath(oldPath.toString())
                .contentHash(DigestUtil.computeContentHash(oldPath)).build());
        publishCover(artifact(".jpg"));
        assertThat(resourceCleanup.reclaim(artifactJournal(oldPath))).isFalse();
        assertThat(Files.exists(oldPath)).isTrue();
    }

    @Test void concurrentCoverReplacementSerializesLocatorAndProjection() throws Exception {
        var oldPath=artifact(".jpg");var existing=cover(oldPath);
        var first=artifact(".jpg");var second=artifact(".jpg");
        var gate=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var a=pool.submit(()->{gate.await();publishCover(first);return null;});
            var b=pool.submit(()->{gate.await();publishCover(second);return null;});
            gate.countDown();a.get(15,java.util.concurrent.TimeUnit.SECONDS);b.get(15,java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();assertThat(pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
        var current=attachments.findById(existing.getId()).orElseThrow();
        var currentPath=Path.of(current.getRelativePath());
        assertThat(currentPath).isIn(first,second);
        assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).hasSize(1);
        assertThat(assets.findById(asset.getId()).orElseThrow().getCoverUrl())
                .isEqualTo("local://"+sourceNode.getId()+"/"+currentPath);
        var obsolete=currentPath.equals(first)?second:first;
        assertThat(resourceCleanup.reclaim(artifactJournal(oldPath))).isTrue();
        assertThat(resourceCleanup.reclaim(artifactJournal(obsolete))).isTrue();
        assertThat(Files.exists(currentPath)).isTrue();
    }

    @Test void attachmentDatabaseFailureRollsBackPrimaryAndCleanupIntent() throws Exception {
        var oldPath=artifact(".jpg");var old=cover(oldPath);old.setIsPrimary(true);attachments.saveAndFlush(old);
        asset.setCoverUrl(old.getVfsUri());assets.saveAndFlush(asset);
        var newPath=artifact(".jpg");
        // Actual PostgreSQL varchar constraint failure, not a mocked Repository.
        assertThatThrownBy(()->publishCover(newPath,"x".repeat(256)+".jpg")).isInstanceOf(RuntimeException.class);
        var retained=attachments.findById(old.getId()).orElseThrow();
        assertThat(retained.getIsPrimary()).isTrue();
        assertThat(retained.getRelativePath()).isEqualTo(oldPath.toString());
        assertThat(attachments.findByAssetIdAndAttachmentRole(asset.getId(),"COVER")).hasSize(1);
        assertThat(assets.findById(asset.getId()).orElseThrow().getCoverUrl()).isEqualTo(old.getVfsUri());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE file_path IN (?,?)",Integer.class,oldPath.toString(),newPath.toString())).isZero();
        assertThat(Files.exists(oldPath)).isTrue();
    }

    @Test void manualPrimaryAndDeleteKeepAfterCommitCoverProjection() throws Exception {
        var oldPath=artifact(".jpg");var old=cover(oldPath);old.setIsPrimary(true);attachments.saveAndFlush(old);
        var newPath=artifact(".jpg");var newer=cover(newPath);
        asset.setCoverUrl(old.getVfsUri());assets.saveAndFlush(asset);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/attachments/{id}/set-primary",newer.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.isPrimary").value(true));
        assertThat(assets.findById(asset.getId()).orElseThrow().getCoverUrl())
                .isEqualTo("local://"+sourceNode.getId()+"/"+newPath);
        assertThat(workMetadata.findById(asset.getId()).orElseThrow().getCoverAttachmentId()).isEqualTo(newer.getId());
        assertThat(versions.findByAssetIdOrderByCreatedAtAsc(asset.getId())).isEmpty();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/attachments/asset/{id}",asset.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[?(@.isPrimary == true)].id").value(org.hamcrest.Matchers.contains(newer.getId().toString())));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/attachments/{id}",newer.getId()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(assets.findById(asset.getId()).orElseThrow().getCoverUrl())
                .isEqualTo("local://"+sourceNode.getId()+"/"+oldPath);
        assertThat(workMetadata.findById(asset.getId()).orElseThrow().getCoverAttachmentId()).isEqualTo(old.getId());
        new TransactionTemplate(manager).executeWithoutResult(s->versionImages.selectCover(
                assets.lockContentOwner(asset.getId()).orElseThrow(),null,null));
        coverSync.syncCoverUrl(asset.getId());
        assertThat(workMetadata.findById(asset.getId()).orElseThrow().getCoverAttachmentId()).isNull();
        assertThat(assets.findById(asset.getId()).orElseThrow().getCoverUrl()).isNull();
        assertThat(attachments.existsById(old.getId())).isTrue();
        assertThat(Files.exists(oldPath)).isTrue();assertThat(Files.exists(newPath)).isTrue();
    }

    @Autowired com.unifiedmedia.cms.service.AssetAttachmentService coverSync;

    VfsSaveCommand moveCommand(Path source,Path target) {
        return VfsSaveCommand.fromUri("local://"+sourceNode.getId()+"/"+source,
                MediaCategory.BOOK,AssetRole.ORIGINAL_SOURCE,TargetEntityType.ASSET_FILE,
                target.getFileName().toString(),SourceFileAction.MOVE);
    }
    PublicationOwner publicationOwner() { return publicationOwner(null); }
    PublicationOwner publicationOwner(UUID version) {
        return new PublicationOwner(asset.getId(),version,null,null,Set.of());
    }
    com.unifiedmedia.cms.pipeline.executor.VfsSaveExecutor.ExecuteResult executePublication(PublicationOwner owner,List<VfsSaveCommand> commands) {
        var batch=new com.unifiedmedia.cms.pipeline.executor.PublicationBatch(UUID.randomUUID(),owner,new AssetDraft(),null,
                sourceNode.getId().toString(),ROOT.toString(),(level,message)->{},()->{});
        return executor.execute(commands,batch,target->switch(target) {
            case ASSET_FILE -> fileHandler::savePublication;
            case ASSET_ATTACHMENT -> attachmentHandler::savePublication;
            default -> throw new IllegalArgumentException("Unsupported test publication");
        });
    }
    UUID moveIntent(Path source) {
        return jdbc.queryForObject("SELECT id FROM trash_files WHERE source='SOURCE_MOVE' AND file_path=? ORDER BY created_at DESC LIMIT 1",
                UUID.class,source.toString());
    }
    PublicationRecordWriter failSourceDeleteAfterSave() {
        return new PublicationRecordWriter() {
            public void savePublication(VfsSaveCommand cmd,VfsFile result,PublicationOwner context) {
                fileHandler.savePublication(cmd,result,context);
                sourceNode.setIsReadonly(true);nodes.saveAndFlush(sourceNode);
            }
        };
    }

    @Test void moveThroughActualExecutorCommitsDestinationBeforeSourceCleanup() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        var result=executePublication(publicationOwner(),List.of(moveCommand(source,target).withTargetRelativePath(target.getFileName().toString())));
        assertThat(result.hasFailures()).isFalse();
        assertThat(Files.readString(target)).isEqualTo("fixture-managed-bytes");assertThat(Files.exists(source)).isFalse();
        assertThat(files.findByAssetId(asset.getId())).singleElement().satisfies(f->{
            assertThat(f.getRemotePath()).isEqualTo(target.toString());
            assertThat(f.getContentHash()).isEqualTo(DigestUtil.computeContentHash(target));
        });
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,moveIntent(source))).isEqualTo("DELETED");
        assertThat(files.findByAssetId(asset.getId()).get(0).getMediaDetails()).containsEntry("actualSourceFileAction","MOVE");
    }

    @Test void moveDatabaseFailureNeverDeletesSource() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        var failing=new PublicationRecordWriter() {

            public void savePublication(VfsSaveCommand cmd,VfsFile result,PublicationOwner context) {
                fileHandler.savePublication(cmd,result,context);
                throw new IllegalStateException("fixture-database-failure");
            }
        };
        assertThatThrownBy(()->movePublication.publishFile(moveCommand(source,target),sourceNode,target.toString(),publicationOwner(),failing))
                .isInstanceOf(IllegalStateException.class);
        assertThat(Files.readString(source)).isEqualTo("fixture-managed-bytes");
        assertThat(files.findByAssetId(asset.getId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE source='SOURCE_MOVE' AND file_path=?",Integer.class,source.toString())).isZero();
        var targetIntent=artifactJournal(target);
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,targetIntent)).isEqualTo("PENDING");
        assertThat(resourceCleanup.reclaim(targetIntent)).isTrue();
        assertThat(Files.exists(target)).isFalse();assertThat(Files.exists(source)).isTrue();
    }

    @Test void moveDeleteFailureLeavesCommittedDestinationAndDurableRetry() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        assertThatThrownBy(()->movePublication.publishFile(moveCommand(source,target),sourceNode,target.toString(),publicationOwner(),failSourceDeleteAfterSave()))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.executor.SourceMovePublication.SourceCleanupPendingException.class);
        assertThat(Files.exists(source)).isTrue();assertThat(Files.exists(target)).isTrue();
        assertThat(files.findByAssetId(asset.getId())).hasSize(1);
        var intent=moveIntent(source);
        assertThat(files.findByAssetId(asset.getId()).get(0).getMediaDetails()).containsEntry("actualSourceFileAction","COPY");
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,intent)).isEqualTo("PENDING");
        sourceNode.setIsReadonly(false);nodes.saveAndFlush(sourceNode);
        assertThat(resourceCleanup.reclaim(intent)).isTrue();assertThat(Files.exists(source)).isFalse();
        assertThat(Files.exists(target)).isTrue();
    }

    @Test void deferredMoveNeverDeletesChangedSourceOrWhenDestinationMissing() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        assertThatThrownBy(()->movePublication.publishFile(moveCommand(source,target),sourceNode,target.toString(),publicationOwner(),failSourceDeleteAfterSave()))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.executor.SourceMovePublication.SourceCleanupPendingException.class);
        sourceNode.setIsReadonly(false);nodes.saveAndFlush(sourceNode);var intent=moveIntent(source);
        Files.writeString(source,"new-source-content");
        assertThatThrownBy(()->resourceCleanup.reclaim(intent)).isInstanceOf(IllegalStateException.class);
        assertThat(Files.readString(source)).isEqualTo("new-source-content");
        Files.writeString(source,"fixture-managed-bytes");Files.delete(target);
        assertThatThrownBy(()->resourceCleanup.reclaim(intent)).isInstanceOf(IllegalStateException.class);
        assertThat(Files.exists(source)).isTrue();
    }

    @Test void moveToLocalLinkAliasDoesNotDeleteItsSource() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");Files.createLink(target,source);
        movePublication.publishFile(moveCommand(source,target),sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        assertThat(Files.isSameFile(source,target)).isTrue();assertThat(Files.exists(source)).isTrue();
        assertThat(files.findByAssetId(asset.getId()).get(0).getMediaDetails()).containsEntry("actualSourceFileAction","REUSE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trash_files WHERE source='SOURCE_MOVE' AND file_path=?",Integer.class,source.toString())).isZero();
    }

    @Test void moveRefusesUnownedExistingTargetWithoutOverwritingEitherFile() throws Exception {
        var source=artifact(".txt");var target=artifact(".txt");Files.writeString(target,"unowned-target");
        assertThatThrownBy(()->movePublication.publishFile(moveCommand(source,target),sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication))
                .isInstanceOf(IllegalStateException.class);
        assertThat(Files.readString(source)).isEqualTo("fixture-managed-bytes");assertThat(Files.readString(target)).isEqualTo("unowned-target");
        assertThat(files.findByAssetId(asset.getId())).isEmpty();
    }

    @Test void moveRetryReusesCommittedTargetWithoutDuplicateFileRecords() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        assertThatThrownBy(()->movePublication.publishFile(moveCommand(source,target),sourceNode,target.toString(),publicationOwner(),failSourceDeleteAfterSave()))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.executor.SourceMovePublication.SourceCleanupPendingException.class);
        sourceNode.setIsReadonly(false);nodes.saveAndFlush(sourceNode);
        movePublication.publishFile(moveCommand(source,target),sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        assertThat(files.findByAssetId(asset.getId())).hasSize(1);assertThat(Files.exists(source)).isFalse();
        assertThat(Files.readString(target)).isEqualTo("fixture-managed-bytes");
    }

    @Test void moveCannotDeleteAnotherWorksSharedSource() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        var other=assets.saveAndFlush(Asset.builder().title("来源共享作品").mediaType("BOOK").build());
        files.saveAndFlush(AssetFile.builder().assetId(other.getId()).storageNodeId(sourceNode.getId())
                .remotePath(source.toString()).fileName("original.txt").mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain")
                .contentHash(DigestUtil.computeContentHash(source)).mediaDetails(Map.of("assetRole","ORIGINAL_SOURCE")).build());
        assertThatThrownBy(()->movePublication.publishFile(moveCommand(source,target),sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication))
                .isInstanceOf(com.unifiedmedia.cms.pipeline.executor.SourceMovePublication.SourceCleanupPendingException.class);
        assertThat(Files.exists(source)).isTrue();assertThat(Files.exists(target)).isTrue();
        assertThat(files.findByAssetId(other.getId())).hasSize(1);
    }

    @Test void moveRelocatesItsOwnExistingOriginalRecordInsteadOfDuplicatingIt() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        var original=files.saveAndFlush(AssetFile.builder().assetId(asset.getId()).storageNodeId(sourceNode.getId())
                .remotePath(source.toString()).fileName("original.txt").mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain")
                .contentHash(DigestUtil.computeContentHash(source)).mediaDetails(Map.of("assetRole","ORIGINAL_SOURCE")).build());
        movePublication.publishFile(moveCommand(source,target),sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        assertThat(files.findByAssetId(asset.getId())).singleElement().satisfies(f->{
            assertThat(f.getId()).isEqualTo(original.getId());assertThat(f.getRemotePath()).isEqualTo(target.toString());
            assertThat(f.getFileName()).isEqualTo(target.getFileName().toString());
            assertThat(f.getMediaDetails()).containsEntry("actualSourceFileAction","MOVE");
        });
        assertThat(Files.exists(source)).isFalse();assertThat(Files.exists(target)).isTrue();
    }

    @Test void readOnlyMoveTargetIsRejectedBeforePhysicalWrites() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        var readonly=nodes.saveAndFlush(StorageNode.builder().name("只读输出").providerType("LOCAL")
                .connectionConfig("{}").isReadonly(true).build());
        assertThatThrownBy(()->movePublication.publishFile(moveCommand(source,target),readonly,target.toString(),publicationOwner(),fileHandler::savePublication))
                .isInstanceOf(IllegalStateException.class);
        assertThat(Files.exists(source)).isTrue();assertThat(Files.exists(target)).isFalse();
    }

    @Test void moveAcrossDistinctLocalConnectionsUsesCommittedDestinationNode() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        var otherNode=nodes.saveAndFlush(StorageNode.builder().name("独立输出连接").providerType("LOCAL").connectionConfig("{}").build());
        movePublication.publishFile(moveCommand(source,target),otherNode,target.toString(),publicationOwner(),fileHandler::savePublication);
        assertThat(files.findByAssetId(asset.getId())).singleElement().satisfies(f->assertThat(f.getStorageNodeId()).isEqualTo(otherNode.getId()));
        assertThat(Files.exists(source)).isFalse();assertThat(Files.readString(target)).isEqualTo("fixture-managed-bytes");
    }

    @Test void copyCommandCannotAuthorizeSourceDeletionThroughMoveBoundary() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        var copy=VfsSaveCommand.fromUri("local://"+sourceNode.getId()+"/"+source,MediaCategory.BOOK,
                AssetRole.ORIGINAL_SOURCE,TargetEntityType.ASSET_FILE,"copy.txt",SourceFileAction.COPY);
        assertThatThrownBy(()->movePublication.publishFile(copy,sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication))
                .isInstanceOf(IllegalStateException.class);
        assertThat(Files.exists(source)).isTrue();assertThat(Files.exists(target)).isFalse();
    }

    @Test void concurrentMoveToSameTargetCannotOverwriteInFlightPublication() throws Exception {
        var first=artifact(".txt");var second=artifact(".txt");Files.writeString(second,"second-different-bytes");
        var target=ROOT.resolve(UUID.randomUUID()+".txt");
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var waiting=new PublicationRecordWriter() {

            public void savePublication(VfsSaveCommand cmd,VfsFile file,PublicationOwner ctx) {
                entered.countDown();
                try { if (!release.await(10,java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("fixture-timeout"); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt();throw new IllegalStateException("fixture-interrupted"); }
                fileHandler.savePublication(cmd,file,ctx);
            }
        };
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var winner=pool.submit(()->{movePublication.publishFile(moveCommand(first,target),sourceNode,target.toString(),publicationOwner(),waiting);return null;});
            assertThat(entered.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            try {
                assertThatThrownBy(()->movePublication.publishFile(moveCommand(second,target),sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication))
                        .isInstanceOf(IllegalStateException.class).hasMessageContaining("正在发布");
            } finally { release.countDown(); }
            winner.get(15,java.util.concurrent.TimeUnit.SECONDS);
        } finally { release.countDown();pool.shutdownNow();assertThat(pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue(); }
        assertThat(Files.readString(target)).isEqualTo("fixture-managed-bytes");
        assertThat(Files.exists(first)).isFalse();assertThat(Files.readString(second)).isEqualTo("second-different-bytes");
        assertThat(files.findByAssetId(asset.getId())).hasSize(1);
    }

    @Test void moveRejectsAnUncommittedOuterTransactionBeforePhysicalWrites() throws Exception {
        var source=artifact(".txt");var target=ROOT.resolve(UUID.randomUUID()+".txt");
        assertThatThrownBy(()->new TransactionTemplate(manager).executeWithoutResult(s->
                movePublication.publishFile(moveCommand(source,target),sourceNode,target.toString(),publicationOwner(),fileHandler::savePublication)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(Files.exists(source)).isTrue();assertThat(Files.exists(target)).isFalse();
    }

    @Test void restartRecoversStagedMoveDestinationWithoutDeletingItsSource() throws Exception {
        var source=artifact(".txt");var incomplete=artifact(".txt");var id=UUID.randomUUID();
        jdbc.update("INSERT INTO trash_files(id,storage_node_id,file_path,source,status,expected_content_hash,created_at) VALUES(?,?,?,'MANAGED_ARTIFACT','STAGED',?,CURRENT_TIMESTAMP)",
                id,sourceNode.getId(),incomplete.toString(),DigestUtil.computeContentHash(incomplete));
        cleanup.recoverIncompleteWrites();
        assertThat(jdbc.queryForObject("SELECT status FROM trash_files WHERE id=?",String.class,id)).isEqualTo("PENDING");
        assertThat(resourceCleanup.reclaim(id)).isTrue();
        assertThat(Files.exists(incomplete)).isFalse();assertThat(Files.exists(source)).isTrue();
    }
    static Map<String,Object> edge(String id,String from,String fromPort,String to,String toPort) {
        return Map.of("id",id,"sourceNodeId",from,"sourcePortId",fromPort,"targetNodeId",to,"targetPortId",toPort);
    }
}
