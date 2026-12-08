-- One metadata authority per work. Bodies retain only their content and registration evidence.
-- Do not flatten old heterogeneous records without a business decision.
CREATE TEMP TABLE selected_body_for_metadata ON COMMIT DROP AS
SELECT DISTINCT ON(asset_id) asset_id,id FROM asset_content_versions
ORDER BY asset_id,(id=(SELECT selected_content_version_id FROM assets WHERE assets.id=asset_id)) DESC NULLS LAST,created_at,id;

-- Include relation values (not generated IDs/timestamps) in the conflict check.
CREATE TEMP TABLE legacy_body_metadata_relations ON COMMIT DROP AS
SELECT v.id,v.asset_id,jsonb_build_object(
    'tags',COALESCE((SELECT jsonb_agg(tag_id ORDER BY tag_id) FROM version_tags WHERE version_id=v.id),'[]'),
    'categories',COALESCE((SELECT jsonb_agg(category_id ORDER BY category_id) FROM version_categories WHERE version_id=v.id),'[]'),
    'ratings',COALESCE((SELECT jsonb_agg(to_jsonb(r)-'id'-'asset_id'-'content_version_id'-'created_at'-'updated_at' ORDER BY source_platform) FROM media_ratings r WHERE content_version_id=v.id),'[]'),
    'reviews',COALESCE((SELECT jsonb_agg(to_jsonb(r)-'id'-'asset_id'-'content_version_id'-'created_at' ORDER BY source_platform,author,content) FROM media_reviews r WHERE content_version_id=v.id),'[]'),
    'characters',COALESCE((SELECT jsonb_agg(to_jsonb(c)-'id'-'asset_id'-'content_version_id'-'created_at' ORDER BY character_name,character_type) FROM asset_characters c WHERE content_version_id=v.id),'[]')
) AS values FROM asset_content_versions v;
DO $$
BEGIN
    IF EXISTS (
        SELECT asset_id FROM asset_content_versions
        GROUP BY asset_id HAVING count(DISTINCT jsonb_build_array(title_override,summary_override,original_title,tagline,publish_year,authors,subtitle,series_name,series_number,total_books,rating,extra_data,contributors,external_identifiers,cover_attachment_id,locked_fields,publisher,language,translator,isbn,published_date,pages,completion_status))>1
    ) THEN
        RAISE EXCEPTION '旧作品内有不同版本资料；请在隔离副本中确认归属，迁移未改变资料或文件';
    END IF;
    IF EXISTS(SELECT asset_id FROM legacy_body_metadata_relations GROUP BY asset_id HAVING count(DISTINCT values)>1) THEN
        RAISE EXCEPTION '旧作品内有不同来源资料或分类；请先确认归属，迁移未改变资料或文件';
    END IF;
END $$;

CREATE TABLE book_work_metadata (
    asset_id uuid PRIMARY KEY REFERENCES assets(id) ON DELETE CASCADE,
    row_version bigint NOT NULL DEFAULT 0,
    title text,
    summary text,
    original_title text,
    tagline text,
    publish_year integer,
    authors jsonb NOT NULL DEFAULT '[]'::jsonb,
    subtitle text,
    series_name text,
    series_number numeric,
    total_books integer,
    rating numeric,
    extra_data jsonb NOT NULL DEFAULT '{}'::jsonb,
    contributors jsonb NOT NULL DEFAULT '[]'::jsonb,
    external_identifiers jsonb NOT NULL DEFAULT '[]'::jsonb,
    cover_attachment_id uuid,
    locked_fields jsonb NOT NULL DEFAULT '[]'::jsonb,
    publisher text,
    language text,
    translator text,
    isbn text,
    published_date text,
    pages integer,
    completion_status text
);
ALTER TABLE book_work_metadata ADD CONSTRAINT ck_work_metadata_json_shapes CHECK (
    jsonb_typeof(authors)='array' AND jsonb_typeof(extra_data)='object'
    AND jsonb_typeof(contributors)='array' AND jsonb_typeof(external_identifiers)='array'
    AND jsonb_typeof(locked_fields)='array'
);
ALTER TABLE book_work_metadata ADD CONSTRAINT fk_book_metadata_cover
    FOREIGN KEY(cover_attachment_id,asset_id) REFERENCES asset_attachments(id,asset_id)
    DEFERRABLE INITIALLY DEFERRED;
CREATE INDEX ix_book_work_isbn ON book_work_metadata(isbn) WHERE isbn IS NOT NULL;
CREATE TABLE book_work_tags (
    asset_id uuid NOT NULL REFERENCES book_work_metadata(asset_id) ON DELETE CASCADE,
    tag_id uuid NOT NULL REFERENCES tags(id), PRIMARY KEY(asset_id,tag_id)
);
CREATE TABLE book_work_categories (
    asset_id uuid NOT NULL REFERENCES book_work_metadata(asset_id) ON DELETE CASCADE,
    category_id uuid NOT NULL REFERENCES categories(id), PRIMARY KEY(asset_id,category_id)
);
CREATE INDEX ix_book_work_tag ON book_work_tags(tag_id);
CREATE INDEX ix_book_work_category ON book_work_categories(category_id);

INSERT INTO book_work_metadata(asset_id,title,summary,original_title,tagline,publish_year,authors,subtitle,series_name,series_number,total_books,rating,extra_data,contributors,external_identifiers,cover_attachment_id,locked_fields,publisher,language,translator,isbn,published_date,pages,completion_status)
SELECT a.id,CASE WHEN v.id IS NULL THEN a.title ELSE v.title_override END,
    CASE WHEN v.id IS NULL THEN a.summary ELSE v.summary_override END,
    CASE WHEN v.id IS NULL THEN a.original_title ELSE v.original_title END,
    CASE WHEN v.id IS NULL THEN a.tagline ELSE v.tagline END,
    CASE WHEN v.id IS NULL THEN a.publish_year ELSE v.publish_year END,
    CASE WHEN v.id IS NULL THEN COALESCE((SELECT jsonb_agg(c.name ORDER BY c.name) FROM asset_creators ac JOIN creators c ON c.id=ac.creator_id WHERE ac.asset_id=a.id AND ac.role='AUTHOR'),'[]'::jsonb) ELSE v.authors END,
    CASE WHEN v.id IS NULL THEN b.subtitle ELSE v.subtitle END,
    CASE WHEN v.id IS NULL THEN b.series_name ELSE v.series_name END,
    CASE WHEN v.id IS NULL THEN b.series_number ELSE v.series_number END,
    CASE WHEN v.id IS NULL THEN b.total_books ELSE v.total_books END,
    CASE WHEN v.id IS NULL THEN b.rating ELSE v.rating END,
    CASE WHEN v.id IS NULL THEN COALESCE(b.extra_data,'{}'::jsonb) ELSE v.extra_data END,
    CASE WHEN v.id IS NULL THEN COALESCE((SELECT jsonb_agg(jsonb_build_object('name',c.name,'role',ac.role) ORDER BY ac.role,c.name) FROM asset_creators ac JOIN creators c ON c.id=ac.creator_id WHERE ac.asset_id=a.id AND ac.role NOT IN ('AUTHOR','TRANSLATOR')),'[]'::jsonb) ELSE v.contributors END,
    CASE WHEN v.id IS NULL THEN COALESCE((SELECT jsonb_agg(jsonb_build_object('source',e.source,'identifier',e.identifier,'url',e.url,'metadata','{}'::jsonb) ORDER BY e.source,e.identifier) FROM external_ids e WHERE e.asset_id=a.id AND lower(e.source) NOT IN ('isbn','isbn10','isbn13')),'[]'::jsonb) ELSE v.external_identifiers END,
    CASE WHEN v.id IS NULL THEN (SELECT p.id FROM asset_attachments p WHERE p.asset_id=a.id AND p.attachment_role='COVER' AND NOT EXISTS(SELECT 1 FROM task_image_staging s WHERE s.attachment_id=p.id) ORDER BY p.is_primary DESC,p.id LIMIT 1) ELSE v.cover_attachment_id END,
    CASE WHEN v.id IS NULL THEN COALESCE(a.locked_fields,'[]'::jsonb) ELSE v.locked_fields END,
    CASE WHEN v.id IS NULL THEN b.publisher ELSE v.publisher END,
    CASE WHEN v.id IS NULL THEN b.language ELSE v.language END,
    CASE WHEN v.id IS NULL THEN b.extra_data->>'translator' ELSE v.translator END,
    CASE WHEN v.id IS NULL THEN b.extra_data->>'isbn' ELSE v.isbn END,
    CASE WHEN v.id IS NULL THEN b.published_date::text ELSE v.published_date END,
    CASE WHEN v.id IS NULL THEN b.pages ELSE v.pages END,
    CASE WHEN v.id IS NULL THEN b.completion_status ELSE v.completion_status END
FROM assets a LEFT JOIN book_details b ON b.asset_id=a.id
LEFT JOIN LATERAL (
    SELECT cv.* FROM asset_content_versions cv WHERE cv.asset_id=a.id
    ORDER BY (cv.id=a.selected_content_version_id) DESC,cv.created_at,cv.id LIMIT 1
) v ON true WHERE a.media_type='BOOK';

INSERT INTO book_work_tags
SELECT a.id,t.tag_id FROM assets a JOIN selected_body_for_metadata v ON v.asset_id=a.id
JOIN version_tags t ON t.version_id=v.id
UNION
SELECT a.id,t.tag_id FROM assets a JOIN asset_tags t ON t.asset_id=a.id
WHERE a.media_type='BOOK' AND NOT EXISTS(SELECT 1 FROM asset_content_versions v WHERE v.asset_id=a.id);
INSERT INTO book_work_categories
SELECT a.id,c.category_id FROM assets a JOIN selected_body_for_metadata v ON v.asset_id=a.id
JOIN version_categories c ON c.version_id=v.id
UNION
SELECT a.id,c.category_id FROM assets a JOIN asset_categories c ON c.asset_id=a.id
WHERE a.media_type='BOOK' AND NOT EXISTS(SELECT 1 FROM asset_content_versions v WHERE v.asset_id=a.id);

-- Small metadata migration evidence only; no duplicate body bytes or filesystem changes.
CREATE TABLE book_metadata_migration_evidence (
    body_id uuid PRIMARY KEY,asset_id uuid NOT NULL,
    metadata jsonb NOT NULL, migrated_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY(body_id,asset_id) REFERENCES asset_content_versions(id,asset_id) ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED
);
INSERT INTO book_metadata_migration_evidence(body_id,asset_id,metadata)
SELECT id,asset_id,jsonb_build_object('title_override',title_override,'summary_override',summary_override,'original_title',original_title,'tagline',tagline,'publish_year',publish_year,'authors',authors,'subtitle',subtitle,'series_name',series_name,'series_number',series_number,'total_books',total_books,'rating',rating,'extra_data',extra_data,'contributors',contributors,'external_identifiers',external_identifiers,'cover_attachment_id',cover_attachment_id,'locked_fields',locked_fields,'publisher',publisher,'language',language,'translator',translator,'isbn',isbn,'published_date',published_date,'pages',pages,'completion_status',completion_status)
FROM asset_content_versions;
UPDATE book_metadata_migration_evidence e SET metadata=e.metadata || r.values
FROM legacy_body_metadata_relations r WHERE r.id=e.body_id;

-- Promote one identical source set to work scope; archive original values above.
-- Retain user-written work reviews. No files are read, copied or deleted by this migration.
DELETE FROM media_ratings r USING selected_body_for_metadata s WHERE r.asset_id=s.asset_id AND r.content_version_id IS NULL;
DELETE FROM media_reviews r USING selected_body_for_metadata s WHERE r.asset_id=s.asset_id AND r.content_version_id IS NULL AND r.user_id IS NULL;
DELETE FROM asset_characters c USING selected_body_for_metadata s WHERE c.asset_id=s.asset_id AND c.content_version_id IS NULL;
DELETE FROM media_ratings r USING selected_body_for_metadata s WHERE r.asset_id=s.asset_id AND r.content_version_id IS NOT NULL AND r.content_version_id<>s.id;
DELETE FROM media_reviews r USING selected_body_for_metadata s WHERE r.asset_id=s.asset_id AND r.content_version_id IS NOT NULL AND r.content_version_id<>s.id;
DELETE FROM media_reviews r WHERE r.content_version_id IS NOT NULL AND r.user_id IS NOT NULL
    AND EXISTS(SELECT 1 FROM media_reviews common WHERE common.asset_id=r.asset_id AND common.content_version_id IS NULL AND common.user_id=r.user_id);
DELETE FROM asset_characters c USING selected_body_for_metadata s WHERE c.asset_id=s.asset_id AND c.content_version_id IS NOT NULL AND c.content_version_id<>s.id;
UPDATE media_ratings SET content_version_id=NULL WHERE content_version_id IS NOT NULL;
UPDATE media_reviews SET content_version_id=NULL WHERE content_version_id IS NOT NULL;
UPDATE asset_characters SET content_version_id=NULL WHERE content_version_id IS NOT NULL;
ALTER TABLE media_ratings ADD CONSTRAINT ck_rating_work_scope CHECK(content_version_id IS NULL);
ALTER TABLE media_reviews ADD CONSTRAINT ck_review_work_scope CHECK(content_version_id IS NULL);
ALTER TABLE asset_characters ADD CONSTRAINT ck_character_work_scope CHECK(content_version_id IS NULL);

UPDATE assets a SET selected_content_version_id=s.id FROM selected_body_for_metadata s
WHERE a.id=s.asset_id AND a.selected_content_version_id IS NULL;

ALTER TABLE asset_content_versions ADD CONSTRAINT fk_body_work_metadata
    FOREIGN KEY(asset_id) REFERENCES book_work_metadata(asset_id) DEFERRABLE INITIALLY DEFERRED;
DROP TABLE version_tags;
DROP TABLE version_categories;
ALTER TABLE asset_content_versions
    DROP COLUMN title_override,
    DROP COLUMN summary_override,
    DROP COLUMN original_title,
    DROP COLUMN tagline,
    DROP COLUMN publish_year,
    DROP COLUMN authors,
    DROP COLUMN subtitle,
    DROP COLUMN series_name,
    DROP COLUMN series_number,
    DROP COLUMN total_books,
    DROP COLUMN rating,
    DROP COLUMN extra_data,
    DROP COLUMN contributors,
    DROP COLUMN external_identifiers,
    DROP COLUMN cover_attachment_id,
    DROP COLUMN locked_fields,
    DROP COLUMN publisher,
    DROP COLUMN language,
    DROP COLUMN translator,
    DROP COLUMN isbn,
    DROP COLUMN published_date,
    DROP COLUMN pages,
    DROP COLUMN completion_status;
