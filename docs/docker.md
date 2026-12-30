# Run Veridger with Docker and Compose

[한국어](docker.ko.md) · [Documentation index](guide.md)

Use this guide to build the Veridger container image and run `mcp-server`, `admin-web`, `migrate`, `server-tool`, and `cli` alongside PostgreSQL 18 on a Linux host. Both servers bind to `127.0.0.1` only inside the JVM (there is no setting to change this), so `deploy/docker/compose.yaml` uses host networking for the Veridger containers and publishes PostgreSQL on `127.0.0.1` only. For non-container Linux and Windows host installations, see [installation and configuration](installation.md).

## Before you begin

- A Linux host with Docker Engine and Docker Compose v2. On Docker Desktop (Windows or macOS), host networking does not match a native Linux loopback interface, so use the Linux host deployment for Compose services.
- A reverse proxy on the same host that terminates TLS and passes requests to `127.0.0.1:8765` (MCP server) and `127.0.0.1:8865` (admin web), as described in [Reaching the servers from outside](installation.md#reaching-the-servers-from-outside).
- A JDBC driver JAR obtained from your database publisher. The image bundles no JDBC driver.
- OpenSSL or another generator for random secrets of at least 16 characters.

## 1. Build the container image

The root `Dockerfile` builds `ledger-mcp-server.jar`, `ledger-admin-web.jar`, `ledger-server-tool.jar`, and `ledger-cli.jar` in a multi-stage build and copies them into a minimal runtime image running as non-root UID/GID `10001`.

```sh
docker build \
  --build-arg VERIDGER_VERSION=18.3.0 \
  --build-arg VERIDGER_REVISION="$(git rev-parse HEAD)" \
  --build-arg VERIDGER_CREATED="$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
  -t veridger:18.3.0 .
```

The `Dockerfile` pins the digest of its three base images, so the same commit always builds on the same layers: the JDK image that builds (`JDK_IMAGE`), the Node.js image (`NODE_IMAGE`) whose Node.js and npm bundle the pages of the admin web and reach no layer of the finished image, and the JRE image that runs (`JRE_IMAGE`). To take a newer patch of a base image, read its current digest with `docker buildx imagetools inspect eclipse-temurin:25-jre-noble` and replace the default in the `Dockerfile`, or pass it for one build with `--build-arg JDK_IMAGE=eclipse-temurin:25-jdk-noble@sha256:<digest>` and `--build-arg JRE_IMAGE=eclipse-temurin:25-jre-noble@sha256:<digest>` (and `--build-arg NODE_IMAGE=node:24-bookworm-slim@sha256:<digest>` for Node.js).

The build downloads the packages of Gradle and of npm from the public repositories. To take them from a Nexus mirror of your own, set the variables below in your shell and pass them as build secrets, which no layer and no history of the image holds. Gradle uses the repositories `maven-public` and `gradle-plugins` of the mirror, and npm the repository `npm-group`. Add `--build-arg NEXUS_MIRROR_REQUIRED=true` to stop a build that would go around the mirror. The base images and the Gradle distribution do not come from the mirror.

```sh
docker build \
  --build-arg VERIDGER_VERSION=18.3.0 \
  --build-arg VERIDGER_REVISION="$(git rev-parse HEAD)" \
  --build-arg VERIDGER_CREATED="$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
  --secret id=NEXUS_MIRROR_URL,env=NEXUS_MIRROR_URL \
  --secret id=NEXUS_MIRROR_USER,env=NEXUS_MIRROR_USER \
  --secret id=NEXUS_MIRROR_PASSWORD,env=NEXUS_MIRROR_PASSWORD \
  -t veridger:18.3.0 .
```

**Check:** confirm the image user is `10001:10001` and all four JARs are present and read-only (`0444`).

```sh
docker run --rm --entrypoint sh veridger:18.3.0 -c 'id && ls -l /opt/veridger/lib'
```

## 2. Prepare directories, configuration, and file-based secrets

Never pass secret values on command-line arguments, in `.env`, or in `JAVA_OPTS`. `ledger-server-tool` and `ledger-cli` refuse secrets on the command line, and Compose mounts secrets strictly as files under `/run/secrets/`. Each service imports only the secret trees it needs:

| Secret file in `./secrets` | Mounted target | Read by |
|---|---|---|
| `postgres_password` | `/run/secrets/postgres_password` | `postgres` |
| `db_owner_password` | `/run/secrets/db_owner_password` | `migrate` (via stdin) |
| `ledger.jdbc.password` | `/run/secrets/common/ledger.jdbc.password` | `migrate`, `mcp-server`, `admin-web`, `server-tool`, `cli` |
| `ledger.mcp.token` | `/run/secrets/mcp/ledger.mcp.token` | `mcp-server`, `server-tool`, `cli` |
| `ledger.admin.token` | `/run/secrets/admin/ledger.admin.token` | `admin-web` |
| `ledger.admin.agent-token` | `/run/secrets/admin/ledger.admin.agent-token` | `admin-web` (must equal `ledger.mcp.token` and differ from `ledger.admin.token`) |

1. Copy the non-secret Compose environment template and create the host configuration and secret directories inside `deploy/docker`:

   ```sh
   cd deploy/docker
   cp .env.example .env
   install -d -m 0755 config config/drivers
   install -d -m 0700 secrets
   ```

   The containers run as UID/GID `10001` and read `config` as other users of the host, so both folders are open for reading. They hold no secret; the secrets stay in `secrets`, which is closed.

   Edit `.env` to set `VERIDGER_IMAGE=veridger:18.3.0` if you built locally, or pin a published digest from `ghcr.io/jaeseongs95/veridger`. Compose stops when `VERIDGER_IMAGE` is not set. The published tags `latest` and `<major>.<minor>` move only to a newer release, so pin the full version with its digest in production.

   Before you use a published image, check that the release workflow of this repository built it. The signed provenance is stored in the registry beside the image, so `--bundle-from-oci` reads it from there:

   ```sh
   gh attestation verify oci://ghcr.io/jaeseongs95/veridger:18.3.0 --repo jaeseongs95/veridger --bundle-from-oci
   ```

2. Place your JDBC driver JAR in `config/drivers/` (for example `config/drivers/postgresql.jar`) and verify its SHA-256 against your publisher's digest. Make it readable for the containers: `chmod 0644 config/drivers/*.jar`.

3. Create `config/application.yaml`, `config/mcp.yaml`, `config/admin.yaml`, and an empty `config/local.yaml` so Docker mounts regular files rather than directories, and make them readable for container UID `10001`: `touch config/local.yaml`, then `chmod 0644 config/*.yaml`. Adjust host names, ports, and accounts to match `.env` and your reverse proxy:

   ```yaml
   # config/application.yaml
   ledger:
     jdbc:
       url: "jdbc:postgresql://127.0.0.1:5432/veridger"
       username: "veridger_app"
     schema:
       name: "veridger"
     attachments:
       directory: "/var/lib/veridger/attachments"
       key-directory: "/var/lib/veridger/keys"
   ```

   ```yaml
   # config/mcp.yaml
   server:
     port: 8765
   ledger:
     mcp:
       allowed-hosts:
         - "127.0.0.1"
         - "localhost"
   ```

   ```yaml
   # config/admin.yaml
   server:
     port: 8865
   ledger:
     admin:
       allowed-hosts:
         - "127.0.0.1"
         - "localhost"
       driver-file: "/etc/veridger/driver-state/jdbc-driver.yaml"
       driver-directory: "/etc/veridger/drivers"
       mcp:
         health-url: "http://127.0.0.1:8765/healthz"
       update:
         enabled: false
   ```

   For remote reverse-proxy access, add the proxy host name to `ledger.mcp.allowed-hosts` and `ledger.admin.allowed-hosts`, and configure `ledger.attachments.transfer.url` or `ledger.mcp.oauth.*` as documented in [configuration](installation.md#configuration) and [remote MCP clients](remote-mcp-clients.md). When turning on `ledger.mcp.oauth.enabled`, set `ledger.mcp.oauth.key-directory` to `/var/lib/veridger/oauth-keys`.

4. Create the secret files without trailing shell history leaks and set ownership so UID `10001` can read Veridger secrets on standalone Docker Compose:

   ```sh
   (
     umask 077
     openssl rand -base64 32 > secrets/postgres_password
     openssl rand -base64 32 > secrets/db_owner_password
     openssl rand -base64 32 > secrets/ledger.jdbc.password
     openssl rand -base64 32 > secrets/ledger.mcp.token
     openssl rand -base64 32 > secrets/ledger.admin.token
     cp secrets/ledger.mcp.token secrets/ledger.admin.agent-token
   )
   sudo chown 10001:10001 \
     secrets/db_owner_password \
     secrets/ledger.jdbc.password \
     secrets/ledger.mcp.token \
     secrets/ledger.admin.token \
     secrets/ledger.admin.agent-token
   chmod 0400 secrets/*
   ```

**Check:** confirm `secrets/` contains all six regular files with mode `0400` and no password appears in `.env` or `config/*.yaml`.

## 3. Bootstrap PostgreSQL, driver registration, and initial setup

1. Start PostgreSQL only and wait until it reports healthy:

   ```sh
   docker compose up -d postgres
   docker compose ps postgres
   ```

2. Create the two database roles (`veridger_owner` for DDL and `veridger_app` for runtime DML) with your PostgreSQL administration tool, and make `veridger_owner` the owner of the UTF-8, UTC database `veridger` that Compose created; `setup` stops with `SCHEMA_DATABASE_NOT_OWNED` otherwise. Match the passwords in `secrets/db_owner_password` and `secrets/ledger.jdbc.password`. Do not pass passwords as command-line literals.

3. Register the JDBC driver JAR into the `veridger-driver-state` volume:

   ```sh
   docker compose --profile server-tool run --rm server-tool \
     driver-register \
     --jar=/etc/veridger/drivers/postgresql.jar \
     --class=org.postgresql.Driver
   ```

4. Run `setup` once on a fresh database to apply migrations, grant table privileges, seed the 14 default issue categories, and generate the initial attachment key inside `veridger-keys`. Mount `config/local.yaml` or run `attachments-key-create` and write the printed key ID into `config/local.yaml`:

   ```sh
   docker compose --profile server-tool run --rm \
     -v "$(pwd)/secrets/db_owner_password:/run/secrets/db_owner_password:ro" \
     -e VERIDGER_CLI_STDIN_FILE=/run/secrets/db_owner_password \
     server-tool setup \
     --owner-account=veridger_owner \
     --app-account=veridger_app \
     --stdin
   ```

   If `setup` stops because `config/local.yaml` is mounted read-only when recording `ledger.attachments.active-key-id`, copy the printed key ID into `config/local.yaml` as `ledger.attachments.active-key-id: '<key-id>'` and re-run the command to verify.

The service `server-tool` runs the commands of the server, and `cli` the ones of the client, such as `mcp-check`. Through 18.x, `cli` still runs the commands of the server as well and prints a deprecation warning.

**Check:** confirm `driver-register` printed the registered SHA-256 and `setup` exited with status `0`.

## 4. Start the stack and verify health

Start `migrate` (one-shot), `mcp-server`, and `admin-web`. Both servers wait until `postgres` is healthy and `migrate` exits with status `0`.

```sh
docker compose up -d
docker compose ps
```

Verify both read-only `/healthz` endpoints on loopback and test the MCP endpoint with `cli mcp-check`:

```sh
curl -fsS --max-time 5 http://127.0.0.1:8765/healthz
curl -fsS --max-time 5 http://127.0.0.1:8865/healthz
docker compose --profile cli run --rm cli mcp-check --url=http://127.0.0.1:8765/mcp
```

**Check:** both `/healthz` probes return HTTP `200` with `UP`, and `docker compose ps` shows `mcp-server` and `admin-web` as `healthy` and `migrate` as `Exited (0)`.

## 5. Back up and restore container volumes

Follow the two-part backup separation from [Back up and restore](operations.md#back-up-and-restore):

| Volume | Mounted path | Backup rule |
|---|---|---|
| `veridger-pgdata` | `/var/lib/postgresql` | Include in **Data backup** (use a database dump for consistency) |
| `veridger-attachments` | `/var/lib/veridger/attachments` | Include in **Data backup** together with the database dump |
| `veridger-driver-state` | `/etc/veridger/driver-state` | Include in **Data backup** with `config/*.yaml` and `secrets/` |
| `veridger-keys` | `/var/lib/veridger/keys` | Back up **separately** in the **Key backup** on a different medium and access policy |
| `veridger-oauth-keys` | `/var/lib/veridger/oauth-keys` | **Exclude** from every database backup; a missing key is regenerated on startup while database public keys continue verifying issued tokens |

Record the image digest, schema version, and `ledger.attachments.active-key-id` value (from `config/local.yaml`) with each data backup. Never archive `veridger-keys` or `veridger-oauth-keys` alongside `veridger-pgdata` or `veridger-attachments`.

After rotating keys with `attachments-key-create`, copy the new file from `veridger-keys` to the separate key backup before updating `ledger.attachments.active-key-id` in `config/local.yaml`. After restoring both parts into an isolated stack, run:

```sh
docker compose --profile server-tool run --rm server-tool attachments-check
```

**Check:** `attachments-check` reports zero missing or damaged attachments.

The image also holds both servers and `server-tool` extracted, with an
[AOT cache](https://docs.spring.io/spring-boot/reference/packaging/aot-cache.html) from a training start at build time, so they
start sooner; the servers have no database then, so their caches cover the start only as far as that. A new image brings its own
caches.

## 6. Upgrade and roll back

Host self-updates are disabled in Compose (`LEDGER_ADMIN_UPDATE_ENABLED=false`). Upgrade by changing the pinned image digest or tag:

1. Back up the database dump, `veridger-attachments`, `config/`, and `secrets/` (and verify the separate `veridger-keys` backup is up to date).
2. Update `VERIDGER_IMAGE` in `.env` to the new release tag or digest and pull it:

   ```sh
   docker compose pull mcp-server admin-web migrate
   ```

3. Restart the stack so `migrate` runs before the new servers start:

   ```sh
   docker compose up -d
   ```

4. Check the health endpoints and `mcp-check`.

To roll back a failed update that did not apply irreversible schema changes, restore the previous `VERIDGER_IMAGE` value in `.env` and run `docker compose up -d`. If a schema migration already changed the database, stop `mcp-server` and `admin-web`, restore the pre-upgrade database dump and matching `veridger-attachments`, revert `VERIDGER_IMAGE`, and start the stack again.

**Check:** `docker compose ps` shows both servers `healthy` on the target version and `curl -fsS http://127.0.0.1:8765/healthz` and `8865/healthz` return HTTP `200`.

## Troubleshooting

| Symptom | What to check |
|---|---|
| `migrate`, `mcp-server`, or `admin-web` cannot read `/run/secrets/*` | On standalone Docker Compose on Linux, confirm host secret files are owned by UID/GID `10001:10001` with mode `0400` and parent directories allow traversal. |
| Container stops with `ARTIFACT_KEY_MISSING` | Confirm `config/local.yaml` sets `ledger.attachments.active-key-id` and the matching 32-byte key file exists in `veridger-keys`. |
| MCP server stops with `OAUTH_KEY_STORAGE_UNSAFE` | Confirm `/var/lib/veridger/oauth-keys` is a regular directory (no symbolic links) owned by `10001:10001` with mode `0700`. |
| `driver-register` fails or servers report missing driver | Confirm that the JAR is in `config/drivers/`, that `config` and `config/drivers` have mode `0755` and the JAR has mode `0644`, and that `veridger-driver-state` is mounted read-write on `admin-web` and `server-tool`. |
| Cannot connect to `127.0.0.1:8765` or `8865` from the host | Confirm Compose runs on a native Linux host with `network_mode: host`, because both servers bind strictly to `127.0.0.1`. |
| `config/local.yaml` appears as a directory | Stop the stack, remove the auto-created empty directory, create a regular file with `touch config/local.yaml`, and start again. |
| `VERIDGER_CLI_STDIN_FILE` rejected by entrypoint | Mount the file directly under `/run/secrets/` as a readable regular file (not a symbolic link). |
