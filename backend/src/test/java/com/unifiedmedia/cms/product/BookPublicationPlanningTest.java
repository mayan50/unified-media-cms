package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.support.PathRenderingTestSupport;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.assertj.core.api.Assertions.*;

class BookPublicationPlanningTest {
    private final BookPublicationPlanning service = new BookPublicationPlanning(PathRenderingTestSupport.renderer());

    @Test void lockedAutomaticCoverIsOmittedWithoutHidingMainFile() {
        var input = input(false);
        input.asset().setAutomationLocked(true);
        var result = service.plan(input);
        assertThat(result.plan().entries()).extracting(PublicationPlan.PlannedArtifact::candidateId)
                .containsExactly("main");
        assertThat(result.skippedAutomaticAttachments()).isEqualTo(1);
        assertThat(result.manualAttachmentPaths()).isEmpty();
    }

    @Test void manualSelectionReturnsOnlyExactScopedPermissionAndReplayIsStable() {
        var input = input(true);
        input.asset().setAutomationLocked(true);
        var result = service.plan(input);
        assertThat(result.plan().entries()).hasSize(2);
        String image = result.plan().entries().get(1).targetPath();
        assertThat(image).startsWith("versions/" + input.versionId() + "/images/" + input.manifest().taskId() + "/");
        assertThat(result.manualAttachmentPaths()).containsExactly(image);
        assertThat(service.plan(input)).isEqualTo(result);
    }

    @Test void exactMainPathIsValidatedAndDoesNotChangeImageScope() {
        var base = input(false);
        var exact = new BookPublicationPlanning.Input(base.manifest(), base.policy(), base.assetId(),
                base.versionId(), base.asset(), null, "books/result.epub", null);
        var result = service.plan(exact);
        assertThat(result.plan().entries().get(0).targetPath()).isEqualTo("books/result.epub");
        assertThat(result.plan().entries().get(1).targetPath()).startsWith("versions/");
        var unsafe = new BookPublicationPlanning.Input(base.manifest(), base.policy(), base.assetId(),
                base.versionId(), base.asset(), null, "../result.epub", null);
        assertThatThrownBy(() -> service.plan(unsafe)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void pendingSelectionPreventsPlanningEvenWhenAttachmentIsLocked() {
        var base = input(false);
        base.asset().setAutomationLocked(true);
        var m = base.manifest();
        var pending = new ResolvedAssetManifest(m.runId(), m.taskId(), m.taskCorrelationKey(),
                m.primaryArtifactSlot(), m.entries(), List.of("decision"), Map.of(), null);
        var input = new BookPublicationPlanning.Input(pending, base.policy(), base.assetId(),
                base.versionId(), base.asset(), null, null, null);
        assertThatThrownBy(() -> service.plan(input)).isInstanceOf(IllegalStateException.class);
    }

    @Test void preparedCommandsUseRegisteredSourcesAndPlannedAddressesWithoutWritingFiles() {
        var plan = service.plan(input(false)).plan();
        var sources = new ArtifactSourceRegistry();
        var main = new java.io.File("/not-created-by-publication-planning/book.epub");
        var cover = new java.io.File("/not-created-by-publication-planning/cover.jpg");
        sources.registerSandbox("main", main);
        sources.registerSandbox("cover", cover);
        var commands = BookPublicationCommands.prepare(plan, sources, SourceFileAction.NONE);
        assertThat(commands).extracting(VfsSaveCommand::targetRelativePath)
                .containsExactlyElementsOf(plan.entries().stream().map(PublicationPlan.PlannedArtifact::targetPath).toList());
        assertThat(commands).extracting(VfsSaveCommand::targetEntity)
                .containsExactly(TargetEntityType.ASSET_FILE, TargetEntityType.ASSET_ATTACHMENT);
        assertThat(main).doesNotExist();
        assertThat(cover).doesNotExist();
    }

    @Test void missingRuntimeSourceCannotBeSilentlySkipped() {
        var plan = service.plan(input(false)).plan();
        var sources = new ArtifactSourceRegistry();
        sources.registerSandbox("main", new java.io.File("/not-created-by-publication-planning/book.epub"));
        assertThatThrownBy(() -> BookPublicationCommands.prepare(plan, sources, SourceFileAction.NONE))
                .isInstanceOf(AssetPublisher.MissingSourceException.class);
    }
    @Test void fieldLockFiltersOnlyAutomaticCoverAndKeepsHumanChoice() {
        var automatic=input(false);automatic.asset().getLockedFields().add("coverUrl");
        assertThat(service.plan(automatic).plan().entries()).extracting(PublicationPlan.PlannedArtifact::candidateId)
                .containsExactly("main");
        var manual=input(true);manual.asset().getLockedFields().add("coverUrl");
        assertThat(service.plan(manual).plan().entries()).hasSize(2);
    }
    @Test void differentVersionChangesOnlyImageScope() {
        var base=input(false);var first=service.plan(base).plan();
        var next=new BookPublicationPlanning.Input(base.manifest(),base.policy(),base.assetId(),UUID.randomUUID(),base.asset(),null,null,null);
        var second=service.plan(next).plan();
        assertThat(first.entries().get(0).targetPath()).isEqualTo(second.entries().get(0).targetPath());
        assertThat(first.entries().get(1).targetPath()).isNotEqualTo(second.entries().get(1).targetPath());
    }

    @Test void frozenRuleControlsOrdinaryExplicitPublicationAndAttachments() {
        var base=input(false);base.asset().setTitle("A Book");
        base.asset().addCreator(CreatorRole.AUTHOR,"An Author");
        String rule="{{asset.author}}/{{asset.title}}/{{material.fileName}}";
        var routed=new BookPublicationPlanning.Input(base.manifest(),base.policy(),base.assetId(),base.versionId(),
                base.asset(),null,null,null,rule);
        var result=service.plan(routed);
        assertThat(result.plan().entries()).allSatisfy(e -> assertThat(e.targetPath()).startsWith("An Author/A Book/"));
        assertThat(result.plan().entries().get(0).targetPath()).endsWith("book.epub");
        var conflict=new BookPublicationPlanning.Input(base.manifest(),base.policy(),base.assetId(),base.versionId(),
                base.asset(),null,null,null,"same-file");
        assertThatThrownBy(() -> service.plan(conflict)).isInstanceOf(IllegalArgumentException.class);
    }

    private static BookPublicationPlanning.Input input(boolean manual) {
        var main = new ResolvedAssetEntry("main", AssetRoleRef.standard(AssetRole.EPUB_CONVERTED),
                PortCardinality.ONE, List.of("main"), null, "conversion", MediaFormat.EPUB,
                "book.epub", ResolvedAssetEntry.SelectionReason.AUTO_SINGLE_CANDIDATE, true);
        var cover = new ResolvedAssetEntry("cover", AssetRoleRef.standard(AssetRole.COVER),
                PortCardinality.ONE, List.of("cover"), null, "catalog", MediaFormat.JPG,
                "cover.jpg", manual ? ResolvedAssetEntry.SelectionReason.MANUAL_ARBITRATION
                        : ResolvedAssetEntry.SelectionReason.AUTO_SINGLE_CANDIDATE, false);
        var manifest = new ResolvedAssetManifest(UUID.randomUUID(), UUID.randomUUID(), "book", "main",
                List.of(main, cover), List.of(), Map.of(), null);
        return new BookPublicationPlanning.Input(manifest, PublicationPolicy.defaultPolicy(), UUID.randomUUID(),
                UUID.randomUUID(), new AssetDraft(), null, null, null);
    }
}
