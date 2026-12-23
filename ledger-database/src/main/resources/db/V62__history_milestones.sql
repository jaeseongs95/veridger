-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V62: the milestones of a history row are kept with the row, and the history has the indexes its reads need.
-- 1. history_milestone holds the milestones a record was linked to when its history row was written, each by its id and by the
--    name it had then. project_id and occurred_at are those of the history row, so the rows of a milestone in a period are read
--    from one index. A row of a record without a milestone has none.
-- 2. The history keeps its primary key and four indexes: by time (every list has a period), by entity id, by owner and by
--    attachment. The others only cost time at each write.
-- 3. The rows of earlier releases without an owner or a project get them where they are certain: from the ids that the row itself
--    recorded in its changes or in the row before the change, and from the row that a correction marks. A key that two records
--    could own and that recorded neither stays NULL, as does the row of a record that no longer exists.
--
-- After the statements of this file and in the same transaction, HistoryMilestoneFillRepository writes the milestones of the
-- existing rows: which milestones a record had at a time follows from the order of its links and unlinks, which no single
-- statement tells.
-- MigrationDataCheckRepository locks the history and the links before the first statement, so no row that is written meanwhile is
-- left out. The new table needs new grants: ledger-cli migrate --app-account applies the grant template
-- (db-templates/dml-grants.sql) after the schema files.

DROP INDEX ix_history_entity;
DROP INDEX ix_history_author;
DROP INDEX ix_history_operation_key;
DROP INDEX ix_history_entity_occ;
DROP INDEX ix_history_occurred;
DROP INDEX ix_history_owner;
DROP INDEX ix_history_owner_occ;
DROP INDEX ix_history_proj_id;
DROP INDEX ix_history_proj_occ;
DROP INDEX ix_history_entity_id;
DROP INDEX ix_history_ent_occ;
DROP INDEX ix_history_op_occ;
DROP INDEX ix_history_author_occ;

-- A deliverable names its target in the changes of its creation and in the row before each amendment, a link its ends in the row
-- before its removal. A quote inside a recorded text is escaped, so the names below are found only as names of their fields.
UPDATE history SET owner_key = (SELECT MAX(s.id) FROM spec s
    WHERE SUBSTRING(history.entity_id FROM 1 FOR 6 + CHAR_LENGTH(s.id)) = 'spec:' || s.id || '@'
      AND (POSITION('"target_id":[null,"' || s.id || '"]' IN history.changes) > 0
        OR POSITION('"target_id":"' || s.id || '"' IN history.before_data) > 0))
  WHERE entity = 'DELIVERABLE' AND owner_key IS NULL AND SUBSTRING(entity_id FROM 1 FOR 5) = 'spec:';

UPDATE history SET owner_key = (SELECT MAX(t.id) FROM task t
    WHERE SUBSTRING(history.entity_id FROM 1 FOR 6 + CHAR_LENGTH(t.id)) = 'task:' || t.id || '@'
      AND (POSITION('"target_id":[null,"' || t.id || '"]' IN history.changes) > 0
        OR POSITION('"target_id":"' || t.id || '"' IN history.before_data) > 0))
  WHERE entity = 'DELIVERABLE' AND owner_key IS NULL AND SUBSTRING(entity_id FROM 1 FOR 5) = 'task:';

UPDATE history SET owner_key = (SELECT MAX(s.id) FROM spec s
    WHERE SUBSTRING(history.entity_id FROM 1 FOR 1 + CHAR_LENGTH(s.id)) = s.id || '|'
      AND POSITION('"spec_id":"' || s.id || '"' IN history.before_data) > 0)
  WHERE entity = 'SPEC_TASK' AND owner_key IS NULL;

UPDATE history SET owner_key = (SELECT MAX(c.id) FROM milestone_criterion c
    WHERE SUBSTRING(history.entity_id FROM 1 FOR 1 + CHAR_LENGTH(c.id)) = c.id || '|'
      AND POSITION('"criterion_id":"' || c.id || '"' IN history.before_data) > 0)
  WHERE entity = 'CRITERION_LINK' AND owner_key IS NULL;

UPDATE history SET owner_key = (SELECT marked.owner_key FROM history marked WHERE marked.id = history.corrects_id)
  WHERE op = 'CORRECT' AND owner_key IS NULL
    AND entity IN ('DELIVERABLE', 'SPEC_TASK', 'CRITERION_LINK', 'ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_SPEC', 'ISSUE_RELATION');

UPDATE history SET project_id = (SELECT i.project_id FROM issue i WHERE i.id = history.entity_id)
  WHERE entity = 'ISSUE' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT s.project_id FROM spec s WHERE s.id = history.entity_id)
  WHERE entity = 'SPEC' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT t.project_id FROM task t WHERE t.id = history.entity_id)
  WHERE entity = 'TASK' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT c.project_id FROM milestone_criterion c WHERE c.id = history.entity_id)
  WHERE entity = 'CRITERION' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT a.project_id FROM adr a WHERE a.id = history.entity_id)
  WHERE entity = 'ADR' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT a.project_id FROM adr a WHERE a.id = history.owner_key)
  WHERE entity = 'ADR_LINK' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT v.project_id FROM verification v WHERE v.id = history.entity_id)
  WHERE entity = 'VERIFICATION' AND project_id IS NULL;

UPDATE history SET project_id = (SELECT i.project_id FROM issue i WHERE i.id = history.owner_key)
  WHERE project_id IS NULL
    AND (entity IN ('ISSUE_CASE', 'ISSUE_TASK', 'ISSUE_SPEC', 'ISSUE_RELATION', 'ISSUE_RULE_LINK')
      OR (entity = 'DELIVERABLE' AND SUBSTRING(entity_id FROM 1 FOR 5) NOT IN ('spec:', 'task:')));

UPDATE history SET project_id = (SELECT s.project_id FROM spec s WHERE s.id = history.owner_key)
  WHERE project_id IS NULL
    AND (entity = 'SPEC_TASK' OR (entity = 'DELIVERABLE' AND SUBSTRING(entity_id FROM 1 FOR 5) = 'spec:'));

UPDATE history SET project_id = (SELECT t.project_id FROM task t WHERE t.id = history.owner_key)
  WHERE entity = 'DELIVERABLE' AND project_id IS NULL AND SUBSTRING(entity_id FROM 1 FOR 5) = 'task:';

UPDATE history SET project_id = (SELECT c.project_id FROM milestone_criterion c WHERE c.id = history.owner_key)
  WHERE entity = 'CRITERION_LINK' AND project_id IS NULL;

CREATE INDEX ix_history_occurred ON history (occurred_at DESC, project_id);
CREATE INDEX ix_history_entity_id ON history (entity_id);
CREATE INDEX ix_history_owner ON history (owner_key);

CREATE TABLE history_milestone (
  history_id     BIGINT       NOT NULL,
  milestone_id   VARCHAR(200) NOT NULL,
  project_id     VARCHAR(64)  NOT NULL,
  milestone_name VARCHAR(120) NOT NULL,
  occurred_at    TIMESTAMP    NOT NULL,
  CONSTRAINT pk_history_milestone PRIMARY KEY (history_id, milestone_id),
  CONSTRAINT fk_hms_history FOREIGN KEY (history_id) REFERENCES history (id),
  CONSTRAINT fk_hms_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id)
);
CREATE INDEX ix_hms_milestone ON history_milestone (project_id, milestone_id, occurred_at DESC);
