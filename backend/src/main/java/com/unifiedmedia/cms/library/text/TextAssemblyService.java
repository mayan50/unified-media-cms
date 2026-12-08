package com.unifiedmedia.cms.library.text;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.repository.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

@Service @RequiredArgsConstructor
public class TextAssemblyService {
    public record Request(List<UUID> fileIds, boolean removeAds, List<String> exactLines, boolean removeOverlap, String previewHash) {}
    public record Preview(String hash, int characters, List<String> orderedFiles, List<TextAssembly.Removal> removed,
                          List<Integer> overlaps, String continuity) {}
    private record Prepared(CollectionGroup group, TextAssembly.Result result, List<Map<String,Object>> sources, Preview preview) {}
    private final CollectionGroupRepository groups;
    private final CollectionFileRepository links;
    private final AssetFileRepository files;
    private final MediaLibraryDirectoryRepository directories;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    private final CollectionMetadataService metadata;
    private final EntityManager em;

    public Preview preview(UUID groupId,Request request) {return prepare(groupId,request).preview();}
    private Prepared prepare(UUID groupId, Request request) {
        if(request.fileIds()==null||request.fileIds().isEmpty()||request.fileIds().size()>128||request.fileIds().stream().anyMatch(Objects::isNull)||new HashSet<>(request.fileIds()).size()!=request.fileIds().size())
            throw new IllegalArgumentException("请选择1至128份不重复的TXT文件");
        List<String> exact=request.exactLines()==null?List.of():request.exactLines();
        if(exact.size()>100||exact.stream().anyMatch(s->s==null||s.length()>1000))throw new IllegalArgumentException("广告精确行最多100行，每行1000字");
        var group=groups.findById(groupId).orElseThrow();
        if(group.getAssetId()==null)throw new IllegalArgumentException("请先确认本组作品身份后合并");
        var owned=new HashSet<>(links.findByGroupIdOrderByPositionAsc(groupId).stream().map(CollectionFile::getAssetFileId).toList());
        var parts=new ArrayList<TextAssembly.Part>();var sources=new ArrayList<Map<String,Object>>();long bytes=0;
        for(UUID id:request.fileIds()) {
            if(!owned.contains(id))throw new IllegalArgumentException("文件不属于本版本组");
            var file=files.findById(id).orElseThrow();
            if(!"TXT".equals(file.getMediaFormat())||!"IDENTITY".equals(file.getContentEncoding()))throw new IllegalArgumentException("当前仅合并原始TXT，不将封装正文当原件");
            var node=nodes.findById(file.getStorageNodeId()).orElseThrow();
            var adapter=adapters.getAdapter(node.getProviderType());Path local=null;
            try {
                local=adapter.downloadToSandbox(node,VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType()).remotePath(file.getRemotePath()).fileName(file.getFileName()).build(),"text-preview-"+UUID.randomUUID());
                byte[] raw;try(var in=Files.newInputStream(local)){raw=in.readNBytes(20*1024*1024+1);}
                bytes+=raw.length;if(raw.length>20*1024*1024||bytes>64*1024*1024)throw new IllegalArgumentException("单份TXT最多20MiB，本次总计最多64MiB");
                String hash=DigestUtil.computeBytesHash(raw);
                if(file.getContentHash()==null||!hash.equals(file.getContentHash()))throw new IllegalArgumentException("原件内容已变化，请重新扫描后预览");
                parts.add(new TextAssembly.Part(file.getFileName(),decode(raw)));
                sources.add(Map.of("sha256",hash,"name",file.getFileName(),"position",sources.size()));
            } catch(java.io.IOException failure){throw new IllegalStateException("TXT读取失败",failure);}
            finally{if(local!=null&&!"LOCAL".equals(node.getProviderType()))temporary.releaseFile(local);}
        }
        var result=TextAssembly.assemble(parts,request.removeAds(),new HashSet<>(exact),request.removeOverlap());
        String basis=group.getMetadataRevision()+"\n"+sources.stream().map(source->source.get("position")+":"+source.get("sha256")).toList()+"\n"+request.removeAds()+"\n"+exact+"\n"+request.removeOverlap()+"\n"+result.text();
        var preview=new Preview(DigestUtil.computeBytesHash(basis.getBytes(StandardCharsets.UTF_8)),result.text().length(),parts.stream().map(TextAssembly.Part::name).toList(),result.removed(),result.overlaps(),"顺序由本次选择确定；尚未证明中间无缺文，不自动标为完整");
        return new Prepared(group,result,sources,preview);
    }
    @Transactional
    public Map<String,Object> create(UUID groupId,Request request) {
        var group=em.find(CollectionGroup.class,groupId,LockModeType.PESSIMISTIC_WRITE);
        if(group==null)throw new IllegalArgumentException("版本组不存在");
        // A retried completed task reuses its exact result rather than generating another copy.
        for(var link:links.findByGroupIdOrderByPositionAsc(groupId)) {
            var file=files.findById(link.getAssetFileId()).orElseThrow();
            if(Objects.equals(request.previewHash(),file.getMediaDetails().get("assemblyPreviewHash"))&&request.previewHash()!=null)
                return Map.of("fileId",file.getId(),"reused",true,"syncState",group.getSyncState());
        }
        Prepared prepared=prepare(groupId,request);
        if(!Objects.equals(request.previewHash(),prepared.preview().hash()))throw new IllegalArgumentException("输入或选项已变化，请重新预览");
        var root=directories.findByLibraryId(group.getLibraryId()).stream().filter(d->"MEDIA_FORMAL".equals(d.getRole())).findFirst().orElseThrow();
        var node=nodes.findById(root.getStorageNodeId()).orElseThrow();
        if(Boolean.TRUE.equals(node.getIsReadonly())||Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalStateException("成果位置只读或正在维护");
        var adapter=adapters.getAdapter(node.getProviderType());
        UUID outputId=UUID.randomUUID();String name="merged-"+outputId+".txt";
        String workDir="";
        for(var link:links.findByGroupIdOrderByPositionAsc(groupId)) {
            var existingFile=files.findById(link.getAssetFileId()).orElse(null);
            if(existingFile!=null && existingFile.getRemotePath()!=null) {
                String rootPrefix=root.getRootPath().replaceAll("/+$","")+"/";
                if(existingFile.getRemotePath().startsWith(rootPrefix)) {
                    workDir=com.unifiedmedia.cms.library.service.WorkDirectoryLayout.workDirOf(
                            existingFile.getRemotePath().substring(rootPrefix.length()));
                    if(!workDir.isBlank()) break;
                }
            }
        }
        String relative=workDir.isBlank()?name:workDir+"/"+name;
        String path=com.unifiedmedia.cms.pipeline.storage.StoragePaths.join(node,root.getRootPath(),relative);
        Path staging=temporary.createStagingFile();
        try {
            byte[] content=prepared.result().text().getBytes(StandardCharsets.UTF_8);Files.write(staging,content);
            if(adapter.exists(node,path))throw new IllegalStateException("成果路径已存在，未覆盖");
            String locator=adapter.publishFromSandbox(node,staging,path,name);
            Path check=null;
            try {
                check=adapter.downloadToSandbox(node,VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType()).remotePath(locator).fileName(name).build(),"text-verify-"+UUID.randomUUID());
                if(!DigestUtil.computeBytesHash(content).equals(DigestUtil.computeContentHash(check)))
                    throw new IllegalStateException("新TXT回读校验失败；未选用新文件，原件保留");
            } finally {if(check!=null&&!"LOCAL".equals(node.getProviderType()))temporary.releaseFile(check);}
            Map<String,Object> details=new LinkedHashMap<>();details.put("assetRole","ASSEMBLED_TEXT");details.put("assemblyPreviewHash",request.previewHash());
            details.put("sources",prepared.sources());details.put("removedLines",prepared.result().removed().stream().map(r->Map.of("part",r.part(),"line",r.line())).toList());
            details.put("overlapCharacters",prepared.result().overlaps());details.put("removeAds",request.removeAds());details.put("exactLines",request.exactLines()==null?List.of():request.exactLines());
            details.put("previousTextAssembly",group.getVersionTraits().getOrDefault("textAssembly",Map.of()));
            details.put("previousReadingSelection",group.getVersionTraits().getOrDefault("readingSelection",Map.of()));
            details.put("previousPreferredFileId",Objects.toString(group.getVersionTraits().get("preferredReadingFileId"),""));
            var output=files.save(AssetFile.builder().assetId(group.getAssetId()).storageNodeId(node.getId()).remotePath(locator).fileName(name).fileSize((long)content.length)
                    .mediaCategory("BOOK").mediaFormat("TXT").mimeType("text/plain; charset=utf-8").contentHash(DigestUtil.computeBytesHash(content)).resourceState("AVAILABLE").mediaDetails(details).build());
            links.save(CollectionFile.builder().groupId(groupId).assetFileId(output.getId()).fileRole("FORMAL_MEDIA").contentSha256(output.getContentHash()).position(links.findByGroupIdOrderByPositionAsc(groupId).size()).build());
            var traits=new LinkedHashMap<>(group.getVersionTraits());traits.put("preferredReadingFileId",output.getId().toString());
            traits.remove("readingSelection");
            traits.put("textAssembly",Map.of("outputRelativePath",relative,"sha256",output.getContentHash(),"sources",prepared.sources(),"removedLines",details.get("removedLines"),"overlapCharacters",details.get("overlapCharacters"),"rules",Map.of("removeAds",request.removeAds(),"exactLines",details.get("exactLines"))));
            group.setVersionTraits(traits);group.setMetadataRevision(group.getMetadataRevision()+1);group.setSyncState("PENDING_SYNC");groups.saveAndFlush(group);
            var sync=metadata.syncManifest(groupId);return Map.of("fileId",output.getId(),"reused",false,"syncState",sync.get("syncState"));
        } catch(java.io.IOException failure){throw new IllegalStateException("新TXT保存失败，原件未修改",failure);}
        finally{temporary.releaseFile(staging);}
    }
    @Transactional
    public Map<String,Object> undo(UUID groupId,UUID fileId) {
        var group=em.find(CollectionGroup.class,groupId,LockModeType.PESSIMISTIC_WRITE);
        if(group==null)throw new IllegalArgumentException("版本组不存在");
        var link=links.findByAssetFileId(fileId).orElseThrow();var file=files.findById(fileId).orElseThrow();
        boolean importedAssembly = group.getVersionTraits().get("textAssembly") instanceof Map<?,?> assembly
                && assembly.get("sha256") instanceof String && assembly.get("outputRelativePath") instanceof String
                && Objects.equals(assembly.get("sha256"),file.getContentHash())
                && Objects.equals(assembly.get("outputRelativePath"),file.getMediaDetails().get("rootRelativePath"));
        if(!groupId.equals(link.getGroupId())||(!"ASSEMBLED_TEXT".equals(file.getMediaDetails().get("assetRole"))&&!importedAssembly))
            throw new IllegalArgumentException("不是本组的合并成果");
        if(!fileId.toString().equals(group.getVersionTraits().get("preferredReadingFileId")))throw new IllegalArgumentException("选用已变化，不撤销其他选择");
        var traits=new LinkedHashMap<>(group.getVersionTraits());String old=Objects.toString(file.getMediaDetails().get("previousPreferredFileId"),"");
        if(old.isEmpty())traits.remove("preferredReadingFileId");else traits.put("preferredReadingFileId",old);
        if(file.getMediaDetails().get("previousReadingSelection") instanceof Map<?,?> previous&&!previous.isEmpty())traits.put("readingSelection",previous);else traits.remove("readingSelection");
        if(file.getMediaDetails().get("previousTextAssembly") instanceof Map<?,?> previous&&!previous.isEmpty())traits.put("textAssembly",previous);else traits.remove("textAssembly");group.setVersionTraits(traits);group.setMetadataRevision(group.getMetadataRevision()+1);group.setSyncState("PENDING_SYNC");groups.saveAndFlush(group);
        return metadata.syncManifest(groupId);
    }
    public static String decode(byte[] bytes) {
        Charset charset=StandardCharsets.UTF_8;int offset=0;
        if(bytes.length>=3&&(bytes[0]&255)==239&&(bytes[1]&255)==187&&(bytes[2]&255)==191)offset=3;
        else if(bytes.length>=2&&(bytes[0]&255)==255&&(bytes[1]&255)==254){charset=StandardCharsets.UTF_16LE;offset=2;}
        else if(bytes.length>=2&&(bytes[0]&255)==254&&(bytes[1]&255)==255){charset=StandardCharsets.UTF_16BE;offset=2;}
        try{return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes,offset,bytes.length-offset)).toString();}
        catch(CharacterCodingException invalid){if(charset!=StandardCharsets.UTF_8)throw new IllegalArgumentException("TXT编码损坏");
            try{return Charset.forName("GB18030").newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();}
            catch(CharacterCodingException failed){throw new IllegalArgumentException("TXT编码无法可靠识别");}}
    }
}
