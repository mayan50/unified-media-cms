package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.BookConversionCoverService;
import com.unifiedmedia.cms.content.cover.*;
import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.Confidence;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookImageGenerationStageTest {
    @TempDir Path root;
    final BookCoverRenderer renderer = CoverPluginFixture.renderer();
    final CoverBackgroundService backgrounds = mock(CoverBackgroundService.class);
    final BookConversionCoverService covers = mock(BookConversionCoverService.class);
    final BookImageGenerationStage stage = new BookImageGenerationStage(renderer,
            new ManagedCoverRendering(renderer, backgrounds), covers);

    BookImageGenerationStage.Input input(boolean source) {
        UUID version = UUID.randomUUID();
        var recipe = renderer.recipe("TextCoverNode", version, Map.of("coverLayout", "RANDOM", "coverPalette", "RANDOM"));
        return new BookImageGenerationStage.Input(UUID.randomUUID(), UUID.randomUUID(), version,
                ResolvedMetadata.of(Map.of("title", FieldValue.of("测试作品", Confidence.HIGH))), source, recipe);
    }

    @Test void generatesRealPixelsAndOwnerProofWithoutNodeContext() throws Exception {
        var input = input(false);
        var result = (BookImageGenerationStage.Generated) stage.execute(input,
                name -> Files.createFile(root.resolve(name)), () -> {});
        assertThat(Files.size(result.file())).isGreaterThan(1000);
        var image = javax.imageio.ImageIO.read(result.file().toFile());
        assertThat(image.getWidth()).isEqualTo(1200);
        assertThat(image.getHeight()).isEqualTo(1680);
        image.flush();
        assertThat(result.proof().versionId()).isEqualTo(input.versionId());
        var recipe=result.proof().options().recipe();
        assertThat(recipe.pluginId()).isEqualTo("text-cover");
        assertThat(recipe.pluginVersion()).isEqualTo("1.1.0");
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        assertThat(mapper.readValue(mapper.writeValueAsString(recipe),GeneratedImageRecipe.class)).isEqualTo(recipe);
        assertThat(result.candidate().candidateId()).isEqualTo(result.proof().candidateId());
        assertThat(result.proof().options().recipe().parameters().get("coverLayout")).isNotEqualTo("RANDOM");
        assertThat(result.proof().contentHash()).isEqualTo(HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(result.file()))));
        verifyNoInteractions(backgrounds);
    }

    @Test void existingCandidateDoesNotReadStoredCoverOrAllocateWorkspace() throws Exception {
        var result = stage.execute(input(true), name -> { throw new AssertionError("must not allocate"); }, () -> {});
        assertThat(result).isInstanceOf(BookImageGenerationStage.KeptExisting.class);
        verifyNoInteractions(covers, backgrounds);
    }

    @Test void frozenVersionChangeFailsBeforeRenderingOrWorkspace() {
        var base = input(false);
        var wrong = new GeneratedImageRecipe("text-cover", "999", "TextCoverNode", base.recipe().parameters());
        var input = new BookImageGenerationStage.Input(base.taskId(), base.assetId(), base.versionId(), base.metadata(), false, wrong);
        assertThatThrownBy(() -> stage.execute(input, name -> { throw new AssertionError("must not allocate"); }, () -> {}))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("版本已变化");
        verifyNoInteractions(backgrounds);
    }

    @Test void existingManagedCoverDoesNotReadBackgroundOrAllocateWorkspace() throws Exception {
        var input=input(false);
        when(covers.describe(input.assetId(),input.versionId())).thenReturn(
                new BookConversionCoverService.Cover("managed","a".repeat(64),"image/png",20));
        assertThat(stage.execute(input,name->{throw new AssertionError("must not allocate");},()->{}))
                .isInstanceOf(BookImageGenerationStage.KeptExisting.class);
        verifyNoInteractions(backgrounds);
    }

    @Test void cancellationBeforeAndAfterRenderingNeverWrites() {
        for (int checkpoint : List.of(1, 3)) {
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            assertThatThrownBy(() -> stage.execute(input(false), name -> { throw new AssertionError("must not allocate"); }, () -> {
                if (calls.incrementAndGet() == checkpoint) throw new CancellationException();
            })).isInstanceOf(CancellationException.class);
        }
    }

    @Test void occupiedWorkspaceFileIsNotOverwritten() throws Exception {
        Path occupied = root.resolve("existing.png");
        Files.writeString(occupied, "keep original");
        assertThatThrownBy(() -> stage.execute(input(false), name -> occupied, () -> {}))
                .isInstanceOf(java.io.IOException.class);
        assertThat(Files.readString(occupied)).isEqualTo("keep original");
    }
}
