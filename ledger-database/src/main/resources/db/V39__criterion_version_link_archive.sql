-- SPDX-License-Identifier: AGPL-3.0-or-later

-- The read-only archive of the 12.x links of a release criterion to a version other than its own milestone. The milestone model
-- has no place for such a link (a criterion belongs to one milestone), so the upgrade to milestones could not carry it. The
-- owner's command ledger-cli criterion-version-links restore copies each such link here from a source the operator names (the
-- history rows of the upgrade decision, or a restored copy of the database from before the upgrade), with the milestone that
-- the version became. A row keeps the values of the link as they were and is only shown: it gives the criterion no place in
-- that milestone (no readiness, no rule of the milestone applies to it). The owner account writes the rows; the grant template
-- gives the application account SELECT only. One row per criterion and version name, so a run that finds a row in place
-- writes nothing.
-- The shared CHECK list below is written in full, with the values that earlier files added.

CREATE TABLE criterion_version_link (
  project_id VARCHAR(64) NOT NULL,
  criterion_id VARCHAR(120) NOT NULL,
  version_name VARCHAR(120) NOT NULL,
  version_id VARCHAR(36),
  milestone_id VARCHAR(200) NOT NULL,
  source_kind VARCHAR(20) NOT NULL,
  history_id BIGINT,
  restored_at TIMESTAMP NOT NULL,
  restored_by VARCHAR(300) NOT NULL,
  CONSTRAINT pk_criterion_version_link PRIMARY KEY (project_id, criterion_id, version_name),
  CONSTRAINT fk_cvl_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_cvl_criterion FOREIGN KEY (criterion_id) REFERENCES milestone_criterion (id),
  CONSTRAINT fk_cvl_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id),
  CONSTRAINT ck_cvl_source CHECK (source_kind IN ('BACKUP', 'HISTORY_KEEP', 'HISTORY')),
  CONSTRAINT ck_cvl_history CHECK ((source_kind = 'BACKUP' AND history_id IS NULL)
    OR (source_kind <> 'BACKUP' AND history_id IS NOT NULL)),
  CONSTRAINT ck_cvl_name CHECK (version_name <> '')
);
CREATE INDEX ix_cvl_criterion ON criterion_version_link (criterion_id, version_name);

ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE owner_audit ADD CONSTRAINT ck_owner_audit_operation CHECK (operation IN (
  'GRANT_ISSUED', 'GRANT_REVOKED', 'SESSION_ALIAS_SET', 'KEY_REGISTERED', 'KEY_REPLACED', 'KEY_REVOKED',
  'HOST_KEY_REGISTERED', 'HOST_KEY_REVOKED', 'TOKEN_ISSUED', 'TOKEN_REVOKED', 'CODE_SET', 'PROJECT_ADDED',
  'PROJECT_RENAMED', 'PROJECT_EDITED', 'MILESTONE_CLOSED', 'MILESTONE_ARCHIVED', 'MILESTONE_RESTORED',
  'MILESTONE_RENAMED', 'DRIVER_REGISTERED', 'IMPORT', 'PASSKEY_CODE_ISSUED', 'PASSKEY_REGISTERED', 'PASSKEY_REVOKED',
  'PASSKEY_RESET', 'ATTACHMENT_REKEY', 'ORPHANS_PURGED', 'ATTACHMENT_LOCATION', 'ATTACHMENT_LIMIT',
  'SESSION_POLICY_SET', 'SESSION_REVOKED', 'SESSION_REVOKED_ALL', 'SESSION_COMPROMISE',
  'OAUTH_CLIENT_ADDED', 'OAUTH_CLIENT_REVOKED', 'OAUTH_GRANT_ISSUED', 'OAUTH_GRANT_REVOKED', 'OAUTH_KEY_RETIRED',
  'SIGN_IN_CHANGED', 'CRIT_LINK_RESTORED', 'CRIT_LINK_DISCARDED'
));
