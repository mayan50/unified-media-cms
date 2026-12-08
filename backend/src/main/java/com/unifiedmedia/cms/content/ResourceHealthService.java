package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;

/** Shared explicit inventory/check boundary. Listing never reads or downloads resource bytes. */
@Service @RequiredArgsConstructor
public class ResourceHealthService {
    private final JdbcTemplate jdbc;
    private final BookContentService content;
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    public record Ref(UUID assetId,UUID versionId,UUID resourceId,String kind) {}
    public record Item(UUID assetId,UUID versionId,UUID resourceId,String kind,String title,String name,
            String state,LocalDateTime checkedAt,String format) {}
    public record Page(List<Item> items,long total,int page,int size) {}
    public record Work(UUID assetId,String title,List<Item> resources) {}
    public record WorkPage(List<Work> items,long total,int page,int size) {}
    public record Result(Ref resource,String state,boolean repaired,String message,UUID jobId,UUID runId) {
        public Result(Ref resource,String state,boolean repaired,String message) {this(resource,state,repaired,message,null,null);}
    }
    private static final String INVENTORY="""
        SELECT v.asset_id,v.id version_id,f.id resource_id,
            CASE WHEN f.publication_purpose='BOOK_DOCUMENT' THEN 'BODY' ELSE 'GENERATED' END kind,
            m.title title,CASE WHEN f.publication_purpose='BOOK_DOCUMENT' THEN v.logical_name
                ELSE m.title||'.'||lower(f.media_format) END name,f.resource_state state,f.resource_checked_at checked_at,f.media_format format,
            f.storage_node_id node_id,f.remote_path address,f.content_hash hash,f.resource_root root,f.publication_state
        FROM asset_content_versions v JOIN book_work_metadata m ON m.asset_id=v.asset_id JOIN asset_files f ON f.content_version_id=v.id AND f.asset_id=v.asset_id
        WHERE f.publication_purpose IN ('BOOK_DOCUMENT','CONVERSION')
        UNION ALL
        SELECT v.asset_id,v.id,a.id,'IMAGE',m.title,a.file_name,a.resource_state,a.resource_checked_at,
            a.attachment_role,a.storage_node_id,a.relative_path,a.content_hash,NULL::text,'VALID'
        FROM asset_content_versions v JOIN book_work_metadata m ON m.asset_id=v.asset_id JOIN version_attachments va ON va.version_id=v.id
            JOIN asset_attachments a ON a.id=va.attachment_id AND a.asset_id=v.asset_id
        UNION ALL
        SELECT m.asset_id,NULL::uuid,a.id,'IMAGE',m.title,a.file_name,a.resource_state,a.resource_checked_at,
            a.attachment_role,a.storage_node_id,a.relative_path,a.content_hash,NULL::text,'VALID'
        FROM book_work_metadata m JOIN asset_attachments a ON a.asset_id=m.asset_id
        WHERE NOT EXISTS (SELECT 1 FROM version_attachments va WHERE va.attachment_id=a.id)
            AND a.attachment_role='COVER'
        """;

    public Page list(String search,String state,int page,int size) {
        return list(search,state,page,size,"name");
    }
    public Page list(String search,String state,int page,int size,String sort) {
        return list(search,state,page,size,sort,"ALL");
    }
    public Page list(String search,String state,int page,int size,String sort,String kind) {
        validateFilters(search,state,page,size,sort,kind);
        String where=" WHERE (?='ALL' OR state=?) AND (?='ALL' OR kind=?) AND (?='' OR position(lower(?) in lower(coalesce(title,'')||' '||name))>0)";
        Object[] args={state,state,kind,kind,search.strip(),search.strip()};
        long total=jdbc.queryForObject("SELECT count(*) FROM ("+INVENTORY+") r"+where,Long.class,args);
        var params=new ArrayList<Object>(List.of(args));params.add(size);params.add((long)page*size);
        String order=switch(sort){case "state"->"state,title";case "checked"->"checked_at ASC NULLS FIRST,title";default->"title";};
        var items=jdbc.query("SELECT * FROM ("+INVENTORY+") r"+where+" ORDER BY "+order+",version_id,kind,resource_id LIMIT ? OFFSET ?",
                ResourceHealthService::item,params.toArray());
        return new Page(List.copyOf(items),total,page,size);
    }

    /** Page works, not resource rows. A matching work always includes its complete inventory. */
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public WorkPage listWorks(String search,String state,int page,int size,String sort,String kind) {
        validateFilters(search,state,page,size,sort,kind);
        String grouped="WITH inventory AS ("+INVENTORY+"""
            ), works AS (
              SELECT asset_id,min(title) title,
                max(CASE state WHEN 'CORRUPT' THEN 5 WHEN 'MISSING' THEN 4 WHEN 'UNAVAILABLE' THEN 3
                    WHEN 'UNKNOWN' THEN 2 ELSE 1 END) priority,
                CASE WHEN bool_or(checked_at IS NULL) THEN NULL ELSE min(checked_at) END checked_at
              FROM inventory GROUP BY asset_id
              HAVING bool_or((?='ALL' OR state=?) AND (?='ALL' OR kind=?)
                AND (?='' OR position(lower(?) in lower(coalesce(title,'')||' '||coalesce(name,'')))>0))
            )
            """;
        Object[] args={state,state,kind,kind,search.strip(),search.strip()};
        long total=jdbc.queryForObject(grouped+"SELECT count(*) FROM works",Long.class,args);
        var params=new ArrayList<Object>(List.of(args));params.add(size);params.add((long)page*size);
        String order=switch(sort){case "state"->"priority DESC,title,asset_id";case "checked"->"checked_at ASC NULLS FIRST,title,asset_id";default->"title,asset_id";};
        var ids=jdbc.query(grouped+"SELECT asset_id FROM works ORDER BY "+order+" LIMIT ? OFFSET ?",
                (r,i)->r.getObject("asset_id",UUID.class),params.toArray());
        if(ids.isEmpty())return new WorkPage(List.of(),total,page,size);
        var resources=jdbc.query("SELECT * FROM ("+INVENTORY+") r WHERE asset_id IN ("
                +String.join(",",Collections.nCopies(ids.size(),"?"))+") ORDER BY version_id,kind,resource_id",
                ResourceHealthService::item,ids.toArray());
        var byWork=new LinkedHashMap<UUID,List<Item>>();ids.forEach(id->byWork.put(id,new ArrayList<>()));
        resources.forEach(item->byWork.get(item.assetId()).add(item));
        return new WorkPage(byWork.entrySet().stream().map(entry->new Work(entry.getKey(),
                entry.getValue().get(0).title(),List.copyOf(entry.getValue()))).toList(),total,page,size);
    }

    private static Item item(java.sql.ResultSet r,int index) throws java.sql.SQLException {
        return new Item(r.getObject("asset_id",UUID.class),r.getObject("version_id",UUID.class),r.getObject("resource_id",UUID.class),
                r.getString("kind"),r.getString("title"),r.getString("name"),r.getString("state"),
                r.getTimestamp("checked_at")==null?null:r.getTimestamp("checked_at").toLocalDateTime(),r.getString("format"));
    }
    private static void validateFilters(String search,String state,int page,int size,String sort,String kind) {
        if(search==null || search.length()>8192 || page<0 || page>100000 || size<1 || size>100
                || state==null || !Set.of("ALL","UNKNOWN","AVAILABLE","MISSING","CORRUPT","UNAVAILABLE").contains(state)
                || sort==null || !Set.of("name","state","checked").contains(sort)
                || kind==null || !Set.of("ALL","BODY","IMAGE","GENERATED").contains(kind))
            throw new IllegalArgumentException("资源筛选条件不合法");
    }

    @Transactional
    public Result check(Ref ref,boolean repair) {
        if(ref==null || ref.assetId()==null || ref.resourceId()==null
                || ref.kind()==null || !Set.of("BODY","IMAGE","GENERATED").contains(ref.kind())
                || ref.versionId()==null && !"IMAGE".equals(ref.kind())) throw new IllegalArgumentException("资源选择不合法");
        assets.lockContentOwner(ref.assetId()).orElseThrow(()->new IllegalArgumentException("作品不存在"));
        if (ref.versionId()!=null) versions.findById(ref.versionId()).filter(v->ref.assetId().equals(v.getAssetId()))
                .orElseThrow(()->new IllegalArgumentException("资源版本已变化"));
        var records=jdbc.queryForList("SELECT * FROM ("+INVENTORY+") r WHERE asset_id=? AND (version_id IS NOT DISTINCT FROM ? OR kind='IMAGE' AND version_id IS NULL) AND resource_id=? AND kind=?",
                ref.assetId(),ref.versionId(),ref.resourceId(),ref.kind());
        if(records.size()!=1) throw new IllegalArgumentException("资源已删除或已替换，请刷新列表");
        ContentResourceException.State before,state;
        if("BODY".equals(ref.kind())) {
            before=content.check(ref.assetId(),ref.versionId());
            state=repair?content.checkAndRepair(ref.assetId(),ref.versionId()):before;
        } else {
            before=inspect(records.get(0));state=before;
            String table="IMAGE".equals(ref.kind())?"asset_attachments":"asset_files";
            jdbc.update("UPDATE "+table+" SET resource_state=?,resource_checked_at=CURRENT_TIMESTAMP WHERE id=?",
                    state.name(),ref.resourceId());
        }
        boolean restored=before==ContentResourceException.State.MISSING && state==ContentResourceException.State.AVAILABLE;
        return new Result(ref,state.name(),restored,switch(state) {
            case AVAILABLE -> restored?"正文已自动补回，人工资料和版本选择保持不变":"资源可用";
            case MISSING -> "BODY".equals(ref.kind())
                    ?(repair?"正文缺失，未找到内容完全一致的可读来源；资料已保留，请补充源文件后重试":"正文缺失，资料已保留；可尝试从登记来源自动补回")
                    :"资源缺失，可从作品详情重新生成或补充";
            case CORRUPT -> "内容校验失败，未覆盖已有资源，请重新生成或补充";
            case UNAVAILABLE -> "存储暂不可访问，请检查连接或权限；未判定为丢失";
        });
    }

    /** A reuse shortcut requires actual intact images/generated files, not just retained DB rows. */
    public boolean canRegenerate(Ref ref) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM asset_files WHERE id=? AND asset_id=? AND content_version_id=?
                AND publication_purpose='CONVERSION')
            """,Boolean.class,ref.resourceId(),ref.assetId(),ref.versionId()));
    }

    public boolean allNonBodyResourcesAvailable(UUID assetId,UUID versionId) {
        var version=versions.findById(versionId).filter(v->assetId.equals(v.getAssetId())).orElseThrow();
        var records=jdbc.queryForList("SELECT * FROM ("+INVENTORY+") r WHERE asset_id=? AND (version_id=? OR version_id IS NULL) AND kind<>'BODY'",assetId,versionId);
        if(version.getCoverAttachmentId()!=null && records.stream().noneMatch(r->version.getCoverAttachmentId().equals(r.get("resource_id")))) return false;
        return records.stream().allMatch(r->inspect(r)==ContentResourceException.State.AVAILABLE);
    }

    private ContentResourceException.State inspect(Map<String,Object> resource) {
        if(!"VALID".equals(resource.get("publication_state"))) return ContentResourceException.State.UNAVAILABLE;
        var node=nodes.findById((UUID)resource.get("node_id")).orElse(null);
        if(node==null || Boolean.TRUE.equals(node.getIsMaintaining())) return ContentResourceException.State.UNAVAILABLE;
        String address=(String)resource.get("address"),expected=(String)resource.get("hash");Path copy=null;
        com.unifiedmedia.cms.pipeline.core.StorageAdapter adapter=null;
        try {
            adapter=adapters.getAdapter(node.getProviderType());
            if(adapter.isLocalZeroCopy()) {
                Path path=Path.of(address);String root=(String)resource.get("root");
                if(!Files.isDirectory(root==null?path.getParent():Path.of(root))) return ContentResourceException.State.UNAVAILABLE;
                try {Files.readAttributes(path,java.nio.file.attribute.BasicFileAttributes.class);}
                catch(NoSuchFileException missing) {return ContentResourceException.State.MISSING;}
            } else if(!adapter.exists(node,address)) {
                return adapter.testConnection(node).success()?ContentResourceException.State.MISSING:ContentResourceException.State.UNAVAILABLE;
            }
            copy=adapter.downloadToSandbox(node,VfsFile.builder().remotePath(address).storageNodeId(node.getId()).providerType(node.getProviderType()).build(),"health-"+UUID.randomUUID());
            if(Files.size(copy)>com.unifiedmedia.cms.document.epub.EpubDocumentCodec.MAX_PACKAGE_BYTES) return ContentResourceException.State.UNAVAILABLE;
            String actual=DigestUtil.computeContentHash(copy);
            if(actual==null || expected==null) return ContentResourceException.State.UNAVAILABLE;
            return actual.equals(expected)?ContentResourceException.State.AVAILABLE:ContentResourceException.State.CORRUPT;
        } catch(Exception unavailable) { return ContentResourceException.State.UNAVAILABLE; }
        finally {if(copy!=null && (adapter==null || !adapter.isLocalZeroCopy())) temporary.releaseFile(copy);}
    }
}
