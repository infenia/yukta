-- Delegation modes use the names of the input tiers: ALL is UNANIMOUS and ANY is FIRST.
UPDATE supervisor
SET delegation = replace(replace(delegation::text,
        '"mode": "ALL"', '"mode": "UNANIMOUS"'), '"mode": "ANY"', '"mode": "FIRST"')::jsonb
WHERE delegation::text LIKE '%"mode": "A%';

UPDATE supervisor_version
SET body = jsonb_set(body, '{delegation}', replace(replace((body -> 'delegation')::text,
        '"mode": "ALL"', '"mode": "UNANIMOUS"'), '"mode": "ANY"', '"mode": "FIRST"')::jsonb)
WHERE (body -> 'delegation')::text LIKE '%"mode": "A%';
