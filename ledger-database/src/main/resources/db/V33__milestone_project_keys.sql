-- A milestone link and a release criterion name a milestone of their own project: the database refuses one that names a
-- milestone of another project. The pair (project_id, id) of milestone becomes a key so that the two tables can refer to it.
-- The upgrade records a milestone name that the name rule cannot address as MILESTONE_RENAMED in the owner's audit trail.

ALTER TABLE milestone ADD CONSTRAINT uq_milestone_proj_id UNIQUE (project_id, id);
ALTER TABLE milestone_item ADD CONSTRAINT fk_ms_item_proj_ms FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id);
ALTER TABLE milestone_criterion ADD CONSTRAINT fk_crit_proj_ms FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id);

ALTER TABLE owner_audit DROP CONSTRAINT ck_owner_audit_operation;
ALTER TABLE owner_audit ADD CONSTRAINT ck_owner_audit_operation CHECK (operation IN (
  'GRANT_ISSUED', 'GRANT_REVOKED', 'SESSION_ALIAS_SET', 'KEY_REGISTERED', 'KEY_REPLACED', 'KEY_REVOKED',
  'HOST_KEY_REGISTERED', 'HOST_KEY_REVOKED', 'TOKEN_ISSUED', 'TOKEN_REVOKED', 'CODE_SET', 'PROJECT_ADDED',
  'PROJECT_RENAMED', 'PROJECT_EDITED', 'MILESTONE_CLOSED', 'MILESTONE_ARCHIVED', 'MILESTONE_RESTORED',
  'MILESTONE_RENAMED', 'DRIVER_REGISTERED', 'IMPORT', 'PASSKEY_CODE_ISSUED', 'PASSKEY_REGISTERED', 'PASSKEY_REVOKED',
  'PASSKEY_RESET', 'ATTACHMENT_REKEY', 'ORPHANS_PURGED', 'ATTACHMENT_LOCATION', 'ATTACHMENT_LIMIT',
  'SESSION_POLICY_SET', 'SESSION_REVOKED', 'SESSION_REVOKED_ALL', 'SESSION_COMPROMISE'
));
