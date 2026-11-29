-- SPDX-License-Identifier: AGPL-3.0-or-later

CREATE TABLE ledger_session (
  author_id VARCHAR(200) NOT NULL,
  session_no BIGINT NOT NULL,
  alias VARCHAR(80),
  use_yn VARCHAR(1) NOT NULL,
  del_yn VARCHAR(1) NOT NULL,
  history_after_id BIGINT NOT NULL,
  opened_at TIMESTAMP,
  admin_revision BIGINT DEFAULT 0 NOT NULL
);

CREATE UNIQUE INDEX ux_ledger_session_author_no ON ledger_session (author_id, session_no);

-- Preserve each existing alias as the first generation.
INSERT INTO ledger_session (author_id, session_no, alias, use_yn, del_yn, history_after_id, opened_at)
SELECT s.author_id, 1, a.alias,
  CASE WHEN MAX(CASE WHEN g.id IS NOT NULL AND g.revoked_at IS NULL THEN 1 ELSE 0 END) = 1
    THEN 'Y' ELSE 'N' END, 'N', 0, NULL
FROM (SELECT author_id FROM session_alias UNION SELECT author_id FROM session_grant) s
LEFT JOIN session_alias a ON a.author_id = s.author_id
LEFT JOIN session_grant g ON g.author_id = s.author_id
GROUP BY s.author_id, a.alias;

ALTER TABLE session_grant ADD COLUMN session_no BIGINT DEFAULT 1 NOT NULL;
