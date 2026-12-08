package com.unifiedmedia.cms.content.cover;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.UUID;

/** Fixed workflow plans retain their resources after completion; retired graphs are not executable references. */
@Service
public class CoverBackgroundReferences {
    private final JdbcTemplate jdbc;
    public CoverBackgroundReferences(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public record Usage(long settings,long jobs,long runs,long covers) {
        public boolean inUse() { return settings+jobs+runs+covers>0; }
    }
    @org.springframework.transaction.annotation.Transactional(readOnly=true)
    public Usage usage(UUID id) {
        if(id==null) throw new IllegalArgumentException("背景资源ID不能为空");
        return new Usage(count("app_settings",new String[]{"setting_value"},id),
            count("pipeline_jobs",new String[]{"job_configs","book_request","book_operation"},id),
            count("pipeline_runs",new String[]{"job_configs_snapshot","book_plan","book_operation"},id),
            jdbc.queryForObject("SELECT count(*) FROM asset_attachments WHERE generated_cover_background_id=?",Long.class,id));
    }
    private long count(String table,String[] columns,UUID id) {
        // Identifiers come only from the fixed callers above, never from request data.
        var clauses=new java.util.ArrayList<String>();
        var arguments=new java.util.ArrayList<Object>();
        for(String column:columns) {
            for(String key:new String[]{"backgroundId","coverBackgroundId","conversionCoverBackgroundId"}) {
                clauses.add("jsonb_path_exists("+column+", '$.**."+key+" ? (@ == $id)', jsonb_build_object('id',CAST(? AS text)))");
                arguments.add(id.toString());
            }
        }
        return jdbc.queryForObject("SELECT count(*) FROM "+table+" WHERE "+String.join(" OR ",clauses),Long.class,arguments.toArray());
    }
}
