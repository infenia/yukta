-- The global scope is gone: it owned nothing, so a supervisor assigned to it could only watch.
DO $$
DECLARE
  dropped text;
BEGIN
  WITH gone AS (
    DELETE FROM supervisor_attachment WHERE scope = 'global' RETURNING supervisor_id
  )
  SELECT string_agg(DISTINCT supervisor_id, ', ') INTO dropped FROM gone;
  IF dropped IS NOT NULL THEN
    RAISE WARNING 'Removed the global assignments of supervisors: %. Assign them to a session or a workflow.', dropped;
  END IF;
END $$;
