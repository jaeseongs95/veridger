-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V85: the returns of reviewers are found by an index of their own.

-- The list of returned work read the whole history: no index of it names the channel or a state. The index is partial
-- because the returns are a very small part of an append-only history: a row that does not match the predicate gets no
-- entry, so a write pays only when a reviewer takes work back. A list of some kinds reads the returns of those kinds
-- only, and id is the order of the list and where a page starts. A statement uses the index only when it states the
-- predicate with these values.
CREATE INDEX ix_history_return ON history (entity, id)
  WHERE login = 'ledger_reviewer' AND from_state IN ('RESOLVED', 'VERIFIED', 'COMPLETED') AND to_state IN ('OPEN', 'ACTIVE');
