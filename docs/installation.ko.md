# 설치와 설정

[English](installation.md) · [가이드 목차](guide.ko.md)

## 설정

설정은 Spring Boot 속성입니다. 파일, 명령줄(`--name=value`), 비밀 저장소로 줄 수 있습니다. 비밀은 파일이나 환경 변수에 넣지 않습니다.
`ledger-server-tool secret-set <name>`은 숨김 입력으로 비밀을 받아 비밀 디렉터리 안에서 그 이름의 용도에 맞는 폴더의 파일 하나로 저장하며, 프로세스들은 이 폴더를 Spring 설정 트리로 읽습니다.
비밀은 그 속성 이름으로 저장하며, 제품의 비밀 이름이 아닌 이름은 거절합니다(`UNKNOWN_SECRET_NAME`). 저장된 비밀을 출력하는 명령은 없습니다.

비밀 디렉터리(`<settings folder>/secrets`)에는 용도마다 폴더가 하나씩 있고, 각 프로세스는 자기에게 필요한 폴더만 읽어 들입니다. 그래서 MCP 서버의 설정에는 관리 웹의 비밀이 들어오지 않고,
관리 웹에는 에이전트의 토큰이 그 이름으로 들어오지 않습니다.

| 비밀(파일 이름이 속성 이름) | 읽는 곳 | 비밀 디렉터리의 폴더 |
|---|---|---|
| `ledger.jdbc.password` | MCP 서버, 관리 웹, `ledger-server-tool` | `common` |
| `ledger.admin.token`, `ledger.admin.agent-token`, `spring.security.oauth2.client.registration.<id>.client-secret`(OpenID Connect) | 관리 웹 | `admin` |
| `ledger.mcp.token` | MCP 서버, `ledger-cli mcp-check` | `mcp` |

첨부의 키 파일은 비밀 디렉터리에도, 설정 폴더나 데이터 폴더에도 두지 않고 전용 폴더에 둡니다. Linux는 `/var/lib/<name>.attachment-keys`, Windows는 `C:\ProgramData\<name>\attachment-keys`이며 어떤 설정 트리 아래에도 없는 위치입니다(Spring Boot는 트리 아래의 모든 파일을 그 프로세스의 속성으로 만듭니다). 18.1.1까지는 `<settings folder>/attachment-keys`였고, [업데이트가 한 번 옮깁니다](operations.ko.md#1820에서-키-폴더가-옮겨집니다).

| 키 | 사용처 | 의미 |
|---|---|---|
| `ledger.jdbc.url` | 전체 | 장부 데이터베이스의 JDBC URL |
| `ledger.jdbc.username` | 전체 | 데이터베이스 계정 |
| `ledger.jdbc.password` | 전체 | 데이터베이스 비밀번호(비밀) |
| `ledger.jdbc.pool-size` | 전체 | 연결 풀 크기, 기본 10 |
| `ledger.jdbc.minimum-idle` | 전체 | 풀이 미리 열어 두는 유휴 연결 수. 기본은 풀 크기이고, `ledger-server-tool`과 `ledger-cli`의 명령은 1 |
| `ledger.jdbc.connection-timeout-ms` | 전체 | 연결 풀에서 연결을 기다리는 최대 시간(밀리초), 기본 30000 |
| `ledger.jdbc.idle-timeout-ms` | 전체 | 유휴 연결이 풀에 유지되는 최대 시간(밀리초), 기본 600000 |
| `ledger.jdbc.keepalive-time-ms` | 전체 | 유휴 풀 연결을 점검하는 주기(밀리초, `0`이면 비활성, 그 외 30000 이상), 기본 0 |
| `ledger.jdbc.driver` | 전체 | `driver-register`가 기록한 등록된 드라이버(jar, 클래스, SHA-256)이며 시작할 때 읽습니다 |
| `ledger.schema.name` | 전체 | 표를 담는 스키마. 기본값은 `ledger`이고, 없으면 `migrate`가 만듭니다. 따옴표 없이 쓰는 30자 이하의 소문자 이름이어야 하며, `public`, `information_schema`와 `pg_`로 시작하는 이름은 거부합니다 |
| `ledger.schema.require-utc` | 서버, CLI | JVM이나 데이터베이스 세션이 UTC가 아니면 시작을 거부합니다. 기본 true |
| `ledger.mcp.token` | MCP 서버, `mcp-check` | 에이전트의 bearer 토큰, 16자 이상(비밀) |
| `ledger.mcp.allowed-hosts` | MCP 서버 | 허용하는 `Host` 값, 기본 `127.0.0.1`과 `localhost` |
| `ledger.mcp.allowed-origins` | MCP 서버 | 허용하는 브라우저 출처, 기본 없음 |
| `ledger.mcp.max-request-size` | MCP 서버 | 요청 본문의 최대 크기, 기본 1MB. 첨부 설정이 1 MiB보다 큰 업로드 매니페스트를 허용하면 MCP 엔드포인트만 더 큰 본문을 받으며, 이 값을 기본값보다 작게 설정하면 올리지 않습니다. OAuth와 CI 엔드포인트는 언제나 이 한도를 지킵니다 |
| `ledger.mcp.code-poll-interval` | MCP 서버 | 다른 프로세스의 코드 변경을 확인하는 주기, 기본 5s |
| `ledger.mcp.session-idle-timeout` | MCP 서버 | 비활성 Streamable HTTP MCP 세션을 메모리에서 자동 제거하기까지의 유휴 시간, 기본 30m |
| `ledger.mcp.keep-alive-interval` | MCP 서버 | Streamable HTTP SSE keep-alive 핑 주기(`0s`로 설정하면 POST 전용 클라이언트용 비활성화), 기본 30s |
| `ledger.attestation.window` | MCP 서버 | 호스트 증명의 발급 시각이 서버 시각과 앞뒤로 얼마나 벌어질 수 있는지(1초 이상의 ISO-8601 기간), 기본 PT5M |
| `ledger.mcp.oauth.enabled` | MCP 서버 | 원격 MCP 클라이언트용 내장 OAuth 2.1 인가 서버를 켭니다. `/.well-known/` 아래의 탐색 문서, 서명 키 집합, `/oauth/token`, `/oauth/revoke`(`ledger.mcp.oauth.dcr-enabled`이면 `/oauth/register`도)를 제공하고, `/mcp`에서 `ledger.mcp.token`과 함께 OAuth 액세스 토큰을 받습니다. 기본 false. 꺼져 있으면 이 경로들은 없으며 다른 `ledger.mcp.oauth.*` 설정도 검사하지 않습니다. [원격 MCP 클라이언트 연결](remote-mcp-clients.ko.md)을 참고하세요 |
| `ledger.mcp.oauth.public-url` | MCP 서버 | OAuth를 켜면 필수입니다. 클라이언트가 접근하는 `/mcp`의 주소이며 예를 들어 `https://mcp.example.com/mcp`입니다. 토큰을 발급하는 대상인 보호 리소스이고, 그 `scheme://host[:port]`가 발급자(issuer)이며 그 아래에서 `/.well-known/*`와 `/oauth/*`를 제공합니다. `https`를 쓰며 평문 `http`는 루프백 호스트(`localhost`, `127.0.0.0/8`, `[::1]`)에만 허용합니다. 사용자 정보, 쿼리, 프래그먼트는 쓸 수 없고, 경로가 없는 주소는 `/mcp`를 뜻합니다 |
| `ledger.mcp.oauth.authorization-url` | MCP 서버 | OAuth를 켜면 필수입니다. 소유자의 브라우저가 접근하는 관리 웹 `/oauth/authorize`의 주소이며 예를 들어 `https://admin.example.com/oauth/authorize`입니다. `https` 규칙은 같고, 경로가 없는 주소에는 `/oauth/authorize`를 붙입니다 |
| `ledger.mcp.oauth.key-directory` | MCP 서버 | OAuth를 켜면 필수입니다. `Ed25519` 서명 키 파일(`<key-id>.ed25519`)을 두는 폴더입니다. 서버가 시작할 때 서비스 계정만 읽을 수 있게 만들고(링크나 다른 계정이 읽을 수 있는 폴더는 `OAUTH_KEY_STORAGE_UNSAFE`로 거부), 키가 하나도 없으면 새 키를 만듭니다. `ledger.attachments.directory`와 비밀 디렉터리 밖에 두고, 데이터베이스를 담은 어떤 백업에도 넣지 않습니다. 잃어버린 키는 다음 시작에서 새 키로 바뀝니다 |
| `ledger.mcp.oauth.dcr-enabled` | MCP 서버 | MCP 서버에 닿는 누구나 `POST /oauth/register`(동적 클라이언트 등록, RFC 7591)로 클라이언트를 등록할 수 있는지 여부, 기본 false. 꺼져 있으면 이 경로는 `404`로 답하고 메타데이터에 `registration_endpoint`가 없습니다. 소유자는 `/oauth` 화면이나 `ledger-server-tool oauth-client-add`로 클라이언트를 등록합니다 |
| `ledger.mcp.oauth.dcr-max-clients` | MCP 서버 | 동시에 살아 있을(해지되지 않은) 수 있는 동적 등록 클라이언트의 최대 수, 1부터 10000까지, 기본 100. 넘는 등록은 `503`과 `temporarily_unavailable`로 답합니다. 소유자가 등록한 클라이언트는 세지 않습니다 |
| `ledger.mcp.oauth.access-token-ttl` | MCP 서버 | 액세스 토큰을 받아들이는 시간, 기본 15m, 양수. 사용 중지된 서명 키는 데이터베이스 정책 덮어쓰기 여부와 관계없이 24h와 이 설정 중 더 긴 시간 동안 자신이 서명한 토큰을 계속 검증합니다. 소유자가 관리 웹 `/oauth` 화면에서 토큰 유효 시간을 저장하면(`oauth_token_policy`, 1m–24h) MCP 서버가 재시작 없이 최대 5초 이내에 새 설정을 읽어 우선 적용하며, 사용 중지된 서명 키와 기존 무-리프레시 연결은 상한 보존 창(24h와 이 설정 중 더 긴 값)을 유지해 TTL을 줄여도 이미 발급된 토큰이 소급 무효화되지 않습니다 |
| `ledger.mcp.oauth.refresh-token-ttl` | MCP 서버 | 승인한 연결(토큰 계열)이 소유자 승인 시점부터 유지되는 시간, 기본 30d, `ledger.mcp.oauth.access-token-ttl`보다 길어야 합니다. 갱신해도 늘어나지 않으며, 지나면 클라이언트가 다시 동의를 요청합니다. 리프레시 토큰이 없는 연결(`offline_access` 없음)은 액세스 토큰이 유효한 동안만 유지됩니다. 소유자가 관리 웹 `/oauth` 화면에서 토큰 유효 시간을 저장하면(`oauth_token_policy`, 5m–365d) MCP 서버가 재시작 없이 최대 5초 이내에 새 설정을 읽어 새로 발급되거나 갱신되는 토큰부터 이 설정보다 우선 적용합니다 |
| `ledger.mcp.oauth.prune-interval` | MCP 서버 | 만료되거나 해지된 인가 코드와 토큰 계열(그리고 쓰이지 않는 동적 등록 클라이언트)을 정리하는 주기, 기본 15m, 양수. 매 실행(첫 실행은 시작 시)마다, 쓰지 않은 리프레시 토큰이 없는 연결을 마지막 액세스 토큰이 만료될 때 끝냅니다 |
| `ledger.mcp.oauth.prune-retention` | MCP 서버 | 만료되거나 해지된 코드와 토큰 계열을 정리 전까지 보관하는 기간이자, 쓰이지 않는 동적 등록 클라이언트를 삭제하기 전에 지나야 하는 기간, 기본 7d, 15m 이상 |
| `ledger.admin.token` | 관리 웹 | 관리 토큰, 16자 이상(비밀): `/api` 아래 [관리 API](admin-api.ko.md)의 bearer이며 읽기만 합니다. `ledger.admin.sign-in=token`이면 쓰기도 하고 로그인 페이지의 비밀번호이기도 합니다 |
| `ledger.admin.agent-token` | 관리 웹 | 필수: 에이전트의 bearer 토큰으로 `ledger.mcp.token`과 같은 값이어야 하고 `ledger.admin.token`과는 달라야 합니다. 관리 웹은 이 토큰을 `AGENT_TOKEN_FORBIDDEN`으로 거절합니다(비밀) |
| `ledger.admin.allowed-hosts` | 관리 웹 | 허용하는 `Host` 값(DNS 리바인딩 방어), 기본 `127.0.0.1`과 `localhost` |
| `ledger.admin.driver-file` | 관리 웹 | 드라이버 화면이 기록하는 드라이버 등록 파일, 기본 `/etc/veridger/driver-state/jdbc-driver.yaml` |
| `ledger.admin.driver-directory` | 관리 웹 | 드라이버 jar를 가져올 수 있는 유일한 디렉터리, 기본 `/etc/veridger/drivers` |
| `ledger.admin.sign-in` | 관리 웹 | 소유자의 로그인 방식으로 `token`, `oidc`, `passkey` 중 정확히 하나이며 로그인 페이지는 그것만 제공합니다. 없으면 새 설치는 `passkey`이고, `ledger.admin.oidc.*` 설정이 있는데 선택이 없는 설치는 시작할 때 거절합니다(추측하지 않습니다) |
| `ledger.admin.oidc.owner-email` | 관리 웹 | `ledger.admin.sign-in=oidc`일 때 소유자의 이메일 주소 하나이며 공급자가 확인한 주소여야 합니다. 공급자 자체는 `spring.security.oauth2.client.*`입니다 |
| `ledger.admin.oidc.issuer` | 관리 웹 | `ledger.admin.sign-in=oidc`일 때 그 주소가 유효한 발급자(`iss`): 주소는 그것을 확인한 발급자 안에서만 의미가 있습니다 |
| `ledger.admin.passkey.rp-id` | 관리 웹 | 패스키가 묶이는 호스트 이름. 기본값은 `ledger.admin.allowed-hosts`의 루프백이 아닌 호스트 하나이고, 없으면 `localhost`입니다 |
| `ledger.admin.passkey.origins` | 관리 웹 | 브라우저가 보이는 origin(스킴, 호스트, 포트): `http://localhost`를 뺀 모든 origin은 `https`입니다. 기본값은 `https://<rp-id>`이고 `localhost`는 `http://localhost:<server.port>`입니다 |
| `ledger.admin.lockout.window` | 관리 웹 | 자격 증명 확인(관리 토큰, 패스키 로그인, 일회용 코드)을 세는 기간. 0보다 커야 합니다. 기본 60s |
| `ledger.admin.lockout.global-max-failures` | 관리 웹 | 기간 안에 모든 호출자의 자격 증명 확인이 이 횟수를 넘으면 지연이 시작되는 한도, 기본 50 |
| `ledger.admin.lockout.global-delay` | 관리 웹 | 한도를 넘은 뒤 자격 증명을 비교하기 전에 기다리는 시간, 기본 1s. 늦출 뿐 잠그거나 거절하지 않으며, 맞는 자격 증명은 언제나 로그인됩니다 |
| `ledger.admin.mcp.health-url` | 관리 웹 | 개요 화면에 보여 줄 MCP 서버의 `/healthz` URL. 없으면 설정하지 않은 것입니다 |
| `ledger.admin.mcp.timeout` | 관리 웹 | 그 확인의 제한 시간. 0보다 커야 합니다. 기본 2s |
| `ledger.admin.update.enabled` | 관리 웹 | `/updates` 릴리스 확인 및 업데이트 예약 버튼 활성화 여부, 기본 true |
| `ledger.admin.update.repository` | 관리 웹 | 릴리스를 조회할 GitHub 저장소(`owner/repo`), 기본 `jaeseongs95/veridger` |
| `ledger.admin.update.directory` | 관리 웹 | 검증된 업데이트 JAR와 `request.properties`를 호스트 업데이터용으로 스테이징하는 디렉터리, 기본 `/etc/veridger/update` |
| `ledger.admin.update.schema-migration-marker` | 관리 웹 | 설치기가 설정하는 PostgreSQL 스키마 자동 마이그레이션 확인 파일 |
| `ledger.admin.oauth.enabled` | 관리 웹 | 관리 웹이 OAuth 인가 화면을 제공하는지 여부입니다. 인가 진입 `/oauth/authorize`와 동의·완료 화면이 해당하며 기본 false입니다. 꺼져 있으면 이 경로들은 `404`로 답하고, 로그인하지 않은 브라우저에 열리는 경로도 없습니다. 소유자의 `/oauth` 화면은 그대로 있어 OAuth가 꺼져 있음과 켜는 방법을 알려 주고 클라이언트를 미리 등록할 수 있습니다. `ledger.mcp.oauth.enabled`와 함께 켭니다 |
| `ledger.admin.oauth.mcp-resource-url` | 관리 웹 | 토큰을 발급하는 대상인 `/mcp`의 주소로, `ledger.mcp.oauth.public-url`과 같은 주소이며 기본 `http://127.0.0.1:8765/mcp`입니다. `https`를 쓰며 평문 `http`는 루프백 호스트에만 허용하고, 사용자 정보, 쿼리, 프래그먼트는 쓸 수 없습니다. 다른 리소스를 요청하면 거부합니다 |
| `ledger.attachments.directory` | 서버, CLI | 첨부 파일을 두는 위치입니다(설치 프로그램이 `<data folder>/attachments`로 정합니다). 정하지 않으면 첨부 도구는 등록되지 않습니다 |
| `ledger.attachments.allowed-directories` | 관리 웹 | 첨부 화면에서 새 업로드용으로 선택할 수 있는 서버 절대 경로 목록 |
| `ledger.attachments.key-directory` | 서버, CLI | 키 파일을 두는 위치로 `directory`, `allowed-directories`의 모든 폴더, 업로드를 보낸 적이 있는 모든 폴더의 밖이어야 합니다(그 가운데 하나의 안이면 시작이 실패합니다). 설치 프로그램이 설정 폴더와 데이터 폴더 밖인 Linux `/var/lib/<name>.attachment-keys`, Windows `<home>/attachment-keys`로 정합니다 |
| `ledger.attachments.active-key-id` | 서버, CLI | 새 업로드를 쓰는 키입니다. `setup`이 `local.yaml`에 적습니다. 키 파일이 없으면 서버가 시작하지 않습니다 |
| `ledger.service.account` | 서버, CLI | Windows에서 비공개 파일(비밀, 첨부 키, OAuth 서명 키)을 읽을 수 있게 할 계정입니다. `VIRTUAL_SERVICE`(서비스마다 다른 계정이며 이름은 `ledger.service.name`이 정합니다), `LOCAL_SERVICE`(정한 값이 없을 때), `NETWORK_SERVICE`, `LOCAL_SYSTEM` 가운데 하나입니다. 설치기가 두 값을 `application.yaml`에 적으므로 직접 정하지 않습니다 |
| `ledger.attachments.max-file-bytes` | 서버, CLI | 파일 하나의 최대 크기, 기본 64MB |
| `ledger.attachments.staging-budget-bytes` | 서버, CLI | 열린 업로드 전체가 선언할 수 있는 크기, 기본 512MB |
| `ledger.attachments.attachment-budget-bytes` | 서버, CLI | 보관 첨부 전체(와 열린 업로드)가 가질 수 있는 크기, 기본 10GB. 넘으면 새 `artifact_begin`을 거절하고 있는 첨부는 지우지 않습니다 |
| `ledger.attachments.disk-margin-bytes` | 서버, CLI | 파일을 쓴 뒤에도 `directory`의 디스크에 남겨 두어야 하는 공간, 기본 64MB(가장 큰 파일 하나의 크기). `usable - size`가 이보다 작으면 begin이나 청크를 `ARTIFACT_STORAGE_FULL`로 거절하며, 소유자가 디스크를 비워야 합니다 |
| `ledger.attachments.upload-ttl` | 서버, CLI | 마지막 청크 뒤 업로드가 사는 시간, 기본 10m |
| `ledger.attachments.orphan-grace` | 서버, CLI | 행 없는 파일(또는 대체된 파일)을 `attachments-check`가 `orphans/`로 옮기기 전 유예, 기본 24h |
| `ledger.attachments.reaper-interval` | MCP 서버 | 만료된 업로드를 지우는 주기, 기본 1m |
| `ledger.attachments.transfer.url` | MCP 서버 | 파일 전송에 쓸 이 서버의 주소, `https://<host>`(또는 `http://localhost:<port>`)이며 사용자 정보, 경로, 쿼리, 프래그먼트가 없어야 합니다. `artifact_begin`과 `artifact_read`가 클라이언트에 `transferUrl`로 주므로 `ledger-cli attachments-upload send`와 `attachments-download`에 `--url`이 필요 없습니다. 설치 프로그램은 `--mcp-host=<name>`이 있으면 `mcp.yaml`에 `https://<name>`을 씁니다. 옵션 없이 설치했거나 다른 주소를 쓰려면 `local.yaml`에 설정합니다. 설정하지 않으면 `transferUrl`은 `null`입니다 |
| `ledger.attachments.transfer.mcp-chunks` | MCP 서버 | `artifact_chunk`가 파일 바이트를 받는지 여부, 기본 `false`입니다. 꺼져 있으면 도구는 `ARTIFACT_MCP_CHUNK_DISABLED`로 답하고 아무것도 저장하지 않으며 파일은 `ledger-cli attachments-upload`로 보냅니다. 서버로 가는 HTTP 경로가 없는 클라이언트를 위해 소유자만 `local.yaml`에서 `true`로 설정하며 MCP 서버를 재시작합니다 |
| `ledger.secrets.home` | `ledger-server-tool`, `ledger-cli` | 설정, 드라이버 등록, 드라이버 jar, 비밀 디렉터리를 담는 설치 디렉터리, 기본값은 Linux에서 `/etc/veridger`, Windows에서 `C:/ProgramData/veridger/etc`로, 그 호스트의 설치 프로그램이 두는 곳입니다 |
| `ledger.secrets.directory` | `ledger-server-tool`, `ledger-cli` | 비밀 디렉터리(폴더 `common`, `admin`, `mcp`를 담으며 그 자체는 설정 트리가 아닙니다), 기본값은 `ledger.secrets.home` 아래 `secrets`(Linux에서 `/etc/veridger/secrets`) |
| `ledger.secrets.instance` | `ledger-server-tool`, `ledger-cli` | 기본 경로가 따르는 인스턴스 이름, 기본 `veridger` |
| `ledger.cli.driver.directory` | `ledger-server-tool` | `driver-register`가 jar를 가져오는 디렉터리, 기본값은 `ledger.secrets.home` 아래 `drivers`(Linux에서 `/etc/veridger/drivers`) |
| `ledger.cli.driver.file` | `ledger-server-tool` | `driver-register`가 기록하는 등록 파일, 기본값은 `ledger.secrets.home` 아래의 `driver-state/jdbc-driver.yaml`(Linux에서 `/etc/veridger/driver-state/jdbc-driver.yaml`) |

서버는 루프백에서만 수신합니다(MCP `127.0.0.1:8765`, 관리 웹 `127.0.0.1:8865`). 두 서버의 코드에 고정되어 있어 주소를 바꾸는 설정은 없습니다. 외부에
공개하려면 운영자가 고른 역방향 프록시(HTTPS를 종단함)를 같은 호스트에 두고, 그 프록시가 넘기는 호스트 이름 하나를 서비스의 허용 호스트에
적습니다(`--mcp-host`, `--admin-host`). 관리 웹은 루프백 주소에서 온 `X-Forwarded-For`와 `X-Forwarded-Proto`만 신뢰합니다.
서버는 드라이버 등록 파일과 비밀 디렉터리를 `spring.config.import`로 읽으며 설치기가 이를 서비스 정의에 넣습니다(설치 참조). `ledger-server-tool`은 기본으로 읽습니다.

### 첨부 저장 경로 선택

두 경우로 나뉩니다.

**설치가 정한 첨부 디렉터리 안의 새 위치(호스트 작업과 재시작 없음).** 관리자 페이지의 **첨부**에서 **새 저장 위치 이름**에 이름을 넣고 **만들고 사용**을 누릅니다. 이름은 영문 소문자, 숫자, 밑줄, 하이픈으로 된 한 단계 이름(최대 63자)이며 점, 슬래시, 드라이브 문자, `con` 같은 장치 이름은 쓸 수 없습니다. 화면은 `<attachment directory>/locations/<name>`(Linux는 `/var/lib/<name>/attachments/locations/<name>`)을 기록합니다. 앞의 표기에서 첫 꺾쇠 부분은 설치가 정한 첨부 디렉터리이고, 마지막 꺾쇠 부분은 입력한 이름입니다. 다음 업로드가 시작될 때 MCP 서버가 서비스 계정만 읽을 수 있는 폴더(Linux `0700`, Windows는 두 서비스 계정의 ACL)를 만듭니다. 그 뒤에 시작하는 업로드부터 이 위치를 사용하며 설정 변경과 서비스 재시작은 필요 없습니다. 첨부 디렉터리 밖으로 나가는 이름(링크·정션)과, 이미 있는데 제품 폴더가 아닌 것이 들어 있는 같은 이름의 폴더는 거부합니다. 폴더가 서비스가 쓸 수 있는 디렉터리 안에 있으므로 표준 설치(이전 버전으로 설치한 것 포함)에서 `ReadWritePaths`나 `local.yaml`을 바꿀 필요가 없고 jar를 바꾸는 업데이트로 충분합니다.

**별도 볼륨 또는 그 밖의 디렉터리(호스트 작업).** 서버에 첨부 전용 디렉터리를 준비하고 서비스 계정에 읽기와 쓰기 권한을 줍니다. Windows의 가상 계정에서는 `NT SERVICE\<name>`(파일을 쓰는 MCP 서버)과 `NT SERVICE\<name>-admin`(관리 웹: 화면에서 위치를 고를 때 쓸 수 있는지 검사합니다) 둘 다에 읽기와 쓰기를 줍니다. 설치 폴더 안의 첨부 디렉터리는 직접 권한을 줄 필요가 없으며, 권한은 [Windows: 개인 PC 또는 서버](#windows-개인-pc-또는-서버)의 표와 같습니다. Linux에서는 새 경로를 두 systemd 서비스의 `ReadWritePaths`에도 추가합니다. 별도 볼륨을 쓸 때는 볼륨 아래에 첨부 전용 디렉터리를 두고 서비스가 시작되기 전에 마운트되도록 설정합니다.

그 경로를 `local.yaml`의 `ledger.attachments.allowed-directories` 목록에 넣고 두 서비스를 다시 시작합니다. 관리자 페이지의 **첨부**에서 **준비된 위치로 바꾸기**의 목록에서 새 경로를 고르고 **이 위치 사용**을 누르면 그 뒤에 시작하는 업로드부터 적용됩니다. 이미 시작한 업로드와 기존 파일은 원래 경로를 사용합니다. 기존 경로도 마운트와 백업을 유지합니다.

## 설치

설치기 두 개가 세 가지 대상을 다룹니다. 개인 PC와 Windows 서버는 `deploy\install.cmd`를, Linux 서버는 `sudo deploy/install.sh`를 실행합니다.
대상은 옵션으로만 다르며, 어느 대상에서나 두 서버는 루프백 주소에서만 듣습니다(밖에서 접근하기 참조). macOS는 서버로 지원하지 않습니다.
개인 PC가 Linux 데스크톱이면 Linux 절차를 따릅니다. 빌드에는 JDK 25와 Node.js 24(LTS) 이상(npm 포함)이 필요하고, 호스트에는 모든 계정이 실행할 수 있는 경로(`/home` 아래가 아닌 곳, 서비스 계정도 실행하기 때문입니다)에 Java 25 런타임이 필요합니다.

Docker Engine과 Compose v2 기반 Linux 컨테이너 배포는 [Docker 및 Compose로 Veridger 실행](docker.ko.md)을 참조합니다.

모든 대상에 공통인 것은 다음과 같습니다.

- **서비스 계정.** MCP 서버와 관리 웹은 어떤 사람에게도 속하지 않는 운영체제 계정으로 실행합니다. Linux는 시스템 사용자 `veridger`(로그인 없음,
  root 아님), Windows는 서비스마다 다른 가상 계정(비밀번호 없음)입니다. 목적은 장부의 비밀인 관리 토큰과 데이터베이스 비밀번호를 그 컴퓨터에서 일하는 사람의
  계정과 그 아래에서 도는 에이전트로부터 떼어 놓는 것이며, 비밀 디렉터리는 서비스 계정만 읽을 수 있습니다(Windows에서는 설치한 사용자와, 읽기만 하는 서비스 계정과 호스트 업데이터가 실행되는 `SYSTEM`이 읽고 다른 누구도 읽지 못합니다). 비밀은 용도마다 폴더 하나에 두고 각 서비스는 자기 폴더와 공통 폴더만 읽어 들이므로, MCP 서버의 프로세스는 더 이상 관리 토큰이나 OpenID Connect 클라이언트 비밀을 설정에 가지지 않습니다(첨부의 키 파일도 어느 서비스의 속성도 아닙니다). Windows의 가상 계정에서는 파일 권한이 한 서비스가 다른 서비스의 폴더를 읽는 것도 막습니다. Linux, 또는 두 서비스가 계정 하나를 함께 쓰는 Windows에서는 이것이 하지 못하는 일이 있습니다. 두 서비스는 같은 운영체제 사용자로 실행되므로 파일 권한이 한 서비스가 다른 서비스의 폴더를 읽는 것을 막지는 못합니다. 개인판은 설치 대상 전체를 신뢰하며, 이번 변경은 어떤 프로세스도 다른 용도의 비밀을 자기 환경에 싣지 않게 하는 것입니다. 한 설치를 인스턴스라고 부르며 서비스 이름은 그것을
  따릅니다. 인스턴스는 `--name=<name>`이 다른 이름을 주지 않으면 `veridger`이고, 서비스는 `<name>`과 `<name>-admin`입니다(기본값은 `veridger`와
  `veridger-admin`). Linux 사용자(`--service-account=<account>`로 다른 계정을 주지 않은 경우), 디렉터리(`/opt/<name>`, `/etc/<name>`, Windows는 `C:\ProgramData\<name>`), WinSW id가 이름을 따르므로, 두 번째
  인스턴스에는 자기 `--name=<name>`과 자기 포트만 있으면 됩니다.
- **데이터베이스 계정 둘.** 설치 전에 원하는 PostgreSQL 도구로 만들어 둡니다(계정 생성은 제품에 속하지 않습니다). 앱 계정은 두 서버와 `ledger-server-tool`의
  소유자 명령이 함께 쓰며, `migrate`가 `ledger-database/src/main/resources/db-templates/dml-grants.sql`의 최소 권한을 부여합니다(DDL 없음, 이력에
  `UPDATE`와 `DELETE` 없음, 큰 동기화 뒤 플래너 통계를 갱신하도록 `test_case`, `test_case_milestone`, `test_case_state`에만 `MAINTAIN`).
  DDL 계정은 `migrate`와 `setup`에만 쓰며(장부 스키마를 배치하고 기본 `search_path`를 맞추기 위해 데이터베이스 소유자여야 함),
  비밀번호는 숨김 입력으로 받고 저장하지 않습니다. 데이터베이스의 세션 시간대는 UTC여야 합니다. `migrate --app-account=<account>`가
  앱 계정에 스키마 사용 권한과 표 권한을 함께 주고, `setup`이 이를 확인합니다(첫 설정 참조).
- **PostgreSQL 버전.** 이 저장소의 CI는 PostgreSQL 18에서 검증하며, 모듈 시험에는 18 이상이 필요합니다. 18보다 낮은 서버이면
  두 서버와 데이터베이스를 쓰는 모든 명령이 데이터베이스를 바꾸기 전에 거부합니다(`DATABASE_VERSION_TOO_OLD`).
- **jar와 드라이버.** `./gradlew assemble`로 jar를 빌드하고(jar만 만듭니다. `./gradlew build`는 시험까지 실행하며 시험에는 별도의 PostgreSQL이 필요합니다. 빌드와 시험 참조), 호스트에 필요한 jar 네 개를 한 디렉터리에 모읍니다.
  PostgreSQL JDBC 드라이버는 직접 구하며 그 클래스를 지정합니다. 제품에 동봉되어 있지 않습니다.

```sh
mkdir dist
cp ledger-server-tool/build/libs/ledger-server-tool.jar ledger-cli/build/libs/ledger-cli.jar ledger-mcp-server/build/libs/ledger-mcp-server.jar ledger-admin-web/build/libs/ledger-admin-web.jar dist/
```

- **설치기가 하는 일.** 설치 스크립트(`deploy/install.sh`, `deploy/install.cmd`)는 기본 시스템 도구만 쓰는 얇은 pre-jar 부트스트랩입니다. Java를 찾고, 필요하면
  HTTPS로 릴리스 파일을 내려받고, `SHA256SUMS`의 Ed25519 서명과 릴리스 줄을 검증한 뒤, 비공개 스테이징 디렉터리(Linux `umask 077`, Windows `icacls.exe`)에
  복사하고 그 안에서 모든 SHA-256 해시(Windows에서는 `certutil.exe`로 WinSW 2.12.0 해시 포함)를 다시 검증한 다음 `ledger-server-tool.jar install`로 직접 넘깁니다.
  전체 설치 트랜잭션은 Java가 수행합니다. 옵션 검증(`render-deploy --check`), 폴더와 소유자·모드·ACL 생성(`prepare-host`), jar와 드라이버 jar 복사, 서비스 정의와
  설정 기록(`application.yaml`과 서비스별 파일 하나씩이 한 디렉터리에 놓입니다. 운영자의 설정은 그곳의 `local.yaml`에 두며, 마지막에 읽고 교체하지 않습니다),
  Linux 서비스 사용자 생성(`useradd`)과 Java 실행 확인(`runuser`), 비밀 저장(앱 계정 데이터베이스 비밀번호 숨김 입력, 한 번 표시되는 `ledger.admin.token`과
  `ledger.mcp.token`, 복사본 `ledger.admin.agent-token`), 드라이버 등록, DDL 계정 `setup` 실행(스키마, 부여, 시드 코드. 첫 설정 참조), 호스트 업데이터 설치,
  두 서비스 등록과 시작(`systemctl`, WinSW, `sc.exe`, `schtasks.exe`), 상태 확인, 실패 시 롤백까지 모두 처리합니다. 릴리스에 새 스키마 파일이 있으면
  `setup`부터의 실패는 되돌리지 않습니다. 올라간 스키마에서는 이전 프로그램이 실행될 수 없기 때문입니다. 새 프로그램은 그대로 있고 서비스는 멈춘 채로 있으며,
  설치기가 그 사실을 알립니다. 원인을 고친 뒤 같은 옵션으로 설치기를 다시 실행하거나, 데이터베이스 백업과 이전 릴리스를 복구합니다.
  Java 25 확인은 JVM이 합니다. jar는 Java 25용으로 컴파일되어 다른 런타임은 읽지 못합니다. 설치기는 Java, JDBC 드라이버, WinSW를
  내려받거나 설치하지 않습니다. `--jars`를 생략할 때만 릴리스 파일을 내려받으며, 그때에도 `SHA256SUMS`의 서명과 모든 SHA-256
  해시를 검증하기 전에는 내려받은 파일을 실행하지 않습니다(릴리스 검증 참조). 더 새로운 jar로 다시 실행하면 업그레이드입니다. 파일과 서비스는 교체되고, 스키마와 권한은 다시 적용되며, 비밀·토큰·데이터는 유지됩니다. 새 주 버전은 직전 주 버전의 마지막 릴리스에서만 업그레이드하며(18.x는 17.0.2, 스키마 버전 `V56`에서), `migrate`는 더 오래된 데이터베이스를 아무것도 바꾸기 전에 거부합니다. 더 오래된 설치가 먼저 거쳐야 할 릴리스는 [업그레이드 경로](compatibility.ko.md#업그레이드-경로)에 있습니다. 중간에 멈춘 실행도 같은 방법으로 고칩니다. 같은 옵션으로 다시 실행하면 됩니다(비밀을 저장하는 명령은
  데이터베이스를 쓰지 않습니다).
  설정 디렉터리는 도구의 `ledger.secrets.home`이며, 서비스는 같은 출처를 `spring.config.import`로 읽습니다.

`deploy/install.sh`의 옵션은 `--name=value`로 줍니다. 스스로 읽지 않는 옵션은 `render-deploy`로 넘어갑니다.

| 옵션 | 뜻 |
|---|---|
| `--name=<name>` | 인스턴스 이름, 기본값 `veridger`: 소문자, 숫자, 하이픈, 23자 이내, `-admin`으로 끝나지 않음. Java가 무엇이든 만들기 전에 검증합니다 |
| `--java=<path>` | Java 25 런타임. 기본값은 시스템 폴더(`/usr/local/sbin`, `/usr/local/bin`, `/usr/sbin`, `/usr/bin`, `/sbin`, `/bin`)의 `java`이며(설치기와 호스트 업데이터는 시작할 때의 `PATH`와 관계없이 모든 프로그램을 이 폴더에서 실행하고 임시 파일은 `/tmp` 아래에 둡니다), 서비스 사용자도 실행하므로 모든 계정이 실행할 수 있는 경로(`/home` 아래가 아닌 곳)여야 하고, 스크립트가 서비스 사용자를 만든 직후, 다른 것을 만들기 전에 이를 확인합니다 |
| `--jars=<dir>` | 선택: jar 네 개가 있는 디렉터리. 생략하면 릴리스 jar를 내려받고 `SHA256SUMS`의 서명과 모든 해시를 검증합니다(릴리스 검증 참조). `SHA256SUMS` 또는 `SHA256SUMS.sig`가 있는 디렉터리도 같은 방식으로 검증하며, 직접 빌드한 jar 디렉터리에는 둘 다 없으므로 그대로 사용합니다 |
| `--pg-dump=<path>` | 선택. 호스트에 설치된 `pg_dump` 절대 경로를 지정하여 PostgreSQL 스키마 자동 업데이트를 활성화합니다 |
| `--updater=<file>` | 선택. 스테이징하고 설치할 호스트 업데이터 스크립트 경로(기본값은 설치기 옆이나 `--jars` 안의 사본) |
| `--service-account=<account>` | 선택. 서비스를 실행하고 그 폴더, 비밀, 키의 권한을 받는 계정입니다. Linux에서는 시스템 사용자 이름이면 되고(영문자, 숫자, `_`, `-`로 31자까지. 사용자가 없으면 사용자와 그룹을 만듭니다), 기본값은 인스턴스와 이름이 같은 시스템 사용자입니다. Windows에서는 `virtual`(서비스마다 다른 계정 `NT SERVICE\<name>`, `NT SERVICE\<name>-admin`. 첫 설치의 기본값), `NT AUTHORITY\LocalService`, `NT AUTHORITY\NetworkService`, `LocalSystem`(두 서비스가 계정 하나) 가운데 하나이며, 다른 계정은 설치기가 비밀번호를 받을 방법이 없으므로 아무것도 바꾸기 전에 거절합니다([Windows 설치기의 알려진 한계](#windows-설치기의-알려진-한계) 참조). 옵션 없이 다시 실행하면 설치된 계정을 유지합니다. `--service-account=virtual`로 다시 실행하면 가상 계정으로 전환하며, 그 밖의 계정 변경은 거절합니다 |
| `--non-interactive` | 선택. 대화형 질의 없이 `ledger-server-tool.jar install`을 실행하며, 필수 값이 빠지면 묻지 않고 실패합니다 |
| `--version=<tag>` | 선택: `--jars` 생략 시 내려받을 릴리스 태그(`vX.Y.Z` 또는 `latest`), 기본값은 스크립트가 속한 릴리스입니다(릴리스의 설치기는 그 릴리스에 고정되며, `latest`는 직접 지정해야 하고 같은 방식으로 검증합니다) |
| `--repo=<owner/name>` | 선택: `--jars` 생략 시 릴리스를 내려받을 GitHub 저장소, 기본값 `jaeseongs95/veridger` |
| `--driver-jar=<file>` | JDBC 드라이버 jar |
| `--driver-class=<class>` | 드라이버 클래스. JDBC URL을 받아들여야 합니다(PostgreSQL JDBC 드라이버는 `org.postgresql.Driver`) |
| `--owner-account=<account>` | DDL 계정(비밀번호를 물어봅니다) |
| `--app-account=<account>` | 앱 계정 |
| `--jdbc-url=<url>` | 장부 데이터베이스의 JDBC URL(비밀번호를 넣지 않습니다) |
| `--schema=<name>` | `ledger.schema.name`, 선택. 기본값 `ledger` |
| `--mcp-port=<n>` | MCP 서버의 루프백 포트, 기본값 8765 |
| `--admin-port=<n>` | 관리 웹의 루프백 포트, 기본값 8865 |
| `--mcp-host=<host>` | 선택 옵션입니다. 운영자의 역방향 프록시가 MCP 서버를 위해 `Host` 헤더로 넘기는 호스트 이름 하나(소문자, 포트 없음)이며, MCP 서버의 `Host` 검사가 `127.0.0.1`과 `localhost`(항상 허용)에 더해 허용합니다. 설치 프로그램은 첨부 전송에 쓸 서버 주소 `ledger.attachments.transfer.url`(`https://<host>`)도 `mcp.yaml`에 씁니다. 주지 않으면 서버는 루프백으로만 접근합니다 |
| `--admin-host=<host>` | 선택 옵션이며 관리 웹에 대해 같은 뜻이고, `--mcp-host`와 다른 이름이어야 합니다. 이 옵션이 있으면 설치기가 `admin.yaml`에 `ledger.admin.passkey.rp-id`(그 이름)와 `ledger.admin.passkey.origins`(`https://<name>`)도 써서, 원격 설치의 passkey가 직접 고치지 않아도 동작합니다(다른 구성은 `local.yaml`에 `rp-id`와 `origins`를 지정) |
| `--stdin` | 비밀번호를 터미널 대신 표준 입력에서 읽음. 먼저 앱 계정의 비밀번호(아직 저장되어 있지 않을 때만), 그다음 DDL 계정의 비밀번호. `docker login --password-stdin`과 같은 관례입니다 |

`render-deploy`와 `prepare-host`에는 설치기가 스스로 정하는 옵션이 다섯 더 있습니다. `--platform=<platform>`(`linux`가 기본값, 또는 `windows`),
`--home=<path>`(Windows: 설치 디렉터리), `--java=<path>`(Java 실행 파일), `--root=<directory>`(파일을 제 경로 대신 한 디렉터리 아래에 둠. 제자리에 두기 전에
살펴볼 때 씁니다), 그리고 `render-deploy`에만 있는 플래그 `--check`(모든 옵션을 검증하고 아무것도 바꾸지 않음. 설치기가 가장 먼저 실행하므로, 이름을 포함해
잘못된 값은 아무것도 없을 때 설치를 멈춥니다)입니다. `prepare-host`는 `--jars=<dir>`, `--driver-jar=<file>`, Windows에서는 `--winsw=<file>`도 받습니다.
`--root` 없이는 플랫폼이 명령을 실행하는 호스트의 플랫폼이어야 합니다. 다른 플랫폼의 경로는 이 호스트의 경로가 아니어서 작업 디렉터리 아래에 쓰이게
되므로, 명령은 아무것도 읽거나 쓰기 전에 `--platform`을 지목해 거절합니다. `--home` 디렉터리 위의 모든 폴더는 서비스 계정들이 목록을 읽을 수 있어야 합니다. 기본 위치
`C:\ProgramData\<name>`은 따로 할 일이 없습니다.

### 릴리스 검증

릴리스 파일은 호스트의 권한으로 실행됩니다(설치기는 root 또는 관리자, 호스트 업데이터는 root 또는 `SYSTEM`). 그래서 스크립트는
파일을 쓰기 전에 Veridger 관리자가 낸 것인지 확인합니다.

- **버전 고정.** 설치기(`install.sh`, `install.cmd`, `install-hook.sh`, `install-hook.cmd`)는 가장 새로운 릴리스가 아니라 자신이
  속한 릴리스를 내려받습니다. 다른 릴리스는 `--version=vX.Y.Z`(또는 `latest`. 가장 새로운 릴리스를 받으며 같은 방식으로 검증)로
  지정합니다.
- **서명된 `SHA256SUMS`.** 모든 릴리스에는 `SHA256SUMS`와 `SHA256SUMS.sig`가 있습니다. `SHA256SUMS.sig`는 릴리스 워크플로가
  저장소의 비밀로만 보관하는 키로 만든 `SHA256SUMS`의 OpenSSH 서명(Ed25519, 네임스페이스 `veridger-release`)입니다. 공개키는 모든
  설치기와 호스트 업데이터(`install*.sh`, `install*.cmd`, `veridger-updater.sh`, `veridger-updater.cmd`), 관리 웹의 업데이트 확인에
  내장되어 있으며, 옵션, 환경 변수, 설정 어느 것으로도 바꾸거나 검사를 끌 수 없습니다.

  ```text
  ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing
  SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk
  ```

  서명을 먼저 검증하고, 그다음 각 파일을 `SHA256SUMS`의 해시와 대조합니다. 릴리스에 `SHA256SUMS.sig`가 없거나, 서명이 손상되었거나
  위조되었거나, 다른 키나 네임스페이스로 만들었거나, 서명한 뒤 `SHA256SUMS`가 바뀌었거나, `ssh-keygen`(OpenSSH 8.0 이상, Windows는
  선택 기능인 OpenSSH 클라이언트)이 없으면 아무것도 설치하거나 스테이징하지 않고 이유와 함께 중단합니다. 11.0.0 이전 릴리스에는
  서명이 없으므로 11.0.0 이후의 설치기는 그 릴리스를 내려받지 않습니다. 그런 릴리스는 해당 릴리스의 설치기로 설치하거나 직접 빌드한
  디렉터리(`--jars`)로 설치합니다.
- **서명 하나는 릴리스 하나.** `SHA256SUMS`의 첫 줄은 `# veridger-release vX.Y.Z`이며 파일의 나머지와 함께 서명됩니다. 스크립트는
  서명을 검증한 뒤 이 줄을 읽습니다. 줄은 요청한 릴리스(스크립트의 버전 또는 `--version=vX.Y.Z`, 호스트 업데이터와 관리 웹에서는
  설치하려는 릴리스)를 가리켜야 하며, `latest`이면 어느 릴리스든 되고 스크립트가 그 릴리스를 표시합니다. 이전 릴리스에 서명된
  `SHA256SUMS`와 jar를 새 릴리스에 끼워 넣을 수 없고(롤백), 이 줄이 없는 파일은 거부합니다.
- **릴리스의 스키마.** `SHA256SUMS`의 둘째 줄은 `# veridger-required-schema V<n>`입니다. 릴리스의 가장 높은 스키마 파일
  (`V<n>__*.sql`)을 릴리스 워크플로가 적으며, 파일의 나머지와 함께 서명됩니다. 관리 웹의 업데이트 화면은 릴리스에 필요한 스키마
  버전을 서명과 릴리스 줄을 검증한 뒤 이 줄에서만 읽고, 서명되지 않은 GitHub Release 본문에서는 읽지 않습니다. 이 줄이 없거나
  형식이 틀리면, 또는 [스키마 자동 업데이트](#postgresql-스키마-자동-업데이트)를 설정하지 않은 호스트에서 `V<n>`이 설치된 스키마보다
  새로우면 업데이트를 거절합니다. 설치기와 호스트 업데이터에는 이 줄이 필요하지 않습니다. 이들은 `SHA256SUMS`의 주석 줄을 무시하며,
  호스트 업데이터는 검증한 jar의 스키마 파일을 비교합니다.
- **ssh-keygen.** Linux와 macOS에서 root로 도는 스크립트(`install.sh`, `veridger-updater.sh`)는 `/usr/bin/ssh-keygen` 또는
  `/bin/ssh-keygen`만 실행하고 `PATH`에서 찾은 것은 쓰지 않습니다. 사용자로 도는 `install-hook.sh`는 같은 위치를 먼저 쓰고 없을 때만
  `PATH`를 봅니다. Windows에서는 Windows가 알려 주는 시스템 폴더의 `System32\OpenSSH`에 있는 `ssh-keygen.exe`만 쓰며(`SystemRoot` 같은 환경 변수나
  `PATH`로 고르지 않습니다), 없으면 OpenSSH
  클라이언트를 추가하라고 안내하고 중단합니다. ssh-keygen이 서명을 거부하면 그가 한 말의 첫 줄이 메시지에 들어갑니다.
- **호스트 업데이터.** 호스트 업데이터(`veridger-updater.sh`, `veridger-updater.cmd`)는 요청한 버전의 `SHA256SUMS`를 받아 서명과 릴리스
  줄을 검증하고, 관리 웹은 무엇이든 스테이징하기 전에 검증합니다. 18.2.0부터는 업데이트가 업데이터 스크립트도 같은
  서명된 목록으로 확인한 뒤 릴리스의 것으로 바꿉니다. 그보다 옛 호스트 업데이터는 스크립트를 그대로 둡니다. 설치기가 설치하는
  릴리스의 업데이터를 함께 설치하며, 관리 웹의 업데이트는 주 버전 업그레이드가 아니므로(주 버전은 설치기로 안내합니다) 11.0.0으로의
  이동은 언제나 설치기를 실행합니다. 11.0.0 이전에 설치한 호스트는 서명을 검증하지 않는 옛 업데이터를 그대로 갖고 있으므로, 11.0.0으로
  올린 기존 호스트는 install을 한 번 다시 실행해야 업데이터가 서명을 검증합니다. 업그레이드한 뒤 실행하고, 옛 설치의 업데이트
  버튼에 기대지 마십시오. 서명된 `SHA256SUMS`가 업데이터를 나열하면 설치기는 반드시 내려받아야 하고 해시가 맞아야 하며, 검증된
  릴리스를 쓸 때 설치기 옆의 복사본도 `SHA256SUMS`와 대조합니다.
- **`ledger-server-tool.jar`.** 18.1.0부터 릴리스에는 서버 명령을 담은 이 jar가 있으며, 18.1.0 이상의 설치기와 호스트 업데이터가
  다른 jar와 같은 폴더에 놓습니다. 18.0.0의 업데이터는 자신이 아는 jar 세 개만 설치하므로, 18.0.0에서 업데이트 화면으로 올리면 이 jar는
  빠집니다. 다음 업데이트나 설치기 실행이 jar를 놓을 때까지 `ledger-cli.jar`가 같은 명령을 실행합니다. 18.0.0으로 직접 되돌릴 때는
  `ledger-server-tool.jar`를 지웁니다.
- **버전 하한.** 호스트 업데이터는 설치된 버전보다 새롭지 않은 릴리스를 거부합니다. 설치된 버전은 jar 폴더의 `.installed-version`에서,
  없으면 설치된 jar의 매니페스트에서 읽습니다. `X.Y.Z` 버전을 담지 않은 버전 파일이나 매니페스트를 읽을 수 없는 jar는 업데이트를
  멈춥니다. 알 수 없는 하한을 하한 없음으로 취급하지 않습니다. `ledger-server-tool.jar install`은 업데이터를 설치할 때 버전을 기록하며 버전을
  읽을 수 없으면 멈춥니다. `install.sh`와 `veridger-updater.sh`는 별도의 스크립트 런타임을 요구하지 않습니다. 업데이터는 스키마
  업데이트의 데이터베이스 백업과 마이그레이션을 각각 4시간 15분, 2시간 15분의 시간 제한으로 실행하고(데이터베이스 명령의 제한보다 15분 김),
  Linux 업데이터의 systemd 유닛은 7시간을 허용합니다. 그래서 긴 백업은 유닛의 종료가 아니라 업데이터의 롤백으로 끝납니다.
- **서비스가 쓸 수 있는 폴더.** 두 호스트 업데이터(`veridger-updater.sh`, `veridger-updater.cmd`)는 인자와 비링크 경로를 검증한 뒤
  `ledger-server-tool.jar host-update apply`로 직접 넘기는 얇은 실행기입니다. 서비스 계정이 업데이트 폴더(Windows의 `etc\update`와 그 아래
  `etc\update\staged`)를 수정할 수 있으므로 `host-update apply`는 실행 내내 고정 디렉터리 핸들(Windows에서는 `FILE_SHARE_DELETE` 없이,
  Linux에서는 링크를 따라가지 않는 파일 기술자로)로 `etc`, `lib`, 업데이트 디렉터리를 열어 두어 실행 중 이름 변경·삭제·링크나 정션
  치환을 막습니다. 서비스가 쓸 수 있는 업데이트 디렉터리 안의 `SHA256SUMS`는 신뢰하지 않고, 고정 Ed25519 키로 HTTPS에서 받은 `SHA256SUMS`와
  `SHA256SUMS.sig`를 검증하며, 스테이징된 JAR를 비공개 작업 디렉터리로 복사한 뒤 해시를 대조하고, `status.properties`를 원자적으로
  기록하며, `request.properties`가 없으면 즉시 끝납니다.
- **직접 빌드한 jar.** `--jars`로 준 디렉터리에 `SHA256SUMS`와 `SHA256SUMS.sig`가 모두 없으면 그대로 사용합니다. 직접 빌드한 것은
  서명이 없기 때문입니다. 둘 중 하나라도 있으면 둘 다 있어야 하며, 서명과 모든 해시를 검증합니다.
- **직접 확인.** 내려받은 파일을 직접 확인하려면 다음을 실행합니다(Windows에서는 두 번째 명령을 `cmd.exe`에서 실행합니다. `<`가 파일을 바꾸지 않고 넘깁니다).

  ```sh
  printf 'veridger-release namespaces="veridger-release" %s\n' 'ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing' > allowed_signers
  ssh-keygen -Y verify -f allowed_signers -I veridger-release -n veridger-release -s SHA256SUMS.sig < SHA256SUMS
  sha256sum -c SHA256SUMS --ignore-missing
  ```

  `SHA256SUMS`의 첫 줄이 내려받은 버전의 `# veridger-release vX.Y.Z`인지도 확인합니다.

  첫 명령은 위 지문과 함께 `Good "veridger-release" signature`를 출력합니다. 문구만이 아니라 지문을 대조합니다. 서명 키가 바뀌면
  스크립트의 새 릴리스가 나옵니다. 이전 키가 서명하지 않은 다운로드가 아니라 신뢰하는 출처에서 받습니다.

### Linux 서버

root로 실행합니다. 사용자 `veridger`가 없으면 만들고, `prepare-host`(Java)가 `/opt/<name>`(root, 0755), `/etc/<name>`(서비스 사용자, 0750), 그 아래
`drivers` 폴더(root, 0755)와 `secrets` 폴더 및 그 아래의 `common`, `admin`, `mcp` 폴더, 키 폴더 `/var/lib/<name>.attachment-keys`(서비스 사용자, 0700)를 만들고, jar와 드라이버를 복사하고, 유닛을 `/etc/systemd/system`에 렌더하며, 유닛은 이어서 활성화합니다.
비밀은 서비스 사용자가 저장합니다. 설치 프로그램이 렌더하지 않은 파일을 렌더한 파일이 대체하면 그 파일은 `<file>.backup`으로 보관합니다.

```sh
sudo deploy/install.sh --jars=dist --driver-jar=<driver-jar> --driver-class=<driver-class> --owner-account=<ddl-account> --app-account=<app-account> --jdbc-url=<jdbc-url>
```

설치 프로그램은 서비스 둘(`<name>`과 `<name>-admin`, 기본값은 `veridger`와 `veridger-admin`)을 활성화하고 재시작하며, 최소 권한 호스트 업데이터(`veridger-updater.sh`, systemd `.path` 유닛으로 트리거)도 함께 설치합니다. `systemctl status veridger veridger-admin`으로 확인합니다. 대화형 터미널에서 `--jars`와 필수 옵션을 생략하면 `deploy/install.sh`가 자신의 버전에 해당하는 릴리스를 내려받아 `SHA256SUMS`의 서명과 모든 해시를 검증하고 빠진 값을 물어봅니다.

JDBC 드라이버는 사용자의 것입니다. Veridger의 서명이 이를 보증하지 않으며, 출처는 운영자가 책임집니다. 설치기는 심볼릭 링크이거나 일반 파일이 아닌 드라이버와, 파일 이름에 글자·숫자·`. _ + -` 이외의 문자가 있는 드라이버를 거부합니다. 파일을 root만 열 수 있는 새 폴더로 한 번 복사하고, 그 사본만 설치하며(서비스 사용자만 접근할 수 있는 `/etc/<name>/drivers`와 스키마 업데이트), 그 SHA-256을 출력합니다(`install.sh: the JDBC driver <name> that is installed has SHA-256 <digest>.`). 이 값을 드라이버 배포처가 알려 주는 SHA-256과, 또는 믿을 수 있는 컴퓨터에서 배포처로부터 HTTPS로 내려받은 사본에 `sha256sum <file>`로 구한 값과 비교합니다. 다르면 올바른 파일로 다시 설치합니다.

### 밖에서 접근하기

두 서버는 `127.0.0.1`에서만 수신하며, 이를 바꾸는 설정은 없습니다. 다른 컴퓨터에서 접근하게 하려면 운영자가 같은 호스트에 역방향 프록시와 TLS 인증서를
운영자가 고른 도구로 둡니다. 설치기는 프록시 설정을 쓰지 않고, 인증서를 발급하지 않으며, 갱신 장치를 설치하지 않습니다. 프록시는 `127.0.0.1:8765`(MCP 서버)와
`127.0.0.1:8865`(관리 웹)로 연결하고 클라이언트의 `Host` 헤더를 그대로 넘깁니다. 각 서비스에는 프록시가 그 서비스를 위해 넘기는 호스트 이름 하나를
`--mcp-host=<host>`와 `--admin-host=<host>`로 줍니다. 그 이름은 해당 서비스의 `Host` 검사에서 `127.0.0.1`과 `localhost`(항상 허용)에 더해 허용됩니다.
관리 웹의 이름이 있으면 설치기가 그에 맞는 passkey 설정도 씁니다(위의 옵션 참조). 관리 웹은 루프백 주소에서 온 `X-Forwarded-For`와 `X-Forwarded-Proto`만
신뢰하므로, 프록시는 이 두 헤더를 자신이 받은 연결의 주소와 스킴으로 덮어써야 합니다(리다이렉트와 WebAuthn 출처 확인 및 요청 기록에 쓰이며, 자격 증명 속도 제한은 `ledger.admin.lockout.global-delay`를 쓰므로 클라이언트 주소별로 잠그지 않습니다). 오래 유지되는 MCP 연결(Streamable HTTP)에는 충분히 긴 프록시 타임아웃이
필요합니다. 인증서, 그 갱신, 방화벽도 운영자의 몫입니다.

MCP 서버는 첨부 명령의 파일 전송 경로인 `GET /attachments/download`, `GET /attachments/upload-chunk`, `POST /attachments/upload-chunk`, `ledger-cli`가 없는 에이전트의 `PUT /attachments/upload-chunk`(파일 전체)와
`tests-upload`의 테스트 결과 파일 전송 경로인 `GET /tests/ingest-chunk`, `POST /tests/ingest-chunk`(최대 약 272 KiB의
`multipart/form-data` 청크)도 제공합니다. 이 경로의 자격은 베어러 토큰이 아니라 헤더 `X-Veridger-Download` 또는 `X-Veridger-Upload`에 담긴 단기 서명 티켓입니다.
따라서 프록시, 터널, 서버 앞의 접근 게이트웨이는 바로 이 요청들을 **클라이언트에게 사용자 로그인을 요구하지 않고**, 헤더를 바꾸지 않은 채
MCP 서버로 전달해야 합니다. 그 밖의 경로는 운영자가 원하는 인증 뒤에 둘 수 있으며, OAuth를 켜면 다음 문단의 경로도 예외입니다. 서버는 유효한 티켓이 없는 요청을 `403`으로 거부합니다.
자세한 내용은 [첨부](mcp.ko.md)를 참조하세요.

OAuth를 켜면(`ledger.mcp.oauth.enabled`) 원격 MCP 클라이언트가 스스로 OAuth로 로그인하므로, 프록시는 MCP 서버 호스트 이름의 다음 경로도
**클라이언트에게 사용자 로그인을 요구하지 않고** `Authorization` 헤더를 바꾸지 않은 채 MCP 서버로 전달해야 합니다. `/mcp`,
`/.well-known/oauth-protected-resource`와 그 아래 경로, `/.well-known/oauth-authorization-server`, `/.well-known/jwks.json`, `/oauth/token`,
`/oauth/revoke`, 그리고 `ledger.mcp.oauth.dcr-enabled`가 켜져 있으면 `/oauth/register`입니다. MCP 서버는 `/mcp`로 오는 모든 요청의 베어러 토큰이나
OAuth 액세스 토큰을 직접 검사하고, 토큰이 없는 요청에는 `401`로 답합니다. 이 경로들의 스킴과 호스트 이름은 `ledger.mcp.oauth.public-url`의 것입니다.
관리 웹의 `/oauth/authorize`와 동의 화면은 소유자의 브라우저만 열므로 관리 웹의 다른 경로처럼 운영자의 로그인 뒤에 두어도 됩니다. 관리 웹도
소유자에게 로그인을 요구합니다. 절차는 [원격 MCP 클라이언트 연결](remote-mcp-clients.ko.md)에 있습니다. 프로젝트에서 CI 업로드 토큰이나 OIDC 교환을 쓸 때는
프록시가 `/api/ci/*`도 사용자 로그인을 요구하지 않고 `Authorization` 헤더를 바꾸지 않은 채 MCP 서버로 전달해야 합니다(MCP 서버가 요청마다 CI 베어러 자격 증명이나
OIDC JWT를 검사하며 `/mcp`와 `/oauth/*`에서는 CI 자격을 거부합니다).

### Windows: 개인 PC 또는 서버

관리자 권한 프롬프트에서 실행합니다. 스크립트의 인자는 아래 순서이며, 서비스는 Spring Boot 문서가 Windows 서비스로 안내하는 WinSW로 등록합니다. WinSW
실행 파일은 JDBC 드라이버처럼 직접 구하며, 설치기는 이를 동봉하거나 내려받지 않습니다. 이 파일은 WinSW 2.12.0(서비스 정의가 맞춰진 버전,
https://github.com/winsw/winsw/releases/tag/v2.12.0 , 64비트 Windows에서는 `WinSW-x64.exe`)의 실행 파일 중 하나여야 합니다. WinSW는 서명되어 있지
않으므로 설치기는 SHA-256이 아래 값 중 하나인 파일만 받고 다른 파일은 모두 거부합니다.

| 파일 | SHA-256 |
|---|---|
| `WinSW-x64.exe` | `05b82d46ad331cc16bdc00de5c6332c1ef818df8ceefcd49c726553209b3a0da` |
| `WinSW-x86.exe` | `0c21327463a43a61f2efb227ec4afd2467fde91618cc725148c1099001ca91ae` |
| `WinSW.NET461.exe` | `b5066b7bbdfba1293e5d15cda3caaea88fbeab35bd5b38c41c913d492aadfc4f` |
| `WinSW.NET4.exe` | `923111c7142b3dc783a3c722b19b8a21bcb78222d7a136ac33f0ca8a29f4cb66` |
| `WinSW.NET2.exe` | `136ee80eb6493f45310716ab764bf958716f2f1ace00d920d45f60e792a24812` |


| 인자 | 뜻 |
|---|---|
| `--java <java-exe>` | 필수(위치 기반 호출에서는 맨 처음 인자인 `--java <java-exe>`, 이름 지정 플래그 호출에서는 `--jars=<dir>`·`--non-interactive`와 함께 `--java=<java-exe>`). 설치기를 실행하고 서비스를 등록할 `java.exe`입니다. `PATH`에서 Java를 찾지 않습니다. 공백이 있는 경로는 따옴표로 감쌉니다(거부되는 경로 참조) |
| `[--stdin]` | 선택이며 `--java <java-exe>` 바로 다음에만 줄 수 있음. 비밀번호를 터미널 대신 표준 입력에서 읽음(먼저 앱 계정의 비밀번호, 아직 저장되어 있지 않을 때만, 그다음 DDL 계정의 비밀번호). `install.sh --stdin`과 같으며 나머지 인자의 순서는 그대로임 |
| `<jars-dir>` | jar 네 개가 있는 디렉터리 |
| `<winsw-exe>` | WinSW 2.12.0의 실행 파일(위 참조) |
| `<driver-jar>` | JDBC 드라이버 jar |
| `<driver-class>` | 드라이버 클래스 |
| `<ddl-account>` | DDL 계정 |
| `<app-account>` | 앱 계정 |
| `"<jdbc-url>"` | JDBC URL, 따옴표 안에 |
| `"<name>"` | 선택, 따옴표 안에: 인스턴스 이름, 기본값 `veridger` |
| `"<more options>"` | 선택, 이름 뒤에 따옴표 안에: `render-deploy`의 다른 옵션, 예를 들어 서버의 호스트 이름 |

```bat
deploy\install.cmd --java "C:\Program Files\Java\jdk-25\bin\java.exe" dist <winsw-exe> <driver-jar> <driver-class> <ddl-account> <app-account> "<jdbc-url>"
```

외부에서 접근하는 서버는 서비스마다 호스트 이름을 더하고, 직접 준비한 역방향 프록시를 두 루프백 포트 앞에 둡니다(밖에서 접근하기 참조).

```bat
deploy\install.cmd --java "C:\Program Files\Java\jdk-25\bin\java.exe" dist <winsw-exe> <driver-jar> <driver-class> <ddl-account> <app-account> "<jdbc-url>" "veridger" "--mcp-host=<mcp-host> --admin-host=<admin-host>"
```

설치기는 모든 단계를 `--java`의 Java로 실행하고 서비스도 그 Java로 등록합니다. 설치기는 관리자 권한으로 실행되므로 관리자만 바꿀 수 있는 곳의 프로그램만 실행하며, `PATH`에서 Java를 가져오지 않습니다. `--java`는 매번(`--download`와 함께일 때도) 맨 앞에 줍니다.

경로는 거부되는 문자나 재분석 지점(파일 및 모든 상위 폴더)이 없고 절대 드라이브 경로에 실제로 존재하는 `java.exe` 파일이어야 하며, `install.cmd`가 스테이징 전에 먼저 검사합니다. 기본 배치 도구는 지역화된 ACL 주체 이름을 해석하지 않으므로, 관리자만 바꿀 수 있는 위치(예: 사용자 프로필이나 누구나 쓸 수 있는 폴더가 아닌 `C:\Program Files` 아래)에 JDK를 설치하는 것은 운영자의 책임입니다.

설치기는 어떤 jar도 실행하기 전에 스테이징 폴더(관리자 권한이면 `%SystemRoot%`, 아니면 `%LOCALAPPDATA%` 안)를 만들어 `icacls.exe`로 상속을 끊고 SYSTEM과 Administrators(비관리자 실행 시 현재 사용자 SID 포함)만 허용하도록 보호합니다(`mkdir`와 `icacls.exe` 사이에는 잠깐 상위 폴더의 권한이 적용되므로, 파일은 보호가 끝난 뒤 그 안에 새로 만든 폴더에 둡니다). 이어서 재분석 지점을 따라가지 않고 릴리스 파일(jar, 호스트 업데이터, `SHA256SUMS`와 그 서명), WinSW, JDBC 드라이버를 복사하고, 그 폴더 안에서 서명(`OpenSSH\ssh-keygen.exe`)과 WinSW 2.12.0을 포함한 모든 해시(`certutil.exe`)를 검증한 뒤 검증된 사본만 `ledger-server-tool.jar install`로 넘깁니다. 성공하든 실패하든 끝날 때 그 폴더를 지웁니다. 서비스는 `prepare-host`가 SYSTEM과 Administrators로 권한을 제한한 `C:\ProgramData\<name>`에서 그 사본을 씁니다.

JDBC 드라이버는 사용자의 것입니다. Veridger의 서명이 이를 보증하지 않으며, 출처는 운영자가 책임집니다. 설치기는 링크나 정션인 드라이버와, 파일 이름에 글자·숫자·`. _ + -` 이외의 문자가 있는 드라이버를 거부하고, 설치하는 사본의 SHA-256을 출력합니다(`The JDBC driver <name> that is installed has SHA-256 <digest>.`). 이 값을 드라이버 배포처가 알려 주는 SHA-256과, 또는 믿을 수 있는 컴퓨터에서 배포처로부터 HTTPS로 내려받은 사본에 `Get-FileHash -Algorithm SHA256 <file>`로 구한 값과 비교합니다. 다르면 제거하고 올바른 파일로 다시 설치합니다.

#### Windows 설치기의 알려진 한계

- **직접 빌드한 jar는 검증하지 않습니다.** `SHA256SUMS`와 그 서명이 없는 jar 디렉터리는 그대로 설치합니다(직접 빌드한 것은 서명되어 있지 않습니다). 설치기를 실행하기 전에 관리자만 바꿀 수 있는 폴더로 빌드하거나 jar를 복사하고, 또는 서명된 릴리스를 설치합니다(`--download`, 또는 릴리스 파일이 든 jar 디렉터리).
- **설치기 자신은 놓인 곳에서 실행됩니다.** `install.cmd`는 실행 중에 자기 파일을 읽으므로, 관리자 권한 없는 사용자 프로그램도 바꿀 수 있는 폴더(다운로드 폴더, 바탕 화면)에 둔 사본은 그 폴더만큼만 안전합니다. `install.cmd`와 `veridger-updater.cmd`를 관리자만 바꿀 수 있는 폴더(예: `C:\Program Files` 아래의 새 폴더)에 두고 그곳에서 실행합니다.
- **NTFS 로컬 드라이브만 지원합니다.** ReFS, FAT, exFAT 드라이브와 `subst`로 만든 드라이브에 설치하는 것은 지원하지 않습니다. 설치기는 NTFS 로컬 드라이브가 제공하는 것, 곧 폴더와 비밀을 제한하는 접근 제어 목록(ACL), 사용하는 경로의 링크와 정션 거부, 파일의 원자적 교체에 의존합니다. 접근 제어 목록이 없는 볼륨(FAT, exFAT)에 있는 설치 폴더는 거부하지만, ReFS 드라이브나 `subst` 드라이브는 구분하지 않습니다.
- **서비스 계정은 내장 계정이거나 가상 계정입니다.** `--service-account`는 `virtual`, `NT AUTHORITY\LocalService`, `NT AUTHORITY\NetworkService`, `LocalSystem`(컴퓨터의 모든 권한을 가집니다)을 받습니다. 일반 계정은 비밀번호가 필요한데 설치기에는 받을 방법이 없고, 도메인의 관리형 서비스 계정은 도메인 관리자가 준비하는 계정입니다. 설치기는 둘 다 설정하지 않습니다.
- **인자에 쓸 수 없는 문자가 있습니다.** `install.cmd`, `install-hook.cmd`, `veridger-updater.cmd`는 인자가 비어 있거나 너무 길 때, `& | < > ^ % !` 가운데 하나나 안쪽 따옴표가 있을 때, 백슬래시 두 개로 끝날 때 `refused argument`로 멈춥니다. 값 끝의 백슬래시 하나는 `install.cmd`와 `install-hook.cmd`가 그대로 넘기지만(`--hosts` 목록은 백슬래시로 끝날 수 없습니다), `veridger-updater.cmd`는 하나도 거부합니다. JDBC URL에 그런 문자가 필요하면 `--jdbc-url`을 빼고 설치기의 질문에 답합니다.

릴리스를 내려받아 `SHA256SUMS`의 서명과 모든 해시를 검증하는 대화형 설치는 `deploy\install.cmd --java <java-exe> --download [vX.Y.Z|latest]`로 실행합니다(기본값은 스크립트의 릴리스). Windows 기본 시스템 도구(`curl.exe`, 선택 기능인 OpenSSH 클라이언트의 `OpenSSH\ssh-keygen.exe`, `certutil.exe`, `icacls.exe`, `whoami.exe`)만 씁니다. 설치기는 관리 웹 업데이트를 위한 호스트 업데이터 스크립트(`veridger-updater.cmd`)도 작업 스케줄러에 함께 등록합니다.

#### 거부되는 경로

설치 홈(`render-deploy`와 `prepare-host`의 `--home`이며 `install.cmd`는 `C:\ProgramData\<name>`으로 정합니다)과 Java 경로(`--java`)는 서비스 정의(XML 파일, YAML 설정, 명령줄)에 기록되므로 허용 문자 목록이 있습니다. 드라이브 문자 다음에, 모든 문자 체계의 글자(한글 폴더, `café`), 결합 문자, 숫자, 괄호, `. _ + -`로 이루어진 이름이 올 수 있고, Java 경로의 이름에는 공백도 올 수 있습니다(`Program Files (x86)`처럼). 그래서 `C:\Program Files (x86)\Java\jdk-25\bin\java.exe`와 `C:\Program Files\자바\jdk-25\bin\java.exe`의 이름을 받아들입니다(파일을 바꿀 수 있는 계정도 함께 검사합니다. 위 참조). 그 밖의 문자는 모두 거부하며, 통과시키려고 이스케이프하지 않습니다. 따옴표, `'`, `%`, `&`, `|`, `^`, `$`, `!`, `;`, `<`, `>`, 역따옴표, `=`, `,`, `#`, 중괄호와 대괄호, 이름 안의 역슬래시, 줄 끝, 보이지 않는 유니코드 문자(폭 없는 공백, 오른쪽에서 왼쪽 재정의)는 서비스의 XML, YAML, 서비스 명령줄, `cmd.exe`, PowerShell마다 이스케이프가 다르거나 그곳에서 문법으로 읽히기 때문입니다(`%`는 `cmd.exe`가 확장하고, `&`와 `|`는 명령을 끝내며, `$`와 역따옴표는 PowerShell이 읽습니다). 그런 문자가 든 경로는 설치기가 가장 먼저 실행하는 `render-deploy --check`가 아무것도 바꾸기 전에 거부하고, `install.cmd`도 다른 무엇보다 먼저 같은 목록으로 `--java`를 검사합니다. 설치 홈에는 공백이 없습니다(서비스가 인자를 명령줄 하나로 받기 때문). 공백 없는 폴더를 고릅니다. 서비스 XML은 `& < > " '`를 어쨌든 이스케이프하므로, 다른 곳에서 온 값도 파일을 올바른 XML로 유지합니다. Linux 설치기도 Java 경로에 같은 이름(공백 제외)을 받아들입니다.

#### PostgreSQL 스키마 자동 업데이트

최신 설치기를 `--pg-dump=<path>`와 함께 한 번 실행합니다. 값은 Linux에서는 `pg_dump`, Windows에서는 `pg_dump.exe`의 절대 경로입니다. 기존 설치도 이 설정은 한 번 필요합니다. DB 서버와 메이저 버전이 같은 클라이언트와 단일 호스트 및 데이터베이스 이름이 있는 PostgreSQL JDBC URL을 사용합니다. URL에는 `sslmode`를 지정할 수 있습니다. 설치할 때 입력한 DB 소유자 자격 증명은 호스트 업데이터의 전용 디렉터리에 저장됩니다. DB 주소, 스키마 또는 소유자 자격 증명이 바뀌면 다시 설정합니다.

같은 주 버전 내에서 업데이트할 때 관리 웹은 먼저 서명된 `SHA256SUMS`에서 릴리스에 필요한 스키마 버전을 읽고, 호스트에 스키마 업데이트가 설정되지 않았는데 그 버전이 설치된 스키마보다 새로우면 업데이트를 거절합니다. 호스트는 설치본과 새 JAR의 마이그레이션을 비교합니다. 변경이 있으면 두 서비스를 중지하고, DB를 백업한 뒤 마이그레이션과 앱 계정 권한 갱신을 적용합니다. 이후 두 서비스를 시작하고 상태를 확인합니다. 백업은 Linux의 `/opt/<name>/backup-*` 또는 Windows의 `C:\ProgramData\<name>\lib\backup-*`에 남습니다.

마이그레이션 시작 후 실패하면 JAR 디렉터리의 `.schema-update-in-progress`에 백업 위치와 대상 버전이 기록됩니다. 백업 폴더의 `backup.log`와 `migration.log`를 확인해 대상 버전의 마이그레이션을 완료하거나 백업과 일치하는 DB 및 JAR를 복원합니다. DB와 두 서비스가 일치하는 버전으로 정상 동작할 때 복구 표시를 제거합니다. 주 버전 변경에는 기존 설치 절차를 적용합니다.

모든 것은 `C:\ProgramData\<name>`에 놓입니다. 서비스는 각자의 가상 계정(MCP 서버는 `NT SERVICE\<name>`, 관리 웹은
`NT SERVICE\<name>-admin`)으로 실행하고(다른 계정으로 설치한 곳은 그 계정을 유지하며, `--service-account=<account>`로 두 서비스가
함께 쓸 내장 계정 하나를 정할 수도 있습니다), 실패하면 다시 시작하며(WinSW 설정), 로그는 `logs` 폴더에 씁니다. `prepare-host`는
폴더를 SYSTEM과 Administrators 외 모든 계정에게 닫고 같은 단계에서 서비스에 필요한 접근을 줍니다(Java가 ACL로 합니다).

설치기나 호스트 업데이터가 파일을 바꾸는 동안에는 두 서비스를 사용 안 함으로 두어, 실패 뒤의 다시 시작이 그 사이에 서비스를 띄우지
못하게 합니다. 실행이 끝나면 시작 유형을 되돌립니다. 실행이 밖에서 끊겨 사용 안 함으로 남으면 설치기를 다시 실행하십시오.

| 폴더 | MCP 서버 | 관리 웹 |
|---|---|---|
| `lib`, `lib\run`, `etc`, `etc\drivers` | 읽기와 실행 | 읽기와 실행 |
| `etc\driver-state` | 읽기 | 변경 |
| `etc\update` | 없음 | 변경 |
| `logs` | 변경 | 변경 |
| `data` | 변경 | 통과 |
| `data\attachments` | 변경 | 읽기 |
| `attachment-keys`, `etc\secrets\common` | 읽기 | 읽기 |
| `etc\secrets\mcp` | 읽기 | 없음 |
| `etc\secrets\admin` | 없음 | 읽기 |

서비스는 설치 폴더 자체의 목록도 읽습니다. 아래의 파일과 폴더는 이 권한을 물려받지 않습니다. Java가 프로그램 경로를 확인할 때 위의
모든 폴더의 목록을 읽기 때문입니다. Veridger가 권한을 쓴 폴더는 위쪽 폴더의 권한을 받지 않으므로, 위에서
(`icacls` 등으로) 권한을 바꿔도 그 폴더 안으로 들어가지 않습니다. 18.4.0 이전에 설치한 곳은 설치기를 다시 실행하면 적용됩니다.

OAuth 서명 키 폴더는 MCP 서버만 씁니다. 두 서비스가 계정 하나를 쓰면 그 계정은 각 행의 더 넓은 권한을 가집니다. 가상 계정은 서비스가
등록되어 있을 때만 있으므로, 설치기는 파일 권한을 주기 전에 두 서비스를 시작하지 않고 등록하며, 실행이 실패하면 등록한 것을 지웁니다.

**가상 계정으로 전환.** 같은 옵션에 `--service-account=virtual`을 더해 설치기를 다시 실행합니다. 서비스를 멈추고, 설치의 모든 파일에서
(설정이 가리키는 홈 밖의 첨부·키 폴더 포함) 이전 계정의 항목을 새 두 계정의 항목으로 바꾼 뒤 서비스를 다시 시작합니다. 실패하면 계정과
ACL을 되돌리고 서비스를 이전대로 시작합니다. 같은 실행에서 데이터베이스 스키마까지 올렸다면 새 프로그램과 새 계정을 그대로 두고 서비스는
멈춘 상태로 남습니다([운영](operations.ko.md) 참고). 옵션 없이 실행하면 계정을 유지하고 전환 방법을 한 줄로 알립니다. 호스트 업데이터는
계정을 유지합니다. 전환이 도중에 끊기면(컴퓨터가 다시 시작되거나 설치기가 닫힌 경우) 설치기를 다시 실행합니다. 전환이 프로그램
폴더까지 적용된 뒤라면 `--service-account` 없이 실행해도 끝까지 마치며, 같은 옵션을 주는 것은 언제나 됩니다. 계정은 설치기만 바꿉니다.
직접 실행한 `prepare-host`와 `render-deploy`는 설치된 것과 다른 계정을 거절합니다. 전환하면 OAuth 서명 키 폴더의 소유자가 MCP 서버 계정이
됩니다(`prepare-host --regrant`도 같게 합니다).

비밀은 설치한 사용자의 것입니다. 비밀 폴더, 용도별 폴더, 홈의 `attachment-keys` 폴더와 그 안에 만드는 비밀은 설치한 사용자(모든 권한)와
그것을 읽는 서비스(읽기만)의 ACL로 만들어지고 다른 누구에게도 접근이 없습니다. 다만 용도별 폴더 셋과 그 안의 비밀은 `SYSTEM`도 읽습니다(비밀 폴더 자체, 첨부 키,
서명 키는 읽지 못합니다). 그래서 서비스는 읽을 수 있고 에이전트가 실행되는 계정은 읽을 수
없습니다.
서비스에 넘기는 것은 없으므로(설치한 사용자가 소유자로 남고, 서명 키 폴더처럼 서비스가 닫은 폴더만, 계정 전환과 그 되돌리기, `prepare-host --regrant`가 `takeown.exe`로 가져왔다가 돌려줍니다) `ledger-server-tool`의 소유자 명령은 설치한 사용자에게 계속 동작하고, 설치기를 다시
실행해도 모든 것이 그대로입니다. 같은 사용자로 다시 실행합니다(개인판은 사용자가 한 사람입니다). 소유자 작업은 관리 웹에서도 합니다(관리 웹 절 참고: 패스키 또는
OpenID Connect로 로그인하고, 첫 패스키는 `passkey-code`로 등록합니다). 개인 PC에서는 관리 웹을 `http://localhost:8865`로 엽니다(포트는 `--admin-port=<n>`입니다). 관리 웹은
`Secure` 세션 쿠키를 설정하는데, 주요 브라우저는 `localhost`를 보안 컨텍스트로 취급하므로 이를 받아들이고, 패스키도 `localhost`에서는 HTTPS 없이 동작합니다.

### 첫 설정

설치 스크립트는 `setup`을 호출하며, 업그레이드한 뒤나 직접 준비한 데이터베이스에서는 운영자가 직접 실행합니다. 새 장부는 처음에 담을 데이터가 필요하므로 `ledger-server-tool`은
시드 번들을 함께 가지고 있습니다. 시드 번들은 `ledger-seed/src/main/resources/org/veridger/seed`의 텍스트 파일 `issue-categories.tsv`와 `install-defaults.properties`이며,
빌드가 이 파일을 그대로 `ledger-server-tool.jar`에 넣습니다. `ledger-server-tool`은 명령이 처음 필요로 할 때 클래스패스에서 이 파일을 읽고 모든 줄을 검사합니다. 파일이 없거나
잘못된 줄이 있으면 데이터베이스를 건드리기 전에 `SEED_UNAVAILABLE`로 멈춥니다. 시드에는 기본 이슈 분류 14개(코드, 한국어·영어 이름과 설명)와 설치 기본값(인스턴스
이름과 두 포트)이 들어 있으며, 비밀값은 없습니다. 시드를 읽는 데에는 데이터베이스 드라이버도 임시 파일도 필요하지 않습니다. 장부는 언제나 운영자가 설치한 데이터베이스
시스템에 저장되며, `ledger-server-tool.jar`에는 JDBC 드라이버가 없습니다. H2 드라이버나 H2의 JDBC URL을 등록하려 하면 `driver-register`와 관리 웹의 드라이버 화면이
거절합니다.

`setup [--owner-account=<account>] [--app-account=<account>] [--stdin]`은 `migrate`의 옵션을 그대로 받고, 다음 네 가지를 이 순서로 합니다.

1. `migrate`와 똑같이 스키마를 마이그레이션하고 앱 계정의 부여를 적용합니다.
2. 앱 계정의 연결로, 그 계정이 스키마를 쓸 수 있는지 확인합니다. `migrate`나 `setup`에 `--app-account=<account>`를 주면 표 권한과 함께 스키마 사용 권한도
   줍니다. 그 권한이 빠져 있으면 `setup`은 종료 코드 `3`으로 멈추고, 계정을 밝히며 `setup --app-account=<account>`(또는 `migrate --app-account=<account>`)를
   실행하라고 알려 줍니다. 그 시점에는 그 밖의 것이 바뀌지 않았으며, 그 단계를 한 뒤 `setup`을 다시 실행하면 멈춘 곳에서 이어집니다.
3. 장부에 아직 없는 시드 코드를 `code-set`과 관리 웹이 쓰는 서비스로 추가합니다. 코드 개정 번호와 소유자 감사 기록이 그대로 남습니다. 이미 있는 코드는 절대 바꾸지
   않습니다. 이름을 바꾸거나 사용 중지한 코드는 운영자가 둔 그대로 남습니다.
4. 시드와 데이터베이스를 코드 개수와 SHA-256 다이제스트로 대조하고 보고를 출력합니다. `setup`을 다시 실행해도 아무것도 바뀌지 않고 같은 보고가 나옵니다. 시드와 다른 운영자의
   코드는 바뀐 것으로 세고 그대로 둡니다.

설치 기본값은 시드 번들의 `install-defaults.properties` 한 곳에 적습니다. `render-deploy`와 `prepare-host`는 옵션을 주지 않으면 이름과 포트를 거기서 가져오고, 설치 스크립트는
`install-default <name>`(`instance-name`, `mcp-port`, `admin-port`)으로 받으므로 어느 스크립트도 기본값의 사본을 갖지 않습니다.

### 서버가 시작하는 방식

설치의 서비스가 떠서 상태 확인을 통과하면, 설치기는 서버 프로그램(MCP 서버, 관리 웹, `ledger-server-tool`)을 풀어 두고 그 호스트에서
학습 실행을 해 [AOT 캐시](https://docs.spring.io/spring-boot/reference/packaging/aot-cache.html)를 만듭니다. 학습 실행은 설치의 설정을 쓰며
서버가 요청을 받기 전에 끝납니다. Linux에서 서비스의 학습 실행은 서비스 계정으로 돕니다. **캐시는 다음 시작부터 쓰입니다.** 캐시 때문에 서비스를 다시 띄우지 않으며, 그때까지는 jar에서
실행합니다. 만드는 데 1~2분이 걸리고 그동안 서비스는 동작합니다. `<lib>`(Linux `/opt/<name>`, Windows `<home>\lib`) 아래의 배치는
다음과 같습니다.

| 경로 | 내용 |
|---|---|
| `<program>.jar` | 배포 jar 그대로. 서명, 판본, 백업의 기준입니다 |
| `run/<program>/<digest>-<id>/` | 그 jar를 푼 사본과 캐시 `app.aot` |
| `run/<program>.args` | 서비스가 시작할 때 읽는 Java [인자 파일](https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html) |

서비스는 `java ... @<lib>/run/mcp.args ...`로 실행합니다. 서버 명령도 `java @<lib>/run/server-tool.args <command>`로 더 빨리 시작하며,
`java -jar <lib>/ledger-server-tool.jar <command>`도 계속 됩니다. 서비스는 `run` 폴더를 읽을 수 있고 쓸 수 없습니다.

- **디스크.** 세 프로그램마다 약 160MB이고, 갱신하는 동안에는 그 두 배입니다.
- **만드는 때.** 설치기를 실행할 때마다, 호스트 업데이터가 갱신할 때마다, 서비스의 상태 확인이 끝난 뒤에 만듭니다. 업데이터는 성공을
  먼저 기록합니다. 학습 실행이 실패하면 경고만 하고 설치도 갱신도 실패하지 않으며, 그 프로그램은 jar에서 시작합니다. 실행이 중간에
  멈춰 캐시를 다 만들지 못한 프로그램도 같습니다. 학습 실행이 읽는 드라이버, 설정, 비밀을 확인할 수 없거나 다른 계정이 바꿀 수 있어도
  그 서비스는 캐시를 받지 않습니다. 경고에 그 경로가 나오며, 그것을 바로잡은 뒤에 설치기를 다시 실행해야 만들어집니다.
- **Windows의 업데이터.** `SYSTEM`으로 실행되며 학습 실행을 위해 비밀의 용도별 폴더 셋을 읽습니다. 이전 릴리스로 설치한 곳은 이 릴리스의
  설치기를 한 번 실행해야 그 읽기 권한이 붙습니다. 그 전의 갱신은 새 jar를 캐시 없이 더 느리게 시작하고 경고합니다.
- **Java가 바뀐 경우.** JVM은 다른 Java 릴리스의 캐시를 쓰지 않습니다. 서버는 더 느리게 시작하고 로그에 이유가 남습니다. 설치기를 다시
  실행하면 캐시를 새로 만듭니다.
- **jar를 손으로 바꾸지 마십시오.** 서비스는 이전 jar를 푼 사본을 계속 실행합니다. 설치기를 실행하거나, 인자 파일을 jar로 되돌리는
  `prepare-host`를 실행하십시오.
- **18.4.0 이전에 설치한 곳**은 설치기를 한 번 다시 실행하면 적용됩니다. 18.4.0으로의 갱신은 이전 릴리스의 업데이터가 하며 jar만 바꿉니다.

### 설치 뒤

1. `ledger-cli mcp-check`로 MCP 서버를 확인합니다. Linux에서는 서비스 계정으로 실행합니다. 이 계정에는 홈 폴더가 없으므로 설치의 데이터
   폴더를 홈으로 줍니다. 그 폴더에는 다른 계정이 들어갈 수 없습니다. 설치기가 마지막에 그 호스트에 맞는 이 명령을 보여 줍니다.

   ```sh
   sudo -u veridger java -Duser.home=/var/lib/veridger -jar /opt/veridger/ledger-cli.jar \
     --ledger.secrets.instance=veridger mcp-check --url=http://127.0.0.1:8765/mcp
   ```

   등록된 드라이버가 없으면 MCP 서버는 이유를 밝히고 멈추며, 관리 웹은 로그인 화면만 제공하는 설정 모드로 시작합니다.
   그 화면이 `ledger-server-tool driver-register`로 드라이버를 등록하라고 알려 줍니다(데이터베이스가 없으면 로그인에 쓸 패스키가 없으므로 관리 웹의 드라이버 화면은 콘솔 화면입니다).
2. 소유자 쪽 설정을 합니다. `project-add`, `code-set`을 실행합니다. Linux에서는
   `ledger-server-tool`을 서비스 사용자로 실행합니다. 예: `sudo -u <name> java -jar /opt/<name>/ledger-server-tool.jar --ledger.secrets.instance=<name> project-add ...`.
3. 클라이언트 훅을 설치합니다(클라이언트 훅 참조). 클라이언트 PC마다 `java -jar <plugin>/lib/ledger-client-hook.jar host-key ledger`를 실행합니다(마지막 낱말은 호스트가 이 MCP 서버를 부르는 이름입니다). 이 명령이 PC 계정의 호스트 키를 만들고 세 줄을 출력합니다. 그 세 줄을 `project-add`를 실행한 것과 같은 방식으로 이 서버에 등록합니다: `java -jar ledger-server-tool.jar host-key-register work-pc "<the three lines>" <fingerprint>`, 여기서 `<fingerprint>`는 PC가 보여 준 값입니다. 키를 등록하기 전에는 그 PC의 쓰기와 `ledger_whoami`가 `ATTESTATION_SIGNATURE_INVALID`를 반환합니다.
4. `grant` 또는 관리 웹의 부여 화면에서 세션 권한을 바로 부여합니다. 호스트 키는 PC를 증명하고, 각 세션이 무엇을 할 수 있는지는 부여가 정합니다.

클라이언트가 아직 평문 `<vendor>:<session-id>`를 보내는 서버(서명 형식 이전의 훅)를 업그레이드할 때는 서버를 먼저 갱신하고(`migrate`가 호스트 키를 담는 스키마를 적용합니다), 이어서 훅 JAR를 갱신한 다음, 위와 같이 PC마다 호스트 키를 등록합니다. 그 전까지 옛 훅은 `ATTESTATION_UNSIGNED`로 거절됩니다. 기존 이력과 부여는 바뀌지 않습니다. PC와 서버 사이 시계 차이의 허용 범위는 `ledger.attestation.window`(기본 5분)입니다.

`migrate`는 파일 `V{n}__*.sql`을 순서대로 적용하고, 시도마다 파일의 SHA-256과 함께 `schema_history` 표에 기록합니다. 표는 버전의 시도마다 한 행을
가지며 열은 `version`, `attempt`, `script`, `digest`, `applied_at`, `outcome`(`SUCCEEDED` 또는 `FAILED`)입니다. 시도 하나는 트랜잭션 하나입니다. 시도는
자기 행을 `FAILED`로 먼저 넣고 마지막에 그 한 행을 `SUCCEEDED`로 바꿉니다. 파일이 실패하면 시도를 되돌리고 행은 `FAILED`로 남으며, 다음 실행은
이전 행을 바꾸거나 지우지 않고 그 버전을 다음 시도로 다시 적용합니다. `migrate`를 동시에 두 번 실행해도 안전합니다. 두 번째는 데이터베이스에서 첫 번째를
기다린 뒤 첫 번째가 적용한 것을 건너뜁니다. 적용한 뒤에 바뀐 파일이 있으면 `migrate`는 아무것도 적용하기 전에 멈추고 모든 프로세스도 시작할 때 멈추며,
그 일로 행을 더하지 않습니다. 지금은 데이터베이스가 PostgreSQL이어야 하며, 인코딩은 UTF-8이어야 합니다. `migrate`는 아무것도 바꾸기 전에 연결의 제품 이름과 버전을 점검하고 탐침 질의로 인코딩을 확인합니다.

장부는 Flyway를 쓰지 않습니다. 위에서 설명한 대로 시도와 그 해시를 직접 기록합니다. 또 서버가 시작할 때가 아니라 이 명시적인 명령으로 마이그레이션하는 까닭은 서버가 DDL 계정의 비밀번호를
갖지 않기 때문입니다. 서버는 시작할 때 스키마를 확인만 하고, 적용하지 않은 파일이 있으면 시작을 거부하며 `ledger-server-tool migrate`를 알려 줍니다. 그래서
서버가 침해되어도 스키마는 바뀌지 않습니다.
