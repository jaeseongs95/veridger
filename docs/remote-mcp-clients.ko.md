# OAuth로 원격 MCP 클라이언트 연결

[English](remote-mcp-clients.md) · [문서 목차](guide.ko.md)

이 안내서는 로컬 클라이언트 훅을 실행할 수 없는 MCP 클라이언트(클라우드나 브라우저 기반 어시스턴트 등)를 장부에 연결하는 방법을 설명합니다.
클라이언트는 MCP 서버에 내장된 OAuth 2.1 인가 서버로 로그인하고, 소유자는 연결마다 관리 웹에서 승인합니다. 로컬 훅을 쓰는 클라이언트는
[에이전트 연동 안내](client-hooks.ko.md)대로 `ledger.mcp.token`과 `_hostAttestation`을 계속 쓰며, 두 종류의 클라이언트가 함께 동작합니다.

OAuth는 켜기 전까지 모든 설치에서 꺼져 있습니다. 여기서 말하는 설정은 모두 [설정 레퍼런스](installation.ko.md#설정)에 있습니다.

## 시작하기 전에

- 역방향 프록시를 통해 MCP 서버와 관리 웹이 각자의 `https` 호스트 이름으로 인터넷에서 접근되며, 두 서비스를 `--mcp-host=<host>`와
  `--admin-host=<host>`로 설치했습니다. [밖에서 접근하기](installation.ko.md#밖에서-접근하기)를 참고하세요. 이 안내서는 `mcp.example.com`과
  `admin.example.com`을 예로 씁니다.
- 관리 웹에 소유자로 로그인할 수 있고, 서버에서 `ledger-server-tool`을 실행할 수 있습니다.
- 클라이언트가 스스로 등록하지 않는다면(동적 클라이언트 등록, 4단계) 클라이언트의 리다이렉트 URI를 알고 있습니다. 리다이렉트 URI는 `https`
  주소이거나 루프백 주소 `http://127.0.0.1`, `http://[::1]`, `http://localhost`이며 프래그먼트가 없어야 합니다. `com.example.app:/callback` 같은
  커스텀 URI 스킴은 받지 않습니다.

## 1. MCP 서버에서 OAuth 켜기

1. 서명 키 폴더를 준비합니다. MCP 서버의 계정만 쓰는 폴더이며 첨부 디렉터리와 비밀 디렉터리 밖에 둡니다.
   - Linux에서는 MCP 서비스가 `ReadWritePaths`에 있는 경로에만 쓸 수 있으므로, 폴더를 만들고 드롭인 파일로 그 목록에 더합니다. 드롭인 파일은
     설치기를 다시 실행해도 그대로 남습니다.

     ```sh
     sudo install -d -o veridger -g veridger -m 0700 /var/lib/veridger/oauth-keys
     sudo mkdir -p /etc/systemd/system/veridger.service.d
     printf '%s\n' '[Service]' 'ReadWritePaths=/var/lib/veridger/oauth-keys' | sudo tee /etc/systemd/system/veridger.service.d/oauth-keys.conf
     sudo systemctl daemon-reload
     ```

   - Windows에서는 MCP 서버의 계정(가상 계정이면 `NT SERVICE\<name>`)이 쓸 수 있는 폴더를 고릅니다. 예를 들어 설치의 데이터 폴더 아래에 둡니다.
2. 설치의 설정 폴더(Linux `/etc/veridger`, Windows `C:\ProgramData\veridger\etc`)에 있는 `local.yaml`에 다음 설정을 더합니다.

   ```yaml
   ledger:
     mcp:
       oauth:
         enabled: true
         public-url: https://mcp.example.com/mcp
         authorization-url: https://admin.example.com/oauth/authorize
         key-directory: /var/lib/veridger/oauth-keys
   ```

   - `ledger.mcp.oauth.public-url`은 클라이언트가 접근하는 `/mcp`의 주소입니다. 그 출처인 `https://mcp.example.com`이 토큰의 발급자(issuer)입니다.
   - `ledger.mcp.oauth.authorization-url`은 소유자의 브라우저가 접근하는 관리 웹 `/oauth/authorize`의 주소입니다.
   - `ledger.mcp.oauth.key-directory`는 서명 키 폴더입니다. 서버는 이 폴더를 서비스 계정만 읽을 수 있게 유지하고, 시작할 때 키를 만듭니다.
3. 바꿀 이유가 없으면 다른 `ledger.mcp.oauth.*` 설정은 기본값을 둡니다. 액세스 토큰은 `15m`, 승인한 연결은 승인 시점부터 `30d` 동안 유지되며,
   동적 클라이언트 등록은 꺼져 있습니다.
4. MCP 서버를 다시 시작합니다(Linux `systemctl restart veridger`, Windows `Restart-Service veridger`).

**확인:** 프록시를 거쳐 인가 서버 메타데이터가 응답하고, 그 `issuer`가 `https://mcp.example.com`입니다.

```sh
curl -fsS https://mcp.example.com/.well-known/oauth-authorization-server
```

## 2. 관리 웹의 OAuth 화면 켜기

1. 같은 `local.yaml`에 다음 설정을 더합니다.

   ```yaml
   ledger:
     admin:
       oauth:
         enabled: true
         mcp-resource-url: https://mcp.example.com/mcp
   ```

   `ledger.admin.oauth.mcp-resource-url`은 `ledger.mcp.oauth.public-url`과 같은 주소입니다. 다른 리소스에 대한 연결 요청은 거부합니다.
2. 관리 웹을 다시 시작합니다(Linux `systemctl restart veridger-admin`, Windows `Restart-Service veridger-admin`).

**확인:** 로그인한 뒤 **OAuth 클라이언트**(`/oauth`)에서 관리 웹 OAuth 화면이 켜짐으로 나오고, 보호 MCP 리소스 `https://mcp.example.com/mcp`가 보입니다.

## 3. 프록시에서 OAuth 경로 통과시키기

클라이언트는 스스로 로그인하므로, 프록시는 `mcp.example.com`의 다음 경로에서 클라이언트에게 사용자 로그인을 요구하지 않아야 하며
`Authorization` 헤더를 바꾸지 않고 넘겨야 합니다.

- `/mcp`
- `/.well-known/oauth-protected-resource`와 그 아래 경로
- `/.well-known/oauth-authorization-server`
- `/.well-known/jwks.json`
- `/oauth/token`과 `/oauth/revoke`
- 동적 클라이언트 등록을 켰을 때만 `/oauth/register`

관리 웹의 `/oauth/authorize`와 동의 화면은 소유자의 브라우저만 열므로 프록시의 로그인 뒤에 두어도 됩니다.

**확인:** 토큰 없이 보낸 `/mcp` 요청이 MCP 서버에 닿아 `401`과 `resource_metadata`를 담은 `WWW-Authenticate` 헤더로 응답합니다.

```sh
curl -sS -o /dev/null -D - -X POST https://mcp.example.com/mcp
```

## 4. 클라이언트 등록

두 방법 중 하나를 고릅니다.

### 직접 등록하기

1. 관리 웹의 **OAuth 클라이언트**(`/oauth`)를 열고 **+ 클라이언트 등록**을 누른 뒤 클라이언트 이름과 리다이렉트 URI(한 줄에 하나, 최대 10개)를 입력한 뒤 토큰 엔드포인트 인증
   방식을 고르고 **클라이언트 등록**을 누릅니다. 또는 서버에서 다음 명령을 실행합니다.

   ```sh
   ledger-server-tool oauth-client-add "Remote assistant" https://assistant.example.com/oauth/callback
   ```

2. 클라이언트 ID(`oc_…`)를 클라이언트에 넣습니다. 기밀 클라이언트(`--auth-method=client_secret_post` 또는 `client_secret_basic`)는 클라이언트
   시크릿도 받으며, 시크릿은 한 번만 표시됩니다.

리다이렉트 URI는 정확히 일치해야 하며 두 가지 예외가 있습니다. `http://127.0.0.1`이나 `http://[::1]`의 리다이렉트 URI는 다른 포트의 요청과도 일치하며(RFC 8252, 로그인할 때마다 빈 포트를 고르는 클라이언트용), 직접 등록한 `https://` 클라이언트는 고정 경로 접두사 끝의 단일 세그먼트 와일드카드 `/*`(예: `https://oauth-redirect.googleusercontent.com/r/*`)를 사용할 수 있습니다. 활성 수동 등록 클라이언트는 **OAuth 클라이언트**(`/oauth`)에서 클라이언트 ID와 시크릿을 바꾸지 않고 이름과 리다이렉트 URI를 수정할 수 있습니다(`OAUTH_CLIENT_EDITED`로 감사 기록).

### 클라이언트가 스스로 등록하게 하기

어떤 클라이언트는 `POST /oauth/register`(동적 클라이언트 등록, RFC 7591)로 스스로 등록합니다. 이 경우 MCP 서버에 닿는 누구나 아무 이름으로
클라이언트를 등록할 수 있으므로 기본으로 꺼져 있습니다.

1. `local.yaml`에 `ledger.mcp.oauth.dcr-enabled: true`를, 필요하면 `ledger.mcp.oauth.dcr-max-clients`(기본 `100`)도 설정하고 MCP 서버를 다시
   시작합니다.
2. 프록시에서 `/oauth/register`를 통과시킵니다(3단계).

등록은 모두 소유자 감사 기록에 `dcr:anonymous`의 `OAUTH_CLIENT_ADDED`로 남습니다. 등록한 클라이언트도 소유자가 승인하기 전에는 토큰을 받지
못합니다. 정리 작업은 `ledger.mcp.oauth.prune-retention` 동안 코드도 토큰 계열도 없었던 동적 등록 클라이언트를 삭제합니다.

**확인:** `ledger-server-tool oauth-client-list`에 클라이언트가 나옵니다.

## 5. 연결하고 승인하기

1. 클라이언트에서 주소 `https://mcp.example.com/mcp`로 원격 MCP 서버를 추가합니다. 클라이언트가 인가 서버를 스스로 찾아 브라우저에서 관리 웹을
   엽니다.
2. 관리 웹이 요구하면 로그인합니다. 동의 화면은 다음을 보여 줍니다.
   - 브라우저가 승인 결과를 보내는 호스트: 직접 시작한 연결이고 이 호스트가 맞을 때만 승인합니다.
   - 클라이언트가 스스로 등록했을 때의 경고: 그 이름은 클라이언트가 스스로 밝힌 것이며 확인되지 않았습니다.
   - 요청한 범위: `mcp:tools`는 장부 도구를 호출하고, `offline_access`는 연결이 만료되거나 해지될 때까지 클라이언트가 다시 묻지 않고 접근을
     갱신하게 합니다.
3. **세션 작성자 ID**를 확인합니다. 장부에서 이 연결의 신원이며 `oauth:` 뒤에 이름을 붙인 형태입니다. 화면이 하나를 제안합니다. 클라이언트마다
   작성자를 하나씩 두어 각자의 이력과 권한을 유지합니다.
4. 필요하면 프로젝트 권한을 고릅니다. 프로젝트마다 닫힌 묶음으로 보이며, 열어서 이 연결이 그 프로젝트에서 조회(`read`)하거나 바꿀 수 있는 것을 고릅니다. 프로젝트 권한이
   하나도 없으면 이 연결은 `ledger_whoami`만 호출할 수 있습니다. 프리셋(**조회**, **작성**, **검수** 또는 저장한 프리셋)에서 시작해 권한을 하나씩 바꾸거나, 고른
   권한을 프리셋으로 저장할 수 있습니다. 세션 작성자가 이미 가진 권한은 만료 시각까지 그대로 유지됩니다. 승인은 고른 권한 중 없는 것만 추가하고
   아무 권한도 회수하지 않습니다. 권한은 **세션 권한**(`/grants`)에서 회수합니다.
5. **연결 승인** 또는 **거부**를 누릅니다. 브라우저는 클라이언트로 돌아갑니다.

**확인:** 클라이언트가 `ledger_whoami`를 호출하면, 응답에 고른 세션 작성자와 그 권한이 나옵니다. 이 연결은 `/oauth`의 **연결(토큰 계열)**과
`ledger-server-tool oauth-grant-list`에 나옵니다.

## 6. 연결이 할 수 있는 일 바꾸기

연결은 자신의 `oauth:` 세션 작성자로 동작합니다. 읽기(`read` 권한, MCP 리소스·프롬프트 포함)와 쓰기 모두 훅 세션과 똑같이 그 작성자의 살아 있는 권한이 필요하며, 독립 검수 규칙도
똑같이 적용됩니다. 프로젝트 권한은 **세션 권한**(`/grants`)에서 언제든 부여하거나 회수하며, 바꾼 내용은 다음 호출부터 적용됩니다.

OAuth 클라이언트는 `_hostAttestation`을 보내지 않습니다. 서버가 액세스 토큰으로 작성자를 이미 알고 있으므로, 읽기와 쓰기는 그 작성자와 권한에 묶입니다.
OAuth 클라이언트가 보낸 `_hostAttestation` 값은 호스트 증명으로 검사되어 거부되며, `oauth:` 작성자는 OAuth 연결에만 속합니다. 그런 작성자를
가리키는 호스트 증명은 `AUTHOR_ID_FORMAT`으로 거부됩니다.

## 7. 연결 끝내기

- 연결 하나를 해지하려면 **연결(토큰 계열)**의 해당 행에서 **해지…**를 누르고 확인하거나, `ledger-server-tool oauth-grant-list`와
  `ledger-server-tool oauth-grant-revoke <family-id>`를 실행합니다.
- 클라이언트와 그 모든 연결을 해지하려면 **등록된 클라이언트**의 해당 행에서 **해지…**를 누르고 이름을 입력하거나 `ledger-server-tool oauth-client-revoke <client-id>`를
  실행합니다.

호출에는 둘 다 즉시 적용됩니다. 그 연결의 다음 읽기·쓰기 호출은 `401`로 응답합니다. 연결이 열어 둔 이벤트 스트림은 서버가 다음에 그
스트림으로 보낼 때, 곧 다음 알림이나 keep-alive ping(`ledger.mcp.keep-alive-interval`, 기본 30초마다) 때 끝납니다. 이미 해지한 대상을
다시 해지하면 거부되며(`NO_LIVE_OAUTH_GRANT`, `NO_LIVE_OAUTH_CLIENT`) 아무것도 바뀌지 않습니다.

클라이언트는 리프레시 토큰으로 액세스 토큰을 갱신하며, 리프레시 토큰은 한 번만 쓸 수 있습니다. 이전 리프레시 토큰을 다시 쓰거나, 클라이언트의
두 프로세스가 같은 토큰으로 동시에 갱신하면 서버는 연결 전체를 끝내고, 클라이언트는 소유자의 동의를 다시 받아야 합니다. 두 번 쓰인 리프레시
토큰은 복사되었을 수 있으므로 의도한 동작입니다.

## `/oauth` 화면에서 토큰 유효 시간 변경

기본적으로 MCP 서버는 액세스 토큰을 `15m`, 리프레시 토큰 기반 연결을 `30d` 동안 발급합니다(또는 `local.yaml`의 `ledger.mcp.oauth.access-token-ttl`, `ledger.mcp.oauth.refresh-token-ttl` 값을 사용합니다).

소유자는 관리 웹 **OAuth 클라이언트**(`/oauth`) 화면의 **토큰 유효 시간** 카드에서 두 값을 직접 덮어쓸 수 있습니다.

- **허용 범위**: 액세스 토큰 유효 시간 `1m`–`24h`, 리프레시 토큰 유효 시간 `5m`–`365d`이며, 리프레시 토큰 유효 시간은 액세스 토큰보다 반드시 길어야 합니다. 기간 문자열은 `s`, `m`, `h`, `d` 단위를 사용합니다(예: `15m`, `6h`, `30d`). 상한을 둔 이유는 복사된 토큰이 만료될 때까지 쓰이기 때문입니다. 액세스 토큰은 서명으로 확인하고, 연결은 소유자에게 묻지 않고 스스로 갱신합니다.
- **우선순위**: DB에 저장된 정책(`oauth_token_policy`)이 `local.yaml`보다 우선합니다. **서버 설정으로 되돌리기**를 누르면 DB 덮어쓰기가 해제되고 `local.yaml` 및 기본값으로 복귀합니다.
- **적용 시점**: MCP 서버가 데이터베이스 정책을 최대 5초 동안 캐시하므로 재시작 없이 최대 5초 이내에 새로 발급되거나 갱신되는 토큰부터 적용됩니다. 이미 발급된 토큰, 사용 중지된 서명 키 검증 창(상한 24h와 설정된 `access-token-ttl` 중 더 긴 값 유지), 기존 연결은 이미 발급된 만료 시각을 그대로 유지합니다.
- **감사 기록**: 모든 변경과 초기화는 `owner_audit`에 `OAUTH_TTL_SET`으로 이전 값·새 값·소유자 식별자와 함께 기록됩니다.

## 8. 서명 키 교체

키 파일이 노출되었을 수 있을 때, 또는 정한 주기에 따라 합니다.

1. 키 ID를 기록합니다. `ledger.mcp.oauth.key-directory`에 있는 키 파일의 이름에서 `.ed25519`를 뺀 것이며,
   `https://mcp.example.com/.well-known/jwks.json`의 `kid`이기도 합니다.
2. 키 파일을 폴더에서 지우고 MCP 서버를 다시 시작합니다. 사본은 두지 않습니다. 데이터베이스가 모든 키의 공개 키를 가지고 있으므로 옛 키는 자신이
   서명한 액세스 토큰을 계속 검증하며, 이제부터 새 키가 서명합니다.
3. 옛 키를 사용 중지합니다.

   ```sh
   ledger-server-tool oauth-key-retire <key-id>
   ```

   옛 키는 24h와 `ledger.mcp.oauth.access-token-ttl` 중 더 긴 시간 동안 더 자신의 토큰을 검증한 뒤 키 집합에서 빠지며 다시 서명하지 않습니다. 사용 중지는 소유자 감사
   기록에 `OAUTH_KEY_RETIRED`로 남습니다. 지금 서명하는 키는 거부됩니다(`OAUTH_KEY_ACTIVE`).

연결은 교체 뒤에도 이어지며, 다음 갱신에서 새 키로 서명한 토큰을 받습니다. 키 폴더는 데이터베이스를 담은 어떤 백업에도
넣지 않습니다([백업과 복구](operations.ko.md#백업과-복구) 참고).

## 원격 클라이언트의 첨부

원격 클라이언트는 `ledger-cli` 없이 증빙을 올립니다. 글은 `artifact_begin` 호출 한 번으로 올리고, 작업 환경이 MCP 호스트 이름에
닿을 수 있으면(환경의 허용 목록에 추가합니다) 파일마다 보통의 `PUT` 하나로 보냅니다. 절차는 [첨부](mcp.ko.md)에 있습니다. 파일을 보낼 때는
`--mcp-host`가 설정하는 `ledger.attachments.transfer.url`이 필요합니다.

서버로 가는 HTTP 경로가 전혀 없는 클라이언트는 소유자가
`ledger.attachments.transfer.mcp-chunks`를 `true`로 설정했을 때만 `artifact_chunk`로 파일을 올릴 수 있고, 그렇지 않으면
`ARTIFACT_MCP_CHUNK_DISABLED`로 거부됩니다.

## 문제 해결

| 보이는 것 | 뜻과 조치 |
|---|---|
| MCP 서버가 시작하지 않음: `ledger.mcp.oauth.public-url, authorization-url, and key-directory are required when OAuth is enabled; the URLs use https (plain http for a loopback host only)` | 1단계의 설정이 빠졌거나, 루프백이 아닌 호스트에 평문 `http`를 썼거나, 주소에 쿼리나 프래그먼트가 있습니다. |
| MCP 서버가 시작하지 않음: `ledger.mcp.oauth durations must be positive, refresh-token-ttl must exceed access-token-ttl, and prune-retention must be at least 15m` 또는 `ledger.mcp.oauth.dcr-max-clients must be between 1 and 10000` | 해당 설정을 고칩니다. |
| 관리 웹이 시작하지 않음: `ledger.admin.oauth.mcp-resource-url must be an https URL (plain http for a loopback host only) without query, fragment, or user information` | `ledger.mcp.oauth.public-url`의 주소로 설정합니다. |
| `OAUTH_SIGNING_KEY_UNUSABLE` | 키 폴더의 파일이 쓸 수 있는 키가 아닙니다. 줄이 빠졌거나, `Ed25519` 키 쌍이 없거나, 이름이 키와 맞지 않습니다. 그 파일을 키 폴더 밖으로 옮기고 MCP 서버를 다시 시작합니다. 쓸 수 있는 키가 남지 않으면 시작이 새 키를 만들고, 옛 키가 서명한 토큰은 데이터베이스가 계속 검증합니다. 그다음 옛 키를 사용 중지합니다. 키 ID는 파일 이름에서 `.ed25519`를 뺀 것입니다([8단계](#8-서명-키-교체)). |
| `OAUTH_KEY_STORAGE_UNSAFE` | 키 폴더나 키 파일이 링크이거나, 폴더나 일반 파일이 아니거나, 서비스 계정만 읽을 수 있게 만들 수 없습니다. 서비스 계정의 일반 폴더를 씁니다. |
| `OAUTH_KEY_STORAGE_IO_ERROR` | 키 폴더를 읽거나 쓸 수 없었습니다. 디스크, 경로, Linux에서는 `ReadWritePaths`를 확인합니다. |
| 클라이언트가 인가 서버를 찾지 못하거나 `/.well-known/oauth-authorization-server`가 `404`로 응답 | MCP 서버에서 OAuth가 꺼져 있거나 프록시가 그 경로를 넘기지 않습니다(3단계). |
| `POST /oauth/register`가 `404`로 응답 | 동적 클라이언트 등록이 꺼져 있습니다. 직접 등록하거나 켭니다(4단계). |
| `POST /oauth/register`가 `503`과 `temporarily_unavailable`로 응답 | 살아 있는 동적 등록 클라이언트가 `ledger.mcp.oauth.dcr-max-clients`만큼 있습니다. 쓰지 않는 클라이언트를 해지하거나 정리를 기다립니다. |
| 클라이언트 등록이 `OAUTH_REDIRECT_URI_INVALID`로 거부됨 | 리다이렉트 URI가 `https`나 루프백 `http` 주소가 아니거나, 프래그먼트가 있거나, 커스텀 URI 스킴을 씁니다. |
| 브라우저가 `/oauth/authorize`에서 `404`를 보여 줌 | `ledger.admin.oauth.enabled`가 꺼져 있거나, 클라이언트 ID가 등록되지 않았거나 해지되었습니다. |
| 브라우저가 `/oauth/authorize`에서 리다이렉트 URI, 코드 챌린지, 리소스에 대한 오류를 보여 줌 | 리다이렉트 URI가 그 클라이언트의 것이 아니거나, 클라이언트가 `S256` PKCE를 쓰지 않았거나, `ledger.admin.oauth.mcp-resource-url`이 아닌 리소스를 요청했습니다. |
| 클라이언트가 `access_denied`를 받음 | **거부**를 눌렀습니다. 클라이언트에서 연결을 다시 시작합니다. |
| 토큰 엔드포인트가 `invalid_grant`로 응답 | 인가 코드가 120초보다 오래되었거나, 이미 쓰였거나, 다른 리다이렉트 URI와 함께 왔습니다. 또는 리프레시 토큰이 다시 쓰여 연결이 끝났습니다. 다시 연결합니다(5단계). |
| 토큰 엔드포인트가 `invalid_client`로 응답 | 클라이언트 시크릿이나 인증 방식이 등록과 맞지 않거나, 클라이언트가 해지되었습니다. |
| 클라이언트가 `invalid_scope`를 받음 | 클라이언트가 `mcp:tools`와 `offline_access`가 아닌 범위를 요청했거나, 갱신할 때 연결에 부여되지 않은 범위를 요청했습니다. |
| 클라이언트에 리프레시 토큰이 없어 `15m`마다 동의를 요청함 | `offline_access`를 요청하지 않았습니다. |
| `/mcp`가 `403`과 `insufficient_scope`로 응답 | 토큰에 `mcp:tools`가 없습니다. |
| 동작하던 연결에서 `/mcp`가 `401`로 응답 | 액세스 토큰이 만료되었는데 클라이언트가 갱신하지 않았거나, 연결이나 클라이언트가 해지되었거나, 연결이 `ledger.mcp.oauth.refresh-token-ttl`에 이르렀습니다. 다시 연결합니다. |
| 읽기나 쓰기가 `SESSION_NOT_GRANTED`를 반환 | 세션 작성자에게 그 프로젝트의 살아 있는 부여(`read` 또는 필요한 쓰기·검수 권한)가 없습니다. **세션 권한**에서 부여합니다. |
| OAuth 클라이언트의 읽기나 쓰기가 `HOST_ATTESTATION_REQUIRED`나 `ATTESTATION_MALFORMED` 같은 증명 오류를 반환 | 클라이언트가 OAuth 대신 `ledger.mcp.token`으로 연결했거나 `_hostAttestation`을 보냈습니다. OAuth로 연결하고 `_hostAttestation`을 빼세요. |
| `ledger-server-tool`이 `NO_LIVE_OAUTH_CLIENT`, `NO_LIVE_OAUTH_GRANT`, `OAUTH_KEY_ACTIVE`로 응답 | 클라이언트나 연결이 없거나 이미 해지되었거나, 그 키가 아직 서명합니다. `oauth-client-list`와 `oauth-grant-list`를 확인하고, 키는 교체한 뒤 사용 중지합니다. |
