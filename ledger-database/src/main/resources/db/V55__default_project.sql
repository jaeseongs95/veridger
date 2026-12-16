-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V55: singleton pointer for the owner-selected default project in the admin console.

CREATE TABLE default_project (
  id INTEGER NOT NULL,
  project_id VARCHAR(64),
  CONSTRAINT pk_default_project PRIMARY KEY (id),
  CONSTRAINT ck_default_project_id CHECK (id = 1),
  CONSTRAINT fk_default_project_project FOREIGN KEY (project_id) REFERENCES project (id)
);

INSERT INTO default_project (id, project_id) VALUES (1, NULL);
