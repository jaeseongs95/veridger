-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V27: the upload quota gate keeps the two sums that every artifact_begin checks, so the check reads one row instead of summing
-- attachment_file (all kept files) and upload_staging (all open uploads) inside the serialized gate section.
--   kept_bytes     sum of attachment_file.size_bytes (the bytes of every kept file)
--   staging_bytes  sum of upload_staging.declared_size of the rows in state STAGING (the bytes reserved by open uploads)
-- The application changes them in the transaction that changes the rows (begin adds, finish moves staging to kept, a removed
-- expired upload subtracts); the attachment check compares them with the sums and corrects a difference.

ALTER TABLE upload_quota_gate ADD COLUMN kept_bytes BIGINT NOT NULL DEFAULT 0;
ALTER TABLE upload_quota_gate ADD COLUMN staging_bytes BIGINT NOT NULL DEFAULT 0;

UPDATE upload_quota_gate SET
  kept_bytes = (SELECT COALESCE(SUM(size_bytes), 0) FROM attachment_file),
  staging_bytes = (SELECT COALESCE(SUM(declared_size), 0) FROM upload_staging WHERE state = 'STAGING')
WHERE id = 1;

ALTER TABLE upload_quota_gate ADD CONSTRAINT ck_upload_quota_gate_bytes CHECK (kept_bytes >= 0 AND staging_bytes >= 0);
