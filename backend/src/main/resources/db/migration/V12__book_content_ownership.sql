-- Only new, explicitly owned content is registered. No guessed legacy backfill.
ALTER TABLE storage_nodes ADD COLUMN system_usage varchar(64);
CREATE UNIQUE INDEX ux_storage_system_usage ON storage_nodes(system_usage) WHERE system_usage IS NOT NULL;
ALTER TABLE trash_files ADD COLUMN expected_content_hash varchar(64);
ALTER TABLE asset_files ADD COLUMN content_version_id uuid;
ALTER TABLE asset_files ADD COLUMN publication_purpose varchar(32);
ALTER TABLE asset_files ADD CONSTRAINT ux_asset_file_owner UNIQUE(id, asset_id);
ALTER TABLE asset_attachments ADD CONSTRAINT ux_attachment_owner UNIQUE(id, asset_id);
CREATE TABLE asset_content_versions (
    id uuid PRIMARY KEY,
    asset_id uuid NOT NULL REFERENCES assets(id),
    row_version bigint NOT NULL DEFAULT 0,
    created_at timestamp NOT NULL,
    updated_at timestamp,
    document_file_id uuid NOT NULL,
    content_hash varchar(64) NOT NULL CHECK(content_hash ~ '^[0-9a-f]{64}$'),
    logical_name text NOT NULL,
    source_format varchar(50) NOT NULL,
    charset_name varchar(100) NOT NULL,
    line_count integer NOT NULL CHECK(line_count > 0),
    non_whitespace_char_count integer NOT NULL CHECK(non_whitespace_char_count > 0),
    chapter_catalog jsonb NOT NULL,
    title_override text,
    summary_override text,
    cover_attachment_id uuid,
    publisher text,
    language text,
    translator text,
    isbn text,
    published_date text,
    pages integer,
    completion_status text,
    CONSTRAINT ux_content_version_owner UNIQUE(id,asset_id),
    CONSTRAINT ux_content_identity UNIQUE(asset_id,content_hash),
    CONSTRAINT fk_content_document_owner FOREIGN KEY(document_file_id,asset_id)
        REFERENCES asset_files(id,asset_id) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT fk_content_cover_owner FOREIGN KEY(cover_attachment_id,asset_id)
        REFERENCES asset_attachments(id,asset_id)
);
ALTER TABLE asset_files ADD CONSTRAINT fk_file_content_owner
    FOREIGN KEY(content_version_id,asset_id) REFERENCES asset_content_versions(id,asset_id)
    DEFERRABLE INITIALLY DEFERRED;
CREATE UNIQUE INDEX ux_current_book_document ON asset_files(content_version_id)
    WHERE publication_purpose='BOOK_DOCUMENT';
ALTER TABLE assets ADD COLUMN selected_content_version_id uuid;
ALTER TABLE assets ADD COLUMN content_selection_manual boolean NOT NULL DEFAULT false;
ALTER TABLE assets ADD CONSTRAINT fk_selected_content_owner
    FOREIGN KEY(selected_content_version_id,id) REFERENCES asset_content_versions(id,asset_id)
    DEFERRABLE INITIALLY DEFERRED;
CREATE TABLE asset_source_bindings (
    id uuid PRIMARY KEY,
    asset_id uuid NOT NULL,
    content_version_id uuid NOT NULL,
    storage_node_id uuid NOT NULL REFERENCES storage_nodes(id),
    resource_address text NOT NULL,
    resource_address_hash varchar(64) NOT NULL CHECK(resource_address_hash ~ '^[0-9a-f]{64}$'),
    raw_content_hash varchar(64) NOT NULL CHECK(raw_content_hash ~ '^[0-9a-f]{64}$'),
    created_at timestamp NOT NULL,
    FOREIGN KEY(content_version_id,asset_id) REFERENCES asset_content_versions(id,asset_id)
);
-- Full address equality remains authoritative; do not index arbitrarily long address text.
CREATE UNIQUE INDEX ux_content_source ON asset_source_bindings(content_version_id,storage_node_id,raw_content_hash,resource_address_hash);
