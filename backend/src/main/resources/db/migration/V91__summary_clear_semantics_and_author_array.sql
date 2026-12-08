-- ER-3/ER-4（docs/reviews/LIBRARY-EU-REWORK-REVIEW-20261111）：统一读模型清除语义与字段口径修正。
-- 不修改已应用的 V90：本迁移在其基础上重建同一视图，修正两点——
-- 1) 显式清除与未提供区分（ER-3）：每个字段由“最早提供该字段的组”（created_at 最早、id 决胜）
--    决定落位。键不存在＝未提供，走 V81 回退链（工作级资料→资产资料）；键存在但值为 null／
--    空串／全空数组＝明确清除，清空后不再回退其他组或旧资产元数据，仅保留结构化事实
--    （资产题名 a.title、附件结构封面、空出版年）。清除不删除字典或其他版本的资料。
-- 2) 字段类型口径统一（ER-4）：author 接受字符串与字符串数组（数组完整保留多作者列表语义，
--    与详情端、检索 jsonb_array_elements_text 同口径）；标签/分类仅接受字符串数组；出版年接受
--    四位数字字符串或整数数值。不支持的 JSON 类型（数值/布尔/对象等）视为该组未提供，
--    不拼造假作者、不中断全库查询。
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
  WHEN jsonb_typeof(rep.publish_year)='number' AND rep.publish_year #>> '{}' ~ '^\d+$' THEN (rep.publish_year #>> '{}')::int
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
