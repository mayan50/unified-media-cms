-- Short-lived, server-issued choices. Submitted runs retain their own immutable snapshot.
CREATE TABLE organizer_metadata_choices (
 id uuid PRIMARY KEY,
 storage_node_id uuid NOT NULL,
 source_path text NOT NULL,
 media_type varchar(32) NOT NULL,
 metadata jsonb NOT NULL,
 expires_at timestamptz NOT NULL
);
CREATE INDEX organizer_metadata_choices_expiry ON organizer_metadata_choices(expires_at);
