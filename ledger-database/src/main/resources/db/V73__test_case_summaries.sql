-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V73: a test case can have a summary, the few words that a list of cases shows in place of the title. No case gets one here: a
-- title cut short is not a summary.

ALTER TABLE test_case ADD COLUMN summary VARCHAR(100);
