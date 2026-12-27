-- SPDX-License-Identifier: AGPL-3.0-or-later

-- The text of the tags of each case that has one (before V64).
SELECT id, case_tags FROM test_case WHERE case_tags IS NOT NULL;
