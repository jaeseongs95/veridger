-- SPDX-License-Identifier: AGPL-3.0-or-later

-- Every selector with all that the upgrade may change (before V80).
SELECT owner_id || ' ' || selector_no || ' ' || sel_mode || ' ' || pattern_kind || ' ' || pattern || ' ' || created_by || ' '
    || milestone_id
FROM test_selector ORDER BY owner_id, selector_no;
