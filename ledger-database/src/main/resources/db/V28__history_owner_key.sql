-- SPDX-License-Identifier: AGPL-3.0-or-later

-- history.owner_key is the id of the entity that a composite history row belongs to, written by the application from the command
-- (never read from the key): the issue of a case, task, spec or relation row and of the deliverable of an issue, the spec of a
-- spec_task row, the criterion of a criterion_link row, and the spec, task or issue that a deliverable row is about. A row of an
-- entity itself (ISSUE, SPEC, TASK, CRITERION) has none: its entity_id is the id. The id of a spec, task or criterion is free text
-- (it may hold | and @), so without the column the owner of a row is the longest id that is a prefix of its key, found by
-- comparing the key with every id of the project; with the column the history list reads owner_key IN (the ids of the project).
-- NULL means that the owner is not stored: the rows written before this schema, or copied in by the import of an older ledger, whose
-- owner the statements below cannot tell for sure. The list reads those rows by the rule of the key as before. That import runs the
-- fill statements below on the history it has copied (HistoryOwnerKeyFill reads them from this file), so an imported database has
-- the owners that a migrated one has. HistoryOwnerKeyFill takes every statement of the file that has the guard owner_key IS NULL,
-- so keep each fill statement a statement that fills only the rows without an owner, and keep the other statements free of it.
--
-- The statements below fill an existing row only when its owner is certain: the issue id has a fixed syntax without | or @, and
-- a spec_task or criterion_link row is filled only when exactly one id of the spec or criterion table is followed by | and by the
-- id of an existing task, issue or spec (the links, deliverables and entities are never deleted, so the owner of a row is one of them),
-- and a deliverable row only when every deliverable that has the key belongs to one target. A row for which two readings are
-- possible stays NULL.
ALTER TABLE history ADD COLUMN owner_key VARCHAR(300);

UPDATE history SET owner_key = (SELECT i.id FROM issue i WHERE i.id = CASE
    WHEN POSITION('|' IN history.entity_id) > 1 THEN SUBSTRING(history.entity_id FROM 1 FOR POSITION('|' IN history.entity_id) - 1)
    ELSE NULL END)
  WHERE entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_SPEC', 'ISSUE_RELATION') AND owner_key IS NULL;

UPDATE history SET owner_key = (SELECT i.id FROM issue i WHERE i.id = CASE
    WHEN POSITION('@' IN SUBSTRING(history.entity_id FROM 7)) > 1
      THEN SUBSTRING(history.entity_id FROM 7 FOR POSITION('@' IN SUBSTRING(history.entity_id FROM 7)) - 1)
    ELSE NULL END)
  WHERE entity = 'DELIVERABLE' AND owner_key IS NULL AND SUBSTRING(entity_id FROM 1 FOR 6) = 'issue:';

UPDATE history SET owner_key = (SELECT i.id FROM issue i WHERE i.id = CASE
    WHEN POSITION('@' IN history.entity_id) > 1 THEN SUBSTRING(history.entity_id FROM 1 FOR POSITION('@' IN history.entity_id) - 1)
    ELSE NULL END)
  WHERE entity = 'DELIVERABLE' AND owner_key IS NULL AND SUBSTRING(entity_id FROM 1 FOR 6) <> 'issue:'
    AND SUBSTRING(entity_id FROM 1 FOR 5) <> 'spec:' AND SUBSTRING(entity_id FROM 1 FOR 5) <> 'task:';

UPDATE history SET owner_key = (SELECT MAX(s.id) FROM spec s
    WHERE SUBSTRING(history.entity_id FROM 1 FOR CHAR_LENGTH(s.id)) = s.id
      AND SUBSTRING(history.entity_id FROM CHAR_LENGTH(s.id) + 1 FOR 1) = '|'
      AND EXISTS (SELECT 1 FROM task t WHERE t.id = SUBSTRING(history.entity_id FROM CHAR_LENGTH(s.id) + 2))
    HAVING COUNT(*) = 1)
  WHERE entity = 'SPEC_TASK' AND owner_key IS NULL;

UPDATE history SET owner_key = (SELECT MAX(c.id) FROM milestone_criterion c
    WHERE SUBSTRING(history.entity_id FROM 1 FOR CHAR_LENGTH(c.id)) = c.id
      AND SUBSTRING(history.entity_id FROM CHAR_LENGTH(c.id) + 1 FOR 1) = '|'
      AND (EXISTS (SELECT 1 FROM task t WHERE t.id = SUBSTRING(history.entity_id FROM CHAR_LENGTH(c.id) + 2))
        OR EXISTS (SELECT 1 FROM issue i WHERE i.id = SUBSTRING(history.entity_id FROM CHAR_LENGTH(c.id) + 2))
        OR EXISTS (SELECT 1 FROM spec p WHERE p.id = SUBSTRING(history.entity_id FROM CHAR_LENGTH(c.id) + 2)))
    HAVING COUNT(*) = 1)
  WHERE entity = 'CRITERION_LINK' AND owner_key IS NULL;

-- A deliverable key is <token>:<target id>@<kind>:<reference>; a key longer than the column keeps its first 235 characters, #, and
-- the digest of the reference, so the key of a deliverable is compared whole, or by its first 235 characters when it ends in #.
UPDATE history SET owner_key = (SELECT MIN(d.target_id) FROM deliverable d
    WHERE d.target_entity = 'SPEC'
      AND SUBSTRING(history.entity_id FROM 1 FOR 5 + CHAR_LENGTH(d.target_id)) = 'spec:' || d.target_id
      AND SUBSTRING(history.entity_id FROM 6 + CHAR_LENGTH(d.target_id) FOR 1) = '@'
      AND (history.entity_id = 'spec:' || d.target_id || '@' || d.kind || ':' || d.deliverable_ref
        OR (CHAR_LENGTH('spec:' || d.target_id || '@' || d.kind || ':' || d.deliverable_ref) > 300
          AND CHAR_LENGTH(history.entity_id) = 300 AND SUBSTRING(history.entity_id FROM 236 FOR 1) = '#'
          AND SUBSTRING(history.entity_id FROM 1 FOR 235)
            = SUBSTRING('spec:' || d.target_id || '@' || d.kind || ':' || d.deliverable_ref FROM 1 FOR 235)))
    HAVING MIN(d.target_id) = MAX(d.target_id))
  WHERE entity = 'DELIVERABLE' AND owner_key IS NULL AND SUBSTRING(entity_id FROM 1 FOR 5) = 'spec:';

UPDATE history SET owner_key = (SELECT MIN(d.target_id) FROM deliverable d
    WHERE d.target_entity = 'TASK'
      AND SUBSTRING(history.entity_id FROM 1 FOR 5 + CHAR_LENGTH(d.target_id)) = 'task:' || d.target_id
      AND SUBSTRING(history.entity_id FROM 6 + CHAR_LENGTH(d.target_id) FOR 1) = '@'
      AND (history.entity_id = 'task:' || d.target_id || '@' || d.kind || ':' || d.deliverable_ref
        OR (CHAR_LENGTH('task:' || d.target_id || '@' || d.kind || ':' || d.deliverable_ref) > 300
          AND CHAR_LENGTH(history.entity_id) = 300 AND SUBSTRING(history.entity_id FROM 236 FOR 1) = '#'
          AND SUBSTRING(history.entity_id FROM 1 FOR 235)
            = SUBSTRING('task:' || d.target_id || '@' || d.kind || ':' || d.deliverable_ref FROM 1 FOR 235)))
    HAVING MIN(d.target_id) = MAX(d.target_id))
  WHERE entity = 'DELIVERABLE' AND owner_key IS NULL AND SUBSTRING(entity_id FROM 1 FOR 5) = 'task:';

CREATE INDEX ix_history_owner ON history (entity, owner_key, id);
