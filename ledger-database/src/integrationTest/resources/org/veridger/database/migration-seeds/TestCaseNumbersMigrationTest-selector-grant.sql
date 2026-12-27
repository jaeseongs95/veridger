-- SPDX-License-Identifier: AGPL-3.0-or-later

-- The right on the selectors (before V80). The test writes the name of the application account, an identifier,
-- in place of application_account: an identifier cannot be bound.
GRANT SELECT, INSERT, DELETE ON test_selector TO application_account;
