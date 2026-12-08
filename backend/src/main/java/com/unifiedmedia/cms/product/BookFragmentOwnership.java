package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Establishes a declared multi-file input before registration, never moves an existing edition. */
@Service @RequiredArgsConstructor
public class BookFragmentOwnership {
    private final JdbcTemplate jdbc;
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final BookInputOwnership ordinary;

    @Transactional(propagation=Propagation.MANDATORY)
    public Asset resolve(VfsFile input,ConfirmedFragments.Part part) {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",Object.class,"fragment:"+part.cohort());
        var owners=jdbc.queryForList("""
                SELECT DISTINCT a.id FROM assets a WHERE a.id IN (
                    SELECT g.asset_id FROM collection_groups g
                    WHERE g.version_traits->'fragment'->>'scopeHash'=?
                    UNION
                    SELECT t.asset_id FROM pipeline_tasks t
                    WHERE t.organization_outcome->'fragment'->>'cohort'=?
                )
                """,UUID.class,part.cohort(),part.cohort());
        if(owners.size()>1)throw new IllegalStateException("分段已对应多个作品，请先核对归属，不自动合并已存在作品");
        if(owners.isEmpty())return ordinary.resolve(input);
        UUID owner=owners.get(0);
        var existing=versions.findOwnersBySourceHash(input.getContentHash());
        if(existing.stream().anyMatch(id->!id.equals(owner)))throw new IllegalStateException(
                "该分段已作为另一作品的内容登记，同一文件不能同时属于两个作品；当前不支持搬移归属，" +
                "可改用未归入其他作品的副本，或先删除原作品后再重新整理");
        return assets.lockContentOwner(owner).orElseThrow();
    }
}
