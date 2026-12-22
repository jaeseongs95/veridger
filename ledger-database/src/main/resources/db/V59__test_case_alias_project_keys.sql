-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V59: a test case alias names two cases of its own project, and a test case has a title and a purpose that are more than
-- blanks. V56 (released in 17.0) keyed the cases of an alias by their id alone, so an alias of one project could name a case
-- of another; the renumbering of a project then left that alias on the old id, and the deletion of the old row failed. The
-- keys now hold the project as well, as every other link of a test case does. The data checks of this file
-- (MigrationDataCheckRepository) stop the run before it starts when a row would be refused, so the operator decides.
-- A blank is any character that shows nothing: the white space, space separators and blank fillers that the application strips
-- from the edges of a text (org.veridger.domain.value.VisibleText), and not the ASCII space alone.

ALTER TABLE test_case_alias DROP CONSTRAINT fk_tca_old;
ALTER TABLE test_case_alias DROP CONSTRAINT fk_tca_new;
ALTER TABLE test_case_alias ADD CONSTRAINT fk_tca_old FOREIGN KEY (project_id, old_case_id)
  REFERENCES test_case (project_id, id);
ALTER TABLE test_case_alias ADD CONSTRAINT fk_tca_new FOREIGN KEY (project_id, new_case_id)
  REFERENCES test_case (project_id, id);

ALTER TABLE test_case DROP CONSTRAINT ck_test_case_text;
ALTER TABLE test_case ADD CONSTRAINT ck_test_case_text
  CHECK (kind_code NOT SIMILAR TO
      '[\u0009-\u000D\u001C-\u0020\u00A0\u034F\u115F\u1160\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u2800\u3000\u3164\uFFA0]*'
    AND title NOT SIMILAR TO
      '[\u0009-\u000D\u001C-\u0020\u00A0\u034F\u115F\u1160\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u2800\u3000\u3164\uFFA0]*'
    AND purpose NOT SIMILAR TO
      '[\u0009-\u000D\u001C-\u0020\u00A0\u034F\u115F\u1160\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u2800\u3000\u3164\uFFA0]*'
    AND test_ref_key <> '');
