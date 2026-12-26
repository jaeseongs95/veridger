-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V71: a test case that got a number of another kind stands in its milestones as it stood under its earlier number. The renumbering
-- of earlier releases dropped that, so a case that had passed counted as not run.

-- 1. The cases without a latest result in a milestone whose earlier number has published results there since it was linked, with the
--    last of them, of every run and of the runs that are not of CI.
CREATE TABLE tcs_renumbered (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  old_case_id VARCHAR(120) NOT NULL,
  publish_seq BIGINT NOT NULL,
  non_ci_publish_seq BIGINT,
  CONSTRAINT pk_tcs_renumbered PRIMARY KEY (project_id, milestone_id, case_id)
);

INSERT INTO tcs_renumbered (project_id, milestone_id, case_id, old_case_id, publish_seq, non_ci_publish_seq)
SELECT l.project_id, l.milestone_id, l.case_id, a.old_case_id, MAX(u.publish_seq),
  MAX(CASE WHEN u.source <> 'CI' THEN u.publish_seq END)
FROM test_case_alias a
JOIN test_case_milestone l ON l.project_id = a.project_id AND l.case_id = a.new_case_id
JOIN test_result t ON t.case_id = a.old_case_id
JOIN test_run u ON u.id = t.run_id AND u.project_id = l.project_id AND u.milestone_id = l.milestone_id
  AND u.state = 'PUBLISHED' AND u.publish_seq > l.linked_seq
WHERE NOT EXISTS (SELECT 1 FROM test_case_state s
    WHERE s.project_id = l.project_id AND s.milestone_id = l.milestone_id AND s.case_id = l.case_id)
  AND NOT EXISTS (SELECT 1 FROM test_case_alias o
    WHERE o.project_id = a.project_id AND o.new_case_id = a.new_case_id AND o.old_case_id > a.old_case_id)
GROUP BY l.project_id, l.milestone_id, l.case_id, a.old_case_id;

-- 2. Their latest results. A pass on a retry stays out: whether it makes a case unstable follows from the earlier results, which
--    keep the number they were reported for.
INSERT INTO test_case_state (project_id, milestone_id, case_id, outcome, flaky_flag, last_run_id, publish_seq, result_at,
  non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, non_ci_result_at)
SELECT n.project_id, n.milestone_id, n.case_id, t.outcome, t.flaky_flag, u.id, u.publish_seq, u.published_at,
  o.outcome, o.flaky_flag, o.run_id, o.publish_seq, o.published_at
FROM tcs_renumbered n
JOIN test_run u ON u.project_id = n.project_id AND u.milestone_id = n.milestone_id AND u.publish_seq = n.publish_seq
JOIN test_result t ON t.run_id = u.id AND t.case_id = n.old_case_id
LEFT JOIN (
  SELECT r.project_id, r.milestone_id, r.publish_seq, r.published_at, p.run_id, p.case_id, p.outcome, p.flaky_flag
  FROM test_run r JOIN test_result p ON p.run_id = r.id
) o ON o.project_id = n.project_id AND o.milestone_id = n.milestone_id AND o.publish_seq = n.non_ci_publish_seq
  AND o.case_id = n.old_case_id
WHERE t.flaky_flag = 0 AND COALESCE(o.flaky_flag, 0) = 0;

-- 3. The counts of their milestones: these cases counted as not run until now. Results of CI count where test_cases and test_ci_gate
--    are on for the project, by its own value or by the default.
CREATE TABLE tms_renumbered (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  passed INTEGER NOT NULL,
  failed INTEGER NOT NULL,
  CONSTRAINT pk_tms_renumbered PRIMARY KEY (project_id, milestone_id)
);

INSERT INTO tms_renumbered (project_id, milestone_id, passed, failed)
SELECT c.project_id, c.milestone_id, SUM(CASE WHEN c.outcome = 'PASS' THEN 1 ELSE 0 END),
  SUM(CASE WHEN c.outcome IN ('FAIL', 'ERROR') THEN 1 ELSE 0 END)
FROM (
  SELECT n.project_id, n.milestone_id,
    CASE WHEN COALESCE(t.val_text, dt.default_val) = 'Y' AND COALESCE(g.val_text, dg.default_val) = 'Y' THEN s.outcome
      ELSE s.non_ci_outcome END AS outcome
  FROM tcs_renumbered n
  JOIN test_case_state s ON s.project_id = n.project_id AND s.milestone_id = n.milestone_id AND s.case_id = n.case_id
  JOIN test_case_milestone l ON l.project_id = n.project_id AND l.milestone_id = n.milestone_id AND l.case_id = n.case_id
    AND l.disabled_flag = 0
  JOIN test_case k ON k.project_id = n.project_id AND k.id = n.case_id AND k.state = 'ACTIVE'
  JOIN project_attr_def dt ON dt.attr_name = 'test_cases'
  JOIN project_attr_def dg ON dg.attr_name = 'test_ci_gate'
  LEFT JOIN project_attr t ON t.project_id = n.project_id AND t.attr_name = 'test_cases'
  LEFT JOIN project_attr g ON g.project_id = n.project_id AND g.attr_name = 'test_ci_gate'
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
