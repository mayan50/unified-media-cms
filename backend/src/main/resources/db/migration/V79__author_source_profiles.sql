CREATE TABLE author_source_profiles (
 source varchar(64) NOT NULL, source_id varchar(200) NOT NULL, name_key text NOT NULL,
 profile jsonb NOT NULL CHECK(jsonb_typeof(profile)='object'), checked_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
 avatar_id uuid UNIQUE, avatar_bytes bytea, avatar_hash varchar(64), avatar_type varchar(32),
 avatar_checked_at timestamp, avatar_checked_url text,
 PRIMARY KEY(source,source_id),
 CHECK ((avatar_id IS NULL AND avatar_bytes IS NULL AND avatar_hash IS NULL AND avatar_type IS NULL)
   OR (avatar_id IS NOT NULL AND avatar_bytes IS NOT NULL AND avatar_hash IS NOT NULL AND avatar_type IS NOT NULL AND avatar_hash ~ '^[0-9a-f]{64}$' AND avatar_type='image/png' AND octet_length(avatar_bytes) BETWEEN 1 AND 524288))
);
CREATE INDEX ix_author_profile_name ON author_source_profiles(name_key);
-- Accepted work snapshots remain unchanged; the source read model can be refreshed independently.
INSERT INTO author_source_profiles(source,source_id,name_key,profile)
SELECT DISTINCT ON (p->>'source',p->>'sourceId') p->>'source',p->>'sourceId',library_search_key(p->>'name'),p
FROM book_work_metadata m CROSS JOIN LATERAL jsonb_array_elements(CASE WHEN jsonb_typeof(m.extra_data->'authorProfiles')='array' THEN m.extra_data->'authorProfiles' ELSE '[]'::jsonb END) p
WHERE p->>'source' ~ '^[a-z][a-z0-9-]{0,63}$' AND length(p->>'sourceId') BETWEEN 1 AND 200 AND length(p->>'name')>0
ORDER BY p->>'source',p->>'sourceId',jsonb_exists(p,'profileVersion') DESC,jsonb_exists(p,'biography') DESC,m.asset_id;
