-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V80: one way to link a test case to what it checks. A link belongs to a record that a case checks: an issue, a task, a
-- specification, an observed case of an issue, a decision record, a work rule or a purpose. A link names one case (CASE), and on an
-- issue or a task it may also be a rule that picks cases of the milestone that judges the work by tag (TAG) or by kind (KIND),
-- each to include or to exclude. A link of a specification or a task may name the item of the record that the case checks: the
-- digest of the text of one entry of the top-level list in the acceptance criteria or the success condition, with the text as it
-- was when the link was made. A link is of the project it was made in: a work rule of a rule set for all projects is the same
-- record in each of them, and each project keeps its own links to it, numbered from 1.
--
-- Until now the selectors of the test scope of issues and tasks (test_selector) and the links of cases to specifications
-- (test_case_spec) were two ways. Their rows move here unchanged, and the two tables go. The members of the test scope of an issue
-- or a task (test_scope_member) stay as they are: the same links pick the same cases.
--
-- One kind of row does not move: a selector, a link to a specification or a member whose record is not in the project of the
-- row. Earlier versions left such rows behind when a record moved to another project: they name cases and a milestone of the
-- project that the record left, so they pick nothing for it, and no later operation of either project would end them.
-- MigrationDataCheckRepository locks test_selector and test_case_spec before the first statement of this file, so no row written in
-- between is lost.
--
-- The items that a save took out of the text of a specification or a task are kept (test_item_drop), and so are those that a
-- reviewer asked back when returning the work (test_item_demand). The purposes of a project are a new kind of record (purpose).

CREATE TABLE test_link (
  project_id   VARCHAR(64)   NOT NULL,
  owner_entity VARCHAR(20)   NOT NULL,
  owner_id     VARCHAR(200)  NOT NULL,
  link_no      INTEGER       NOT NULL,
  milestone_id VARCHAR(200),
  link_mode    VARCHAR(10)   NOT NULL,
  pattern_kind VARCHAR(10)   NOT NULL,
  pattern      VARCHAR(1000) NOT NULL,
  item_key     VARCHAR(64),
  item_text    VARCHAR(4000),
  carried_from VARCHAR(64),
  rule_ver_no  BIGINT,
  linked_by    VARCHAR(200)  NOT NULL,
  linked_at    TIMESTAMP     NOT NULL,
  CONSTRAINT pk_test_link PRIMARY KEY (project_id, owner_entity, owner_id, link_no),
  CONSTRAINT fk_tlink_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tlink_milestone FOREIGN KEY (milestone_id) REFERENCES milestone (id)
);
CREATE INDEX ix_tlink_milestone ON test_link (milestone_id, owner_entity, owner_id);
CREATE INDEX ix_tlink_pattern ON test_link (project_id, pattern_kind, pattern);

INSERT INTO test_link (project_id, owner_entity, owner_id, link_no, milestone_id, link_mode, pattern_kind, pattern, linked_by,
    linked_at)
SELECT s.project_id, s.owner_entity, s.owner_id, s.selector_no, s.milestone_id, s.sel_mode, s.pattern_kind, s.pattern,
       s.created_by, s.created_at
FROM test_selector s
WHERE EXISTS (SELECT 1 FROM issue i WHERE s.owner_entity = 'ISSUE' AND i.id = s.owner_id AND i.project_id = s.project_id)
   OR EXISTS (SELECT 1 FROM task t WHERE s.owner_entity = 'TASK' AND t.id = s.owner_id AND t.project_id = s.project_id);

INSERT INTO test_link (project_id, owner_entity, owner_id, link_no, milestone_id, link_mode, pattern_kind, pattern, linked_by,
    linked_at)
SELECT s.project_id, 'SPEC', s.spec_id,
       ROW_NUMBER() OVER (PARTITION BY s.spec_id ORDER BY s.linked_at, c.kind_code, c.kind_seq),
       NULL, 'INCLUDE', 'CASE', s.case_id, s.linked_by, s.linked_at
FROM test_case_spec s
JOIN spec p ON p.id = s.spec_id AND p.project_id = s.project_id
JOIN test_case c ON c.project_id = s.project_id AND c.id = s.case_id;

DELETE FROM test_scope_member
WHERE NOT EXISTS (SELECT 1 FROM issue i WHERE test_scope_member.owner_entity = 'ISSUE' AND i.id = test_scope_member.owner_id
        AND i.project_id = test_scope_member.project_id)
  AND NOT EXISTS (SELECT 1 FROM task t WHERE test_scope_member.owner_entity = 'TASK' AND t.id = test_scope_member.owner_id
        AND t.project_id = test_scope_member.project_id);

DROP TABLE test_case_spec;
DROP TABLE test_selector;

-- An item that the text of a specification or a task lost when it was saved: the digest and the text of the item, and the history
-- row of the save. A reviewer sees what the record no longer asks for, and may return the work until it does again. The row goes
-- when an item of the same text is back.
CREATE TABLE test_item_drop (
  owner_entity VARCHAR(20)   NOT NULL,
  owner_id     VARCHAR(200)  NOT NULL,
  item_key     VARCHAR(64)   NOT NULL,
  project_id   VARCHAR(64)   NOT NULL,
  item_text    VARCHAR(4000) NOT NULL,
  history_id   BIGINT        NOT NULL,
  CONSTRAINT pk_test_item_drop PRIMARY KEY (owner_entity, owner_id, item_key),
  CONSTRAINT fk_tidrop_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tidrop_history FOREIGN KEY (history_id) REFERENCES history (id)
);

-- An item that a reviewer asked back when they returned a specification or a task, with the history row of the return, which tells
-- who asked for it, when and why. The work is not complete until its text has the item again and a test case is linked to it.
CREATE TABLE test_item_demand (
  owner_entity VARCHAR(20)   NOT NULL,
  owner_id     VARCHAR(200)  NOT NULL,
  item_key     VARCHAR(64)   NOT NULL,
  project_id   VARCHAR(64)   NOT NULL,
  item_text    VARCHAR(4000) NOT NULL,
  history_id   BIGINT        NOT NULL,
  CONSTRAINT pk_test_item_demand PRIMARY KEY (owner_entity, owner_id, item_key),
  CONSTRAINT fk_tidem_project FOREIGN KEY (project_id) REFERENCES project (id),
  CONSTRAINT fk_tidem_history FOREIGN KEY (history_id) REFERENCES history (id)
);

-- The purposes of a project: what the product must let its users do, which end-to-end test cases check. The server issues the id
-- <PROJECT_CODE>-P-NNNN from project.next_purpose_no. An agent proposes a purpose, or a new text for a confirmed one
-- (proposed_text); only the owner confirms, refuses or retires one, so a proposal is no standard yet.
ALTER TABLE project ADD COLUMN next_purpose_no BIGINT DEFAULT 0 NOT NULL;

CREATE TABLE purpose (
  id            VARCHAR(120)  NOT NULL,
  project_id    VARCHAR(64)   NOT NULL,
  purpose_no    BIGINT        NOT NULL,
  purpose_text  VARCHAR(1000) NOT NULL,
  state         VARCHAR(10)   NOT NULL,
  proposed_text VARCHAR(1000),
  proposed_by   VARCHAR(200)  NOT NULL,
  proposed_at   TIMESTAMP     NOT NULL,
  confirmed_by  VARCHAR(200),
  confirmed_at  TIMESTAMP,
  version       BIGINT        NOT NULL,
  CONSTRAINT pk_purpose PRIMARY KEY (id),
  CONSTRAINT uq_purpose_no UNIQUE (project_id, purpose_no),
  CONSTRAINT fk_purpose_project FOREIGN KEY (project_id) REFERENCES project (id)
);

-- The project attribute coverage_gate (default N): when on, an issue is resolved and a specification or a task completed only
-- when its record coverage in each of its milestones is checked or waived, and a milestone closes only when all its records are.
INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag,
  system_flag, max_count, default_val, show_when, sort_order, state, version, created_by)
VALUES ('coverage_gate', '커버리지 막기', 'Coverage gate', 'FLAG', NULL, 0, 0, 0, 1, 1, 'N',
  'test_cases', 45, 'ACTIVE', 0, 'user:owner');

-- A renumbering of earlier releases (test_case_alias) left the drops of a case, and the requests of a reviewer to have it back, on its
-- old number, which is retired: a request could never be met, and a drop stayed after the case was back. Both move to the latest
-- number of the case. A milestone that still links the old number was closed when the case got the new one, and keeps its drops.

-- Every later number of a case: each step joins the numbers known so far, which doubles how many renumberings in a row are
-- followed, so the five steps follow 32.
CREATE TABLE tc_successor (
  project_id  VARCHAR(64)  NOT NULL,
  old_case_id VARCHAR(120) NOT NULL,
  case_id     VARCHAR(120) NOT NULL,
  CONSTRAINT pk_tc_successor PRIMARY KEY (project_id, old_case_id, case_id)
);

INSERT INTO tc_successor (project_id, old_case_id, case_id)
SELECT project_id, old_case_id, new_case_id FROM test_case_alias;

INSERT INTO tc_successor (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tc_successor a
JOIN tc_successor b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tc_successor c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tc_successor (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tc_successor a
JOIN tc_successor b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tc_successor c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tc_successor (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tc_successor a
JOIN tc_successor b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tc_successor c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tc_successor (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tc_successor a
JOIN tc_successor b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tc_successor c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tc_successor (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tc_successor a
JOIN tc_successor b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tc_successor c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

-- only the latest number of a retired case is kept
DELETE FROM tc_successor
WHERE EXISTS (SELECT 1 FROM test_case_alias a WHERE a.project_id = tc_successor.project_id AND a.old_case_id = tc_successor.case_id)
  OR EXISTS (SELECT 1 FROM test_case c WHERE c.project_id = tc_successor.project_id AND c.id = tc_successor.old_case_id
    AND c.state <> 'RETIRED');

-- A drop goes instead of moving when its owner has the new number again, or has a drop of it in the milestone already.
DELETE FROM test_scope_drop
WHERE EXISTS (SELECT 1 FROM tc_successor s
  WHERE s.project_id = test_scope_drop.project_id AND s.old_case_id = test_scope_drop.case_id
    AND NOT EXISTS (SELECT 1 FROM test_case_milestone k WHERE k.project_id = s.project_id
      AND k.milestone_id = test_scope_drop.milestone_id AND k.case_id = s.old_case_id)
    AND (EXISTS (SELECT 1 FROM test_scope_member m WHERE m.owner_entity = test_scope_drop.owner_entity
        AND m.owner_id = test_scope_drop.owner_id AND m.case_id = s.case_id)
      OR (test_scope_drop.owner_entity = 'MILESTONE' AND EXISTS (SELECT 1 FROM test_case_milestone l
        JOIN test_case c ON c.project_id = l.project_id AND c.id = l.case_id
        WHERE l.project_id = s.project_id AND l.milestone_id = test_scope_drop.milestone_id AND l.case_id = s.case_id
          AND l.disabled_flag = 0 AND c.state = 'ACTIVE'))
      OR EXISTS (SELECT 1 FROM test_scope_drop d
        LEFT JOIN tc_successor t ON t.project_id = d.project_id AND t.old_case_id = d.case_id
        WHERE d.owner_entity = test_scope_drop.owner_entity AND d.owner_id = test_scope_drop.owner_id
          AND d.milestone_id = test_scope_drop.milestone_id
          AND (d.case_id = s.case_id OR (t.case_id = s.case_id AND d.case_id < test_scope_drop.case_id)))));

UPDATE test_scope_drop
SET case_id = (SELECT s.case_id FROM tc_successor s
  WHERE s.project_id = test_scope_drop.project_id AND s.old_case_id = test_scope_drop.case_id)
WHERE EXISTS (SELECT 1 FROM tc_successor s
  WHERE s.project_id = test_scope_drop.project_id AND s.old_case_id = test_scope_drop.case_id
    AND NOT EXISTS (SELECT 1 FROM test_case_milestone k WHERE k.project_id = s.project_id
      AND k.milestone_id = test_scope_drop.milestone_id AND k.case_id = s.old_case_id));

-- A request for the old number goes when its owner is asked for the new number already.
DELETE FROM test_case_demand
WHERE EXISTS (SELECT 1 FROM tc_successor s
  WHERE s.project_id = test_case_demand.project_id AND s.old_case_id = test_case_demand.case_id
    AND (EXISTS (SELECT 1 FROM test_case_demand d
        WHERE d.owner_entity = test_case_demand.owner_entity AND d.owner_id = test_case_demand.owner_id
          AND d.project_id = s.project_id AND d.case_id = s.case_id)
      OR EXISTS (SELECT 1 FROM test_case_demand d
        JOIN tc_successor t ON t.project_id = d.project_id AND t.old_case_id = d.case_id
        WHERE d.owner_entity = test_case_demand.owner_entity AND d.owner_id = test_case_demand.owner_id
          AND d.project_id = s.project_id AND t.case_id = s.case_id AND d.case_id < test_case_demand.case_id)));

UPDATE test_case_demand
SET case_id = (SELECT s.case_id FROM tc_successor s
  WHERE s.project_id = test_case_demand.project_id AND s.old_case_id = test_case_demand.case_id)
WHERE EXISTS (SELECT 1 FROM tc_successor s
  WHERE s.project_id = test_case_demand.project_id AND s.old_case_id = test_case_demand.case_id);

DROP TABLE tc_successor;
