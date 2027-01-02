# MCP reference

[한국어](mcp.ko.md) · [Guide index](guide.md)

## MCP tools

The server speaks MCP over Streamable HTTP at `/mcp` (default `127.0.0.1:8765`) and answers `/healthz`. Callers present `ledger.mcp.token`. Every tool returns the `ApiResult.v1` envelope (`schemaVersion` `"1.0.0"`,
`ok`, `data` on success, `error` on failure). Responses omit `null` fields and empty auxiliary fields (`not_found`, `details`, `issues`, `allowed`, `expiring`) to reduce token usage while keeping detail arrays and zero counts explicit. Every tool input is closed and flat (no raw SQL query argument, no untyped map): an unknown argument is
refused, an object or an array argument must be sent as that JSON value (not as text), and the text `null` is a text, not a missing
argument. A JSON `null` on an optional field counts as not given; an optional text field is cleared with an empty string.

Write tools (authenticated author and a live grant are needed). Every write tool except `ledger_whoami` and `ledger_rule_drafts` takes the required
`operationKey`:

| Tool | Channel | What |
|---|---|---|
| `ledger_whoami` | author | verify caller identity and list live project-grouped `grants` (`project`, `scopes`, optional `expiring`; read only); while the owner has set [review guidelines](#review-guidelines), a session with live `read` and `verify` grants on one project also gets `review_notice` |
| `ledger_issue_save` | author | create or edit an issue with explicit parameters (`project_id`, `title`, `category`, `severity`, `symptom`, `root_cause`, `owner_actor_id`, `milestone` or `milestone_id` on create, `id`, `expected_version`, `reason`) |
| `ledger_spec_save` | author | create or edit a specification (`project_id`, `parent_id`, `title`, `summary`, `acceptance_criteria`, `priority`, `owner_actor_id`, `origin_ref`, `origin_quote`, `milestone` or `milestone_id` on create, `id`, `expected_version`, `reason`) |
| `ledger_task_save` | author | create or edit a task (`project_id`, `title`, `purpose`, `success_condition`, `owner_actor_id`, `origin_ref`, `origin_quote`, `milestone` or `milestone_id` on create, `id`, `expected_version`, `reason`); creating a task needs `project_id`, `title`, `purpose` and `success_condition`, and the last two may be empty strings |
| `ledger_transition` | author | change author-side status or state (`OPEN`, `ACTIVE`, `RESOLVED`, `NOT_AN_ISSUE`, `DISPUTED`, `MERGED`, `DRAFT`, `PLANNED`, `BLOCKED`, `COMPLETED`, `CANCELLED`, `UNKNOWN`) |
| `ledger_record_deliverable` | author | register a deliverable on an `issue`, `spec`, or `task` and optionally report progress with `mark_done`, or amend the check metadata of an existing deliverable; amending and `mark_done=true` need the `expected_version` of the target, adding a deliverable does not |
| `ledger_record_case` | author | add an observed case under an issue (`MERGED` issues are refused and name their target) |
| `ledger_record_verification` | author | record how issues, specifications or tasks were checked: method, numbered check items, result, environment and evidence attachments (see [Verification records](#verification-records)) |
| `ledger_link` | author | link issues, specs, tasks, and test cases with their milestones and specifications (`issue_task`, `issue_spec`, `spec_task`, `test_case_milestone`, `issue_rule`, or issue `RELATION_KIND` codes), or remove a link |
| `ledger_correct` | author | mark a history row as wrong; on the `CREATE` row of a verification record it retracts the record |
| `ledger_batch` | author | any number of author operations in one transaction, including milestone changes (`op=milestone`) and, for test cases, creating or editing a case (`op=test_case_save`), the links of test cases to the records they check (`op=test_link`: an issue, a task, a specification, a decision record, a work rule, a purpose or an observed case, each link optionally naming the `item` of the text it checks), the purposes of the product (`op=purpose`, `propose` or `propose_retire`; the owner confirms them in the admin web) and the tags of the project (`op=test_tag`, `create`, `rename`, `retire` or `restore`); one `operationKey` for the batch, with shared `status`, `author`, and `login` hoisted to the top level |
| `ledger_review` | reviewer | record a verdict, return reported work for rework, or withdraw a verdict with a finalized `attachment_id` |
| `ledger_review_correct` | reviewer | mark a reviewer verification row as wrong |
| `ledger_adr_save` | author | create or change an architecture decision record (`project_id`, `title`, `context`, `decision`, `alternatives`, `consequences`, `owner_actor_id`, `origin_ref`, `status`, `supersedes`, `superseded_by`, `links`, `id`, `expected_version`, `reason`); see [Architecture decision records](#architecture-decision-records) |
| `ledger_test_case_save` | author | create or edit one test case of a project (`project_id`, `kind` from `TEST_CASE_KIND`, `title`, `purpose`, optional `summary`, `preconditions`, `inputs`, `steps`, `expected_result`, `postconditions`, `environment`, `priority` and `tags`, `state` on edit, `milestone_ids` or `milestones` on create, `id`, `expected_version`, `reason`). The server gives the number `<PROJECT_CODE>-TC-<KIND>-<NNNN>`, which you write on the test that checks the case; it is also how a result names the case |
| `ledger_test_sync` | author | tell the server which tests check which cases, one suite at a time (`project_id`, optional `milestone_id`, `milestone`, `milestone_ids`, `milestones`, `source_ref`, `reason`). A sync replaces the tests known for its suite, links them to the cases whose numbers they carry, and never creates, changes or retires a case. The tests come in one of three ways: `suite` with inline `tests` (`name`, `case_kind`, `case_ids`, optional `framework`, `path`, `disabled`), `upload` with the `size` and `sha256` of a v3 manifest file that `ledger-cli tests-sync send` then sends, or that file's `ingest_id`. With `background: true` beside the `ingest_id` the server does the work by itself ([Work in the background](#work-in-the-background)) |
| `ledger_test_results` | author | record one test run against the linked cases of a milestone (`project_id`, `milestone_id` or `milestone`, optional `run_key` and `environment`, `reason`) in one of three ways: inline `results` with `case_id`, `outcome`, `flaky`, `attempts`, `duration_ms`, `message` and `parts`; `upload` (`size`, `sha256`, `format` of a file that `ledger-cli tests-upload` sends over HTTP; the answer carries its `ingest_id` and a signed `ticket`); or `ingest_id`, which reads that file once it arrived and publishes the run. The same `run_key` with the same results or file answers the run again (`replayed`), with others it is refused (`TEST_RUN_KEY_REUSED`). With `background: true` beside the `ingest_id` the server does the work by itself ([Work in the background](#work-in-the-background)) |
| `ledger_rule_propose` | author | propose a new work rule, an edit to an existing rule, or a rule retirement on a project (`project_id`, `set_code`, `action` `ADD`/`CHANGE`/`RETIRE`, `target_rule_id`, `title`, `body`, `level`, `phases`, `role`, `kind`, `adr_ref`, `source_quote`, `overrides_rule_id`, `reason`); requires `rule_propose` and never publishes directly |
| `ledger_rules_ack` | author | record this session's acknowledgement of the project's current published work rules (`project_id`, `rules_rev`, `rules_sha256`); needs any live grant on the project (no separate scope) |
| `ledger_rule_drafts` | reviewer | signed read of staged drafts, open proposals, a diff preview and the current `draft_rev` of a project's own rule set, and of the proposals of the calling session with their state and the reason of the decision (`own_proposals`; `project_id`, no `operationKey`); requires `rule_publish`, or `rule_propose` for `own_proposals` alone, and marks rule text and proposals with `untrusted_content=true` |
| `ledger_rule_decide` | reviewer | accept (stage as draft) or reject a work-rule proposal on the project's own rule set (`project_id`, `proposal_id`, `decision` `ACCEPT`/`REJECT`, `expected_version`, `reason`); requires `rule_publish`, refuses self-proposals (`SAME_SESSION`), owner-only overrides, and accepting a proposal whose rule already has a staged draft (`DRAFT_EXISTS`, or `SESSION_NOT_GRANTED` for a draft that the owner wrote) |
| `ledger_rules_publish` | reviewer | publish staged drafts of the project's own rule set (`project_id`, `expected_draft_rev`, `reason`); requires `rule_publish`, refuses drafts that changed or were published after `expected_draft_rev` was read (`VERSION_CONFLICT`) and drafts proposed by the same session (`SAME_SESSION`) and never touches shared or all-project sets |

Attachment tools. Uploading (`artifact_begin`, `artifact_chunk`, `artifact_finish`) requires a live write or review grant (read-only sessions are refused); inspecting or downloading a linked attachment (`artifact_status`, `artifact_read`) requires a live `read` grant on a linked project (even for the original uploader), while unlinked sealed bundles remain readable by their uploader. The file bytes do not pass through MCP: `artifact_begin` and `artifact_read` return signed tickets, and the `attachments-upload` and `attachments-download` CLI commands transfer the files over HTTP with them, resuming each file with its `uploadId`.

| Tool | What |
|---|---|
| `artifact_begin` | start the upload of one ordered file list (`files`, required `operationKey`, optional `purpose` = `evidence`); a file with its `text` is stored with the call, and a bundle of texts alone is sealed (`sealed`); answers one signed `uploadTicket` per file for `attachments-upload send` or a plain `PUT` and, when the owner of the server has set it, the address of the server for that transfer as `transferUrl` |
| `artifact_chunk` | for MCP-only clients, send the next chunk (at most 262144 bytes, base64) with `chunkSha256`; idempotent by `uploadId`, `sequence` and `chunkSha256` (no `operationKey`). **Off by default:** it answers `ARTIFACT_MCP_CHUNK_DISABLED` and stores nothing unless the owner of the server has set `ledger.attachments.transfer.mcp-chunks` to `true` |
| `artifact_finish` | verify every declared file size and SHA-256 and seal the attachment bundle; idempotent by `attachmentId` (no `operationKey`) |
| `artifact_status` | inspect the state, size, SHA-256, expiry and progress of an `uploadId` or `attachmentId` (never a path or storage key) |
| `artifact_read` | prepare local download of file `seq` in a sealed attachment; answers its five-minute `downloadTicket` for `attachments-download` and the `transferUrl` of the server (as `artifact_begin`) |
| `artifact_download_chunk` | for MCP-only clients, read one page (at most 262144 bytes, base64 `data`) of the file with the `downloadTicket` of `artifact_read`; the ticket authorizes it, so the client hook does not sign it (no `operationKey`) |

An agent that is connected [through the resident program](client-hooks.md#connect-through-the-resident-program) of its PC also sees `artifact_upload` and `artifact_download`. They are tools of that program and not of the server: each does all steps of a transfer in one call.

Read tools (authenticated caller identity via signed `_hostAttestation` or OAuth session and a live `read` grant on each accessed project; structured queries that replace the raw SQL tools of 1.x; broad queries omit unauthorized projects, direct lookups hide unauthorized IDs as `NOT_FOUND` or `not_found`, and cross-project links to unauthorized projects are omitted):

| Tool | What |
|---|---|
| `ledger_get` | state and row version of any number of IDs. Set `include_details=true` for the full details of these issue, spec, task or ADR IDs, which may be mixed (the details of ADRs are in `adr_details`) |
| `ledger_issue` | one issue with deliverables, tasks, specs, cases (including merged issues), relations, `owner_actor_id` (only the owner that was set) and recent history |
| `ledger_spec` | one specification with summary, acceptance criteria, parent/child specs, deliverables, tasks, issues and recent history |
| `ledger_task` | one task with purpose, success condition, origin, owner, deliverables and related records. Use `ledger_history` for changes. `ledger_issue`, `ledger_spec` and `ledger_task` also carry `verification`: the verification state of the record |
| `ledger_history` | append-only history and receipts by ids, id range, entity, project, milestone (with `project`; the milestones a record had when the row was written, and the `test_run`, `test_case` and `test_scope` rows of that milestone), operation, author or time range, oldest first. Without `at_from` it covers the 7 days up to `at_to` (or now), also with an id range, and the answer returns the applied `at_from` and `at_to`; only `ids` and `entity_id` read all of the history. `include_before` adds `before_data`. The rows of deliverables, cases and links have their own `entity_id` keys (a case is `<issue ID>\|<number>`), so find them with `project` or `entity`. A row belongs to the project it stores; a row of an earlier release for which the upgrade could find no certain project belongs to none, so `ledger_history`, which is always limited to readable projects, never lists it. A row always appears in the history of its project, but the ID of a record in a project you may not read (the other end of a link, the issue an issue was merged into, the parent a moved specification had there) and the ID and the milestone names of a project you may not read appear as `(hidden)`, in `entity_id`, `changes` and `before_data` alike; a text that somebody wrote is never changed. Asking with `entity_id` for a key that holds such an ID returns an empty list, as for a key that does not exist |
| `ledger_search` | find IDs across record types by keyword or by `project` and `milestone`. Keywords use `ANY` (default) or `ALL` |
| `ledger_issues` | issues of a project, filtered by status, severity, category, attention kind, owner and `milestone`. `status=OPEN` leaves out issues whose work has started (`ACTIVE`); `attention=OPEN_NO_OWNER` lists both |
| `ledger_specs` | specifications by status, parent ID, priority, owner, attention or `milestone` |
| `ledger_tasks` | tasks by state, owner, attention or `milestone` |
| `ledger_attention` | items needing action (optional `project` and `milestone` filter): `OPEN_WITH_DELIVERABLE`, `RESOLVED_WITHOUT_DELIVERABLE`, `OPEN_NO_OWNER`, `SPEC_COMPLETED_NOT_VERIFIED`, `TASK_UNKNOWN`, `DONE_NOT_VERIFIED`; with test cases, `RESOLVED_TESTS_WAIVED` and `DONE_TESTS_WAIVED` (completed for a reason and not on met cases, until verified or moved again) and `RESOLVED_THEN_FAILED` and `DONE_THEN_FAILED` (a case of the scope failed or errored in a result published after the completion) |
| `ledger_stats` | counts per state and severity of one project (optional `milestone` filter) or of all, plus a milestone `readiness` summary when `milestone` is given; `bucket` = `day` adds new items per UTC day; without `project`, `projects_by_kind` counts the projects by their main kind (each once, `unspecified` for none) |
| `ledger_projects` | projects by stable `project` ID or case-insensitive `display_name` substring. Returns the stable `id`, record ID prefix `code`, current `display_name`, and description `title` (omitted when identical to `display_name`). Use `include_milestones=true` for milestone readiness summaries (`include_inactive=true` includes `CLOSED` and `ARCHIVED` milestones). Each project carries its `attributes` (values by attribute name; for `kind` the first code is the main kind), `tests_enabled` and `test_gate`; `include_attribute_defs=true` adds the definitions (`attribute_defs`). No MCP tool writes attributes |
| `ledger_codes` | full bilingual common-code definitions (tool schemas list compact code labels and relation directions); retired codes included with `include_inactive`; a code carries the attribute columns that are set (`attributes`) and the names its group gives them (`attribute_labels`). `states` lists the states of issues, specifications, tasks, decision records, milestones and test cases with both names and meanings, `closed` and, where a transition rule exists, `next`; they are fixed by the product, not common codes, come with the first page, and `group` (for example `ISSUE_STATUS`) narrows them |
| `ledger_adr` | one architecture decision record with its text, status, `decided_at`, `supersedes`/`superseded_by`, the supersede `chain` (at most 50 records on each side, `chain_truncated` when there are more; with `current`, the decision in force), links, milestones (`milestone_id` and `name`) and the last 5 changes |
| `ledger_adrs` | the architecture decision records of a project, newest number first; `status` is `valid` (default: `PROPOSED` and `ACCEPTED`), `all` or one status, `query` matches the ID or title |
| `ledger_verifications` | verification records and completions with a waiver reason of one project (or of all), newest first, with the count of each kind; filtered by target, target kind, `show` (`PASS`, `FAIL`, `RETRACTED`, `WAIVED`), actor and recorded time; `latest_only` keeps the record of each target that decides a completion |
| `ledger_verification` | one verification record with its targets, numbered check items, evidence and retraction |
| `ledger_tests` | the test cases of a project (`project`, `view`): `catalog` (project cases with `kind`, `state`, `priority`, `milestone`, `spec_id`, `tag`, `without_test` and `contains` filters plus optional milestone `tally`), `case` (one case by `id` with all its texts, its milestones and specifications, and the test that checks it), `runs`, `run` (the results of one run, `unmet_only`), `gaps` (linked cases of a milestone that are not met), `links` (the links of one record and, for an issue or task, where each case of its test scope stands), `purposes` (the confirmed purposes and the end-to-end cases that check each), `coverage` (how far each record is checked: with `milestone` its issues, specifications and tasks, without it the decision records, work rules, purposes and observed cases; `catalog` with `unlinked=true` lists the cases that no record links) and `tags` (the tags of the project by code, each with its name, its state and the `version` that a change of it sends) |
| `ledger_review_guidelines` | the review guidelines of the owner, for a session with live `read` and `verify` grants on one project (`part`, from 1); returns `version`, `saved_at`, `part`, `parts` and `text`, one part of at most 10,000 characters, exactly as written; without guidelines `parts` is 0 |
| `ledger_rules` | effective published work rules of a project (`project`, `format` `json` or `markdown`, `lang` `ko` or `en`, optional `since_rev`, `phase`, `role`, `include_text`); returns the current `rules_rev`, canonical `rules_sha256`, `rules_enforce` and ordered rules |

The list read tools take `max_rows` (1 or more, default 50) and `cursor`; their answers carry `truncated` and `next_cursor`. `ledger_search` applies `created_from` and `created_to` to issues, specs and tasks.
No call has a limit on how many entries it holds, such as operations, IDs, tests or results: the body of a request may have
`ledger.mcp.max-request-size` bytes ([settings](installation.md)), and a larger set of tests or results goes as a file.

The tools `execute_sql_reader` and `search_objects_reader` of 1.x were removed: use the read tools above.

All MCP tools accept `fields` to return only the selected paths inside `data`. For example, use
`["items.id","items.state","items.version","not_found"]` with `ledger_get` before a bulk write.
Paths apply to each array element. `truncated`, `next_cursor`, `at_from`, `at_to` and `not_found` are always returned when the
answer has them, and `chain_truncated` is returned with `chain`. A path that the answer cannot have is refused, and
`error.issues[].allowed` lists the paths, two levels deep, below the longest part of it that the answer has.
The pages of `artifact_download_chunk` retain their byte-range information (`offsetBytes`, `size`, `totalBytes`).
Use `structured_only=true` when the client consumes MCP `structuredContent`. The default also includes the JSON text copy.
For author writes sharing a reason, provide `default_reason` once in `ledger_batch`. Items can override it with
their own `reason`. For attachment text through MCP, request `["data","size","totalBytes"]` from `artifact_download_chunk` with the needed byte range (`data` is the base64 page); `artifact_read` returns no file content, only the plan and the `downloadTicket`.

Use `ledger_batch` with `op=milestone` and `milestone_create` to register a milestone. Renaming it, changing its
description, or moving it requires `milestone_update`. Closing, archiving, or restoring a milestone is an owner-only operation in the
admin web. For existing records, pass `link_items` or `unlink_items` grouped by kind (`issue`, `spec`, `task`):

```json
{"op":"milestone","project_id":"studio","name":"Review 2","link_items":{"spec":["STUDIO-S-0001"],"task":["STUDIO-T-0001"]}}
```

Use `create=true` to register the milestone; a new milestone is placed last in the order of its project. To change an
existing milestone, name it by `milestone_id` (from `ledger_projects(include_milestones=true)`; then `name`, if given, is
its new name) or by its current `name`. The id stays the same when another agent renames the milestone, so prefer it
when you have it. The record IDs of both directions
are of the same project. Linking requires `issue_update`, `spec_update`, or `task_update` for the respective record type and
an `ACTIVE` milestone (`CLOSED` or `ARCHIVED` milestones return `MILESTONE_NOT_ACTIVE`). Supply `reason` on the operation
or `default_reason` on the batch. To create a record and attach it to an `ACTIVE` milestone at once, pass `milestone` or `milestone_id` (both given must match) on
`ledger_issue_save`, `ledger_spec_save`, `ledger_task_save`, or `op=save` in `ledger_batch`.

A new name, a new description and a move also need `expected_version`, the `version` that
`ledger_projects(include_milestones=true)` lists with the milestone. When somebody changed the milestone since you read it, the
call is refused with `VERSION_CONFLICT`; read it again and decide anew. The answer carries the new `version`. Linking and
unlinking alone need no version and do not change it, and neither does making room for a milestone that is moved:

```json
{"op":"milestone","project_id":"studio","milestone_id":"<id>","name":"Review 3","expected_version":4}
```

The milestones of a project have an order (`sort_order`, 1 for the first). To move one, pass `milestone_id` and exactly one
of `move_before_id` or `move_after_id` (the id of another milestone of the project) or `move_to` (`first` or `last`); the
project is numbered from 1 to n again and the answer carries the new `sort_order`. Moving needs `milestone_update` and works for
`CLOSED` and `ARCHIVED` milestones too:

```json
{"op":"milestone","project_id":"studio","milestone_id":"<id>","move_after_id":"<other id>","expected_version":5}
```

Creating, renaming, describing, and moving a milestone each write one history row of the milestone (`entity=milestone`
in `ledger_history`); the milestones moved aside by a move get none.

Use `ledger_projects(project=..., include_milestones=true)` to list active milestones in the order of the project, each
with its `milestone_id`, `version`, `sort_order` and open/total item counts
(`open_issues`, `total_issues`, `open_specs`, `total_specs`, `open_tasks`, `total_tasks`)
(add `include_inactive=true` to include `CLOSED` and `ARCHIVED` milestones). `closed_without_verification`, which `ledger_stats`
also gives for one milestone, counts the linked issues that were closed as `NOT_AN_ISSUE` or `MERGED` and the linked specs and
tasks that were `CANCELLED`: the readiness state takes them as done, though nobody verified them. `open_earlier`, which both tools give as well, is the number of
open issues, specifications and tasks of earlier milestones that neither this milestone nor a later one holds: work that was
left behind. `ledger_stats` for one milestone also lists them in `readiness.open_earlier_items`, each with `entity` (`issue`,
`spec` or `task`), `id`, `title`, `state` and `milestones` (the names of the milestones that hold it, oldest first), those of the
oldest milestone first; the list is left out when it is empty. Finish that work or move it to a later milestone. Use `ledger_stats` and
`ledger_attention` with `project` and `milestone` to inspect readiness and blockers, or `ledger_search` with `project` and `milestone` to list all linked record types
without keywords. Every read that takes `milestone` also takes `milestone_id`; a milestone the project does not have is
`NOT_FOUND`, and when both are given they must name the same milestone. Retrieve known IDs and their milestone links
(`milestones` as `milestone_id` and `name` on issues, specs, tasks and ADRs) with
`ledger_get(include_details=true)`.

Both tools also give the verdict that closing a milestone is decided on, the same one the admin web shows:
`readiness_state` (`BLOCKED` with open items, unmet test cases or unchecked records, also when it has no item; `EMPTY` with no
item and nothing unmet, which can be closed; `READY_TO_CLOSE` otherwise), `tests_unmet` (its test cases that are not met, only
where the project has `tests_enabled` and `test_gate`; a case that a later closed or archived milestone of the project met is
not counted) and `unchecked_records` (its records that are neither checked nor waived,
only with the coverage gate on; it is 0 for an `ARCHIVED` milestone and while items or cases still block it). `ledger_stats` for one
milestone lists those records in `readiness.unchecked_items`, each with `entity`, `id` and `standing` (`NO_CASE`, `FAILED`,
`NOT_RUN` or `PARTIAL`); `ledger_tests view=coverage` tells what stands behind each.
A case that is not met in a milestone but that a later closed or archived milestone of the project (in its order) met does not
keep the earlier one from being closed: `ledger_tests view=gaps` leaves it out, and the tally of the milestone, whose counts stay
what happened there, gives their number as `met_later` (left out when 0), which `satisfied` takes as met. A later `ACTIVE`
milestone does not count, and the completion gates of issues and tasks do not use this.
Use `ledger_link` for relationships between two ledger records.

Use `ledger_search` to find unknown records, `ledger_get` for known IDs, and `ledger_attention` for the follow-up
queue. Set `include_context=true` on the queue to fetch titles, owners and update times in the same call. Use
`ledger_stats` for totals. `ledger_whoami(project=...)` filters grants to one project. `can_verify_login` describes the
session. The project grant and reviewer independence are checked by `ledger_review`.

When a common code changes, the server sends `notifications/tools/list_changed`, so a connected client reloads the tool
definitions without a restart. A change made by another process (the admin web, `ledger-server-tool`) is noticed within
`ledger.mcp.code-poll-interval`. A new tool is registered when the server starts. The notification goes on the listening
stream of the session (`GET /mcp`); a session that has no listening stream when the tools change gets it as soon as it
opens one.

`ledger_record_case` takes `issue_id`, `observation` (1 to 4000 characters) and `reason`, and optionally `evidence`,
`source_quote` and `observed_at` (ISO-8601 with `Z` or an offset). In `ledger_batch` the same arguments go in an operation
`{"op": "record_case", ...}`:

```json
{"issue_id": "WEB-I-0007", "observation": "checkout returns 500 for a gift card",
 "source_quote": "I can't pay with my gift card",
 "observed_at": "2026-11-05T10:00:00Z", "reason": "second report of the same failure"}
```

### Tool description versions

The description of every tool in `tools/list` starts with the version of the server in brackets, for example `[Veridger 18.4.4]`, and the
server instructions name the same version. A tool description whose version differs from the version in the instructions is a stale
definition (a client that loaded the tools before the server was updated): connect again or open a new session.

The marker is the version of the build. The server (`ToolCatalog`) adds it in front of every description, so it is never typed into a
description and no tool declares a version of its own; a registration again after a change of the common codes keeps it. The marker tells
a client which version of the definitions it holds. It does not say that anybody read a description again.

### Description review gate

The SHA-256 fingerprints are the only gate for reviewing the descriptions: one for each tool and one for the central processing of
the schema that every tool is served. Each MCP tool lives in its own single-tool
`ToolAdapter` class and pins its fingerprint as one line `<tool>=<fingerprint>`, in the order of the tool names, in
`ledger-mcp-server/src/test/resources/tool-description-fingerprints.properties`. A fingerprint is not text that a model reads, so it
stays out of the message bundles (`messages/mcp.properties`, `messages/mcp_ko.properties`) and only the tests read that file. The
fingerprint hashes the tool class source (line-ending normalized) and the input and output contract that the tool reaches: its
parameters, the records, enums and sealed types it
exposes, and every runtime annotation on them, including the Jackson annotations that change how a value is serialized or deserialized.

The schema that a client is served is also shaped for every tool alike: `ToolCatalog` and `SchemaDocument` close every object of
the input schema, turn the choices and the common codes into enumerations (a choice that its tool also takes in other spellings
into examples), add the response options and wrap the output in the result envelope. That central processing has one fingerprint
of its own, `catalog.schemaProcessing` in the same file. It
hashes the sources of the packages `org.veridger.mcp.catalog` and `org.veridger.mcp.reflection` (except the poller that notices a change
of the common codes) and the versions of Spring AI, the MCP SDK and Jackson in `gradle/libs.versions.toml`, which generate the base
schema. When it changes, its test fails for all tools at once until their descriptions were read against the schema they are served.

| | Version marker | Fingerprint |
|---|---|---|
| Source | the version of the build, added by `ToolCatalog` | `<tool>` and `catalog.schemaProcessing` in `tool-description-fingerprints.properties` |
| Changes when | every release | the tool class or its input and output contract changes; for every tool at once, the central processing of the served schema changes |
| Ensures | a client can tell a stale definition from the current one | a changed tool fails its test until its descriptions are read against the new contract |
| Does not ensure | that a description was read again | that a description still matches a change made only in the services behind the tool, or the active common codes that fill an enumeration |

When a tool class or a type it exposes changes, only that tool's fingerprint test fails, and the failure does not print the new hash.
Run `./gradlew :ledger-mcp-server:inspectToolDescription -Ptool=<name>` to read its English and Korean descriptions beside the live
contract, correct the descriptions where they no longer match, and then update the `<tool>` line of the fingerprint file. Editing only the text of a
description is a review in itself and changes no fingerprint. At every release, move the version of the build and nothing per tool: the
marker follows the build, and only the tools whose fingerprint test fails need a review.

## Verification records

A verification record says how work was checked, in a form that fits any field: code, a manuscript, a video. It holds a
`method_summary`, one or more numbered check items (`what`, `how`, `expected`, `actual`, `outcome` `PASS`, `FAIL` or `NA`),
the `result` (`PASS` or `FAIL`), when it was done (`performed_at`, default now), the `environment`, and sealed
evidence attachments of your own (`attachment_ids`). One record may be about several issues, specifications and tasks of
one project (`targets`). `result` `PASS` is refused when an item failed (`VERDICT_CONTRADICTS_ITEMS`); `FAIL` may stand over
passing items. Its ID is `<PROJECT_CODE>-VER-NNNN`.

```json
{"project_id": "studio", "targets": [{"entity": "task", "id": "STUDIO-T-0012"}],
 "method_summary": "Proofread chapter 3 against the house style guide, second pass.",
 "items": [{"what": "spelling", "how": "read aloud", "expected": "no errors", "actual": "2 found, fixed", "outcome": "PASS"},
           {"what": "citations", "expected": "all resolve", "actual": "all resolve", "outcome": "PASS"}],
 "result": "PASS", "environment": "printed proof", "reason": "second proofreading pass of chapter 3"}
```

A record is never changed. Check again with a new record. A record written in error is retracted with `ledger_correct` on its
`CREATE` history row (`history_id` of the answer): it stays readable as retracted. A retracted pass no longer counts. A
retracted failure does not bring an earlier pass back: the work needs a new record that passes.

When a project requires verification records (`verification_required` in `ledger_projects`, on by default), moving an issue
to `RESOLVED` or a task to `COMPLETED` is decided on the latest record of that issue or task, without retracted passes. That
record must have passed and be newer than the last rework return by a reviewer. This holds for `ledger_transition`, `ledger_record_deliverable`
with `mark_done=true` (its default is `false`), both inside `ledger_batch`, and the owner in the admin web. Otherwise, the
completion is refused with `VERIFICATION_REQUIRED`. Only the owner can complete without such a
record, in the admin web and with a reason, which is recorded with the completion and listed in `ledger_verifications` (`show=WAIVED`) for the reviewer. A specification is not
checked. A reviewer's `VERIFIED`, the undoing of a return, and records completed before the rule was on are not affected.
In `ledger_batch`, an `op=record_verification` before a transition of the same target counts for that completion.

When a project has test cases and its test gate on (`tests_enabled` and `test_gate` in `ledger_projects`), the same
completions of an issue or task also need a test scope (its links, `op=test_link`) that holds at least one active enabled case linked to
the scope's milestone, with every such case met: passed by results published after the case's
`linked_seq` and after the last rework return.
Otherwise, also when the issue or task has no test scope, the completion is refused with `TESTS_INCOMPLETE`. Work that has no test case, such as research, a document or an installation, is completed with `tests_waived_reason`, which its reviewer judges. While a case is unmet the reason does not help: only the owner can complete the work, in the admin web and with a reason. A named case that was retired does not count; work whose scope names only retired cases is completed with `tests_waived_reason`, and a named case outside the scope that is retired is listed in `dropped_cases`. The reason is
kept with the counts it was decided on, and `ledger_attention` lists the issue or task as
`RESOLVED_TESTS_WAIVED` or `DONE_TESTS_WAIVED` until a reviewer verifies it, or until it moves again. A failure of a case of the scope
that is published after the completion lists it as `RESOLVED_THEN_FAILED` or
`DONE_THEN_FAILED` until a later result meets the case. The two gates are separate, so the owner may need to give both
reasons. A waiver reason does not meet the cases: a milestone with an active enabled linked case that is not met
stays `BLOCKED` and is not closed. When a case is no longer needed, for example because the feature that it checks was removed, retire it (`ledger_test_case_save` with `state=RETIRED`) or take it off the milestone (`ledger_link` `test_case_milestone` with `remove=true`), whether it is met or not. It then leaves the count and the test scopes, and the history keeps the author and the reason. A link of the scope (`op=test_link`), the tags of the case, and a test that is turned off in the source and synchronized take a case out in the same way. A case that leaves open work or a milestone before it is met stays in sight until it comes back: `ledger_issue` and `ledger_task` list it in `dropped_cases`, and the issue, task, and milestone pages of the admin web show it, each with who took it out, when and why. The reviewer judges whether that was right, and returns the work when the case belongs back in it. With `cases_to_return` the return names the cases that must come back: whether the test gate is on or off, the work then cannot be completed (`CASES_NOT_RETURNED`) until its scope holds each of them again and each is met. `ledger_issue`, `ledger_task` and the pages of the admin web show these cases. A reviewer who took no part in the work takes the request back with `ledger_review_correct` on the return, for all its cases or for those in `cases`; undoing the return does the same, and the owner does it on the page of the issue or task. A case that comes back into the count of a milestone (reactivated, enabled again, or linked again) counts only results published after that change: it is not run until a new result arrives. Results belong to the number of the case, so they stay when the test that carries the number is renamed or moved, or when another test takes the number over. `ledger_test_sync` never changes the texts of a case; `ledger_test_case_save` keeps a field that is left out and clears an optional one with `""` (or `[]` for `tags`).

**Which records are checked.** A test case links to the records it checks with `ledger_batch` `op=test_link` (`entity`, `id`, `action` `add`, `remove`, `carry` or `move`): an issue, a task, a specification, a decision record, a work rule, a purpose, or an observed case. A link of an issue or task reads the cases of its milestone and makes its test scope; a link of any other record names one case. `action` `move` with `milestone` or `milestone_id` moves the whole scope of an issue or task to another of its active milestones, also when the record left the one it moves from. A milestone that it moves from and that still holds the record has to be active too; moving to the same milestone is `NOTHING_CHANGES`, and a record without links is `NOT_FOUND`. The answer gives the number of moved `links`; the cases that the new milestone does not have (`dropped`) and the retired ones (`retired`) are in the answer and in the history, and the reviewer sees them as `dropped_cases`. The items of a record are the top-level list entries of its text: the acceptance criteria of a specification and the success condition of a task. A link names the item it checks with `item`, its number. When an item is edited, its link stays and is marked to be checked again (`recheck`) until `action` `carry` with `link_no` points it at the item it checks now, which also forgets the old item as taken out of the text when the new one was not in the text before the save that took the old one out; when an item leaves the text, `ledger_spec` and `ledger_task` list it in `dropped_items`. A reviewer who returns a specification or task can name items that must come back with `items_to_return`; it is completed (`ITEMS_NOT_RETURNED`) only when each is in the text again with a case linked to it; for a task that case also has to be met in its test scope. Whether the cases of a specification pass is judged by the `coverage_gate`, not by this check. `ledger_tests` `view=coverage` gives one standing per record, worked out as at its completion: `WAIVED` (in each milestone that the completion waived), `NO_CASE` (the record has no link to a case or to a rule that selects cases, or its links name only retired cases, and its test scope holds none), `FAILED`, `NOT_RUN` (a case was not run or skipped, or the record is linked but no case counts: each is retired, disabled or not of the milestone, or its rules select none), `PARTIAL` (an item without a case, a link to an item that changed, or an item taken out of the text), `CONFIRMED`, or `CONFIRMED_UNSPLIT` (a record without items). Results from before a reviewer last returned an issue, specification or task do not count; `returned_results` gives, per record and per kind, how many cases have a latest result that was left out for that reason. The `checks` of `view=case` name the records that link the case and the issues and tasks whose test scope takes it in. With `milestone` the view lists its issues, specifications and tasks; without it, every decision record, work rule in effect, purpose and observed case of the project, linked or not. Cancelled, merged and not-an-issue records and their observed cases, rejected, superseded and deprecated decision records, retired purposes and linked work rules that are no longer in effect are counted apart. The `indirect_checks` of `view=case` name only records of projects that the caller may read. To follow one record, read `view=links` with its `id`, then `view=case` for each case. `view=case` gives `last_result`, the newest published result of the case in the project that was not skipped (outcome, run, commit where the run gave one, `published_at`), and `view=links` gives the same for each case the record names (`last_results`). Each item in `view=links` has a `standing`: `MET`, `FAILED`, `NOT_RUN` or `NO_CASE`, read in each milestone that holds the record, the worst deciding. A code change whose `deliverable_ref` is a commit carries `evidence_runs` (the published runs on that commit and the results of the record's cases there), and each target of a verification record carries `last_results` (the last result of its cases published up to the time of the record). The purposes of the product are records of their own (`<CODE>-P-NNNN`): an agent proposes them with `op=purpose`, and only the owner confirms, refuses or retires one, in the admin web. `view=purposes` shows each confirmed purpose with its end-to-end cases. With the project attribute `coverage_gate` on (off by default), an issue is resolved and a specification or task completed only when it stands `CONFIRMED`, `CONFIRMED_UNSPLIT` or `WAIVED` in each of its milestones (`COVERAGE_INCOMPLETE`), and a milestone closes only when all its records do.

**Code coverage in the answers.** When a published run carries code coverage ([Code coverage](administration.md#code-coverage)), each such run in `view=runs` and `view=run` has `coverage`: the `commit`, `lines_total`, `lines_covered`, `lines_percent`, `branches_total`, `branches_covered` and `branches_percent`. A percentage has one decimal and is rounded down; `branches_percent` is left out when there is no branch. The answer of `view=runs` also has `coverage` for the milestone: `standing` (`MET`, `NOT_MET`, `NOT_REPORTED` when the project sets a minimum and no run reported coverage, or `NO_MINIMUM`), the minimums of the project (`lines_minimum`, `branches_minimum`, each left out when not set), and, from the latest published run that reported coverage, `run_id` and `latest`. `previous` gives that of the nearest earlier milestone that has one (`milestone_id`, `milestone`, `run_id`, `coverage`) and how far the latest differs from it in percentage points (`lines_change`, `branches_change`). The milestone `coverage` is left out when no run reported any and the project sets no minimum. The standing keeps nothing from being completed.

The tags of test cases belong to the project. `ledger_batch` with `op=test_tag` makes one from a `code` (`^[A-Z][A-Z0-9_]{0,31}$`) and a `name` (at most 200 characters), renames it, retires it or brings it back; the last three need the `expected_version` that `ledger_tests(view=tags)` returns. The code never changes, and no other tag of the project has the same name. The history of a case lists the names of its tags with commas between them, and puts a name that holds a comma or a quotation mark in quotation marks. The `tags` of a case and the `pattern` of a `TAG` selector are codes. A code that the project does not have, or whose tag is retired, is refused with `CODE_INVALID` and the codes that can be used. A retired tag stays on the cases and selectors that already have it.

## Project permissions

Permissions apply to the current host session and project. Creation and editing each have their own grant. Project settings, milestone closing, archiving and restoration, and session grant administration are owner operations.

The owner grants single permissions, one by one or from a preset. The product offers three presets: **View** (`read`), **Author** (every permission except `verify`, `rule_propose` and `rule_publish`) and **Review** (`read`, `issue_create`, `verification_record` and `verify`). `rule_propose` and `rule_publish` are in no preset.

| Permission | Allowed actions |
|---|---|
| `read` | Read the project and its issues, specs, tasks, ADRs, verifications, tests, history, statistics, work rules, and linked attachments through MCP read tools (and MCP resources/prompts for OAuth sessions). Write and review scopes do not grant read access on their own. |
| `issue_create` | Register an issue with `ledger_issue_save`. |
| `issue_update` | Edit issues, change author states, add observations, manage issue–task and issue–issue relationships, or link issues to milestones. |
| `spec_create` | Register a specification with `ledger_spec_save`. |
| `spec_update` | Edit or move specifications, change author states, manage specification links to issues or tasks, or link specifications to milestones. |
| `task_create` | Register a task with `ledger_task_save`. |
| `task_update` | Edit or move tasks, change author states, withdraw a task completion report as an author, or link tasks to milestones. |
| `deliverable_create` | Register a deliverable. `mark_done=true` also resolves the issue or completes the specification or task; that needs `issue_update`, `spec_update` or `task_update` of the target as well. |
| `deliverable_update` | Amend check metadata on an existing deliverable or correct its audit history. The target retains its state. |
| `verification_record` | Record a verification with `ledger_record_verification`, or retract one with `ledger_correct`. |
| `milestone_create` | Register a milestone with the batch `milestone` operation. |
| `milestone_update` | Rename a milestone, change its description, or move it in the order of its project. |
| `adr_create` | Propose an architecture decision record with `ledger_adr_save`. |
| `adr_update` | Edit a proposed record, decide it (accept or reject), supersede or deprecate an accepted record, and manage its links. Creating a record that is decided at once, supersedes records or has links needs `adr_update` as well. |
| `verify` | Record independent verdicts, return reported work for rework, withdraw earlier verdicts, or correct review history. A verification record (`verification_record`) is the checker's record of how the work was checked; it is not a verdict. |
| `test_sync` | Create or edit test cases (`ledger_test_case_save`, `op=test_case_save`), sync the tests that check them (`ledger_test_sync`), link or unlink a case and a milestone (`ledger_link` `test_case_milestone`) and keep the tags of the project (`op=test_tag`). |
| `test_upload` | Record and publish a run of test results with `ledger_test_results`. |
| `test_scope` | Link test cases to the records they check (`op=test_link`). |
| `rule_propose` | Propose work-rule additions, updates, or retirements with `ledger_rule_propose`. Proposals are staged for review and never published directly; `ledger_rule_drafts` shows what became of them. |
| `rule_publish` | Inspect drafts (`ledger_rule_drafts`), decide proposals (`ledger_rule_decide`), and publish staged drafts (`ledger_rules_publish`) on the project's own rule set via `ledger_reviewer`. Cannot manage shared or all-project sets; grant standalone to dedicated review sessions. |

For a cross-project relationship, grant the relationship's update permission in both projects. Moving a record checks its update permission in both projects. Merging issues requires `issue_update` in both projects. If the source is verified, withdrawing that verdict also requires `verify` in the source project. Linking an existing record to a milestone checks the record's update permission. Batch operations apply the same permissions as individual operations.

| Review case | Tool and required permission |
|---|---|
| `RESOLVED → VERIFIED` for an issue or `COMPLETED → VERIFIED` for a specification or task | `ledger_review` with `verify`, evidence, and an independent session. An issue also needs a deliverable. |
| Return a report for rework, `RESOLVED → OPEN` for an issue or `COMPLETED → ACTIVE` for a specification or task | `ledger_review` with `verify`, evidence, and an independent session. |
| Undo your own return while no one but a reviewer has changed the record since: `OPEN → RESOLVED` or `OPEN → VERIFIED` for an issue, `ACTIVE → COMPLETED` or `ACTIVE → VERIFIED` for a specification or task | `ledger_review` with `verify`, evidence, and an independent session, the rules of the return. The history row is a reviewer decision. An edit, transition, correction, deliverable or observation by anyone but a reviewer ends it: the worker reports again, and `OPEN` or `ACTIVE` otherwise never reaches `VERIFIED`. |
| Withdraw a prior verdict such as `VERIFIED → ACTIVE` on a task | `ledger_review` with `verify` and evidence. |
| Withdraw a verdict while cancelling work, or dismissing or disputing an issue | `ledger_review` with `verify`, the applicable update permission, and evidence. |
| Merge a `VERIFIED` issue into another | Two steps. A reviewer returns it to `OPEN` with `ledger_review`, `verify`, and evidence. Then `ledger_transition` with `to` `MERGED` and `merged_into` merges it, with `issue_update` on both projects. `ledger_review` takes no merge target and cannot merge. |
| Start the work on an issue, `OPEN → ACTIVE` (`ACTIVE` is entered from `OPEN` only) | `ledger_transition` with `issue_update`. |
| Withdraw an author report without a review decision | `ledger_transition` with the record's update permission. |
| Correct an erroneous history entry | `ledger_correct` with the record or relationship's update permission, or `ledger_review_correct` with `verify` for review history. Both add history. |

Project permission is checked against the current state, target state, and write path. Ordinary task changes use `task_update`. Reading ledger records requires caller identity (the client hook or an OAuth session) and a live `read` grant on each accessed project; only `ledger_whoami` is callable without a project grant. Attachment capabilities have their own rules in the next section.

| Example refusal | Error |
|---|---|
| A create-only session edits an existing record, or an edit-only session attempts to create one | `SESSION_NOT_GRANTED` with the required permission |
| A reviewer with only `verify` assigns an owner or changes an ordinary author state | `SESSION_NOT_GRANTED` with the record's update permission |
| A write names, by its ID, a record of a project in which the session has no live permission at all | `NOT_FOUND`, exactly as for an ID that does not exist |
| A write names a project in which the session has no live permission, whether or not the project exists | `SESSION_NOT_GRANTED` |
| A create gives a specification or task an id that a record of another project has, and the session may not read that project | `ID_PREFIX_MISMATCH`, as for an id of another project's numbered form |
| `ledger_transition` receives `VERIFIED` as its target | `VALIDATION_FAILED` |
| An author operation attempts to leave a verification state | `VERIFY_NEEDS_REVIEWER_LOGIN` |
| A participant attempts to approve or return their own work | `SAME_SESSION` |
| A new deliverable or a file evidence reference lacks a finalized `attachment_id` | `VALIDATION_FAILED` (`attachment_id`) |
| A transition reaches a rule that requires evidence without supplying it | `EVIDENCE_REQUIRED` |

The session that opened an issue can review a fix made by someone else. An owner or a session that started the work (moved it to `ACTIVE`), edited or resolved the issue, recorded a case, or recorded or amended its deliverables cannot act as its independent reviewer.

## Architecture decision records

An architecture decision record (ADR) keeps one decision of a project: its context, the decision, the alternatives and the consequences. The server issues its ID `<PROJECT_CODE>-ADR-NNNN`; a record never moves to another project.

| Status | Moves to | What it means |
|---|---|---|
| `PROPOSED` | `ACCEPTED`, `REJECTED` | written and open for review; the title and the text may change |
| `ACCEPTED` | `SUPERSEDED`, `DEPRECATED` | the decision in force; the title and the text never change again (`ADR_DECIDED`) |
| `REJECTED` | none | decided against; it never opens again |
| `SUPERSEDED` | none | replaced by the accepted record in `superseded_by` |
| `DEPRECATED` | none | withdrawn without a replacement |

- Deciding a record (`ACCEPTED` or `REJECTED`) records the time of the server as `decided_at`.
- To replace a decision, accept the new record with `supersedes=[<old IDs>]`, or move the old record to `SUPERSEDED` with `superseded_by=<accepted ID>`. Either call writes both records and their history in one transaction. Only an `ACCEPTED` record of the same project can be superseded, and only by an `ACCEPTED` record; a record that was superseded already is refused with `ADR_NOT_ACCEPTED`, so a record is superseded once and no chain closes on itself.
- Links to issues, specifications and tasks of the same project, and to milestones (`kind` `milestone` with `milestone_id` or the milestone name), may be added or removed (`remove=true`) in any status.
- The owner may also accept, reject or deprecate a record in the admin console; writing and superseding records stay with the agents.
- `ledger_get`, `ledger_search` (`kinds=["adr"]`) and `ledger_history` (`entity=adr` for records, `adr_link` for their links) include the records.
- `ledger_correct` marks a history row of a record or of one of its links as erroneous with `adr_update` in the project of the record; the record itself does not change.

## Work rules

A project's effective work rules merge its linked global (`all-projects`) sets, shared sets, and its own project set into immutable numbered revisions (`rules_rev`) with a canonical SHA-256 digest (`rules_sha256`).

- **Delivery and discovery.** Call `ledger_rules` in `json` or `markdown` format (optionally filtered by `since_rev`, `phase` — `GENERAL`, `BEFORE_COMPLETE`, `BEFORE_REVIEW`, `BEFORE_RELEASE` — `role`, and `include_text`). OAuth MCP clients with a live `read` grant on the project can also read the resource template `veridger://projects/{id}/rules` (`text/markdown`) and invoke the prompt `work_rules` (static-token sessions use `ledger_rules` with the client hook). Write responses (including idempotent replays) attach a compact `rules_notice` whenever the project has published rules the calling session has not yet acknowledged. If that lookup fails, the committed write is answered without the notice.
- **Acknowledgement and enforcement (`rules_enforce`).** Each project sets `rules_enforce` to `NONE`, `ACK`, or `CHECK`. The default of the attribute definition is in force for every project without a value of its own (`NONE` at first; it cannot become `CHECK` while `verification_required` is off for one of those projects):
  - `NONE`: rules are delivered and noticed, with no write block.
  - `ACK`: author writes (other than `ledger_rules_ack`) fail with `RULES_NOT_ACKNOWLEDGED` until the session calls `ledger_rules_ack` with the current `rules_rev` and `rules_sha256` (a stale revision or hash returns `RULES_REV_MISMATCH`).
  - `CHECK`: requires `verification_required` to stay on (`CHECK` cannot be enabled while `verification_required` is off, and `verification_required` cannot be turned off while `CHECK` is active). In addition to `ACK`, resolving an issue or completing a task requires every applicable `MUST` / `BEFORE_COMPLETE` rule at its current version to be checked via `rule_id` and `rule_ver_no` on check items of the standing passing `ledger_record_verification` (otherwise `RULES_UNCHECKED`). A rule that does not apply gets the outcome `NA` with the reason in `actual`. Only the owner can complete without the checks, in the admin web and with a reason.
- **Violation links and client hook version.** Use `ledger_link` with link kind `issue_rule`, `a` the issue and `b` the ID of a rule in effect in the issue's project (otherwise `VALIDATION_FAILED` on `b`), to link an issue to the rule it violates. Work-rule tools, projects using `ACK` or `CHECK`, and project-scoped read tools require a client hook of the server's major version, `18.0.0` or later (`CLIENT_VERSION_UNSUPPORTED` on older hooks).
- **Proposing a rule (`rule_propose`).** A session proposes a rule for the set of the project, a linked shared set or a set of all projects with `ledger_rule_propose`. Every server has a set for all projects from the start: `COMMON`, or `ALL_PROJECTS` where that code was taken. A set that cannot take the rule is refused with the reason, what the owner can do about it, and the sets that apply to the project: `WORK_RULE_SET_NOT_LINKED` (neither linked nor for all projects) or `WORK_RULE_SET_RETIRED`. The owner approves a proposal in the admin web, which puts the rule into effect in the same step. The proposing session reads the state (`PENDING`, `ACCEPTED`, `REJECTED`) and the reason of the decision in `own_proposals` of `ledger_rule_drafts`; it never decides its own proposal.
- **Delegated publishing (`rule_publish`).** A session granted `rule_publish` uses the `ledger_reviewer` channel to inspect drafts (`ledger_rule_drafts`, a signed read with no `operationKey` that marks rule text and proposals with `untrusted_content=true`), decide proposals (`ledger_rule_decide`), and publish staged drafts (`ledger_rules_publish` with optimistic `expected_draft_rev`, refusing unchanged snapshots with `NO_CHANGE`).
  - **Scope and standalone grant.** `rule_publish` applies strictly to the project's own rule set and cannot manage or publish shared sets or all-project sets. Grant `rule_publish` standalone to dedicated review sessions rather than routine author sessions.
  - **Self-approval checks and limits.** Self-approval enforcement (`SAME_SESSION`) is session-level: a session cannot decide its own proposal or publish a batch containing drafts that originated from itself, and a delegated session cannot decide a proposal whose `overrides_rule_id` names a rule of another set (`SESSION_NOT_GRANTED`; only the owner decides it). Two separate sessions operated by the same person are not blocked from approving each other; drafts authored or edited by the owner (which clears prior proposal provenance) can be published by a delegated `rule_publish` session; and revoking `rule_publish` stops future delegated actions while keeping already-published immutable revisions in history.


## Review guidelines

The owner writes the guidelines of the independent review on the admin web (**Independent review**, `/reviews/guidelines`), typed or taken
from a UTF-8 file, at most 200,000 characters. Every saving is a new version, and a saving from a page that showed an older version is
refused; guidelines without text are none. While there are guidelines, `ledger_whoami` and the reads before a verdict (`ledger_get`,
`ledger_issue`, `ledger_spec`, `ledger_task`) give a session with live `read` and `verify` grants on one project `review_notice`, also when `fields` narrows
the answer: it tells the session to read every part with `ledger_review_guidelines` in full before it judges. A session without those
grants is told nothing and cannot read them. Agents only read the guidelines; no tool changes them.
## Input, output, and errors

- Use the connected server's `tools/list` schemas for the exact parameter names, JSON types, and required fields. The tool tables above describe each operation and its scope.
- When `ok` is `true`, read the tool's result in `data`. When `ok` is `false`, read `error.code` for the stable error token, `error.details` for context, and `error.issues` for field errors. A field error gives its `path`, `reason`, and `allowed` values where applicable.
- All 47 attested tools — the 22 write and session tools (including `ledger_whoami`, `ledger_rule_drafts`, and `ledger_test_case_save`), the five attachment tools (`artifact_begin`, `artifact_chunk`, `artifact_finish`, `artifact_status`, `artifact_read`), and all 20 read tools (every tool except ticket-authorized `artifact_download_chunk`) — carry the reserved argument `_hostAttestation` for static-token callers: a token `ala5.<clientVersion>.<author>.<tool>.<operationKey>.<argumentsDigest>.<issuedAt>.<keyId>.<signature>` that the client hook signs with the host key of its PC (never write it yourself; see [agent integration](client-hooks.md#client-hooks)). The server verifies, in this order, the form, the major version of the hook (it must be the major version of the server, see [compatibility](compatibility.md#client-and-server)), and the signature under a host key that the owner registered. It then verifies the binding to the tool, the `operationKey` and the arguments, the time window (`ledger.attestation.window`, default 5 minutes), and only then the live grants. An OAuth client sends no `_hostAttestation`: the server identifies it from its access token and checks the same live project grants.
- Every read tool requires caller identity and a live `read` grant on the target project (broad queries return only projects where the caller holds `read`; ungranted project arguments return `SESSION_NOT_GRANTED` identically for existing and nonexistent projects). Only `ledger_whoami` is callable with empty grants. Author writes require a live grant for the operation on each affected project. Reviewer writes additionally enforce the reviewer rules. See [Ledger concepts](concepts.md#concepts).

| Error code | Handle it by |
|---|---|
| `VALIDATION_FAILED` | Correct the fields identified in `error.issues`. |
| `HOST_ATTESTATION_REQUIRED` | Confirm the host added the session proof. See the [agent integration checklist](client-hooks.md#verify-the-connection). |
| `ATTESTATION_UNSIGNED` | The value is a plain `<vendor>:<session-id>`. Update the client hook to the signed form. |
| `CLIENT_VERSION_UNSUPPORTED` | The client hook that signed the call is of another major version than the server (`<15.0.0` for a hook of an older token format). Update the hook on that PC to a release of the server's major version and start a new session; see [compatibility](compatibility.md#client-and-server). |
| `ATTESTATION_MALFORMED` | The value is not a valid signed token. Let the client hook make it; do not write it by hand. |
| `ATTESTATION_SIGNATURE_INVALID` | No live host key registered on this server matches the signature: the key of the PC is not registered, was revoked or is wrong. All three give the same answer. Print the key with `host-key <server>` and ask the owner to register it with `host-key-register`. |
| `ATTESTATION_BINDING_MISMATCH` | The token was signed for another tool, `operationKey` or arguments (`error.details.field` names which). Do not change a call after the hook signed it. |
| `ATTESTATION_TIME_WINDOW` | The issue time is outside `ledger.attestation.window` from the server time. Check the clock of the client PC. |
| `SESSION_NOT_GRANTED` | Confirm the session's live scope on the target project. |
| `NOT_FOUND` | Check the ID. A record of a project in which the session has no live permission gives the same answer, so also check the projects in `ledger_whoami`. |
| `VERSION_CONFLICT` | Read the latest version of the record or milestone and review the changes before trying again. |
| `OPERATION_CONFLICT` | Reuse the existing key only with the original request. Use a fresh key for a different write. |
| `VERIFY_NEEDS_REVIEWER_LOGIN` | Set, withdraw or correct a verification with `ledger_review` or `ledger_review_correct` from a session with a live `verify` grant on the project; `ledger_transition`, `ledger_correct` and `ledger_batch` cannot. |
| `SAME_SESSION` | Assign a reviewer who meets the independence requirements for the record. |
| `VERIFICATION_REQUIRED` | The project requires verification records and the issue or task has no latest record that passed. `error.details` names the gap: `NONE` (no record), `LATEST_FAILED` (the latest record failed, also if it was retracted) or `STALE_AFTER_RETURN` (the latest passing record is older than the last rework return). Check the work and record it with `ledger_record_verification` (`result` `PASS`), then complete again. Only the owner can complete without a check, in the admin web and with a reason. To record a deliverable without completing, leave out `mark_done`. |
| `TESTS_INCOMPLETE` | The project's test gate is on and the issue or task has no test scope, or its scope has an active enabled linked case that is not met, or no matching case at all. `error.details` gives `target`, `milestone_id` (left out without a scope), `members`, `not_run`, `fail`, `error`, `skip`, `unstable`, `outside` (named cases that cannot be in the scope), `retired` (named cases that were retired; they do not hold the completion), and `milestone_left`. Set a test scope and publish results. Give `tests_waived_reason` when the work has no case. While a case is unmet, only the owner can complete the work, in the admin web and with a reason. |
| `CASES_NOT_RETURNED` | The reviewer who returned the issue or task asked for test cases back, and one of them is not in its test scope again or is not met there. `error.details` gives `target` and `cases`. Put them back with `op=test_link` and publish results, or ask the reviewer to take the request back. The reviewer takes the request back with `ledger_review_correct` on the return. |
| `ITEMS_NOT_RETURNED` | The reviewer who returned the specification or task named items that must come back, and one is not in the text again, has no case linked to it, or its case is not met. Put the item back, link a case to it with `op=test_link` and publish results, or ask the reviewer to take the request back. The reviewer takes the request back with `ledger_review_correct` on the return, without `cases`. |
| `COVERAGE_INCOMPLETE` | The project's coverage gate is on and the record does not stand `CONFIRMED`, `CONFIRMED_UNSPLIT` or `WAIVED` in one of its milestones. `error.details` gives `target`, `milestone` and `standing`. Link a case to each item, publish results, and read `ledger_tests` `view=coverage`; give `tests_waived_reason` when the work has no link to a case. Work whose cases do not yet check it is completed only by the owner, in the admin web with a reason; either way the completion is kept as a waiver. |
| `MILESTONE_NOT_ACTIVE` | Target an `ACTIVE` milestone, or ask the owner to restore a `CLOSED` or `ARCHIVED` milestone in the admin web before creating or linking records. |
| `RULES_NOT_ACKNOWLEDGED` | Read the project's published rules with `ledger_rules` and call `ledger_rules_ack` with the current `rules_rev` and `rules_sha256` before writing. |
| `RULES_REV_MISMATCH` | A newer work-rule revision was published; fetch the latest revision with `ledger_rules` and acknowledge the new `rules_rev` and `rules_sha256`. |
| `RULES_UNCHECKED` | Record a passing verification (`ledger_record_verification`) whose check items cover each missing `MUST` / `BEFORE_COMPLETE` rule (`rule_id` and `rule_ver_no`), with the outcome `NA` and the reason for a rule that does not apply. Only the owner can complete without the checks, in the admin web and with a reason. |
| `DRAFT_EXISTS` | The rule of the proposal already has a staged draft, which accepting would replace; the draft and the proposal stay as they are. Publish the draft (`ledger_rules_publish`) or have the owner discard it in the admin web, then decide again. A proposal made before the draft was published is based on an older version of the rule: ask for a new one. |
| `NO_CHANGE` | Staged drafts produce the same canonical ruleset hash as the latest revision; edit a draft before publishing. |

### Work in the background

`ledger_test_sync` and `ledger_test_results` with an `ingest_id` read a file and write all it holds, which takes longer the more the file holds. With `background: true` the server accepts such a call and does the work by itself, so the client can go on.

1. The first call checks the caller, its permission and whether the file has arrived. It answers with `background`: `state` (`WAITING` or `RUNNING`), `accepted_at` and, once the work has begun, `started_at`. There is no `status` yet, and every count is 0.
2. The same call with the same `operationKey` tells where the work stands. When the work is over it gives the answer that the call gives without `background`, or fails with the refusal of the work.
3. After a refusal, send the corrected call with a new `operationKey`.

The work is done once, however often the call is sent. It goes on after a restart of the server, and the permission of the author is checked again when it is done. A call that was answered gets the same answer also after its file has been deleted. A call without `background` is answered when its work is done, as before.

## Attachments

New deliverables, independent reviews and returns for rework, and evidence-required transitions use a server-finalized
`attachment_id`. Transition fields `evidence_uri` and `evidence_sha256` and the case field `evidence` describe the attached evidence.
A case observation or correction may consist of text alone. Author operations in `ledger_batch` follow the same rules.
The session that writes the record must have finalized the attachment it links.

Find `attachment_id` in deliverable or case details or in `ledger_history`. Use `artifact_status` for the file list and sequence
numbers, then `artifact_read` to prepare a local download. Reading a linked attachment requires a live `read` grant on a linked project (even for the original uploader), while unlinked sealed bundles remain readable by their uploader. Uploading (`artifact_begin`) requires a live write or review grant.
The history and detail views retain source references on older records.

- **Upload local files.** Write one path per line in a UTF-8 file. Relative paths resolve from the list's directory.
  Run `ledger-cli attachments-upload plan --file-list=paths.txt --operation-key=<key>`. Pass its JSON to
  `artifact_begin` from the authorized MCP session. Save the returned `data` object privately as `staging.json`: it holds one signed
  `uploadTicket` per file.
  Run `ledger-cli attachments-upload send --file-list=paths.txt --staging=staging.json [--url=<server-url>]`; without `--url` the CLI sends to the
  `transferUrl` of the staging data (see Server address).
  The CLI sends bounded chunks over HTTP to `POST /attachments/upload-chunk` of the server with each file's upload ticket and nothing
  else: no MCP connection, no bearer token and no browser sign-in. File contents bypass the agent context.
  It reads each file's server position (`GET /attachments/upload-chunk`) on retry and returns the attachment ID and file SHA-256 digests.
  Call `artifact_finish` in the same MCP session, then use its `attachmentId` as `attachment_id` on the ledger write.
  The owner can adjust the normalized JSON file list limit under **Attachments → Upload limit**. The default is 256 KiB.
  Keep the staging JSON private until the transfer is complete: the upload tickets are its credential.
  `attachments-send <file> --upload-id=<id> --upload-ticket-file=<file>` sends one file the same way; the ticket is read from the first line of the file, or from the standard input when the file is `-`, and never from an argument, which would stay in the process list, the shell history and the log of a tool call. A file of 0 bytes is sent as no chunk at all: `artifact_finish` seals it. A server that answers `ARTIFACT_BUSY` for a chunk is asked again three times (1, 2 and 4 seconds); if it is still busy the command stops and the same command resumes it.
- **Evidence as text, in one call.** An agent that holds the evidence itself, such as a report or the output of a command, gives `text` in place of `size` and `sha256` for each file of `artifact_begin`. The server stores the texts in UTF-8 and seals the bundle, the answer has `sealed` `true`, and its `attachmentId` can be used at once. The request is held to `ledger.mcp.max-request-size`. A bundle may mix texts and files; then the files are sent as below.
- **Files without `ledger-cli`.** An environment that may reach the host of the server, such as the sandbox of a web agent with the host on its allow list, sends each file with one plain request. It takes the size and the SHA-256 of the file itself (`wc -c`, `sha256sum`), calls `artifact_begin`, and sends:

  ```sh
  curl -T report.pdf -H "X-Veridger-Upload: <uploadTicket>" https://mcp.example.com/attachments/upload-chunk
  ```

  The body is the file and nothing else (`-T`, not a form). The answer gives `attachmentId`, `uploadId`, `size`, `sha256` and `sealed`: the last file of the bundle seals it, so `artifact_finish` is not needed. A ticket stores its file once: the same request again, or a second one that runs at the same time, is `409 ARTIFACT_CHUNK_CONFLICT`. A file of 0 bytes is sent too, with an empty body; until then the requests do not seal the bundle. A body of another size or SHA-256 than declared is `409 ARTIFACT_HASH_MISMATCH`, one that ends early `409 ARTIFACT_INCOMPLETE`; send the whole file again, and the server passes over the bytes it holds. When the right file is still refused, wrong bytes were stored before it: begin again with a new `operationKey`.
- **Server address.** `--url` is the address of the server, `scheme://host[:port]`; an MCP address such as `https://host/mcp` is reduced to
  its `scheme://host[:port]`, so the path is ignored. Without `--url` the CLI uses the `transferUrl` of the data object that `artifact_begin`
  or `artifact_read` gave, and without that it goes to the local server (`http://127.0.0.1:` and the MCP port of the installation). `--url` always wins.
  The server knows its address from `ledger.attachments.transfer.url` (the installer writes `https://<name>` into `mcp.yaml` for `--mcp-host=<name>`;
  an installation without `--mcp-host` sets it in `local.yaml`, or leaves it out: then `transferUrl` is omitted). The address of the data object is held to
  exactly the rules of `--url`: `https`, or plain `http` for `localhost`, `127.0.0.0/8` and `::1` only, with no user information, query or fragment; any
  other address stops the command with `ATTACHMENTS_TRANSFER_URL_INVALID` before a ticket or a byte is sent. The address of a plan is a statement of
  the server that answered the MCP call: a data object that someone changed can name another `https` host, so keep it as the server gave it, and name the
  server yourself with `--url` when the data object has passed through anything that you do not trust. Redirects are not followed.
- **Tickets, not sign-in.** The credential of a file transfer is a short-lived HMAC-signed ticket that the server gave to an authenticated MCP
  call and that only this server process can check: `artifact_begin` issues one upload ticket per file (bound to the author, the attachment, the
  upload, and the declared size and SHA-256; it expires one hour after the session expiry of the moment it was issued, about 70 minutes after `artifact_begin` with the default 10 minute upload TTL, and does not slide), `artifact_read` issues one download ticket (bound
  to the author, the attachment and the file; five minutes). The two kinds cannot be used for each other. Permission is judged twice: when the ticket is
  issued (an authenticated MCP call with the author's grant) and again on every transfer (the ticket's signature, expiry and target, and the author's live grant).
  A missing, forged, expired, foreign or wrong-kind ticket, or a header sent twice, is `403`, and the answer never contains the ticket. The upload session itself slides (every chunk extends it by the upload TTL, default 10 minutes; an idle session is `409 ARTIFACT_EXPIRED`), but the ticket does not: a transfer that runs past the ticket expiry stops with `403` although the session is alive. Call `artifact_begin` again with the same `operationKey` and files: it answers the same upload ids with new upload tickets, and the transfer resumes from the position the server holds. The server checks that the attachment, the size and the SHA-256 of the ticket are the ones the upload declares. `/mcp` and every other path keep the bearer token.
- **Refusals over HTTP.** When the server refuses a file transfer or a call of the CI API (`/api/ci/*`) for a reason of the ledger, the answer is JSON with only the error code (`{"code":"..."}`, not cached), and one code has one status on every path: a rejected or revoked CI credential is `401`, a rate-limited OIDC exchange `429`, any other refusal of trust or permission `403`, invalid input `400`, something not found `404`, a conflict or a transition that is not allowed `409`, and a failure of the server `503`. Only a `5xx` is worth sending again later: the CLI sends a file chunk again after a `5xx`, after the same short waits as a busy chunk, and tells a `4xx` with its code.
- **Reverse proxy and access gateways.** `GET /attachments/download`, `GET /attachments/upload-chunk`, `POST /attachments/upload-chunk`, `PUT /attachments/upload-chunk`, `GET /tests/ingest-chunk` and `POST /tests/ingest-chunk` must reach the
  server without a user sign-in of the proxy or gateway in front of it (its access policy must let these paths through), because the
  signed ticket in the header `X-Veridger-Download` or `X-Veridger-Upload` is their authentication. A chunk is a `multipart/form-data` request of at most about
  272 KiB, so the proxy must allow that body size; a `PUT` carries a whole file (up to `ledger.attachments.max-file-bytes`, 64 MiB by default), so allow that size on this path when agents send files without `ledger-cli`. The `Host` allow list and the `Origin` rule apply as for `/mcp`; the CLI sends no `Origin`.
- **OAuth reuse.** `mcp-check` with `--oauth` shares private credentials under `.veridger/oauth/` in the current user's home. The attachment commands do not use OAuth.
  The address of the server is `https`; plain `http` is accepted for a loopback host only (`localhost`, `127.0.0.0/8`, `::1`), so a bearer token or an OAuth credential is never sent to a remote host in the clear.
  The same rule holds for every address in the OAuth metadata of the server (resource, issuer, authorization, registration and token endpoint) and for the address that is opened in the browser;
  a metadata document is read with at most three redirects, each address held to the rule, and at most 256 KiB, and the answer to a client registration at most 256 KiB;
  an address that breaks the rule ends the sign-in with `MCP_OAUTH_METADATA_FAILED` before anything is sent or opened.
  The loopback address that receives the redirect of the browser answers only a `GET` with the `state` of this sign-in (`405` for another method, `400` for a missing or wrong `state`); such a request is ignored and the sign-in goes on waiting.
  The address belongs to the resident program, which runs the command (see [Client hooks](client-hooks.md#commands-of-ledger-cli-that-this-program-runs)). It opens the browser on Windows; elsewhere open the printed address yourself.
  Valid credentials for the same MCP endpoint are reused across executions; expired tokens are renewed with a refresh token.
  First login, revoked credentials, or authorization that cannot be renewed requires browser consent. Never add credential files to a ledger attachment or repository.
  The `oauth` folder must be private to your account. The home and `.veridger` above it may be owned by the system or the administrators
  and may carry inherited entries (the usual Windows layout). No other ordinary account may be able to add to, delete from, rename in
  or re-permission them, and neither may be a link. When the folder cannot be made private, nothing is stored: the CLI warns on standard error
  and continues with a browser sign-in on every run. A failure is told by cause: unusable server metadata, or a browser sign-in or token request that did not complete.
- **MCP-only transfer.** Clients that have no HTTP path to the server use `artifact_chunk` for each chunk of at most 262144 bytes and `artifact_status`
  to resume, **only where the owner of the server has allowed it**: `artifact_chunk` is off by default (`ledger.attachments.transfer.mcp-chunks`, default
  `false`) and answers `ARTIFACT_MCP_CHUNK_DISABLED` without looking at its arguments and without storing a byte; the message gives the three steps of the CLI
  (`attachments-upload plan`, `artifact_begin` then `attachments-upload send`, `artifact_finish`). The owner sets it to `true` in `local.yaml` (and restarts the
  server) for a client that has no HTTP path to the server. `artifact_download_chunk` is not switched by this setting. To download, they call `artifact_download_chunk` with the `downloadTicket` of `artifact_read`: start at `offsetBytes` 0 and advance by the
  returned `size` until `offsetBytes` plus `size` reaches `totalBytes`. `artifact_download_chunk` is the only tool that returns file content (base64 `data`).
- **Download an original.** Call `artifact_read` with `attachmentId` and `seq` (default `0`). Save its `data` object privately as
  `download.json`. Run `ledger-cli attachments-download --plan=download.json --out=review.txt [--url=<server-url>]` (without `--url` it uses the `transferUrl` of the plan).
  The CLI calls `GET /attachments/download` with the plan's `downloadTicket`, saves the original after verifying size and SHA-256 and prints its local path.
  It leaves no file when the size or the digest differs. Read the necessary parts of the saved file.
  The ticket expires after five minutes and the server checks the author's live grants again before transfer. Request a new ticket after expiry
  or server restart. `--oauth` no longer exists for `attachments-*` and is refused as an unknown option; `mcp-check --oauth` is unchanged.
  `artifact_read` answers the plan and the ticket only, never the file content (no `data`, no `text`, no byte range); the content comes from
  `attachments-download`, or, for a client without an HTTP path, from `artifact_download_chunk` (see MCP-only transfer).
- **Storage.** The database holds only bundle/file metadata and storage copy revisions (`upload_staging`, `attachment`,
  `attachment_file`, `attachment_storage`; no body column, no foreign key). Each file copy is under `ledger.attachments.directory`,
  named by 128 random bits, with no extension and no original name, encrypted with AES-256-GCM in segments (one per chunk, the
  storage key and the position are authenticated), and read only once finished. An attachment is never changed or deleted: the
  application account of the database has `SELECT` and `INSERT` on it only.
- **Keys.** `setup` creates the first 256-bit key file in `ledger.attachments.key-directory` (readable by the service account
  only) and sets `ledger.attachments.active-key-id`. To rotate: `ledger-server-tool attachments-key-create`, set `active-key-id` to the new id,
  restart, then `ledger-server-tool attachments-rekey --from=<old id>` writes the files of the old key again; an old key file is kept while a
  current file or an open upload uses it. The start check names the key id (never the key) when a needed key file is missing.
- **Errors.** `ARTIFACT_CHUNK_CONFLICT`, `CHUNK_HASH_MISMATCH`, `ARTIFACT_BUSY` (send again later), `ARTIFACT_INCOMPLETE`,
  `ARTIFACT_HASH_MISMATCH` (the bytes are kept), `ARTIFACT_CORRUPTED`, `ARTIFACT_LIMIT`, `ARTIFACT_UNSUPPORTED_PURPOSE`,
  `ARTIFACT_EXPIRED`, `ARTIFACT_NOT_FOUND`, `ARTIFACT_OPERATION_CONFLICT`, `ARTIFACT_STORAGE_FULL` (the disk is too full: the owner
  has to free it), `ARTIFACT_MCP_CHUNK_DISABLED` (`artifact_chunk` is off unless the owner allows it: send the files with the CLI), `ARTIFACT_STORAGE_IO_ERROR`, `ARTIFACT_STORAGE_UNSAFE` (the storage path cannot be used for this purpose: a file where the folder belongs, a folder where a file belongs, or it cannot be made owner-only on this file system or for this account), `ARTIFACT_KEY_MISSING` (no usable key: the key file is missing, empty or not 256 bits long; restore it). Every error of these tools
  carries `details.retryable`, `true` only when the same request sent later can succeed (`ARTIFACT_BUSY`, and `ARTIFACT_LIMIT`
  with `details.limit` `staging-budget`); `ARTIFACT_INCOMPLETE` is `false` (send the missing chunk, then finish).
- **Check.** `ledger-server-tool attachments-check` reports the attachments that are missing or damaged (never deleted) and those no
  history row points to (kept), and moves a file that no row names, or that a rekey replaced, to `orphans/` once
  `orphan-grace` has passed; `--purge-orphans` is the only way `orphans/` is emptied, and it never deletes a file whose row exists again (audited). The admin web does not run the
  check; in the history and among the deliverables of a record it shows the text of an attachment escaped, and it offers
  every file as a download through the application.
- **Backup.** Back up the attachment directory with the database, and the key directory separately, on another medium with its
  own access control, never in the same backup; encrypt both. A restore needs both parts. After a restore run
  `ledger-server-tool attachments-check`: it has to report no missing and no damaged attachment. The steps are in
  [back up and restore](operations.md#back-up-and-restore). The check moves a quarantined file back
  when its row exists again.
- **Install.** The installer creates the attachment directory (owned by the service account, closed to every other account), the key
  directory outside the settings and data folders (`/var/lib/<name>.attachment-keys` on Linux, `<home>/attachment-keys` on Windows), and the settings. 1.x evidence stays as the URI and digest it was recorded with: the import
  fetches nothing.

## Standard MCP OAuth 2.1

Remote, cloud, and browser-based MCP clients that cannot run a local client hook can authenticate directly against the built-in OAuth 2.1 Authorization Server and Resource Server of Veridger while local hook clients continue using `ledger.mcp.token` and `_hostAttestation` (`ala5`) side by side.

- **Enabling OAuth 2.1.** OAuth is off until `ledger.mcp.oauth.enabled` is `true` on the MCP server and `ledger.admin.oauth.enabled` is `true` on the admin web. Every `ledger.mcp.oauth.*` and `ledger.admin.oauth.*` setting, with its default and range, is in the [configuration reference](installation.md#configuration); the steps, the proxy rules and the troubleshooting are in [remote MCP clients](remote-mcp-clients.md). An authorization code is valid for a fixed 120 seconds; its lifetime is not a setting.
- **The admin web OAuth screens.** The authorization entry (`/oauth/authorize`) and the consent and completion pages exist only when the admin web sets `ledger.admin.oauth.enabled` to `true` (default `false`). While it is `false` those routes answer `404` and no OAuth page is open to a browser that is not signed in, so turn it on together with `ledger.mcp.oauth.enabled`. The `/oauth` console of the owner is always in the menu: it says whether OAuth is on and how to switch it on, and clients can be registered before it is.
- **Signing key failures.** A failure of the signing keys has codes of its own: `OAUTH_SIGNING_KEY_UNUSABLE` (a key file of `ledger.mcp.oauth.key-directory` lacks a line, holds no Ed25519 key pair or is named for another key), `OAUTH_KEY_STORAGE_UNSAFE` (the directory or a key file is a link, not a directory or a regular file, or cannot be made owner-only) and `OAUTH_KEY_STORAGE_IO_ERROR` (the disk could not be read or written). Keep the key directory out of every backup that holds the database; move an unusable key file out of the directory, and the next start makes a new key when none is left.
- **Discovery and registration.** Unauthenticated `/mcp` requests return `401` with `WWW-Authenticate` pointing to `/.well-known/oauth-protected-resource` (RFC 9728), which names the issuer as the authorization server; the issuer publishes its metadata at `/.well-known/oauth-authorization-server` (RFC 8414) and its signing keys at `/.well-known/jwks.json` (`EdDSA` / `Ed25519`). The owner registers clients in the admin web (`/oauth`) or with `ledger-server-tool` (`oauth-client-add`, `oauth-client-list`, `oauth-grant-list`, `oauth-client-revoke`, `oauth-grant-revoke`, `oauth-key-retire`).
- **Dynamic client registration.** `POST /oauth/register` (RFC 7591) lets anyone who reaches the MCP server register a client, so it is off unless you set `ledger.mcp.oauth.dcr-enabled` to `true`; with it off, the endpoint answers `404` and the authorization server metadata names no `registration_endpoint`. When it is on, each registration is recorded in the owner audit trail (`OAUTH_CLIENT_ADDED` by `dcr:anonymous`), and at most `ledger.mcp.oauth.dcr-max-clients` dynamically registered clients may be live (not revoked) at once; a registration over the limit is answered `503` with `temporarily_unavailable`. The regular OAuth cleanup (`ledger.mcp.oauth.prune-interval`) deletes dynamically registered clients that were registered before the retention cutoff (`ledger.mcp.oauth.prune-retention`) and that have no authorization code or token family left; such a client registers again. Revoking a client also frees its place. Clients that the owner registered are never deleted. A registration still needs the owner's consent before it gets a token, so check the client name and the redirect host on the consent screen.
- **Browser access.** The OAuth endpoints follow the `ledger.mcp.allowed-origins` setting of `/mcp`: a request with an `Origin` header is served only from a listed origin, and only those origins get CORS headers. With no origin listed, no browser page of another origin can call the endpoints. MCP clients that are not browsers send no `Origin` and are not affected.
- **Owner consent, session isolation, and immediate revocation.** `GET /oauth/authorize` validates `client_id`, `redirect_uri` (exact, except that a loopback IP literal may use any port and a manually registered `https://` client may use a trailing single-segment `/*` path pattern), `code_challenge_method` = `S256` (RFC 7636), and `resource` (RFC 8707). Only then does it render a same-origin entry page that leads to the owner-authenticated consent screen (`/oauth/authorize/consent`) and single-use handoff completion (`/oauth/complete`). Plaintext secrets, authorization codes, and refresh tokens are never stored in the database. Each approved connection binds an isolated `oauth:<id>` session author and its Streamable HTTP `mcp-session-id` to that principal; project write and `verify` permissions follow `session_grant` rules identically to hook sessions. An OAuth session sends no `_hostAttestation`: its writes are bound to the author of its access token and that author's grants. Refresh tokens rotate on every `POST /oauth/token` refresh (using an earlier refresh token again, including two refreshes with the same token at the same moment, revokes the entire family), and revoking a token (`POST /oauth/revoke`, RFC 7009), token family, or client rejects both read and write MCP calls with `401` immediately.
- **Protocol rules.** `ledger.mcp.oauth.public-url`, `ledger.mcp.oauth.authorization-url`, and `ledger.admin.oauth.mcp-resource-url` use `https`; plain `http` is accepted for a loopback host only (`localhost`, `127.0.0.0/8`, `[::1]`), so the issuer and every endpoint are served over TLS (RFC 8414). A redirect URI registered on a loopback IP literal (`http://127.0.0.1` or `http://[::1]`) matches an authorization request on any port (RFC 8252); a manually registered `https://` client may also register a trailing single-segment `/*` pattern after a fixed path prefix (matching one path segment without query or fragment, while token exchange keeps exact matching against the concrete authorization URI), and active manually registered clients can be edited in place on `/oauth` without rotating their client ID or secret (`OAUTH_CLIENT_EDITED`). Dynamically registered clients and every other redirect URI, `localhost` included, match exactly. An access token is accepted only with the header the server writes (`alg` `EdDSA`, `typ` `at+jwt`, `kid`). Scopes decide what a token may do: `/mcp` requires `mcp:tools` and answers a token without it with `403` and `WWW-Authenticate: Bearer error="insufficient_scope"`, and a refresh token is issued only when `offline_access` is granted. Authors of the client `oauth` belong to OAuth connections: a host attestation that names one is refused with `AUTHOR_ID_FORMAT`. A listening SSE stream (`GET /mcp`) whose token family is revoked or expired ends when the server next sends on it, at the next notification or keep-alive ping (`ledger.mcp.keep-alive-interval`, every 30 seconds by default). A connection without a refresh token expires with its access token, so its stream ends then too.
- **Signing keys.** The MCP server signs access tokens with one key of `ledger.mcp.oauth.key-directory`; its key id is the name of its file without `.ed25519` and the `kid` in `/.well-known/jwks.json`. To replace the key, remove its file and restart the MCP server: a new key signs, and the old one keeps verifying the tokens it issued. Then retire the old key with `ledger-server-tool oauth-key-retire <key-id>`: it verifies the tokens it issued for 24h or `ledger.mcp.oauth.access-token-ttl`, whichever is longer, then leaves verification and the JWKS, and it never signs again. A startup leaves out the file of every key that no longer signs, and makes a new key when no other file is there. The key that signs cannot be retired.
