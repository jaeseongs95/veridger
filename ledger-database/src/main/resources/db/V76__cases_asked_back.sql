-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V76: a reviewer who returns work can name the test cases that it lost before they were met and must have again. A row holds one
-- such case and the history row of the return that named it, which tells who asked for it, when and why. The work is not complete
-- until its test scope holds the case again and the case is met, or until a reviewer or the owner takes the row back.

CREATE TABLE test_case_demand (
  owner_entity VARCHAR(10)  NOT NULL,
  owner_id     VARCHAR(200) NOT NULL,
  case_id      VARCHAR(120) NOT NULL,
  project_id   VARCHAR(64)  NOT NULL,
  history_id   BIGINT       NOT NULL,
  CONSTRAINT pk_test_case_demand PRIMARY KEY (owner_entity, owner_id, case_id),
  CONSTRAINT fk_tcdem_case FOREIGN KEY (project_id, case_id) REFERENCES test_case (project_id, id),
  CONSTRAINT fk_tcdem_history FOREIGN KEY (history_id) REFERENCES history (id)
);
