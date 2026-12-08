CREATE TABLE organizer_supplement_checkpoints (
    task_id uuid NOT NULL REFERENCES pipeline_tasks(id) ON DELETE CASCADE,
    input_hash varchar(64) NOT NULL,
    extension_id varchar(128) NOT NULL,
    configuration_hash varchar(64) NOT NULL,
    call_id uuid NOT NULL,
    state varchar(16) NOT NULL CHECK (state IN ('IN_FLIGHT','COMPLETED','FAILED')),
    key_version integer,
    nonce bytea,
    ciphertext bytea,
    PRIMARY KEY(task_id,input_hash,extension_id),
    CHECK ((state='COMPLETED')=(ciphertext IS NOT NULL)),
    CHECK ((ciphertext IS NULL AND nonce IS NULL AND key_version IS NULL)
        OR (ciphertext IS NOT NULL AND nonce IS NOT NULL AND key_version IS NOT NULL))
);
