-- SPDX-License-Identifier: AGPL-3.0-or-later

-- A table of the test's own in an empty schema, and what the test writes into it and reads from it, in the order
-- of the test.
CREATE TABLE kept (id INTEGER NOT NULL);
INSERT INTO kept (id) VALUES (1);
SELECT COUNT(*) FROM kept;
INSERT INTO kept (id) VALUES (2);
SELECT id FROM kept;
