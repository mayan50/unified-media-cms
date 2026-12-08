package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.repository.AssetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Flat work association, never a metadata/body merge or a second execution engine. */
@Service @RequiredArgsConstructor
public class BookWorkGroupService {
    private final JdbcTemplate jdbc;
    private final AssetRepository assets;
    private final BookVersionMetadataService metadata;
    public record Member(UUID id,String title,String authors,String publisher,String isbn){}
    public record View(UUID id,long revision,UUID selectedAssetId,List<Member> members){}
    public record RevisionSnapshot(UUID assetId,UUID groupId,long revision){}
    private record Group(UUID id,long revision,UUID selected){}

    private Group group(UUID member) {
        var rows=jdbc.query("""
            SELECT g.id,g.row_version,g.selected_asset_id FROM book_work_groups g
            JOIN book_work_group_members m ON m.group_id=g.id WHERE m.asset_id=?
            """,(r,i)->new Group(r.getObject(1,UUID.class),r.getLong(2),r.getObject(3,UUID.class)),member);
        return rows.isEmpty()?null:rows.get(0);
    }
    private Set<UUID> members(UUID id) {
        var group=group(id);
        return group==null?Set.of(id):new LinkedHashSet<>(jdbc.queryForList("SELECT asset_id FROM book_work_group_members WHERE group_id=? ORDER BY asset_id",UUID.class,group.id()));
    }
    @Transactional(readOnly=true)
    public View view(UUID member) {
        var owner=assets.findById(member).orElseThrow(()->new IllegalArgumentException("图书不存在"));
        if(!"BOOK".equals(owner.getMediaType())) throw new IllegalArgumentException("仅图书支持作品版本关联");
        var group=group(member);
        var ids=members(member);
        var details=ids.stream().map(id->{
            var work=assets.findById(id).orElseThrow();var data=metadata.data(work,metadata.selected(work));
            return new Member(id,data==null?work.getTitle():data.getTitleOverride(),data==null?null:String.join("、",data.getAuthors()),
                    data==null?null:data.getPublisher(),data==null?null:data.getIsbn());
        }).toList();
        return new View(group==null?null:group.id(),group==null?0:group.revision(),group==null?member:group.selected(),details);
    }
    /** Lock all participating works, then verify the membership closure again.
     * Selection/unlink/delete use the same order; unrelated work processing is unaffected. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Set<UUID> lockRelatedWorks(Set<UUID> anchors) {
        var ids=new TreeSet<UUID>();anchors.forEach(id->ids.addAll(members(id)));
        ids.forEach(id->{
            var owner=assets.lockContentOwner(id).orElseThrow(()->new IllegalStateException("图书已变化，请刷新后重试"));
            if(!"BOOK".equals(owner.getMediaType())) throw new IllegalArgumentException("只能关联图书作品");
        });
        var fresh=new TreeSet<UUID>();anchors.forEach(id->fresh.addAll(members(id)));
        if(!fresh.equals(ids)) throw new IllegalStateException("作品关联已变化，请刷新后重试");
        return ids;
    }
    private void revision(UUID member,UUID expectedGroupId,long expected) {
        var group=group(member);
        if(expected<0 || !Objects.equals(expectedGroupId,group==null?null:group.id()) || (group==null?0:group.revision())!=expected)
            throw new IllegalStateException("作品关联已变化，请刷新后重试");
    }
    /** Validate every selected group before making any changes; the entire batch is atomic. */
    @Transactional
    public View associateBatch(UUID anchor,List<RevisionSnapshot> snapshots) {
        if(anchor==null || snapshots==null || snapshots.size()<2 || snapshots.size()>100
                || snapshots.stream().anyMatch(s->s==null || s.assetId()==null || s.revision()<0))
            throw new IllegalArgumentException("请选择2至100本图书及有效关联修订");
        var ids=new LinkedHashSet<UUID>();snapshots.forEach(s->ids.add(s.assetId()));
        if(ids.size()!=snapshots.size() || !ids.contains(anchor)) throw new IllegalArgumentException("关联图书重复或缺少当前图书");
        lockRelatedWorks(ids);
        snapshots.forEach(s->revision(s.assetId(),s.groupId(),s.revision()));
        for(UUID other:ids) if(!anchor.equals(other)) {
            var current=group(anchor);
            associate(anchor,other,current==null?null:current.id(),current==null?0:current.revision());
        }
        return view(anchor);
    }

    @Transactional
    public View associate(UUID anchor,UUID other,UUID expectedGroupId,long expected) {
        if(anchor==null||other==null||anchor.equals(other)) throw new IllegalArgumentException("请选择另一图书作品");
        var ids=lockRelatedWorks(Set.of(anchor,other));revision(anchor,expectedGroupId,expected);
        var left=group(anchor);var right=group(other);
        if(left!=null&&right!=null&&left.id().equals(right.id())) return view(anchor);
        UUID destination=left!=null?left.id():right!=null?right.id():UUID.randomUUID();
        if(left==null&&right==null) jdbc.update("INSERT INTO book_work_groups(id,selected_asset_id) VALUES(?,?)",destination,anchor);
        if(right!=null&&!destination.equals(right.id())) {
            jdbc.update("UPDATE book_work_group_members SET group_id=? WHERE group_id=?",destination,right.id());
            jdbc.update("DELETE FROM book_work_groups WHERE id=?",right.id());
        }
        for(UUID id:ids) jdbc.update("INSERT INTO book_work_group_members(asset_id,group_id) VALUES(?,?) ON CONFLICT(asset_id) DO NOTHING",id,destination);
        jdbc.update("UPDATE book_work_groups SET row_version=row_version+1 WHERE id=?",destination);
        // No metadata, favorites, read-state, body/file ownership or history is altered.
        return view(anchor);
    }
    @Transactional
    public View select(UUID anchor,UUID selected,UUID expectedGroupId,long expected) {
        var ids=lockRelatedWorks(Set.of(anchor));revision(anchor,expectedGroupId,expected);
        if(!ids.contains(selected)) throw new IllegalArgumentException("所选图书不属于此关联");
        var group=group(anchor);
        if(group!=null) jdbc.update("UPDATE book_work_groups SET selected_asset_id=?,selection_manual=true,row_version=row_version+1 WHERE id=?",selected,group.id());
        return view(selected);
    }
    @Transactional
    public void detach(UUID member,UUID expectedGroupId,long expected) {
        var ids=lockRelatedWorks(Set.of(member));revision(member,expectedGroupId,expected);detachLocked(member,ids);
    }
    /** Work deletion only dissolves its membership, never deletes other group members. */
    @Transactional
    public void beforeWorkDeletion(UUID member) {
        var ids=lockRelatedWorks(Set.of(member));detachLocked(member,ids);
    }
    private void detachLocked(UUID member,Set<UUID> ids) {
        var group=group(member);if(group==null) return;
        var remaining=ids.stream().filter(id->!id.equals(member)).sorted().toList();
        if(remaining.size()<2) {
            jdbc.update("DELETE FROM book_work_groups WHERE id=?",group.id());return;
        }
        if(member.equals(group.selected())) jdbc.update("UPDATE book_work_groups SET selected_asset_id=?,selection_manual=false WHERE id=?",remaining.get(0),group.id());
        jdbc.update("DELETE FROM book_work_group_members WHERE asset_id=?",member);
        jdbc.update("UPDATE book_work_groups SET row_version=row_version+1 WHERE id=?",group.id());
    }
    @Transactional(readOnly=true)
    public Set<UUID> hiddenLibraryMembers() {
        return new HashSet<>(jdbc.queryForList("""
            SELECT m.asset_id FROM book_work_group_members m JOIN book_work_groups g ON g.id=m.group_id
            WHERE m.asset_id<>g.selected_asset_id
            """,UUID.class));
    }
    @Transactional(readOnly=true)
    public List<Member> candidates(UUID owner,String search) {
        String query=search==null?"":search.trim();
        if(query.length()>8192) throw new IllegalArgumentException("搜索内容过长");
        return jdbc.query("""
            SELECT a.id,COALESCE(m.title,a.title),COALESCE(m.authors,'[]'::jsonb)::text,m.publisher,m.isbn
            FROM assets a LEFT JOIN book_work_metadata m ON m.asset_id=a.id
            WHERE a.media_type='BOOK' AND (NOT a.title_provisional OR EXISTS(SELECT 1 FROM asset_content_versions v WHERE v.asset_id=a.id))
            AND a.id<>? AND NOT EXISTS(SELECT 1 FROM book_work_group_members candidate
                JOIN book_work_group_members anchor ON anchor.group_id=candidate.group_id WHERE candidate.asset_id=a.id AND anchor.asset_id=?)
            AND (?='' OR position(lower(?) in lower(COALESCE(m.title,a.title)||' '||COALESCE(m.authors::text,'')||' '||COALESCE(m.publisher,'')||' '||COALESCE(m.isbn,'')))>0)
            ORDER BY COALESCE(m.title,a.title),a.id LIMIT 60
            """,(r,i)->{
                String authors;
                try {authors=String.join("、",new com.fasterxml.jackson.databind.ObjectMapper().readValue(r.getString(3),new com.fasterxml.jackson.core.type.TypeReference<List<String>>(){}));}
                catch(java.io.IOException invalid){throw new IllegalStateException("图书作者资料不可读取");}
                return new Member(r.getObject(1,UUID.class),r.getString(2),authors,r.getString(4),r.getString(5));
            },owner,owner,query,query);
    }

    /** Similar bibliographic labels are only suggestions, never automatic identity evidence. */
    @Transactional(readOnly=true)
    public List<Member> suggestions(UUID owner) {
        var asset=assets.findById(owner).orElseThrow(()->new IllegalArgumentException("图书不存在"));
        if(!"BOOK".equals(asset.getMediaType()))throw new IllegalArgumentException("仅图书支持作品版本关联");
        return jdbc.query("""
            SELECT a.id,m.title,m.authors::text,m.publisher,m.isbn
            FROM book_work_metadata anchor JOIN book_work_metadata m
              ON lower(btrim(m.title))=lower(btrim(anchor.title))
              AND m.authors @> anchor.authors AND m.authors <@ anchor.authors
            JOIN assets a ON a.id=m.asset_id
            WHERE anchor.asset_id=? AND a.id<>? AND a.media_type='BOOK'
              AND btrim(anchor.title)<>'' AND jsonb_array_length(anchor.authors)>0
              AND NOT anchor.authors @> '[""]'::jsonb
              AND (NOT a.title_provisional OR EXISTS(SELECT 1 FROM asset_content_versions v WHERE v.asset_id=a.id))
              AND NOT EXISTS(SELECT 1 FROM book_work_group_members candidate
                JOIN book_work_group_members current ON current.group_id=candidate.group_id
                WHERE candidate.asset_id=a.id AND current.asset_id=?)
            ORDER BY m.title,a.id LIMIT 60
            """,(r,i)->{
                try {return new Member(r.getObject(1,UUID.class),r.getString(2),String.join("、",
                        new com.fasterxml.jackson.databind.ObjectMapper().readValue(r.getString(3),new com.fasterxml.jackson.core.type.TypeReference<List<String>>(){})),r.getString(4),r.getString(5));}
                catch(java.io.IOException invalid){throw new IllegalStateException("图书作者资料不可读取");}
            },owner,owner,owner);
    }
}
