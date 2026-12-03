-- Unify project_version, project_version_item, milestone_archive, and milestone_criterion.milestone_name
-- into first-class milestone and milestone_item tables with ACTIVE / CLOSED / ARCHIVED lifecycle.

CREATE TABLE milestone (
  id VARCHAR(200) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  name VARCHAR(120) NOT NULL,
  description VARCHAR(1000),
  status VARCHAR(20) DEFAULT 'ACTIVE' NOT NULL,
  CONSTRAINT pk_milestone PRIMARY KEY (id),
  CONSTRAINT fk_milestone_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT uq_milestone_name UNIQUE (project_id, name),
  CONSTRAINT ck_milestone_status CHECK (status IN ('ACTIVE', 'CLOSED', 'ARCHIVED'))
);
CREATE INDEX ix_milestone_proj_stat ON milestone (project_id, status, name);

CREATE TABLE milestone_item (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  item_kind VARCHAR(24) NOT NULL,
  item_id VARCHAR(256) NOT NULL,
  CONSTRAINT pk_milestone_item PRIMARY KEY (project_id, milestone_id, item_kind, item_id),
  CONSTRAINT fk_ms_item_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT ck_ms_item_kind CHECK (item_kind IN ('issue', 'spec', 'task'))
);
CREATE INDEX ix_ms_item_by_item ON milestone_item (project_id, item_kind, item_id);

ALTER TABLE milestone_criterion ADD COLUMN milestone_id VARCHAR(200);

INSERT INTO milestone (id, project_id, name, description, status)
SELECT pv.id, pv.project_id, pv.name, MAX(pv.description),
       CASE WHEN EXISTS (
         SELECT 1 FROM milestone_archive ma
         WHERE ma.project_id = pv.project_id AND ma.milestone_name = pv.name AND ma.archived = 1
       ) THEN 'ARCHIVED' ELSE 'ACTIVE' END
FROM project_version pv
WHERE pv.id IS NOT NULL
  AND pv.name IS NOT NULL
  AND EXISTS (SELECT 1 FROM project p WHERE p.id = pv.project_id)
  AND pv.id = (
    SELECT MIN(pv2.id) FROM project_version pv2
    WHERE pv2.project_id = pv.project_id AND pv2.name = pv.name AND pv2.id IS NOT NULL
  )
  AND pv.project_id = (
    SELECT MIN(pv3.project_id) FROM project_version pv3
    WHERE pv3.id = pv.id AND pv3.project_id IS NOT NULL AND pv3.name IS NOT NULL
      AND EXISTS (SELECT 1 FROM project p2 WHERE p2.id = pv3.project_id)
  )
  AND pv.name = (
    SELECT MIN(pv4.name) FROM project_version pv4
    WHERE pv4.id = pv.id AND pv4.project_id = pv.project_id AND pv4.name IS NOT NULL
  )
  AND NOT EXISTS (
    SELECT 1 FROM milestone m WHERE m.id = pv.id OR (m.project_id = pv.project_id AND m.name = pv.name)
  )
GROUP BY pv.id, pv.project_id, pv.name;

INSERT INTO milestone (id, project_id, name, description, status)
SELECT DISTINCT
       CASE WHEN EXISTS (
         SELECT 1 FROM milestone m2 WHERE m2.id = 'ms:' || c.project_id || ':' || c.milestone_name
       ) THEN 'msc:' || c.project_id || ':' || c.milestone_name
       ELSE 'ms:' || c.project_id || ':' || c.milestone_name END,
       c.project_id,
       c.milestone_name,
       NULL,
       CASE WHEN EXISTS (
         SELECT 1 FROM milestone_archive ma
         WHERE ma.project_id = c.project_id AND ma.milestone_name = c.milestone_name AND ma.archived = 1
       ) THEN 'ARCHIVED' ELSE 'ACTIVE' END
FROM milestone_criterion c
WHERE NOT EXISTS (
  SELECT 1 FROM milestone m WHERE m.project_id = c.project_id AND m.name = c.milestone_name
);

INSERT INTO milestone (id, project_id, name, description, status)
SELECT DISTINCT
       CASE WHEN EXISTS (
         SELECT 1 FROM milestone m2 WHERE m2.id = 'ms:' || ma.project_id || ':' || ma.milestone_name
       ) THEN 'msa:' || ma.project_id || ':' || ma.milestone_name
       ELSE 'ms:' || ma.project_id || ':' || ma.milestone_name END,
       ma.project_id,
       ma.milestone_name,
       NULL,
       CASE WHEN ma.archived = 1 THEN 'ARCHIVED' ELSE 'ACTIVE' END
FROM milestone_archive ma
WHERE EXISTS (SELECT 1 FROM project p WHERE p.id = ma.project_id)
  AND NOT EXISTS (
    SELECT 1 FROM milestone m WHERE m.project_id = ma.project_id AND m.name = ma.milestone_name
  );

UPDATE milestone_criterion SET milestone_id = (
  SELECT m.id FROM milestone m
  WHERE m.project_id = milestone_criterion.project_id
    AND m.name = milestone_criterion.milestone_name
) WHERE milestone_id IS NULL;

ALTER TABLE milestone_criterion ADD CONSTRAINT fk_criterion_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id);
CREATE INDEX ix_crit_proj_msid_id ON milestone_criterion (project_id, milestone_id, id);
CREATE INDEX ix_crit_proj_msid_stat ON milestone_criterion (project_id, milestone_id, state);

INSERT INTO milestone_item (project_id, milestone_id, item_kind, item_id)
SELECT DISTINCT pvi.project_id, m.id, pvi.item_kind, pvi.item_id
FROM project_version_item pvi
JOIN project_version pv ON pv.project_id = pvi.project_id AND pv.id = pvi.version_id
JOIN milestone m ON m.project_id = pv.project_id AND m.name = pv.name
WHERE pvi.item_kind IN ('issue', 'spec', 'task')
  AND pvi.item_id IS NOT NULL;

ALTER TABLE session_grant DROP CONSTRAINT ck_session_grant_scope;
UPDATE session_grant SET grant_scope = 'MILESTONE_CREATE',
    active_key = CASE WHEN revoked_at IS NULL THEN author_id || '|' || project_id || '|milestone_create' ELSE active_key END
WHERE grant_scope = 'VERSION_CREATE';
UPDATE session_grant SET grant_scope = 'MILESTONE_UPDATE',
    active_key = CASE WHEN revoked_at IS NULL THEN author_id || '|' || project_id || '|milestone_update' ELSE active_key END
WHERE grant_scope = 'VERSION_UPDATE';
ALTER TABLE session_grant ADD CONSTRAINT ck_session_grant_scope CHECK (grant_scope IN (
  'ISSUE', 'SPEC', 'TASK', 'DELIVERABLE', 'VERIFY',
  'ISSUE_CREATE', 'ISSUE_UPDATE', 'SPEC_CREATE', 'SPEC_UPDATE',
  'TASK_CREATE', 'TASK_UPDATE', 'CRITERION_CREATE', 'CRITERION_UPDATE',
  'DELIVERABLE_ADD', 'DELIVERABLE_EDIT', 'MILESTONE_CREATE', 'MILESTONE_UPDATE'
));

ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE owner_audit ADD CONSTRAINT ck_owner_audit_operation CHECK (operation IN (
  'GRANT_ISSUED', 'GRANT_REVOKED', 'SESSION_ALIAS_SET', 'KEY_REGISTERED', 'KEY_REPLACED', 'KEY_REVOKED',
  'HOST_KEY_REGISTERED', 'HOST_KEY_REVOKED', 'TOKEN_ISSUED', 'TOKEN_REVOKED', 'CODE_SET', 'PROJECT_ADDED',
  'PROJECT_RENAMED', 'PROJECT_EDITED', 'MILESTONE_CLOSED', 'MILESTONE_ARCHIVED', 'MILESTONE_RESTORED',
  'DRIVER_REGISTERED', 'IMPORT', 'PASSKEY_CODE_ISSUED', 'PASSKEY_REGISTERED', 'PASSKEY_REVOKED',
  'PASSKEY_RESET', 'ATTACHMENT_REKEY', 'ORPHANS_PURGED', 'ATTACHMENT_LOCATION', 'ATTACHMENT_LIMIT',
  'SESSION_POLICY_SET', 'SESSION_REVOKED', 'SESSION_REVOKED_ALL', 'SESSION_COMPROMISE'
));

DROP TABLE project_version_item;
DROP TABLE project_version;
DROP TABLE milestone_archive;
