-- SPDX-License-Identifier: AGPL-3.0-or-later

-- Each selector with its owner and number (before V80).
SELECT owner_id || ' ' || selector_no || ' ' || pattern FROM test_selector ORDER BY 1;
