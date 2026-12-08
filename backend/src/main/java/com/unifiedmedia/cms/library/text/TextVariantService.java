package com.unifiedmedia.cms.library.text;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.text.Normalizer;

@Service @RequiredArgsConstructor
public class TextVariantService {
    public record Candidate(UUID fileId, UUID groupId, String groupTitle, String name, String sha256, boolean selectable, boolean identityConfirmed) {
        public Candidate(UUID fileId,UUID groupId,String groupTitle,String name,String sha256,boolean selectable) {
            this(fileId,groupId,groupTitle,name,sha256,selectable,true);
        }
    }
    public record Request(UUID leftId, UUID rightId) {}
    public record Comparison(String token, Candidate left, Candidate right, TextVariantComparison.Evidence evidence) {}
    public record Selection(UUID leftId, UUID rightId, UUID selectedId, String token) {}
    private record Read(Candidate candidate,String text) {}
    private final CollectionGroupRepository groups;
    private final CollectionFileRepository links;
    private final AssetFileRepository files;
    private final StorageNodeRepository nodes;
    private final MediaLibraryDirectoryRepository directories;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    private final CollectionMetadataService metadata;
    private final EntityManager em;

    public List<Candidate> candidates(UUID groupId) {
        var group=groups.findById(groupId).orElseThrow();
        if(group.getAssetId()==null)return List.of();
        var result=new ArrayList<Candidate>();
        var related=new LinkedHashMap<UUID,CollectionGroup>();
        groups.findByAssetId(group.getAssetId()).forEach(g->related.put(g.getId(),g));
        String title=title(group),author=author(group);
        if(!title.isBlank()&&!author.isBlank())for(var other:groups.findByLibraryIdOrderByTitleAscCreatedAtAsc(group.getLibraryId())) {
            if(title.equals(title(other))&&author.equals(author(other)))related.putIfAbsent(other.getId(),other);
        }
        for(var sibling:related.values()) {
            if(!Objects.equals(sibling.getLibraryId(),group.getLibraryId()))continue;
            for(var link:links.findByGroupIdOrderByPositionAsc(sibling.getId())) {
                var file=files.findById(link.getAssetFileId()).orElseThrow();
                if(!Objects.equals(file.getAssetId(),sibling.getAssetId())||!"TXT".equals(file.getMediaFormat())||!"IDENTITY".equals(file.getContentEncoding()))continue;
                boolean confirmed=Objects.equals(sibling.getAssetId(),group.getAssetId());
                result.add(new Candidate(file.getId(),sibling.getId(),sibling.getTitle(),file.getFileName(),file.getContentHash(),sibling.getId().equals(groupId)&&confirmed,confirmed));
            }
        }
        return List.copyOf(result);
    }
    private static String title(CollectionGroup group) {
        Object value=group.getAdoptedMetadata().get("title");
        return normalize(value instanceof String text?text:group.getTitle());
    }
    private static String author(CollectionGroup group) {
        Object values=group.getAdoptedMetadata().get("authors");
        if(values instanceof List<?> list&&!list.isEmpty()) {
            var authors=new ArrayList<String>();
            for(Object value:list){if(!(value instanceof String text)||!knownAuthor(text))return "";authors.add(normalize(text));}
            return authors.stream().sorted().distinct().reduce((a,b)->a+"、"+b).orElse("");
        }
        Object value=group.getAdoptedMetadata().get("author");
        return value instanceof String text&&knownAuthor(text)?normalize(text):"";
    }
    private static boolean knownAuthor(String value) {
        return !Set.of("","作者未知","未知作者","未知","佚名","匿名","不详","unknown","unknownauthor","none","null").contains(normalize(value));
    }
    private static String normalize(String value) {
        return Normalizer.normalize(Objects.toString(value,""),Normalizer.Form.NFKC).replaceAll("\\s+","").toLowerCase(Locale.ROOT);
    }
    public Comparison compare(UUID groupId,Request request) {
        if(request.leftId()==null||request.rightId()==null||request.leftId().equals(request.rightId()))throw new IllegalArgumentException("请选择两份不同的TXT");
        var group=groups.findById(groupId).orElseThrow();
        var allowed=candidates(groupId);var left=read(allowed,request.leftId());var right=read(allowed,request.rightId());
        String basis=groupId+"\n"+group.getMetadataRevision()+"\n"+left.candidate()+"\n"+right.candidate();
        String token=DigestUtil.computeBytesHash(basis.getBytes(StandardCharsets.UTF_8));
        return new Comparison(token,left.candidate(),right.candidate(),TextVariantComparison.compare(left.candidate().sha256(),left.text(),right.candidate().sha256(),right.text()));
    }
    private Read read(List<Candidate> allowed,UUID id) {
        var candidate=allowed.stream().filter(c->c.fileId().equals(id)).findFirst().orElseThrow(()->new IllegalArgumentException("文件不属于本库可核对的正文候选"));
        var file=files.findById(id).orElseThrow();var node=nodes.findById(file.getStorageNodeId()).orElseThrow();
        if(Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalStateException("存储节点正在维护");
        if(file.getFileSize()!=null&&file.getFileSize()>20L*1024*1024)throw new IllegalArgumentException("单份正文比较上限20MiB");
        Path local=null;
        try {
            local=adapters.getAdapter(node.getProviderType()).downloadToSandbox(node,VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType()).remotePath(file.getRemotePath()).fileName(file.getFileName()).build(),"text-comparison-"+UUID.randomUUID());
            byte[] bytes;try(var in=Files.newInputStream(local)){bytes=in.readNBytes(20*1024*1024+1);}
            if(bytes.length>20*1024*1024)throw new IllegalArgumentException("单份正文比较上限20MiB");
            if(candidate.sha256()==null||!candidate.sha256().equals(DigestUtil.computeBytesHash(bytes)))throw new IllegalArgumentException("文件内容已变化，请重扫后比较");
            return new Read(candidate,TextAssemblyService.decode(bytes));
        }catch(java.io.IOException failure){throw new IllegalStateException("正文读取失败",failure);}
        finally{if(local!=null&&!"LOCAL".equalsIgnoreCase(node.getProviderType()))temporary.releaseFile(local);}
    }
    @Transactional
    public Map<String,Object> select(UUID groupId,Selection request) {
        var group=em.find(CollectionGroup.class,groupId,LockModeType.PESSIMISTIC_WRITE);
        if(group==null)throw new IllegalArgumentException("版本组不存在");
        var comparison=compare(groupId,new Request(request.leftId(),request.rightId()));
        if(request.token()==null||!request.token().equals(comparison.token()))throw new IllegalArgumentException("比较依据已变化，请重新比较");
        var choice=List.of(comparison.left(),comparison.right()).stream().filter(c->c.fileId().equals(request.selectedId())&&c.selectable()).findFirst().orElseThrow(()->new IllegalArgumentException("只能选用本版本组文件；其他版本请进入其所属组阅读"));
        var file=files.findById(choice.fileId()).orElseThrow();
        var root=directories.findByLibraryId(group.getLibraryId()).stream().filter(d->"MEDIA_FORMAL".equals(d.getRole())&&d.getStorageNodeId().equals(file.getStorageNodeId()))
                .filter(d->file.getRemotePath().startsWith(d.getRootPath().replaceAll("/+$","")+"/")).max(Comparator.comparingInt(d->d.getRootPath().length())).orElseThrow(()->new IllegalArgumentException("文件不在本库正式资源目录，无法保存可携带选用"));
        String relative=file.getRemotePath().substring(root.getRootPath().replaceAll("/+$","").length()+1);
        var traits=new LinkedHashMap<>(group.getVersionTraits());traits.put("preferredReadingFileId",file.getId().toString());
        traits.put("readingSelection",Map.of("rootRelativePath",relative,"sha256",file.getContentHash()));
        group.setVersionTraits(traits);group.setMetadataRevision(group.getMetadataRevision()+1);group.setSyncState("PENDING_SYNC");groups.saveAndFlush(group);
        return metadata.syncManifest(groupId);
    }
}
