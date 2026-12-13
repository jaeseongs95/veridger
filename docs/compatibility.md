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

An installation upgrades to a new major version only from the **last release of the previous major version**. 15.x upgrades from
14.2.2, the last release of 14.x: **run the `migrate` of 14.2.2 once before the upgrade**, also when the schema is already current
(an installation on 14.2.0 or 14.2.1 has the same schema version, but not the mark that only a completed `migrate` of 14.2.2
leaves). Within one major version every release upgrades from every earlier one of that major version.

| Database last migrated by | 15.x `migrate` |
|---|---|
| no release (a new, empty database) | creates the schema |
| 14.2.2 (schema version `V35` and the mark of its `migrate`) | upgrades it |
| a 15.x release | upgrades it |
| 14.2.0 or 14.2.1, or a `migrate` of 14.2.2 that did not complete (schema version `V35` without the mark), with ledger data (a project) | refuses, before it changes anything |
| a release before 14.2 (schema version `V34` or lower), with ledger data (a project) | refuses, before it changes anything |

`migrate` reads the highest schema version that was applied successfully (table `schema_history`). When it is lower than the schema
version of the last release of the previous major version, or equal to it without the mark of that release, the run would apply a file
of this major version and the database holds ledger data (a project; every record belongs to one), `migrate` stops with
`UPGRADE_PATH_REFUSED` (`ledger-cli`; the code of the database module is `SCHEMA_UPGRADE_PATH`) before it changes anything: no table is
created and no file is applied. The message names the version of the database, the release to install first and its schema version.

Upgrade step by step:

1. Back up the database.
2. Install 14.2.2 and run its `ledger-cli migrate` once (the installer of 14.2.2 does that); on an installation that is already on
   14.2.2, run it once more if you are not sure that it completed.
3. Check that both services start and work.
4. Install the 15.x release and run its `ledger-cli migrate`.

14.2.0, 14.2.1 and 14.2.2 all leave schema version `V35`, so the schema version alone cannot tell them apart. A `migrate` (or `setup`)
of 14.2.2 that completes, also one that applies nothing, adds one row to `schema_history`: version `V35`, the script
`release-line:14.2.2`, the digest of the `V35` file and the outcome `SUCCEEDED`. It is the mark that 15.x looks for; it adds no schema
version, and every release still reads `V35` as applied. Only the DDL account can write the table, so the services cannot add or remove
the mark, and 15.x only reads it.

A database below `V35`, or at `V35` without the mark, without a project holds nothing that the upgrade could carry wrongly, and its history looks the same as the one
of a new installation that `migrate` is still building (for example while a second `migrate` runs at the same time, or after a first
run that stopped early). It is migrated like a new installation, by the same files in the same order.

The update page of the admin web and the host updater do not cross a major version: the admin web refuses to stage a release of another
major version and sends you to the installer, so every upgrade to a new major version runs the installer and its `migrate`.

A downgrade is not supported. A release refuses a database that a later release migrated (`SCHEMA_APPLIED_FILE_MISSING`); go back by
restoring the backup that you made before the upgrade, together with the jars of the release that made it.

## Client and server

A client works with a server of **the same major version**. Any 15.x client works with any 15.x server; a client of another major version
is refused with an error that names both versions and tells you what to update.

| Client | How its version is checked | When it is of another major version |
|---|---|---|
| Client hook (`ledger-client-hook.jar`) | its signed proof `_hostAttestation` carries the release of the hook, inside the signature | every write is refused with `CLIENT_VERSION_UNSUPPORTED`; a proof of an older form (hooks before 15.0.0) is refused the same way |
| `ledger-cli attachments-upload` and `attachments-download` | sends its release in the header `X-Veridger-Client-Version` of each transfer request | the server answers `400` with `code` `CLIENT_VERSION_UNSUPPORTED` and `serverMajor`; `ledger-cli` stops with `CLIENT_VERSION_UNSUPPORTED`. A request without the header (a `ledger-cli` before 15.0.0) is refused the same way |
| `ledger-cli mcp-check` | compares the version that the server announces (`serverInfo.version`) | stops with `CLIENT_VERSION_UNSUPPORTED` |
| `ledger-cli` commands on the database (`migrate`, `setup`, the owner commands) | they are part of the server installation and need the exact schema of their release | the start check refuses a schema of another release; run the `ledger-cli` that was installed with the server |
| Remote MCP clients with OAuth, and any MCP client that only reads | no Veridger version is sent and none is required | never refused for their version |

Remote MCP clients and plain MCP clients are not Veridger software: they speak MCP and read the tools of the server when they connect.
Their contract is the list of tools that they fetch, whose descriptions start with the version of the server (`[Veridger <version>]`, for example `[Veridger 15.0.4]`), so a
client always works with the tools of the server it is connected to. A client that has kept the definitions of another version sees a
different version in the descriptions and connects again. They are therefore never refused for a version, and an upgrade of the server
does not lock them out. A write still needs a client hook (see [Agent integration](client-hooks.md)), and that hook is checked.

Upgrade order for a new major version: upgrade the server first, then install the client hook and `ledger-cli` of the same major version
on each PC and start a new session.

Within `15.x`, using work-rule write tools or working in a project with `rules_enforce` set to `ACK` or `CHECK` requires client hook `15.4.0` or later (earlier `15.x` hooks do not sign the new work-rule write tools and are refused with `CLIENT_VERSION_UNSUPPORTED`).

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

15.0.0 deprecates nothing.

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
