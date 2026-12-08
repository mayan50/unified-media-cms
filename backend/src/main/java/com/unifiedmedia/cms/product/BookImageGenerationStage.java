package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.BookConversionCoverService;
import com.unifiedmedia.cms.content.cover.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Optional fixed-stage image generation. Returns a candidate, never claims publication. */
@Service
public class BookImageGenerationStage {
    private final BookCoverRenderer generators;
    private final ManagedCoverRendering rendering;
    private final BookConversionCoverService covers;

    public BookImageGenerationStage(BookCoverRenderer generators, ManagedCoverRendering rendering,
                                    BookConversionCoverService covers) {
        this.generators = generators;
        this.rendering = rendering;
        this.covers = covers;
    }

    public record Input(UUID taskId, UUID assetId, UUID versionId, ResolvedMetadata metadata,
                        boolean hasSourceCandidate, GeneratedImageRecipe recipe) {
        public Input {
            Objects.requireNonNull(taskId);
            Objects.requireNonNull(assetId);
            Objects.requireNonNull(versionId);
            Objects.requireNonNull(metadata);
            Objects.requireNonNull(recipe);
        }
    }
    @FunctionalInterface public interface Workspace { Path create(String name) throws IOException; }
    public sealed interface Result permits KeptExisting, Generated {}
    public record KeptExisting() implements Result {}
    public record Generated(MediaArtifactCandidate candidate, Path file, GeneratedCoverPublication proof) implements Result {}

    public Result execute(Input input, Workspace workspace, Runnable cancellation) throws IOException {
        Objects.requireNonNull(workspace);
        Objects.requireNonNull(cancellation);
        cancellation.run();
        if (input.hasSourceCandidate() || covers.describe(input.assetId(), input.versionId()) != null)
            return new KeptExisting();
        var recipe = input.recipe();
        var background = CoverStyleSettings.background(Objects.toString(recipe.parameters().get("coverBackgroundId"), ""));
        var options = new CoverStyleSettings(CoverStyleSettings.Layout.CLASSIC, CoverStyleSettings.Palette.INK,
                background, recipe);
        // Recheck the frozen producer before acquiring background resources or generating any pixels.
        options = generators.effectiveOptions(input.versionId(), options);
        cancellation.run();
        byte[] bytes = rendering.render(input.metadata().title(), input.metadata().author(), input.versionId(), options);
        cancellation.run();
        String hash;
        try { hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        String name = "generated-cover-" + hash + ".png";
        Path file = workspace.create(name);
        // Workspaces allocate a fresh, tracked file. Never overwrite a pre-existing result or follow a symlink.
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file) || Files.size(file) != 0)
            throw new IOException("封面工作文件不是空白的受管文件");
        Files.write(file, bytes);
        var proof = new GeneratedCoverPublication(input.versionId(), hash, options, null, null);
        var candidate = new MediaArtifactCandidate(proof.candidateId(), MediaCategory.IMAGE, MediaFormat.PNG,
                AssetRoleRef.standard(AssetRole.COVER), AssetSlots.COVER, "generated-cover", null,
                MediaSourceReference.parse("sandbox://" + input.taskId() + "/cover/" + name), 1.0,
                List.of(), hash, name, null, Map.of(), false, null);
        return new Generated(candidate, file, proof);
    }
}
