-- Read-side counterpart of RunResumeHandover.awaitsResume and ResumeCredential.holds.
-- The stored execution status remains authoritative for dispatch and cancellation.
CREATE FUNCTION cms_task_resume_queued(task_status text, credential jsonb, outcome jsonb)
RETURNS boolean
LANGUAGE sql IMMUTABLE PARALLEL SAFE
AS $$
    SELECT COALESCE(credential->>'id' ~ '[^[:space:]]', false)
        AND CASE task_status
            WHEN 'PENDING_ARBITRATION' THEN
                COALESCE(credential->>'waitingKind', '') = COALESCE(outcome #>> '{waiting,kind}', '')
            WHEN 'FAILED' THEN COALESCE(credential->>'waitingKind' = 'FAILED_RETRY', false)
            ELSE false
        END
$$;
