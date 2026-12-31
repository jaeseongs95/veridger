# Ledger concepts

[한국어](concepts.ko.md) · [Guide index](guide.md)

## Concepts

- **Author identity is signed by the host hook, not claimed by the model.** Every MCP request authenticates over HTTP with the
  configured `Bearer` token `ledger.mcp.token`. Every read, write, attachment (except ticket-authorized `artifact_download_chunk`), and `ledger_whoami` call carries the reserved key `_hostAttestation`,
  a token that the client host hook signs with the host key of its PC and that models must omit. The token names the author
  `<vendor>:<session-id>` and is bound to the tool, the `operationKey` and the arguments of the call. For example, the author is `claude:1f2e3d4c`
  or `codex:9a8b7c6d`; the owner of the ledger is `user:owner`. A tool has no `author_id` argument. The server accepts a signature
  only from a host key that the owner registered with `host-key-register`; a plain `<vendor>:<session-id>` is refused (`ATTESTATION_UNSIGNED`).
  A remote client that cannot run the hook connects through OAuth instead, when the operator turns it on: the owner approves the
  connection in the admin web and names its author `oauth:<name>`, the access token proves that author on every request, and the
  client sends no `_hostAttestation`. Its reads and writes are bound to that author and its grants like any other session; a host attestation
  cannot name an `oauth:` author. See [remote MCP clients](remote-mcp-clients.md).
- **Reads and writes need a live grant.** The owner grants an author a scope on a project with `ledger-server-tool grant` (or on the grants page of
  the admin web). Reading a project and its records requires the `read` scope on that project; only `ledger_whoami` is callable without a project grant, and write or review scopes do not grant read access on their own. Broad read queries omit unauthorized projects, direct lookups hide unauthorized IDs as `NOT_FOUND` or `not_found`, and cross-project links to unauthorized projects are omitted. Creation and editing are separate scopes, for example `issue_create` and `issue_update`. Specifications, tasks,
  deliverables and milestones have corresponding scopes. Author-side state changes and relationships require
  the owning record's update scope. Independent review requires `verify`, and a session that holds it and `read` on one project reads the [review guidelines](mcp.md#review-guidelines) of the owner with `ledger_review_guidelines`. Moves, links and issue merges across projects require
  the matching grant on both projects. A milestone belongs to one project: moving a specification or task to another project
  removes its links to the milestones of the project it leaves and records one `UNLINK` history entry for each of those milestones.
  The product offers three presets of permissions, for viewing, for doing the work and for reviewing it. A preset only fills in the
  choice: a grant stores the single permissions, and the admin web names the preset when a session holds exactly those.
- **Completion and verification are separate across all entities.** Authors record deliverables (`ledger_record_deliverable`) on an
  `issue`, `spec` or `task` and report completion (`RESOLVED` on an `issue`, `COMPLETED` on a `spec` or `task`). An author
  marks that the work on an `issue` has started with `ACTIVE`, which is entered from `OPEN` only: it still counts as open,
  and a reviewer returns work to `OPEN`. The session that started the work of an issue took part in it. `VERIFIED`
  is set only through the reviewer tools `ledger_review` and `ledger_review_correct`, which need the scope
  `verify`. Every new deliverable and review decision requires the `attachment_id` of a server-archived file bundle. Upload the files and
  seal them with `artifact_finish` before recording. An issue requires at least one deliverable and an independent reviewer. A session that
  only registered the issue can review another session's resolution. A session that took part in the resolution or its evidence, that is one
  that owned or edited the issue, started the work (moved it to `ACTIVE`), reported it resolved, recorded a case, or recorded or changed a deliverable, cannot (the work on an
  issue that was merged into it counts too). A
  specification or task is verified only by a session that did not create or edit it, never owned it, never recorded a deliverable on it and
  never reported it completed (otherwise `SAME_SESSION`); moving it to `ACTIVE` alone does not count. The owner in the admin web can judge it. A deliverable
  reports completion only with `mark_done=true`, which also needs the update scope of the record; only then does the session that
  recorded it become the owner of the record. Verification and rework follow-ups route to `owner_actor_id` rather than `created_by`. Check metadata
  (`check_ref`, `check_result`) is optional and vendor-neutral. A `VERIFIED` entity takes no `ledger_record_deliverable` and no edit
  (`VERIFIED_ENTITY`): a reviewer reopens it first with `ledger_review`. A reviewer who returned reported work for rework may undo
  the return with `ledger_review` as long as no one but a reviewer has changed the record since (no edit, transition, correction,
  deliverable or observation): the record goes back to `RESOLVED` or `COMPLETED`, or straight to `VERIFIED`, under the same independent
  session and evidence rules, without the worker reporting again. After any other change the worker reports again, and `OPEN` or
  `ACTIVE` never reaches `VERIFIED` otherwise.
- **A completion needs a passing verification record.** A verification record (`ledger_record_verification`) says how the work
  was checked: the method, numbered check items, the result, the environment and evidence. It fits any field (code, a manuscript, a
  video) and is never edited; a mistaken one is retracted with `ledger_correct`. In a project that requires records (on by default,
  existing projects included), an issue reaches `RESOLVED` and a task `COMPLETED` only when its latest standing record passed and is
  newer than the last rework return; otherwise the completion is refused with `VERIFICATION_REQUIRED`. After a failed record is
  retracted, the work has to pass again. Only the owner can
  complete without one, in the admin web and with a reason, which is kept for the reviewer. A record is the worker's own check and does not replace the
  independent review. See [verification records](mcp.md#verification-records).
- **Decisions are architecture decision records.** A record (`ledger_adr_save`, id `<CODE>-ADR-0001`) keeps one decision of a
  project: its context, the decision, the alternatives and the consequences. It starts `PROPOSED`; once it is `ACCEPTED` or
  `REJECTED` its title and text never change, and a decision in force is replaced by accepting a new record that supersedes it, so
  the chain of decisions stays readable. Records link to issues, specifications, tasks and milestones of their project and never move
  to another project. Proposing needs `adr_create`; deciding, superseding, linking and correcting a row of their history need
  `adr_update`, and the owner may also decide in the admin console. A record is not a verification record: one says what was decided,
  the other how work was checked. See [architecture decision records](mcp.md#architecture-decision-records).
- **Project work rules are immutable revisions.** Project-local, shared, and all-project rule sets share the code namespace with project codes. Publishing creates an immutable numbered revision (`rules_rev`) with canonical SHA-256 digests (`rules_sha256`), delivered through `ledger_rules`. Each project sets `rules_enforce` to `NONE`, `ACK`, or `CHECK`. Under `ACK`, author writes require `ledger_rules_ack` on the current revision, else `RULES_NOT_ACKNOWLEDGED`. Under `CHECK` (coupled to `verification_required`), completion also requires passing verification check items for applicable `BEFORE_COMPLETE` rules, else `RULES_UNCHECKED`; only the owner can complete without them, in the admin web and with a reason. Enforcement reads the project rule head without row locks under MVCC `READ COMMITTED`. Concurrent writes racing a publication on the same project can therefore commit against the prior revision, while publications on disjoint projects do not block each other. Agents with `rule_propose` submit proposals only; the owner puts one into effect with one approval. A session granted `rule_publish` can review proposals and publish only the project's own rule set through `ledger_reviewer`. Self-approval checks (`SAME_SESSION`) apply per session: two separate sessions of one person are not blocked. Owner-authored or owner-edited drafts can be published by a delegated session, while owner-only overrides remain owner-only. Revoking `rule_publish` keeps prior immutable revisions intact. See [work rules](mcp.md#work-rules).
- **Of two changes at the same time, the one that locks first succeeds.** The database decides which one that is, not the order in
  which the requests were sent. The other request waits for the first to end and is then decided by what the first one left: it
  succeeds when it is still possible, and otherwise it is refused with an error code that names the reason and leaves nothing of
  itself behind. Whether to try again is up to the caller. The same request sent again with the same `operationKey` is not a second
  change: it gets the first answer.
- **History is append-only.** Every write adds a history row: when, author, channel, operation, state change and reason. The
  application has no path that updates or deletes a history row, and the grant template of the database module (`migrate` applies it to
  the application account) gives that account no `UPDATE` or `DELETE` on it. A mistake is marked with a `CORRECT` row. An operation
  that changes an existing row also stores the full row as it was before the change (`before_data`, returned by `ledger_history` with
  `include_before`). One exception: a `ledger_record_deliverable` that changes nothing of the target entity except its `updated_at` and
  version (the owner and the status stay) writes no extra history row of the target entity and so stores no `before_data` of it; the
  deliverable row is its history.
- **Retries are safe.** Every write tool takes a required `operationKey` (1 to 128 characters, for example a UUID). Repeating the same
  request with the same key returns the stored result and writes nothing twice. The keys belong to the author (as the keys of
  `artifact_begin` do): another author may use the same key for an operation of its own. A key of the author that is already bound to
  another operation, payload or channel is refused with `OPERATION_CONFLICT`. The server never makes a key up: a missing or empty
  key is refused with `VALIDATION_FAILED` (path `operationKey`). `ledger_batch` takes one key for the whole batch and the batch is
  one request: the same key with the same operations returns the stored results, the same key with other operations (one added,
  removed, changed or moved) or under another tool is `OPERATION_CONFLICT`. `artifact_chunk` and
  `artifact_finish` take no `operationKey`: an upload starts with the `operationKey` of `artifact_begin`, a chunk is idempotent by its
  `uploadId`, `sequence` and `chunkSha256`, and finish by its `attachmentId`.
- **Optimistic locking.** Edits and transitions carry `expected_version`; a stale version is `VERSION_CONFLICT`. The same holds for a
  deliverable that amends a recorded one or completes its target (`mark_done=true`), which carries the version of the target, and for a
  milestone whose name, description, order or status changes. A deliverable that is only added, and links, need no version.
  The forms of the admin web send what their page showed: the version of the row, or a fingerprint of the shown values where the page
  has no version. When the values changed after the page was read, the form is refused (`VERSION_CONFLICT` or `CHANGED_SINCE_READ`)
  and nothing is saved.
- **Projects and ids.** An issue belongs to a project and gets the id `<CODE>-I-0001`, `<CODE>-I-0002`, and so on (imported 1.x rows
  keep `<CODE>-D-0001`). A specification without an id gets `<CODE>-S-0001`, and a task without an id gets `<CODE>-T-0001`. An id that
  a caller chooses for a specification or task is 1 to 120 characters without whitespace, in any case and with any
  characters (`:`, `/`, `#`, `.`, `_`, `-` and so on); an id that equals an existing one when the case is ignored is refused
  (`DUPLICATE_KEY`), and an id is always compared exactly. When the record that has the id is in another project that the session
  may not read, the refusal is instead that of an id of another project's numbered form (`ID_PREFIX_MISMATCH`), which names no
  record. When another request takes the id while a create runs, the create is refused with `CONCURRENT_MODIFICATION`; send it
  again. An issue id that a caller chooses, and a spec or task id in the numbered form
  `<CODE>-S-0001` or `<CODE>-T-0001`, must have a number that is not above the next number of the project: a free number below it is
  accepted, and a number above it is refused with `ID_NUMBER_AHEAD` (`ID_COUNTER_CHANGED` tells you to send the request again if
  another request took the number meanwhile). Numbered ids use at least 4 digits with no leading extra zeros: `<CODE>-I-00002` and
  number 0 are refused (`VALIDATION_FAILED` at `id`).
- **One issue, one root cause, many observed cases.** Each observation of an issue (symptom, log, field note, report) is a case under it
  (`ledger_record_case`). A merged issue (`MERGED`, `merged_into`) keeps its cases; `ledger_issue` shows them under the issue it was
  merged into, and a `MERGED` issue takes no new cases.
- **Common codes.** Issue category, issue severity, deliverable kind and relation kind are the four groups `ISSUE_CATEGORY`,
  `ISSUE_SEVERITY`, `DELIVERABLE_KIND` and `RELATION_KIND`, with Korean and English names. The active values are part of the tool
  definitions. A retired code stays on existing rows and is refused when newly assigned. A severity is required on every issue. Only a
  write operation that stores a common code checks it; a transition does not, so an imported issue that still holds the retired `UNRATED` can be
  progressed and verified, and is rated by an edit (`ledger_issue_save`). A relation kind has a direction, which is part of its code:
  `caused_by` and `blocks` are directed (`GIVEN`), keep `a` and `b` in the order the caller gave them, and so (a, b) and (b, a) are two
  relations; `same_site`, `same_family`, `same_work_unit`, `same_fix_unit` and `regression_of` have no direction (`CANONICAL`) and are
  one relation in either order (`ledger_codes` shows the direction, and `code-set` sets it).
- **Creation provenance is immutable.** New rows receive `created_by` automatically; edits and reviewer transitions keep it.
- **Time is UTC.** Timestamps are stored and transmitted in UTC (ISO-8601 with `Z`); the server converts no time zone. The JVM and
  the database session must run in UTC, and a server that finds otherwise does not start (`ledger.schema.require-utc`). Each program
  sets the default time zone of its own JVM to UTC when it starts. A command given as in this README therefore needs no
  `-Duser.timezone=UTC`, whatever time zone the host has; the service definitions of the installers pass the option as well.
- **PostgreSQL 18 or later, in plain SQL.** The ledger runs on PostgreSQL only as yet; other products are planned for 19.0.0. A connection to another product
  (`DATABASE_PRODUCT_UNSUPPORTED`) or to an earlier version (`DATABASE_VERSION_TOO_OLD`) is refused before anything is
  created or changed. The product does not bundle a JDBC driver: you obtain the
  JDBC driver of the database and register it with `driver-register`.
  The SQL is ANSI SQL through the JDBC standard wherever the standard has a form for it, and the schema files use no DBMS-specific
  programming: they have no triggers, procedures, views, sequences, identity columns or boolean columns, and the application
  services enforce the rules instead. The few statements that ANSI SQL has no safe form for are kept in one class, `SqlBuilder`:
  among them the write lock of a table and the insert of a row whose key another row may already hold.
  The database must use UTF-8 and compare text case- and accent-sensitively; `migrate` and the startup check refuse a database whose text columns compare identifiers without telling case or accents apart (`DATABASE_COLLATION_INSENSITIVE`).
  `migrate` proves the encoding before it changes anything: it sends a text of three characters (two Korean letters and an emoji) through a query and
  refuses to go on when the database gives back another length or another text; it does not read the list of character sets of the database.

A direct MCP caller is authenticated on HTTP by the configured `Bearer` token `ledger.mcp.token`, paired with the host-signed `_hostAttestation`, or, with OAuth turned on, by an OAuth access token that names its `oauth:` author and needs no `_hostAttestation`.
