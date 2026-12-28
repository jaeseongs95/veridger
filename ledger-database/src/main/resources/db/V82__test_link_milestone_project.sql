-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V82: a link of a test case names a milestone of its own project. The key of V80 named the milestone by its id alone, so the
-- database would have taken a milestone of another project; the key now names the project too, as the other tables that name a
-- milestone do. No release writes such a link; were one there, the new key would refuse it and the file would change nothing.

ALTER TABLE test_link DROP CONSTRAINT fk_tlink_milestone;
ALTER TABLE test_link ADD CONSTRAINT fk_tlink_milestone FOREIGN KEY (project_id, milestone_id) REFERENCES milestone (project_id, id);
