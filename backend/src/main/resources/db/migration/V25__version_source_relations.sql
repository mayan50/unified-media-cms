ALTER TABLE media_ratings ADD COLUMN content_version_id uuid;
ALTER TABLE media_reviews ADD COLUMN content_version_id uuid;
ALTER TABLE asset_characters ADD COLUMN content_version_id uuid;
ALTER TABLE media_ratings DROP CONSTRAINT media_ratings_asset_id_source_platform_key;
ALTER TABLE asset_characters DROP CONSTRAINT asset_characters_asset_id_character_name_character_type_key;
CREATE UNIQUE INDEX ux_rating_staging ON media_ratings(asset_id,source_platform) WHERE content_version_id IS NULL;
CREATE UNIQUE INDEX ux_rating_version ON media_ratings(content_version_id,source_platform) WHERE content_version_id IS NOT NULL;
CREATE UNIQUE INDEX ux_character_staging ON asset_characters(asset_id,character_name,character_type) WHERE content_version_id IS NULL;
CREATE UNIQUE INDEX ux_character_version ON asset_characters(content_version_id,character_name,character_type) WHERE content_version_id IS NOT NULL;
CREATE INDEX ix_review_version ON media_reviews(content_version_id);
ALTER TABLE media_ratings ADD CONSTRAINT fk_rating_version FOREIGN KEY(content_version_id,asset_id)
    REFERENCES asset_content_versions(id,asset_id) ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE media_reviews ADD CONSTRAINT fk_review_version FOREIGN KEY(content_version_id,asset_id)
    REFERENCES asset_content_versions(id,asset_id) ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE asset_characters ADD CONSTRAINT fk_character_version FOREIGN KEY(content_version_id,asset_id)
    REFERENCES asset_content_versions(id,asset_id) ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED;

-- Independent copies, not pointers to a mutable work-level row. Preserve staging rows
-- for inputs that have not produced a content version yet.
INSERT INTO media_ratings(id,asset_id,content_version_id,source_platform,rating_value,max_value,rating_count,created_at,updated_at)
SELECT gen_random_uuid(),r.asset_id,v.id,r.source_platform,r.rating_value,r.max_value,r.rating_count,r.created_at,r.updated_at
FROM media_ratings r JOIN asset_content_versions v ON v.asset_id=r.asset_id WHERE r.content_version_id IS NULL;
INSERT INTO media_reviews(id,asset_id,content_version_id,user_id,author,avatar_url,rating,content,likes_count,source_platform,created_at)
SELECT gen_random_uuid(),r.asset_id,v.id,r.user_id,r.author,r.avatar_url,r.rating,r.content,r.likes_count,r.source_platform,r.created_at
FROM media_reviews r JOIN asset_content_versions v ON v.asset_id=r.asset_id WHERE r.content_version_id IS NULL;
INSERT INTO asset_characters(id,asset_id,content_version_id,character_name,avatar_url,description,character_type,real_creator_id,source,sort_order,created_at)
SELECT gen_random_uuid(),c.asset_id,v.id,c.character_name,c.avatar_url,c.description,c.character_type,c.real_creator_id,c.source,c.sort_order,c.created_at
FROM asset_characters c JOIN asset_content_versions v ON v.asset_id=c.asset_id WHERE c.content_version_id IS NULL;
