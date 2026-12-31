# Indexes

[한국어](database-indexes.ko.md) · [Guide index](guide.md)

For each index of the schema that a `CREATE INDEX` or `CREATE UNIQUE INDEX` statement makes: its purpose, the queries that use it,
and the columns they search. The indexes that a primary key or a `UNIQUE` constraint of a table makes are left out. A query is named by its repository in `org.veridger.database.repository` and its method; a
repository that reads several states at once is named without a method. A schema file that adds or drops an index changes this table too.

| Table | Index | Purpose | Query | Columns searched by equality | Columns read by range or order |
|---|---|---|---|---|---|
| `admin_session_family` | `ix_admin_sess_fam_rev_exp` | Live sign-ins of the console, and the ended ones to clean up | `AdminSessionRepository.findLiveFamilies`, `AdminSessionRepository.revokeAllLive`, `AdminSessionRepository.pruneExpiredAndRevoked` | `revoked_at` | `expires_at` |
| `admin_session_token` | `ix_admin_sess_tok_fam` | Tokens of a sign-in | `AdminSessionRepository.findUnrotatedTokens`, `AdminSessionRepository.pruneExpiredAndRevoked` | `family_id` | - |
| `adr` | `ix_adr_superseded` | Decisions that a decision replaces | `AdrRepository.supersededBy` | `superseded_by` | - |
| `adr_link` | `ix_adr_link_adr` | Links of a decision | `AdrRepository.links` | `adr_id` | - |
| `deliverable` | `ix_deliverable_target` | Deliverables of a record | `DeliverableRepository.findByTargetEntityAndTargetIdOrderById`, `DeliverableQueryRepository.of`, `AttentionQueryRepository` | `target_entity`, `target_id` | `id` (order) |
| `history` | `ix_history_attachment` | History rows that name an attachment | `HistoryQueryRepository.attachmentInProjects`, `AttachmentRepository.unreferencedIds` | `attachment_id` | - |
| `history` | `ix_history_entity_id` | History of a record | `HistoryRepository.findByEntityAndEntityIdOrderById`, `HistoryQueryRepository.idsOfEntity`, `HistoryQueryRepository.latestTransition` | `entity_id` | - |
| `history` | `ix_history_occurred` | History of a period | `HistoryQueryRepository.positions` | - | `occurred_at` (range, order); `project_id` (filter) |
| `history` | `ix_history_owner` | History of the links and deliverables of a record | `HistoryQueryRepository.positions` | `owner_key` | - |
| `history` | `ix_history_return` | Rows by which a reviewer returned work: only those rows have an entry | `ReviewWorkRepository.count`, `ReviewWorkRepository.page` | `entity` | `id` (range, order) |
| `history_milestone` | `ix_hms_milestone` | History of a milestone in a period | `HistoryQueryRepository.positions`, `HistoryQueryRepository.count` | `project_id`, `milestone_id` | `occurred_at` (range, order) |
| `issue` | `ix_issue_created` | Issues made per day over all projects: the whole index is read instead of the table; the newest rows of a search without a project and a keyword | `StatsQueryRepository.issuesCreatedPerDay`, `SearchQueryRepository.page` | - | `created_at`, `id` (order) |
| `issue` | `ix_issue_merged_into` | Issues merged into an issue | `MergeChainRepository.childrenOf` | `merged_into` | - |
| `issue` | `ix_issue_proj_sev_stat` | Counts of issues by severity and state | `StatsQueryRepository.issueBreakdown` | `project_id` | `severity`, `status` (group) |
| `issue` | `ix_issue_proj_stat_id` | Issues of a project in a state that need attention | `AttentionQueryRepository` | `project_id`, `status` | `id` (range, order) |
| `issue` | `ix_issue_project` | Issues of a project by creation | `IssueQueryRepository.page` | `project_id` | `created_at`, `id` (range, order) |
| `issue` | `ix_issue_project_updated` | Issues of a project by last change | `IssueQueryRepository.page` | `project_id` | `updated_at`, `id` (range, order) |
| `issue` | `ix_issue_stat_id` | Issues of all projects in a state that need attention | `AttentionQueryRepository` | `status` | `id` (range, order) |
| `issue_case` | `ix_issue_case_issue` | Observed cases of an issue | `IssueCaseRepository.findByIssueIdOrderById`, `IssueCaseRepository.findByIssueIdInOrderById` | `issue_id` | `id` (order) |
| `issue_relation` | `ix_issue_relation_b` | Relations that end at an issue | `LinkRepository.relationsOf` | `b` | `a`, `kind` (order) |
| `issue_rule_link` | `ix_irl_rule` | Issues linked to a work rule | `LinkRepository.issuesOfRule` | `rule_id` | `issue_id` (order) |
| `issue_spec` | `ix_issue_spec_spec` | Issues of a specification | `LinkRepository.issuesOfSpec` | `spec_id` | `issue_id` (order) |
| `issue_task` | `ix_issue_task_task` | Issues of a task | `LinkRepository.issuesOfTask`, `IssueQueryRepository.page` | `task_id` | `issue_id` (order) |
| `ledger_session` | `ux_ledger_session_author_no` | Sessions of an author, the newest number first | `LedgerSessionRepository.lockLatest`, `LedgerSessionRepository.findByAuthors` | `author_id` | `session_no` (order) |
| `milestone_item` | `ix_ms_item_by_item` | Milestones of a record | `MilestoneRepository.namesForItems`, `HistoryMilestoneRepository.linkedNow` | `project_id`, `item_kind`, `item_id` | - |
| `oauth_auth_code` | `ix_oauth_acode_client` | Whether a client still has codes | `OAuthClientRepository.deleteUnusedDynamic` | `client_id` | - |
| `oauth_auth_code` | `ix_oauth_acode_code` | The code that a client redeems | `OAuthAuthCodeRepository.findByCodeHash` | `code_hash` | - |
| `oauth_auth_code` | `ix_oauth_acode_exp` | Expired codes to clean up | `OAuthAuthCodeRepository.pruneExpired` | - | `expires_at` (range, order) |
| `oauth_pending_consent` | `ix_oauth_pend_client` | Waiting requests of a client | `OAuthClientRepository.deleteUnusedDynamic` | `client_id` | - |
| `oauth_pending_consent` | `ix_oauth_pend_exp` | Waiting requests that have not expired, and the expired ones | `OAuthPendingConsentRepository.countLive`, `OAuthPendingConsentRepository.pruneExpiredOrConsumed` | - | `expires_at` (range, order) |
| `oauth_refresh_token` | `ix_oauth_rtok_family` | Refresh tokens of a sign-in | `OAuthTokenRepository.findFamiliesOfLiveClients` | `family_id` | - |
| `oauth_token_family` | `ix_oauth_tfam_author` | Sign-ins of one author, newest first | `OAuthTokenRepository.familyPageFiltered`, `OAuthTokenRepository.countFamiliesFiltered` | `author_id` | `created_at` (order) |
| `oauth_token_family` | `ix_oauth_tfam_client` | Sign-ins of a client | `OAuthTokenRepository.revokeLiveFamiliesForClient`, `OAuthTokenRepository.countLiveFamiliesByClient` | `client_id` | - |
| `oauth_token_family` | `ix_oauth_tfam_rev_exp` | Live sign-ins of clients, and the ended ones to clean up | `OAuthTokenRepository.findLiveFamilies`, `OAuthTokenRepository.revokeAllLiveFamilies` | `revoked_at` | `expires_at` |
| `owner_audit` | `ix_owner_audit_subject` | Audit rows about a subject | `OwnerAuditRepository.findBySubjectOrderById` | `subject` | `id` (order) |
| `session_grant` | `ix_session_grant_author` | Grants of a session | `GrantStateRepository.findLive`, `GrantStateRepository.liveReadProjectIds`, `LedgerSessionRepository.listedPage` | `author_id`, `project_id`, `grant_scope` | - |
| `session_grant` | `ix_session_grant_live` | Live grants of a project or of all sessions | `WorkRuleReadRepository.unackedAuthorCounts`, `GrantStateRepository.hasLiveScopeOnProject` | `revoked_at` | `project_id` (filter) |
| `session_grant` | `ix_session_grant_project` | Sessions that hold or held a grant of a project | `HistoryQueryRepository.possibleAuthors` | `project_id` | - |
| `spec` | `ix_spec_created` | Specifications made per day over all projects: the whole index is read instead of the table; the newest rows of a search without a project and a keyword | `StatsQueryRepository.specsCreatedPerDay`, `SearchQueryRepository.page` | - | `created_at`, `id` (order) |
| `spec` | `ix_spec_parent` | Specifications below a specification | `SpecRepository.findByParentId`, `SpecRepository.findByParentIdIn` | `parent_id` | - |
| `spec` | `ix_spec_proj_stat_id` | Completed specifications of a project that wait for a review | `AttentionQueryRepository`, `StatsQueryRepository.specsByStatus` | `project_id`, `status` | `id` (range, order) |
| `spec` | `ix_spec_project` | Specifications of a project by creation | `SpecQueryRepository.page` | `project_id` | `created_at`, `id` (range, order) |
| `spec` | `ix_spec_project_updated` | Specifications of a project by last change | `SpecQueryRepository.page` | `project_id` | `updated_at`, `id` (range, order) |
| `spec` | `ix_spec_stat_id` | Completed specifications of all projects that wait for a review | `AttentionQueryRepository` | `status` | `id` (range, order) |
| `spec_task` | `ix_spec_task_task` | Specifications of a task | `LinkRepository.specsOfTask` | `task_id` | `spec_id` (order) |
| `task` | `ix_task_created` | Tasks made per day over all projects: the whole index is read instead of the table; the newest rows of a search without a project and a keyword | `StatsQueryRepository.tasksCreatedPerDay`, `SearchQueryRepository.page` | - | `created_at`, `id` (order) |
| `task` | `ix_task_proj_stat_id` | Tasks of a project in a state that need attention | `AttentionQueryRepository`, `StatsQueryRepository.tasksByState` | `project_id`, `state` | `id` (range, order) |
| `task` | `ix_task_project` | Tasks of a project by creation | `TaskQueryRepository.page` | `project_id` | `created_at`, `id` (range, order) |
| `task` | `ix_task_project_updated` | Tasks of a project by last change | `TaskQueryRepository.page` | `project_id` | `updated_at`, `id` (range, order) |
| `task` | `ix_task_stat_id` | Tasks of all projects in a state that need attention | `AttentionQueryRepository` | `state` | `id` (range, order) |
| `test_case` | `ix_test_case_prior` | The case that had an id before 17.0 | `TestCaseRepository.findByPriorId`, `HistoryQueryRepository.equivalentTestCaseIds` | `prior_id` | - |
| `test_case` | `ix_test_case_proj_state` | Active cases of a project | `TestCaseRepository.activeCasesOfProject` | `project_id`, `state` | `case_no` (order) |
| `test_case_alias` | `ix_tca_new` | Earlier numbers of a case | `TestCaseRepository.aliasesByCase` | `project_id`, `new_case_id` | - |
| `test_case_milestone` | `ix_tcm_milestone` | Cases of a milestone | `TestCaseRepository.milestoneLinks`, `TestCaseRepository.milestoneCasePage`, `TestCaseRepository.scopeCandidatesOfMilestone`, `TestRunRepository.stateCounts`, `TestRunRepository.flakyInWindow` | `project_id`, `milestone_id` | `case_id` (range, order) |
| `test_case_tag` | `ix_tctg_tag` | Cases that carry a tag | `TestTagRepository.casesOfTags`, `TestCaseRepository.scopeCandidatesOfRule` | `project_id`, `tag_code` | `case_id` (order) |
| `test_case_test` | `ix_tct_suite` | Tests of a suite | `LinkedTestRepository.ofSuite`, `LinkedTestRepository.replaceSuite` | `project_id`, `suite` | `case_id` (order) |
| `test_ci_exchange` | `ix_test_ci_exchange_exp` | Expired CI tokens to clean up | `CiExchangeTokenRepository.pruneExpired` | - | `expires_at` (range, order) |
| `test_ci_exchange` | `ix_test_ci_exchange_trust` | Live CI tokens of a trust policy | `CiExchangeTokenRepository.revokeByTrustId` | `trust_id`, `revoked_at` | - |
| `test_ci_token` | `ix_test_ci_token_proj` | CI tokens of a project | `CiTokenRepository.listByProject` | `project_id` | `created_at` (order) |
| `test_completion_waiver` | `ix_tcwv_target` | Completions of a record without its tests | `TestCompletionWaiverRepository.ofTarget`, `AttentionQueryRepository` | `target_entity`, `target_id` | `history_id` (order) |
| `test_ingest` | `ix_ting_project` | Uploaded files of a project | `TestIngestRepository.ofRun`, `TestIngestRepository.latestOfRuns`, `TestIngestRepository.stagedManifest` | `project_id`, `state` | - |
| `test_ingest` | `ix_ting_purge` | Kept files whose time is over, and their size | `TestIngestRepository.due`, `TestIngestRepository.keptBytes` | `state` | `purge_after` (range) |
| `test_job` | `ix_tjob_state` | Accepted calls that nobody carries out, and ended ones to clean up | `TestJobRepository.left`, `TestJobRepository.deleteEnded` | `state` | `changed_at` (range) |
| `test_oidc_jti` | `ix_test_oidc_jti_exp` | Used CI identities to clean up | `OidcJtiRepository.pruneExpired` | - | `expires_at` (range, order) |
| `test_oidc_trust` | `ix_test_oidc_trust_iss` | Active trust policies of an issuer | `OidcTrustRepository.hasActivePolicyForIssuer` | `issuer`, `state` | - |
| `test_oidc_trust` | `ix_test_oidc_trust_proj` | Trust policies of a project | `OidcTrustRepository.listActiveByProjectAndIssuer`, `OidcTrustRepository.listByProject` | `project_id`, `state` | `id` (order) |
| `test_result` | `ix_tres_case` | Results of a case | `TestRunRepository.flakyInWindow`, `TestRunRepository.caseResults` | `case_id` | `run_id` (order) |
| `test_link` | `ix_tlink_milestone` | Links of the test scopes of a milestone | `TestScopeRepository.linksOfMilestone` | `milestone_id` | `owner_entity`, `owner_id` (order) |
| `test_link` | `ix_tlink_pattern` | Links that name a case | `TestScopeRepository.linksOfCases`, `TestScopeRepository.linkedCases`, `TestCaseRepository.casePage` | `project_id`, `pattern_kind`, `pattern` | - |
| `test_run` | `ix_trun_milestone` | Runs of a milestone by number | `TestRunRepository.runs`, `TestRunRepository.runPage` | `milestone_id` | `run_no` (range, order) |
| `test_run` | `ix_trun_proj_ms_pub` | Newest published runs of a milestone | `TestRunRepository.flakyInWindow` | `project_id`, `milestone_id` | `publish_seq` (range, order) |
| `test_run` | `ix_trun_proj_ms_pub_nonci` | Newest published runs of a milestone that CI did not report | `TestRunRepository.flakyInWindow` | `project_id`, `milestone_id` | `publish_seq` (range, order) |
| `test_scope_drop` | `ix_tsd_milestone` | Cases that a milestone, or work in it, lost before they were met | `TestScopeDropRepository.casePage`, `TestScopeDropRepository.countOfMilestone`, `TestScopeDropRepository.ofMilestone`, `TestScopeDropRepository.deleteReturned` | `milestone_id`, `case_id` | - |
| `test_scope_member` | `ix_tsm_milestone` | Members of the test scopes of a milestone | `TestScopeRepository.membersOfMilestone` | `milestone_id`, `case_id` | - |
| `test_scope_member` | `ix_tsm_proj_case` | Test scopes that hold a case | `TestScopeRepository.ownersOfCases`, `TestScopeRepository.removeCaseFromMilestone` | `project_id`, `case_id` | - |
| `upload_staging` | `ix_upload_staging_state_expiry` | Uploads whose time is over, and the open ones | `UploadStagingRepository.expired`, `UploadStagingRepository.declaredOpenBytes` | `state` | `expires_at` (range, order) |
| `verification` | `ix_verification_proj` | Verification records of a project by time | `VerificationQueryRepository.page` | `project_id` | `recorded_at`, `id` (range, order) |
| `verification` | `ix_verification_rec` | Verification records of all projects by time | `VerificationQueryRepository.page` | - | `recorded_at`, `id` (range, order) |
| `verification_evidence` | `ix_ve_attachment` | Records that use an attachment as evidence | `HistoryQueryRepository.attachmentInProjects`, `AttachmentRepository.unreferencedIds` | `attachment_id` | - |
| `verification_target` | `ix_vt_issue` | Verification records of an issue | `VerificationRepository.latestStanding` | `issue_id` | - |
| `verification_target` | `ix_vt_spec` | Verification records of a specification | `VerificationRepository.latestStanding` | `spec_id` | - |
| `verification_target` | `ix_vt_task` | Verification records of a task | `VerificationRepository.latestStanding` | `task_id` | - |
| `verification_target` | `ix_vt_verification` | Targets of a verification record | `VerificationRepository.targets`, `VerificationRepository.targetsOf` | `verification_id` | - |
| `verification_waiver` | `ix_vw_project` | Waived reviews of a project by time | `VerificationQueryRepository.page` | `project_id` | `waived_at`, `history_id` (range, order) |
| `verification_waiver` | `ix_vw_target` | Waived reviews of a record | `VerificationRepository.waivers` | `target_entity`, `target_id` | `history_id` (order) |
| `verification_waiver` | `ix_vw_waived` | Waived reviews of all projects by time | `VerificationQueryRepository.page` | - | `waived_at`, `history_id` (range, order) |
| `work_rule` | `ix_wr_set` | Rules of a rule set | `WorkRuleReadRepository.rulesOfSet` | `set_code` | `rule_id` (order) |
| `work_rule_draft` | `ix_wrd_set` | Drafts of a rule set | `WorkRuleReadRepository.draftsOfSet` | `set_code` | `sort_order`, `rule_id` (order) |
| `work_rule_proposal` | `ix_wrp_project` | Proposals of a project | `WorkRuleReadRepository.proposalsOfProject` | `project_id`, `state` | - |
| `work_rule_proposal` | `ix_wrp_set_state` | Proposals for a rule set | `WorkRuleReadRepository.proposalsOfSet` | `set_code`, `state` | - |
| `work_rule_set` | `ix_wrs_project` | The own rule set of a project | `WorkRuleReadRepository.findProjectSet` | `project_id` | - |
| `work_rule_set_project` | `ix_wrsp_set` | Projects that use a rule set | `WorkRuleReadRepository.linkedProjectsOfSet`, `WorkRuleReadRepository.linkedProjectCountsOfSets` | `set_code` | `project_id` (order) |
| `work_rule_waiver` | `ix_wrw_target` | Waived rules of a record | `WorkRuleReadRepository.waiversOfTarget` | `target_entity`, `target_id` | `history_id` (order) |

## Indexes that had no scan in production

In December 2026 the production statistics showed 29 ordinary indexes that no statement had scanned. Each was checked against
the statement it was made for. Three are gone already with the schema files of this version: `ix_cvl_criterion` went with its
table, `ix_session_key_author` and `ix_session_token_author` were dropped as indexes of unused tables. The other 26 are kept: the
statement of each is still in the code, and an index that had no scan can belong to a feature that the server does not use or to
a table so small that PostgreSQL reads all of it.

| Decision | Indexes | Why they are kept |
|---|---|---|
| Keep | `ix_oauth_acode_client`, `ix_oauth_pend_client`, `ix_oauth_rtok_family`, `ix_oauth_acode_code`, `ix_oauth_pend_exp`, `ix_oauth_tfam_rev_exp` | OAuth clients: the redemption of a code, the clean-up of ended sign-ins and of unused clients; the first three also serve the check of a foreign key when a client or a sign-in is deleted |
| Keep | `ix_admin_sess_tok_fam` | The clean-up of ended console sign-ins reads and deletes their tokens; foreign key check of the sign-in |
| Keep | `ix_test_ci_exchange_exp`, `ix_test_ci_exchange_trust`, `ix_test_ci_token_proj`, `ix_test_oidc_jti_exp`, `ix_test_oidc_trust_iss`, `ix_test_oidc_trust_proj` | CI tokens and OIDC trust policies, which work only where CI sign-in is set up |
| Keep | `ix_vw_project`, `ix_vw_target`, `ix_vw_waived`, `ix_wrw_target` | Lists of waived reviews and rule checks |
| Keep | `ix_wr_set`, `ix_wrd_set`, `ix_wrp_project`, `ix_wrs_project`, `ix_wrsp_set` | Reads of work rule sets, drafts and proposals; most also serve a foreign key |
| Keep | `ix_irl_rule` | `LinkRepository.issuesOfRule` (no caller outside the tests now) and the foreign key to the rule |
| Keep | `ix_issue_spec_spec` | The issues of a specification |
| Keep | `ix_issue_project_updated` | The issue list in the order of the last change |
| Keep | `ix_trun_proj_ms_pub` | The flaky count that includes CI runs; the partial index without CI runs cannot serve it |
