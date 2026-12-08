-- JSON configurations need the same identity/transaction protection as an attachment FK.
-- Only the three established background configuration keys participate; unrelated text does not.
CREATE FUNCTION pin_cover_background_configuration() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    reference jsonb;
    resource_id uuid;
BEGIN
    FOR reference IN
        SELECT DISTINCT value FROM (
            SELECT jsonb_path_query(to_jsonb(NEW), '$.**.backgroundId') AS value
            UNION ALL SELECT jsonb_path_query(to_jsonb(NEW), '$.**.coverBackgroundId')
            UNION ALL SELECT jsonb_path_query(to_jsonb(NEW), '$.**.conversionCoverBackgroundId')
        ) refs ORDER BY value
    LOOP
        IF reference='null'::jsonb OR reference='""'::jsonb THEN CONTINUE; END IF;
        IF jsonb_typeof(reference)<>'string' THEN
            RAISE EXCEPTION '封面背景资源引用不合法' USING ERRCODE='23514';
        END IF;
        BEGIN
            resource_id := (reference #>> '{}')::uuid;
        EXCEPTION WHEN invalid_text_representation THEN
            RAISE EXCEPTION '封面背景资源引用不合法' USING ERRCODE='23514';
        END;
        IF reference #>> '{}' <> resource_id::text THEN
            RAISE EXCEPTION '封面背景资源引用格式不合法' USING ERRCODE='23514';
        END IF;
        PERFORM id FROM cover_background_resources WHERE id=resource_id FOR SHARE;
        IF NOT FOUND THEN
            RAISE EXCEPTION '封面背景资源不存在，请重新选择背景' USING ERRCODE='23503';
        END IF;
    END LOOP;
    RETURN NEW;
END;
$$;

CREATE TRIGGER pin_setting_cover_background BEFORE INSERT OR UPDATE OF setting_value ON app_settings
    FOR EACH ROW EXECUTE FUNCTION pin_cover_background_configuration();
CREATE TRIGGER pin_template_cover_background BEFORE INSERT OR UPDATE OF graph_definition ON templates
    FOR EACH ROW EXECUTE FUNCTION pin_cover_background_configuration();
CREATE TRIGGER pin_job_cover_background BEFORE INSERT OR UPDATE OF graph_definition,job_configs ON pipeline_jobs
    FOR EACH ROW EXECUTE FUNCTION pin_cover_background_configuration();
CREATE TRIGGER pin_run_cover_background BEFORE INSERT OR UPDATE OF graph_definition_snapshot,compiled_plan_snapshot,job_configs_snapshot ON pipeline_runs
    FOR EACH ROW EXECUTE FUNCTION pin_cover_background_configuration();
