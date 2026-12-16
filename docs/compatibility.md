# Compatibility and support

[한국어](compatibility.ko.md)

This reference states what Veridger keeps compatible between releases, how far an installation can upgrade in one step, which
clients work with which server, how a part of the contract is retired, which releases get fixes, and on which platforms the product
runs. The rules apply from 15.0.0 on.

## Version numbers

A release is `MAJOR.MINOR.PATCH`.

| Part | Raised when | What it may contain |
|---|---|---|
| Major | the contract changes in a way that an existing user must act on | breaking changes, removals of deprecated parts, a new minimum upgrade path, a new form of the client proof |
| Minor | something is added | new tools, arguments, commands and settings; deprecations; fixes |
| Patch | something is fixed | fixes only; no change of the contract |

The contract is what a user or a client depends on: the MCP tools with their arguments and results, the error codes, the commands
and options of `ledger-cli`, the settings, the schema that `migrate` leaves, the form of `_hostAttestation` and the transfer protocol
of attachments. A breaking change is made only in a major version and is listed in the section `Upgrading & Breaking Changes` of its
release note (see [the release note format](RELEASE_NOTES_FORMAT.md)).

## Upgrade path

An installation upgrades to a new major version only from the **last release of the previous major version**. 16.x upgrades from
15.0.4, the last release of 15.x (schema version `V41`, which 15.0.2, 15.0.3 and 15.0.4 share). Any installation already at
`V41` upgrades directly to 16.x without an extra release mark; an installation on 15.0.1 or earlier (`V40` or lower) must first
install 15.0.4 and run its `migrate` once. Within one major version every release upgrades from every earlier one of that major
version.

| Database last migrated by | 16.x `migrate` |
|---|---|
| no release (a new, empty database) | creates the schema |
| 15.0.2, 15.0.3 or 15.0.4 (schema version `V41`) | upgrades it (and backfills `read` once for existing live project grants) |
| a 16.x release | upgrades it |
| 15.0.1 or an earlier release (schema version `V40` or lower), with ledger data (a project) | refuses, before it changes anything |

`migrate` reads the highest schema version that was applied successfully (table `schema_history`). When it is lower than `V41`,
the run would apply a file of this major version and the database holds ledger data (a project; every record belongs to one),
`migrate` stops with `UPGRADE_PATH_REFUSED` (`ledger-cli`; the code of the database module is `SCHEMA_UPGRADE_PATH`) before it
changes anything: no table is created and no file is applied. The message names the version of the database, the release to install
first (`15.0.4`) and its schema version (`V41`).

Upgrade step by step:

1. Back up the database.
2. If your installation is below `V41` (15.0.1 or earlier), install 15.0.4 and run its `ledger-cli migrate` once (installations on
   14.x or earlier step through 14.2.2 first, then 15.0.4). Check that both services start and work.
3. Install the 16.x release and run its `ledger-cli migrate`. The `V53` migration performs a one-time backfill of the `read` scope
   for every `(author_id, project_id)` pair that currently holds an active grant on a project, preserving existing read access while
   leaving sessions with zero grants limited to `ledger_whoami`. Starting with `16.1.0`, the additive `V54` migration adds the
   `grant_preset` and `grant_preset_scope` tables for owner-defined reusable session permission presets, and the additive `V55`
   migration adds the `default_project` singleton table for the owner-selected default project in the admin console; existing
   installations on `16.0.0` (`V53`) upgrade directly without data loss.
4. Update the client hook and `ledger-cli` on every client PC to 16.x and start a new agent session so read, write and attachment
   calls carry 16.x `_hostAttestation` tokens.

A database below `V41` without a project holds nothing that the upgrade could carry wrongly, and its history looks the same as the one
of a new installation that `migrate` is still building (for example while a second `migrate` runs at the same time, or after a first
run that stopped early). It is migrated like a new installation, by the same files in the same order.

The update page of the admin web and the host updater do not cross a major version: the admin web refuses to stage a release of another
major version and sends you to the installer, so every upgrade to a new major version runs the installer and its `migrate`.

A downgrade is not supported. A release refuses a database that a later release migrated (`SCHEMA_APPLIED_FILE_MISSING`); go back by
restoring the backup that you made before the upgrade, together with the jars of the release that made it.

## Client and server

A client works with a server of **the same major version**. Any 16.x client works with any 16.x server; a client of another major version
is refused with an error that names both versions and tells you what to update.

| Client | How its version is checked | When it is of another major version |
|---|---|---|
| Client hook (`ledger-client-hook.jar`) | its signed proof `_hostAttestation` carries the release of the hook, inside the signature | every read, write and attachment call (all 48 attested tools) is refused with `CLIENT_VERSION_UNSUPPORTED`; a proof of an older form is refused the same way |
| `ledger-cli attachments-upload` and `attachments-download` | sends its release in the header `X-Veridger-Client-Version` of each transfer request | the server answers `400` with `code` `CLIENT_VERSION_UNSUPPORTED` and `serverMajor`; `ledger-cli` stops with `CLIENT_VERSION_UNSUPPORTED`. A request without the header is refused the same way |
| `ledger-cli mcp-check` | compares the version that the server announces (`serverInfo.version`) | stops with `CLIENT_VERSION_UNSUPPORTED` |
| `ledger-cli` commands on the database (`migrate`, `setup`, the owner commands) | they are part of the server installation and need the exact schema of their release | the start check refuses a schema of another release; run the `ledger-cli` that was installed with the server |
| Remote MCP clients with OAuth | no Veridger version is sent and none is required; calls are authorized by the OAuth access token and project grants (`read` and write scopes) | never refused for their version |

Remote MCP clients are not Veridger software: they speak MCP over OAuth and read the tools of the server when they connect.
Their contract is the list of tools that they fetch, whose descriptions start with the version of the server (`[Veridger <version>]`, for example `[Veridger 16.0.0]`), so a
client always works with the tools of the server it is connected to. A client that has kept the definitions of another version sees a
different version in the descriptions and connects again. They are therefore never refused for a version, and an upgrade of the server
does not lock them out. Direct static-token MCP clients require the client hook for read, write and attachment calls (see [Agent integration](client-hooks.md)), and that hook is checked for the server's major version.

Upgrade order for a new major version: upgrade the server first, then install the client hook and `ledger-cli` of the same major version
on each PC and start a new session.

Within `16.x`, client hook `16.0.0` or later signs all 48 attested read, write and attachment tools (including work-rule tools and projects with `rules_enforce` set to `ACK` or `CHECK`); hooks from `15.x` or earlier are refused with `CLIENT_VERSION_UNSUPPORTED`.

## Deprecation

A part of the contract (a tool, a top-level argument, a command or option of `ledger-cli`, a setting) is retired in two steps:

1. A minor release **deprecates** it. It keeps working for the rest of that major version, and its replacement is available.
2. The next major version **removes** it.

A deprecated part is marked in every place at once, from one list in the code (`Deprecations`):

| Where | Mark |
|---|---|
| MCP tool and argument descriptions | the description starts, after the version marker, with `DEPRECATED since <release>, removed in <major>.0.0: use <replacement> instead.` |
| `ledger-cli` | a warning on standard error each time the command or option is used; the command still runs |
| Settings | a `WARN` line in the log of the service at start, for each deprecated setting that is set |
| Release notes | the section `Deprecated` of the note of the release that deprecated it, and the section `Removed` of the note of the next major version |

16.0.0 and 16.1.0 deprecate nothing. In 16.1.0, Common codes (`/codes`) is omitted from the admin sidebar navigation while keeping direct URL access (`/codes`), HTTP endpoints, and `ledger-cli` (`codes`, `code-set`) intact.

## Support

Security fixes and bug fixes are made for **the latest minor release** only, as a new patch release of it. An installation on an earlier
minor release gets them by upgrading to the latest release of its major version, which is always possible in one step. The release line
that gets security fixes is listed in [the security policy](../SECURITY.md#supported-versions).

## Supported platforms

| Area | Supported | Notes |
|---|---|---|
| Java | Java 25 | The jars are compiled for Java 25 (Gradle toolchain); the build needs JDK 25, the server host and every client PC need a Java 25 runtime. |
| Database | PostgreSQL 18 or later | The tests and the CI run on PostgreSQL 18. The product uses ANSI SQL and the JDBC driver that you register, so another DBMS may work, but only PostgreSQL is tested; the automatic schema update of the host updater needs PostgreSQL. |
| Server OS | Linux with systemd, Windows (services through WinSW) | The CI runs the tests on Ubuntu and Windows. macOS is not supported as a server. |
| Client PC | Linux, macOS and Windows | The client hook and `ledger-cli` run on the client PC with Java 25; the hook installers cover the three systems (a systemd user service, a launchd agent, a Scheduled Task). |

See [Installation and configuration](installation.md#installation) for the steps on each platform.

> **Note on `VARCHAR(4096)` columns (Oracle and Db2):** Schemas that widen `oauth_auth_code.client_state` to `VARCHAR(4096)` require `MAX_STRING_SIZE=EXTENDED` on Oracle Database (default standard limit is 4000 bytes) and a tablespace with at least an `8K` page size on IBM Db2.

> **Note on MVCC `READ COMMITTED` work-rule enforcement:** `ledger_rules_ack` and write-path work-rule gates read the project's effective rule head without row locks. Enforcement provides project-level serializability while allowing concurrent publishes on disjoint projects; a write that races a publish on the same project can commit against the prior revision under MVCC `READ COMMITTED`.
