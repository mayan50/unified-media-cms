package com.unifiedmedia.cms.pipeline.nodes.io;

import com.unifiedmedia.cms.content.SourceImagePreparation;
import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookCoverPreparationStageRegressionTest {
    @TempDir Path root;
    private final SourceImagePreparation images=mock(SourceImagePreparation.class);
    private final com.unifiedmedia.cms.product.BookCoverPreparationStage stage=new com.unifiedmedia.cms.product.BookCoverPreparationStage(images);
    private static MediaArtifactCandidate candidate(String id) {
        return new MediaArtifactCandidate(id,MediaCategory.IMAGE,MediaFormat.JPG,AssetRoleRef.standard(AssetRole.COVER),AssetSlots.COVER,
                "source","record-1",MediaSourceReference.parse("sandbox://covers/"+id+".png"),.9,List.of(),null,id+".png",null,
                Map.of("width",1,"height",2,"bookCoverMeasured",true),false,null);
    }
    private Path image(String name,int width,int height) throws Exception {
        Path file=root.resolve(name);javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(width,height,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",file.toFile());return file;
    }
    @Test void actualDimensionsOverrideClaimsAndAllCandidatesAreEmitted() throws Exception {
        var sources=new ArtifactSourceRegistry();
        var a=candidate("a");var b=candidate("b");
        Path first=image("a.png",200,300),second=image("b.png",1000,1400);
        sources.registerSandbox(a.candidateId(),first.toFile());
        var vfs=VfsFile.builder().localPath(second.toString()).remotePath(second.toString()).providerType("LOCAL").build();
        sources.registerVfs(b.candidateId(),vfs);
        var result=stage.execute(List.of(a,b),sources,name->Files.createTempFile(root,"cover-",".png"),()->{});
        var output=result.candidates();assertThat(output).hasSize(2);
        var checked=(MediaArtifactCandidate)output.get(0);
        assertThat(checked.attributes()).containsEntry("width",200).containsEntry("height",300).containsEntry("bookCoverMeasured",true);
        assertThat(checked.confidenceScore()).isEqualTo(.9);assertThat(checked.sourceRecordId()).isEqualTo("record-1");
        assertThat(checked.mediaFormat()).isEqualTo(MediaFormat.PNG);assertThat(checked.contentHash()).hasSize(64);
        var borrowed=(MediaArtifactCandidate)output.get(1);
        assertThat(sources.resolve(borrowed.candidateId())).isInstanceOf(ArtifactSourceRegistry.VfsSource.class);
        assertThat(Files.exists(first)).isTrue();assertThat(Files.exists(second)).isTrue();verifyNoInteractions(images);
    }
    @Test void unreadableCoverDoesNotSuppressOtherImagesOrLeakFailureDetails() throws Exception {
        var sources=new ArtifactSourceRegistry();var good=candidate("good");var bad=candidate("bad");
        sources.registerSandbox(good.candidateId(),image("good.png",200,300).toFile());
        sources.registerSandbox(bad.candidateId(),root.resolve("secret-missing.png").toFile());
        var result=stage.execute(List.of(bad,good),sources,name->Files.createTempFile(root,"cover-",".png"),()->{});
        assertThat(result.candidates()).hasSize(1);
        assertThat(result.unreadable()).isEqualTo(1);
        
    }
    @Test void allUnreadableCoversProduceEmptyInputSoFallbackCanRun() throws Exception {
        var sources=new ArtifactSourceRegistry();var bad=candidate("bad");
        var result=stage.execute(List.of(bad),sources,name->Files.createTempFile(root,"cover-",".png"),()->{});
        assertThat(result.candidates()).isEmpty();assertThat(result.unreadable()).isEqualTo(1);
    }
}
