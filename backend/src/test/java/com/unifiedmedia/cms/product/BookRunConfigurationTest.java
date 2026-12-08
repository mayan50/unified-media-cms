package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.ai.AiCapabilityService;
import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.plugin.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookRunConfigurationTest {
    final BookInformationConfiguration information=mock(BookInformationConfiguration.class);
    final BookMetadataConfiguration metadata=mock(BookMetadataConfiguration.class);
    final BookSupplementConfiguration supplements=mock(BookSupplementConfiguration.class);
    final BookImageConfiguration images=mock(BookImageConfiguration.class);
    final Pf4jPluginManager plugins=mock(Pf4jPluginManager.class);
    final OrganizerInternetService internet=mock(OrganizerInternetService.class);
    final AiCapabilityService ai=mock(AiCapabilityService.class);
    final WebSearchCapabilityService search=mock(WebSearchCapabilityService.class);
    final com.unifiedmedia.cms.service.StorageRoutingService routing=mock(com.unifiedmedia.cms.service.StorageRoutingService.class);
    final BookRunConfiguration freezer=new BookRunConfiguration(information,metadata,supplements,images,plugins,internet,ai,search,routing);
    final UUID output=UUID.randomUUID();

    void prepare(String model) {
        when(metadata.freeze(anyList(),anyMap(),anyInt(),anyBoolean())).thenReturn(new BookMetadataConfiguration.Plan(List.of()));
        when(plugins.captureBookExtensions()).thenReturn(Map.of());
        for(var format:List.of(MediaFormat.TXT,MediaFormat.EPUB)) {
            var plan=new BookInformationStage.Plan(format,"reader","1","identity","2","chapters","3");
            when(information.freeze(eq(format),anyBoolean())).thenReturn(new BookInformationConfiguration.Plan(plan,
                    new NodeDefaultSettingsService.FrozenBookSettings("reader","1","reader",Map.of(),Map.of()),
                    new NodeDefaultSettingsService.FrozenBookSettings("identity","2","identity",Map.of("aiModel",model),Map.of())));
        }
        when(internet.freezeRun(anyMap())).thenAnswer(call->call.getArgument(0));
        when(ai.freezeRun(anyMap(),anyList())).thenAnswer(call->call.getArgument(0));
        when(search.freezeRun(anyMap(),anyList())).thenAnswer(call->call.getArgument(0));
    }
    BookRunConfiguration.Request request(List<String> extensions,Map<String,Map<String,Object>> overrides,boolean identityAi) {
        return new BookRunConfiguration.Request(List.of(MediaFormat.TXT,MediaFormat.EPUB),List.of(),extensions,overrides,
                identityAi,false,3,true,List.of("title"),null,null,PublicationPolicy.defaultPolicy(),output,"/managed",Map.of());
    }
    @Test void freezesEveryFormatAndDeduplicatesIdentityConnectionWithoutNodes() {
        String model=new AiCapability.ModelRef(UUID.randomUUID(),"fixture").configurationValue();prepare(model);
        var frozen=freezer.freeze(request(List.of(),Map.of(),true),Map.of("fixture","kept"));
        assertEquals(MediaFormat.EPUB,frozen.plan().forFormat(MediaFormat.EPUB).information().plugins().format());
        assertThrows(IllegalArgumentException.class,()->frozen.plan().forFormat(MediaFormat.PDF));
        verify(ai).freezeRun(anyMap(),eq(List.of(new AiCapabilityService.ModelUse("identity",model,true))));
        verify(search).freezeRun(anyMap(),eq(List.of()));
        assertEquals("kept",frozen.privateConnections().get("fixture"));
        assertEquals(false,((Map<?,?>)frozen.privateConnections().get(PipelineKeys.PRODUCT_OPTIONS)).get("internetSupplement"));
        verifyNoInteractions(supplements,images);
    }
    @Test void imageUiOrderDoesNotMoveImagesBeforeContentAndSupplementOrderIsStable() {
        prepare("");var first=mock(BookSupplementPlugin.class);var second=mock(BookSupplementPlugin.class);var image=mock(BookImagePlugin.class);
        when(image.recipeId()).thenReturn("cover");
        when(plugins.captureBookExtensions()).thenReturn(Map.of(
                "extension.first",new Pf4jPluginManager.ExtensionCapability("first","1",first,null,null,null),
                "extension.second",new Pf4jPluginManager.ExtensionCapability("second","1",second,null,null,null),
                "extension.cover",new Pf4jPluginManager.ExtensionCapability("cover","1",image,null,null,null)));
        for(String id:List.of("first","second")) {
            var plan=new BookSupplementConfiguration.Plan("extension."+id,
                    new NodeDefaultSettingsService.FrozenBookSettings(id,"1",id,Map.of(),Map.of()),Set.of());
            when(supplements.freeze(eq(plan.extensionId()),anyMap())).thenReturn(plan);
            when(supplements.modelUses(plan)).thenReturn(List.of());when(supplements.searchConsumers(plan)).thenReturn(List.of());
        }
        var recipe=new GeneratedImageRecipe("cover","1","cover",Map.of("theme","navy"));
        when(images.freeze("cover",Map.of("theme","navy"))).thenReturn(recipe);
        var frozen=freezer.freeze(request(List.of("extension.cover","extension.second","extension.first"),
                Map.of("extension.cover",Map.of("theme","navy")),false),Map.of());
        assertEquals(List.of("extension.second","extension.first"),frozen.plan().forFormat(MediaFormat.TXT).supplements()
                .stream().map(BookSupplementConfiguration.Plan::extensionId).toList());
        assertEquals(List.of(recipe),frozen.plan().publication().images());
    }
    @Test void planRoundTripsAsBusinessDataWithoutExecutableGraph() throws Exception {
        prepare("");var original=freezer.freeze(request(List.of(),Map.of(),false),Map.of()).plan();
        var mapper=new ObjectMapper();var json=mapper.writeValueAsString(original);
        var restored=mapper.readValue(json,BookRunConfiguration.Plan.class);
        assertEquals(original,restored);assertFalse(json.contains("edges"));assertFalse(json.contains("topoNodes"));
        assertThrows(IllegalArgumentException.class,()->new BookRunConfiguration.Plan(0,original.content(),original.publication(),true));
    }
    @Test void selectedDestinationCapturesPathRuleAndEditsDoNotChangeFrozenPlan() {
        prepare("");when(routing.templateForTarget(output,"/managed","BOOK")).thenReturn("before/{{material.fileName}}");
        var frozen=freezer.freeze(request(List.of(),Map.of(),false),Map.of());
        when(routing.templateForTarget(output,"/managed","BOOK")).thenReturn("after/{{material.fileName}}");
        assertEquals("before/{{material.fileName}}",frozen.plan().publication().pathRule());
        assertEquals(output,frozen.plan().publication().outputStorageNode());
        assertEquals("/managed",frozen.plan().publication().outputDirectory());
    }
    @Test void unknownOverridesAndDuplicateExtensionsAreRejectedBeforeAnyFreeze() {
        assertThrows(IllegalArgumentException.class,()->request(List.of(),Map.of("not-selected",Map.of()),false));
        assertThrows(IllegalArgumentException.class,()->request(List.of("extension.one","extension.one"),Map.of(),false));
        verifyNoInteractions(information,metadata,plugins,internet,ai,search,routing);
    }
    @Test void chosenMetadataCannotSilentlyEnableOnlineIdentification() {
        var selected=new BookSelectedMetadata.Snapshot("/book.txt","a".repeat(64),
                new SelectedMetadata("fixture","1",Map.of("title",FieldValue.of("已选作品",Confidence.HIGH))));
        assertThrows(IllegalArgumentException.class,()->new BookRunConfiguration.Request(List.of(MediaFormat.TXT),List.of(),List.of(),Map.of(),
                true,false,0,false,List.of(),null,selected,PublicationPolicy.defaultPolicy(),output,"/managed",Map.of()));
        verifyNoInteractions(information,metadata,plugins,internet,ai,search,routing);
    }
}
