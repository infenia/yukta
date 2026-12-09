-- Run statuses: SUCCESS is SUCCEEDED, FAILURE is FAILED, and STOPPED is part of CANCELLED. The
-- server still reads the old names in the execution log and in rules.
CREATE FUNCTION pg_temp.renamed(old TEXT) RETURNS TEXT LANGUAGE sql IMMUTABLE AS $$
  SELECT CASE old WHEN 'SUCCESS' THEN 'SUCCEEDED' WHEN 'FAILURE' THEN 'FAILED'
                  WHEN 'STOPPED' THEN 'CANCELLED' ELSE old END
$$;

-- the status of the other entries is an id, a key or a command
UPDATE execution_log
SET event = event
    || jsonb_build_object('status', pg_temp.renamed(event ->> 'status'))
    || jsonb_build_object('nodeStatuses', (
        SELECT coalesce(jsonb_object_agg(key, pg_temp.renamed(value)), '{}')
        FROM jsonb_each_text(coalesce(nullif(event -> 'nodeStatuses', 'null'), '{}'))))
WHERE type IN ('NODE_FINISHED', 'RUN_FINISHED', 'RUN_ABORTED');

UPDATE activity
SET envelope = jsonb_set(envelope, '{event,status}', to_jsonb(pg_temp.renamed(envelope #>> '{event,status}')))
WHERE type IN ('NodeStatusChanged', 'WorkflowStatusChanged')
  AND envelope #>> '{event,status}' IN ('SUCCESS', 'FAILURE', 'STOPPED');

-- the "when" of a rule; a status inside an "if" expression is text and stays
UPDATE supervisor
SET settings = replace(replace(replace(settings::text,
        '"status": "SUCCESS"', '"status": "SUCCEEDED"'), '"status": "FAILURE"', '"status": "FAILED"'),
        '"status": "STOPPED"', '"status": "CANCELLED"')::jsonb
WHERE type = 'rules';

UPDATE supervisor_version
SET body = jsonb_set(body, '{settings}', replace(replace(replace((body -> 'settings')::text,
        '"status": "SUCCESS"', '"status": "SUCCEEDED"'), '"status": "FAILURE"', '"status": "FAILED"'),
        '"status": "STOPPED"', '"status": "CANCELLED"')::jsonb)
WHERE body ->> 'type' = 'rules' AND body ? 'settings';
