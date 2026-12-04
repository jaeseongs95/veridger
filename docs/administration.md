# Administrator guide

[한국어](administration.ko.md) · [Guide index](guide.md)

## Owner checklist

1. Choose the owner sign-in method and confirm that the owner can sign in. Keep the owner credential separate from the MCP Bearer credential. See [Admin web](#admin-web).
2. Register the host key of each client PC (`host-key-register`). Create the project and identify the host and session that needs access. Confirm the identity with `ledger_whoami` before granting permissions. Revisit **Session grants** to edit or revoke access as work changes.
3. Use **Attachments** to inspect stored evidence. Monitor the instance and plan backups, upgrades, and recovery with the [operations guide](operations.md).

For navigating and maintaining project records, use the [user guide](user-guide.md).

## ledger-cli

`java -jar ledger-cli.jar <command> [arguments]`. An option is written `--name=value`. A Spring property (a name with a dot, such as
`--ledger.jdbc.url=...`) is passed the same way. The tool runs as the user that owns the secret directory (on Linux the
service user), and every owner operation is recorded with that user.

A secret is never given as an option. An option that names a secret of the product (`ledger.jdbc.password`, `ledger.mcp.token`,
`ledger.import.source.password`, `ledger.admin.token`, `ledger.admin.agent-token`, or the client secret of an OpenID Connect
registration, in every spelling that Spring Boot binds to the same name) and the option `spring.application.json`, which can carry
any setting, are refused with `SECRET_ON_COMMAND_LINE` (exit code `2`) before the command runs, and the value is never printed.
An option of any name whose value is a JDBC URL that holds a password (a parameter named `password`, as in `?password=...` or `;password=...`, or user information `user:password@host`) is refused the same way; give the URL without the password and store the password as `ledger.jdbc.password`.
Store a secret with `secret-set` (hidden input, or `--stdin`); the commands read it from the secret store.

| Command | Syntax | What |
|---|---|---|
| `secret-set` | `secret-set <name> [--stdin] [--if-absent]` | store a secret from hidden input, or with `--stdin` from the first line of standard input (never from an argument or the environment); `--if-absent` keeps an existing secret and asks for nothing; the line read with `--stdin` is UTF-8 and a line that is not is refused (`INVALID_ENCODING`): Windows PowerShell 5.1 encodes what it pipes to a program with `$OutputEncoding`, which is ASCII unless it is changed, so set `$OutputEncoding = [System.Text.UTF8Encoding]::new($false)` (UTF-8 without a byte order mark) before piping a secret that has other characters |
| `driver-register` | `driver-register --jar=<path> --class=<driver-class>` | register the JDBC driver; needs no database |
| `token-generate` | `token-generate <name> [--print] [--copy-to=<name>]` | store a random token (32 bytes from `SecureRandom`) as a secret; an existing secret is kept; `--print` shows a token that was just created, once; `--copy-to` stores the same token under a second name, once |
| `migrate` | `migrate [--owner-account=<account>] [--app-account=<account>] [--stdin]` | apply the pending schema files, as the DDL account when `--owner-account` is given (its password is typed, or with `--stdin` read from standard input, and not stored), and then the grants of `dml-grants.sql` to the application account |
| `setup` | `setup [--owner-account=<account>] [--app-account=<account>] [--stdin]` | the first setup: migrate as `migrate` does, check that the application account can use the schema (exit code `3` and the missing step when it cannot), add the seed codes that are missing (a code that exists is never changed) and compare the seed with the database by counts and digest; running it again changes nothing |
| `passkey-code` | `passkey-code [--remove-existing]` | issue the one-time code that enrols the passkey of the owner in the admin web (shown once, valid 15 minutes, stored only as its hash; a new code ends the earlier unused one); only one passkey is allowed, so while one is live no code is issued; `--remove-existing` closes every live passkey first and then issues the code (to replace the passkey, or for an owner who lost it) |
| `project-add` | `project-add <id> <code> <title>` | add a project |
| `code-set` | `code-set <group> <code> <name-ko> [<description-ko>] [--name-en=<text>] [--description-en=<text>] [--sort=<n>] [--inactive] [--direction=<direction>]` | add or update a common code; `--direction` (`GIVEN` or `CANONICAL`) is for the group `RELATION_KIND` (see the `ledger_link` tool) |
| `codes` | `codes [<group>]` | list the common codes |
| `grant` | `grant <author> <project> <scope>... [--note=<text>] [--expires=<ISO-8601 with Z or an offset>]` | grant scopes on a project directly to an author (`<vendor>:<session-id>`) |
| `revoke` | `revoke <author> [<project> [<scope>]]` | revoke live grants |
| `grants` | `grants [<author>]` | list live grants |
| `host-key-register` | `host-key-register <label> <public-key-or-block> <fingerprint>` | register the public key that `host-key <server>` of the hook printed on a client PC, under a label that names the PC; the second operand is the key alone or the three printed lines, and the command refuses a fingerprint that does not belong to the key; the same key under the same label again changes nothing, and the same key under another label, or another key under a live label, is refused |
| `host-key-revoke` | `host-key-revoke <fingerprint-or-label>` | close the live host key that the fingerprint or the label names; the row stays, closed, and the sessions of that PC are refused (`ATTESTATION_SIGNATURE_INVALID`) until a key of it is registered again; their grants stay |
| `host-key-list` | `host-key-list` | list the live host keys: label, fingerprint, time of the registration and who registered it |
| `attachments-check` | `attachments-check [--purge-orphans]` | check the attachments against their files and keys: a file that no row names, and a file that `attachments-rekey` replaced, is moved to `orphans/` and never deleted; a file in `orphans/` whose row exists again is moved back; the report gives the counts and the ids (never a storage key or a path) of the attachments that are missing, damaged or pointed to by no history row, and the exit code is `1` when one is missing or damaged; a key file that is missing or a disk that cannot be read stops the check with that error and is never reported as a damaged file; `--purge-orphans` first deletes the files in `orphans/` that no row names (a file whose row exists again is not deleted, the check moves it back) and records the number in the audit trail |
| `attachments-rekey` | `attachments-rekey --from=<keyId>` | write the attachment files of the key `<keyId>` again under the active key `ledger.attachments.active-key-id` (a different key); the old files are moved to `orphans/` by `attachments-check` after `ledger.attachments.orphan-grace` |
| `attachments-key-create` | `attachments-key-create` | create a new 256-bit key file in the key directory (readable by the service account only; on Windows by the installing user and, read only, by LocalService) and print its key id, never the key; set `ledger.attachments.active-key-id` to it to write new uploads with it |
| `attachments-prepare` | `attachments-prepare <file> [--name=<name>]` | measure one regular file in a single streaming pass and print JSON (`fileName`, `size`, `sha256`, `mediaType`) for `artifact_begin`; connects to nothing |
| `attachments-send` | `attachments-send <file> --upload-id=<id> --upload-ticket-file=<file> [--url=<url>]` | send one file over HTTP to `POST /attachments/upload-chunk` with the signed upload ticket of `artifact_begin`, read from the first line of the file, or of the standard input when the file is `-`, never from an argument (the only credential: no MCP connection, no bearer token, no browser sign-in) |
| `attachments-upload` | `attachments-upload <mode> --file-list=<list> [--operation-key=<key>] [--staging=<json>] [--url=<url>]` | plan the files, or send them over HTTP with the upload tickets of the `artifact_begin` data (`--staging`); the server address is `--url`, else the `transferUrl` of the `artifact_begin` data, else the local server |
| `attachments-download` | `attachments-download --plan=<json> --out=<file> [--url=<url>]` | save a verified original over HTTP from `GET /attachments/download` with the signed download ticket of the `artifact_read` plan; no MCP connection, no bearer token, no browser sign-in; the server address is `--url`, else the `transferUrl` of the plan (the owner sets `ledger.attachments.transfer.url`; `artifact_chunk` is off unless `ledger.attachments.transfer.mcp-chunks` is `true`, see the [installation guide](installation.md)), else the local server |
| `mcp-check` | `mcp-check [--url=<url>] [--oauth]` | connect with OAuth or with the token of the secret store (`secret-set ledger.mcp.token`) and check the tools; `--url` is `https`, and plain `http` only for a loopback host (`localhost`, `127.0.0.0/8`, `::1`), so that no token or OAuth credential is sent to a remote host in the clear |
| `render-deploy` | `render-deploy --java=<path> --jdbc-url=<url> --app-account=<account> [--name=<name>] [--platform=<platform>] [--home=<path>] [--schema=<name>] [--mcp-port=<n>] [--admin-port=<n>] [--mcp-host=<host>] [--admin-host=<host>] [--root=<directory>] [--check]` | write the service definitions (systemd units, or WinSW configurations on Windows) and the settings; the installers call it |
| `prepare-host` | `prepare-host --jars=<dir> --driver-jar=<file> [--winsw=<file>] --java=<path> --jdbc-url=<url> --app-account=<account> [--name=<name>] [--platform=<platform>] [--home=<path>] [--schema=<name>] [--mcp-port=<n>] [--admin-port=<n>] [--mcp-host=<host>] [--admin-host=<host>] [--root=<directory>]` | prepare the files of the host (run as root, or elevated on Windows): the folders with owner and mode, or their ACLs (on Windows the access of LocalService and the secret folders of the installing user), the copies of the jars and the driver (on Windows also of WinSW), and what `render-deploy` writes; the installers call it |
| `install-default` | `install-default <name>` | print one default of the installation from the seed bundle (`instance-name`, `mcp-port` or `admin-port`); the installers ask for their defaults with it |

A host key proves the PC (the PC account and the MCP server name), and the grants decide what each session of that PC may do. A label starts with a letter or digit, continues with letters, digits, `.`, `_` or `-`, has at most 100 characters and is not the form of a fingerprint (64 hex characters), for example `work-pc`. `host-key-register` and `host-key-revoke` record `HOST_KEY_REGISTERED` and `HOST_KEY_REVOKED` in the owner audit trail. No MCP tool and no admin web page registers a key. See [agent integration](client-hooks.md#verify-the-connection) for the PC side.

## Admin web

The overview shows items awaiting verification, blocked work, and release-criterion progress for each version of the selected project.
Records show both the number matching the filters and how many are on the page. Project names and descriptions can be edited together.
Issues, specifications, tasks, release gates, and history show their milestones and can be filtered by a milestone. History shows the target’s current milestone links, and related records follow the milestones of their parent.
Milestones move through `ACTIVE`, `CLOSED`, and `ARCHIVED` states in the **Milestones** view, preserving their criteria, links, and history when closed or archived and allowing restoration back to `ACTIVE`.
The session grants page accepts more than one permission in the filter. Projects with any selected permission are shown.

The admin web (`ledger-admin-web.jar`) is a server-rendered console for the owner, on `127.0.0.1:8865` by default. It runs as
the service account of the installation and never as root.

- **Sign-in, one of three** (`ledger.admin.sign-in`). With `passkey` (the default of a new installation) the owner signs in with a
  passkey. With `token` (the personal edition, one person on their own computer or server) the owner types the admin token
  `ledger.admin.token` into the login page of the application. With `oidc` the owner signs in with OpenID Connect, and the owner is **one e-mail address**
  (`ledger.admin.oidc.owner-email`, verified by the provider at `ledger.admin.oidc.issuer`); another address, or one the provider did not
  verify, is refused. Only one of the three is offered: with `oidc` or `passkey` the token form is absent and a posted token
  finds no sign-in. The admin token `ledger.admin.token` also stays the bearer of the read-only JSON endpoints. Once signed in, owner
  changes apply directly under session and CSRF protection without per-action passkey re-approval. The agents' token is refused, so an agent that holds the MCP token cannot grant itself
  anything. Credential checks (passkey, one-time code, token) are slowed down once more than a budget of them arrive within a window
  (`ledger.admin.lockout.*`); nothing is ever locked, because a lock that anybody can trigger with wrong credentials locks the owner out as
  well. There is no limit per client either: the public reaches the services through the operator's reverse proxy on the same host, and
  the address that proxy forwards is a record of the request and not an identity (depending on the proxy, every user arrives as one
  address), so a lock by address would lock the owner with the attacker, and the personal edition, one person, has nobody to tell apart. A token
  made by `token-generate` (256 bits from `SecureRandom`) and the one-time code (100 bits) cannot be guessed, so a delay is all that is needed.
- **One passkey: the first one, or a replacement.** Only one passkey can be registered. Run `ledger-cli passkey-code` on the
  server as the service account: it prints a one-time code (shown once, valid 15 minutes, stored only as its hash). On the login
  page type it under "Register a passkey"; that signs in an enrolment session (a quarter of an hour, it may register a passkey and
  nothing else), where "Register" creates the passkey. While a passkey is live, `passkey-code` issues no code (a code could not
  register anything) and says so, and the admin web refuses a registration with `PASSKEY_ALREADY_REGISTERED` (409) whatever the
  page shows: the server checks it where the credential is stored, so two registrations at the same moment still leave one live
  passkey, and a refusal writes no row, not even an audit row. The Passkeys page shows a note instead of the Register button. To
  replace the passkey (or after losing it) run `passkey-code --remove-existing`: it closes every live passkey first and then
  issues the code; without the flag no passkey is touched. The last live passkey is never closed on the Passkeys page. Closing a
  passkey there ends every admin session that signed in with a passkey; when the session that closes it is one of them, the same
  response ends it (the server session is invalidated and both session cookies expire) and the browser returns to the sign-in page,
  while a session that signed in with the admin token or OpenID Connect stays signed in. An
  installation that already holds several live passkeys keeps them: nothing is closed automatically, every one still signs in, and
  only a new registration is refused until the passkeys are closed down to none with `--remove-existing`. The rule holds
  whichever `ledger.admin.sign-in` is chosen. Each code and each reset is recorded in the audit trail of the owner. The passkey is bound to the host name
  of the admin web (`ledger.admin.passkey.rp-id`), HTTPS is required except on `localhost`, and a wrong host or origin is refused with
  `PASSKEY_HOST_MISMATCH`.
- **How it is built.** The ceremonies are Spring Security's WebAuthn support (`spring-security-webauthn` with WebAuthn4J, both
  Apache-2.0); the passkeys are kept in the ledger database (V7: base64url text, no BLOB, a credential is never changed or deleted: closing it
  is a row of its own).
- **Browser hardening.** Spring Security provides CSRF tokens, a `SameSite=Strict` session cookie that is `Secure` by default, the
  `Host` allow list and a Content Security Policy.
- **Pages.** Use the keyboard-accessible sidebar to browse records, manage projects and session grants, inspect active admin sessions (`/sessions`), and open attachments, JDBC settings, passkeys, or updates. Tables and forms support both Korean and English. Times use UTC in transit and the browser time zone for display.
- **Persistent sessions (`/sessions`).** Administrators can configure the absolute session lifetime on `/sessions` (`15` minutes to `30` days, defaulting to `1` day). Expiration stays fixed at sign-in and never slides on token rotation or extends already-issued sessions when raised, while lowering the limit expires older sessions immediately. Persistent sign-in stores only hashes of single-use rotating tokens (`LEDGER_ADMIN_AUTH`) paired with the short-lived server session (`LEDGER_ADMIN_SESSION`) and coarse client binding, automatically revoking an entire session family on token reuse or client mismatch. Owners can revoke individual sessions (`POST /sessions/revoke`) or sign out all devices at once (`POST /sessions/revoke-all`), immediately invalidating the current server session and expiring both cookies on the response when revoking the active session. Expired or revoked session records are periodically pruned after the retention grace period (`ledger.admin.sessions.retention`, default `30d`; `ledger.admin.sessions.prune-interval`, default `6h`), preserving active sessions and recent reuse-detection history. Each run deletes in batches of at most 500 session records that commit one by one, so a batch holds its rows only briefly and a failed batch leaves the earlier ones done; a run stops after 20 batches and the next run continues with what is left.
- **Grants.** Sessions are grouped into per-author cards showing host badges and session IDs separately while preserving the stored `<vendor>:<session-id>` identifier. The owner selects the host (`codex`, `claude`, `gemini`, or custom) and enters the session ID in separate fields (pasting `<vendor>:<session-id>` auto-splits the fields) with no key step on this page (a PC's host key is registered with `host-key-register`, not per session) and no per-session token issuance, adjusts all scopes of a project in one atomic sync, or revokes grants through confirmation modals.
- **Milestone workspace (`/milestones`, `/milestones/workspace`).** Manage project milestones across `ACTIVE`, `CLOSED`, and `ARCHIVED` tabs, inspect up to six prioritized active readiness cards on Overview (blocked milestones first, newest names ahead, with a link to manage the rest), and open a milestone workspace to review readiness, blockers, release gates, and linked issues, specifications, and tasks. Each milestone displays its readiness state ("Ready to close", "Empty", or "Blocked"); owners can close, archive, or restore up to 50 milestones atomically in one bulk action with quick selection ("Select ready", "Select empty") and a confirmation preview modal. Closing or archiving "Empty" or "Blocked" milestones requires explicit confirmation (`force`) and warns when archiving hides unmet or awaiting-verification release criteria from default attention queues. In `ledger_batch`, `op=milestone` manages milestones and links, and `op=save` (as well as `ledger_issue_save`, `ledger_spec_save`, `ledger_task_save`) accepts `milestone` by name on creation for an `ACTIVE` milestone. `ledger_get` with `include_details=true` returns `milestones` for issues, specs, and tasks and `milestone` for criteria.
- **State changes (the detail pages of issues, specifications, tasks and release gates).** The signed-in owner picks one of the states the record can move to and gives a reason (required, 10 to 1000 characters). The move uses the same rules of the states and the same transaction as `ledger_review`, so a move the rules refuse (a stale version, a missing deliverable, a verification the state graph does not reach) is shown on the page with its reason and changes nothing. The console is the one exception to the independent-session rule: the owner is no session of the work, holds no grant, needs no attachment (the console has no upload) and may record `VERIFIED`, `MET` or `NOT_MET`. An agent session over MCP keeps the rule, and no other path of the admin web gets this exception. A verified record offers "Reopen as" `OPEN` (issues) or `ACTIVE` (specifications, tasks, release gates), after which the worker can write and report it again. The history row is a reviewer decision (`login` `ledger_reviewer`) of the author `user:owner` with the reason and, as the evidence address, `admin-console:` followed by the identity the owner signed in with (for example `admin-console:passkey:owner`). `MERGED` is not offered (a merge needs the target issue, use `ledger_review`). The request needs the signed-in owner and the CSRF token like every form.
- **Updates (`/updates`).** The owner can check GitHub Releases and stage a verified update. The host updater owns service restarts and PostgreSQL migrations. See [automatic PostgreSQL schema updates](installation.md#automatic-postgresql-schema-updates).
