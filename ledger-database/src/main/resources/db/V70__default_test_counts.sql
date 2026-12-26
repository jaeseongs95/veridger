-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V70: the stored counts of a milestone follow the defaults of test_cases and test_ci_gate. A change of such a default did not
-- count the milestones of the projects that follow it again, and V68 counted them without looking at the default.

-- 1. The milestones to count again: those of the projects without a value of their own, and only when the owner has changed the
--    definition of the attribute. With the definitions as they were made there is no row, and the rest of the file does nothing.
CREATE TABLE tms_recount (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  ci_counts INTEGER NOT NULL,
  CONSTRAINT pk_tms_recount PRIMARY KEY (project_id, milestone_id)
);

INSERT INTO tms_recount (project_id, milestone_id, ci_counts)
SELECT s.project_id, s.milestone_id,
  CASE WHEN COALESCE(t.val_text, dt.default_val) = 'Y' AND COALESCE(g.val_text, dg.default_val) = 'Y' THEN 1 ELSE 0 END
FROM project_attr_def dt
JOIN project_attr_def dg ON dg.attr_name = 'test_ci_gate'
CROSS JOIN test_ms_summary s
LEFT JOIN project_attr t ON t.project_id = s.project_id AND t.attr_name = 'test_cases'
LEFT JOIN project_attr g ON g.project_id = s.project_id AND g.attr_name = 'test_ci_gate'
WHERE dt.attr_name = 'test_cases'
  AND ((dt.version > 0 AND t.project_id IS NULL) OR (dg.version > 0 AND g.project_id IS NULL));

-- 2. Their cases that count, each with its latest result after it was linked: of every run, or of the runs that are not of CI.
CREATE TABLE tcm_recount (
  project_id VARCHAR(64) NOT NULL,
  milestone_id VARCHAR(200) NOT NULL,
  case_id VARCHAR(120) NOT NULL,
  linked_seq BIGINT NOT NULL,
  ci_counts INTEGER NOT NULL,
  outcome VARCHAR(5),
  flaky_flag INTEGER,
  CONSTRAINT pk_tcm_recount PRIMARY KEY (project_id, milestone_id, case_id)
);

INSERT INTO tcm_recount (project_id, milestone_id, case_id, linked_seq, ci_counts, outcome, flaky_flag)
SELECT l.project_id, l.milestone_id, l.case_id, l.linked_seq, m.ci_counts,
  CASE WHEN m.ci_counts = 1 AND s.publish_seq > l.linked_seq THEN s.outcome
    WHEN m.ci_counts = 0 AND s.non_ci_publish_seq > l.linked_seq THEN s.non_ci_outcome END,
  CASE WHEN m.ci_counts = 1 AND s.publish_seq > l.linked_seq THEN s.flaky_flag
    WHEN m.ci_counts = 0 AND s.non_ci_publish_seq > l.linked_seq THEN s.non_ci_flaky_flag END
FROM tms_recount m
JOIN test_case_milestone l ON l.project_id = m.project_id AND l.milestone_id = m.milestone_id AND l.disabled_flag = 0
JOIN test_case c ON c.project_id = l.project_id AND c.id = l.case_id AND c.state = 'ACTIVE'
LEFT JOIN test_case_state s ON s.project_id = l.project_id AND s.milestone_id = l.milestone_id AND s.case_id = l.case_id;

-- 3. A case that passed only on a retry, now and in at least 3 of its latest 5 results, counts as failed.
UPDATE tcm_recount SET outcome = 'FAIL'
WHERE outcome = 'PASS' AND flaky_flag = 1
  AND EXISTS (
    SELECT 1 FROM (
      SELECT r.project_id, r.milestone_id, r.case_id, r.retried,
        ROW_NUMBER() OVER (PARTITION BY r.project_id, r.milestone_id, r.case_id ORDER BY r.publish_seq DESC) AS newest
      FROM (
        SELECT k.project_id, k.milestone_id, k.case_id, t.flaky_flag AS retried, u.publish_seq
        FROM tcm_recount k
        JOIN test_result t ON t.case_id = k.case_id
        JOIN test_run u ON u.id = t.run_id AND u.project_id = k.project_id AND u.milestone_id = k.milestone_id
        WHERE k.outcome = 'PASS' AND k.flaky_flag = 1 AND u.state = 'PUBLISHED' AND u.publish_seq > k.linked_seq
          AND (k.ci_counts = 1 OR u.source <> 'CI')
      ) r
    ) w
    WHERE w.newest <= 5 AND w.project_id = tcm_recount.project_id AND w.milestone_id = tcm_recount.milestone_id
      AND w.case_id = tcm_recount.case_id
    HAVING SUM(w.retried) >= 3
  );

-- 4. The counts.
UPDATE test_ms_summary SET
  member_count = (SELECT COUNT(*) FROM tcm_recount k
    WHERE k.project_id = test_ms_summary.project_id AND k.milestone_id = test_ms_summary.milestone_id),
  pass_count = (SELECT COUNT(*) FROM tcm_recount k
    WHERE k.project_id = test_ms_summary.project_id AND k.milestone_id = test_ms_summary.milestone_id AND k.outcome = 'PASS'),
  fail_count = (SELECT COUNT(*) FROM tcm_recount k
    WHERE k.project_id = test_ms_summary.project_id AND k.milestone_id = test_ms_summary.milestone_id
      AND k.outcome IN ('FAIL', 'ERROR')),
  not_run_count = (SELECT COUNT(*) FROM tcm_recount k
    WHERE k.project_id = test_ms_summary.project_id AND k.milestone_id = test_ms_summary.milestone_id
      AND (k.outcome IS NULL OR k.outcome = 'SKIP')),
  version = version + 1
WHERE EXISTS (
  SELECT 1 FROM tms_recount m WHERE m.project_id = test_ms_summary.project_id AND m.milestone_id = test_ms_summary.milestone_id
);

DROP TABLE tcm_recount;
DROP TABLE tms_recount;
