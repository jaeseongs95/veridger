-- SPDX-License-Identifier: AGPL-3.0-or-later

-- Takes the tags that are longer than a name out of the selectors and the cases (before V64).
DELETE FROM test_selector WHERE selector_no = 2;
UPDATE test_case SET case_tags = 'web' WHERE id = 'a-2';
