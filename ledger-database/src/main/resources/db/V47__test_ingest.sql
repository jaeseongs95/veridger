-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V47: bulk uploads of test results and manifests.
--
-- test_ingest keeps the metadata of an uploaded file for good; the bytes are kept in the file store (test_ingest_file names
-- the stored chunks) only until purge_after, and test_ingest_file is the one table of this feature whose rows are deleted.

CREATE TABLE test_ingest (
  id VARCHAR(36) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  run_id VARCHAR(120),
  file_sha256 VARCHAR(64) NOT NULL,
  byte_size BIGINT NOT NULL,
  file_format VARCHAR(16) NOT NULL,
  parser_version VARCHAR(20) NOT NULL,
  state VARCHAR(10) NOT NULL,
  error_line BIGINT,
  error_text VARCHAR(500),
  created_by VARCHAR(200) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  purge_after TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_ingest PRIMARY KEY (id),
  CONSTRAINT fk_ting_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_ting_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id),
  CONSTRAINT fk_ting_run FOREIGN KEY (run_id) REFERENCES test_run (id),
  CONSTRAINT ck_ting_format CHECK (file_format IN ('JUNIT_XML', 'TEST_NDJSON', 'MANIFEST_NDJSON')),
  CONSTRAINT ck_ting_state CHECK (state IN ('STAGED', 'PARSED', 'FAILED', 'PURGED')),
  CONSTRAINT ck_ting_size CHECK (byte_size >= 0 AND (error_line IS NULL OR error_line > 0))
);
CREATE INDEX ix_ting_project ON test_ingest (project_id, state, created_at);
CREATE INDEX ix_ting_purge ON test_ingest (state, purge_after);

CREATE TABLE test_ingest_file (
  ingest_id VARCHAR(36) NOT NULL,
  chunk_no INTEGER NOT NULL,
  storage_key VARCHAR(32) NOT NULL,
  key_id VARCHAR(64) NOT NULL,
  byte_size BIGINT NOT NULL,
  chunk_sha256 VARCHAR(64) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  CONSTRAINT pk_test_ingest_file PRIMARY KEY (ingest_id, chunk_no),
  CONSTRAINT uq_test_ingest_file_key UNIQUE (storage_key),
  CONSTRAINT fk_tif_ingest FOREIGN KEY (ingest_id) REFERENCES test_ingest (id),
  CONSTRAINT ck_tif_numbers CHECK (chunk_no >= 0 AND byte_size >= 0)
);
