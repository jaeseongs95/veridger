-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V81: a skipped result says nothing about its case, so it no longer moves the state of the case in its milestone. Until now a
-- skip took the place of the result before it: a case that had passed on one system and was skipped on another counted as not run.
-- Each state that a skip set goes back to the latest result of the case in the milestone that was not a skip, or goes away when
-- there is none. The counts of the milestones with such a state, or with a published skip result, are made again: a skip among
-- the latest results of a case that passed on a retry also changes whether it counts as unstable. A case that got another number
-- keeps the results of its earlier numbers.

-- 0. Every number of a case, its own included, as in V71: each step joins the numbers known so far, so the five steps follow 32
--    renumberings in a row.
CREATE TABLE tca_unskip (
  project_id VARCHAR(64) NOT NULL,
  old_case_id VARCHAR(120) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  CONSTRAINT pk_tca_unskip PRIMARY KEY (project_id, old_case_id, case_id)
);

INSERT INTO tca_unskip (project_id, old_case_id, case_id)
SELECT project_id, old_case_id, new_case_id FROM test_case_alias;

INSERT INTO tca_unskip (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tca_unskip a
JOIN tca_unskip b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tca_unskip c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tca_unskip (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tca_unskip a
JOIN tca_unskip b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tca_unskip c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tca_unskip (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tca_unskip a
JOIN tca_unskip b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tca_unskip c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tca_unskip (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tca_unskip a
JOIN tca_unskip b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tca_unskip c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tca_unskip (project_id, old_case_id, case_id)
SELECT DISTINCT a.project_id, a.old_case_id, b.case_id FROM tca_unskip a
JOIN tca_unskip b ON b.project_id = a.project_id AND b.old_case_id = a.case_id
WHERE NOT EXISTS (SELECT 1 FROM tca_unskip c
  WHERE c.project_id = a.project_id AND c.old_case_id = a.old_case_id AND c.case_id = b.case_id);

INSERT INTO tca_unskip (project_id, old_case_id, case_id)
SELECT c.project_id, c.id, c.id FROM test_case c
WHERE NOT EXISTS (SELECT 1 FROM tca_unskip e
  WHERE e.project_id = c.project_id AND e.old_case_id = c.id AND e.case_id = c.id);

-- 1. The results of the cases whose latest result is a skip, without the skips, numbered from the newest on: once all of them and
--    once those of the runs that are not of CI. The results are collected first and joined with their runs after that: joined in
--    one statement, a database without statistics of the tables made above may pair every run of a project with every number.
CREATE TABLE tcr_unskip (
  run_id VARCHAR(120) NOT NULL,
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  old_case_id VARCHAR(120) NOT NULL,
  outcome VARCHAR(5) NOT NULL,
  flaky_flag INTEGER NOT NULL,
  CONSTRAINT pk_tcr_unskip PRIMARY KEY (run_id, project_id, milestone_id, case_id, old_case_id)
);

INSERT INTO tcr_unskip (run_id, project_id, milestone_id, case_id, old_case_id, outcome, flaky_flag)
SELECT t.run_id, s.project_id, s.milestone_id, s.case_id, t.case_id, t.outcome, t.flaky_flag
FROM test_case_state s
JOIN tca_unskip e ON e.project_id = s.project_id AND e.case_id = s.case_id
JOIN test_result t ON t.case_id = e.old_case_id AND t.outcome <> 'SKIP'
WHERE s.outcome = 'SKIP' OR s.non_ci_outcome = 'SKIP';

CREATE TABLE tcs_unskip (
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
  CONSTRAINT pk_tcs_unskip PRIMARY KEY (project_id, milestone_id, case_id, place)
);

INSERT INTO tcs_unskip (project_id, milestone_id, case_id, outcome, flaky_flag, run_id, publish_seq, published_at, place,
  non_ci_place)
SELECT r.project_id, r.milestone_id, r.case_id, r.outcome, r.flaky_flag, u.id, u.publish_seq, u.published_at,
  ROW_NUMBER() OVER (PARTITION BY r.project_id, r.milestone_id, r.case_id ORDER BY u.publish_seq DESC, r.old_case_id DESC),
  CASE WHEN u.source <> 'CI' THEN ROW_NUMBER() OVER (PARTITION BY r.project_id, r.milestone_id, r.case_id,
    CASE WHEN u.source = 'CI' THEN 1 ELSE 0 END ORDER BY u.publish_seq DESC, r.old_case_id DESC) END
FROM tcr_unskip r
JOIN test_run u ON u.id = r.run_id AND u.project_id = r.project_id AND u.milestone_id = r.milestone_id
  AND u.state = 'PUBLISHED';

-- 2. The milestones whose counts change.
CREATE TABLE tms_unskip (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  ci_counts INTEGER NOT NULL,
  CONSTRAINT pk_tms_unskip PRIMARY KEY (project_id, milestone_id)
);

INSERT INTO tms_unskip (project_id, milestone_id, ci_counts)
SELECT d.project_id, d.milestone_id,
  CASE WHEN COALESCE(t.val_text, dt.default_val) = 'Y' AND COALESCE(g.val_text, dg.default_val) = 'Y' THEN 1 ELSE 0 END
FROM (SELECT s.project_id, s.milestone_id FROM test_case_state s
  WHERE s.outcome = 'SKIP' OR s.non_ci_outcome = 'SKIP'
  UNION
  SELECT u.project_id, u.milestone_id FROM test_run u
  WHERE u.state = 'PUBLISHED' AND EXISTS (SELECT 1 FROM test_result t WHERE t.run_id = u.id AND t.outcome = 'SKIP')) d
JOIN project_attr_def dt ON dt.attr_name = 'test_cases'
JOIN project_attr_def dg ON dg.attr_name = 'test_ci_gate'
LEFT JOIN project_attr t ON t.project_id = d.project_id AND t.attr_name = 'test_cases'
LEFT JOIN project_attr g ON g.project_id = d.project_id AND g.attr_name = 'test_ci_gate';

-- 3. The states of the runs that are not of CI: the latest result that is not a skip, or none.
UPDATE test_case_state SET (non_ci_outcome, non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, non_ci_result_at) = (
  SELECT n.outcome, n.flaky_flag, n.run_id, n.publish_seq, n.published_at FROM tcs_unskip n
  WHERE n.project_id = test_case_state.project_id AND n.milestone_id = test_case_state.milestone_id
    AND n.case_id = test_case_state.case_id AND n.non_ci_place = 1)
WHERE non_ci_outcome = 'SKIP';

-- 4. The states of all runs, where a result that is not a skip is left. The other states go: their cases have no result but skips.
UPDATE test_case_state SET (outcome, flaky_flag, last_run_id, publish_seq, result_at) = (
  SELECT n.outcome, n.flaky_flag, n.run_id, n.publish_seq, n.published_at FROM tcs_unskip n
  WHERE n.project_id = test_case_state.project_id AND n.milestone_id = test_case_state.milestone_id
    AND n.case_id = test_case_state.case_id AND n.place = 1)
WHERE outcome = 'SKIP'
  AND EXISTS (SELECT 1 FROM tcs_unskip n
    WHERE n.project_id = test_case_state.project_id AND n.milestone_id = test_case_state.milestone_id
      AND n.case_id = test_case_state.case_id AND n.place = 1);

DELETE FROM test_case_state WHERE outcome = 'SKIP';

-- 5. The cases of those milestones that count, each with its latest result after it was linked: of every run, or of the runs that
--    are not of CI.
CREATE TABLE tcm_unskip (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  linked_seq BIGINT NOT NULL,
  ci_counts INTEGER NOT NULL,
  outcome VARCHAR(5),
  flaky_flag INTEGER,
  CONSTRAINT pk_tcm_unskip PRIMARY KEY (project_id, milestone_id, case_id)
);

INSERT INTO tcm_unskip (project_id, milestone_id, case_id, linked_seq, ci_counts, outcome, flaky_flag)
SELECT l.project_id, l.milestone_id, l.case_id, l.linked_seq, m.ci_counts,
  CASE WHEN m.ci_counts = 1 AND s.publish_seq > l.linked_seq THEN s.outcome
    WHEN m.ci_counts = 0 AND s.non_ci_publish_seq > l.linked_seq THEN s.non_ci_outcome END,
  CASE WHEN m.ci_counts = 1 AND s.publish_seq > l.linked_seq THEN s.flaky_flag
    WHEN m.ci_counts = 0 AND s.non_ci_publish_seq > l.linked_seq THEN s.non_ci_flaky_flag END
FROM tms_unskip m
JOIN test_case_milestone l ON l.project_id = m.project_id AND l.milestone_id = m.milestone_id AND l.disabled_flag = 0
JOIN test_case c ON c.project_id = l.project_id AND c.id = l.case_id AND c.state = 'ACTIVE'
LEFT JOIN test_case_state s ON s.project_id = l.project_id AND s.milestone_id = l.milestone_id AND s.case_id = l.case_id;

-- 6. A case that passed only on a retry, now and in at least 3 of its latest 5 results that are not skips, counts as failed. The
--    results of its earlier numbers are among them.
UPDATE tcm_unskip SET outcome = 'FAIL'
WHERE outcome = 'PASS' AND flaky_flag = 1
  AND EXISTS (
    SELECT 1 FROM (
      SELECT r.project_id, r.milestone_id, r.case_id, r.retried,
        ROW_NUMBER() OVER (PARTITION BY r.project_id, r.milestone_id, r.case_id ORDER BY r.publish_seq DESC) AS newest
      FROM (
        SELECT k.project_id, k.milestone_id, k.case_id, t.flaky_flag AS retried, u.publish_seq
        FROM tcm_unskip k
        JOIN tca_unskip e ON e.project_id = k.project_id AND e.case_id = k.case_id
        JOIN test_result t ON t.case_id = e.old_case_id AND t.outcome <> 'SKIP'
        JOIN test_run u ON u.id = t.run_id AND u.project_id = k.project_id AND u.milestone_id = k.milestone_id
        WHERE k.outcome = 'PASS' AND k.flaky_flag = 1 AND u.state = 'PUBLISHED' AND u.publish_seq > k.linked_seq
          AND (k.ci_counts = 1 OR u.source <> 'CI')
      ) r
    ) w
    WHERE w.newest <= 5 AND w.project_id = tcm_unskip.project_id AND w.milestone_id = tcm_unskip.milestone_id
      AND w.case_id = tcm_unskip.case_id
    HAVING SUM(w.retried) >= 3
  );

-- 7. The counts.
UPDATE test_ms_summary SET
  member_count = (SELECT COUNT(*) FROM tcm_unskip k
    WHERE k.project_id = test_ms_summary.project_id AND k.milestone_id = test_ms_summary.milestone_id),
  pass_count = (SELECT COUNT(*) FROM tcm_unskip k
    WHERE k.project_id = test_ms_summary.project_id AND k.milestone_id = test_ms_summary.milestone_id AND k.outcome = 'PASS'),
  fail_count = (SELECT COUNT(*) FROM tcm_unskip k
    WHERE k.project_id = test_ms_summary.project_id AND k.milestone_id = test_ms_summary.milestone_id
      AND k.outcome IN ('FAIL', 'ERROR')),
  not_run_count = (SELECT COUNT(*) FROM tcm_unskip k
    WHERE k.project_id = test_ms_summary.project_id AND k.milestone_id = test_ms_summary.milestone_id AND k.outcome IS NULL),
  version = version + 1
WHERE EXISTS (
  SELECT 1 FROM tms_unskip m WHERE m.project_id = test_ms_summary.project_id AND m.milestone_id = test_ms_summary.milestone_id
);

DROP TABLE tcm_unskip;
DROP TABLE tms_unskip;
DROP TABLE tcs_unskip;
DROP TABLE tcr_unskip;
DROP TABLE tca_unskip;
