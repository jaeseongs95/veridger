# 관리 API

[English](admin-api.md) | **한국어** · [문서 목차](guide.ko.md)

관리 웹은 `/api` 아래에서 JSON으로 답합니다. 소유자가 [관리 화면](administration.ko.md#관리-웹)이나 [`ledger-server-tool`](administration.ko.md#ledger-server-tool)
명령으로 하는 일을 스크립트로 할 수 있습니다. 이 문서는 인증, 모든 API에 공통인 규칙, API 목록을 설명합니다. 이 API의 변경은
[호환성 규칙](compatibility.ko.md#버전-번호)을 따릅니다.

## 인증

이 API는 소유자의 것입니다. 인증 방법은 `ledger.admin.sign-in`에 따라 다릅니다.

| `ledger.admin.sign-in` | `Authorization: Bearer <관리 토큰>` | 로그인한 소유자의 세션 |
|---|---|---|
| `token` | 읽기와 쓰기 | 읽기와 쓰기 |
| `passkey`, `oidc` | 읽기. 쓰기는 `403`과 코드 `FORBIDDEN` | 읽기와 쓰기 |

- 관리 토큰은 `ledger.admin.token`의 값입니다. 토큰을 실은 요청에는 CSRF 토큰이 필요 없습니다.
- 세션은 로그인 페이지에서 만든 것입니다. 세션으로 쓰려면 관리 화면의 페이지가 담은 자료(`<script data-page="app">` 요소의 JSON)에서 `props.app.csrf` 값을 `X-CSRF-TOKEN` 헤더에 넣습니다. 없으면
  `403`과 코드 `CSRF_REJECTED`로 답합니다.
- 에이전트의 토큰(`AGENT_TOKEN_FORBIDDEN`)과 CI 토큰(`UNAUTHORIZED`)은 `401`로 거절합니다.
- JDBC 드라이버를 등록하기 전에는 API가 닫혀 있습니다.

감사 기록에는 누가 바꾸었는지 남습니다. 관리 토큰은 `token:owner`이고, 세션은 그 패스키나 OpenID Connect 계정입니다.

```bash
# header.txt에는 "Authorization: Bearer <관리 토큰>" 한 줄이 있고 소유자만 읽을 수 있습니다
curl --header @header.txt --header "Accept: application/json" "http://localhost:8865/api/codes?group=PROJECT_KIND"
```

토큰을 명령줄이나 셸 기록에 남기지 않습니다. 다른 컴퓨터에서는 관리 웹의 `https` 주소를 씁니다.

### 재인증

관리 화면의 같은 작업처럼 다음 요청에는 재인증이 필요합니다.

- `POST /api/oauth-grants/revoke-all`
- `PUT /api/rule-sets/{setCode}/all-projects`
- 전체 프로젝트 세트의 `POST /api/rule-sets/{setCode}/publications`

관리 토큰으로 쓸 수 있는 서버에서 관리 토큰을 bearer로 실은 요청은 그 자체가 증명이므로 더 필요한 것이 없습니다. 세션은 관리 화면(예:
`/oauth` 화면)에서 재인증합니다. 패스키나 OpenID Connect 제공자로 하고, 토큰으로 로그인하는 서버에서는 토큰을 다시 입력합니다. 재인증은
5분 동안, 작업 한 번에만 유효합니다. 요청 내용 때문에(`400`) 또는 기록의 상태 때문에(`409`) 거절된 요청은 재인증을 쓰지 않습니다. 재인증이 없으면 `403`과 코드 `REAUTH_REQUIRED`로 답합니다.

## 공통 규칙

- **형식.** 요청과 답은 UTF-8 JSON입니다. 본문이 있으면 `Content-Type: application/json`을, 언제나 `Accept: application/json`을 보냅니다.
  필드 이름은 camelCase, 시각은 UTC의 ISO-8601입니다.
- **메서드.** `GET`은 읽고, `POST`는 추가하거나(`201`) `…/revoke` 같은 동작을 하고(`200`), `PUT`과 `PATCH`는 바꾸고, `DELETE`는 연결을
  없앱니다.
- **모르는 필드.** 철자가 틀린 것처럼 요청에 없는 필드는 `400`으로 거절하고 `errors[].path`에 그 이름을 알려 줍니다.
- **충돌.** 읽은 내용에 기대는 변경은 읽은 값을 요구합니다. `version`, `expectedDraftRev`, `expectedName`, `shown`입니다. 없으면 `400`입니다.
  읽은 뒤에 기록이 바뀌었으면 `409`로 답하고 아무것도 저장하지 않습니다. 다시 읽고 다시 정합니다.
- **비밀.** 서버가 만든 비밀은 그것을 만든 요청의 답에 한 번만 나옵니다. 패스키를 등록하는 일회용 코드는 이 API가 아니라
  `ledger-server-tool passkey-code`가 발급합니다.
- **크기.** `ledger.admin.max-request-size`(기본 64 KB)보다 큰 요청은 `413`과 코드 `PAYLOAD_TOO_LARGE`로 거절합니다.
  [규칙 문서](#작업-규칙)를 받는 API는 더 큰 요청을 받습니다. 검수 지침을 저장하는 콘솔 폼(`/reviews/guidelines`)도 200,000자가
  들어가도록 더 큰 요청을 받습니다.

### 오류

오류는 problem detail(RFC 9457, `application/problem+json`)입니다.

```json
{
  "status": 400,
  "detail": "nameKo: 필수입니다",
  "code": "VALIDATION_FAILED",
  "errors": [{"path": "nameKo", "reason": "필수입니다", "allowed": []}]
}
```

| 필드 | 내용 |
|---|---|
| `code` | 프로그램이 읽는 까닭. 글이 아니라 이 값으로 판단합니다 |
| `detail` | 사람이 읽는 까닭. `Accept-Language`의 언어(영어 또는 한국어)로 답합니다 |
| `errors` | `VALIDATION_FAILED`일 때 거절한 필드. `path`는 요청에 쓴 이름이고(목록 안은 `attributes[0].name`), `allowed`는 정해진 값의 목록입니다 |
| `details` | 충돌이나 거절에 대한 추가 정보. 예를 들어 해당 기록입니다 |
| `traceId` | 서버 로그에서 이 요청을 찾는 식별자 |

| 상태 | 뜻 |
|---|---|
| `400` | 입력이 없거나 맞지 않습니다 |
| `401` | 로그인하지 않았거나 토큰을 거절했습니다 |
| `403` | 이 로그인으로 할 수 없거나, 재인증이나 CSRF 토큰이 없습니다 |
| `404` | 기록이 없습니다 |
| `409` | 기록의 상태나 버전이 요청과 다르거나 이미 있습니다 |
| `413` | 요청이 너무 큽니다 |

## 검색과 목록 필터

| 요청 | 하는 일 | 답 |
|---|---|---|
| `GET /api/search?q=<글>` | 모든 프로젝트의 이슈, 명세, 작업, 결정 기록을 최신 순으로 찾습니다 | `200`, `{"items": [...], "more": false}` |
| `GET /api/search?q=<글>&project=<id>` | 한 프로젝트에서 찾고 그 테스트 케이스의 본문에서도 찾습니다 | `200`, 위와 같음 |

`q`는 필수이고 최대 200자입니다. 비었거나 더 길면 `400`입니다. 대소문자를 가리지 않으며 `%`, `_`, `\`는 글자 그대로입니다.
먼저 종류와 관계없이 ID에 그 글이 들어 있는 기록이 오고(ID가 그 글로 끝나는 것이 앞), 이어서 제목이나 주요 본문에 그 글이 있는
기록이 중복 없이 옵니다(테스트 케이스의 본문은 `project`를 줄 때만). 답은 최대 20건이고 각 항목은
`{"entity", "id", "title", "state", "projectId"}`입니다. `entity`는 `issue`, `spec`, `task`, `adr`, `test_case` 중 하나입니다.
더 맞는 기록이 있으면 `more`가 `true`입니다.

목록 화면 `/issues`, `/specs`, `/tasks`는 같은 길이의 조회 매개변수 `q`를 받아 제목 또는 ID에 그 글이 들어 있는 기록만
남깁니다(대소문자 무시).

## 공통 코드

`codes`와 `code-set` 명령이 하는 일을 합니다.

| 요청 | 하는 일 | 답 |
|---|---|---|
| `GET /api/codes` | 모든 그룹의 코드를 봅니다 | `200`, `{"codes": [...]}` |
| `GET /api/codes?group=<그룹>` | 한 그룹의 코드를 봅니다 | `200`, `{"codes": [...]}` |
| `POST /api/codes` | 코드를 추가합니다 | `201`, 코드 |
| `PUT /api/codes/{group}/{code}` | 코드를 바꿉니다 | `200`, 코드 |

코드는 지우지 않습니다. 더 쓰지 않는 코드는 상태를 `INACTIVE`로 바꿉니다.

| 필드 | 필수 | 값 |
|---|---|---|
| `group`, `code` | 추가할 때 | 그룹과 코드. 변경은 주소에 있습니다 |
| `version` | 변경할 때 | 읽은 코드의 `version` |
| `nameKo` | 예 | 한국어 이름 |
| `nameEn` | 아니요 | 영어 이름. 없으면 한국어 이름을 씁니다 |
| `descriptionKo`, `descriptionEn` | 아니요 | 설명. 변경에서 빼면 지워집니다 |
| `sortOrder` | 아니요 | 목록의 순서. 추가에서 빼면 `100`, 변경에서 빼면 그대로입니다 |
| `state` | 아니요 | `ACTIVE`(기본값) 또는 `INACTIVE` |
| `direction` | 아니요 | `CANONICAL` 또는 `GIVEN`. 추가에서 빼면 `CANONICAL`, 변경에서 빼면 그대로입니다 |
| `attributes` | 아니요 | `atrb01`부터 `atrb10`까지의 열. 뺀 열은 그대로이고 `""`는 값을 지웁니다 |
| `confirmReactivation` | `INACTIVE` 코드를 `ACTIVE`로 바꿀 때 | `true` |
| `confirmImpact` | 열의 변경이 프로그램의 동작을 바꿀 때(예: `PROJECT_KIND`의 `atrb01`) | `true` |

`PUT`은 이름, 설명, 상태를 통째로 바꿉니다. 그대로 둘 값도 함께 보냅니다.

```json
{"version": 3, "nameKo": "소프트웨어", "nameEn": "Software", "sortOrder": 10}
```

답에 새 `version`이 있습니다. 더 오래된 버전으로 바꾸면 `409`와 코드 `VERSION_CONFLICT`, 이미 있는 코드를 추가하면 `409`와 코드
`DUPLICATE_KEY`입니다.

## 프로젝트

`project-add`와 `project-attr-set` 명령이 하는 일을 합니다.

| 요청 | 하는 일 | 답 |
|---|---|---|
| `POST /api/projects` | 프로젝트를 추가합니다 | `201`, `id`, `code`, `title`, `displayName`, `active`, `version` |
| `GET /api/projects/{projectId}/attributes` | 프로젝트의 속성을 봅니다 | `200`, `version`, `project`, `attributes` |
| `PATCH /api/projects/{projectId}/attributes` | 프로젝트의 속성을 바꿉니다 | `200`, `GET`과 같은 답 |

### 프로젝트 추가

```json
{
  "id": "my-project",
  "code": "MYPROJ",
  "title": "My project",
  "displayName": "My project",
  "attributes": [{"name": "kind", "values": ["software", "data"], "main": "software"}]
}
```

`id`, `code`, `title`은 필수입니다. `displayName`이 없으면 프로젝트를 코드로 표시합니다. 뺀 속성은 기본값을 가집니다. 값 하나라도
거절되면 프로젝트를 추가하지 않습니다. 이미 있는 `id`나 `code`는 `409`와 코드 `DUPLICATE_KEY`입니다.

### 속성 변경

```json
{"version": 4, "attributes": [{"name": "test_cases", "values": ["Y"]}, {"name": "kind", "values": []}]}
```

- `version`은 `GET`에서 읽은 값입니다. 더 오래된 버전으로 바꾸면 `409`와 코드 `CONCURRENT_MODIFICATION`입니다.
- 이름을 적은 속성만 바뀝니다. `values`는 그 속성의 값을 모두 바꾸고, 빈 목록은 값을 없앱니다. `values`를 빠뜨린 요청이 값을 없애지 않도록
  `values`는 필수입니다.
- `main`은 값이 여럿인 속성의 대표 값입니다.
- 답의 `values`는 적용되는 값입니다. 프로젝트에 저장된 값이 없어 기본값이 적용되면 `byDefault`가 `true`입니다.

## 세션 권한

`grants`, `grant`, `revoke` 명령이 하는 일을 합니다.

| 요청 | 하는 일 | 답 |
| --- | --- | --- |
| `GET /api/grants` | 모든 작성자의 유효한 권한을 봅니다 | `200`, `{"grants": [...]}` |
| `GET /api/grants?author=<작성자>` | 한 작성자의 유효한 권한을 봅니다. `author`가 비어 있으면 거절합니다 | `200`, `{"grants": [...]}` |
| `POST /api/grants` | 권한마다 하나씩 줍니다 | `201`, `{"grantIds": [12, 13]}` |
| `POST /api/grants/revoke` | 유효한 권한을 거둡니다 | `200`, `{"revoked": 2}` |

목록의 권한에는 `id`, `author`, `project`, `scope`, `expiresAt`(UTC, 만료가 없으면 `null`), `note`(없으면 `null`)가 있습니다.

### 권한 주기

```json
{
  "author": "claude:0f8f2c1e",
  "project": "my-project",
  "scopes": ["read", "task_create"],
  "expiresAt": "2027-01-31T18:00:00+09:00",
  "note": "릴리스 작업용"
}
```

| 필드 | 필수 | 값 |
| --- | --- | --- |
| `author` | 예 | `<vendor>:<session-id>` |
| `project` | 예 | 프로젝트 ID |
| `scopes` | 예 | 권한 하나 이상. 모르는 이름은 거절하고 오류에 쓸 수 있는 이름을 알려 줍니다 |
| `expiresAt` | 아니요 | `Z`나 시차가 있는 ISO-8601 시각이며 지금보다 뒤여야 합니다. 만료 없이 주려면 필드를 뺍니다. 빈 글자는 거절합니다 |
| `note` | 아니요 | 500자까지 |

- `grantIds`는 `scopes`의 순서를 따릅니다. 같은 권한을 두 번 적으면 하나만 줍니다.
- 이미 유효한 권한을 다시 주면 옛 권한을 닫고 이 요청의 만료 시각과 메모로 새로 줍니다.
- 값 하나라도 거절되면 아무 권한도 주지 않습니다.

### 권한 거두기

| 본문 | 거두는 것 |
| --- | --- |
| `{"author": "…"}` | 작성자의 유효한 권한 전부 |
| `{"author": "…", "project": "…"}` | 한 프로젝트의 권한 |
| `{"author": "…", "project": "…", "scope": "…"}` | 권한 하나 |

`project`나 `scope`가 빈 글자이면 거절합니다. 그래서 값이 없는 변수 때문에 작성자의 권한을 모두 거두는 일이 없습니다. `project` 없이 `scope`만 보내면 거절합니다. `revoked`는 닫은 권한의 수입니다. 같은 요청을 다시 보낸 때처럼 유효한 권한이 없으면 `0`입니다.

### 세션 권한의 오류

| 상태와 코드 | 까닭 |
| --- | --- |
| `400 VALIDATION_FAILED` | 입력이 없거나 맞지 않습니다. `errors[].path`가 필드를 알려 줍니다 |
| `403 AUTHOR_ID_FORMAT` | 세션 작성자의 형식이 아닙니다 |
| `404 NOT_FOUND` | 그런 프로젝트가 없습니다 |
| `409 DUPLICATE_KEY` | 다른 요청이 같은 순간에 같은 권한을 주었습니다. 권한을 다시 읽고 정하세요 |

## 호스트 키

`host-key-list`, `host-key-register`, `host-key-revoke` 명령이 하는 일을 합니다.

| 요청 | 하는 일 | 답 |
| --- | --- | --- |
| `GET /api/host-keys` | 유효한 키를 이름 순서로 봅니다 | `200`, `{"hostKeys": [...]}`. 키마다 `label`, `fingerprint`, `registeredAt`, `registeredBy`가 있습니다 |
| `POST /api/host-keys` | 클라이언트 PC의 공개 키를 등록합니다 | `201`. 이 이름으로 이미 유효한 키이면 `200` |
| `POST /api/host-keys/<지문 또는 이름>/revoke` | 유효한 키를 폐기합니다. 본문은 없습니다 | `200`, `label`과 `fingerprint` |

### 키 등록

1. 클라이언트 PC에서 훅의 `host-key <server>`를 실행합니다. 서버, 공개 키, 지문이 출력됩니다.
2. 출력된 내용을 PC를 가리키는 이름, 그 PC에서 읽은 지문과 함께 보냅니다.

   ```json
   {
     "label": "work-pc",
     "publicKey": "server: ledger\npublic-key: MCowBQYDK2VwAyEA…\nfingerprint: 3f9a…",
     "fingerprint": "3f9a…"
   }
   ```

3. 답에 `"created": true`와 기대한 `server`가 있는지 확인합니다.

- `publicKey`는 공개 키의 글 하나이거나 출력된 세 줄입니다. 서버에 있는 파일의 경로가 아닙니다.
- 공개 키만 보내세요. 개인 키는 거절하며(`400`, 경로 `publicKey`), 서버는 그것을 저장하지도 로그에 남기지도 않습니다.
- `fingerprint`는 세 줄을 보낼 때도 언제나 필요합니다. 키를 전해 준 메시지가 아니라 PC의 화면에서 옮기세요. 이 비교로 도중에 바뀐 키를 찾습니다. 다르면 보낸 키의 지문을 답에 알려 주고 아무것도 등록하지 않습니다.
- 같은 키를 같은 이름으로 다시 등록하면 아무것도 바뀌지 않습니다(`200`, `"created": false`).
- 키만 보냈으면 `server`는 `null`입니다.

### 호스트 키의 오류

| 상태와 코드 | 까닭 |
| --- | --- |
| `400 VALIDATION_FAILED` | 입력이 없거나 맞지 않습니다. `errors[].path`가 필드를 알려 줍니다 |
| `404 NOT_FOUND` | 이 지문이나 이름의 유효한 키가 없습니다. 이미 폐기한 키도 같습니다 |
| `409 DUPLICATE_KEY` | 그 키가 다른 이름으로 유효하거나, 그 이름에 다른 유효한 키가 있습니다. 그것을 먼저 폐기하세요 |

## OAuth

이 API는 `ledger-server-tool`의 `oauth-*` 명령이 하는 일을 합니다.

| 요청 | 명령 | 본문 | 답 |
|---|---|---|---|
| `GET /api/oauth-clients` | `oauth-client-list` | – | `200` `clients`, `nextCursor` |
| `POST /api/oauth-clients` | `oauth-client-add` | `clientName`, `redirectUris`, `authMethod`(선택) | `201` `client`, `clientSecret` |
| `POST /api/oauth-clients/{clientId}/revoke` | `oauth-client-revoke` | 없음 | `200` `clientId`, `revokedGrants` |
| `GET /api/oauth-grants` | `oauth-grant-list` | – | `200` `grants`, `nextCursor` |
| `POST /api/oauth-grants/{familyId}/revoke` | `oauth-grant-revoke <family-id>` | 없음 | `200` `familyId` |
| `POST /api/oauth-grants/revoke-all` (**재인증 필요**) | `oauth-grant-revoke --all` | `reason` | `200` `revokedGrants` |
| `POST /api/oauth-keys/{keyId}/retire` | `oauth-key-retire` | 없음 | `200` `keyId`, `outcome`, `retiredAt` |
| `POST /api/oauth-key-rotations` | `oauth-key-rotate` | `note`(선택, 없으면 `{}`) | `201` `id`, `requestedBy`, `requestedAt`, `note` |
| `GET /api/oauth-settings` | `oauth-setting` | – | `200` 저장된 설정, `shown` |
| `PATCH /api/oauth-settings` | `oauth-setting --state` | `opState`, `shown` | `200` 저장된 설정, `shown` |

**재인증.** `POST /api/oauth-grants/revoke-all`은 `/oauth` 화면과 똑같이 [재인증](#재인증)이 필요합니다. 재인증이 없으면 어떤 연결도
끊지 않습니다. 이 절의 다른 API는 재인증이 필요 없습니다.

**OAuth가 꺼져 있을 때.** `/oauth` 화면과 명령처럼, `ledger.admin.oauth.enabled`가 켜져 있든 꺼져 있든 똑같이 답합니다. OAuth를
켜기 전에 클라이언트를 등록할 수 있고, 끈 뒤에 남은 것을 회수할 수 있습니다.

**목록.** 두 목록은 살아 있는 항목만 최근 것부터 담습니다. `limit`은 한 쪽의 항목 수이며 없으면 50, 최대 100입니다. 다음 쪽을
읽으려면 `nextCursor`를 `cursor`로 보냅니다. 마지막 쪽에서는 `null`입니다. 답에서 받지 않은 `cursor`는 `400`으로 거절합니다.
`GET /api/oauth-grants?clientId=<client-id>`는 한 클라이언트의 연결만 보여 줍니다.

**클라이언트 비밀.** `authMethod`는 `none`(기본값), `client_secret_post`, `client_secret_basic` 가운데 하나입니다. `none`이면 공개
클라이언트이고 `clientSecret`은 `null`입니다. 그 밖에는 `clientSecret`이 이 답에 한 번만 나옵니다. 서버는 비밀의 해시만
보관합니다. 답을 잃어버렸으면 클라이언트를 회수하고 다시 등록합니다.

**서명 키.** 어떤 답에도 비공개 키가 없습니다. 서명하고 있는 키는 사용 중지할 수 없습니다(`400`). `outcome`은 `RETIRED`이고, 이미
사용 중지된 키여서 바뀐 것이 없으면 `ALREADY_RETIRED`입니다. 키 교체는 MCP 서버가 다음에 시작할 때 처리하는 요청입니다. 기다리는
요청이 있거나 마지막 요청에서 5분이 지나지 않았으면 코드 `OAUTH_KEY_ROTATE_LIMIT`와 함께 `409`로 거절합니다.

**설정.** 답에는 `opState`, `dcrEnabled`, `dcrMaxClients`, `pruneRetentionSeconds`, `dcrRedirectHosts`, `updatedBy`, `updatedAt`,
`shown`이 있습니다. 실제로 적용되는 값이 아니라 저장된 값입니다. `null`은 서버 구성이 정한다는 뜻이며, 서버 구성에서 OAuth가
꺼져 있으면 `opState`가 `ON`이어도 켜지지 않습니다.

상태를 바꾸려면 설정을 읽은 뒤 `opState`(`PAUSED` 또는 `OFF`)를 그 답의 `shown`과 함께 보냅니다.

```json
{"opState": "PAUSED", "shown": "<마지막 답의 shown>"}
```

읽은 뒤에 설정이 바뀌었으면 코드 `CHANGED_SINCE_READ`와 함께 `409`로 답하고 아무것도 저장하지 않습니다. 다시 읽고 다시
정합니다. `ON`은 `400`으로 거절합니다. `ON`은 `/oauth` 화면에서 정합니다.

## 작업 규칙

이 API는 `ledger-server-tool`의 `rules-publish`, `rules-export`, `rules-import`, `rule-set` 명령이 하는 일을 합니다.

| 요청 | 명령 | 본문 | 답 |
|---|---|---|---|
| `GET /api/rule-sets` | `rule-set list` | – | `200` `ruleSets` |
| `POST /api/rule-sets` | `rule-set add` | `setCode`, `name` | `201` 세트 |
| `PUT /api/rule-sets/{setCode}/name` | `rule-set rename` | `name`, `expectedName` | `200` 세트 |
| `POST /api/rule-sets/{setCode}/retire` | `rule-set retire` | 없음 | `200` 세트 |
| `PUT /api/rule-sets/{setCode}/all-projects` (게시된 규칙이 있는 세트는 **재인증 필요**) | `rule-set all-projects` | `allProjects`, `reason`, `confirm` | `200` `setCode`, `affectedProjects` |
| `POST /api/projects/{projectId}/rule-sets` | `rule-set link` | `setCode`, `sortOrder`(선택) | `201` `affectedProject` |
| `DELETE /api/projects/{projectId}/rule-sets/{setCode}` | `rule-set unlink` | 없음 | `200` `affectedProject` |
| `GET /api/rule-sets/{setCode}/publications/preview` | `rules-publish --dry-run` | – | `200` `draftRev`, `diff`, 프로젝트별 규칙 수와 크기 |
| `POST /api/rule-sets/{setCode}/publications` (전체 프로젝트 세트는 **재인증 필요**) | `rules-publish` | `expectedDraftRev`, `reason`, `confirm`(전체 프로젝트 세트만) | `201` `setRevNo`, `setSha256`, `newVersions`, `affectedProjects` |
| `GET /api/projects/{projectId}/rules/export?lang=` | `rules-export` | – | `200` `rulesRev`, `rulesSha256`, `lang`, `content` |
| `POST /api/projects/{projectId}/rules/export/check` | `rules-export --check` | `content`, `lang`(선택) | `200` `matches`, `firstDifferentLine`, `lang` |
| `POST /api/rule-sets/{setCode}/imports/preview` | `rules-import --dry-run` | `content` | `200` `draftRev`, `items` |
| `POST /api/rule-sets/{setCode}/imports` | `rules-import` | `content`, `expectedDraftRev` | `201` `draftRev`, `items` |

`{setCode}`는 공유 세트의 코드입니다. 게시와 가져오기는 프로젝트의 세트도 받으며, 그 코드는 프로젝트 코드입니다.

**게시.** 미리 보기를 읽고, 거기서 본 것을 게시합니다.

1. `GET /api/rule-sets/{setCode}/publications/preview`는 `draftRev`, 초안이 더하고 바꾸고 폐기하는 규칙, 게시한 뒤 프로젝트마다
   규칙이 몇 개인지를 답합니다.
2. 그 `draftRev`로 `POST /api/rule-sets/{setCode}/publications`를 보냅니다.

   ```json
   {"expectedDraftRev": 7, "reason": "검토를 마친 규칙을 게시합니다"}
   ```

미리 보기 뒤에 초안이 추가·수정·게시되었으면 `409`와 코드 `VERSION_CONFLICT`로 답하고 아무것도 게시하지 않습니다. 미리 보기를 다시
읽으십시오. `expectedDraftRev`가 없으면 `400`입니다. 초안이 바꾸는 것이 없으면 `409`와 코드 `NO_CHANGE`입니다.

**전체 프로젝트 세트.** 세트를 전체 프로젝트에 적용하거나 되돌리는 것, 그런 세트를 게시하는 것은 `confirm`에 세트의 코드를 적어야 하고
그때마다 [재인증](#재인증)이 필요합니다. 둘 중 하나라도 없으면 아무것도 바꾸지 않습니다. 전체 프로젝트에
적용한 세트는 개별 프로젝트와의 연결이 없어집니다.

**이름 바꾸기.** `expectedName`은 읽은 이름입니다. 그사이 세트의 이름이 달라졌으면 `409`와 코드 `CHANGED_SINCE_READ`로 답하고 이름은
그대로입니다.

**연결.** `affectedProject`는 프로젝트 규칙의 새 판입니다. 세트가 게시한 것이 없어 프로젝트의 규칙이 바뀌지 않았으면 `null`입니다.
`sortOrder`가 없으면 이미 연결된 세트들의 뒤에 놓입니다.

**내보내기.** `content`는 `rules-export`가 파일에 쓰는 마크다운 문서이며 언어는 `lang`(`en`이 기본, 또는 `ko`)입니다. 서버는 파일을 쓰지
않습니다. 보관한 문서를 확인하려면 `content`로 보내십시오. 머리글이 가리키는 언어로 바이트 단위로 비교합니다. 같으면
`firstDifferentLine`은 `0`입니다. 확인은 아무것도 바꾸지 않습니다.

**가져오기.** `content`의 규칙마다 초안을 하나씩 추가하고 게시하지 않습니다. `expectedDraftRev`는 미리 보기의 `draftRev`이며, 그 뒤에
초안이 바뀌었으면 게시와 같이 거절합니다. 답의 `draftRev`는 가져온 뒤의 값입니다.

- 내보낸 문서를 가져오면 규칙마다 제목, 본문, 강도, 시점, 역할, 분류, ADR, 대체하는 규칙, 출처 인용이 문서의 순서대로 되돌아옵니다. 세트의
  새 규칙이 되므로 번호는 새로 매깁니다. 문서에 있는 모든 세트의 규칙을 가져옵니다.
- 그런 문서에 내보내기 형식과 다른 줄이 있거나 세트에 맞지 않는 규칙(예: 다른 프로젝트의 ADR)이 있으면 `400`으로 답하고 초안을 하나도
  추가하지 않습니다.
- 그 밖의 문서에서는 목록 항목 하나가 규칙 하나가 됩니다. 분류는 그 위의 제목이 정합니다.

**요청 크기.** `content`는 UTF-8로 256 KiB까지이며, 더 큰 문서는 `400`으로 거절합니다. 그래서 가져오기 API 둘과 내보내기 확인 API는
`ledger.admin.max-request-size`보다 512 KiB 큰 요청까지 받습니다. JSON에서는 줄바꿈, 따옴표, 역슬래시가 두 바이트이기 때문입니다. 그 밖의
글자는 더 커질 수 있는 `\uXXXX`가 아니라 UTF-8 그대로 보냅니다.
