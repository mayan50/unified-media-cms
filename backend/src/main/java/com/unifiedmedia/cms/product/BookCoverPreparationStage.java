package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.content.CoverImageDimensions;
import com.unifiedmedia.cms.content.SourceImagePreparation;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.fetch.RemoteFetchException;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Measures actual cover bytes before selection; never publishes an image or deletes borrowed originals. */
@Service
public final class BookCoverPreparationStage {
    private final SourceImagePreparation images;
    public BookCoverPreparationStage(SourceImagePreparation images){this.images=images;}
    @FunctionalInterface public interface Workspace {Path create(String name) throws java.io.IOException;}
    public record Result(List<MediaArtifactCandidate> candidates, int unreadable, int rejectedQuality,
                         Map<String, Integer> failures) {
        public Result(List<MediaArtifactCandidate> candidates,int unreadable){this(candidates,unreadable,0);}
        public Result(List<MediaArtifactCandidate> candidates, int unreadable, int rejectedQuality) {
            this(candidates, unreadable, rejectedQuality, Map.of());
        }
        public Result {
            candidates = List.copyOf(candidates);
            failures = Map.copyOf(failures);
        }
    }
    public Result execute(List<MediaArtifactCandidate> candidates,ArtifactSourceRegistry sources,
                          Workspace workspace,Runnable cancellation) throws Exception {
        candidates=List.copyOf(candidates);Objects.requireNonNull(sources);Objects.requireNonNull(workspace);Objects.requireNonNull(cancellation);
        var checked=new ArrayList<MediaArtifactCandidate>();int unreadable=0,rejectedQuality=0;
        var failures = new HashMap<String, Integer>();
        cancellation.run();
        for(var candidate:candidates) {
            cancellation.run();
            if(candidate.invalid()||candidate.mediaCategory()!=MediaCategory.IMAGE
                    ||!candidate.role().equals(AssetRoleRef.standard(AssetRole.COVER))||!candidate.slot().equals(AssetSlots.COVER)) {
                checked.add(candidate);continue;
            }
            try {
                var source=sources.resolve(candidate.candidateId());
                if(source instanceof ArtifactSourceRegistry.RemoteSource remote) {
                    try(var prepared=images.fetch(remote.reference().getReference())) {
                        cancellation.run();
                        if(!acceptableInternetCover(candidate,prepared.dimensions())) {rejectedQuality++;continue;}
                        checked.add(prepare(sources,workspace,candidate,prepared.file(),prepared.mime(),prepared.extension(),prepared.dimensions(),true,cancellation));
                    }
                }else {
                    Path path=source instanceof ArtifactSourceRegistry.SandboxSource sandbox?sandbox.sandboxFile().toPath():Path.of(((ArtifactSourceRegistry.VfsSource)source).vfsFile().getLocalPath());
                    String mime=new org.apache.tika.Tika().detect(path);
                    var dimensions=CoverImageDimensions.inspect(path);
                    if(!acceptableInternetCover(candidate,dimensions)) {rejectedQuality++;continue;}
                    checked.add(prepare(sources,workspace,candidate,path,mime,extension(mime),dimensions,false,cancellation));
                }
            }catch(java.util.concurrent.CancellationException|com.unifiedmedia.cms.pipeline.run.PipelineCancellationException cancelled){throw cancelled;}
            catch(Exception failure) {
                if(Thread.currentThread().isInterrupted())throw failure;
                cancellation.run();
                // Persist categories only. Decoder/network messages may contain paths or credentials.
                String code = failure instanceof RemoteFetchException fetch ? fetch.codeName() : "READ_FAILED";
                failures.merge(code, 1, Integer::sum);
                unreadable++;
            }
        }
        cancellation.run();return new Result(checked,unreadable,rejectedQuality,failures);
    }
    // Provenance is assigned by the host, not inferred from a URL or an og:image tag.
    static boolean acceptableInternetCover(MediaArtifactCandidate candidate,Optional<CoverImageDimensions> size) {
        if(!"internet-metadata".equals(candidate.source()))return true;
        return size.filter(d -> d.width()>=600 && d.height()>=800
                && (double)d.width()/d.height()>=0.45 && (double)d.width()/d.height()<=0.9).isPresent();
    }
    private static String extension(String mime) {
        return switch(mime) {
            case "image/jpeg"->"jpg";case "image/png"->"png";case "image/webp"->"webp";
            case "image/gif"->"gif";case "image/bmp"->"bmp";case "image/tiff"->"tiff";
            default->throw new IllegalArgumentException("封面不是可用图片");
        };
    }
    private static MediaArtifactCandidate prepare(ArtifactSourceRegistry sources,Workspace workspace,MediaArtifactCandidate candidate,
            Path input,String mime,String extension,Optional<CoverImageDimensions> size,boolean copy,Runnable cancellation) throws Exception {
        var digest=MessageDigest.getInstance("SHA-256");
        try(var stream=Files.newInputStream(input)) {
            byte[] buffer=new byte[8192];int read;
            while((read=stream.read(buffer))!=-1){cancellation.run();if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();digest.update(buffer,0,read);}
        }
        String hash=HexFormat.of().formatHex(digest.digest());
        String id="prepared-cover-"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((candidate.candidateId()+":"+hash).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Path file=input;
        if(copy) {
            cancellation.run();file=workspace.create("prepared-cover-"+hash+"."+extension);
            if(Files.isSymbolicLink(file)||!Files.isRegularFile(file)||Files.size(file)!=0)
                throw new java.io.IOException("封面工作文件不是空白的受管文件");
            Files.copy(input,file,StandardCopyOption.REPLACE_EXISTING);
        }
        var attributes=new LinkedHashMap<String,Object>(candidate.attributes());
        attributes.remove("width");attributes.remove("height");attributes.remove("bookCoverMeasured");
        size.ifPresent(dimensions->{attributes.put("width",dimensions.width());attributes.put("height",dimensions.height());attributes.put("bookCoverMeasured",true);});
        attributes.put("mimeType",mime);
        var prepared=new MediaArtifactCandidate(id,candidate.mediaCategory(),MediaFormat.fromMimeType(mime),candidate.role(),candidate.slot(),
                candidate.source(),candidate.sourceRecordId(),candidate.sourceReference(),candidate.confidenceScore(),candidate.evidence(),hash,
                "cover-"+hash+"."+extension,candidate.order(),attributes,false,null);
        if(copy)sources.registerSandbox(id,file.toFile());else sources.register(id,sources.resolve(candidate.candidateId()));
        return prepared;
    }
}
