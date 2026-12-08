-- EU-1 (docs/reviews/LIBRARY-ENTRY-UNIFIED-REVIEW-20261111): 收藏组已采用资料进入统一作品读模型。
-- 资料来源：collection_groups.adopted_metadata（受控刮削 automatedAdopt、人工采用 manualAdopt、
-- 组封面 storeCover 写入），资料仍留在组上，不复制数据库记录、不跨库传播、不强制重刮削。
-- 多版本选择依据：统一行按字段取“最早持有该字段的已采用值”（组按 created_at 最早、id 决胜排序），
-- 确定性且不受“最后写入者”影响——后来新组的资料不会抢走既有展示；各组自身资料差异仍留在各组，
-- 不把任何一组的资料回写成所有版本共同事实。旧流程资产级资料（book_work_metadata）仍为字段
-- 兜底；V81 语义保留（m 行存在时已清除字段按原回退链处理）。
-- 封面经既有 /api/collections/{id}/cover 端点呈现，前端失败回退占位图逻辑不变。
CREATE OR REPLACE VIEW library_asset_summaries AS
SELECT a.id,coalesce(rep.title,coalesce(m.title,a.title)) AS title,a.reading_status,a.created_at,
 CASE WHEN rep.cover_group IS NOT NULL THEN '/api/collections/'||rep.cover_group::text||'/cover'
      WHEN rep.cover_url IS NOT NULL THEN rep.cover_url
      ELSE CASE WHEN m.asset_id IS NOT NULL THEN (SELECT lower(n.provider_type)||'://'||n.id::text||'/'||p.relative_path FROM asset_attachments p JOIN storage_nodes n ON n.id=p.storage_node_id
      WHERE p.asset_id=a.id AND p.attachment_role='COVER' AND (p.id=m.cover_attachment_id OR (m.asset_id IS NULL AND p.is_primary)) ORDER BY p.id LIMIT 1) ELSE a.cover_url END END AS cover_url,
 a.media_type,CASE WHEN rep.publish_year IS NOT NULL THEN rep.publish_year
      WHEN m.asset_id IS NOT NULL THEN m.publish_year ELSE a.publish_year END AS publish_year,
 CASE WHEN rep.author IS NOT NULL THEN jsonb_build_array(rep.author)
      ELSE coalesce(m.authors,(SELECT jsonb_agg(c.name ORDER BY c.name) FROM asset_creators ac JOIN creators c ON c.id=ac.creator_id WHERE ac.asset_id=a.id AND ac.role='AUTHOR'),'[]'::jsonb) END AS author_names,
 CASE WHEN m.asset_id IS NOT NULL THEN m.series_name ELSE d.series_name END::text AS series_name,
 coalesce(v.non_whitespace_char_count::bigint,d.word_count) AS word_count,
 CASE WHEN m.asset_id IS NOT NULL THEN m.completion_status ELSE d.completion_status END::text AS completion_status,
 CASE WHEN rep.categories IS NOT NULL THEN rep.categories
      ELSE CASE WHEN m.asset_id IS NOT NULL THEN coalesce((SELECT jsonb_agg(c.name ORDER BY c.name) FROM book_work_categories x JOIN categories c ON c.id=x.category_id WHERE x.asset_id=a.id),'[]'::jsonb)
      ELSE coalesce((SELECT jsonb_agg(c.name ORDER BY c.name) FROM asset_categories x JOIN categories c ON c.id=x.category_id WHERE x.asset_id=a.id),'[]'::jsonb) END END AS category_names,
 CASE WHEN rep.tags IS NOT NULL THEN rep.tags
      ELSE CASE WHEN m.asset_id IS NOT NULL THEN coalesce((SELECT jsonb_agg(t.name ORDER BY t.name) FROM book_work_tags x JOIN tags t ON t.id=x.tag_id WHERE x.asset_id=a.id),'[]'::jsonb)
      ELSE coalesce((SELECT jsonb_agg(t.name ORDER BY t.name) FROM asset_tags x JOIN tags t ON t.id=x.tag_id WHERE x.asset_id=a.id),'[]'::jsonb) END END AS tag_names,
 CASE WHEN rep.cover_group IS NOT NULL THEN '/api/collections/'||rep.cover_group::text||'/cover'
      WHEN rep.cover_url IS NOT NULL THEN rep.cover_url
      ELSE (SELECT lower(n.provider_type)||'://'||n.id::text||'/'||p.relative_path FROM asset_attachments p JOIN storage_nodes n ON n.id=p.storage_node_id
      WHERE p.asset_id=a.id AND p.attachment_role='COVER' AND (p.id=m.cover_attachment_id OR (m.asset_id IS NULL AND p.is_primary)) ORDER BY p.id LIMIT 1) END AS cover_proxy_url
FROM assets a
LEFT JOIN LATERAL (
  SELECT
    (array_agg(cg.adopted_metadata->>'title' ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE nullif(cg.adopted_metadata->>'title','') IS NOT NULL))[1] AS title,
    (array_agg(cg.adopted_metadata->>'author' ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE nullif(cg.adopted_metadata->>'author','') IS NOT NULL))[1] AS author,
    (array_agg((cg.adopted_metadata->>'publishYear')::int ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE nullif(cg.adopted_metadata->>'publishYear','') ~ '^\d{4}$'))[1] AS publish_year,
    (array_agg(cg.id ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE nullif(cg.adopted_metadata->>'coverRelativePath','') IS NOT NULL))[1] AS cover_group,
    (array_agg(cg.adopted_metadata->>'coverUrl' ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE nullif(cg.adopted_metadata->>'coverUrl','') IS NOT NULL))[1] AS cover_url,
    (array_agg(cg.adopted_metadata->'categories' ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE jsonb_typeof(cg.adopted_metadata->'categories')='array' AND jsonb_array_length(cg.adopted_metadata->'categories')>0))[1] AS categories,
    (array_agg(cg.adopted_metadata->'tags' ORDER BY cg.created_at ASC NULLS LAST, cg.id ASC)
      FILTER (WHERE jsonb_typeof(cg.adopted_metadata->'tags')='array' AND jsonb_array_length(cg.adopted_metadata->'tags')>0))[1] AS tags
  FROM collection_groups cg WHERE cg.asset_id=a.id
) rep ON TRUE
LEFT JOIN book_work_metadata m ON m.asset_id=a.id
LEFT JOIN book_details d ON d.asset_id=a.id
LEFT JOIN asset_content_versions v ON v.id=a.selected_content_version_id AND v.asset_id=a.id
WHERE (NOT a.title_provisional OR EXISTS(SELECT 1 FROM asset_content_versions b WHERE b.asset_id=a.id)
 OR EXISTS(SELECT 1 FROM asset_files f WHERE f.asset_id=a.id)
 OR EXISTS(SELECT 1 FROM asset_attachments p WHERE p.asset_id=a.id AND NOT EXISTS(SELECT 1 FROM task_image_staging s WHERE s.attachment_id=p.id)))
AND NOT EXISTS(SELECT 1 FROM book_work_group_members gm JOIN book_work_groups g ON g.id=gm.group_id WHERE gm.asset_id=a.id AND gm.asset_id<>g.selected_asset_id);
