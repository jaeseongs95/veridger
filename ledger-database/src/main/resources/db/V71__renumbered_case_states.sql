-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V71: a test case that got a number of another kind stands in its milestones as it stood under its earlier number. The renumbering
-- of earlier releases dropped that, so a case that had passed counted as not run.

-- 1. Every earlier number of a case. A case can have been renumbered more than once: each step joins the numbers known so far, which
--    doubles how many renumberings in a row are followed, so the five steps follow 32.
CREATE TABLE tca_renumbered (
  project_id VARCHAR(64) NOT NULL,
  old_case_id VARCHAR(120) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  CONSTRAINT pk_tca_renumbered PRIMARY KEY (project_id, old_case_id, case_id)
);

INSERT INTO tca_renumbered (project_id, old_case_id, case_id)
SELECT project_id, old_case_id, new_case_id FROM test_case_alias;

INSERT INTO tca_renumbered (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tca_renumbered a
JOIN tca_renumbered b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tca_renumbered c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tca_renumbered (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tca_renumbered a
JOIN tca_renumbered b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tca_renumbered c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tca_renumbered (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tca_renumbered a
JOIN tca_renumbered b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tca_renumbered c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tca_renumbered (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tca_renumbered a
JOIN tca_renumbered b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tca_renumbered c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tca_renumbered (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tca_renumbered a
JOIN tca_renumbered b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tca_renumbered c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

-- 2. The published results that the earlier numbers of a case have in a milestone since the case was linked to it, for the cases without
--    a latest result there. The results are numbered from the newest on, once all of them and once those of the runs that are not
--    of CI.
CREATE TABLE tcs_renumbered (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  outcome VARCHAR(5) NOT NULL,
  flaky_flag INTEGER NOT NULL,
  run_id VARCHAR(120) NOT NULL,
  publish_seq BIGINT NOT NULL,
  published_at TIMESTAMP NOT NULL,
  place BIGINT NOT NULL,
  non_ci_place BIGINT,
  CONSTRAINT pk_tcs_renumbered PRIMARY KEY (project_id, milestone_id, case_id, place)
);

INSERT INTO tcs_renumbered (project_id, milestone_id, case_id, outcome, flaky_flag, run_id, publish_seq, published_at, place,
  non_ci_place)
SELECT l.project_id, l.milestone_id, l.case_id, t.outcome, t.flaky_flag, u.id, u.publish_seq, u.published_at,
  ROW_NUMBER() OVER (PARTITION BY l.project_id, l.milestone_id, l.case_id ORDER BY u.publish_seq DESC, t.case_id DESC),
  CASE WHEN u.source <> 'CI' THEN ROW_NUMBER() OVER (PARTITION BY l.project_id, l.milestone_id, l.case_id,
    CASE WHEN u.source = 'CI' THEN 1 ELSE 0 END ORDER BY u.publish_seq DESC, t.case_id DESC) END
FROM tca_renumbered e
JOIN test_case_milestone l ON l.project_id = e.project_id AND l.case_id = e.case_id
JOIN test_result t ON t.case_id = e.old_case_id
JOIN test_run u ON u.id = t.run_id AND u.project_id = l.project_id AND u.milestone_id = l.milestone_id
  AND u.state = 'PUBLISHED' AND u.publish_seq > l.linked_seq
WHERE e.old_case_id <> e.case_id
  AND NOT EXISTS (SELECT 1 FROM test_case_state s
    WHERE s.project_id = l.project_id AND s.milestone_id = l.milestone_id AND s.case_id = l.case_id);

-- 3. The latest of them, of every run and of the runs that are not of CI.
INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, publish_seq, result_at,
  non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, non_ci_result_at)
SELECT n.project_id, n.milestone_id, n.case_id, n.outcome, n.flaky_flag, n.run_id, n.publish_seq, n.published_at,
  o.outcome, o.flaky_flag, o.run_id, o.publish_seq, o.published_at
FROM tcs_renumbered n
LEFT JOIN tcs_renumbered o ON o.project_id = n.project_id AND o.milestone_id = n.milestone_id AND o.case_id = n.case_id
  AND o.non_ci_place = 1
WHERE n.place = 1;

-- 4. The counts of their milestones: these cases counted as not run until now. Results of CI count where test_cases and test_ci_gate
--    are on for the project, by its own value or by the default. A case whose latest result and at least 3 of its last 5 passed on a
--    retry only is unstable, which counts as failed.
CREATE TABLE tms_renumbered (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  passed INTEGER NOT NULL,
  failed INTEGER NOT NULL,
  CONSTRAINT pk_tms_renumbered PRIMARY KEY (project_id, milestone_id)
);

INSERT INTO tms_renumbered (project_id, milestone_id, passed, failed)
SELECT c.project_id, c.milestone_id, SUM(CASE WHEN c.outcome = 'PASS' AND c.unstable = 0 THEN 1 ELSE 0 END),
  SUM(CASE WHEN c.outcome IN ('FAIL', 'ERROR') OR c.unstable = 1 THEN 1 ELSE 0 END)
FROM (
  SELECT r.project_id, r.milestone_id, r.case_id, MAX(CASE WHEN r.place = 1 THEN r.outcome END) AS outcome,
    CASE WHEN MAX(CASE WHEN r.place = 1 THEN r.flaky_flag END) = 1 AND SUM(r.flaky_flag) >= 3 THEN 1 ELSE 0 END AS unstable
  FROM (
    SELECT n.project_id, n.milestone_id, n.case_id, n.outcome, n.flaky_flag,
      CASE WHEN COALESCE(t.val_text, dt.default_val) = 'Y' AND COALESCE(g.val_text, dg.default_val) = 'Y' THEN n.place
        ELSE n.non_ci_place END AS place
    FROM tcs_renumbered n
    JOIN test_case_milestone l ON l.project_id = n.project_id AND l.milestone_id = n.milestone_id AND l.case_id = n.case_id
      AND l.disabled_flag = 0
    JOIN test_case k ON k.project_id = n.project_id AND k.id = n.case_id AND k.state = 'ACTIVE'
    JOIN project_attr_def dt ON dt.attr_name = 'test_cases'
    JOIN project_attr_def dg ON dg.attr_name = 'test_ci_gate'
    LEFT JOIN project_attr t ON t.project_id = n.project_id AND t.attr_name = 'test_cases'
    LEFT JOIN project_attr g ON g.project_id = n.project_id AND g.attr_name = 'test_ci_gate'
  ) r
  WHERE r.place <= 5
  GROUP BY r.project_id, r.milestone_id, r.case_id
) c
GROUP BY c.project_id, c.milestone_id;

UPDATE test_ms_summary SET
  pass_count = pass_count + (SELECT r.passed FROM tms_renumbered r
    WHERE r.project_id = test_ms_summary.project_id AND r.milestone_id = test_ms_summary.milestone_id),
  fail_count = fail_count + (SELECT r.failed FROM tms_renumbered r
    WHERE r.project_id = test_ms_summary.project_id AND r.milestone_id = test_ms_summary.milestone_id),
  not_run_count = not_run_count - (SELECT r.passed + r.failed FROM tms_renumbered r
    WHERE r.project_id = test_ms_summary.project_id AND r.milestone_id = test_ms_summary.milestone_id),
  version = version + 1
WHERE EXISTS (SELECT 1 FROM tms_renumbered r
  WHERE r.project_id = test_ms_summary.project_id AND r.milestone_id = test_ms_summary.milestone_id AND r.passed + r.failed > 0);

DROP TABLE tms_renumbered;
DROP TABLE tcs_renumbered;
DROP TABLE tca_renumbered;
