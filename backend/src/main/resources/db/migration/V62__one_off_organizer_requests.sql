-- One-off requests are separate from automatic observation/baseline state.
-- They survive restarts without enabling the rule or moving its schedule.
ALTER TABLE organizer_directory_watches
 ADD COLUMN manual_due_at timestamptz,
 ADD COLUMN manual_error text;
CREATE TABLE organizer_manual_inputs (
 watch_id uuid NOT NULL REFERENCES organizer_directory_watches(id) ON DELETE CASCADE,
 path_hash varchar(64) NOT NULL,
 path text NOT NULL,
 size_bytes bigint NOT NULL,
 modified_millis bigint NOT NULL,
 observed_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY(watch_id,path_hash)
);
