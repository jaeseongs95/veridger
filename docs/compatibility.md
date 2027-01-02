# Compatibility and support

[한국어](compatibility.ko.md)

This reference states what Veridger keeps compatible between releases, how far an installation can upgrade in one step, and which
clients work with which server. It also states how a part of the contract is retired, which releases get fixes, and on which
platforms the product runs. The rules apply from 15.0.0 on.

## Version numbers

A release is `MAJOR.MINOR.PATCH`.

| Part | Raised when | What it may contain |
|---|---|---|
| Major | the contract changes in a way that an existing user must act on | breaking changes, removals of deprecated parts, a new minimum upgrade path, a new form of the client proof |
| Minor | something is added | new tools, arguments, commands, settings and endpoints or fields of the management API; deprecations; fixes |
| Patch | something is fixed | fixes only; no change of the contract |

The contract is what a user or a client depends on: the MCP tools with their arguments and results, the error codes, the commands
and options of `ledger-cli` and `ledger-server-tool`, the [management API](admin-api.md) with its addresses, fields and status codes, the settings, the
schema that `migrate` leaves, the form of `_hostAttestation` and the transfer protocol of attachments. A breaking change is made only in a major version and is listed in the section "Upgrading & Breaking Changes" of its
release note (see [the release note format](RELEASE_NOTES_FORMAT.md)).

18.2.0, a minor version, removed parts of the contract by decisions of the owner of the product. These are exceptions to the rule above;
the paragraphs below say what went. It removes the release criteria with their
three tools, their two permissions, the entity `criterion` of the other tools and the command `criterion-version-links`. No release
marked them as deprecated before. The milestone itself shows what is left before a release.

18.2.0 also drops limits on how many entries a call may hold, by a decision of the owner. What was accepted before still is. With the
limits of the work rules went the parts that told them: the fields `max_active_rules` and `max_canonical_bytes` of `ledger_rule_drafts`,
the same fields and the ones about exceeded projects in the preview of the management API and of `rules-publish --dry-run`, and the
error codes `RULES_LIMIT`, `GRANT_PRESET_LIMIT` and `TESTS_TOO_MANY_FILES`, which nothing answers any more. The problem
`TOO_MANY_CASES` of a refused test file is gone with the limit it told of, and so is `TOO_MANY_ATTRIBUTES` with the limit of 64
attributes on an element of a JUnit XML file. An empty list where an entry is needed is refused with
the reason that the argument is required, no longer with a range of counts. The numbers that are left bound a size or a form, or
belong to what anybody can reach without signing in (the dynamic registration of OAuth clients). The limit of one staged test
file per project and the limit of 1000 MCP sessions of the server are gone as well, as is any limit on the number of staged test
files of one author and of MCP sessions of one caller. The limit of the open uploads of one author is gone too, with the
`details.limit` value `open-uploads`. The settings `ledger.tests.ingest.staged-per-author`,
`ledger.tests.ingest.staged-per-project`, `ledger.mcp.max-sessions` and `ledger.attachments.max-open-per-owner` are still
accepted, are not read any more and are deprecated.

18.2.0 also replaces the old ways of linking test cases, by a decision of the owner: the link kind `test_case_spec` of `ledger_link`,
`spec_ids` of `ledger_test_case_save` and `op=test_case_save`, the batch operation `op=test_scope` and the view `scope` of `ledger_tests`
with its selectors. One link, `op=test_link`, now links a case to any record that it checks, and the view `links` reads it. `migrate` moves
every existing link of a case to a specification and every selector of a test scope to the new links, so none is lost.

18.2.0 moves the default key folder of the attachments out of the settings folder, by a decision of the owner. The installer and
the host updater move the folder of an existing installation once, and a folder that `local.yaml` names stays where it is
([the key folder moves in 18.2.0](operations.md#the-key-folder-moves-in-1820)).

18.2.0 drops the support of Vitest 2 and 3 by the JavaScript test reporter, by a decision of the owner: both have known
vulnerabilities and no fixed release in their major versions. The reporter supports Vitest 4 and 5, and refuses an older Vitest when it
is asked to write a manifest or a results file ([Vitest](test-adapters.md#vitest)).

18.2.0 changes the Gradle scripts of the Java test adapter, by a decision of the owner: they add no task. The tasks
`veridgerDiscoverTests`, `veridgerDiscover<Task>Cases` and `veridgerJoin<Task>Files` are gone, as are the properties of the Gradle
scripts that named the output files and the JUnit tags; `ledger-cli tests-join` writes the files from what the test tasks leave.
Listing the tests through Gradle now needs JUnit Platform 1.10 or later ([Gradle](test-adapters.md#gradle)).

The test adapters of 18.2.0 write as many case numbers, parts and attempts as a test has. A server of 18.1.1 or earlier refuses a
file with more than 100 case numbers on a test, more than 200 parts of a result or more than 100 attempts, so upgrade the server
before the adapters.

18.3.0, a minor version, makes an exception by a decision of the owner: it refuses more input to keep secrets. The command line and the
installer options of `ledger-cli` and `ledger-server-tool` refuse more JDBC URLs that can hold a password. The user information is read up
to the last `@` of the URL, so also a URL without a password can be refused when the value of a parameter has an `@`; write that `@` as
`%40`. A later minor or patch release may also refuse more where this keeps a secret from showing on a command line, on a screen or in a
record, and states it in the section "Upgrading & Breaking Changes" of its release note.

## Upgrade path

An installation upgrades to a new major version only from the **last release of the previous major version**. 18.x upgrades from
17.0.2, the last release of 17.x (schema version `V56`; every 17.x release left `V56`). Any installation already at
`V56` upgrades directly to 18.x without an extra release mark; an installation on 16.x or earlier (`V55` or lower) steps through
the last release of each major version in between, because each of them refuses a database that is too old for it as well. Within
one major version every release upgrades from every earlier one of that major version.

| Installed release | Install before 18.x, in this order |
|---|---|
| 17.x | nothing |
| 16.x | 16.1.0, 17.0.2 |
| 15.x | 15.0.4, 16.1.0, 17.0.2 |
| 14.x or earlier, except 1.x | 14.2.2, 15.0.4, 16.1.0, 17.0.2 |
| 1.x | cannot be upgraded |

Leave out a release that is already installed. What `migrate` of 18.x does depends on the release that migrated the database last:

| Database last migrated by | 18.x `migrate` |
|---|---|
| no release (a new, empty database) | creates the schema |
| a 17.x release, 17.0.2 the last of them (schema version `V56`) | upgrades it |
| an 18.x release | upgrades it |
| 16.x or an earlier release (schema version `V55` or lower), with ledger data (a project) | refuses, before it changes anything |

`migrate` reads the highest schema version that was applied successfully (table `schema_history`). When it is lower than `V56`,
the run would apply a file of this major version and the database holds ledger data (a project; every record belongs to one),
`migrate` stops with `UPGRADE_PATH_REFUSED` (the command line; the code of the database module is `SCHEMA_UPGRADE_PATH`) before it
changes anything: no table is created and no file is applied. The message names the version of the database, the release to install
first (`17.0.2`) and its schema version (`V56`).

Upgrade step by step:

1. Back up the database and verify that the backup can be restored.
2. If your installation is below `V56` (16.x or earlier), install the releases that the first table lists for it, one after the
   other. Run the `ledger-cli migrate` of each once, and check that both services start and work before you install the next one.
   17.0.2 runs `V56`, which renumbers the test-case primary keys irreversibly (`<PROJECT_CODE>-TC-<NNNNNN>` ->
   `<PROJECT_CODE>-TC-<KIND>-<NNNN>`) and drops the test-plan revision tables, so back up before it as well.
3. Install the 18.x release and run its `migrate --app-account=<account>` (`ledger-server-tool`, or `ledger-cli` in 18.0.0). Its schema versions rebuild a table that the
   application account reads and writes, so the grants of that account are applied again, and a schema version keeps the two
   cases of a test-case alias inside one project: its data checks stop the run before it changes anything when a row would be
   refused, and the message names the check.
   A test manifest that was uploaded to 17.x and not yet applied cannot be applied by 18.x, which reads version 3 of the
   manifest only. Finish each such `ledger_test_sync` before the upgrade, or make the manifest again with the 18.x test client
   adapter and upload it.
4. Update the client hook and `ledger-cli` on every client PC to 18.x and start a new agent session so read, write and attachment
   calls carry 18.x `_hostAttestation` tokens.

A database below `V56` without a project holds nothing that the upgrade could carry wrongly. Its history looks the same as the one
of a new installation that `migrate` is still building (for example while a second `migrate` runs at the same time, or after a first
run that stopped early). It is migrated like a new installation, by the same files in the same order.

The update page of the admin web and the host updater do not cross a major version: the admin web refuses to stage a release of another
major version and sends you to the installer, so every upgrade to a new major version runs the installer and its `migrate`.

A downgrade is not supported. A release refuses a database that a later release migrated (`SCHEMA_APPLIED_FILE_MISSING`); go back by
restoring the backup that you made before the upgrade, together with the jars of the release that made it.

## Client and server

A client works with a server of **the same major version**. Any 18.x client works with any 18.x server; a client of another major version
is refused with an error that names both versions and tells you what to update.

| Client | How its version is checked | When it is of another major version |
|---|---|---|
| Client hook (`ledger-client-hook.jar`) | its signed proof `_hostAttestation` carries the release of the hook, inside the signature | every read, write and attachment call (all 47 attested tools) is refused with `CLIENT_VERSION_UNSUPPORTED`; a proof of an older form is refused the same way |
| `ledger-cli attachments-upload` and `attachments-download` | sends its release in the header `X-Veridger-Client-Version` of each transfer request | the server answers `400` with `code` `CLIENT_VERSION_UNSUPPORTED` and `serverMajor`; `ledger-cli` stops with `CLIENT_VERSION_UNSUPPORTED`. A request without the header is refused the same way |
| `ledger-cli mcp-check` | compares the version that the server announces (`serverInfo.version`) | stops with `CLIENT_VERSION_UNSUPPORTED` |
| `ledger-server-tool` (`migrate`, `setup`, the owner commands) | they are part of the server installation and need the exact schema of their release | the start check refuses a schema of another release; run the `ledger-server-tool.jar` that was installed with the server |
| Remote MCP clients with OAuth | no Veridger version is sent and none is required; calls are authorized by the OAuth access token and project grants (`read` and write scopes) | never refused for their version |

Remote MCP clients are not Veridger software: they speak MCP over OAuth and read the tools of the server when they connect.
Their contract is the list of tools that they fetch, whose descriptions start with the version of the server (`[Veridger <version>]`, for example `[Veridger 18.4.4]`), so a
client always works with the tools of the server it is connected to. A client that has kept the definitions of another version sees a
different version in the descriptions and connects again. They are therefore never refused for a version, and an upgrade of the server
does not lock them out. Direct static-token MCP clients require the client hook for read, write and attachment calls (see [Agent integration](client-hooks.md)), and that hook is checked for the server's major version.

Upgrade order for a new major version: upgrade the server first, then install the client hook and `ledger-cli` of the same major version
on each PC and start a new session.

Within `18.x`, client hook `18.0.0` or later signs the attested read, write and attachment tools of its own release; the hook of `18.2.0` signs all 47 (22 write/session tools including `ledger_test_case_save`, 20 read tools, and 5 attachment tools), and `ledger_review_guidelines`, new in `18.2.0`, needs it: upgrade the hook together with the server; hooks from `17.x` or earlier are refused with `CLIENT_VERSION_UNSUPPORTED`.

## Deprecation

A part of the contract (a tool, a top-level argument, a command or option of `ledger-cli` or `ledger-server-tool`, a setting) is retired in two steps:

1. A minor release **deprecates** it. It keeps working for the rest of that major version, and its replacement is available.
2. The next major version **removes** it.

A deprecated part is marked in every place at once, from one list in the code (`Deprecations`):

| Where | Mark |
|---|---|
| MCP tool and argument descriptions | the description starts, after the version marker, with `DEPRECATED since <release>, removed in <major>.0.0: use <replacement> instead.` |
| `ledger-cli` and `ledger-server-tool` | a warning on standard error each time the command or option is used; the command still runs. For a command that only leaves `ledger-cli`, the warning appears where the jar that replaces it lies in the same folder |
| Settings | a `WARN` line in the log of the service at start, for each deprecated setting that is set |
| Release notes | the section "Deprecated" of the note of the release that deprecated it, and the section "Removed" of the note of the next major version |

18.1.0 deprecates the commands of the server in `ledger-cli.jar`: `ledger-server-tool.jar` has them under the same names, and 19.0.0 removes them from `ledger-cli.jar` ([administrator guide](administration.md#ledger-cli)).

16.0.0 and 16.1.0 deprecate nothing. In 16.1.0, Common codes (`/codes`) is omitted from the admin sidebar navigation while keeping direct URL access (`/codes`), HTTP endpoints, and `ledger-cli` (`codes`, `code-set`) intact.

## Support

Security fixes and bug fixes are made for **the latest minor release** only, as a new patch release of it. An installation on an earlier
minor release gets them by upgrading to the latest release of its major version, which is always possible in one step. The release line
that gets security fixes is listed in [the security policy](../SECURITY.md#supported-versions).

## Supported platforms

| Area | Supported | Notes |
|---|---|---|
| Java | Java 25 | The jars are compiled for Java 25 (Gradle toolchain); the build needs JDK 25, the server host and every client PC need a Java 25 runtime. |
| Browser (admin web) | Chrome 111, Safari 16.4 or Firefox 128, or later | JavaScript is required. |
| Node.js (build only) | 24 (LTS) or later, with npm | It bundles the pages of the admin web; a host that runs the jars does not need it. |
| Database | PostgreSQL 18 or later, so far | The product runs on PostgreSQL only as yet: other products are planned for 19.0.0, and until then another product is refused, as is a PostgreSQL before 18 (`DATABASE_VERSION_TOO_OLD`). All CI suites, schema migrations (using standard `BIGINT` and `TIMESTAMP` types), and host-updater automatic schema updates are verified on PostgreSQL 18. |
| Server OS | Linux with systemd, Windows (services through WinSW) | The CI runs the tests on Ubuntu and Windows. macOS is not supported as a server. Linux needs glibc: on a musl distribution such as Alpine, Java does not offer the folder access that the product uses for its files. |
| Client PC | Linux, macOS and Windows | The client hook and `ledger-cli` run on the client PC with Java 25; the hook installers cover the three systems (a systemd user service, a launchd agent, a Scheduled Task). Linux needs glibc here too. |

See [Installation and configuration](installation.md#installation) for the steps on each platform.

> **Note on MVCC `READ COMMITTED` work-rule enforcement:** `ledger_rules_ack` and write-path work-rule gates read the project's effective rule head without row locks. Enforcement provides project-level serializability while allowing concurrent publication on disjoint projects; a write operation that races the publication of a revision on the same project can commit against the prior revision under MVCC `READ COMMITTED`.
