package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Turns explicit reader/provider results into measured candidates, without graph emission or ports. */
@Service
public final class BookTaskCovers {
    private final BookCoverPreparationStage preparation;
    public BookTaskCovers(BookCoverPreparationStage preparation) { this.preparation=preparation; }

    public BookCoverPreparationStage.Result prepare(BookReaderPlugin.Result read, BookMetadataStage.Result queried,
            BookSelectedMetadata.Result selected, ArtifactSourceRegistry sources,
            BookReaderPlugin.Workspace workspace, Runnable cancellation) throws Exception {
        return prepare(read,queried,selected,sources,workspace,cancellation,List.of());
    }
    public BookCoverPreparationStage.Result prepare(BookReaderPlugin.Result read, BookMetadataStage.Result queried,
            BookSelectedMetadata.Result selected, ArtifactSourceRegistry sources,
            BookReaderPlugin.Workspace workspace, Runnable cancellation,List<String> internetCovers) throws Exception {
        var candidates=new ArrayList<MediaArtifactCandidate>();
        int invalid=0;
        cancellation.run();
        if (read.cover()!=null) {
            var cover=read.cover();
            String hash=hash(cover.bytes());
            // The trusted preparation step determines the actual MIME and extension from the bytes.
            Path path=Objects.requireNonNull(workspace,"内嵌封面需要受管工作目录").allocate("embedded-cover-"+hash);
            if(Files.isSymbolicLink(path)||!Files.isRegularFile(path)||Files.size(path)!=0)
                throw new IllegalStateException("封面工作文件不是空白的受管文件");
            cancellation.run(); Files.write(path,cover.bytes());
            String id="embedded-cover-"+hash;
            var candidate=candidate(id,"embedded",MediaSourceReference.parse("sandbox://covers/"+id),MediaFormat.fromMimeType(cover.mime()));
            candidates.add(candidate); sources.registerSandbox(id,path.toFile());
        }
        if(selected!=null) {
            if(selected.cover()!=null)candidates.add(selected.cover());
            if(selected.invalidCover())invalid++;
        } else if(queried!=null) {
            for(var result:queried.sources()) {
                String url=result.result().coverUrl();
                if(url==null||url.isBlank())continue;
                try {
                    var reference=MediaSourceReference.parse(url);
                    String id="source-cover-"+hash((result.sourceId()+"\n"+url).getBytes(StandardCharsets.UTF_8));
                    candidates.add(candidate(id,result.sourceId(),reference,MediaFormat.JPG));
                    sources.registerRemote(id,reference);
                } catch(IllegalArgumentException unavailable) { invalid++; }
            }
        }
        for(String url:internetCovers) {
            try {
                var reference=MediaSourceReference.parse(url);
                String id="internet-cover-"+hash(url.getBytes(StandardCharsets.UTF_8));
                candidates.add(candidate(id,"internet-metadata",reference,MediaFormat.JPG));sources.registerRemote(id,reference);
            }catch(IllegalArgumentException unavailable){invalid++;}
        }
        var checked=preparation.execute(candidates,sources,name->Objects.requireNonNull(workspace,
                "来源封面需要受管工作目录").allocate(name),cancellation);
        if (invalid == 0) return checked;
        var failures = new HashMap<>(checked.failures());
        failures.merge("INVALID_URI", invalid, Integer::sum);
        return new BookCoverPreparationStage.Result(checked.candidates(), checked.unreadable() + invalid,
                checked.rejectedQuality(), failures);
    }

    private static MediaArtifactCandidate candidate(String id,String source,MediaSourceReference reference,MediaFormat format) {
        return new MediaArtifactCandidate(id,MediaCategory.IMAGE,format,AssetRoleRef.standard(AssetRole.COVER),AssetSlots.COVER,
                source,null,reference,1.0,List.of(),null,id+".jpg",null,Map.of(),false,null);
    }
    private static String hash(byte[] bytes) throws java.security.NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
