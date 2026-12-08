-- New persisted JSON participates in the same reference/write-lock contract as existing payloads.
CREATE TRIGGER pin_managed_secret_references BEFORE INSERT OR UPDATE OF profile ON author_source_profiles
FOR EACH ROW EXECUTE FUNCTION pin_managed_secret_json_references();

-- V76 added a persisted warning snapshot after the previous all-column guard refresh.
CREATE TRIGGER pin_managed_secret_references BEFORE INSERT OR UPDATE OF outcome ON pipeline_task_warning_acknowledgements
FOR EACH ROW EXECUTE FUNCTION pin_managed_secret_json_references();
