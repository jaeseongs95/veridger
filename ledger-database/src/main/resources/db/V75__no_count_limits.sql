-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V75: a session permission preset may suggest any number of days, and an attribute of projects may be defined to hold any number of
-- values: the largest numbers that V54 and V43 allowed had no reason.

ALTER TABLE grant_preset DROP CONSTRAINT ck_grant_preset_expiry;
ALTER TABLE grant_preset ADD CONSTRAINT ck_grant_preset_expiry
  CHECK (default_expiry_days IS NULL OR default_expiry_days >= 1);

ALTER TABLE project_attr_def DROP CONSTRAINT ck_project_attr_def_count;
ALTER TABLE project_attr_def ADD CONSTRAINT ck_project_attr_def_count
  CHECK (max_count >= 1 AND (multi_use = 1 OR max_count = 1));
