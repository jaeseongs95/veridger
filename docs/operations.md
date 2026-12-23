# Operations and incident response

[한국어](operations.ko.md) · [Documentation index](guide.md)

## Install and check the instance

Follow the [installation and configuration reference](installation.md) for the host prerequisites, service accounts, ports, and settings. The [administrator guide](administration.md) covers owner sign-in and permission management.

For containerized deployments using Docker Compose, see [Run Veridger with Docker and Compose](docker.md) for volume backup separation, health checks, upgrades, and rollbacks.

On Linux, these read-only checks use the default instance name and ports. Substitute the names and ports configured for your installation.

```sh
systemctl is-active veridger.service veridger-admin.service
systemctl is-active veridger-updater.path
curl -fsS --max-time 5 http://127.0.0.1:8765/healthz
curl -fsS --max-time 5 http://127.0.0.1:8865/healthz
```

On Windows, check the two WinSW services with `Get-Service veridger,veridger-admin` and query the same health endpoints. Run `ledger-cli mcp-check` with the instance's settings to confirm the MCP tools are reachable. Sign in to the admin console and open a project to check the owner path too.

## Update and migrate

### Pre-deployment gates and ledger ordering

- **Independent pre-deployment approval:** Deploy only releases whose milestone scope has completed independent verification (`VERIFIED` or `MET`, never author self-reported `RESOLVED` or `COMPLETED` alone), with zero open blocking defects across the target release and carried-over blockers, and with all required CI and quality checks passing.
- **Chronological ledger registration:** Before starting any high-risk production deployment, schema migration, or rollback, register the deployment task in the project ledger and transition it to `ACTIVE` before modifying the host. Record execution evidence, installed version, schema state, and `/healthz` checks in chronological order rather than backfilling records after unlogged host changes.

### Update and migration procedure

- For an update within a major version, open **Updates** and stage the verified release. Follow the [automatic PostgreSQL schema update procedure](installation.md#automatic-postgresql-schema-updates) to provision the updater's host configuration and migration credentials.
- When the target release changes the schema, the thin host updater runs `ledger-cli.jar host-update apply`, which stops both services, creates a PostgreSQL dump, applies pending schema versions and application grants, then checks both services. Confirm the updater result, installed version, and both health checks.
- Follow the target release notes for major-version upgrades. A new major version upgrades only from the last release of the previous one (18.x from 17.0.2, schema version `V56`; back up before every upgrade); see the [upgrade path](compatibility.md#upgrade-path). A 1.x installation cannot be upgraded.
- Before a schema version that moves rows into a new shape, `migrate` runs read-only data checks. When a check finds rows that the version would drop or leave pointing at another project, `migrate` stops with `SCHEMA_DATA_CONFLICT` before that version starts and changes nothing. Six schema versions have such checks. `V32` folds the former release versions into milestones (from a 12.x database). `V33` ties milestone links and release criteria to the milestones of their own project. `V36` gives milestones their order and keeps only the milestone ID on a release criterion. `V56` (applied by the `migrate` of 17.x) rebuilds the test plans of the milestones into test cases of the project with links to milestones. `V59` keys the aliases of a test case by their project and requires a kind, a title and a purpose that are more than blanks. `V64` makes the tags of the test cases records of the project, whose names hold 200 characters. An upgrade to this release starts at `V56`, so of these only `V59` and `V64` run on its data; the others run in the releases of the [upgrade path](compatibility.md#upgrade-path).
  From the checks to the end of that version, `migrate` locks the tables they read against writes, so a service that still runs cannot add a row in between; it waits for the version.
- A 12.x database reaches this release through the `migrate` of 14.2.2, which applies `V32` (see the [upgrade path](compatibility.md#upgrade-path)); the next point describes that step.
- A 12.x version ID that another project or another name also uses is no conflict: before `V32`, in the same step, `migrate` gives each such version an ID of its own (derived from its project, old ID and name, so the same data always gets the same ID) and moves its links with it, so that every version name of every project becomes a milestone with its links. The version that keeps the old ID is the one `V32` keeps (the first project, then the first name). Each new ID is written to the log of `migrate` with the project, the name and the old ID.
- A database that still holds unresolved 12.x links from release criteria to versions other than their own milestone is below `V56` (`17.0.2`), so this release refuses it with `UPGRADE_PATH_REFUSED` before changing anything. Resolve those links while stepping through 14.2.2 on the [upgrade path](compatibility.md#upgrade-path); any links kept during that upgrade can be reviewed or restored into the read-only archive from ledger history afterward ([Restore criterion links to other versions](#restore-criterion-links-to-other-versions)).
- After the schema files, `migrate` gives each milestone whose name was carried over in a form that cannot be looked up by name (white space at either end, white space only, or more than 100 characters) a unique name that can be: the name is stripped and shortened, and ` (2)`, ` (3)`, and so on are added when another milestone of the project already has it. `migrate` prints each rename and records it as `MILESTONE_RENAMED` in the owner's audit trail with the milestone ID and the old name. Running `migrate` again renames nothing.
- After that, `migrate` numbers the milestones that have no order yet (an upgrade from 14.x gives every milestone a temporary one). Each project gets 1 to n in the order its milestones were made, as far as the ledger recorded it: the stored answer of the batch write that created a milestone is exact; otherwise the earliest record that linked an item to a milestone, or created a release criterion of it, under its current name is used. Milestones with no such record (made in the admin web and never linked, carried over from older releases, or renamed since their last record) come first, ordered by name with numbers compared by value. `migrate` prints the count for each project. A history row or stored batch answer that cannot be read is damaged: `migrate` stops with `INTEGRITY_VIOLATION` before that project is numbered and passes over no record. Each project is numbered in one transaction; if `migrate` stops part way, the next run numbers the rest, and a run with nothing left changes nothing. If the order is wrong, an agent can move a milestone with `ledger_batch` (`op=milestone`, `move_before_id`, `move_after_id` or `move_to`).
- `V36` creates the release criterion table again, so its grants are lost until `migrate` grants the application account again; the tables that a schema version adds have no grants until then either. Run `migrate` with `--app-account`; a server started before the grants are applied stops at its start check with `SCHEMA_TABLE_NOT_GRANTED`. The start check reads every table that the grants of the application account include.
- If you upgraded a 12.x database to 13.0.0 through 14.0.0, those releases ran `V32` without the data checks. To learn whether that upgrade dropped rows, restore the pre-upgrade backup to an isolated database and run the `ledger-cli migrate` of 14.2.2 against it (this release refuses a 12.x database with `UPGRADE_PATH_REFUSED`). If it stops with `SCHEMA_DATA_CONFLICT` for `V32`, the rows that the checks name were not carried into your ledger; recover what you need from that backup by hand.

### Restore criterion links to other versions

A 12.x ledger could link a release criterion to a version other than its own milestone. Milestones have no place for such a link, so the upgrade to milestones does not carry it: 13.0.0 through 14.0.0 dropped these links without a record, and 14.2.2 stops until the operator decides whether to discard or keep those links, recording each decision in ledger history. From 15.0.0, `ledger-cli criterion-version-links` keeps such links in a read-only archive. The criterion page of the admin web and `ledger_criterion` (`archived_version_links`) show them. An archived link is shown only: the criterion does not count toward the readiness of that milestone, and no rule of that milestone applies to it.

In `18.0.0`, `criterion-version-links` reads **ledger history only**: the history rows written when keeping links during the upgrade to milestones, and 12.x history rows that linked a criterion to a version and were not undone. Because the 12.x admin console changed such links without writing a history row, the second kind can miss links; the command prints a warning when it lists them. The earlier `--source`, `--backup-url`, `--backup-account`, and `--backup-schema` options are removed.

Each link is matched to the milestone its version became: the milestone with the same ID and name, otherwise the milestone with the same name, otherwise the milestone with the same ID (renamed since). A link without a matching milestone is reported as "no matching milestone" and is never restored. A link to the criterion's own milestone was carried by the upgrade and is left alone.

1. List the links from ledger history and check the milestone of each one. Nothing is written.

   ```
   ledger-cli criterion-version-links list
   ```

   `--project=<id>` limits the run to one project.
2. Run the restore as a dry run, then for real. Only the owner account writes the archive, so the restore needs `--owner-account`; its password is typed at a hidden prompt, or read from standard input with `--stdin`, and is never stored.

   ```
   ledger-cli criterion-version-links restore --dry-run
   ledger-cli criterion-version-links restore --owner-account=<ddl-account>
   ```

3. To give up the remaining links instead, run `discard` (optionally with `--dry-run` or `--project=<id>`). It records each link as given up and changes nothing else.

Each restored link gets one row in the archive and one `CRIT_LINK_RESTORED` row in the owner's audit trail; each given-up link gets one `CRIT_LINK_DISCARDED` row. A link that is already restored or given up is left alone, so running the command again writes nothing. A history row whose changes cannot be read is damaged: the command stops with `INTEGRITY_VIOLATION` before anything is written.

To verify, run `list` again: the restored links show "restored already" and the given-up links show "recorded as given up". The criterion page shows the archived links under **Archived links to other versions**.

## Back up and restore

A backup of an instance has two parts that are stored apart. The attachment files are encrypted with the keys in `ledger.attachments.key-directory`, so a copy that holds both the files and their keys can be read by anyone who gets it. Keeping the keys in a separate backup means that one lost or stolen backup does not expose the attachments.

- **Data backup.** Keep a consistent backup of the database, the attachment directory (`ledger.attachments.directory`), and the settings and secrets needed to start the instance, but neither the attachment key directory nor the OAuth signing key folder (`ledger.mcp.oauth.key-directory`). The signing key needs no backup: a start that finds no key in the folder makes a new one, and the public keys in the database keep verifying the tokens already issued, so connections continue. Keep it out of every backup that holds the database. The installer puts the key directory in the settings folder (`<settings folder>/attachment-keys`), so do not copy the settings folder as a whole: from it, back up exactly `application.yaml`, `mcp.yaml`, `admin.yaml`, `local.yaml` and the folders `secrets`, `drivers` and `driver-state`. The folder `update` holds only staged updates and is not needed to start. Use a quiesced instance or a backup method that gives a consistent set. Record the installed release, the schema version and the value of `ledger.attachments.active-key-id` (in `local.yaml` of the settings folder) with the backup. The value is a key id, not a key.
- **Key backup.** Copy the attachment key directory (one 32-byte file per key, named by its key id) to a separate medium with its own access control: a different storage location, different credentials, and only the people who restore keys may read it. Never put the key directory in the same backup set, archive or medium as the database or the attachment files.
- **Encryption.** Encrypt both backups at rest, and keep the secret that decrypts the key backup away from the data backup. Encrypt the disks of the host as well: a copy of a host disk holds the key directory beside the data, and only disk encryption protects it.
- **Key changes.** After `ledger-cli attachments-key-create`, copy the new key file to the key backup before you set `active-key-id` to it. Otherwise, a data backup can hold files that no backed-up key can read. Keep each key file in the key backup while any data backup you keep has files written with that key, also after `attachments-rekey` has written the current files with another key.

A dump that the schema update makes covers the database only; the attachment directory belongs in the data backup and the key directory in the key backup.

To restore, you need both parts:

1. Restore the data backup to an isolated instance with matching binaries and settings, including `local.yaml` with `ledger.attachments.active-key-id`.
2. Restore the key backup from its separate medium into `ledger.attachments.key-directory`, with the same permissions the installer gives that folder (see [installation](installation.md)). It has to hold the active key and every key that a restored attachment uses.
3. Start both services. If a key file is missing, the start stops with `ARTIFACT_KEY_MISSING` and names the key id (never the key); restore that file from the key backup and start again.
4. Run `ledger-cli attachments-check`.

To verify, confirm that both services start and can read the restored records, and that `attachments-check` reports zero missing or damaged attachments. See [attachment storage and checks](mcp.md#attachments).

## Diagnose a failure

| Symptom | What to check |
|---|---|
| Public endpoint returns `502` or `503` | Compare the direct host health endpoints with the public route. If the host is healthy, inspect the reverse proxy or tunnel. If the host fails, inspect the service logs, PostgreSQL availability, and disk space. |
| Update reports `RECOVERY_REQUIRED` | Read the backup path and target version in `.schema-update-in-progress`. Inspect `backup.log` and `migration.log` in the backup directory. Complete the migration or restore the matching database and JARs. Clear the marker only after both services and the schema agree. |
| `migrate` stops with `SCHEMA_DATA_CONFLICT` | The message names the schema version, the checks that found rows, and the row counts; nothing was changed. Back up the database. For `V32` (applied by the `migrate` of 14.2.2), correct the named rows of the 12.x tables: complete or delete versions without a project, ID, or name, keep one description per version name, and delete or correct links and archive flags that point to nothing V32 can carry; for release criteria linked to a version other than their own milestone, follow the 14.2.2 release notes when stepping through that release ([Update and migrate](#update-and-migrate)). For `V33`, decide for each link or release criterion that names a milestone of another project whether to delete it or point it to a milestone of its own project. For `V36`, give each release criterion without a milestone a milestone of its own project or delete it, and give each criterion a code that no other criterion of its milestone has. For `V56` (applied by the `migrate` of 17.0.2), correct the named rows of the test tables before 17.0: give a test case with a blank key a key or delete it, and delete the test cases of a project that does not exist; for a plan head, run, or waiver that names a milestone of another project, and for a plan member, scope member, case state, or waiver that names a test case of another project, delete the row or point it to a milestone or test case of its own project. Unpublished plan revisions (`HELD` or `STAGING`) are no conflict: `V56` discards them. The `migrate` of 17.0.2 logs the number of `HELD` revisions only, so count the `STAGING` rows of `test_plan_rev` yourself before that step if you need to know them. For `V59`, delete each alias that names a test case of another project or point it to a test case of its own project, and give each test case whose kind, title, or purpose is only blanks a real one. For `V64`, shorten each tag of more than 200 characters, in the text of the test cases (`test_case.case_tags`) and in the `TAG` selectors that name it (`test_selector.pattern`) alike. Run `migrate` again. |
| The `migrate` of 17.0.2 or of an earlier release stops at `V52` with `SCHEMA_MIGRATION_FAILED` | Check whether `common_code` holds a custom `RELATION_KIND` code named `issue_rule`. `V52` reserves that name with the check `ck_cc_no_issue_rule`; it has no data check, so such a code makes the version fail and roll back instead of stopping with `SCHEMA_DATA_CONFLICT`. Rename the code inside one database transaction: insert a copy of the existing `issue_rule` row in `common_code` with all columns under a new code, update any matching `project_attr` rows in a single statement changing both `val_code` and `val_key`, update `issue_relation` changing `relation_kind` to the new code, delete the old `issue_rule` row from `common_code`, and commit (append-only `history` keeps the old code value). Run `migrate` again. |
| `migrate` stops with `UPGRADE_PATH_REFUSED` | The database holds ledger data and is below the schema version of the last release of the previous major version (`17.0.2`, `V56`). The message names its schema version and the release. Nothing was changed. Back up the database, install that release and run its `migrate` once, then install this release and run `migrate` again. See the [upgrade path](compatibility.md#upgrade-path). |
| A service or a `ledger-cli` command stops with `DATABASE_VERSION_TOO_OLD` | The PostgreSQL server is older than version 18. The message names its version; the database was not changed. The installer shows only that its step `driver-register` or `setup` failed, so check the server version with `SHOW server_version`. Back up the database, upgrade the server to PostgreSQL 18 or later with `pg_upgrade` or with a dump and a restore, and run the command or start the service again. |
| A service stops at start with `SCHEMA_TABLE_NOT_GRANTED` | The message names a table that a schema version added or created again, which the application account cannot read yet. Run `ledger-cli migrate --app-account=<account>` and start the service again. |
| A service or an owner command stops with `SCHEMA_NOT_USABLE` | The message names the account and the schema. The schema and its history are there, but the account may not use the schema (for example after a restore that did not restore the rights, or after the right was revoked). Run `ledger-cli migrate --app-account=<account>` to grant usage on the schema and the table rights, run `ledger-cli setup` again if first setup had not finished, and start the service again. |
| Service reports `SCHEMA_PENDING` | Check the installed binaries and migration history. Run the documented migration for that release with the schema owner and application grants. Preserve the recorded migration files and checksums. |
| A read, write, or `ledger_whoami` call returns `HOST_ATTESTATION_REQUIRED` | Check the host hook and the session identity using the [agent integration checklist](client-hooks.md#verify-the-connection). |
| A read, write, or `ledger_whoami` call returns `ATTESTATION_SIGNATURE_INVALID` or `ATTESTATION_UNSIGNED` | The host key of the client PC is not registered on this server, was revoked, or was made for another server name, or an older hook sends the plain author. Compare `host-key-list` with the output of the hook command `host-key <server>`, and follow the [agent integration checklist](client-hooks.md#verify-the-connection). |
| A read, write, or `ledger_whoami` call returns `CLIENT_VERSION_UNSUPPORTED` | The client hook on that PC is of another major version than the server; the message names both. Install the client hook of a release of the server's major version on that PC and start a new session. See [compatibility](compatibility.md#client-and-server). |
| `ledger-cli attachments-upload`, `attachments-download` or `mcp-check` stops with `CLIENT_VERSION_UNSUPPORTED` | That `ledger-cli` is of another major version than the server; the message names both (`-` when the server named none). Install the `ledger-cli` of a release of the server's major version (the hook installer installs it), or upgrade the server first. See [compatibility](compatibility.md#client-and-server). |
| The MCP server stops with `OAUTH_SIGNING_KEY_UNUSABLE`, `OAUTH_KEY_STORAGE_UNSAFE` or `OAUTH_KEY_STORAGE_IO_ERROR` | The OAuth signing key folder or a key file cannot be used. Follow the [OAuth troubleshooting table](remote-mcp-clients.md#troubleshooting); move an unusable key file out of the folder: the next start makes a new key when none is left. |
| A remote OAuth client cannot connect, or its calls answer `401` or `403` | Follow the [OAuth troubleshooting table](remote-mcp-clients.md#troubleshooting). |
| Read or write returns `SESSION_NOT_GRANTED` | Check the actual host and session ID, target project, permission (`read` or the required write/review scope), and expiry in **Session grants**. |

For Linux logs and storage, start with `journalctl -u veridger.service -u veridger-admin.service -u veridger-updater.service -n 100` and `df -h /run /opt/veridger`. On Windows, consult the WinSW logs in the instance's `logs` directory. Keep credentials and session IDs out of shared incident notes.
