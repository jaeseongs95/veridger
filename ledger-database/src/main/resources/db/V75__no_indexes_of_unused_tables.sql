-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V75: no code reads or writes session_key and session_token any more (a host key signs the calls since V26). The tables keep the
-- rows that an earlier release wrote; their search indexes serve no query and go.

DROP INDEX ix_session_key_author;
DROP INDEX ix_session_token_author;
