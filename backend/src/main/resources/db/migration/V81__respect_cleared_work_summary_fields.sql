-- Cleared work facts are authoritative; do not revive stale legacy metadata.
CREATE OR REPLACE VIEW library_asset_summaries AS
SELECT a.id,coalesce(m.title,a.title) AS title,a.reading_status,a.created_at,
 CASE WHEN m.asset_id IS NOT NULL THEN (SELECT lower(n.provider_type)||'://'||n.id::text||'/'||p.relative_path FROM asset_attachments p JOIN storage_nodes n ON n.id=p.storage_node_id
 WHERE p.asset_id=a.id AND p.attachment_role='COVER' AND (p.id=m.cover_attachment_id OR (m.asset_id IS NULL AND p.is_primary)) ORDER BY p.id LIMIT 1) ELSE a.cover_url END AS cover_url,a.media_type,CASE WHEN m.asset_id IS NOT NULL THEN m.publish_year ELSE a.publish_year END AS publish_year,
 coalesce(m.authors,(SELECT jsonb_agg(c.name ORDER BY c.name) FROM asset_creators ac JOIN creators c ON c.id=ac.creator_id WHERE ac.asset_id=a.id AND ac.role='AUTHOR'),'[]'::jsonb) AS author_names,
 CASE WHEN m.asset_id IS NOT NULL THEN m.series_name ELSE d.series_name END::text AS series_name,
 coalesce(v.non_whitespace_char_count::bigint,d.word_count) AS word_count,
 CASE WHEN m.asset_id IS NOT NULL THEN m.completion_status ELSE d.completion_status END::text AS completion_status,
 CASE WHEN m.asset_id IS NOT NULL THEN coalesce((SELECT jsonb_agg(c.name ORDER BY c.name) FROM book_work_categories x JOIN categories c ON c.id=x.category_id WHERE x.asset_id=a.id),'[]'::jsonb)
 ELSE coalesce((SELECT jsonb_agg(c.name ORDER BY c.name) FROM asset_categories x JOIN categories c ON c.id=x.category_id WHERE x.asset_id=a.id),'[]'::jsonb) END AS category_names,
 CASE WHEN m.asset_id IS NOT NULL THEN coalesce((SELECT jsonb_agg(t.name ORDER BY t.name) FROM book_work_tags x JOIN tags t ON t.id=x.tag_id WHERE x.asset_id=a.id),'[]'::jsonb)
 ELSE coalesce((SELECT jsonb_agg(t.name ORDER BY t.name) FROM asset_tags x JOIN tags t ON t.id=x.tag_id WHERE x.asset_id=a.id),'[]'::jsonb) END AS tag_names,
 (SELECT lower(n.provider_type)||'://'||n.id::text||'/'||p.relative_path FROM asset_attachments p JOIN storage_nodes n ON n.id=p.storage_node_id
 WHERE p.asset_id=a.id AND p.attachment_role='COVER' AND (p.id=m.cover_attachment_id OR (m.asset_id IS NULL AND p.is_primary)) ORDER BY p.id LIMIT 1) AS cover_proxy_url
FROM assets a LEFT JOIN book_work_metadata m ON m.asset_id=a.id
LEFT JOIN book_details d ON d.asset_id=a.id
LEFT JOIN asset_content_versions v ON v.id=a.selected_content_version_id AND v.asset_id=a.id
WHERE (NOT a.title_provisional OR EXISTS(SELECT 1 FROM asset_content_versions b WHERE b.asset_id=a.id)
 OR EXISTS(SELECT 1 FROM asset_files f WHERE f.asset_id=a.id)
 OR EXISTS(SELECT 1 FROM asset_attachments p WHERE p.asset_id=a.id AND NOT EXISTS(SELECT 1 FROM task_image_staging s WHERE s.attachment_id=p.id)))
AND NOT EXISTS(SELECT 1 FROM book_work_group_members gm JOIN book_work_groups g ON g.id=gm.group_id WHERE gm.asset_id=a.id AND gm.asset_id<>g.selected_asset_id);
