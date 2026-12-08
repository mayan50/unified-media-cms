-- Backgrounds are formal resources, not task/cache files or user input paths.
CREATE TABLE cover_background_resources (
    id uuid PRIMARY KEY,
    storage_node_id uuid NOT NULL REFERENCES storage_nodes(id),
    resource_root text NOT NULL,
    resource_address text NOT NULL,
    display_name text NOT NULL CHECK (length(display_name) BETWEEN 1 AND 1024),
    content_hash varchar(64) NOT NULL CHECK (content_hash ~ '^[0-9a-f]{64}$'),
    stored_bytes bigint NOT NULL CHECK (stored_bytes BETWEEN 1 AND 12582912),
    source_width integer NOT NULL CHECK (source_width BETWEEN 1 AND 16000),
    source_height integer NOT NULL CHECK (source_height BETWEEN 1 AND 16000),
    created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (source_width::bigint * source_height <= 24000000),
    UNIQUE (storage_node_id, resource_address)
);
