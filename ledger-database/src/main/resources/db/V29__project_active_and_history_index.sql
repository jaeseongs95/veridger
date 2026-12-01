-- SPDX-License-Identifier: AGPL-3.0-or-later

ALTER TABLE project ADD COLUMN active INTEGER NOT NULL DEFAULT 1;
ALTER TABLE project ADD CONSTRAINT ck_project_active CHECK (active IN (0, 1));

CREATE INDEX ix_history_owner_occ ON history (entity, owner_key, occurred_at, id);
