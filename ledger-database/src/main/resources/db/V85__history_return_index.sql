-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V85: the returns of reviewers are found by an index of their own.

-- The list of returned work read the whole history: no index of it names the channel or a state. The returns are the rows
-- of one channel that took work of a kind from one state to another, so the index begins with these four columns; a list of
-- some kinds reads the returns of those kinds only. Every history row gets an entry: an index of the returns alone would be
-- a partial index, which is no standard SQL.
CREATE INDEX ix_history_return ON history (login, entity, from_state, to_state);
