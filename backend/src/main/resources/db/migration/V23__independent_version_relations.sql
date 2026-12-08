CREATE TABLE version_tags (
    version_id uuid NOT NULL REFERENCES asset_content_versions(id) ON DELETE CASCADE,
    tag_id uuid NOT NULL REFERENCES tags(id),
    PRIMARY KEY(version_id, tag_id)
);
CREATE INDEX ix_version_tags_tag ON version_tags(tag_id);
CREATE TABLE version_categories (
    version_id uuid NOT NULL REFERENCES asset_content_versions(id) ON DELETE CASCADE,
    category_id uuid NOT NULL REFERENCES categories(id),
    PRIMARY KEY(version_id, category_id)
);
CREATE INDEX ix_version_categories_category ON version_categories(category_id);
ALTER TABLE asset_content_versions
    ADD COLUMN contributors jsonb NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN external_identifiers jsonb NOT NULL DEFAULT '[]'::jsonb,
    ADD CONSTRAINT ck_version_contributors_array CHECK (jsonb_typeof(contributors)='array'),
    ADD CONSTRAINT ck_version_identifiers_array CHECK (jsonb_typeof(external_identifiers)='array');

INSERT INTO version_tags SELECT v.id,t.tag_id FROM asset_content_versions v JOIN asset_tags t ON t.asset_id=v.asset_id;
INSERT INTO version_categories SELECT v.id,c.category_id FROM asset_content_versions v JOIN asset_categories c ON c.asset_id=v.asset_id;
UPDATE asset_content_versions v SET
    contributors=COALESCE((SELECT jsonb_agg(jsonb_build_object('name',c.name,'role',ac.role) ORDER BY ac.role,c.name)
        FROM asset_creators ac JOIN creators c ON c.id=ac.creator_id WHERE ac.asset_id=v.asset_id AND ac.role NOT IN ('AUTHOR','TRANSLATOR')), '[]'::jsonb),
    external_identifiers=COALESCE((SELECT jsonb_agg(jsonb_build_object('source',e.source,'identifier',e.identifier,'url',e.url,'metadata',COALESCE(e.metadata,'{}'::jsonb)) ORDER BY e.source,e.identifier)
        FROM external_ids e WHERE e.asset_id=v.asset_id AND lower(e.source) NOT IN ('isbn','isbn10','isbn13')), '[]'::jsonb);
