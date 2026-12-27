-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V74: a call that syncs or publishes an uploaded test file can be accepted first and carried out by the server afterwards.
-- test_job holds such a call under the author and the operation key that its receipt will have: the request, where it stands, and
-- the answer or the refusal in which it ended. A server that starts again finds here what it still has to do. The value list of state has
-- its one source in the code. A row is deleted some time after its call is over; the receipt of the write stays.

CREATE TABLE test_job (
  author_id     VARCHAR(200) NOT NULL,
  operation_key VARCHAR(128) NOT NULL,
  operation     VARCHAR(20)  NOT NULL,
  project_id    VARCHAR(64)  NOT NULL,
  ingest_id     VARCHAR(36)  NOT NULL,
  request       ${long_text} NOT NULL,
  state         VARCHAR(10)  NOT NULL,
  attempts      INTEGER      NOT NULL,
  answer        ${long_text},
  accepted_at   TIMESTAMP    NOT NULL,
  started_at    TIMESTAMP,
  changed_at    TIMESTAMP    NOT NULL,
  CONSTRAINT pk_test_job PRIMARY KEY (author_id, operation_key),
  CONSTRAINT fk_tjob_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tjob_ingest FOREIGN KEY (ingest_id) REFERENCES test_ingest (id)
);
CREATE INDEX ix_tjob_state ON test_job (state, changed_at);
