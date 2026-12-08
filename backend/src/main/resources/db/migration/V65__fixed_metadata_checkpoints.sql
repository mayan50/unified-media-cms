-- Private recovery payloads, not presentation summaries or node execution state.
CREATE TABLE organizer_metadata_checkpoints (
    task_id uuid NOT NULL REFERENCES pipeline_tasks(id) ON DELETE CASCADE,
    input_hash varchar(64) NOT NULL,
    configuration_hash varchar(64) NOT NULL,
    key_version integer NOT NULL,
    nonce bytea NOT NULL,
    ciphertext bytea NOT NULL,
    PRIMARY KEY (task_id, input_hash, configuration_hash)
);
