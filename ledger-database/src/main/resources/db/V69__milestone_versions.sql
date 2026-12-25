-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V69: a milestone has a version, as every other record that people and agents edit. A change of its name, its description, its
-- status or its place in the project makes it one higher, and a change made from an older version is refused instead of
-- overwriting what somebody else wrote. A milestone whose number only shifts because another one was moved keeps its version.
ALTER TABLE milestone ADD COLUMN version BIGINT DEFAULT 0 NOT NULL;
