# 인덱스

[English](database-indexes.md) · [문서 목차](guide.ko.md)

스키마에 남아 있는 인덱스 가운데 `CREATE INDEX`나 `CREATE UNIQUE INDEX` 문이 만든 것마다 목적, 그 인덱스를 쓰는 쿼리, 쿼리가 찾는 열을 적는다.
테이블의 기본 키와 `UNIQUE` 제약이 만드는 인덱스는 넣지 않는다.
쿼리는 `org.veridger.database.repository`의 리포지터리와 메서드로 적고, 여러 상태를 한 번에 읽는 리포지터리는 메서드 없이 적는다.
인덱스를 더하거나 없애는 스키마 파일은 이 표를 함께 고친다.

| 테이블 | 인덱스 | 목적 | 쿼리 | 같은 값으로 찾는 열 | 범위와 순서로 읽는 열 |
|---|---|---|---|---|---|
| `admin_session_family` | `ix_admin_sess_fam_rev_exp` | 콘솔의 살아 있는 로그인과 정리할 종료된 로그인 | `AdminSessionRepository.findLiveFamilies`, `AdminSessionRepository.revokeAllLive`, `AdminSessionRepository.pruneExpiredAndRevoked` | `revoked_at` | `expires_at` |
| `admin_session_token` | `ix_admin_sess_tok_fam` | 한 로그인의 토큰 | `AdminSessionRepository.findUnrotatedTokens`, `AdminSessionRepository.pruneExpiredAndRevoked` | `family_id` | - |
| `adr` | `ix_adr_superseded` | 한 결정이 대체한 결정들 | `AdrRepository.supersededBy` | `superseded_by` | - |
| `adr_link` | `ix_adr_link_adr` | 한 결정의 연결 | `AdrRepository.links` | `adr_id` | - |
| `deliverable` | `ix_deliverable_target` | 한 항목의 산출물 | `DeliverableRepository.findByTargetEntityAndTargetIdOrderById`, `DeliverableQueryRepository.of`, `AttentionQueryRepository` | `target_entity`, `target_id` | `id` (순서) |
| `history` | `ix_history_attachment` | 첨부를 가리키는 이력 | `HistoryQueryRepository.attachmentInProjects`, `AttachmentRepository.unreferencedIds` | `attachment_id` | - |
| `history` | `ix_history_entity_id` | 한 항목의 이력 | `HistoryRepository.findByEntityAndEntityIdOrderById`, `HistoryQueryRepository.idsOfEntity`, `HistoryQueryRepository.latestTransition` | `entity_id` | - |
| `history` | `ix_history_occurred` | 한 기간의 이력 | `HistoryQueryRepository.positions` | - | `occurred_at` (범위, 순서); `project_id` (거름) |
| `history` | `ix_history_owner` | 한 항목의 연결과 산출물의 이력 | `HistoryQueryRepository.positions` | `owner_key` | - |
| `history` | `ix_history_return` | 검수자가 작업을 반려한 행 | `ReviewWorkRepository.count`, `ReviewWorkRepository.page` | `login`, `entity`, `from_state`, `to_state` | - |
| `history_milestone` | `ix_hms_milestone` | 한 기간의 마일스톤 이력 | `HistoryQueryRepository.positions`, `HistoryQueryRepository.count` | `project_id`, `milestone_id` | `occurred_at` (범위, 순서) |
| `issue` | `ix_issue_created` | 모든 프로젝트의 날짜별 이슈 등록 수: 테이블 대신 인덱스 전체를 읽는다. 프로젝트와 낱말이 없는 검색의 최신 행 | `StatsQueryRepository.issuesCreatedPerDay`, `SearchQueryRepository.page` | - | `created_at`, `id` (순서) |
| `issue` | `ix_issue_merged_into` | 한 이슈로 병합된 이슈 | `MergeChainRepository.childrenOf` | `merged_into` | - |
| `issue` | `ix_issue_proj_sev_stat` | 심각도와 상태별 이슈 수 | `StatsQueryRepository.issueBreakdown` | `project_id` | `severity`, `status` (묶음) |
| `issue` | `ix_issue_proj_stat_id` | 주의가 필요한 상태의 프로젝트 이슈 | `AttentionQueryRepository` | `project_id`, `status` | `id` (범위, 순서) |
| `issue` | `ix_issue_project` | 등록 순서의 프로젝트 이슈 | `IssueQueryRepository.page` | `project_id` | `created_at`, `id` (범위, 순서) |
| `issue` | `ix_issue_project_updated` | 변경 순서의 프로젝트 이슈 | `IssueQueryRepository.page` | `project_id` | `updated_at`, `id` (범위, 순서) |
| `issue` | `ix_issue_stat_id` | 주의가 필요한 상태의 전체 이슈 | `AttentionQueryRepository` | `status` | `id` (범위, 순서) |
| `issue_case` | `ix_issue_case_issue` | 한 이슈의 관찰 사례 | `IssueCaseRepository.findByIssueIdOrderById`, `IssueCaseRepository.findByIssueIdInOrderById` | `issue_id` | `id` (순서) |
| `issue_relation` | `ix_issue_relation_b` | 한 이슈로 들어오는 관계 | `LinkRepository.relationsOf` | `b` | `a`, `kind` (순서) |
| `issue_rule_link` | `ix_irl_rule` | 한 작업 규칙에 연결된 이슈 | `LinkRepository.issuesOfRule` | `rule_id` | `issue_id` (순서) |
| `issue_spec` | `ix_issue_spec_spec` | 한 명세의 이슈 | `LinkRepository.issuesOfSpec` | `spec_id` | `issue_id` (순서) |
| `issue_task` | `ix_issue_task_task` | 한 작업의 이슈 | `LinkRepository.issuesOfTask`, `IssueQueryRepository.page` | `task_id` | `issue_id` (순서) |
| `ledger_session` | `ux_ledger_session_author_no` | 한 작성자의 세션, 최신 번호부터 | `LedgerSessionRepository.lockLatest`, `LedgerSessionRepository.findByAuthors` | `author_id` | `session_no` (순서) |
| `milestone_item` | `ix_ms_item_by_item` | 한 항목의 마일스톤 | `MilestoneRepository.namesForItems`, `HistoryMilestoneRepository.linkedNow` | `project_id`, `item_kind`, `item_id` | - |
| `oauth_auth_code` | `ix_oauth_acode_client` | 클라이언트에 남은 코드가 있는지 | `OAuthClientRepository.deleteUnusedDynamic` | `client_id` | - |
| `oauth_auth_code` | `ix_oauth_acode_code` | 클라이언트가 교환하는 코드 | `OAuthAuthCodeRepository.findByCodeHash` | `code_hash` | - |
| `oauth_auth_code` | `ix_oauth_acode_exp` | 정리할 만료 코드 | `OAuthAuthCodeRepository.pruneExpired` | - | `expires_at` (범위, 순서) |
| `oauth_pending_consent` | `ix_oauth_pend_client` | 한 클라이언트의 대기 요청 | `OAuthClientRepository.deleteUnusedDynamic` | `client_id` | - |
| `oauth_pending_consent` | `ix_oauth_pend_exp` | 만료되지 않은 대기 요청과 만료된 요청 | `OAuthPendingConsentRepository.countLive`, `OAuthPendingConsentRepository.pruneExpiredOrConsumed` | - | `expires_at` (범위, 순서) |
| `oauth_refresh_token` | `ix_oauth_rtok_family` | 한 로그인의 갱신 토큰 | `OAuthTokenRepository.findFamiliesOfLiveClients` | `family_id` | - |
| `oauth_token_family` | `ix_oauth_tfam_author` | 한 작성자의 로그인, 최신 순 | `OAuthTokenRepository.familyPageFiltered`, `OAuthTokenRepository.countFamiliesFiltered` | `author_id` | `created_at` (순서) |
| `oauth_token_family` | `ix_oauth_tfam_client` | 한 클라이언트의 로그인 | `OAuthTokenRepository.revokeLiveFamiliesForClient`, `OAuthTokenRepository.countLiveFamiliesByClient` | `client_id` | - |
| `oauth_token_family` | `ix_oauth_tfam_rev_exp` | 클라이언트의 살아 있는 로그인과 정리할 종료된 로그인 | `OAuthTokenRepository.findLiveFamilies`, `OAuthTokenRepository.revokeAllLiveFamilies` | `revoked_at` | `expires_at` |
| `owner_audit` | `ix_owner_audit_subject` | 한 대상의 감사 기록 | `OwnerAuditRepository.findBySubjectOrderById` | `subject` | `id` (순서) |
| `session_grant` | `ix_session_grant_author` | 한 세션의 권한 | `GrantStateRepository.findLive`, `GrantStateRepository.liveReadProjectIds`, `LedgerSessionRepository.listedPage` | `author_id`, `project_id`, `grant_scope` | - |
| `session_grant` | `ix_session_grant_live` | 프로젝트 또는 전체 세션의 살아 있는 권한 | `WorkRuleReadRepository.unackedAuthorCounts`, `GrantStateRepository.hasLiveScopeOnProject` | `revoked_at` | `project_id` (거름) |
| `session_grant` | `ix_session_grant_project` | 프로젝트의 권한을 받았거나 받았던 세션 | `HistoryQueryRepository.possibleAuthors` | `project_id` | - |
| `spec` | `ix_spec_created` | 모든 프로젝트의 날짜별 명세 등록 수: 테이블 대신 인덱스 전체를 읽는다. 프로젝트와 낱말이 없는 검색의 최신 행 | `StatsQueryRepository.specsCreatedPerDay`, `SearchQueryRepository.page` | - | `created_at`, `id` (순서) |
| `spec` | `ix_spec_parent` | 한 명세의 하위 명세 | `SpecRepository.findByParentId`, `SpecRepository.findByParentIdIn` | `parent_id` | - |
| `spec` | `ix_spec_proj_stat_id` | 검수를 기다리는 프로젝트의 완료 명세 | `AttentionQueryRepository`, `StatsQueryRepository.specsByStatus` | `project_id`, `status` | `id` (범위, 순서) |
| `spec` | `ix_spec_project` | 등록 순서의 프로젝트 명세 | `SpecQueryRepository.page` | `project_id` | `created_at`, `id` (범위, 순서) |
| `spec` | `ix_spec_project_updated` | 변경 순서의 프로젝트 명세 | `SpecQueryRepository.page` | `project_id` | `updated_at`, `id` (범위, 순서) |
| `spec` | `ix_spec_stat_id` | 검수를 기다리는 전체 완료 명세 | `AttentionQueryRepository` | `status` | `id` (범위, 순서) |
| `spec_task` | `ix_spec_task_task` | 한 작업의 명세 | `LinkRepository.specsOfTask` | `task_id` | `spec_id` (순서) |
| `task` | `ix_task_created` | 모든 프로젝트의 날짜별 작업 등록 수: 테이블 대신 인덱스 전체를 읽는다. 프로젝트와 낱말이 없는 검색의 최신 행 | `StatsQueryRepository.tasksCreatedPerDay`, `SearchQueryRepository.page` | - | `created_at`, `id` (순서) |
| `task` | `ix_task_proj_stat_id` | 주의가 필요한 상태의 프로젝트 작업 | `AttentionQueryRepository`, `StatsQueryRepository.tasksByState` | `project_id`, `state` | `id` (범위, 순서) |
| `task` | `ix_task_project` | 등록 순서의 프로젝트 작업 | `TaskQueryRepository.page` | `project_id` | `created_at`, `id` (범위, 순서) |
| `task` | `ix_task_project_updated` | 변경 순서의 프로젝트 작업 | `TaskQueryRepository.page` | `project_id` | `updated_at`, `id` (범위, 순서) |
| `task` | `ix_task_stat_id` | 주의가 필요한 상태의 전체 작업 | `AttentionQueryRepository` | `state` | `id` (범위, 순서) |
| `test_case` | `ix_test_case_prior` | 17.0 이전 ID를 가졌던 케이스 | `TestCaseRepository.findByPriorId`, `HistoryQueryRepository.equivalentTestCaseIds` | `prior_id` | - |
| `test_case` | `ix_test_case_proj_state` | 프로젝트의 활성 케이스 | `TestCaseRepository.activeCasesOfProject` | `project_id`, `state` | `case_no` (순서) |
| `test_case_alias` | `ix_tca_new` | 한 케이스의 예전 번호 | `TestCaseRepository.aliasesByCase` | `project_id`, `new_case_id` | - |
| `test_case_milestone` | `ix_tcm_milestone` | 한 마일스톤의 케이스 | `TestCaseRepository.milestoneLinks`, `TestCaseRepository.milestoneCasePage`, `TestCaseRepository.scopeCandidatesOfMilestone`, `TestRunRepository.stateCounts`, `TestRunRepository.flakyInWindow` | `project_id`, `milestone_id` | `case_id` (범위, 순서) |
| `test_case_tag` | `ix_tctg_tag` | 한 태그가 붙은 케이스 | `TestTagRepository.casesOfTags`, `TestCaseRepository.scopeCandidatesOfRule` | `project_id`, `tag_code` | `case_id` (순서) |
| `test_case_test` | `ix_tct_suite` | 한 스위트의 시험 | `LinkedTestRepository.ofSuite`, `LinkedTestRepository.replaceSuite` | `project_id`, `suite` | `case_id` (순서) |
| `test_ci_exchange` | `ix_test_ci_exchange_exp` | 정리할 만료 CI 토큰 | `CiExchangeTokenRepository.pruneExpired` | - | `expires_at` (범위, 순서) |
| `test_ci_exchange` | `ix_test_ci_exchange_trust` | 한 신뢰 정책의 살아 있는 CI 토큰 | `CiExchangeTokenRepository.revokeByTrustId` | `trust_id`, `revoked_at` | - |
| `test_ci_token` | `ix_test_ci_token_proj` | 프로젝트의 CI 토큰 | `CiTokenRepository.listByProject` | `project_id` | `created_at` (순서) |
| `test_completion_waiver` | `ix_tcwv_target` | 시험 없이 완료한 기록 | `TestCompletionWaiverRepository.ofTarget`, `AttentionQueryRepository` | `target_entity`, `target_id` | `history_id` (순서) |
| `test_ingest` | `ix_ting_project` | 프로젝트에 올린 파일 | `TestIngestRepository.ofRun`, `TestIngestRepository.latestOfRuns`, `TestIngestRepository.stagedManifest` | `project_id`, `state` | - |
| `test_ingest` | `ix_ting_purge` | 보관 기간이 지난 파일과 그 크기 | `TestIngestRepository.due`, `TestIngestRepository.keptBytes` | `state` | `purge_after` (범위) |
| `test_job` | `ix_tjob_state` | 접수했으나 아무도 실행하지 않는 호출과, 정리할 끝난 호출 | `TestJobRepository.left`, `TestJobRepository.deleteEnded` | `state` | `changed_at` (범위) |
| `test_oidc_jti` | `ix_test_oidc_jti_exp` | 정리할 사용된 CI 신원 | `OidcJtiRepository.pruneExpired` | - | `expires_at` (범위, 순서) |
| `test_oidc_trust` | `ix_test_oidc_trust_iss` | 한 발급자의 활성 신뢰 정책 | `OidcTrustRepository.hasActivePolicyForIssuer` | `issuer`, `state` | - |
| `test_oidc_trust` | `ix_test_oidc_trust_proj` | 프로젝트의 신뢰 정책 | `OidcTrustRepository.listActiveByProjectAndIssuer`, `OidcTrustRepository.listByProject` | `project_id`, `state` | `id` (순서) |
| `test_result` | `ix_tres_case` | 한 케이스의 결과 | `TestRunRepository.flakyInWindow`, `TestRunRepository.caseResults` | `case_id` | `run_id` (순서) |
| `test_link` | `ix_tlink_milestone` | 한 마일스톤의 테스트 범위 연결 | `TestScopeRepository.linksOfMilestone` | `milestone_id` | `owner_entity`, `owner_id` (순서) |
| `test_link` | `ix_tlink_pattern` | 케이스를 가리키는 연결 | `TestScopeRepository.linksOfCases`, `TestScopeRepository.linkedCases`, `TestCaseRepository.casePage` | `project_id`, `pattern_kind`, `pattern` | - |
| `test_run` | `ix_trun_milestone` | 번호 순서의 마일스톤 실행 | `TestRunRepository.runs`, `TestRunRepository.runPage` | `milestone_id` | `run_no` (범위, 순서) |
| `test_run` | `ix_trun_proj_ms_pub` | 한 마일스톤의 최신 공개 실행 | `TestRunRepository.flakyInWindow` | `project_id`, `milestone_id` | `publish_seq` (범위, 순서) |
| `test_run` | `ix_trun_proj_ms_pub_nonci` | CI가 보고하지 않은 최신 공개 실행 | `TestRunRepository.flakyInWindow` | `project_id`, `milestone_id` | `publish_seq` (범위, 순서) |
| `test_scope_drop` | `ix_tsd_milestone` | 한 마일스톤이나 그 안의 일에서 충족되지 않은 채 빠진 케이스 | `TestScopeDropRepository.casePage`, `TestScopeDropRepository.countOfMilestone`, `TestScopeDropRepository.ofMilestone`, `TestScopeDropRepository.deleteReturned` | `milestone_id`, `case_id` | - |
| `test_scope_member` | `ix_tsm_milestone` | 한 마일스톤의 시험 범위 구성원 | `TestScopeRepository.membersOfMilestone` | `milestone_id`, `case_id` | - |
| `test_scope_member` | `ix_tsm_proj_case` | 한 케이스가 든 시험 범위 | `TestScopeRepository.ownersOfCases`, `TestScopeRepository.removeCaseFromMilestone` | `project_id`, `case_id` | - |
| `upload_staging` | `ix_upload_staging_state_expiry` | 시간이 지난 업로드와 열린 업로드 | `UploadStagingRepository.expired`, `UploadStagingRepository.declaredOpenBytes` | `state` | `expires_at` (범위, 순서) |
| `verification` | `ix_verification_proj` | 시간 순서의 프로젝트 검증 기록 | `VerificationQueryRepository.page` | `project_id` | `recorded_at`, `id` (범위, 순서) |
| `verification` | `ix_verification_rec` | 시간 순서의 전체 검증 기록 | `VerificationQueryRepository.page` | - | `recorded_at`, `id` (범위, 순서) |
| `verification_evidence` | `ix_ve_attachment` | 첨부를 증거로 쓴 기록 | `HistoryQueryRepository.attachmentInProjects`, `AttachmentRepository.unreferencedIds` | `attachment_id` | - |
| `verification_target` | `ix_vt_issue` | 한 이슈의 검증 기록 | `VerificationRepository.latestStanding` | `issue_id` | - |
| `verification_target` | `ix_vt_spec` | 한 명세의 검증 기록 | `VerificationRepository.latestStanding` | `spec_id` | - |
| `verification_target` | `ix_vt_task` | 한 작업의 검증 기록 | `VerificationRepository.latestStanding` | `task_id` | - |
| `verification_target` | `ix_vt_verification` | 한 검증 기록의 대상 | `VerificationRepository.targets`, `VerificationRepository.targetsOf` | `verification_id` | - |
| `verification_waiver` | `ix_vw_project` | 시간 순서의 프로젝트 검수 면제 | `VerificationQueryRepository.page` | `project_id` | `waived_at`, `history_id` (범위, 순서) |
| `verification_waiver` | `ix_vw_target` | 한 항목의 검수 면제 | `VerificationRepository.waivers` | `target_entity`, `target_id` | `history_id` (순서) |
| `verification_waiver` | `ix_vw_waived` | 시간 순서의 전체 검수 면제 | `VerificationQueryRepository.page` | - | `waived_at`, `history_id` (범위, 순서) |
| `work_rule` | `ix_wr_set` | 한 규칙 묶음의 규칙 | `WorkRuleReadRepository.rulesOfSet` | `set_code` | `rule_id` (순서) |
| `work_rule_draft` | `ix_wrd_set` | 한 규칙 묶음의 초안 | `WorkRuleReadRepository.draftsOfSet` | `set_code` | `sort_order`, `rule_id` (순서) |
| `work_rule_proposal` | `ix_wrp_project` | 프로젝트의 제안 | `WorkRuleReadRepository.proposalsOfProject` | `project_id`, `state` | - |
| `work_rule_proposal` | `ix_wrp_set_state` | 한 규칙 묶음의 제안 | `WorkRuleReadRepository.proposalsOfSet` | `set_code`, `state` | - |
| `work_rule_set` | `ix_wrs_project` | 프로젝트 자체 규칙 묶음 | `WorkRuleReadRepository.findProjectSet` | `project_id` | - |
| `work_rule_set_project` | `ix_wrsp_set` | 한 규칙 묶음을 쓰는 프로젝트 | `WorkRuleReadRepository.linkedProjectsOfSet`, `WorkRuleReadRepository.linkedProjectCountsOfSets` | `set_code` | `project_id` (순서) |
| `work_rule_waiver` | `ix_wrw_target` | 한 항목의 규칙 면제 | `WorkRuleReadRepository.waiversOfTarget` | `target_entity`, `target_id` | `history_id` (순서) |

## 운영에서 한 번도 읽히지 않은 인덱스

2026년 12월 운영 통계에서 어느 문장도 읽지 않은 일반 인덱스가 29개였다. 각 인덱스를 그것이 만들어진 문장과 맞춰 보았다. 셋은 이번
버전의 스키마 파일로 이미 없어졌다. `ix_cvl_criterion`은 테이블과 함께 없어졌고, `ix_session_key_author`와
`ix_session_token_author`는 쓰지 않는 테이블의 인덱스로 삭제됐다. 나머지 26개는 남긴다. 각 인덱스의 문장이 코드에 그대로 있고,
읽히지 않은 인덱스는 이 서버가 쓰지 않는 기능의 것이거나 PostgreSQL이 통째로 읽는 작은 테이블의 것일 수 있다.

| 결정 | 인덱스 | 남기는 이유 |
|---|---|---|
| 남김 | `ix_oauth_acode_client`, `ix_oauth_pend_client`, `ix_oauth_rtok_family`, `ix_oauth_acode_code`, `ix_oauth_pend_exp`, `ix_oauth_tfam_rev_exp` | OAuth 클라이언트: 코드 교환, 종료된 로그인과 쓰지 않는 클라이언트의 정리. 앞의 셋은 클라이언트나 로그인을 지울 때 외래 키 검사에도 쓴다 |
| 남김 | `ix_admin_sess_tok_fam` | 종료된 콘솔 로그인의 정리가 토큰을 읽고 지운다. 로그인의 외래 키 검사 |
| 남김 | `ix_test_ci_exchange_exp`, `ix_test_ci_exchange_trust`, `ix_test_ci_token_proj`, `ix_test_oidc_jti_exp`, `ix_test_oidc_trust_iss`, `ix_test_oidc_trust_proj` | CI 토큰과 OIDC 신뢰 정책. CI 로그인을 설정한 곳에서만 동작한다 |
| 남김 | `ix_vw_project`, `ix_vw_target`, `ix_vw_waived`, `ix_wrw_target` | 검수 면제와 규칙 확인의 목록 |
| 남김 | `ix_wr_set`, `ix_wrd_set`, `ix_wrp_project`, `ix_wrs_project`, `ix_wrsp_set` | 작업 규칙 묶음·초안·제안의 읽기. 대부분 외래 키에도 쓴다 |
| 남김 | `ix_irl_rule` | `LinkRepository.issuesOfRule`(지금은 시험 밖에 호출처가 없음)과 규칙으로 가는 외래 키 |
| 남김 | `ix_issue_spec_spec` | 한 명세의 이슈 |
| 남김 | `ix_issue_project_updated` | 마지막 변경 순서의 이슈 목록 |
| 남김 | `ix_trun_proj_ms_pub` | CI 실행을 포함하는 flaky 횟수. CI를 뺀 부분 인덱스로는 대신할 수 없다 |
