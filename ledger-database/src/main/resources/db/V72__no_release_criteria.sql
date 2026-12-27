-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V72: a milestone has no release criteria any more: what it needs is the issues, specifications, tasks and test cases linked to it.
-- The history keeps what was recorded about the criteria. The time of the upgrade is the one that the migrator wrote for this file.

-- 1. Closed: the grants of the two permissions of the criteria. Grants that were revoked before stay as they were written.
UPDATE session_grant SET
  revoked_at = CASE WHEN granted_at > (SELECT MAX(h.applied_at) FROM schema_history h WHERE h.version = 72)
    THEN granted_at ELSE (SELECT MAX(h.applied_at) FROM schema_history h WHERE h.version = 72) END,
  active_key = 'revoked:' || CAST(id AS VARCHAR(20))
WHERE revoked_at IS NULL AND grant_scope IN ('CRITERION_CREATE', 'CRITERION_UPDATE');

DELETE FROM grant_preset_scope WHERE grant_scope IN ('CRITERION_CREATE', 'CRITERION_UPDATE');

-- 2. The criteria, their links, and the archive of the links of 12.x.
DROP TABLE criterion_version_link;
DROP TABLE criterion_link;
DROP TABLE milestone_criterion;
