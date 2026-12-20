-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V59: a test case alias names two cases of its own project, and a test case has a title and a purpose that are more than
-- blanks. V56 (released in 17.0) keyed the cases of an alias by their id alone, so an alias of one project could name a case
-- of another; the renumbering of a project then left that alias on the old id, and the deletion of the old row failed. The
-- keys now hold the project as well, as every other link of a test case does. The data checks of this file
-- (MigrationDataCheckRepository) stop the run before it starts when a row would be refused, so the operator decides.

ALTER TABLE test_case_alias DROP CONSTRAINT fk_tca_old;
ALTER TABLE test_case_alias DROP CONSTRAINT fk_tca_new;
ALTER TABLE test_case_alias ADD CONSTRAINT fk_tca_old FOREIGN KEY (project_id, old_case_id)
  REFERENCES test_case (project_id, id);
ALTER TABLE test_case_alias ADD CONSTRAINT fk_tca_new FOREIGN KEY (project_id, new_case_id)
  REFERENCES test_case (project_id, id);

ALTER TABLE test_case DROP CONSTRAINT ck_test_case_text;
ALTER TABLE test_case ADD CONSTRAINT ck_test_case_text
  CHECK (kind_code NOT SIMILAR TO ' *' AND title NOT SIMILAR TO ' *' AND purpose NOT SIMILAR TO ' *' AND test_ref_key <> '');
