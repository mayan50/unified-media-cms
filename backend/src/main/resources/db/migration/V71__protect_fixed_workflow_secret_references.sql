-- Fixed plans and checkpoints can retain credential references. Include every
-- current JSON column in the same transaction-lock protection used by reclamation.
-- This changes guards only, never the stored records or secret values.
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
        EXECUTE format('DROP TRIGGER IF EXISTS pin_managed_secret_references ON %I.%I',target.table_schema,target.table_name);
        EXECUTE format('CREATE TRIGGER pin_managed_secret_references BEFORE INSERT OR UPDATE OF %s ON %I.%I FOR EACH ROW EXECUTE FUNCTION pin_managed_secret_json_references()',
            target.columns,target.table_schema,target.table_name);
    END LOOP;
END;
$$;
