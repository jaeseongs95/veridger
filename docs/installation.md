# Installation and configuration

[한국어](installation.ko.md) · [Guide index](guide.md)

## Configuration

Settings are Spring Boot properties: in a file, on the command line (`--name=value`) or from the secret store. Secrets are never
put in a file or in an environment variable; `ledger-server-tool secret-set <name>` reads a secret with hidden input and stores it as one file
of the secret directory, in the folder of the use of its name, which the processes read as a Spring configuration tree. A secret is
stored under the name of its property, and a name that is no secret of the product is refused (`UNKNOWN_SECRET_NAME`). There is no
command that prints a stored secret.

The secret directory (`<settings folder>/secrets`) has one folder per use, and a process imports only the folders it needs. The
MCP server therefore never has the secrets of the admin web in its settings, and the admin web never has the token of the agents under that name:

| Secret (the file name is the property) | Read by | Folder in the secret directory |
|---|---|---|
| `ledger.jdbc.password` | MCP server, admin web, `ledger-server-tool` | `common` |
| `ledger.admin.token`, `ledger.admin.agent-token`, `spring.security.oauth2.client.registration.<id>.client-secret` (OpenID Connect) | admin web | `admin` |
| `ledger.mcp.token` | MCP server, `ledger-cli mcp-check` | `mcp` |

The key files of the attachments are not in the secret directory, nor in the settings folder or the data folder: they have a folder
of their own, `/var/lib/<name>.attachment-keys` on Linux and `C:\ProgramData\<name>\attachment-keys` on Windows, below no
configuration tree (Spring Boot makes every file below a tree a property of the process). Up to 18.1.1 it was
`<settings folder>/attachment-keys`; an [update moves it once](operations.md#the-key-folder-moves-in-1820).

| Key | Used by | Meaning |
|---|---|---|
| `ledger.jdbc.url` | all | JDBC URL of the ledger database |
| `ledger.jdbc.username` | all | database account |
| `ledger.jdbc.password` | all | database password (secret) |
| `ledger.jdbc.pool-size` | all | connection pool size, default 10 |
| `ledger.jdbc.minimum-idle` | all | idle connections the pool keeps ready; default: the pool size, 1 for the commands of `ledger-server-tool` and `ledger-cli` |
| `ledger.jdbc.connection-timeout-ms` | all | maximum wait for a connection from the pool in milliseconds, default 30000 |
| `ledger.jdbc.idle-timeout-ms` | all | how long an idle connection stays in the pool in milliseconds, default 600000 |
| `ledger.jdbc.keepalive-time-ms` | all | how often idle pooled connections are validated in milliseconds (`0` disables, otherwise at least 30000), default 0 |
| `ledger.jdbc.driver` | all | the registered driver, written by `driver-register` (jar, class, SHA-256), read at start |
| `ledger.schema.name` | all | schema that holds the tables, default `ledger`; created by `migrate` when missing. An unquoted lower case name of at most 30 characters; `public`, `information_schema` and names that start with `pg_` are refused |
| `ledger.schema.require-utc` | servers, CLI | refuse to start when the JVM or the database session is not UTC, default true |
| `ledger.mcp.token` | MCP server, `mcp-check` | the bearer token of the agents, at least 16 characters (secret) |
| `ledger.mcp.allowed-hosts` | MCP server | accepted `Host` values, default `127.0.0.1` and `localhost` |
| `ledger.mcp.allowed-origins` | MCP server | accepted browser origins, default none |
| `ledger.mcp.max-request-size` | MCP server | largest request body, default 1MB. The MCP endpoint alone accepts a larger body when the attachment settings allow an upload manifest above 1 MiB, unless this limit is set below the default; the OAuth and CI endpoints always keep this limit |
| `ledger.mcp.code-poll-interval` | MCP server | how often a code change of another process is looked up, default 5s |
| `ledger.mcp.session-idle-timeout` | MCP server | how long an inactive Streamable HTTP MCP session stays in memory before eviction, default 30m |
| `ledger.mcp.keep-alive-interval` | MCP server | Streamable HTTP SSE keep-alive ping interval (`0s` disables pings for POST-only clients), default 30s |
| `ledger.attestation.window` | MCP server | how far the issue time of a host attestation may be from the server time, in either direction (an ISO-8601 duration of at least one second), default PT5M |
| `ledger.mcp.oauth.enabled` | MCP server | turns on the built-in OAuth 2.1 authorization server for remote MCP clients: the discovery documents under `/.well-known/`, the signing key set, `/oauth/token`, `/oauth/revoke` (and `/oauth/register` with `ledger.mcp.oauth.dcr-enabled`), and OAuth access tokens on `/mcp` next to `ledger.mcp.token`, default false. Off, none of these paths exists and the other `ledger.mcp.oauth.*` settings are not checked. See [Connect a remote MCP client](remote-mcp-clients.md) |
| `ledger.mcp.oauth.public-url` | MCP server | required when OAuth is on: the address of `/mcp` as the clients reach it, for example `https://mcp.example.com/mcp`. It is the protected resource that tokens are issued for, and its `scheme://host[:port]` is the issuer, under which `/.well-known/*` and `/oauth/*` are served. `https`, or plain `http` for a loopback host only (`localhost`, `127.0.0.0/8`, `[::1]`); no user information, query or fragment; an address without a path means `/mcp` |
| `ledger.mcp.oauth.authorization-url` | MCP server | required when OAuth is on: the address of `/oauth/authorize` of the admin web as the owner's browser reaches it, for example `https://admin.example.com/oauth/authorize`; same `https` rule; an address without a path gets `/oauth/authorize` appended |
| `ledger.mcp.oauth.key-directory` | MCP server | required when OAuth is on: the folder of the `Ed25519` signing key files (`<key-id>.ed25519`). It is made readable by the account of the MCP server only when the server starts (a link or a folder that others can read is refused with `OAUTH_KEY_STORAGE_UNSAFE`), and a key is made in it when it holds none. Keep it outside `ledger.attachments.directory` and outside the secret directory, and out of every backup that holds the database: a lost key is replaced by a new one at the next start |
| `ledger.mcp.oauth.dcr-enabled` | MCP server | whether anyone who reaches the MCP server may register a client through `POST /oauth/register` (dynamic client registration, RFC 7591), default false: off, the path answers `404` and the metadata names no `registration_endpoint`; the owner registers clients on the `/oauth` page or with `ledger-server-tool oauth-client-add` |
| `ledger.mcp.oauth.dcr-max-clients` | MCP server | the most dynamically registered clients that may be live (not revoked) at once, from 1 to 10000, default 100; a registration over it is answered `503` with `temporarily_unavailable`. Clients the owner registered do not count |
| `ledger.mcp.oauth.access-token-ttl` | MCP server | how long an access token is accepted, default 15m; positive. A retired signing key still verifies the tokens it signed for 24h or this property, whichever is longer, whether or not the owner sets a database policy override. When the owner sets token lifetimes on the admin web `/oauth` page (`oauth_token_policy`, 1m–24h), the MCP server refreshes that database override within 5 seconds without restarting; retired signing keys and existing refresh-less connections keep an upper-bound retention window (at least 24h or this property, whichever is longer) so lowering the TTL never invalidates already-issued tokens |
| `ledger.mcp.oauth.refresh-token-ttl` | MCP server | how long an approved connection (a token family) lasts from the owner's approval, default 30d; longer than `ledger.mcp.oauth.access-token-ttl`. Refreshing does not extend it: after it the client asks for consent again. A connection without a refresh token (no `offline_access`) lasts only as long as its access token. When the owner sets token lifetimes on the admin web `/oauth` page (`oauth_token_policy`, 5m–365d), the MCP server refreshes that database override within 5 seconds for newly issued or refreshed tokens without restarting |
| `ledger.mcp.oauth.prune-interval` | MCP server | how often expired and revoked authorization codes and token families (and unused dynamically registered clients) are cleaned up, default 15m; positive. Each run, the first at the start, also ends a connection that holds no unused refresh token when its last access token expires |
| `ledger.mcp.oauth.prune-retention` | MCP server | how long expired or revoked codes and token families are kept before the cleanup deletes them, and how old an unused dynamically registered client must be before it is deleted, default 7d; at least 15m |
| `ledger.admin.token` | admin web | the admin token, at least 16 characters (secret): the bearer of the [management API](admin-api.md) under `/api`, which it only reads; with `ledger.admin.sign-in=token` it also writes there and is the password of the login page |
| `ledger.admin.agent-token` | admin web | required: the agents' bearer token, equal to `ledger.mcp.token`, and distinct from `ledger.admin.token`; the admin web refuses it with `AGENT_TOKEN_FORBIDDEN` (secret) |
| `ledger.admin.allowed-hosts` | admin web | accepted `Host` values (DNS rebinding guard), default `127.0.0.1` and `localhost` |
| `ledger.admin.driver-file` | admin web | the driver registration file the driver page writes, default `/etc/veridger/driver-state/jdbc-driver.yaml` |
| `ledger.admin.driver-directory` | admin web | the one directory a driver jar may be taken from, default `/etc/veridger/drivers` |
| `ledger.admin.sign-in` | admin web | how the owner signs in, exactly one of `token`, `oidc` or `passkey`; the login page offers only that one; absent means `passkey` for a new installation, and an installation with `ledger.admin.oidc.*` settings and no choice is refused at start (nothing is guessed) |
| `ledger.admin.oidc.owner-email` | admin web | with `ledger.admin.sign-in=oidc`: the one e-mail address of the owner, which the provider must have verified; the provider itself is `spring.security.oauth2.client.*` |
| `ledger.admin.oidc.issuer` | admin web | with `ledger.admin.sign-in=oidc`: the issuer (`iss`) the address counts for: an address is only meaningful at the issuer that verified it |
| `ledger.admin.passkey.rp-id` | admin web | the host name the passkeys are bound to; default: the one non-loopback host of `ledger.admin.allowed-hosts`, else `localhost` |
| `ledger.admin.passkey.origins` | admin web | the origins the browser shows (scheme, host and port): `https` except `http://localhost`; default `https://<rp-id>`, or `http://localhost:<server.port>` for `localhost` |
| `ledger.admin.lockout.window` | admin web | the period in which credential checks (admin token, passkey sign-in, one-time code) are counted; it must be positive, default 60s |
| `ledger.admin.lockout.global-max-failures` | admin web | credential checks of all callers together within the window before the delay starts, default 50 |
| `ledger.admin.lockout.global-delay` | admin web | the wait before a credential is compared once the budget is used, default 1s; it slows down and never locks or refuses: the right credential always signs in |
| `ledger.admin.mcp.health-url` | admin web | the `/healthz` URL of the MCP server shown on the overview; absent means not configured |
| `ledger.admin.mcp.timeout` | admin web | timeout of that check; it must be positive, default 2s |
| `ledger.admin.update.enabled` | admin web | enable the `/updates` release checker and staging button, default true |
| `ledger.admin.update.repository` | admin web | GitHub repository (`owner/repo`) queried for releases, default `jaeseongs95/veridger` |
| `ledger.admin.update.directory` | admin web | directory where verified update JARs and `request.properties` are staged for the host updater, default `/etc/veridger/update` |
| `ledger.admin.update.schema-migration-marker` | admin web | read-only host marker for automatic PostgreSQL schema migrations, set by the installer |
| `ledger.admin.oauth.enabled` | admin web | whether the admin web serves the OAuth authorization pages: the authorization entry `/oauth/authorize` and the consent and completion pages, default false. Off, those paths answer `404` and none of them is open to a browser that is not signed in; the `/oauth` page of the owner stays, says that OAuth is off and how to switch it on, and registers clients beforehand. Turn it on together with `ledger.mcp.oauth.enabled` |
| `ledger.admin.oauth.mcp-resource-url` | admin web | the address of `/mcp` that tokens are issued for, the same address as `ledger.mcp.oauth.public-url`, default `http://127.0.0.1:8765/mcp`. `https`, or plain `http` for a loopback host only; no user information, query or fragment. A request for another resource is refused |
| `ledger.attachments.directory` | servers, CLI | where the files of the attachments are kept (the installer sets it to `<data folder>/attachments`); when it is not set the attachment tools are not registered |
| `ledger.attachments.allowed-directories` | admin web | list of server absolute paths selectable on the Attachments page for new uploads |
| `ledger.attachments.key-directory` | servers, CLI | where the key files are kept, outside `directory`, every folder of `allowed-directories` and every folder that uploads were sent to (the start fails when it is inside one of them); the installer sets it to `/var/lib/<name>.attachment-keys` on Linux and `<home>/attachment-keys` on Windows, outside the settings folder and the data folder |
| `ledger.attachments.active-key-id` | servers, CLI | the key that new uploads are written with; `setup` writes it into `local.yaml`; the server does not start without the key file |
| `ledger.service.account` | servers, CLI | Windows: the accounts that the private files (secrets, attachment keys, OAuth signing keys) are made readable for: `VIRTUAL_SERVICE` (an account of its own for each service, named by `ledger.service.name`), `LOCAL_SERVICE` (assumed when nothing is set), `NETWORK_SERVICE` or `LOCAL_SYSTEM`. The installer writes both into `application.yaml`; do not set them yourself |
| `ledger.attachments.max-file-bytes` | servers, CLI | the largest file, default 64MB |
| `ledger.attachments.staging-budget-bytes` | servers, CLI | what all open uploads may declare together, default 512MB |
| `ledger.attachments.attachment-budget-bytes` | servers, CLI | what all kept attachments (and the open uploads) may hold together, default 10GB; over it a new `artifact_begin` is refused and nothing is deleted |
| `ledger.attachments.disk-margin-bytes` | servers, CLI | the space that has to stay free on the disk of `directory` after a file is written, default 64MB (the size of the largest file): when `usable - size` is below it a begin or a chunk is refused with `ARTIFACT_STORAGE_FULL` and the owner has to free the disk |
| `ledger.attachments.upload-ttl` | servers, CLI | how long an upload lives after its last chunk, default 10m |
| `ledger.attachments.orphan-grace` | servers, CLI | how long a file without a row (or a replaced file) waits before `attachments-check` moves it to `orphans/`, default 24h |
| `ledger.attachments.reaper-interval` | MCP server | how often expired uploads are removed, default 1m |
| `ledger.attachments.transfer.url` | MCP server | the address of this server for the transfer of the files, `https://<host>` (or `http://localhost:<port>`), without user information, path, query or fragment; `artifact_begin` and `artifact_read` give it to the client as `transferUrl`, so `ledger-cli attachments-upload send` and `attachments-download` need no `--url`. The installer writes `https://<name>` into `mcp.yaml` when `--mcp-host=<name>` is given; an installation without it, or with another address, sets it in `local.yaml`. Not set: `transferUrl` is `null` |
| `ledger.attachments.transfer.mcp-chunks` | MCP server | whether `artifact_chunk` takes file bytes, default `false`: off, the tool answers `ARTIFACT_MCP_CHUNK_DISABLED` and stores nothing, and the files go with `ledger-cli attachments-upload`. Only the owner sets it to `true`, in `local.yaml`, for a client that has no HTTP path to the server; restart the MCP server |
| `ledger.secrets.home` | `ledger-server-tool`, `ledger-cli` | the directory of the installation that holds the settings, the driver registration, the driver jars and the secret directory, default `/etc/veridger` on Linux and `C:/ProgramData/veridger/etc` on Windows, where the installer of the host puts it |
| `ledger.secrets.directory` | `ledger-server-tool`, `ledger-cli` | the secret directory (it holds the folders `common`, `admin` and `mcp` and is itself no configuration tree), default `secrets` below `ledger.secrets.home` (`/etc/veridger/secrets` on Linux) |
| `ledger.secrets.instance` | `ledger-server-tool`, `ledger-cli` | the instance name that the default paths follow, default `veridger` |
| `ledger.cli.driver.directory` | `ledger-server-tool` | the directory `driver-register` takes a jar from, default `drivers` below `ledger.secrets.home` (`/etc/veridger/drivers` on Linux) |
| `ledger.cli.driver.file` | `ledger-server-tool` | the registration file `driver-register` writes, default `driver-state/jdbc-driver.yaml` below `ledger.secrets.home` (`/etc/veridger/driver-state/jdbc-driver.yaml` on Linux) |

The servers listen on loopback only (MCP `127.0.0.1:8765`, admin web `127.0.0.1:8865`), fixed in the code of both: there is no setting
for the address. To publish them, the operator puts a reverse proxy of their choice, which terminates HTTPS, on the same host and
lists the one host name that it passes in the allowed hosts of the service (`--mcp-host`, `--admin-host`). The admin web trusts
`X-Forwarded-For` and `X-Forwarded-Proto` from the loopback address only. The servers read the driver registration file and the secret directory
through `spring.config.import`, which the installers put into the service definition (see Installation); `ledger-server-tool` reads them by default.

### Choosing an attachment directory

There are two cases.

**A new location inside the installation's attachment directory (no host work, no restart).** In the administrator's **Attachments** page type a name in **New location name** and press **Create and use**. The name is one step of lower-case letters, digits, underscores and hyphens (at most 63 characters; no dots, slashes, drive letters or device names such as `con`). The page records `<attachment directory>/locations/<name>` (`/var/lib/<name>/attachments/locations/<name>` on Linux) and the MCP server makes the folder, readable by the service accounts only (`0700` on Linux, on Windows an ACL of the accounts of both services), when the next upload begins. Uploads that begin afterward use it; no setting changes and no service restarts. The page refuses a name that leads out of the attachment directory (a link or junction), and a folder of that name that already exists and holds anything but the folders of the product. Because the folder is inside the one directory that the service may write, a standard installation (including one made by an earlier version) needs no change of `ReadWritePaths` or of `local.yaml`, so an update that replaces the jars is enough.

**A separate volume or another directory outside it (host work).** Prepare a directory dedicated to attachments on the host and grant the service account read and write access. With the virtual accounts of Windows grant both to `NT SERVICE\<name>` (the MCP server, which writes the files) and to `NT SERVICE\<name>-admin` (the admin web: choosing the location in its page checks that it can write there). The attachment directory inside the installation needs no grant from you; its rights are in the table under [Windows: a personal PC or a server](#windows-a-personal-pc-or-a-server). On Linux include the directory in both systemd services' `ReadWritePaths`. For a separate volume, use a dedicated subdirectory and mount the volume before the services start.

Add the path to the `ledger.attachments.allowed-directories` list in `local.yaml` and restart both services. In the administrator's **Attachments** page choose the path under **Switch to a prepared location** and press **Use this location**. Uploads that begin after the change use the selected path. Earlier uploads and files remain in their original directories. Keep those directories mounted and backed up.

## Installation

Two installers cover three targets: a personal PC and a Windows server run `deploy\install.cmd`, a Linux server runs
`sudo deploy/install.sh`. The targets differ by their options only, and on every one of them both servers listen on the loopback
address only (see Reaching the servers from outside). macOS is not supported as a server; a Linux desktop that is a personal PC
follows the Linux procedure. The build needs JDK 25 and Node.js 24 (LTS) or later with npm, and the host needs a Java 25 runtime at a path that every account can execute (not
under `/home`: the service account runs it too).

For Linux container deployments with Docker Engine and Compose v2, see [Run Veridger with Docker and Compose](docker.md).

What every target has in common:

- **Service accounts.** The MCP server and the admin web run as operating system accounts that belong to no person: on
  Linux the system user `veridger` (no login, not root), on Windows a virtual account of its own for each service (no password). Its purpose
  is to keep the secrets of the ledger, the admin token and the database password, away from the account of the person who works on
  the machine and from the agents that run under it: the secret directory is readable by the service accounts only (on Windows: by the installing user, read only by the services and by `SYSTEM`, which the host updater runs as, and by nobody else). The secrets are
  kept in one folder per use and each service imports only its own and the common one. The process of the MCP server therefore no
  longer holds the admin token or the OpenID Connect client secret in its settings, and no key file of the attachments is a property
  of either service. With the virtual accounts of Windows the file permissions also keep each service from reading the folder of the other. What this
  does not do on Linux, or on Windows with one account for both: the two services run as one operating system user, so the file
  permissions do not keep one service from reading the folder of the other; the personal edition trusts the whole installation
  target, and the change is that no process carries a secret of another use in its environment. The two
  services of an installation, called an instance, are named after it: the instance is `veridger` unless `--name=<name>` gives
  another name, and its services are `<name>` and `<name>-admin` (`veridger` and `veridger-admin` by default). The Linux user
  (unless `--service-account=<account>` gives another), the
  directories (`/opt/<name>`, `/etc/<name>`, on Windows `C:\ProgramData\<name>`) and the WinSW ids follow the name. A second instance
  therefore needs only its own `--name=<name>` and its own ports.
- **Two database accounts**, created beforehand with the PostgreSQL tools of your choice (creating an account is not part of the
  product). The application account is used by both servers and by the owner commands of `ledger-server-tool`; `migrate` gives it the least
  privilege of `ledger-database/src/main/resources/db-templates/dml-grants.sql` (no DDL, no `UPDATE` or `DELETE` on the history;
  `MAINTAIN` on `test_case`, `test_case_milestone` and `test_case_state` only, to refresh the planner statistics after a large sync). The
  DDL account is used only by `migrate` and `setup` (which owns the database so it can place the ledger schema and set the
  default `search_path` to it); its password is typed with hidden input and is never stored. The session time zone of the
  database must be UTC. `migrate --app-account=<account>` lets the application account use the schema together with its table
  rights, and `setup` checks that it can (see First setup).
- **PostgreSQL version.** The CI of this repository verifies PostgreSQL 18, and the module tests need 18 or later. Both servers and
  every command that uses the database refuse a server before 18 (`DATABASE_VERSION_TOO_OLD`) before they change
  anything in it.
- **Jars and the driver.** Build the jars with `./gradlew assemble` (the jars only; `./gradlew build` also runs the tests, which need a PostgreSQL of their own, see Build and test) and collect the four jars of the host in one directory.
  The PostgreSQL JDBC driver is obtained by you, and you name its class; it is not bundled.

```sh
mkdir dist
cp ledger-server-tool/build/libs/ledger-server-tool.jar ledger-cli/build/libs/ledger-cli.jar ledger-mcp-server/build/libs/ledger-mcp-server.jar ledger-admin-web/build/libs/ledger-admin-web.jar dist/
```

- **What an installer does.** The installer scripts (`deploy/install.sh`, `deploy/install.cmd`) are thin pre-jar bootstraps that use
  native system tools only: they locate Java, optionally download release files over HTTPS, verify the Ed25519 signature of
  `SHA256SUMS` and its release line, copy the files into a private staging directory (`umask 077` on Linux, `icacls.exe` on Windows),
  re-verify every SHA-256 digest inside that directory (plus WinSW 2.12.0 via `certutil.exe` on Windows), and hand off directly to
  `ledger-server-tool.jar install`. Java then executes the full install transaction: option checks (`render-deploy --check`), creating the
  folders with their owners, modes and ACLs (`prepare-host`), copying the jars and driver jar, writing the service definitions and
  settings (`application.yaml` and one file per service in one directory; your own settings belong in `local.yaml` there, which is read
  last and never replaced), creating the Linux service user (`useradd`) and verifying Java access (`runuser`), storing the secrets
  (the database password of the application account via hidden input, `ledger.admin.token` and `ledger.mcp.token`, shown once, and
  `ledger.admin.agent-token`), registering the driver, running `setup` with the DDL account (the schema, the grants and the seed codes,
  see First setup), installing the host updater, registering and starting the two services (`systemctl`, WinSW, `sc.exe` and
  `schtasks.exe`), checking health, and rolling back on failure. When the release brings new schema files, a failure from `setup` on is
  not rolled back, because the earlier program cannot run on a raised schema: the new program stays, the services stay stopped, and
  the installer says so. Fix the cause and run the installer again with the same options, or restore the database backup and the
  earlier release.
  The Java 25 check is the JVM's own: the jars are compiled for Java 25, and no other runtime loads them. The installer never
  downloads or installs Java, the JDBC driver or WinSW. It downloads the release files only when `--jars` is omitted, and then
  it runs nothing of them before the signature of `SHA256SUMS` and every SHA-256 digest have been verified (see Verifying a
  release). Running it again with newer jars is the upgrade: files and services are replaced, the schema and the grants are applied
  again, and secrets, tokens and data are kept. A new major version upgrades only from the last release of the previous one (18.x from
  17.0.2, schema version `V56`), and `migrate` refuses an older database before it changes anything; the
  [upgrade path](compatibility.md#upgrade-path) lists the releases that an older installation steps through first. A run that stopped
  half way is repaired the same way: run it again with the same options (the commands that store secrets do not need the database).
  The settings directory is `ledger.secrets.home` of the tool; the services read the same sources through `spring.config.import`.

The options of `deploy/install.sh` are given as `--name=value`; the ones it does not read itself go on to `render-deploy`:

| Option | Meaning |
|---|---|
| `--name=<name>` | the name of the instance, default `veridger`: lower-case letters, digits and hyphens, at most 23 characters, not ending with `-admin`; Java validates it before anything is created |
| `--java=<path>` | the Java 25 runtime, default the `java` in the system folders (`/usr/local/sbin`, `/usr/local/bin`, `/usr/sbin`, `/usr/bin`, `/sbin`, `/bin`: the installer and the host updater run every program from these folders, whatever `PATH` they were started with, and keep their temporary files below `/tmp`); the service user runs it too, so it is at a path every account can execute (not under `/home`), which the script checks right after it creates the service user and before it makes anything else |
| `--jars=<dir>` | optional: the directory that holds the four jars; when omitted, the installer downloads the release jars and verifies the signature of `SHA256SUMS` and then every digest (see Verifying a release). A directory that carries `SHA256SUMS` or `SHA256SUMS.sig` is verified the same way; a directory of jars that you built yourself has neither and is used as it is |
| `--version=<tag>` | optional: release tag to download when `--jars` is omitted (`vX.Y.Z` or `latest`), default the release that the script belongs to (the installer of a release pins that release; `latest` has to be asked for and is verified in the same way) |
| `--repo=<owner/name>` | optional: GitHub repository to download releases from when `--jars` is omitted, default `jaeseongs95/veridger` |
| `--pg-dump=<path>` | optional: enable automatic PostgreSQL schema updates using this absolute path to `pg_dump` |
| `--updater=<file>` | optional: path to the host updater script to stage and install (defaults to the copy beside the installer or in `--jars`) |
| `--service-account=<account>` | optional: what the services run as and what their folders, secrets and keys are made for. On Linux any system user name (letters, digits, `_` and `-`, at most 31 characters; the user and its group are created when the user does not exist), default the system user named after the instance. On Windows `virtual` (an account of its own for each service, `NT SERVICE\<name>` and `NT SERVICE\<name>-admin`, the default of a first installation), `NT AUTHORITY\LocalService`, `NT AUTHORITY\NetworkService` or `LocalSystem` (one account for both); every other account is refused before anything changes, because the installer has no way to take its password (see [Known limits of the Windows installer](#known-limits-of-the-windows-installer)). A later run without the option keeps the accounts of the installation. A later run with `--service-account=virtual` changes an installation to virtual accounts; any other change of the account is refused |
| `--non-interactive` | optional: run `ledger-server-tool.jar install` without interactive prompts; fail instead of asking when required values are missing |
| `--driver-jar=<file>` | the JDBC driver jar |
| `--driver-class=<class>` | the driver class, which must accept the JDBC URL (for the PostgreSQL JDBC driver, `org.postgresql.Driver`) |
| `--owner-account=<account>` | the DDL account (its password is asked for) |
| `--app-account=<account>` | the application account |
| `--jdbc-url=<url>` | the JDBC URL of the ledger database (no password in it) |
| `--schema=<name>` | `ledger.schema.name`, optional; default `ledger` |
| `--mcp-port=<n>` | the loopback port of the MCP server, default 8765 |
| `--admin-port=<n>` | the loopback port of the admin web, default 8865 |
| `--mcp-host=<host>` | optional: the one host name (lower case, no port) that the reverse proxy of the operator passes in the `Host` header for the MCP server; it is allowed in the `Host` check of the MCP server besides `127.0.0.1` and `localhost`, which are always allowed. The installer also writes the address of the server for the transfer of the attachments, `ledger.attachments.transfer.url` (`https://<host>`), into `mcp.yaml`. Without it the server is reached on loopback only |
| `--admin-host=<host>` | optional: the same for the admin web, and a name other than `--mcp-host`. With it, the installer also writes `ledger.admin.passkey.rp-id` (the name) and `ledger.admin.passkey.origins` (`https://<name>`) into `admin.yaml`, so the passkeys of a remote installation work without a hand edit (set `rp-id` and `origins` in `local.yaml` for another arrangement) |
| `--stdin` | read the passwords from standard input instead of the terminal: first the one of the application account (only while it is not stored), then the DDL one; the convention of `docker login --password-stdin` |

`render-deploy` and `prepare-host` take five more options that the installers set themselves: `--platform=<platform>`
(`linux`, the default, or `windows`), `--home=<path>` (Windows: the installation directory), `--java=<path>` (the Java executable),
`--root=<directory>` (put the files below a directory instead of at their paths, for a look before they are put in place) and, for
`render-deploy` only, the flag `--check` (validate every option and change nothing; the installers run it first, so that a bad value,
the name included, stops them while nothing exists yet). `prepare-host` also takes `--jars=<dir>`, `--driver-jar=<file>` and, on
Windows, `--winsw=<file>`. Without `--root` the platform has to be the platform of the host that runs the command: the paths of the
other one are no paths of this host and would end up below the working directory, so the commands refuse them (naming `--platform`)
before anything is read or written. The service accounts have to be able to list every folder above the
directory of `--home`; the default location `C:\ProgramData\<name>` needs nothing.

### Verifying a release

The release files are run with the rights of the host (the installers as root or Administrator, the host updater as root or
`SYSTEM`), so the scripts check that they come from the maintainers of Veridger before they use them:

- **Pinned version.** The installers (`install.sh`, `install.cmd`, `install-hook.sh`, `install-hook.cmd`) download the release that
  they belong to, not the newest one. A different release is asked for with `--version=vX.Y.Z` (or `latest`, which takes the
  newest release and is verified in the same way).
- **Signed `SHA256SUMS`.** Every release carries `SHA256SUMS` and `SHA256SUMS.sig`, an OpenSSH signature (Ed25519, namespace
  `veridger-release`) of `SHA256SUMS` that the release workflow makes with a key that is held as a secret of the repository and
  never leaves it. The public key is part of every installer and host updater (`install*.sh`, `install*.cmd`,
  `veridger-updater.sh`, `veridger-updater.cmd`) and of the update check of the admin web; no option, environment variable or
  setting replaces it or turns the check off:

  ```text
  ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing
  SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk
  ```

  The signature is verified first, then each file against its digest in `SHA256SUMS`. Nothing is installed or staged when the
  release has no `SHA256SUMS.sig`, when the signature is damaged or forged, when it was made with another key or namespace, when
  `SHA256SUMS` changed after it was signed, or when `ssh-keygen` (OpenSSH 8.0 or newer; on Windows the OpenSSH Client, an optional
  feature) is missing: the script stops with the reason. Releases before 11.0.0 have no signature, so an installer of 11.0.0 or
  later does not download them; install such a release from its own installer, or from a directory (`--jars`) that you built.
- **One release per signature.** The first line of `SHA256SUMS` is `# veridger-release vX.Y.Z`, and it is signed with the rest of
  the file. After the signature the scripts read that line: it has to name the release that was asked for (the version of the
  script or `--version=vX.Y.Z`; for the host updater and the admin web, the release that is being installed), or, for `latest`,
  any release, which the script prints. A signed `SHA256SUMS` and its jars of an older release cannot be put into a newer one
  (a rollback), and a file without the line is refused.
- **The schema of a release.** The second line of `SHA256SUMS` is `# veridger-required-schema V<n>`: the highest schema file
  (`V<n>__*.sql`) of the release, written by the release workflow and signed with the rest of the file. The update page of the
  admin web reads the schema version that a release needs only from this line, after the signature and the release line are
  verified. It never reads it from the text of the GitHub Release, which is not signed. It refuses the update when the line is missing or
  malformed, and when `V<n>` is newer than the installed schema on a host that is not set up for
  [automatic schema updates](#automatic-postgresql-schema-updates). The installers and the host updater do not need the line:
  they ignore comment lines of `SHA256SUMS`, and the host updater compares the schema files of the verified jars.
- **ssh-keygen.** On Linux and macOS the root scripts (`install.sh`, `veridger-updater.sh`) run `/usr/bin/ssh-keygen` or
  `/bin/ssh-keygen` and never one found on the `PATH`; `install-hook.sh`, which runs as a user, uses the same places first and then
  the `PATH`. On Windows only `ssh-keygen.exe` in `System32\OpenSSH` of the system folder that Windows names is used (no environment
  variable such as `SystemRoot` and no `PATH` chooses it); when it is
  missing the script stops and tells you to add the OpenSSH Client. When ssh-keygen refuses a signature, the first line of what it
  said is part of the message.
- **The host updater.** The host updater (`veridger-updater.sh`, `veridger-updater.cmd`) verifies the signature and the release
  line of the `SHA256SUMS` that it fetches for the requested version. The admin web also verifies them before staging anything.
  From 18.2.0 an update also replaces the updater script by the one of the release, after the same check with the signed list; an
  older host updater leaves the script as it is, and the installer installs the updater of its own release. An update from the admin web
  is never a major upgrade (the admin web sends you to the installer for that). Every move to 11.0.0 therefore runs the
  installer. An installation made before 11.0.0 keeps its old updater, which does not verify signatures, until the installer of
  11.0.0 or later runs again on that host. Run it after upgrading, and do not rely on the Update button of an older
  installation. When the signed `SHA256SUMS` lists the updater, the installer downloads it and verifies that it matches. When
  using a verified release, the copy beside the installer is also checked against `SHA256SUMS`.
- **`ledger-server-tool.jar`.** Releases from 18.1.0 have this jar with the commands of the server, and the installer and the host
  updater of 18.1.0 or later put it beside the other jars. The updater of 18.0.0 installs only the three jars that it knows, so
  an update from 18.0.0 on the update page leaves the jar out. `ledger-cli.jar` runs the same commands until the next update or a
  run of the installer brings the jar. When you go back to 18.0.0 by hand, delete `ledger-server-tool.jar`.
- **The version floor.** The host updater refuses a release that is not newer than the installed one. It reads the installed
  version from `.installed-version` in the folder of the jars, or else from the manifest of an installed jar. A version file that
  names no version `X.Y.Z`, or a jar whose manifest cannot be read, stops the update: an unknown floor is never taken as no floor.
  `ledger-server-tool.jar install` records the version when it installs the updater and stops when the version cannot be read; neither
  `install.sh` nor `veridger-updater.sh` requires a separate scripting runtime. During a schema update, the updater limits the
  database backup to 4 h 15 min and the migration to 2 h 15 min. Each limit is 15 minutes above the underlying database command
  limit. The systemd unit of the Linux updater allows 7 hours, so a long backup ends in updater rollback instead of unit
  termination.
- **The folders of the service.** Both host updaters (`veridger-updater.sh`, `veridger-updater.cmd`) are thin launchers that validate
  arguments and non-link paths and hand off directly to `ledger-server-tool.jar host-update apply`. The service account can modify the
  update folder (`etc\update` on Windows, with `etc\update\staged` below it). For the whole run, `host-update apply` therefore
  holds `etc`, `lib`, and the update directories open with pinned directory handles. Windows omits `FILE_SHARE_DELETE`, and Linux
  uses descriptors that do not follow links, preventing rename, deletion, or replacement by a link or junction. It never trusts a
  `SHA256SUMS` file inside the service-writable update directory. Instead, it downloads and verifies `SHA256SUMS` and
  `SHA256SUMS.sig` over HTTPS with the pinned Ed25519 key. It copies staged JARs into a private work directory before checking
  digests, writes `status.properties` atomically, and returns immediately when no `request.properties` is present.
- **Your own jars.** With `--jars` a directory with no `SHA256SUMS` and no `SHA256SUMS.sig` is used as it is: a build of your own
  is not signed. A directory that carries either file has to carry both, and the signature and every digest are verified.
- **By hand.** To check a download yourself (on Windows run the second command in `cmd.exe`, whose `<` passes the file unchanged):

  ```sh
  printf 'veridger-release namespaces="veridger-release" %s\n' 'ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing' > allowed_signers
  ssh-keygen -Y verify -f allowed_signers -I veridger-release -n veridger-release -s SHA256SUMS.sig < SHA256SUMS
  sha256sum -c SHA256SUMS --ignore-missing
  ```

  Check also that the first line of `SHA256SUMS` is `# veridger-release vX.Y.Z` with the version you downloaded.

  The first command prints `Good "veridger-release" signature` with the fingerprint above. Compare the fingerprint, not only the
  words. A new signing key is a new release of the scripts: take them from a source you trust, not from a download that the old
  key did not sign.

### Linux server

Run as root; the user `veridger` is created when it is missing, `prepare-host` (Java) creates `/opt/<name>` (root, 0755),
`/etc/<name>` (the service user, 0750), its `drivers` folder (root, 0755), its `secrets` folder with the folders `common`, `admin` and `mcp` and the folder `/var/lib/<name>.attachment-keys` (the service user, 0700), copies the
jars and the driver and renders the units into `/etc/systemd/system`, which are then enabled; the secrets are stored by the service
user. A file that the installer did not render and that a rendered file replaces is kept as `<file>.backup`.

```sh
sudo deploy/install.sh --jars=dist --driver-jar=<driver-jar> --driver-class=<driver-class> --owner-account=<ddl-account> --app-account=<app-account> --jdbc-url=<jdbc-url>
```

The installer enables and restarts the two services (`<name>` and `<name>-admin`, `veridger` and `veridger-admin` by default) and installs the least-privilege host updater (`veridger-updater.sh` triggered by a systemd `.path` unit); check them with `systemctl status veridger veridger-admin`. When `--jars` and required options are omitted in an interactive terminal, `deploy/install.sh` downloads the release of its own version, verifies the signature of `SHA256SUMS` and every digest, and prompts for missing values.

The JDBC driver is yours: no signature of Veridger covers it, and you are responsible for where it comes from. The installer refuses a driver that is a symbolic link or not a regular file, or whose file name has a character other than letters, digits and `. _ + -`; it copies the file once into a new folder that only root can open, installs only that copy (into `/etc/<name>/drivers`, which only the service user can reach, and to the schema updates) and prints its SHA-256 (`install.sh: the JDBC driver <name> that is installed has SHA-256 <digest>.`). Compare that value with the SHA-256 that the publisher of the driver gives, or with the digest that `sha256sum <file>` shows on a computer you trust for a copy you downloaded there over HTTPS from the publisher; if they differ, install again with the right file.

### Reaching the servers from outside

Both servers listen on `127.0.0.1` only, and no setting changes that. To reach them from another machine, the operator runs a
reverse proxy and a TLS certificate on the same host, with a tool of the operator's choice; the installers write no proxy
configuration, order no certificate and install no renewal. The proxy connects to `127.0.0.1:8765` (MCP server) and
`127.0.0.1:8865` (admin web) and passes the `Host` header of the client on. Give each service the one host name that the proxy
passes for it, `--mcp-host=<host>` and `--admin-host=<host>`: the name is allowed in the `Host` check of that service, besides
`127.0.0.1` and `localhost`, which are always allowed. With a name for the admin web, the installer also writes the passkey settings
for it (see the options above). The admin web trusts `X-Forwarded-For` and `X-Forwarded-Proto` from the loopback address only, so the
proxy has to overwrite them with the address and the scheme of the connection it received (for redirect and WebAuthn origin checks and
request logging; credential throttling uses `ledger.admin.lockout.global-delay` and never locks per client address). Long-lived MCP connections (Streamable
HTTP) need a timeout of the proxy that is long enough. The certificate, its renewal and the firewall are the operator's too.

The MCP server also serves the file transfers of the attachment commands, `GET /attachments/download`, `GET /attachments/upload-chunk` and
`POST /attachments/upload-chunk`, the one of an agent without `ledger-cli`, `PUT /attachments/upload-chunk` (a whole file), and of the test result files of `tests-upload`, `GET /tests/ingest-chunk` and `POST /tests/ingest-chunk`
(a `multipart/form-data` chunk of at most about 272 KiB). Their credential is a short-lived signed ticket in the
header `X-Veridger-Download` or `X-Veridger-Upload`, not the bearer token, so the proxy, tunnel or access gateway in front of the server
has to pass exactly these requests to the MCP server **without asking the client for a user sign-in** and with the headers unchanged,
while the other paths may stay behind whatever authentication the operator wants; with OAuth turned on, the paths of the next paragraph are
exceptions too. The server refuses a request without a valid ticket with `403`.
See [attachments](mcp.md).

With OAuth turned on (`ledger.mcp.oauth.enabled`), remote MCP clients sign in through OAuth on their own, so the proxy also passes these
paths of the MCP server's host name to the MCP server **without asking the client for a user sign-in**, with the `Authorization` header
unchanged: `/mcp`, `/.well-known/oauth-protected-resource` and the paths below it, `/.well-known/oauth-authorization-server`,
`/.well-known/jwks.json`, `/oauth/token`, `/oauth/revoke`, and `/oauth/register` when `ledger.mcp.oauth.dcr-enabled` is on. The MCP
server checks the bearer token or OAuth access token of every request to `/mcp` itself and answers a request without one with `401`.
The scheme and host name of these paths are those of `ledger.mcp.oauth.public-url`. On the admin web, `/oauth/authorize` and the consent
pages are opened only by the owner's browser, so they may stay behind the operator's sign-in like the rest of the admin web; the admin
web asks the owner to sign in as well. The steps are in [Connect a remote MCP client](remote-mcp-clients.md). When projects use CI
upload tokens or OIDC exchange, the proxy also passes `/api/ci/*` without asking for a user sign-in, with the `Authorization` header
unchanged (the MCP server checks the CI bearer credential or OIDC JWT on every request and rejects CI credentials on `/mcp` and `/oauth/*`).

### Windows: a personal PC or a server

Run in an elevated prompt. The script takes its arguments in this order, and the services are registered with WinSW, the way
Spring Boot's documentation describes for Windows services; you obtain the WinSW executable yourself, as you do the JDBC driver,
and the installer neither bundles nor downloads it. It has to be one of the executables of WinSW 2.12.0 (the version the service
definitions are written for, from https://github.com/winsw/winsw/releases/tag/v2.12.0; `WinSW-x64.exe` on a 64-bit Windows). WinSW
is not signed, so the installer takes only a file whose SHA-256 is one of these and refuses every other file:

| File | SHA-256 |
|---|---|
| `WinSW-x64.exe` | `05b82d46ad331cc16bdc00de5c6332c1ef818df8ceefcd49c726553209b3a0da` |
| `WinSW-x86.exe` | `0c21327463a43a61f2efb227ec4afd2467fde91618cc725148c1099001ca91ae` |
| `WinSW.NET461.exe` | `b5066b7bbdfba1293e5d15cda3caaea88fbeab35bd5b38c41c913d492aadfc4f` |
| `WinSW.NET4.exe` | `923111c7142b3dc783a3c722b19b8a21bcb78222d7a136ac33f0ca8a29f4cb66` |
| `WinSW.NET2.exe` | `136ee80eb6493f45310716ab764bf958716f2f1ace00d920d45f60e792a24812` |


| Argument | Meaning |
|---|---|
| `--java <java-exe>` | required (`--java <java-exe>` first for positional usage, or `--java=<java-exe>` with named flags such as `--jars=<dir>` and `--non-interactive`): the `java.exe` that runs the installer and with which the services are registered; the `PATH` is not searched for a Java. A path with a space is put in quotes (see Paths that are refused) |
| `[--stdin]` | optional, and only right after `--java <java-exe>`: read the passwords from standard input instead of the terminal (first the application account, only while its password is not stored, then the DDL account), as `install.sh --stdin` does; the other arguments keep their order |
| `<jars-dir>` | the directory that holds the four jars |
| `<winsw-exe>` | an executable of WinSW 2.12.0 (see above) |
| `<driver-jar>` | the JDBC driver jar |
| `<driver-class>` | the driver class |
| `<ddl-account>` | the DDL account |
| `<app-account>` | the application account |
| `"<jdbc-url>"` | the JDBC URL, in quotes |
| `"<name>"` | optional, in quotes: the name of the instance, default `veridger` |
| `"<more options>"` | optional, in quotes, after the name: more options of `render-deploy`, for example the host names of a server |

```bat
deploy\install.cmd --java "C:\Program Files\Java\jdk-25\bin\java.exe" dist <winsw-exe> <driver-jar> <driver-class> <ddl-account> <app-account> "<jdbc-url>"
```

A server that is reached from outside adds the host name of each service and puts a reverse proxy that you have prepared in front of the
two loopback ports (see Reaching the servers from outside):

```bat
deploy\install.cmd --java "C:\Program Files\Java\jdk-25\bin\java.exe" dist <winsw-exe> <driver-jar> <driver-class> <ddl-account> <app-account> "<jdbc-url>" "veridger" "--mcp-host=<mcp-host> --admin-host=<admin-host>"
```

The installer runs the Java of `--java` for every step and registers the services with it; it never takes a Java from the `PATH`: it runs with administrator rights, so what it runs comes only from places that administrators alone can change. Give `--java` first, every time (also with `--download`).

The path has to be an existing `java.exe` file at an absolute drive path with no refused characters or reparse points on the file or any ancestor; `install.cmd` checks those before staging anything. Native batch tooling does not parse localized ACL principal names, so you are responsible for installing the JDK in a directory that only administrators can change (for example below `C:\Program Files`, not under a user profile or a world-writable folder).

Before any jar runs, the installer creates a staging folder (in `%SystemRoot%` when elevated, in `%LOCALAPPDATA%` when non-elevated), protects it with `icacls.exe` (dropping inheritance and granting only SYSTEM and Administrators, plus the current user SID when non-elevated; between `mkdir` and `icacls.exe` this folder has the rights of its parent for a moment, so the files go into a second folder that is made inside it once it is protected), copies the release files (the jars, the host updater, `SHA256SUMS` and its signature), WinSW and the JDBC driver without following reparse points, checks the signature (`OpenSSH\ssh-keygen.exe`) and every digest (`certutil.exe`) including WinSW 2.12.0 inside that folder, and hands off only the verified copies to `ledger-server-tool.jar install`; it removes the folder when it ends, whether it succeeded or not. The services find the copies in `C:\ProgramData\<name>`, which `prepare-host` restricts to SYSTEM and Administrators.

The JDBC driver is yours: no signature of Veridger covers it, and you are responsible for where it comes from. The installer refuses a driver that is a link or junction or whose file name has a character other than letters, digits and `. _ + -`, and prints the SHA-256 of the copy it installs (`The JDBC driver <name> that is installed has SHA-256 <digest>.`). Compare that value with the SHA-256 that the publisher of the driver gives, or with the digest that `Get-FileHash -Algorithm SHA256 <file>` shows on a computer you trust for a copy you downloaded there over HTTPS from the publisher; if they differ, uninstall and install again with the right file.

#### Known limits of the Windows installer

- **Jars you built yourself are not checked.** A jars directory without `SHA256SUMS` and its signature is installed as it is (a build of your own is not signed). Build into, or copy the jars to, a folder that only administrators can change before you run the installer, or install a signed release (`--download`, or a jars directory with the files of a release).
- **The installer itself runs from where it is.** `install.cmd` reads itself while it runs, so a copy in a folder that programs of your user without administrator rights can change (the Downloads folder, the desktop) is only as safe as that folder. Put `install.cmd` and `veridger-updater.cmd` in a folder that only administrators can change (for example a new folder below `C:\Program Files`) and run them from there.
- **Only NTFS local drives are supported.** Installation on ReFS, FAT or exFAT drives and on drives made with `subst` is not supported. The installer relies on what NTFS local drives give it: access control lists that restrict the folders and secrets, the refusal of links and junctions on the paths it uses, and the atomic replacement of files. It refuses a folder of the installation on a volume without access control lists (FAT, exFAT); it does not tell a ReFS or `subst` drive apart.
- **The service accounts are built-in or virtual ones.** `--service-account` takes `virtual`, `NT AUTHORITY\LocalService`, `NT AUTHORITY\NetworkService` or `LocalSystem` (which has every privilege on the computer). An ordinary account needs a password that the installer has no way to take, and a managed service account of a domain is prepared by the administrator of the domain; the installer sets up neither.
- **Some characters are refused in an argument.** `install.cmd`, `install-hook.cmd` and `veridger-updater.cmd` stop with `refused argument` when an argument is empty or too long, has one of `& | < > ^ % !`, has a quote inside, or ends with two backslashes. A single backslash at the end of a value is passed on as it is by `install.cmd` and `install-hook.cmd` (the list of `--hosts` may not end with one), while `veridger-updater.cmd` refuses it too. When the JDBC URL needs such a character, leave out `--jdbc-url` and answer the question of the installer.

For an interactive installation that downloads the release and verifies the signature of `SHA256SUMS` and every digest, run `deploy\install.cmd --java <java-exe> --download [vX.Y.Z|latest]` (the default is the release of the script). It uses native Windows system tools only (`curl.exe`, `OpenSSH\ssh-keygen.exe` from the optional OpenSSH Client feature, `certutil.exe`, `icacls.exe` and `whoami.exe`). The installer also registers the host updater script (`veridger-updater.cmd`) as a Scheduled Task for Admin Web updates.

#### Paths that are refused

The home of the installation (`--home` of `render-deploy` and `prepare-host`, which `install.cmd` sets to `C:\ProgramData\<name>`) and the path of the Java (`--java`) are written into the definitions of the services (an XML file, YAML settings, a command line), so they are held to a list of characters: a drive letter, then names made of letters of any script (a folder of Korean letters, `café`), combining marks, digits, parentheses and `. _ + -`; the path of the Java may also have spaces in its names (as in `Program Files (x86)`). So the names of `C:\Program Files (x86)\Java\jdk-25\bin\java.exe` and `C:\Program Files\자바\jdk-25\bin\java.exe` are accepted (the accounts that may change the file are checked as well, see above). Every other character is refused, and none of them is escaped to make it pass: a quote, `'`, `%`, `&`, `|`, `^`, `$`, `!`, `;`, `<`, `>`, a backtick, `=`, `,`, `#`, braces and brackets, a backslash inside a name, a line end and the invisible characters of Unicode (a zero width space, the right-to-left override) would each need a different escape in the XML of the service, in the YAML, in the command line of the service, in `cmd.exe` and in PowerShell, or are read there as syntax (`%` is expanded by `cmd.exe`, `&` and `|` end a command, `$` and the backtick are read by PowerShell). A path with such a character is refused by `render-deploy --check`, which the installer runs first, while nothing has been changed; `install.cmd` checks `--java` with the same list before anything else. The home of an installation has no space (the service gets its arguments as one command line); use a folder without one. The XML of the service escapes `& < > " '` anyway, so a value that came from anywhere else would still leave the file well-formed. The Linux installer takes the same names for the path of the Java (without a space).

#### Automatic PostgreSQL schema updates

Run the current installer once with `--pg-dump=<path>`, the absolute path of `pg_dump` on Linux or of `pg_dump.exe` on Windows. Use a client from the database server major version and a single-host PostgreSQL JDBC URL with a database name. The URL can include `sslmode`. The installer uses the supplied database owner credential to set up the database and stores it in an updater-only directory. Existing installations also need this one-time setup. Re-run it after changing the endpoint, schema, or owner credentials.

For an update within the current major version, the admin web first reads the schema version that the release needs from its signed `SHA256SUMS`. It refuses the update when the host is not set up for schema updates and that version is newer than the installed one. The host compares the migrations packaged in the installed and verified release JARs. It stops both services for a schema change, makes a custom-format database backup, applies the new migrations and application grants, and starts and checks both services. Backups are kept in `/opt/<name>/backup-*` on Linux and `C:\ProgramData\<name>\lib\backup-*` on Windows.

If an update fails after migration begins, the recovery marker `.schema-update-in-progress` in the installation's JAR directory points to the backup and the target version. Examine `backup.log` and `migration.log` there. Recover either by completing the target migration and verifying both services, or by restoring the dump to a compatible database and restoring the matching JARs. Remove the marker only after the database and applications are running a consistent version. Major-version upgrades still use the documented installation procedure.

Everything lives in `C:\ProgramData\<name>`. Each service runs as its own virtual account, `NT SERVICE\<name>` for the MCP server
and `NT SERVICE\<name>-admin` for the admin web (an installation made with another account keeps it, and
`--service-account=<account>` can name one built-in account for both), restarts after a failure (the WinSW configuration), and
writes its logs to the `logs` folder. `prepare-host` closes the folders to every account but SYSTEM and Administrators and gives
the services their access in the same step (Java, with ACLs):

While the installer or the host updater replaces files, the two services are disabled so that a restart after a failure
cannot start one of them in between; they get their start type back when the run ends. If a run is ended from outside and
leaves them disabled, run the installer again.

| Folder | MCP server | Admin web |
|---|---|---|
| `lib`, `lib\run`, `etc`, `etc\drivers` | read and run | read and run |
| `etc\driver-state` | read | change |
| `etc\update` | none | change |
| `logs` | change | change |
| `data` | change | pass through |
| `data\attachments` | change | read |
| `attachment-keys`, `etc\secrets\common` | read | read |
| `etc\secrets\mcp` | read | none |
| `etc\secrets\admin` | none | read |

The services also list the installation folder itself, an entry that no file or folder below inherits: Java resolves the path
of a program by listing every folder above it. A folder whose permissions Veridger writes takes none from the folders above
it, so a change of permissions that you make higher up (with `icacls`, for example) does not reach into it; an installation
made before 18.4.0 gets this when the installer runs on it again.

The folder of the OAuth signing keys is the MCP server's alone. With one account for both services, that account has the wider
right of each row. A virtual account exists only while its service is registered, so the installer registers both services
(without starting them) before it gives them the files, and removes what it registered when the run fails.

**Change an installation to virtual accounts.** Run the installer again with the same options and `--service-account=virtual`.
It stops the services, replaces in every file of the installation the entries of the former account by those of the two new ones
(also in an attachment or key folder outside the home that the settings name), and starts the services again. A run that fails
puts the accounts and the ACLs back and starts the services as they ran before; when the same run also raised the database
schema, the new program and accounts stay and the services stay stopped (see [operations](operations.md)). Without the option a
run keeps the accounts and says in one line how to change them. The host updater keeps the accounts. If the change is cut off
partway (the computer restarts, or the installer is closed), run the installer again: once the change has reached the program folder,
it finishes it also without `--service-account`, and the same options work in every case. Only the installer changes the accounts:
`prepare-host` and `render-deploy`, run by hand, refuse an account other than the installed one. After the change the MCP server's
account owns the folder of the OAuth signing keys (`prepare-host --regrant` sets this too).

The secrets are the installing user's: the folder of the secrets, its folders of the uses, the folder `attachment-keys` of the home and each secret made in
them are created with an ACL for the installing user (everything) and for the services that read them (read only), and for nobody else, except that
the three folders of the uses and the secrets in them can also be read by `SYSTEM` (the folder of the secrets itself, the attachment keys and
the signing keys cannot), so the
services read them and the accounts the agents run as cannot. Nothing is handed over to the services (the installing user stays the owner and
only a folder that a service has closed, such as the one of the signing keys, is taken with `takeown.exe` and given back by a
change of the accounts, its rollback and `prepare-host --regrant`), so the owner commands of `ledger-server-tool` keep working for the installing user, and a re-run of the
installer finds everything as it was; run it again as the same user (the personal edition has one user). The admin web is where the
owner works too (see Admin web: sign in with a passkey or OpenID Connect, and register the first passkey with `passkey-code`). On a
personal PC open the admin web at `http://localhost:8865` (the port is `--admin-port=<n>`): the admin web sets a `Secure` session
cookie, which the major browsers accept from `localhost` because they treat it as a secure context, and a passkey works on `localhost`
without HTTPS.

### First setup

The installers call `setup`, and you run it yourself after an upgrade or against a database that you prepared by hand. A new ledger
has to start with some data, so `ledger-server-tool` carries a seed bundle: the text files `issue-categories.tsv` and
`install-defaults.properties` in `ledger-seed/src/main/resources/org/veridger/seed`, which the build packs into `ledger-server-tool.jar` as they are.
`ledger-server-tool` reads them from its class path when a command first needs them and checks every line; a missing file or a bad line stops
the command with `SEED_UNAVAILABLE` before the database is touched. The seed holds the 14 default issue categories (code, Korean and
English name and description) and the defaults of an installation (the instance name and the two ports); it holds no secret. Reading
the seed needs no database driver and no temporary file: the ledger is always kept by the database system that you install, and
`ledger-server-tool.jar` carries no JDBC driver. The registration of an H2 driver, or of a JDBC URL of H2, is refused by `driver-register`
and by the driver page of the admin web.

`setup [--owner-account=<account>] [--app-account=<account>] [--stdin]` takes the options of `migrate` and does four things in this
order:

1. It migrates the schema exactly as `migrate` does, and applies the grants of the application account.
2. It checks, over a connection of the application account, that this account can use the schema. Passing `--app-account=<account>`
   to `migrate` or `setup` grants that privilege together with the table rights. When it is missing, `setup` stops with exit code `3`,
   names the account, and tells you to run `setup --app-account=<account>` (or `migrate --app-account=<account>`). Nothing else has been
   changed at that point; run `setup` again after that step, and it continues where it stopped.
3. It adds the codes of the seed that the ledger does not have yet, through the service of `code-set` and of the admin web, so that
   the code revision and the owner's audit trail are kept. A code that exists is never changed: a code that you renamed or retired
   stays as you left it.
4. It compares the seed with the database by the number of codes and by their SHA-256 digest, and prints the report. Running `setup`
   again changes nothing and prints the same report; a code of yours that differs from the seed is counted as changed and is kept.

The defaults of an installation are written in one place, `install-defaults.properties` of the seed bundle. `render-deploy` and `prepare-host` take the name
and the ports from it when an option is not given, and the installers ask for them with `install-default <name>` (`instance-name`,
`mcp-port` or `admin-port`), so no script holds a second copy.

### How the servers start

Once the services of an installation run and are healthy, the installer extracts each server program (the MCP server, the admin
web and `ledger-server-tool`) and makes an [AOT cache](https://docs.spring.io/spring-boot/reference/packaging/aot-cache.html) for it
with a training start on the host, which uses the settings of the installation and stops before a server would serve. On Linux the training starts of the services run as the service account. **The caches are
used from the next start on**: the services are not restarted for them, and until then they run from the jars. Making them takes a
minute or two, during which the services serve. In `<lib>` (Linux `/opt/<name>`, Windows `<home>\lib`):

| Path | What it is |
|---|---|
| `<program>.jar` | the release jar, unchanged: signatures, versions and backups are those of this file |
| `run/<program>/<digest>-<id>/` | the extracted copy of that jar and its cache `app.aot` |
| `run/<program>.args` | the Java [argument file](https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html) that the service starts with |

The services run `java ... @<lib>/run/mcp.args ...`. A command of the server starts faster the same way:
`java @<lib>/run/server-tool.args <command>`; `java -jar <lib>/ledger-server-tool.jar <command>` keeps working. The services can
read the folder `run` and cannot write it.

- **Disk.** About 160 MB for each of the three programs, and twice that while an update runs.
- **When it is made.** At every run of the installer and at every update of the host updater, after the services are healthy; the
  updater records its success first. A training start that fails is warned of and fails neither; the program then starts from its
  jar. So does a program whose cache was not finished because the run was stopped. A service also gets no cache where the driver,
  the settings or the secrets that its training start reads cannot be looked at or can be changed by another account; the warning
  names the path, and running the installer again helps only after that is put right.
- **The updater on Windows.** It runs as `SYSTEM`, which reads the three folders of the secrets for the training starts. An installation
  made by an earlier release gets that read when the installer of this release runs on it. Until then an update starts the new jars
  without a cache, more slowly, and warns.
- **A new Java.** A JVM does not use a cache of another Java release: the server starts, more slowly, and the log says why. Run the
  installer again to make the caches anew.
- **Do not replace a jar by hand.** The services would go on running the extracted copy of the earlier one. Run the installer, or
  `prepare-host`, which points the argument files back at the jars.
- **An installation from before 18.4.0** gets this by running the installer once again: the update to 18.4.0 is done by the updater
  of the earlier release, which replaces the jars alone.

### After the installation

1. Check the MCP server with `ledger-cli mcp-check`. On Linux run it as the account of the service, which has no home folder, with the
   data folder of the installation in its place; no other account can enter that folder. The installer ends with this command for
   the host:

   ```sh
   sudo -u veridger java -Duser.home=/var/lib/veridger -jar /opt/veridger/ledger-cli.jar \
     --ledger.secrets.instance=veridger mcp-check --url=http://127.0.0.1:8765/mcp
   ```

   Without a registered driver the MCP server stops and says why, and the admin web starts in a setup mode that offers only the login page, which tells you to register the driver with `ledger-server-tool driver-register`
   (without a database there is no passkey to sign in with, so the driver page of the admin web is a console page).
2. Set up the owner side: `project-add` and `code-set`. On Linux run
   `ledger-server-tool` as the service user, for example `sudo -u <name> java -jar /opt/<name>/ledger-server-tool.jar --ledger.secrets.instance=<name> project-add ...`.
3. Install the client hooks (see Client hooks). On each client PC run `java -jar <plugin>/lib/ledger-client-hook.jar host-key ledger` (the last word is the name the host uses for this MCP server); it creates the host key of the PC account and prints three lines. Register them on this server, the way you ran `project-add`: `java -jar ledger-server-tool.jar host-key-register work-pc "<the three lines>" <fingerprint>`, where `<fingerprint>` is the value the PC showed. Until the key is registered, the writes and `ledger_whoami` of that PC return `ATTESTATION_SIGNATURE_INVALID`.
4. Issue session grants directly with `grant` or on the grants page of the admin web. The host key proves the PC; the grants decide what each session may do.

When you upgrade a server whose clients still send the plain `<vendor>:<session-id>` (hooks before the signed form), update the server first: `migrate` applies the schema that holds the host keys. Then update the hook JARs, and then register the host key of each PC as above. Until then the older hooks are refused with `ATTESTATION_UNSIGNED`. Existing history and grants are unchanged. The tolerance of the clock between a PC and the server is `ledger.attestation.window` (default 5 minutes).

`migrate` applies the files `V{n}__*.sql` in order and records every attempt, with the SHA-256 of the file, in the table
`schema_history`: one row for each attempt of a version, with the columns `version`, `attempt`, `script`, `digest`, `applied_at` and
`outcome` (`SUCCEEDED` or `FAILED`). An attempt is one transaction. It starts by inserting its own row as `FAILED` and ends by turning that
one row to `SUCCEEDED`; if the file fails, the attempt is rolled back, the row stays `FAILED`, and the next run tries the version again as
the next attempt without changing or deleting the earlier rows. Two `migrate` runs at the same time are safe: the second waits in the
database for the first and then skips what the first has applied. A file that was changed after it was applied stops `migrate` before it
applies anything, and every process at start; no row is added for it. For now the database must be PostgreSQL, and it must use the encoding UTF-8:
`migrate` checks the product name and the version of the connection and proves the encoding with a probe query before it changes anything.

The ledger does not use Flyway: it records each attempt and its digest itself, as described above. And the ledger migrates by this explicit command and not when a server
starts, because the servers never hold the password of the DDL account: a server only checks the schema at start and, when files are
pending, refuses to start and names `ledger-server-tool migrate`, so a server that is taken over cannot change the schema.
