-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V53: project-scoped READ permission for MCP reads, with one-time backfill for active grants.

ALTER TABLE session_grant DROP CONSTRAINT ck_session_grant_scope;
ALTER TABLE session_grant ADD CONSTRAINT ck_session_grant_scope CHECK (grant_scope IN (
  'ISSUE', 'SPEC', 'TASK', 'DELIVERABLE', 'READ', 'VERIFY',
  'ISSUE_CREATE', 'ISSUE_UPDATE', 'SPEC_CREATE', 'SPEC_UPDATE',
  'TASK_CREATE', 'TASK_UPDATE', 'CRITERION_CREATE', 'CRITERION_UPDATE',
  'DELIVERABLE_ADD', 'DELIVERABLE_EDIT', 'MILESTONE_CREATE', 'MILESTONE_UPDATE',
  'ADR_CREATE', 'ADR_UPDATE', 'VERIFICATION_REC',
  'TEST_SYNC', 'TEST_UPLOAD', 'TEST_SCOPE', 'TEST_REVIEW',
  'RULE_PROPOSE', 'RULE_PUBLISH'
));

CREATE TABLE read_grant_fill (
  author_id VARCHAR(200) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  granted_at TIMESTAMP NOT NULL,
  expires_at TIMESTAMP,
  session_no BIGINT NOT NULL,
  CONSTRAINT pk_read_grant_fill PRIMARY KEY (author_id, project_id)
);

INSERT INTO read_grant_fill (author_id, project_id, granted_at, expires_at, session_no)
SELECT g.author_id, g.project_id, MIN(g.granted_at),
  CASE WHEN COUNT(*) = COUNT(g.expires_at) THEN MAX(g.expires_at) ELSE NULL END,
  MAX(g.session_no)
FROM session_grant g
WHERE g.revoked_at IS NULL
  AND NOT EXISTS (
    SELECT 1 FROM session_grant r
    WHERE r.author_id = g.author_id AND r.project_id = g.project_id
      AND r.grant_scope = 'READ' AND r.revoked_at IS NULL
  )
GROUP BY g.author_id, g.project_id;

UPDATE id_counter SET issued_no = (SELECT COALESCE(MAX(s.id), 0) FROM session_grant s)
WHERE name = 'SESSION_GRANT'
  AND issued_no < (SELECT COALESCE(MAX(s.id), 0) FROM session_grant s);

INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, expires_at,
  revoked_at, last_used_at, note, active_key, session_no)
SELECT
  (SELECT c.issued_no FROM id_counter c WHERE c.name = 'SESSION_GRANT')
    + (SELECT COUNT(*) FROM read_grant_fill f2
       WHERE f2.author_id < f.author_id
          OR (f2.author_id = f.author_id AND f2.project_id <= f.project_id)),
  f.author_id, f.project_id, 'READ', 'user:owner', f.granted_at, f.expires_at,
  NULL, NULL, 'Backfilled read grant on upgrade to 16.0.0',
  f.author_id || '|' || f.project_id || '|read', f.session_no
FROM read_grant_fill f;

UPDATE id_counter SET issued_no = issued_no + (SELECT COUNT(*) FROM read_grant_fill)
WHERE name = 'SESSION_GRANT';

DROP TABLE read_grant_fill;
