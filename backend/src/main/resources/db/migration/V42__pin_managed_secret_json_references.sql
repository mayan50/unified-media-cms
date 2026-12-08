-- This is a write-time identity lock, not a replacement for secret shape/provider auditing.
CREATE FUNCTION pin_managed_secret_json_references() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    reference text;
    secret_id uuid;
BEGIN
    FOR reference IN
        SELECT DISTINCT value #>> '{}' FROM jsonb_path_query(to_jsonb(NEW), '$.**."$secretRef"') value
        WHERE jsonb_typeof(value)='string' ORDER BY 1
    LOOP
        IF reference !~ '^managed:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN CONTINUE; END IF;
        secret_id := substring(reference FROM 9)::uuid;
        PERFORM id FROM managed_secrets WHERE id=secret_id FOR SHARE;
        IF NOT FOUND THEN
            RAISE EXCEPTION '引用的托管密钥不存在' USING ERRCODE='23503';
        END IF;
    END LOOP;
    RETURN NEW;
END;
$$;

DO $$
DECLARE target record;
BEGIN
    FOR target IN
        SELECT c.table_schema,c.table_name,string_agg(format('%I',c.column_name),',' ORDER BY c.column_name) AS columns
        FROM information_schema.columns c JOIN information_schema.tables t
          ON t.table_schema=c.table_schema AND t.table_name=c.table_name
        WHERE c.table_schema=current_schema() AND c.data_type IN ('json','jsonb') AND t.table_type='BASE TABLE'
        GROUP BY c.table_schema,c.table_name
    LOOP
        EXECUTE format('CREATE TRIGGER pin_managed_secret_references BEFORE INSERT OR UPDATE OF %s ON %I.%I FOR EACH ROW EXECUTE FUNCTION pin_managed_secret_json_references()',
            target.columns,target.table_schema,target.table_name);
    END LOOP;
END;
$$;
