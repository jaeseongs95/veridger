# Operations and incident response

[한국어](operations.ko.md) · [Documentation index](guide.md)

## Install and check the instance

Follow the [installation and configuration reference](installation.md) for the host prerequisites, service accounts, ports, and settings. The [administrator guide](administration.md) covers owner sign-in and permission management.

On Linux, these read-only checks use the default instance name and ports. Substitute the names and ports configured for your installation.

```sh
systemctl is-active veridger.service veridger-admin.service
systemctl is-active veridger-updater.path
curl -fsS --max-time 5 http://127.0.0.1:8765/healthz
curl -fsS --max-time 5 http://127.0.0.1:8865/healthz
```

On Windows, check the two WinSW services with `Get-Service veridger,veridger-admin` and query the same health endpoints. Run `ledger-cli mcp-check` with the instance's settings to confirm the MCP tools are reachable. Sign in to the admin console and open a project to check the owner path too.

## Update and migrate

- For an update within a major version, open **Updates** and stage the verified release. Follow the [automatic PostgreSQL schema update procedure](installation.md#automatic-postgresql-schema-updates) to provision the updater's host configuration and migration credentials.
- When the target release changes the schema, the host updater stops both services, creates a PostgreSQL dump, applies pending schema versions and application grants, then checks both services. Confirm the updater result, installed version, and both health checks.
- Follow the target release notes for major-version upgrades. Use the [1.x migration guide](migration.md) for a ledger imported from 1.x.
- 15.x upgrades only a database that the 14.2.2 release has migrated. Before you upgrade to 15.x, install 14.2.2 and run its `ledger-cli migrate` (or let the 14.2.2 host updater run it) once, also when the schema is already current: a successful run records in the schema history that the database reached the 14.2.2 line, and changes nothing else on a current schema. A new 14.2.2 installation records it with `setup`. Running `migrate` again adds nothing.
- Before a schema version that moves rows into a new shape, `migrate` runs read-only data checks. When a check finds rows that the version would drop or leave pointing at another project, `migrate` stops with `SCHEMA_DATA_CONFLICT` before that version starts and changes nothing. The schema version that folds the former release versions into milestones (`V32`, from a 12.x database) and the version that ties milestone links and release criteria to the milestones of their own project (`V33`) have such checks. From the checks to the end of that version, `migrate` locks the tables they read against writes, so a service that still runs cannot add a row in between; it waits for the version. On a DBMS that has no such lock inside a transaction, or that commits each DDL statement and with it the lock, stop every service before `migrate`; PostgreSQL holds the lock.
- A 12.x version ID that another project or another name also uses is no conflict: before `V32`, in the same step, `migrate` gives each such version an ID of its own (derived from its project, old ID and name, so the same data always gets the same ID) and moves its links with it, so that every version name of every project becomes a milestone with its links. The version that keeps the old ID is the one `V32` keeps (the first project, then the first name). Each new ID is written to the log of `migrate` with the project, the name and the old ID.
- A 12.x release criterion could be linked to a version other than its own milestone. A milestone cannot hold such a link, so without a decision `V32` stops on it with `SCHEMA_DATA_CONFLICT` (`project_version_item.not_carried`), and `migrate` names the option below. Back up the database, then run `ledger-cli migrate --criterion-version-links=discard` or `--criterion-version-links=keep`. The decision is carried out in the same step as `V32`, after the lock of its tables, and is undone with it when another check stops `V32`.
  - `discard` removes each such link and records the removal as an `UNLINK` row in the history of the criterion.
  - `keep` records each such link as a `LINK` row in the history of the criterion with `criterion_version_link` set to `keep`, so that a later release can restore it. The link itself is not carried into a milestone.
  - Each row is written by the owner (`user:owner`) through the admin channel, names the project, the version ID (`project_version_id`) and the version name (`project_version`), and gives the decision as its reason. A link to a version ID with several names in its project gets one row per name. Read the rows with `ledger_history` for the criterion.
  - The option covers only links whose criterion and version exist. Correct any other link as [Diagnose a failure](#diagnose-a-failure) describes. When the host updater stopped on such links (`RECOVERY_REQUIRED`), complete the migration by running `migrate` with the option and the same owner account.
- After the schema files, `migrate` gives each milestone whose name was carried over in a form that cannot be looked up by name (white space at either end, white space only, or more than 100 characters) a unique name that can be: the name is stripped and shortened, and ` (2)`, ` (3)`, and so on are added when another milestone of the project already has it. `migrate` prints each rename and records it as `MILESTONE_RENAMED` in the owner's audit trail with the milestone ID and the old name. Running `migrate` again renames nothing.
- If you upgraded a 12.x database to 13.0.0 through 14.0.0, those releases ran `V32` without the data checks. To learn whether that upgrade dropped rows, restore the pre-upgrade backup to an isolated database and run `ledger-cli migrate` of this release against it. If it stops with `SCHEMA_DATA_CONFLICT` for `V32`, the rows that the checks name were not carried into your ledger; recover what you need from that backup by hand.

## Back up and restore

Keep a consistent backup of the database, attachment files, attachment keys, the OAuth signing key folder (`ledger.mcp.oauth.key-directory`, when OAuth is on), and the settings and secrets needed to start the instance. Record the installed release and schema version with the backup. Use a quiesced instance or a backup method that gives a consistent set. Protect the backup with the same access restrictions as the instance.

Restore to an isolated instance with matching binaries and settings. Confirm both services start and can read the restored records. Run `ledger-cli attachments-check` and confirm there are zero missing or damaged attachments. A dump created for a schema update covers the database; include the attachment files and keys in your backup plan. See [attachment storage and checks](mcp.md#attachments).

## Diagnose a failure

| Symptom | What to check |
|---|---|
| Public endpoint returns `502` or `503` | Compare the direct host health endpoints with the public route. If the host is healthy, inspect the reverse proxy or tunnel. If the host fails, inspect the service logs, PostgreSQL availability, and disk space. |
| Update reports `RECOVERY_REQUIRED` | Read the backup path and target version in `.schema-update-in-progress`. Inspect `backup.log` and `migration.log` in the backup directory. Complete the migration or restore the matching database and JARs. Clear the marker only after both services and the schema agree. |
| `migrate` stops with `SCHEMA_DATA_CONFLICT` | The message names the schema version, the checks that found rows, and the row counts; nothing was changed. Back up the database. For `V32`, correct the named rows of the 12.x tables: complete or delete versions without a project, ID, or name, keep one description per version name, and delete or correct links and archive flags that point to nothing V32 can carry; for release criteria linked to a version other than their own milestone, run `migrate` with `--criterion-version-links=discard` or `keep` instead ([Update and migrate](#update-and-migrate)). For `V33`, decide for each link or release criterion that names a milestone of another project whether to delete it or point it to a milestone of its own project. Run `migrate` again. |
| Service reports `SCHEMA_PENDING` | Check the installed binaries and migration history. Run the documented migration for that release with the schema owner and application grants. Preserve the recorded migration files and checksums. |
| Reads work but a write returns `HOST_ATTESTATION_REQUIRED` | Check the host hook and the session identity using the [agent integration checklist](client-hooks.md#verify-the-connection). |
| A write or `ledger_whoami` returns `ATTESTATION_SIGNATURE_INVALID` or `ATTESTATION_UNSIGNED` | The host key of the client PC is not registered on this server, was revoked, or was made for another server name, or an older hook sends the plain author. Compare `host-key-list` with the output of the hook command `host-key <server>`, and follow the [agent integration checklist](client-hooks.md#verify-the-connection). |
| The MCP server stops with `OAUTH_SIGNING_KEY_UNUSABLE`, `OAUTH_KEY_STORAGE_UNSAFE` or `OAUTH_KEY_STORAGE_IO_ERROR` | The OAuth signing key folder or a key file cannot be used. Follow the [OAuth troubleshooting table](remote-mcp-clients.md#troubleshooting); restore an unusable key file from the backup. |
| A remote OAuth client cannot connect, or its calls answer `401` or `403` | Follow the [OAuth troubleshooting table](remote-mcp-clients.md#troubleshooting). |
| Write returns `SESSION_NOT_GRANTED` | Check the actual host and session ID, target project, permission, and expiry in **Session grants**. |

For Linux logs and storage, start with `journalctl -u veridger.service -u veridger-admin.service -u veridger-updater.service -n 100` and `df -h /run /opt/veridger`. On Windows, consult the WinSW logs in the instance's `logs` directory. Keep credentials and session IDs out of shared incident notes.
