-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V48: the lists of history entities, write operations and session grant scopes learn the test cases.

ALTER TABLE history DROP CONSTRAINT ck_history_entity;
ALTER TABLE history ADD CONSTRAINT ck_history_entity CHECK (entity IN ('ISSUE', 'SPEC', 'TASK', 'CRITERION',
  'DELIVERABLE', 'ISSUE_TASK', 'ISSUE_SPEC', 'SPEC_TASK', 'ISSUE_RELATION', 'CRITERION_LINK', 'ISSUE_CASE', 'MILESTONE',
  'ADR', 'ADR_LINK', 'VERIFICATION', 'TEST_CASE', 'TEST_PLAN', 'TEST_RUN', 'TEST_SCOPE'));

ALTER TABLE session_grant DROP CONSTRAINT ck_session_grant_scope;
ALTER TABLE session_grant ADD CONSTRAINT ck_session_grant_scope CHECK (grant_scope IN (
  'ISSUE', 'SPEC', 'TASK', 'DELIVERABLE', 'VERIFY',
  'ISSUE_CREATE', 'ISSUE_UPDATE', 'SPEC_CREATE', 'SPEC_UPDATE',
  'TASK_CREATE', 'TASK_UPDATE', 'CRITERION_CREATE', 'CRITERION_UPDATE',
  'DELIVERABLE_ADD', 'DELIVERABLE_EDIT', 'MILESTONE_CREATE', 'MILESTONE_UPDATE',
  'ADR_CREATE', 'ADR_UPDATE', 'VERIFICATION_REC',
  'TEST_SYNC', 'TEST_UPLOAD', 'TEST_SCOPE', 'TEST_REVIEW'
));

ALTER TABLE request_receipt DROP CONSTRAINT ck_receipt_operation;
ALTER TABLE request_receipt ADD CONSTRAINT ck_receipt_operation CHECK (operation IN ('SAVE', 'TRANSITION',
  'RECORD_DELIVERABLE', 'RECORD_CASE', 'LINK', 'CORRECT', 'BATCH', 'ADR_SAVE', 'RECORD_VERIFICATION',
  'TEST_SYNC', 'TEST_RESULTS'));
