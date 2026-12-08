-- RF-3（docs/reviews/LIBRARY-ER-FIX-REVIEW-20261111）：出版年数值边界统一。
-- 不修改已应用的 V90/V91：本迁移在其基础上重建同一视图，唯一修正——数值分支在 ::int 转换
-- 前先行限定 0–9999（与详情端 AssetService.decideYear 同口径）。此前 V91 的 '^\d+$' 接受任意
-- 位数字再强转 int，publishYear=2147483648 触发 "integer out of range"，令包含该异常值的
-- 列表/筛选查询整体失败。越界整数、小数、负数一律视为该组未提供，走 V81 拥有者回退链，
-- 不伪造年份、不中断查询。四位数字字符串分支（\d{4}）上限本就 9999，保持不变。
CREATE OR REPLACE VIEW library_asset_summaries AS
SELECT a.id,
 CASE
  WHEN rep.title IS NULL THEN coalesce(m.title,a.title)
  WHEN jsonb_typeof(rep.title)='null' THEN a.title
  WHEN jsonb_typeof(rep.title)='string' THEN CASE WHEN btrim(rep.title #>> '{}')='' THEN a.title ELSE btrim(rep.title #>> '{}') END
  WHEN jsonb_typeof(rep.title)='array' THEN coalesce((SELECT e #>> '{}' FROM jsonb_array_elements(rep.title) WITH ORDINALITY AS t(e,o)
       WHERE jsonb_typeof(e)='string' AND btrim(e #>> '{}')<>'' ORDER BY o LIMIT 1),a.title)
  ELSE coalesce(m.title,a.title)
 END AS title,
 a.reading_status,a.created_at,
 CASE
  WHEN rep.cover IS NULL THEN CASE WHEN m.asset_id IS NOT NULL THEN (SELECT lower(n.provider_type)||'://'||n.id::text||'/'||p.relative_path FROM asset_attachments p JOIN storage_nodes n ON n.id=p.storage_node_id
        WHERE p.asset_id=a.id AND p.attachment_role='COVER' AND (p.id=m.cover_attachment_id OR (m.asset_id IS NULL AND p.is_primary)) ORDER BY p.id LIMIT 1) ELSE a.cover_url END
  WHEN btrim(COALESCE(rep.cover#>'{md,coverRelativePath}' #>> '{}',''))<>'' THEN ('/api/collections/' || (rep.cover->>'gid') || '/cover')
  WHEN btrim(COALESCE(rep.cover#>'{md,coverUrl}' #>> '{}',''))<>'' THEN rep.cover#>'{md,coverUrl}' #>> '{}'
  ELSE COALESCE((SELECT lower(n.provider_type)||'://'||n.id::text||'/'||p.relative_path FROM asset_attachments p JOIN storage_nodes n ON n.id=p.storage_node_id
        WHERE p.asset_id=a.id AND p.attachment_role='COVER' AND p.is_primary ORDER BY p.id LIMIT 1),a.cover_url)
 END AS cover_url,
 a.media_type,
 CASE
  WHEN rep.publish_year IS NULL THEN CASE WHEN m.asset_id IS NOT NULL THEN m.publish_year ELSE a.publish_year END
  WHEN jsonb_typeof(rep.publish_year)='null' THEN NULL::int
  WHEN jsonb_typeof(rep.publish_year)='string' THEN
    CASE WHEN btrim(rep.publish_year #>> '{}') ~ '^\d{4}$' THEN (rep.publish_year #>> '{}')::int
         WHEN btrim(rep.publish_year #>> '{}')='' THEN NULL::int
         ELSE CASE WHEN m.asset_id IS NOT NULL THEN m.publish_year ELSE a.publish_year END END
  WHEN jsonb_typeof(rep.publish_year)='number' AND rep.publish_year #>> '{}' ~ '^\d+$' AND (rep.publish_year #>> '{}')::numeric <= 9999 THEN (rep.publish_year #>> '{}')::int
  ELSE CASE WHEN m.asset_id IS NOT NULL THEN m.publish_year ELSE a.publish_year END
 END AS publish_year,
 CASE
  WHEN rep.author IS NOT NULL AND jsonb_typeof(rep.author)='null' THEN '[]'::jsonb
  WHEN rep.author IS NOT NULL AND jsonb_typeof(rep.author)='string' THEN
    CASE WHEN btrim(rep.author #>> '{}')='' THEN '[]'::jsonb ELSE jsonb_build_array(btrim(rep.author #>> '{}')) END
  WHEN rep.author IS NOT NULL AND jsonb_typeof(rep.author)='array' THEN
    coalesce((SELECT jsonb_agg(btrim(e #>> '{}') ORDER BY o) FROM jsonb_array_elements(rep.author) WITH ORDINALITY AS t(e,o)
      WHERE jsonb_typeof(e)='string' AND btrim(e #>> '{}')<>''),'[]'::jsonb)
  ELSE coalesce(m.authors,(SELECT jsonb_agg(c.name ORDER BY c.name) FROM asset_creators ac JOIN creators c ON c.id=ac.creator_id WHERE ac.asset_id=a.id AND ac.role='AUTHOR'),'[]'::jsonb)
 END AS author_names,
 CASE WHEN m.asset_id IS NOT NULL THEN m.series_name ELSE d.series_name END::text AS series_name,
 coalesce(v.non_whitespace_char_count::bigint,d.word_count) AS word_count,
 CASE WHEN m.asset_id IS NOT NULL THEN m.completion_status ELSE d.completion_status END::text AS completion_status,
 CASE
  WHEN rep.categories IS NULL THEN CASE WHEN m.asset_id IS NOT NULL THEN coalesce((SELECT jsonb_agg(c.name ORDER BY c.name) FROM book_work_categories x JOIN categories c ON c.id=x.category_id WHERE x.asset_id=a.id),'[]'::jsonb)
    ELSE coalesce((SELECT jsonb_agg(c.name ORDER BY c.name) FROM asset_categories x JOIN categories c ON c.id=x.category_id WHERE x.asset_id=a.id),'[]'::jsonb) END
  WHEN jsonb_typeof(rep.categories)='null' THEN '[]'::jsonb
  WHEN jsonb_typeof(rep.categories)='array' THEN coalesce((SELECT jsonb_agg(btrim(e #>> '{}') ORDER BY o) FROM jsonb_array_elements(rep.categories) WITH ORDINALITY AS t(e,o)
    WHERE jsonb_typeof(e)='string' AND btrim(e #>> '{}')<>''),'[]'::jsonb)
  ELSE CASE WHEN m.asset_id IS NOT NULL THEN coalesce((SELECT jsonb_agg(c.name ORDER BY c.name) FROM book_work_categories x JOIN categories c ON c.id=x.category_id WHERE x.asset_id=a.id),'[]'::jsonb)
    ELSE coalesce((SELECT jsonb_agg(c.name ORDER BY c.name) FROM asset_categories x JOIN categories c ON c.id=x.category_id WHERE x.asset_id=a.id),'[]'::jsonb) END
 END AS category_names,
 CASE
  WHEN rep.tags IS NULL THEN CASE WHEN m.asset_id IS NOT NULL THEN coalesce((SELECT jsonb_agg(t.name ORDER BY t.name) FROM book_work_tags x JOIN tags t ON t.id=x.tag_id WHERE x.asset_id=a.id),'[]'::jsonb)
    ELSE coalesce((SELECT jsonb_agg(t.name ORDER BY t.name) FROM asset_tags x JOIN tags t ON t.id=x.tag_id WHERE x.asset_id=a.id),'[]'::jsonb) END
  WHEN jsonb_typeof(rep.tags)='null' THEN '[]'::jsonb
  WHEN jsonb_typeof(rep.tags)='array' THEN coalesce((SELECT jsonb_agg(btrim(e #>> '{}') ORDER BY o) FROM jsonb_array_elements(rep.tags) WITH ORDINALITY AS t(e,o)
    WHERE jsonb_typeof(e)='string' AND btrim(e #>> '{}')<>''),'[]'::jsonb)
  ELSE CASE WHEN m.asset_id IS NOT NULL THEN coalesce((SELECT jsonb_agg(t.name ORDER BY t.name) FROM book_work_tags x JOIN tags t ON t.id=x.tag_id WHERE x.asset_id=a.id),'[]'::jsonb)
    ELSE coalesce((SELECT jsonb_agg(t.name ORDER BY t.name) FROM asset_tags x JOIN tags t ON t.id=x.tag_id WHERE x.asset_id=a.id),'[]'::jsonb) END
 END AS tag_names,
 CASE
  WHEN rep.cover IS NULL THEN (SELECT lower(n.provider_type)||'://'||n.id::text||'/'||p.relative_path FROM asset_attachments p JOIN storage_nodes n ON n.id=p.storage_node_id
    WHERE p.asset_id=a.id AND p.attachment_role='COVER' AND (p.id=m.cover_attachment_id OR (m.asset_id IS NULL AND p.is_primary)) ORDER BY p.id LIMIT 1)
  WHEN btrim(COALESCE(rep.cover#>'{md,coverRelativePath}' #>> '{}',''))<>'' THEN ('/api/collections/' || (rep.cover->>'gid') || '/cover')
  WHEN btrim(COALESCE(rep.cover#>'{md,coverUrl}' #>> '{}',''))<>'' THEN rep.cover#>'{md,coverUrl}' #>> '{}'
  ELSE COALESCE((SELECT lower(n.provider_type)||'://'||n.id::text||'/'||p.relative_path FROM asset_attachments p JOIN storage_nodes n ON n.id=p.storage_node_id
    WHERE p.asset_id=a.id AND p.attachment_role='COVER' AND p.is_primary ORDER BY p.id LIMIT 1),a.cover_url)
 END AS cover_proxy_url
FROM assets a
LEFT JOIN LATERAL (
  SELECT
    (array_agg(cg.adopted_metadata->'title' ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE cg.adopted_metadata ? 'title'))[1] AS title,
    (array_agg(cg.adopted_metadata->'author' ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE cg.adopted_metadata ? 'author'))[1] AS author,
    (array_agg(cg.adopted_metadata->'publishYear' ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE cg.adopted_metadata ? 'publishYear'))[1] AS publish_year,
    (array_agg(cg.adopted_metadata->'tags' ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE cg.adopted_metadata ? 'tags'))[1] AS tags,
    (array_agg(cg.adopted_metadata->'categories' ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE cg.adopted_metadata ? 'categories'))[1] AS categories,
    (array_agg(jsonb_build_object('gid',cg.id,'md',cg.adopted_metadata) ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE cg.adopted_metadata ? 'coverRelativePath' OR cg.adopted_metadata ? 'coverUrl'))[1] AS cover
  FROM collection_groups cg WHERE cg.asset_id=a.id
) rep ON TRUE
LEFT JOIN book_work_metadata m ON m.asset_id=a.id
LEFT JOIN book_details d ON d.asset_id=a.id
LEFT JOIN asset_content_versions v ON v.id=a.selected_content_version_id AND v.asset_id=a.id
WHERE (NOT a.title_provisional OR EXISTS(SELECT 1 FROM asset_content_versions b WHERE b.asset_id=a.id)
 OR EXISTS(SELECT 1 FROM asset_files f WHERE f.asset_id=a.id)
 OR EXISTS(SELECT 1 FROM asset_attachments p WHERE p.asset_id=a.id AND NOT EXISTS(SELECT 1 FROM task_image_staging s WHERE s.attachment_id=p.id)))
AND NOT EXISTS(SELECT 1 FROM book_work_group_members gm JOIN book_work_groups g ON g.id=gm.group_id WHERE gm.asset_id=a.id AND gm.asset_id<>g.selected_asset_id);
