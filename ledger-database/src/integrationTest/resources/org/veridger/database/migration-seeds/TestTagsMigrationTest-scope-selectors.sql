-- SPDX-License-Identifier: AGPL-3.0-or-later

-- The selectors of every test scope, by project and owner (before V80).
SELECT project_id || ' ' || owner_id, sel_mode, pattern_kind, pattern FROM test_selector;
