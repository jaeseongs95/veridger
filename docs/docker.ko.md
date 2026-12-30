# Docker 및 Compose로 Veridger 실행

[English](docker.md) · [문서 목차](guide.ko.md)

이 안내서는 Linux 호스트에서 Veridger 컨테이너 이미지를 빌드하고 PostgreSQL 18과 함께 `mcp-server`, `admin-web`, `migrate`, `server-tool`, `cli`를 실행하는 방법을 설명합니다. 두 서버는 JVM 내부에서 `127.0.0.1`에만 바인딩하므로(바꿀 수 있는 설정 없음), `deploy/docker/compose.yaml`은 Veridger 컨테이너에 호스트 네트워크를 사용하고 PostgreSQL도 `127.0.0.1`에만 공개합니다. 컨테이너가 아닌 Linux·Windows 호스트 설치는 [설치와 설정](installation.ko.md)을 참조합니다.

## 시작하기 전에

- Docker Engine과 Docker Compose v2가 설치된 Linux 호스트. Docker Desktop(Windows·macOS)의 호스트 네트워크는 기본 Linux 루프백 인터페이스와 동작이 다르므로 Compose 서비스는 Linux 호스트에서 실행합니다.
- [밖에서 접근하기](installation.ko.md#밖에서-접근하기)대로 TLS를 종료하고 `127.0.0.1:8765`(MCP 서버)와 `127.0.0.1:8865`(관리 웹)로 전달하는 동일 호스트의 역방향 프록시.
- 데이터베이스 배포처에서 직접 받은 JDBC 드라이버 JAR. 이미지에는 JDBC 드라이버가 들어 있지 않습니다.
- 16자 이상의 무작위 비밀 값을 만들 OpenSSL 또는 동등한 도구.

## 1. 컨테이너 이미지 빌드

루트 `Dockerfile`은 멀티스테이지 빌드로 `ledger-mcp-server.jar`, `ledger-admin-web.jar`, `ledger-server-tool.jar`, `ledger-cli.jar`를 생성하고 비루트 UID/GID `10001`로 실행되는 최소 런타임 이미지에 복사합니다.

```sh
docker build \
  --build-arg VERIDGER_VERSION=18.3.0 \
  --build-arg VERIDGER_REVISION="$(git rev-parse HEAD)" \
  --build-arg VERIDGER_CREATED="$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
  -t veridger:18.3.0 .
```

`Dockerfile`은 베이스 이미지 세 개의 다이제스트를 고정하므로 같은 커밋은 언제나 같은 레이어 위에서 빌드됩니다. 빌드에 쓰는 JDK 이미지(`JDK_IMAGE`), 관리 웹 화면을 번들로 만드는 Node.js와 npm을 가져오는 Node.js 이미지(`NODE_IMAGE`, 완성된 이미지의 어느 레이어에도 남지 않습니다), 실행에 쓰는 JRE 이미지(`JRE_IMAGE`)입니다. 베이스 이미지의 새 패치를 받으려면 `docker buildx imagetools inspect eclipse-temurin:25-jre-noble`로 현재 다이제스트를 읽어 `Dockerfile`의 기본값을 바꾸거나, 한 번의 빌드에만 `--build-arg JDK_IMAGE=eclipse-temurin:25-jdk-noble@sha256:<digest>`와 `--build-arg JRE_IMAGE=eclipse-temurin:25-jre-noble@sha256:<digest>`로 지정합니다(Node.js는 `--build-arg NODE_IMAGE=node:24-bookworm-slim@sha256:<digest>`).

빌드는 Gradle과 npm의 패키지를 공개 저장소에서 내려받습니다. 자체 Nexus 미러에서 받으려면 아래 변수를 셸에 설정하고 빌드 비밀로 넘깁니다. 빌드 비밀은 이미지의 레이어와 기록에 남지 않습니다. Gradle은 미러의 저장소 `maven-public`과 `gradle-plugins`를, npm은 `npm-group`을 씁니다. 미러를 거치지 않게 되는 빌드를 멈추려면 `--build-arg NEXUS_MIRROR_REQUIRED=true`를 더합니다. 베이스 이미지와 Gradle 배포판은 미러에서 받지 않습니다.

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

**확인:** 이미지 사용자가 `10001:10001`이고 JAR 네 개가 읽기 전용(`0444`)으로 들어 있는지 확인합니다.

```sh
docker run --rm --entrypoint sh veridger:18.3.0 -c 'id && ls -l /opt/veridger/lib'
```

## 2. 디렉터리, 설정, 파일 기반 비밀 값 준비

비밀 값은 명령줄 인자, `.env`, `JAVA_OPTS`에 넣지 않습니다. `ledger-server-tool`과 `ledger-cli`는 명령줄의 비밀 값을 거부하며, Compose는 `/run/secrets/` 아래 파일로만 비밀 값을 마운트합니다. 각 서비스는 자신에게 필요한 비밀 트리만 가져옵니다.

| `./secrets`의 비밀 파일 | 마운트 경로 | 읽는 서비스 |
|---|---|---|
| `postgres_password` | `/run/secrets/postgres_password` | `postgres` |
| `db_owner_password` | `/run/secrets/db_owner_password` | `migrate` (표준 입력) |
| `ledger.jdbc.password` | `/run/secrets/common/ledger.jdbc.password` | `migrate`, `mcp-server`, `admin-web`, `server-tool`, `cli` |
| `ledger.mcp.token` | `/run/secrets/mcp/ledger.mcp.token` | `mcp-server`, `server-tool`, `cli` |
| `ledger.admin.token` | `/run/secrets/admin/ledger.admin.token` | `admin-web` |
| `ledger.admin.agent-token` | `/run/secrets/admin/ledger.admin.agent-token` | `admin-web` (`ledger.mcp.token`과 같고 `ledger.admin.token`과 달라야 함) |

1. 비밀 값이 없는 Compose 환경 템플릿을 복사하고 `deploy/docker` 안에 호스트 설정·비밀 디렉터리를 만듭니다.

   ```sh
   cd deploy/docker
   cp .env.example .env
   install -d -m 0755 config config/drivers
   install -d -m 0700 secrets
   ```

   컨테이너는 UID/GID `10001`로 실행되어 `config`를 호스트의 다른 사용자로서 읽으므로 두 디렉터리는 읽기를 열어 둡니다. 여기에는 비밀 값이 없으며, 비밀 값은 닫혀 있는 `secrets`에 둡니다.

   로컬에서 빌드했다면 `.env`의 `VERIDGER_IMAGE=veridger:18.3.0`를 맞추고, 배포된 이미지를 쓴다면 `ghcr.io/jaeseongs95/veridger` 다이제스트를 고정합니다. `VERIDGER_IMAGE`가 없으면 Compose가 멈춥니다. 배포 태그 `latest`와 `<major>.<minor>`는 더 새로운 릴리스로만 옮겨 가므로, 운영에서는 전체 버전과 다이제스트를 함께 고정합니다.

   배포된 이미지를 쓰기 전에 이 저장소의 릴리스 워크플로가 만든 것인지 확인합니다. 서명된 출처 증명은 레지스트리에 이미지와 함께 있으므로 `--bundle-from-oci`로 그곳에서 읽습니다.

   ```sh
   gh attestation verify oci://ghcr.io/jaeseongs95/veridger:18.3.0 --repo jaeseongs95/veridger --bundle-from-oci
   ```

2. JDBC 드라이버 JAR를 `config/drivers/`(예: `config/drivers/postgresql.jar`)에 두고 배포처가 공개한 SHA-256 다이제스트와 비교합니다. 컨테이너가 읽을 수 있게 `chmod 0644 config/drivers/*.jar`를 실행합니다.

3. Docker가 디렉터리 대신 일반 파일로 마운트하도록 `config/application.yaml`, `config/mcp.yaml`, `config/admin.yaml`과 빈 `config/local.yaml`을 만들고, 컨테이너 UID `10001`이 읽을 수 있도록 권한을 줍니다. `touch config/local.yaml`을 실행한 다음 `chmod 0644 config/*.yaml`을 실행합니다. 호스트 이름, 포트, 계정은 `.env`와 역방향 프록시에 맞춥니다.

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

   원격 역방향 프록시로 접근할 때는 `ledger.mcp.allowed-hosts`와 `ledger.admin.allowed-hosts`에 프록시 호스트 이름을 추가하고 [설정](installation.ko.md#설정)과 [OAuth 원격 MCP 클라이언트](remote-mcp-clients.ko.md)대로 `ledger.attachments.transfer.url` 또는 `ledger.mcp.oauth.*`를 설정합니다. `ledger.mcp.oauth.enabled`를 켤 때는 `ledger.mcp.oauth.key-directory`를 `/var/lib/veridger/oauth-keys`로 지정합니다.

4. 셸 이력에 비밀이 남지 않도록 파일로 만들고, 독립 실행 Docker Compose에서 UID `10001`이 읽을 수 있도록 소유권과 권한을 지정합니다.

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

**확인:** `secrets/`에 일반 파일 여섯 개가 모두 `0400` 권한으로 있고 `.env`나 `config/*.yaml`에 비밀번호가 없는지 확인합니다.

## 3. PostgreSQL 초기화, 드라이버 등록, 최초 설정

1. PostgreSQL만 먼저 기동하고 정상 상태를 기다립니다.

   ```sh
   docker compose up -d postgres
   docker compose ps postgres
   ```

2. PostgreSQL 관리 도구로 두 데이터베이스 계정(DDL용 `veridger_owner`, 런타임 DML용 `veridger_app`)을 만들고, Compose가 만든 UTF-8·UTC 데이터베이스 `veridger`의 소유자를 `veridger_owner`로 바꿉니다. 바꾸지 않으면 `setup`이 `SCHEMA_DATABASE_NOT_OWNED`로 멈춥니다. 비밀번호는 `secrets/db_owner_password`, `secrets/ledger.jdbc.password`와 일치시키고 명령줄 리터럴로 넣지 않습니다.

3. `veridger-driver-state` 볼륨에 JDBC 드라이버 JAR를 등록합니다.

   ```sh
   docker compose --profile server-tool run --rm server-tool \
     driver-register \
     --jar=/etc/veridger/drivers/postgresql.jar \
     --class=org.postgresql.Driver
   ```

4. 새 데이터베이스에서 `setup`을 한 번 실행해 마이그레이션, 테이블 권한 부여, 기본 이슈 분류 14건 시드, `veridger-keys`의 첫 첨부 키 생성을 마칩니다. `config/local.yaml`에 키 ID를 기록하거나 `attachments-key-create`가 출력한 값을 직접 넣습니다.

   ```sh
   docker compose --profile server-tool run --rm \
     -v "$(pwd)/secrets/db_owner_password:/run/secrets/db_owner_password:ro" \
     -e VERIDGER_CLI_STDIN_FILE=/run/secrets/db_owner_password \
     server-tool setup \
     --owner-account=veridger_owner \
     --app-account=veridger_app \
     --stdin
   ```

   `config/local.yaml`이 읽기 전용으로 마운트되어 `ledger.attachments.active-key-id` 기록 단계에서 `setup`이 멈추면, 출력된 키 ID를 `config/local.yaml`에 `ledger.attachments.active-key-id: '<key-id>'`로 적은 뒤 같은 명령을 다시 실행해 검증합니다.

`server-tool` 서비스는 서버 명령을, `cli` 서비스는 `mcp-check` 같은 클라이언트 명령을 실행합니다. 18.x까지는 `cli`도 서버 명령을 지원 중단 예정 경고와 함께 실행합니다.

**확인:** `driver-register`가 등록된 SHA-256을 출력하고 `setup`이 종료 코드 `0`으로 끝났는지 확인합니다.

## 4. 스택 기동 및 상태 확인

일회성 `migrate`, `mcp-server`, `admin-web`을 시작합니다. 두 서버는 `postgres`가 정상이 되고 `migrate`가 종료 코드 `0`으로 끝난 뒤에 기동합니다.

```sh
docker compose up -d
docker compose ps
```

루프백 `/healthz` 엔드포인트 두 곳과 `cli mcp-check`로 MCP 엔드포인트를 확인합니다.

```sh
curl -fsS --max-time 5 http://127.0.0.1:8765/healthz
curl -fsS --max-time 5 http://127.0.0.1:8865/healthz
docker compose --profile cli run --rm cli mcp-check --url=http://127.0.0.1:8765/mcp
```

**확인:** 두 `/healthz` 응답이 HTTP `200`과 `UP`을 돌려주고, `docker compose ps`에서 `mcp-server`와 `admin-web`이 `healthy`, `migrate`가 `Exited (0)`인지 확인합니다.

## 5. 컨테이너 볼륨 백업과 복구

[백업과 복구](operations.ko.md#백업과-복구)의 이원 백업 분리를 그대로 따릅니다.

| 볼륨 | 마운트 경로 | 백업 규칙 |
|---|---|---|
| `veridger-pgdata` | `/var/lib/postgresql` | **데이터 백업**에 포함(일관성을 위해 데이터베이스 덤프 사용) |
| `veridger-attachments` | `/var/lib/veridger/attachments` | 데이터베이스 덤프와 함께 **데이터 백업**에 포함 |
| `veridger-driver-state` | `/etc/veridger/driver-state` | `config/*.yaml`, `secrets/`와 함께 **데이터 백업**에 포함 |
| `veridger-keys` | `/var/lib/veridger/keys` | 다른 매체와 접근 통제의 **키 백업**에 **별도** 보관 |
| `veridger-oauth-keys` | `/var/lib/veridger/oauth-keys` | 모든 데이터베이스 백업에서 **제외**(분실 시 기동 때 새로 만들며 데이터베이스의 공개 키가 기존 토큰을 계속 검증함) |

데이터 백업마다 이미지 다이제스트, 스키마 버전, `ledger.attachments.active-key-id` 값(`config/local.yaml`에 있음)을 함께 기록합니다. `veridger-keys`나 `veridger-oauth-keys`를 `veridger-pgdata`·`veridger-attachments`와 같은 아카이브에 묶지 않습니다.

`attachments-key-create`로 키를 교체한 뒤에는 `config/local.yaml`의 `ledger.attachments.active-key-id`를 바꾸기 전에 `veridger-keys`의 새 파일을 별도 키 백업에 먼저 복사합니다. 격리된 스택에 두 부분을 모두 복구한 뒤 다음을 실행합니다.

```sh
docker compose --profile server-tool run --rm server-tool attachments-check
```

**확인:** `attachments-check`가 누락·손상 0건을 보고하는지 확인합니다.

이미지에는 두 서버와 `server-tool`을 풀어 둔 사본과, 빌드할 때의 학습 실행으로 만든
[AOT 캐시](https://docs.spring.io/spring-boot/reference/packaging/aot-cache.html)가 함께 있어 더 빨리 시작합니다. 그때 서버에는
데이터베이스가 없으므로 캐시는 거기까지의 시작만 담습니다. 새 이미지는 자기 캐시를 가져옵니다.

## 6. 업그레이드와 롤백

Compose에서는 호스트 자체 업데이트가 꺼져 있습니다(`LEDGER_ADMIN_UPDATE_ENABLED=false`). 고정한 이미지 다이제스트나 태그를 바꿔 업그레이드합니다.

1. 데이터베이스 덤프, `veridger-attachments`, `config/`, `secrets/`를 백업하고 별도 `veridger-keys` 백업이 최신인지 확인합니다.
2. `.env`의 `VERIDGER_IMAGE`를 새 릴리스 태그나 다이제스트로 바꾼 뒤 이미지를 받습니다.

   ```sh
   docker compose pull mcp-server admin-web migrate
   ```

3. 스택을 재기동해 새 서버 전에 `migrate`가 실행되게 합니다.

   ```sh
   docker compose up -d
   ```

4. 상태 확인 엔드포인트와 `mcp-check`를 실행합니다.

되돌릴 수 없는 스키마 변경 전에 실패했다면 `.env`의 `VERIDGER_IMAGE`를 이전 값으로 되돌리고 `docker compose up -d`를 실행합니다. 스키마 마이그레이션이 이미 데이터베이스를 바꿨다면 `mcp-server`와 `admin-web`을 멈춘 뒤 업그레이드 전 데이터베이스 덤프와 그에 맞는 `veridger-attachments`를 복구하고 `VERIDGER_IMAGE`를 되돌려 다시 기동합니다.

**확인:** `docker compose ps`에서 두 서버가 대상 버전으로 `healthy` 상태이고 `curl -fsS http://127.0.0.1:8765/healthz`, `8865/healthz`가 HTTP `200`을 돌려주는지 확인합니다.

## 문제 해결

| 증상 | 확인할 내용 |
|---|---|
| `migrate`, `mcp-server`, `admin-web`이 `/run/secrets/*`를 읽지 못함 | Linux 독립 실행 Docker Compose에서 호스트 비밀 파일의 소유자가 UID/GID `10001:10001`, 권한이 `0400`이고 상위 디렉터리 탐색이 가능한지 확인합니다. |
| 컨테이너가 `ARTIFACT_KEY_MISSING`으로 멈춤 | `config/local.yaml`의 `ledger.attachments.active-key-id`와 같은 이름의 32바이트 키 파일이 `veridger-keys`에 있는지 확인합니다. |
| MCP 서버가 `OAUTH_KEY_STORAGE_UNSAFE`로 멈춤 | `/var/lib/veridger/oauth-keys`가 심볼릭 링크가 아닌 일반 디렉터리이며 소유자 `10001:10001`, 권한 `0700`인지 확인합니다. |
| `driver-register`가 실패하거나 드라이버 누락으로 보고됨 | JAR가 `config/drivers/`에 있고, `config`와 `config/drivers`의 권한이 `0755`, JAR의 권한이 `0644`이며, `veridger-driver-state`가 `admin-web`과 `server-tool`에 읽기·쓰기로 마운트됐는지 확인합니다. |
| 호스트에서 `127.0.0.1:8765` 또는 `8865`에 연결되지 않음 | 두 서버가 `127.0.0.1`에만 바인딩하므로 Compose가 `network_mode: host`를 지원하는 Linux 호스트에서 실행 중인지 확인합니다. |
| `config/local.yaml`이 디렉터리로 생성됨 | 스택을 멈추고 자동 생성된 빈 디렉터리를 지운 뒤 `touch config/local.yaml`로 일반 파일을 만들어 다시 시작합니다. |
| 엔트리포인트가 `VERIDGER_CLI_STDIN_FILE`을 거부함 | 파일을 `/run/secrets/` 바로 아래 읽기 가능한 일반 파일(심볼릭 링크 아님)로 마운트합니다. |
