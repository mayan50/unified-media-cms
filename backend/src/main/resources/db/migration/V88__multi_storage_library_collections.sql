-- V88: 多存储资源库首包 A（REQ-LIBRARY-01 / REQ-COLLECTION-01）
-- 资源库、库目录、收藏版本组/有序条目/文件归属、资料修订同步、扫描记账。
-- 物理文件继续复用 asset_files 的节点/定位/hash 体系，本表只补资源组与职责语义，不另造地址系统。
-- 旧图书链路（assets/asset_content_versions/book_work_metadata）结构与数据不变。

CREATE TABLE media_libraries (
    id uuid NOT NULL PRIMARY KEY,
    name character varying(200) NOT NULL UNIQUE,
    allowed_media_types jsonb NOT NULL,
    settings jsonb NOT NULL DEFAULT '{}'::jsonb,
    metadata_retention character varying(24) NOT NULL,
    formal_metadata_node_id uuid REFERENCES storage_nodes(id),
    formal_metadata_root text,
    local_metadata_root text,
    created_at timestamp(6),
    updated_at timestamp(6),
    CONSTRAINT ml_media_types_array CHECK (jsonb_typeof(allowed_media_types)='array'),
    CONSTRAINT ml_retention_check CHECK (metadata_retention IN ('LONG_TERM','CACHE_ONLY'))
);

CREATE TABLE media_library_directories (
    id uuid NOT NULL PRIMARY KEY,
    library_id uuid NOT NULL REFERENCES media_libraries(id) ON DELETE CASCADE,
    storage_node_id uuid NOT NULL REFERENCES storage_nodes(id),
    root_path text NOT NULL,
    role character varying(24) NOT NULL,
    display_name character varying(200) NOT NULL,
    created_at timestamp(6),
    CONSTRAINT mld_role_check CHECK (role IN ('SOURCE','TARGET','MEDIA_FORMAL')),
    CONSTRAINT mld_unique_registration UNIQUE (library_id, storage_node_id, root_path)
);
CREATE INDEX idx_mld_library ON media_library_directories(library_id);

CREATE TABLE collection_groups (
    id uuid NOT NULL PRIMARY KEY,
    library_id uuid NOT NULL REFERENCES media_libraries(id),
    asset_id uuid REFERENCES assets(id),
    work_key character varying(120) NOT NULL,
    group_key character varying(240) NOT NULL,
    organization_mode character varying(24) NOT NULL,
    title character varying(500) NOT NULL,
    version_traits jsonb NOT NULL DEFAULT '{}'::jsonb,
    source_snapshot jsonb NOT NULL DEFAULT '{}'::jsonb,
    adopted_metadata jsonb NOT NULL DEFAULT '{}'::jsonb,
    locked_fields jsonb NOT NULL DEFAULT '[]'::jsonb,
    automation_locked boolean NOT NULL DEFAULT false,
    metadata_revision integer NOT NULL DEFAULT 1,
    sync_state character varying(24) NOT NULL,
    formal_locator text,
    cached_manifest_path text,
    cached_cover_path text,
    manifest_sha256 character varying(64),
    last_sync_error text,
    status character varying(24) NOT NULL DEFAULT 'ACTIVE',
    created_at timestamp(6),
    updated_at timestamp(6),
    CONSTRAINT cg_mode_check CHECK (organization_mode IN ('CHAPTERS','VOLUMES','OMNIBUS','SINGLE')),
    CONSTRAINT cg_sync_check CHECK (sync_state IN ('SYNCED','PENDING_SYNC','SYNC_FAILED','CONFLICT')),
    CONSTRAINT cg_status_check CHECK (status IN ('ACTIVE','PARTIAL')),
    CONSTRAINT cg_locked_array CHECK (jsonb_typeof(locked_fields)='array'),
    CONSTRAINT cg_unique_group_key UNIQUE (library_id, group_key)
);
CREATE INDEX idx_cg_library ON collection_groups(library_id);
CREATE INDEX idx_cg_asset ON collection_groups(asset_id);
CREATE INDEX idx_cg_work ON collection_groups(library_id, work_key);

CREATE TABLE collection_entries (
    id uuid NOT NULL PRIMARY KEY,
    group_id uuid NOT NULL REFERENCES collection_groups(id) ON DELETE CASCADE,
    source_key character varying(240) NOT NULL,
    display_name character varying(500) NOT NULL,
    position integer NOT NULL,
    coverage jsonb,
    traits jsonb NOT NULL DEFAULT '{}'::jsonb,
    publication_metadata jsonb,
    locked_fields jsonb NOT NULL DEFAULT '[]'::jsonb,
    created_at timestamp(6),
    updated_at timestamp(6),
    CONSTRAINT ce_position_non_negative CHECK (position >= 0),
    CONSTRAINT ce_locked_array CHECK (jsonb_typeof(locked_fields)='array'),
    CONSTRAINT ce_unique_source_key UNIQUE (group_id, source_key)
);
CREATE INDEX idx_ce_group ON collection_entries(group_id);

CREATE TABLE collection_files (
    id uuid NOT NULL PRIMARY KEY,
    group_id uuid NOT NULL REFERENCES collection_groups(id) ON DELETE CASCADE,
    entry_id uuid REFERENCES collection_entries(id) ON DELETE SET NULL,
    asset_file_id uuid NOT NULL UNIQUE REFERENCES asset_files(id),
    file_role character varying(24) NOT NULL,
    position integer NOT NULL DEFAULT 0,
    coverage_note text,
    content_sha256 character varying(64) NOT NULL,
    created_at timestamp(6),
    CONSTRAINT cf_role_check CHECK (file_role IN ('FORMAL_MEDIA','DERIVED','CACHE_COPY')),
    CONSTRAINT cf_position_non_negative CHECK (position >= 0)
);
CREATE INDEX idx_cf_group ON collection_files(group_id);
CREATE INDEX idx_cf_entry ON collection_files(entry_id);

CREATE TABLE collection_metadata_revisions (
    id uuid NOT NULL PRIMARY KEY,
    group_id uuid NOT NULL REFERENCES collection_groups(id) ON DELETE CASCADE,
    revision integer NOT NULL,
    state character varying(24) NOT NULL,
    manifest_sha256 character varying(64),
    last_error text,
    created_at timestamp(6),
    synced_at timestamp(6),
    CONSTRAINT cmr_state_check CHECK (state IN ('PENDING','SYNCED','FAILED')),
    CONSTRAINT cmr_unique_revision UNIQUE (group_id, revision)
);
CREATE INDEX idx_cmr_group ON collection_metadata_revisions(group_id);

CREATE TABLE library_scan_jobs (
    id uuid NOT NULL PRIMARY KEY,
    library_id uuid NOT NULL REFERENCES media_libraries(id),
    trigger_kind character varying(24) NOT NULL,
    source_node_id uuid REFERENCES storage_nodes(id),
    source_root text,
    target_node_id uuid REFERENCES storage_nodes(id),
    target_root text,
    ingest_mode character varying(24) NOT NULL,
    status character varying(24) NOT NULL,
    summary jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at timestamp(6),
    updated_at timestamp(6),
    finished_at timestamp(6),
    CONSTRAINT lsj_trigger_check CHECK (trigger_kind IN ('MANUAL','RESCAN','RESTORE')),
    CONSTRAINT lsj_mode_check CHECK (ingest_mode IN ('IN_PLACE','COPY','MOVE','RESTORE')),
    CONSTRAINT lsj_status_check CHECK (status IN ('PENDING','RUNNING','SUCCESS','PARTIAL','FAILED','CANCELLED'))
);
CREATE INDEX idx_lsj_library ON library_scan_jobs(library_id);

CREATE TABLE library_scan_items (
    id uuid NOT NULL PRIMARY KEY,
    job_id uuid NOT NULL REFERENCES library_scan_jobs(id) ON DELETE CASCADE,
    relative_path text NOT NULL,
    content_sha256 character varying(64),
    state character varying(24) NOT NULL,
    outcome jsonb NOT NULL DEFAULT '{}'::jsonb,
    error text,
    attempts integer NOT NULL DEFAULT 0,
    created_at timestamp(6),
    updated_at timestamp(6),
    CONSTRAINT lsi_state_check CHECK (state IN ('PENDING','PROCESSED','SKIPPED_UNCHANGED','FAILED')),
    CONSTRAINT lsi_unique_path UNIQUE (job_id, relative_path)
);
CREATE INDEX idx_lsi_job ON library_scan_items(job_id);
CREATE INDEX idx_lsi_state ON library_scan_items(state);

-- 新表中的 jsonb 列同样纳入托管密钥引用守卫（V42/V61/V87 同一函数与全 schema 刷新口径），
-- 保持"无触发器守卫的 json/jsonb 列 = 0"不变量。
DO $$
DECLARE target record;
BEGIN
    FOR target IN
        SELECT c.table_schema,c.table_name,string_agg(format('%I',c.column_name),',' ORDER BY c.column_name) AS columns
        FROM information_schema.columns c JOIN information_schema.tables t
          ON t.table_schema=c.table_schema AND t.table_name=c.table_name
        WHERE c.table_schema=current_schema() AND c.data_type IN ('json','jsonb') AND t.table_type='BASE TABLE'
        GROUP BY c.table_schema,c.table_name
    LOOP
        EXECUTE format('DROP TRIGGER IF EXISTS pin_managed_secret_references ON %I.%I',target.table_schema,target.table_name);
        EXECUTE format('CREATE TRIGGER pin_managed_secret_references BEFORE INSERT OR UPDATE OF %s ON %I.%I FOR EACH ROW EXECUTE FUNCTION pin_managed_secret_json_references()',
            target.columns,target.table_schema,target.table_name);
    END LOOP;
END;
$$;
