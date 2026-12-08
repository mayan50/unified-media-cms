package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.organizer.spi.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrganizerExtensionContractTest {
    @Test void imageExtensionsAreOptInAndAlwaysConsumeFinalMetadataAfterTextRegardlessOfUiOrder(){
        var registry=OrganizerTestSources.registry();var text=extension("extension.fixture.text","TextFixture");
        var imageNode=mock(BookImagePlugin.class);
        var image=new OrganizerSourceRegistry.Extension("extension.text-cover.generate","TextCoverNode","text-cover","文字封面","补封面",imageNode);
        when(registry.extensions()).thenReturn(List.of(image,text));var catalog=new BuiltInProductCatalog(registry);
        assertThat(catalog.normalizeOptions(Map.of())).containsEntry(image.id(),false).containsEntry(text.id(),false);
        assertThat(catalog.normalizeOptions(Map.of(image.id(),true,text.id(),true,"extensionOrder",List.of(image.id(),text.id()))))
                .containsEntry(image.id(),true).containsEntry(text.id(),true)
                .containsEntry("extensionOrder",List.of(image.id(),text.id()));
    }
    private OrganizerSourceRegistry.Extension extension(String id,String type){
        var node=mock(BookSupplementPlugin.class);
        when(node.declaration()).thenReturn(new BookExtension.Declaration(id,id,"fixture",Set.of()));
        when(node.settings()).thenReturn(new BookPluginSettings(type,new PluginConfigurationSpec(List.of(),Set.of())));
        return new OrganizerSourceRegistry.Extension(id,type,"fixture-plugin",id,"fixture",node);
    }
    @Test void dynamicExtensionsAreOptInOrderedAndHaveIndependentAcceptanceBoundaries(){
        var registry=OrganizerTestSources.registry();var a=extension("extension.a","FixtureA");var b=extension("extension.b","FixtureB");
        when(registry.extensions()).thenReturn(List.of(a,b));var catalog=new BuiltInProductCatalog(registry);
        assertThat(catalog.normalizeOptions(Map.of())).containsEntry(a.id(),false).containsEntry(b.id(),false);
        assertThat(catalog.normalizeOptions(Map.of(a.id(),true,b.id(),true,"extensionOrder",List.of(b.id(),a.id()))))
                .containsEntry("extensionOrder",List.of(b.id(),a.id()));
        assertThatThrownBy(()->catalog.normalizeOptions(Map.of("extensionOrder",List.of(a.id(),a.id())))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->catalog.normalizeOptions(Map.of("extensionOrder",List.of("extension.missing")))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void hostRejectsUnsupportedFieldsAndProtectsBaselineAndLocks(){
        var view=new OrganizerMetadataView(Map.of("author","original","tags",List.of("existing")),Set.of("summary"),false);
        var proposal=new EnrichmentResult("untrusted-label",Map.of("author",new FieldValue("replacement",Confidence.HIGH,null,true),
                "summary",new FieldValue("locked change",Confidence.HIGH,null,true),"categories",new FieldValue(List.of("category"),Confidence.MEDIUM,null,true)),1000);
        var accepted=view.accept(proposal,"extension.fixture");
        // 采用的分类字段之外，宿主在边界自附来源观察（原词留证）；受保护的 author/锁字段不产生观察。
        assertThat(accepted.fields()).containsOnlyKeys("categories",BookTaxonomy.SOURCES);
        assertThat(BookTaxonomy.observations(accepted.fields().get(BookTaxonomy.SOURCES).value()))
                .singleElement().satisfies(o->assertThat(o.terms()).isEqualTo(List.of("category")));
        assertThat(accepted.fields().get("categories").locked()).isFalse();
        assertThat(accepted.source()).isEqualTo("extension.fixture");assertThat(accepted.sourcePriority()).isEqualTo(-1000);
        assertThatThrownBy(()->view.accept(new EnrichmentResult("fixture",Map.of("unknown",new FieldValue("value",Confidence.HIGH,null,false)),0),"extension.fixture")).isInstanceOf(IllegalArgumentException.class);
        assertThat(new OrganizerMetadataView(Map.of(),Set.of(),true).accept(proposal,"extension.fixture").fields()).isEmpty();
        var whitespace=new OrganizerMetadataView(Map.of("summary","\u00a0\u3000"),Set.of(),false);
        assertThat(whitespace.accept(new EnrichmentResult("fixture",Map.of("summary",new FieldValue("补充简介",Confidence.MEDIUM,null,false)),0),"extension.fixture").fields()).containsKey("summary");
        assertThatThrownBy(()->view.accept(new EnrichmentResult("fixture",Map.of("categories",new FieldValue("not-a-list",Confidence.MEDIUM,null,false)),0),"extension.fixture")).isInstanceOf(IllegalArgumentException.class);
        var mutable=new ArrayList<>(List.of("分类"));
        var immutable=view.accept(new EnrichmentResult("fixture",Map.of("categories",new FieldValue(mutable,Confidence.MEDIUM,null,false)),0),"extension.fixture");mutable.clear();
        assertThat(immutable.fields().get("categories").value()).isEqualTo(List.of("分类"));
        var originalTags=new ArrayList<>(List.of("已有标签"));var readOnly=new OrganizerMetadataView(Map.of("tags",originalTags),Set.of(),false);originalTags.clear();
        assertThat(readOnly.values().get("tags")).isEqualTo(List.of("已有标签"));
    }
    @Test void extensionsCannotForgeSystemSourceEvidenceButHostBoundaryKeepsRawSourceTerms(){
        var view=new OrganizerMetadataView(Map.of(),Set.of(),false,
                new BookMetadataVocabulary(List.of("百合"),List.of()));
        // 1) 插件不得在提案里夹带宿主的来源证据键（或任何系统键）：整份提案拒绝
        var forgery=new EnrichmentResult("extension.fixture",Map.of(
                "categories",FieldValue.of(List.of("GL"),Confidence.MEDIUM),
                BookTaxonomy.SOURCES,FieldValue.of(List.of(Map.of("source","official","field","categories",
                        "terms",List.of("百合"),"ruleVersion","forged")),Confidence.HIGH)));
        assertThatThrownBy(()->view.accept(forgery,"extension.fixture"))
                .isInstanceOf(IllegalArgumentException.class);

        // 2) 宿主边界在归一化之前留证：业务采用值=百合，宿主自附的系统证据键记录原词 Girls' Love
        //    （受控扩展 id、原词、URL、规则版本）。证据键由宿主写入，与插件伪造按所有权区分。
        var accepted=view.accept(new EnrichmentResult("extension.fixture",Map.of(
                "categories",new FieldValue(List.of("Girls' Love"),Confidence.MEDIUM,"https://example.test/book",false))),
                "extension.fixture");
        assertThat(accepted.fields().get("categories").value()).isEqualTo(List.of("百合"));
        var boundary=BookTaxonomy.observations(accepted.fields().get(BookTaxonomy.SOURCES).value());
        assertThat(boundary).singleElement().satisfies(o->{
            assertThat(o.source()).isEqualTo("extension.fixture");
            assertThat(o.field()).isEqualTo("categories");
            assertThat(o.terms()).isEqualTo(List.of("Girls' Love"));
            assertThat(o.url()).isEqualTo("https://example.test/book");
            assertThat(o.ruleVersion()).isEqualTo(BookTaxonomy.ruleVersion());
        });

        // 3) 经宿主完整解析链后：采用值仍是百合，来源原词不被二次归一化成百合
        var resolved=BookMetadataResolution.resolve(List.of(accepted),new AssetDraft(),new BookDetailDraft(),List.of(),false).metadata();
        assertThat(resolved.fields().get("categories").value()).isEqualTo(List.of("百合"));
        var observations=BookTaxonomy.observations(resolved.fields().get(BookTaxonomy.SOURCES).value());
        assertThat(observations).singleElement().satisfies(o->{
            assertThat(o.source()).isEqualTo("extension.fixture");
            assertThat(o.field()).isEqualTo("categories");
            assertThat(o.terms()).isEqualTo(List.of("Girls' Love"));
        });

        // 3.1) 词表为空时同样按规范词表采用百合；边界留证仍是原词
        var emptyVocabView=new OrganizerMetadataView(Map.of(),Set.of(),false);
        var emptyVocabAccepted=emptyVocabView.accept(new EnrichmentResult("extension.fixture",Map.of(
                "categories",FieldValue.of(List.of("Girls' Love"),Confidence.MEDIUM))),"extension.fixture");
        assertThat(emptyVocabAccepted.fields().get("categories").value()).isEqualTo(List.of("百合"));
        assertThat(BookTaxonomy.observations(emptyVocabAccepted.fields().get(BookTaxonomy.SOURCES).value()))
                .singleElement().extracting(BookTaxonomy.Observation::terms).isEqualTo(List.of("Girls' Love"));

        // 4) 库内真实词形为 GL 时采用 GL；原词依旧是 Girls' Love（GL 是受控别名，Girls' Love 是历史别名）
        var libraryView=new OrganizerMetadataView(Map.of(),Set.of(),false,
                new BookMetadataVocabulary(List.of("GL"),List.of()));
        var libraryAccepted=libraryView.accept(new EnrichmentResult("extension.fixture",Map.of(
                "categories",FieldValue.of(List.of("Girls' Love"),Confidence.MEDIUM))),"extension.fixture");
        assertThat(libraryAccepted.fields().get("categories").value()).isEqualTo(List.of("GL"));
        assertThat(BookTaxonomy.observations(libraryAccepted.fields().get(BookTaxonomy.SOURCES).value()))
                .singleElement().extracting(BookTaxonomy.Observation::terms).isEqualTo(List.of("Girls' Love"));
    }

    @Test void hostEvidenceCoversTagsAndIsRecordedOnlyForFieldsActuallyAdopted(){
        // tags 同样在原词形态留证；非空/锁定字段不采用，也不产生该字段的来源观察
        var protectedView=new OrganizerMetadataView(
                Map.of("categories",List.of("已有分类"),"tags",List.of()),Set.of(),false,
                new BookMetadataVocabulary(List.of("百合"),List.of("百合")));
        var accepted=protectedView.accept(new EnrichmentResult("extension.fixture",Map.of(
                "categories",FieldValue.of(List.of("Girls' Love"),Confidence.MEDIUM),
                "tags",FieldValue.of(List.of("Girls' Love","职场"),Confidence.MEDIUM))),"extension.fixture");
        assertThat(accepted.fields()).doesNotContainKey("categories");
        assertThat(accepted.fields().get("tags").value()).isEqualTo(List.of("百合","职场"));
        var observations=BookTaxonomy.observations(accepted.fields().get(BookTaxonomy.SOURCES).value());
        assertThat(observations).singleElement().satisfies(o->{
            assertThat(o.field()).isEqualTo("tags");
            assertThat(o.terms()).isEqualTo(List.of("Girls' Love","职场"));
        });

        var lockedView=new OrganizerMetadataView(Map.of(),Set.of("tags"),false,
                new BookMetadataVocabulary(List.of(),List.of()));
        var none=lockedView.accept(new EnrichmentResult("extension.fixture",Map.of(
                "tags",FieldValue.of(List.of("Girls' Love"),Confidence.MEDIUM))),"extension.fixture");
        assertThat(none.fields()).doesNotContainKey("tags").doesNotContainKey(BookTaxonomy.SOURCES);
    }
    @Test void readinessUsesDeclaredModelFieldsAndPluginValidationWithoutInference(){
        var registry=OrganizerTestSources.registry();var ordinary=extension("extension.rules","Rules");var model=extension("extension.model","Model");
        when(registry.extensions()).thenReturn(List.of(ordinary,model));
        when(model.implementation().settings()).thenReturn(new BookPluginSettings("Model",new PluginConfigurationSpec(List.of(ConfigFieldDef.aiModel("chosenModel","Model")),Set.of())));
        var defaults=mock(com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.class);
        var config=Map.<String,Object>of("chosenModel",UUID.randomUUID()+"/fixture");
        when(defaults.effective("Rules",Map.of())).thenReturn(Map.of());when(defaults.effective("Model",Map.of())).thenReturn(config);
        var ai=mock(com.unifiedmedia.cms.ai.AiCapabilityService.class);
        var service=new OrganizerCapabilityService(mock(com.unifiedmedia.cms.service.SettingsService.class),mock(com.unifiedmedia.cms.plugin.SourceSearchService.class),defaults,registry);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"ai",ai);
        assertThat(service.check(ordinary.id()).configured()).isTrue();verifyNoInteractions(ai);
        assertThat(service.check(model.id()).configured()).isTrue();verify(ai).freeze(AiCapability.ModelRef.parse((String)config.get("chosenModel")));
        verify(model.implementation()).validateConfiguration(config);
        doThrow(new IllegalArgumentException("private-value")).when(ordinary.implementation()).validateConfiguration(Map.of());
        assertThat(service.check(ordinary.id()).configured()).isFalse();assertThat(service.check(ordinary.id()).reason()).doesNotContain("private-value");
    }
}
