package com.unifiedmedia.cms.security.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.security.resolve.EnvironmentSecretLookup;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Set;
import java.util.UUID;

/** Read-only maintenance inventory. Never decrypts or removes a secret. */
@Service
public class ManagedSecretReferences {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public ManagedSecretReferences(JdbcTemplate jdbc,ObjectMapper mapper) {this.jdbc=jdbc;this.mapper=mapper;}
    public record Snapshot(Set<UUID> ids,int jsonColumns) {
        public Snapshot {ids=Set.copyOf(ids);}
        @Override public String toString() {return "ManagedSecretReferences{references="+ids.size()+", columns="+jsonColumns+"}";}
    }

    /** New tables/JSON columns or a disabled guard stop reclamation until their migration installs protection. */
    @Transactional(readOnly=true)
    public boolean writeProtectionComplete() {
        try {
            return jdbc.queryForObject("""
                SELECT count(*) FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid
                JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname=current_schema() AND c.relkind IN ('r','p') AND NOT a.attisdropped
                  AND a.atttypid IN ('json'::regtype,'jsonb'::regtype)
                  AND NOT EXISTS (SELECT 1 FROM pg_trigger t WHERE t.tgrelid=c.oid
                    AND t.tgname='pin_managed_secret_references' AND t.tgenabled IN ('O','A')
                    AND (t.tgtype & 23)=23 AND a.attnum=ANY(t.tgattr::smallint[])
                    AND t.tgfoid=to_regprocedure('pin_managed_secret_json_references()'))
                """,Long.class)==0;
        } catch(RuntimeException failure) {throw new ManagedSecretStoreException("密钥引用保护核对未完成，未执行回收");}
    }

    @Transactional(readOnly=true)
    public Snapshot inspect() {
        try {
            // Includes plugin settings and auxiliary persisted payloads, not just current UI fields.
            var columns=jdbc.queryForList("""
                SELECT table_schema,table_name,column_name FROM information_schema.columns
                WHERE table_schema=current_schema() AND data_type IN ('json','jsonb')
                ORDER BY table_name,column_name
                """);
            var ids=new java.util.HashSet<UUID>();
            for(var column:columns) {
                String table=quoted(column.get("table_schema"))+"."+quoted(column.get("table_name"));
                String name=quoted(column.get("column_name"));
                jdbc.query("SELECT DISTINCT jsonb_path_query("+name+"::jsonb, '$.**.\"$secretRef\"')::text FROM "+table,
                    (org.springframework.jdbc.core.RowCallbackHandler) row->{
                        try {
                            var value=mapper.readTree(row.getString(1));
                            if(!value.isTextual()) throw new IllegalArgumentException();
                            var ref=SecretRef.parse(value.textValue());
                            if("managed".equals(ref.getScheme())) {
                                UUID id=UUID.fromString(ref.getReference());
                                if(!id.toString().equals(ref.getReference())) throw new IllegalArgumentException();
                                ids.add(id);
                            } else if(!"env".equals(ref.getScheme()) || !EnvironmentSecretLookup.isValidName(ref.getReference()))
                                throw new IllegalArgumentException();
                        } catch(Exception invalid) {throw new ManagedSecretStoreException("密钥引用核对未完成，未执行回收");}
                    });
            }
            return new Snapshot(ids,columns.size());
        } catch(ManagedSecretStoreException safe) {throw safe;}
        catch(RuntimeException failure) {throw new ManagedSecretStoreException("密钥引用核对未完成，未执行回收");}
    }
    private static String quoted(Object identifier) {return "\""+identifier.toString().replace("\"","\"\"")+"\"";}
}
