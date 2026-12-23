-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V65: the scopes ISSUE, SPEC, TASK and DELIVERABLE, which stood for several permissions at once, are no longer granted.
-- What they allowed becomes one grant per permission. Revoked grants stay as they were written.
-- The time of the upgrade is the one that the migrator wrote for this file.

CREATE TABLE scope_split (
  old_scope VARCHAR(16) NOT NULL,
  grant_scope VARCHAR(16) NOT NULL,
  token VARCHAR(32) NOT NULL,
  CONSTRAINT pk_scope_split PRIMARY KEY (old_scope, grant_scope)
);

INSERT INTO scope_split (old_scope, grant_scope, token) VALUES
  ('ISSUE', 'ISSUE_CREATE', 'issue_create'),
  ('ISSUE', 'ISSUE_UPDATE', 'issue_update'),
  ('ISSUE', 'MILESTONE_CREATE', 'milestone_create'),
  ('ISSUE', 'MILESTONE_UPDATE', 'milestone_update'),
  ('SPEC', 'SPEC_CREATE', 'spec_create'),
  ('SPEC', 'SPEC_UPDATE', 'spec_update'),
  ('SPEC', 'ADR_CREATE', 'adr_create'),
  ('SPEC', 'ADR_UPDATE', 'adr_update'),
  ('TASK', 'TASK_CREATE', 'task_create'),
  ('TASK', 'TASK_UPDATE', 'task_update'),
  ('TASK', 'CRITERION_CREATE', 'criterion_create'),
  ('TASK', 'CRITERION_UPDATE', 'criterion_update'),
  ('DELIVERABLE', 'DELIVERABLE_ADD', 'deliverable_create'),
  ('DELIVERABLE', 'DELIVERABLE_EDIT', 'deliverable_update'),
  ('DELIVERABLE', 'VERIFICATION_REC', 'verification_record');

-- 1. The grants to write: every permission of an old grant that is still valid, unless the session holds that permission
--    already for as long or longer.
CREATE TABLE grant_split (
  row_no BIGINT NOT NULL,
  old_id BIGINT NOT NULL,
  grant_scope VARCHAR(16) NOT NULL,
  active_key VARCHAR(300) NOT NULL,
  CONSTRAINT pk_grant_split PRIMARY KEY (row_no)
);

INSERT INTO grant_split (row_no, old_id, grant_scope, active_key)
SELECT ROW_NUMBER() OVER (ORDER BY g.id, s.grant_scope), g.id, s.grant_scope,
  g.author_id || '|' || g.project_id || '|' || s.token
FROM session_grant g
JOIN scope_split s ON s.old_scope = g.grant_scope
WHERE g.revoked_at IS NULL
  AND (g.expires_at IS NULL
    OR g.expires_at > (SELECT MAX(h.applied_at) FROM schema_history h WHERE h.version = 65))
  AND NOT EXISTS (
    SELECT 1 FROM session_grant held
    WHERE held.active_key = g.author_id || '|' || g.project_id || '|' || s.token
      AND (held.expires_at IS NULL OR held.expires_at >= g.expires_at)
  );

-- 2. Closed: the old grants, also those that expired without being revoked, and the grants of a permission that the new one
--    outlasts.
UPDATE session_grant SET
  revoked_at = CASE WHEN granted_at > (SELECT MAX(h.applied_at) FROM schema_history h WHERE h.version = 65)
    THEN granted_at ELSE (SELECT MAX(h.applied_at) FROM schema_history h WHERE h.version = 65) END,
  active_key = 'revoked:' || CAST(id AS VARCHAR(20))
WHERE revoked_at IS NULL
  AND (grant_scope IN ('ISSUE', 'SPEC', 'TASK', 'DELIVERABLE')
    OR active_key IN (SELECT n.active_key FROM grant_split n));

-- 3. Written: the new grants, with who granted the old one, when, until when, its note, its last use and its session.
UPDATE id_counter SET issued_no = (SELECT COALESCE(MAX(s.id), 0) FROM session_grant s)
WHERE name = 'SESSION_GRANT'
  AND issued_no < (SELECT COALESCE(MAX(s.id), 0) FROM session_grant s);

INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, expires_at,
  revoked_at, last_used_at, note, active_key, session_no)
SELECT c.issued_no + n.row_no, g.author_id, g.project_id, n.grant_scope, g.granted_by, g.granted_at, g.expires_at,
  NULL, g.last_used_at, g.note, n.active_key, g.session_no
FROM grant_split n
JOIN session_grant g ON g.id = n.old_id
JOIN id_counter c ON c.name = 'SESSION_GRANT';

UPDATE id_counter SET issued_no = issued_no + (SELECT COUNT(*) FROM grant_split)
WHERE name = 'SESSION_GRANT';

-- 4. The scopes of a saved preset are checked by the application, like every list of values. No preset held an old scope: the
--    check refused them.
ALTER TABLE grant_preset_scope DROP CONSTRAINT ck_grant_preset_scope;

DROP TABLE grant_split;
DROP TABLE scope_split;
