-- Node roots are not browse defaults or resource identity. Never move/delete physical files.
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM storage_nodes WHERE coalesce(base_path, '') NOT IN ('', '/'))
       AND (EXISTS (SELECT 1 FROM pipeline_jobs) OR EXISTS (SELECT 1 FROM pipeline_runs)
            OR EXISTS (SELECT 1 FROM templates)) THEN
        RAISE EXCEPTION '旧工作流仍使用节点相对路径，请先明确转换工作流路径后再升级；本次未修改或删除记录';
    END IF;
    IF EXISTS (SELECT 1 FROM asset_files f JOIN storage_nodes n ON n.id=f.storage_node_id
               WHERE n.provider_type='LOCAL' AND f.remote_path NOT LIKE '/%'
                 AND coalesce(n.base_path,'') NOT LIKE '/%')
       OR EXISTS (SELECT 1 FROM asset_attachments f JOIN storage_nodes n ON n.id=f.storage_node_id
               WHERE n.provider_type='LOCAL' AND f.relative_path NOT LIKE '/%'
                 AND coalesce(n.base_path,'') NOT LIKE '/%') THEN
        RAISE EXCEPTION '旧文件缺少明确本地位置，无法安全升级；本次未修改或删除记录';
    END IF;
    IF EXISTS (SELECT 1 FROM storage_routings r JOIN storage_nodes n ON r.primary_node_id=n.id
               WHERE n.provider_type='LOCAL' AND coalesce(n.base_path,'') NOT LIKE '/%')
       OR EXISTS (SELECT 1 FROM sys_ops_jobs WHERE status IN ('PENDING','RUNNING','PAUSED')) THEN
        RAISE EXCEPTION '旧规则或未完成迁移任务缺少明确路径，请先确认位置后再升级；本次未修改或删除记录';
    END IF;
END $$;

ALTER TABLE storage_routings ADD COLUMN output_directory varchar(2048);
ALTER TABLE asset_files ALTER COLUMN remote_path TYPE varchar(2048);
ALTER TABLE asset_attachments ALTER COLUMN relative_path TYPE varchar(2048);
ALTER TABLE trash_files ALTER COLUMN file_path TYPE varchar(2048);
UPDATE storage_routings r SET output_directory = CASE WHEN n.provider_type='LOCAL' THEN n.base_path
    WHEN n.provider_type='WEBDAV' THEN '/' || trim(both '/' from coalesce(n.base_path,''))
    ELSE coalesce(nullif(trim(both '/' from n.base_path),''),'/') END
FROM storage_nodes n WHERE r.primary_node_id=n.id;

UPDATE asset_files f SET remote_path=rtrim(n.base_path,'/') || '/' || f.remote_path
FROM storage_nodes n WHERE n.id=f.storage_node_id AND n.provider_type='LOCAL' AND f.remote_path NOT LIKE '/%';
UPDATE asset_attachments f SET relative_path=rtrim(n.base_path,'/') || '/' || f.relative_path
FROM storage_nodes n WHERE n.id=f.storage_node_id AND n.provider_type='LOCAL' AND f.relative_path NOT LIKE '/%';
-- WebDAV rows were relative to url + base_path. Retain their exact service-relative address.
UPDATE asset_files f SET remote_path='/' || concat_ws('/', nullif(trim(both '/' from n.base_path),''),trim(leading '/' from f.remote_path))
FROM storage_nodes n WHERE n.id=f.storage_node_id AND n.provider_type='WEBDAV';
UPDATE asset_attachments f SET relative_path='/' || concat_ws('/', nullif(trim(both '/' from n.base_path),''),trim(leading '/' from f.relative_path))
FROM storage_nodes n WHERE n.id=f.storage_node_id AND n.provider_type='WEBDAV';
-- Mixed S3 rows cannot be distinguished by spelling alone: require an explicit review.
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM storage_nodes n WHERE n.provider_type IN ('S3','MINIO')
        AND coalesce(n.base_path,'') NOT IN ('','/') AND
        (EXISTS(SELECT 1 FROM asset_files f WHERE f.storage_node_id=n.id) OR
         EXISTS(SELECT 1 FROM asset_attachments f WHERE f.storage_node_id=n.id))) THEN
        RAISE EXCEPTION '旧对象存储路径存在前缀歧义，请先确认完整对象 key；本次未修改或删除记录';
    END IF;
END $$;
-- Trash addresses need the same deterministic provider conversion, never filesystem guessing.
UPDATE trash_files f SET file_path='/' || concat_ws('/', nullif(trim(both '/' from n.base_path),''),trim(leading '/' from f.file_path))
FROM storage_nodes n WHERE n.id=f.storage_node_id AND n.provider_type='WEBDAV';
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM trash_files f JOIN storage_nodes n ON n.id=f.storage_node_id
        WHERE n.provider_type IN ('S3','MINIO') AND coalesce(n.base_path,'') NOT IN ('','/'))
        OR EXISTS (SELECT 1 FROM trash_files f JOIN storage_nodes n ON n.id=f.storage_node_id
        WHERE n.provider_type='LOCAL' AND f.file_path NOT LIKE '/%') THEN
        RAISE EXCEPTION '旧清理记录路径存在歧义，请先确认资源地址后再升级；本次未修改或删除记录';
    END IF;
END $$;
-- Cover URL is a cached projection of the primary attachment, not a second file identity.
UPDATE assets a SET cover_url=lower(n.provider_type) || '://' || n.id::text || '/' || att.relative_path
FROM asset_attachments att JOIN storage_nodes n ON n.id=att.storage_node_id
WHERE att.asset_id=a.id AND att.attachment_role='COVER' AND att.is_primary=true;
ALTER TABLE storage_routings ALTER COLUMN output_directory SET NOT NULL;
ALTER TABLE storage_nodes DROP COLUMN base_path;
