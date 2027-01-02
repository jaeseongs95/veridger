# 관리자 가이드

[English](administration.md) · [가이드 목차](guide.ko.md)

## 소유자 점검 순서

1. 소유자 로그인 방식을 선택하고 로그인할 수 있는지 확인합니다. 소유자 인증 정보와 MCP Bearer 인증 정보는 분리해 관리합니다. [관리 웹](#관리-웹)을 참조합니다.
2. 클라이언트 PC마다 호스트 키를 등록합니다(`host-key-register`). 프로젝트를 만들고 접근할 호스트와 세션을 확인합니다. 부여하기 전에 `ledger_whoami`로 세션을 확인하고, 작업이 바뀌면 **세션 권한**에서 권한을 수정하거나 해제합니다.
3. **첨부**에서 새 업로드의 저장 위치와 파일 목록 크기 한도를 정하고, **산출물**에서 기록된 산출물을 검토하고 증빙을 엽니다. 인스턴스 점검, 백업, 업데이트, 복구는 [운영 및 장애 대응](operations.ko.md)을 따릅니다.

프로젝트의 기록을 조회하고 관리하는 방법은 [사용자 가이드](user-guide.ko.md)를 참조합니다.

## ledger-server-tool

서버를 설치하고 관리하는 소유자의 명령입니다. 서버가 있는 컴퓨터에서 실행합니다. jar는 설치 폴더(Linux `/opt/<name>`, Windows `C:\ProgramData\<name>\lib`)에 있습니다.

`java -jar ledger-server-tool.jar <command> [arguments]`. 옵션은 `--name=value` 형태로 씁니다. Spring 속성(`--ledger.jdbc.url=...`처럼 점이 있는 이름)도 같은 방식으로 전달합니다.
이 도구는 비밀 디렉터리를 소유한 사용자(Linux에서는 서비스 사용자)로 실행하며, 모든 소유자 작업은 그 사용자 이름으로 기록됩니다.

첫 단어가 `--help`(또는 `-h`, `help`)이면 모든 명령의 사용법을, `<command> --help`이면 그 명령의 줄을 출력합니다. `--version`만
주면 jar의 버전을 출력합니다. 이들은 표준 출력에 쓰고 설정·비밀·데이터베이스를 읽지 않은 채 종료 코드 `0`으로 끝납니다. 잘못된
명령 줄은 종료 코드 `2`로 거부되며 보고에 사용법이 들어갑니다.

표준 출력과 표준 오류의 글은 터미널의 인코딩을 따릅니다. 다른 프로그램이 출력을 읽거나 입력이 터미널이 아니어서 터미널 없이 실행되면
둘 다 UTF-8입니다.

비밀은 옵션으로 주지 않습니다. 제품의 비밀을 가리키는 옵션(`ledger.jdbc.password`, `ledger.mcp.token`,
`ledger.admin.token`, `ledger.admin.agent-token`, OpenID Connect 등록의 클라이언트 시크릿. Spring Boot가
같은 이름으로 묶는 모든 표기 포함)과, 어떤 설정이든 실을 수 있는 옵션 `spring.application.json`은 명령을 실행하기 전에
`SECRET_ON_COMMAND_LINE`(종료 코드 `2`)으로 거절하며 값은 출력하지 않습니다. 값이 비밀번호가 든 JDBC URL인 옵션(이름이 `password`, `passwd`, `pwd`, `pass`, `secret`, `token`, `apikey`, `secretkey`, `accesskey`로 끝나는 매개변수(`password2`처럼 뒤에 붙은 번호는 빼고 봅니다), 예를 들어 `?password=...`나 `;password=...`, 또는 사용자 정보 `user:password@host`)은 옵션 이름과 상관없이 같은 방식으로 거절합니다. URL에는 비밀번호를 빼고 비밀번호는 `ledger.jdbc.password`로 저장합니다.
비밀은 `secret-set`(숨김 입력 또는 `--stdin`)으로 저장하고,
명령은 비밀 저장소에서 읽습니다.

| 명령 | 구문 | 내용 |
|---|---|---|
| `secret-set` | `secret-set <name> [--stdin] [--if-absent]` | 숨김 입력으로 비밀을 저장합니다. `--stdin`이면 표준 입력의 첫 줄에서 받으며(인수나 환경 변수로는 받지 않습니다), `--if-absent`이면 이미 있는 비밀을 그대로 두고 아무것도 묻지 않습니다. `--stdin`으로 읽는 줄은 UTF-8이며 그렇지 않은 줄은 거절합니다(`INVALID_ENCODING`). Windows PowerShell 5.1은 프로그램으로 파이프하는 글자를 `$OutputEncoding`으로 인코딩하고 이 값은 바꾸지 않으면 ASCII이므로, 다른 문자가 든 비밀을 파이프하기 전에 `$OutputEncoding = [System.Text.UTF8Encoding]::new($false)`(바이트 순서 표시 없는 UTF-8)를 설정합니다 |
| `driver-register` | `driver-register --jar=<path> --class=<driver-class>` | JDBC 드라이버를 등록합니다. 데이터베이스가 필요하지 않습니다 |
| `token-generate` | `token-generate <name> [--print] [--copy-to=<name>]` | 무작위 토큰(`SecureRandom` 32바이트)을 비밀로 저장합니다. 이미 있는 비밀은 그대로 두며, `--print`는 방금 만든 토큰을 한 번만 보여 줍니다. `--copy-to`는 같은 토큰을 두 번째 이름으로도 한 번 저장합니다 |
| `migrate` | `migrate [--owner-account=<account>] [--app-account=<account>] [--stdin]` | 아직 적용하지 않은 스키마 파일을 적용하며(`--owner-account`를 주면 DDL 계정으로 실행하고 그 비밀번호는 입력받거나 `--stdin`이면 표준 입력에서 읽으며 저장하지 않습니다), 이어서 `dml-grants.sql`의 권한을 앱 계정에 부여합니다. 행을 버리거나 고아로 남길 스키마 파일은 시작 전에 `SCHEMA_DATA_CONFLICT`로 거부하고, 이름으로 찾을 수 없는 형태로 넘어온 마일스톤 이름은 바꾼 뒤 감사 기록에 남기며, 순서가 없는 마일스톤에는 만든 순서대로 순서를 매깁니다([업데이트와 마이그레이션](operations.ko.md#업데이트와-마이그레이션) 참조) |
| `setup` | `setup [--owner-account=<account>] [--app-account=<account>] [--stdin]` | 첫 설정입니다. `migrate`처럼 마이그레이션하고, 앱 계정이 스키마를 쓸 수 있는지 확인하며(쓸 수 없으면 종료 코드 `3`과 빠진 단계를 알림), 없는 시드 코드를 추가하고(있는 코드는 바꾸지 않음), 시드와 데이터베이스를 개수와 다이제스트로 대조합니다. 다시 실행해도 아무것도 바뀌지 않습니다 |
| `passkey-code` | `passkey-code [--remove-existing]` | 관리 웹에 소유자의 패스키를 등록하는 일회용 코드를 발급합니다(한 번만 보여 주고, 15분간 유효하며, 해시로만 저장합니다. 새 코드는 쓰지 않은 이전 코드를 끝냅니다). 패스키는 하나만 허용하므로 유효한 패스키가 있으면 코드를 발급하지 않습니다. `--remove-existing`은 유효한 패스키를 먼저 모두 닫고 코드를 발급합니다(패스키를 바꾸거나 잃은 경우) |
| `project-add` | `project-add <id> <code> <title> [--attr=<name>=<value>[,<value>...]]...` | 프로젝트를 추가합니다. `--attr`마다 프로젝트 속성 하나를 설정하며(`--attr=kind=software,publishing --attr=test_cases=Y`), `kind`의 첫 값이 주 구분입니다 |
| `project-attr-set` | `project-attr-set <id> <name>=<value>[,<value>...]...` | 프로젝트 속성을 설정합니다. 이름을 준 속성은 통째로 바뀌고, `<name>=`은 값을 지워 기본값으로 돌아가며, 나머지 속성은 그대로입니다. 행의 잠금 번호(`version`)가 오르고 `PROJECT_EDITED`에 `name=value`로 남습니다 |
| `code-set` | `code-set <group> <code> <name-ko> [<description-ko>] [--name-en=<text>] [--description-en=<text>] [--sort=<n>] [--inactive] [--direction=<direction>] [--atrb01=<text> ... --atrb10=<text>]` | 공통코드를 추가하거나 수정합니다. `--direction`(`GIVEN` 또는 `CANONICAL`)은 `RELATION_KIND` 그룹용입니다(`ledger_link` 도구 참고). `--atrbNN`은 코드의 속성 열을 설정하고 `--atrbNN=`은 지웁니다. 그룹이 뜻을 정한 열은 그 형식이어야 합니다(`PROJECT_KIND`의 `atrb01`은 `Y` 또는 `N`: 그 구분의 프로젝트에 테스트 케이스를 제안할지) |
| `codes` | `codes [<group>]` | 공통코드를 나열합니다 |
| `grant` | `grant <author> <project> <scope>... [--note=<text>] [--expires=<ISO-8601 with Z or an offset>]` | 작성자(`<vendor>:<session-id>`)에게 프로젝트의 범위를 바로 부여합니다 |
| `revoke` | `revoke <author> [<project> [<scope>]]` | 유효한 부여를 회수합니다 |
| `grants` | `grants [<author>]` | 유효한 부여를 나열합니다 |
| `host-key-register` | `host-key-register <label> <public-key-or-block> <fingerprint>` | 클라이언트 PC에서 훅의 `host-key <server>`가 출력한 공개키를 그 PC를 나타내는 라벨로 등록합니다. 둘째 인자는 키만이거나 출력된 세 줄이며, 지문이 키와 맞지 않으면 거절합니다. 같은 라벨에 같은 키를 다시 등록하면 아무것도 바뀌지 않고, 같은 키를 다른 라벨로 등록하거나 유효한 라벨에 다른 키를 등록하면 거절합니다 |
| `host-key-revoke` | `host-key-revoke <fingerprint-or-label>` | 지문이나 라벨이 가리키는 유효한 호스트 키를 닫습니다. 행은 닫힌 채 남으며, 그 PC의 키를 다시 등록할 때까지 그 PC의 세션은 거절됩니다(`ATTESTATION_SIGNATURE_INVALID`). 세션의 부여는 그대로 남습니다 |
| `host-key-list` | `host-key-list` | 유효한 호스트 키를 라벨, 지문, 등록 시각, 등록한 사람과 함께 나열합니다 |
| `oauth-client-add` | `oauth-client-add <name> <redirect-uri>... [--auth-method=<method>]` | OAuth 2.1 MCP 클라이언트를 수동으로 등록합니다(`--auth-method`는 `none`, `client_secret_post`, `client_secret_basic` 중 하나이며 기밀 클라이언트는 시크릿을 한 번만 출력하고 SHA-256 해시만 저장합니다) |
| `oauth-client-list` | `oauth-client-list` | 활성 OAuth 2.1 클라이언트를 나열합니다 |
| `oauth-grant-list` | `oauth-grant-list [--client=<client-id>]` | 유효한(해지되지도 만료되지도 않은) OAuth 2.1 토큰 계열을 `oauth-grant-revoke`에 넣을 계열 ID, 세션 작성자, 클라이언트, 범위, 발급 시각, 만료 시각과 함께 나열합니다. `--client`를 주면 그 클라이언트의 계열만 보여 주며, 토큰은 출력하지 않습니다 |
| `oauth-client-revoke` | `oauth-client-revoke <client-id>` | OAuth 2.1 클라이언트를 해지하고 해당 클라이언트에 발급된 활성 토큰 계열을 모두 함께 해지합니다. 없거나 이미 해지된 클라이언트는 거절하며(`NO_LIVE_OAUTH_CLIENT`), 아무것도 바꾸거나 감사 기록에 남기지 않습니다 |
| `oauth-grant-revoke` | `oauth-grant-revoke <family-id> \| --all --reason=<text>` | OAuth 2.1 토큰 계열 하나를 즉시 해지하거나(ID는 `oauth-grant-list` 참고), `--all`과 필수 `--reason`으로 모든 활성 토큰 계열을 일괄 해지합니다(긴급 로컬 복구, 소유자 감사 기록 `OAUTH_GRANT_REV_ALL`). 단건 지정 시 없거나 이미 해지된 계열은 거절하며(`NO_LIVE_OAUTH_GRANT`), 아무것도 바꾸거나 감사 기록에 남기지 않습니다 |
| `oauth-key-retire` | `oauth-key-retire <key-id>` | 더 이상 서명하지 않는 OAuth 2.1 서명 키를 사용 중지합니다. 이 키가 발급한 액세스 토큰은 24h와 `ledger.mcp.oauth.access-token-ttl` 중 더 긴 시간 동안 더 검증되고 그 뒤 JWKS에서 빠집니다. 사용 중지는 소유자 감사 기록(`OAUTH_KEY_RETIRED`)에 남습니다. 현재 서명하는 키와 없는 키는 거부하고, 이미 사용 중지된 키는 그렇다고 답하며, 이때는 아무것도 바꾸거나 감사 기록에 남기지 않습니다 |
| `oauth-setting` | `oauth-setting [--state=<OFF\|PAUSED>]` | 저장된 OAuth 2.1 런타임 설정(`oauth_setting`)을 조회하거나, 관리 웹에 접근할 수 없을 때 로컬에서 운영 상태를 `OFF` 또는 `PAUSED`로 좁힙니다(`local.yaml` 상한을 넓힐 수 없으며 `OAUTH_SETTING_SET` 기록) |
| `oauth-key-rotate` | `oauth-key-rotate [--note=<text>]` | MCP 서버가 다음 시작 시 자체 키 디렉터리에서 새 Ed25519 키를 생성·활성화하도록 OAuth 2.1 서명 키 회전 요청(`oauth_key_request`)을 등록합니다(`OAUTH_KEY_ROTATE` 기록, 재요청 간격 제한 적용) |
| `attachments-check` | `attachments-check [--purge-orphans]` | 첨부를 그 파일 및 키와 맞춰 봅니다. 어느 행도 가리키지 않는 파일과 `attachments-rekey`가 대체한 파일은 지우지 않고 `orphans/`로 옮기며, `orphans/`에 있던 파일의 행이 다시 생겼으면 되돌립니다. 보고서는 건수와, 없어졌거나 손상되었거나 어느 이력 행도 가리키지 않는 첨부의 ID(저장 키나 경로는 출력하지 않습니다)를 보여 주고, 없어졌거나 손상된 첨부가 있으면 종료 코드는 `1`입니다. 키 파일이 없거나 디스크를 읽을 수 없으면 점검은 그 오류로 멈추며, 손상된 파일로 보고하지 않습니다. `--purge-orphans`는 먼저 `orphans/`에서 어느 행도 가리키지 않는 파일을 지우고(행이 다시 생긴 파일은 지우지 않고 점검이 되돌립니다) 그 수를 감사 기록에 남깁니다 |
| `attachments-rekey` | `attachments-rekey --from=<keyId>` | 키 `<keyId>`로 쓴 첨부 파일을 활성 키 `ledger.attachments.active-key-id`(다른 키여야 합니다)로 다시 씁니다. 옛 파일은 `ledger.attachments.orphan-grace`가 지난 뒤 `attachments-check`가 `orphans/`로 옮깁니다 |
| `attachments-key-create` | `attachments-key-create` | 키 디렉터리에 새 256비트 키 파일을 만들고(서비스 계정만 읽을 수 있습니다. Windows에서는 설치한 사용자와, 읽기만 하는 서비스 계정들) 키 ID를 출력합니다. 키 자체는 출력하지 않으며, 새 업로드를 그 키로 쓰려면 `ledger.attachments.active-key-id`를 그 값으로 설정합니다 |
| `rules-publish` | `rules-publish --set=<code> --reason=<reason> [--dry-run] [--confirm=<code>]` | 로컬 소유자 권한으로 세트의 작업 규칙 초안을 게시합니다. `--dry-run`은 커밋 없이 변경 diff와 프로젝트별 한도를 미리 보며, `all-projects` 전역 세트는 세트 코드와 일치하는 `--confirm=<code>`가 필요합니다 |
| `rules-export` | `rules-export --project=<id> --out=<path> [--check] [--lang=<ko\|en>] [--force]` | 프로젝트의 현재 게시된 작업 규칙을 `ledger_rules`(`markdown`)와 바이트 단위로 동일한 결정적 UTF-8 마크다운 파일로 내보냅니다. `--check`는 전체 바이트를 대조해 같으면 종료 코드 `0`, 다르거나 파일이 없으면 첫 차이 줄과 함께 종료 코드 `3`(`OPERATOR_STEP`)을 반환합니다. 심볼릭 링크를 거부하며 내보내기 헤더가 없는 기존 파일은 `--force`가 있을 때만 덮어씁니다 |
| `rules-import` | `rules-import --set=<code> --from=<path> [--dry-run]` | 일반 UTF-8 마크다운 파일(최대 256 KiB, 심볼릭 링크·재분석 지점 거부)을 게시하지 않고 `ADD` 초안으로만 불러옵니다. `--dry-run`은 쓰기 없이 구문 검증과 파싱된 규칙 건수만 확인합니다 |
| `rule-set` | `rule-set <list\|add\|rename\|retire\|link\|unlink\|all-projects> [<code>] [--name=<name>] [--project=<id>] [--order=<n>] [--on\|--off] [--confirm=<code>] [--reason=<reason>]` | 공유 작업 규칙 세트, 프로젝트 연결, `all-projects` 전역 상태를 관리합니다(`all-projects` 변경에는 세트 코드와 일치하는 `--confirm=<code>`가 필요합니다) |
| `render-deploy` | `render-deploy --java=<path> --jdbc-url=<url> --app-account=<account> [--name=<name>] [--platform=<platform>] [--home=<path>] [--schema=<name>] [--mcp-port=<n>] [--admin-port=<n>] [--mcp-host=<host>] [--admin-host=<host>] [--service-account=<account>] [--root=<directory>] [--check]` | 서비스 정의(systemd 유닛, Windows에서는 WinSW 설정)와 설정을 씁니다. 설치기가 호출합니다 |
| `prepare-host` | `prepare-host --jars=<dir> --driver-jar=<file> [--winsw=<file>] --java=<path> --jdbc-url=<url> --app-account=<account> [--name=<name>] [--platform=<platform>] [--home=<path>] [--schema=<name>] [--mcp-port=<n>] [--admin-port=<n>] [--mcp-host=<host>] [--admin-host=<host>] [--service-account=<account>] [--root=<directory>] [--regrant]` | 호스트의 파일을 준비합니다(root로, Windows에서는 관리자 권한으로 실행). 폴더를 소유자·모드 또는 ACL(Windows에서는 서비스 계정의 접근과 설치한 사용자의 비밀 폴더)과 함께 만들고, jar와 드라이버(Windows에서는 WinSW도)를 복사하고, `render-deploy`가 쓰는 것을 씁니다. 설치기가 호출합니다. `--regrant`(Windows 전용이며 Linux에서는 거부)는 백업에서 복원한 파일을 위해 설치의 모든 파일 권한을 서비스 계정에 다시 줍니다 |
| `install-default` | `install-default <name>` | 시드 번들에서 설치 기본값 하나(`instance-name`, `mcp-port`, `admin-port`)를 출력합니다. 설치기가 기본값을 이것으로 받습니다 |
| `install` | `install --jars=<dir> --driver-jar=<file> --driver-class=<class> --owner-account=<account> --app-account=<account> --jdbc-url=<url> [--name=<name>] [--platform=<platform>] [--home=<path>] [--java=<path>] [--winsw=<file>] [--schema=<name>] [--mcp-port=<n>] [--admin-port=<n>] [--mcp-host=<host>] [--admin-host=<host>] [--pg-dump=<file>] [--repo=<owner/repo>] [--service-account=<account>] [--updater=<file>] [--version=<ver>] [--root=<dir>] [--stdin] [--non-interactive]` | 애플리케이션 컨텍스트 없이 검증된 릴리스 jar로 서버 서비스를 설치하거나 업그레이드합니다. 실패하면 이전 jar·설정·서비스를 복원합니다. 단, 릴리스에 새 스키마 파일이 있고 `setup`부터 실패한 경우는 복원하지 않습니다([장애 진단](operations.ko.md#장애-진단)) |
| `host-update` | `host-update provision --lib=<dir> --etc=<dir> --driver-jar=<file> --pg-dump=<file> --owner-account=<account> --jdbc-url=<url> --app-account=<account> [--stdin] \| plan --lib=<dir> --candidate=<dir> --etc=<dir> \| backup --lib=<dir> --backup=<dir> \| migrate --lib=<dir> --candidate=<dir> --backup=<dir> \| init-attachment-key --etc=<dir> --service-account=<account> \| apply --name=<name> --lib=<dir> --etc=<dir> --mcp-port=<n> --admin-port=<n> --repo=<owner/repo> [--health-ceiling=<seconds>] [--java=<path>]` | 설치기와 호스트 갱신기 가운데 root(Linux)나 관리자 권한(Windows)으로 실행되는 단계입니다. 애플리케이션을 시작하지 않고 옵션이 가리키는 디렉터리만 읽습니다. `provision`은 자동 스키마 갱신용 데이터베이스 소유자 계정을 보관하고, `plan`은 `--candidate`의 jar에 대해 `MIGRATE` 또는 `JARS_ONLY`를 출력하며, `backup`은 데이터베이스의 `pg_dump`를 `--backup`에 쓰고, `migrate`는 `--candidate`의 jar에 든 스키마 파일을 소유자 계정으로 적용하며, `init-attachment-key`는 첫 첨부 키를 만들고, `apply`는 고정 디렉터리·백업·선택적 마이그레이션·헬스 대기(`--health-ceiling`은 두 서비스를 합쳐 기다리는 최대 시간)·롤백 또는 `RECOVERY_REQUIRED` 기록으로 대기 중인 업데이트 요청을 검증·설치합니다. 설치기와 갱신기가 호출하며, 다른 명령처럼 명령줄이 틀리면 종료 코드 `2`, 단계가 실패하면 `1`로 끝납니다 |

호스트 키는 PC(PC 계정과 MCP 서버 이름)를 증명하고, 그 PC의 각 세션이 무엇을 할 수 있는지는 부여가 정합니다. 라벨은 영문자나 숫자로 시작하고 영문자, 숫자, `.`, `_`, `-`가 이어지며 최대 100자이고 지문의 모양(16진수 64자)이 아니어야 합니다. 예: `work-pc`. `host-key-register`와 `host-key-revoke`는 소유자 감사 기록에 `HOST_KEY_REGISTERED`와 `HOST_KEY_REVOKED`를 남깁니다. MCP 도구나 관리 웹 화면으로는 키를 등록할 수 없습니다. PC 쪽 절차는 [에이전트 연동](client-hooks.ko.md#연결-확인)을 참조합니다.

작업 규칙 CLI 명령(`rules-publish`, `rules-export`, `rules-import`, `rule-set`)은 호스트의 로컬 소유자 신뢰로 동작하며, 전체 프로젝트 세트의 전역 작업에는 `--confirm=<code>`가 필요합니다. `rules-export --check`는 파일이 다르거나 없으면 종료 코드 `3`(`OPERATOR_STEP`)으로 끝나며, 데이터베이스 접근이 없는 작업 공간에서는 MCP `ledger_rules`의 `markdown` 출력과 대조할 수 있습니다. `./AGENTS.md`, `./CLAUDE.md`, `./GEMINI.md` 같은 벤더 파일 경로는 `--out` 대상 예시일 뿐이며 자동으로 읽거나 실행하지 않고, `rules-import`는 `ADD` 초안만 적재할 뿐 자동 게시하지 않습니다. `rules-export`가 쓴 문서를 가져오면 규칙마다 모든 필드가 문서의 순서대로 되돌아오고, 규칙 번호는 그 세트에서 새로 매깁니다. 내보내기 형식과 다른 줄이 있으면 그 줄 번호와 함께 가져오기를 거절합니다. 그 밖의 문서에서는 목록 항목 하나가 규칙 하나가 됩니다.

## ledger-cli

에이전트와 소스가 있는 컴퓨터에서 쓰는 명령입니다. 실행 방법은 `java -jar ledger-cli.jar <command> [arguments]`이고, 옵션, `--help`, 비밀의 규칙은 [ledger-server-tool](#ledger-server-tool)과 같습니다. [상주 프로그램](client-hooks.ko.md#이-프로그램이-실행하는-ledger-cli-명령)이 이 명령을 실행합니다. `tests-migrate`의 `export`와 `renumber`는 데이터베이스를 쓰므로 서버에서 `ledger-server-tool.jar`로 실행합니다.

| 명령 | 구문 | 내용 |
|---|---|---|
| `attachments-prepare` | `attachments-prepare <file> [--name=<name>]` | 일반 파일 하나를 스트리밍으로 한 번 읽어 `artifact_begin`에 쓸 JSON(`fileName`, `size`, `sha256`, `mediaType`)을 출력합니다. 서버나 데이터베이스에 연결하지 않습니다 |
| `attachments-send` | `attachments-send <file> --upload-id=<id> --upload-ticket-file=<file> [--url=<url>]` | `artifact_begin`이 준 서명된 업로드 티켓으로 파일 하나를 `POST /attachments/upload-chunk`에 HTTP로 전송합니다(티켓은 파일의 첫 줄에서 읽고 파일이 `-`이면 표준 입력에서 읽으며 인자로는 받지 않습니다. 유일한 자격이 티켓이며 MCP 연결, 베어러 토큰, 브라우저 로그인이 필요 없습니다) |
| `attachments-upload` | `attachments-upload <mode> --file-list=<list> [--operation-key=<key>] [--staging=<json>] [--url=<url>]` | 파일을 계획하거나, `artifact_begin` 데이터(`--staging`)의 업로드 티켓으로 HTTP 전송합니다. 서버 주소는 `--url`, 없으면 `artifact_begin` 데이터의 `transferUrl`, 그것도 없으면 로컬 서버입니다 |
| `attachments-download` | `attachments-download --plan=<json> --out=<file> [--url=<url>]` | `artifact_read` 계획의 서명된 다운로드 티켓으로 `GET /attachments/download`에서 검증한 원본을 HTTP로 저장합니다. MCP 연결, 베어러 토큰, 브라우저 로그인이 필요 없습니다. 서버 주소는 `--url`, 없으면 계획의 `transferUrl`(소유자가 `ledger.attachments.transfer.url`을 설정합니다. `artifact_chunk`는 `ledger.attachments.transfer.mcp-chunks`가 `true`가 아니면 꺼져 있습니다. [설치 안내](installation.ko.md) 참고), 그것도 없으면 로컬 서버입니다 |
| `tests-convert` | `tests-convert <file-or-glob>... [--out=<file>] [--suite=<name>] [--variant=<name>]` | JUnit XML 파일(Maven Surefire, Gradle, jest-junit, Vitest, pytest `--junitxml`; 일반 또는 gzip; 따옴표로 감싼 글롭은 명령이 직접 읽음)을 Veridger 테스트 매니페스트 v3 파일 하나로 변환([테스트 결과 파일](#테스트-결과-파일) 참고). `testcase`의 속성 `veridger.case_id`에서 읽은 테스트케이스 번호마다 결과 하나를 쓰며, 이 속성이 없는 시험은 `unnumbered`로 세고 파일에는 쓰지 않음. `--suite`는 결과의 suite 이름(주지 않으면 `junit`), `--variant`는 시험을 돌린 환경의 이름. 시험 목록은 쓰지 않으며 `tests-scan`과 [테스트 어댑터](test-adapters.ko.md)가 만듦. 이 컴퓨터에서만 동작하며 `--out`이 없으면 개수와 앞쪽 번호만 출력 |
| `tests-scan` | `tests-scan <path>... [--root=<dir>] [--out=<file>] [--suite=<name>] [--unnumbered] [--lang=java,js,python] [--framework=<name>] [--exclude=<glob>...] [--ci --project=<id> --operation-key=<key> [--milestone=<name>\|--milestone-id=<id>] [--oidc] [--oidc-token-file=<file>] [--url=<server>]]` | Java(JUnit 5/4, TestNG), JS/TS(Jest, Vitest, 기본 JS 테스트 러너), Python(pytest, `unittest`) 소스의 시험을 컴파일하거나 실행하지 않고 읽음. 시험마다 클래스나 파일에 적은 종류(`@VeridgerKind`, `veridgerKind`, `veridger_kind`; 필수)와 시험에 적은 테스트케이스 번호(`@VeridgerCase`, `veridgerCase`, `veridger_case`; 없을 수 있음)를 읽으며, 문제는 한 번에 모두 알리고 그때는 아무것도 쓰지 않음. 시험을 물려주는 상위 클래스의 파일도 함께 지정해야 함. `--out`은 Veridger 테스트 매니페스트 v3를 쓰고, 그 `--suite`는 주지 않으면 프레임워크 이름이며 시험의 프레임워크가 여럿이면 필수. `--unnumbered`는 아무것도 쓰지 않고 번호 없는 시험을 모두 표시 이름, 종류, 경로와 함께 출력. 둘 다 없으면 개수와 앞쪽 시험을 출력. `--ci`는 `--operation-key`와 함께 CI 자격 증명으로 매니페스트를 직접 동기화([테스트 클라이언트 어댑터](test-adapters.ko.md) 참고) |
| `tests-coverage` | `tests-coverage <report-or-glob>... --commit=<sha> [--results=<file> --out=<file>]` | 프로젝트의 여러 모듈과 언어의 코드 커버리지 보고서를 합쳐 줄과 분기가 모두 몇 개이고 몇 개가 실행됐는지 출력합니다. `--results`를 주면 그 결과 파일에 수치와 커밋을 더해 `--out`에 씁니다([코드 커버리지](#코드-커버리지) 참고). 서버와 로그인이 필요 없습니다 |
| `tests-join` | `tests-join --parts=<folder> [--parts=<folder>...] [--manifest-out=<file>] [--results-out=<file>]` | [시험 어댑터](test-adapters.ko.md)를 붙인 Gradle 빌드의 시험 JVM이 조각 폴더에 쓴 것을 합쳐 시험 매니페스트나 결과 파일, 또는 둘 다를 쓰고(둘 중 하나는 필요합니다) 시험과 결과가 몇 건인지 출력합니다. 가장 최근 실행만 합치며, 빼놓은 이전 실행의 조각이 있는 폴더를 알려 줍니다. 출력 자리의 이전 파일은 바뀌고, 파일을 쓰지 못하면 명령이 실패합니다. 서버와 로그인이 필요 없습니다 |
| `tests-upload` | `tests-upload <plan-or-send> <file-or-glob>... [--out=<file>] [--staging=<file>] [--url=<server>] \| --ci <file-or-glob>... --project=<id> --operation-key=<key> [--milestone=<name>\|--milestone-id=<id>] [--run-key=<key>] [--environment=<env>] [--oidc] [--oidc-token-file=<file>] [--sync] [--out=<file>] [--url=<server>]` | `plan`은 결과 파일을 서버와 같은 방식으로 읽고 `ledger_test_results`의 `upload` 인자에 넣을 `size`, `sha256`, `format`을 출력(JUnit XML 파일 여러 개는 `--out`에 결과 파일 하나로 합침). `send`는 그 호출의 답을 `--staging` 파일로 저장해 그 안의 서명된 티켓으로, 서버가 받은 청크부터 `POST /tests/ingest-chunk`에 HTTP로 전송(티켓은 인자로 받지 않음. [큰 실행 보내기](#큰-실행-보내기) 참고). `--ci`는 환경 변수 `VERIDGER_CI_TOKEN` 또는 `--oidc`(환경 변수 `VERIDGER_OIDC_TOKEN`이나 `--oidc-token-file`을 `POST /api/ci/oidc/exchange`로 교환)를 사용해 `/api/ci/tests/*`로 결과를 게시(또는 `--sync`로 매니페스트 동기화)하며, 토큰은 명령줄 인자로 받지 않고 루프백 외 평문 `http` 전송을 거부. `--operation-key`는 직접 정하는 실행의 키(예: CI 작업 ID, 최대 128자)이며, 실패 뒤 같은 키로 같은 명령을 다시 실행하면 서버가 파일을 두 번 스테이징하지 않고 처음 한 일을 재생 |
| `tests-status` | `tests-status --staging=<file> [--url=<server>]` | 올린 결과 파일이나 매니페스트 파일의 전송 상태를 출력: 상태, 서버가 받은 바이트, 다음에 기다리는 청크 |
| `tests-sync` | `tests-sync <plan-or-send> <file> [--staging=<file>] [--url=<server>]` | `plan`은 테스트 매니페스트를 서버와 같은 방식으로 읽고 `ledger_test_sync`의 `upload` 인자에 넣을 `size`, `sha256`과 매니페스트의 `suite`, 시험 수 `tests`, 테스트케이스 번호 수 `cases`, 번호 없는 시험 수 `unnumbered`를 출력. `send`는 그 호출의 답을 `--staging` 파일로 저장해 그 안의 티켓으로 `POST /tests/ingest-chunk`에 전송하고 동기화에 쓸 `ingestId`를 출력([큰 카탈로그 동기화하기](#큰-카탈로그-동기화하기) 참고) |
| `tests-migrate` | `tests-migrate <step> [<path>...] [--project=<id>] [--out=<file>] [--cases=<file>] [--kind=<glob>=<KIND>...] [--js-sdk=<file>] [--root=<dir>] [--lang=java,js,python] [--exclude=<glob>...]` | Veridger 17을 쓰던 프로젝트의 시험 소스를 18 버전이 소스에서 읽는 종류와 테스트케이스 번호로 옮김. 18.x에서만 제공. `<step>`은 `export`, `plan`, `renumber`, `apply`이며 순서는 [17 버전의 테스트케이스 옮기기](#17-버전의-테스트케이스-옮기기) 참고. `export`는 `--project`의 테스트케이스를 옛 시험 이름과 함께 `--out`에 씀. `plan`은 소스를 바꾸지 않고, 바꿀 내용과 확실하지 않은 것의 전체 목록을 `--out`에 씀. 종류는 옛 표시, `veridger-test-kinds.txt`, `--kind`에서, 번호는 `--cases`로 준 `export`나 `renumber`의 파일에서 정하며, `--cases`가 없으면 종류만 계획. 번호의 종류가 클래스와 다른 테스트케이스는 이름이 `-renumber.json`으로 끝나는 두 번째 파일에 적음. `renumber`는 그 파일을 받아 테스트케이스에 새 번호를 주고 `export`와 같은 형식의 파일을 씀. `--js-sdk`는 SDK를 아직 가져오지 않는 JS/TS 파일이 쓸 `veridger-sdk.js`. `apply`는 `<path>` 대신 `plan`의 파일을 받아 소스를 바꾸며, 계획 뒤에 고친 파일이 하나라도 있으면 모두 거부하고, 중간에 멈춘 뒤 다시 실행하면 이어서 함([17 버전에서 옮기기](test-adapters.ko.md#17-버전에서-옮기기) 참고) |
| `mcp-check` | `mcp-check [--url=<url>] [--oauth]` | OAuth 또는 비밀 저장소의 토큰(`secret-set ledger.mcp.token`)으로 연결해 도구를 확인합니다. `--url`은 `https`이며, 루프백 호스트(`localhost`, `127.0.0.0/8`, `::1`)에만 `http`를 허용합니다. 토큰이나 OAuth 인증 정보를 원격 호스트에 평문으로 보내지 않습니다 |

`ledger-cli.jar`는 18.x까지 `ledger-server-tool`의 모든 명령도 함께 담습니다. 이 방식은 18.1.0부터 지원 중단 예정이며 19.0.0에서 없어집니다. 출력과 종료 코드는 두 jar가 같습니다. 같은 폴더에 `ledger-server-tool.jar`가 있으면 `ledger-cli.jar`가 서버 명령을 실행할 때마다 표준 오류에 경고 한 줄을 냅니다. 업데이터가 부르는 `host-update apply`에는 경고가 없습니다.

관리 웹의 업데이트로 18.0.0에서 올린 서버에는 `ledger-server-tool.jar`가 아직 없습니다. 18.0.0의 업데이터가 이 파일을 모르기 때문입니다. 다음 업데이트나 설치기 실행이 파일을 놓을 때까지 그 서버에서는 같은 명령을 `ledger-cli.jar`로 실행합니다.

## 테스트 결과 파일

Veridger 테스트 매니페스트 v3 파일은 줄마다 JSON 객체 하나인 NDJSON이며 각 줄에 `format_version` 3과 `kind`가 있습니다. 첫 줄은 헤더로, 파일의 `suite`를 적고 결과 파일이면 시험을 돌린 환경을 `variant`로 적을 수 있습니다. 그 뒤로 시험 줄이나 결과 줄이 옵니다. 시험 줄은 그 suite의 소스에 있는 시험의 목록(매니페스트)이며 `name`, `case_kind`, 그리고 시험의 테스트케이스 번호 `case_ids`(번호 없는 시험은 빈 목록)를 담고, `tests-scan`과 테스트 어댑터가 씁니다. 결과 줄은 테스트케이스 번호를 `case_id`로 담고, 어댑터와, JUnit XML에서 `tests-convert`가 씁니다. 결과 파일에는 실행의 [코드 커버리지](#코드-커버리지) 줄이 하나 있을 수 있습니다. JUnit 5, Maven, Gradle, Jest, Vitest, pytest에서 직접 파일을 쓰는 어댑터는 [테스트 클라이언트 어댑터](test-adapters.ko.md)를 참고합니다.

```
{"format_version":3,"kind":"header","tool":"ledger-cli tests-convert","tool_version":"18.0.0","suite":"backend"}
{"format_version":3,"kind":"test","name":"org.example.CartTest.totals()","case_kind":"UNIT","case_ids":["SHOP-TC-UNIT-0001"],"framework":"junit5","path":"src/test/java/org/example/CartTest.java"}
{"format_version":3,"kind":"result","case_id":"SHOP-TC-UNIT-0001","outcome":"PASS","flaky":true,"attempts":2,"duration_ms":12}
```

- JUnit XML 시험의 번호는 `testcase`의 속성 `veridger.case_id`에서 읽으며 쉼표로 나눕니다. 예: `<properties><property name="veridger.case_id" value="SHOP-TC-UNIT-0001, SHOP-TC-UNIT-0002"/></properties>`. 이 속성이 없는 시험은 세기만 하고 쓰지 않습니다. `--out` 없이 `tests-convert`를 실행하면 번호가 있는 시험이 몇 개인지 볼 수 있습니다.
- 번호가 같은 시험 여러 개는 그 테스트케이스 결과의 `parts`가 되며, 결과는 그중 가장 나쁜 것입니다. 항목의 이름은 시험의 이름인 `classname.name`입니다. 클래스 이름이 비었거나 이름이 클래스 이름으로 시작하면(jest-junit은 둘 다에 스위트 제목을 씀) `name`만 씁니다.
- 재시도는 파일에서 읽습니다. Surefire의 `flakyFailure`, `flakyError`, `rerunFailure`, `rerunError`, `rerun` 요소, 그리고 두 번 이상 쓰인 케이스(Gradle 재시도)가 시도로 셉니다. 실패한 시도 뒤에 통과한 케이스는 `flaky`가 붙은 `PASS`이고, 아니면 가장 나쁜 결과(`ERROR`, `FAIL`, `SKIP` 순)입니다.
- `SKIP`은 실행 기록에는 남지만 마일스톤에서 테스트케이스의 상태를 바꾸지 않습니다. 건너뛴 시험은 실행되지 않은 것이므로 케이스는 그 앞의 결과를 유지하고, 앞의 결과가 없으면 실행 안 함으로 남습니다.
- 실패는 메시지(없으면 본문 첫 줄)만 최대 2000자 남깁니다. 테스트 출력(`system-out`, `system-err`)과 스택 트레이스는 남기지 않고, 메시지의 장부 ID는 `[id]`로 바뀝니다.
- 파일은 프로젝트를 정하지 않습니다. `project`, `project_id`, `projectId`가 있는 줄은 거부하며 프로젝트는 명령이나 호출의 인자로만 정합니다.
- 제한: 파일은 64MiB 이하, gzip 파일은 크기의 100배와 512MiB 이하로만 풀립니다. XML은 DTD와 외부 엔티티를 읽지 않고 문서 유형 선언을 거부하며, 32단계를 넘는 중첩을 거부하고(Java XML 파서의 기본값에 따라 속성 200개를 넘는 요소도 거부) 텍스트는 64KiB까지만 남깁니다. 매니페스트 한 줄은 1MiB 이하의 올바른 UTF-8이고 중첩 16단계, 문자열 65,536자 이하이며 같은 필드를 두 번 쓸 수 없습니다. `format_version`이 없거나 `3`이 아니면 거부합니다. 거부 메시지에는 줄 번호만 있고 파일 내용은 없습니다.

### 코드 커버리지

실행에는 시험이 코드를 얼마나 실행했는지도 담을 수 있습니다. `tests-coverage`가 커버리지 도구가 쓴 보고서를 읽어 결과 파일에 수치를 더하고, `tests-upload`가 실행과 함께 보냅니다.

```sh
java -jar ledger-cli.jar tests-coverage '**/build/reports/jacoco/**/*.xml' coverage.xml web/coverage/lcov.info --commit=$(git rev-parse HEAD) --results=results.ndjson --out=results-with-coverage.ndjson
java -jar ledger-cli.jar tests-upload plan results-with-coverage.ndjson
```

- 보고서는 JaCoCo XML, coverage.py의 XML(`coverage xml`, Cobertura 형식), lcov(Istanbul, c8, Vitest, gcov)이며 내용으로 구분합니다. 일반 파일과 gzip을 모두 읽고, 여러 모듈과 언어의 보고서를 합칩니다.
- 여러 보고서에 있는 줄은 한 번만 세고, 어느 하나에서라도 실행됐으면 실행된 줄입니다. 그러므로 단위 시험과 통합 시험의 보고서를 함께 줍니다. lcov 보고서의 상대 경로 파일은 보고서의 폴더부터 위로 올라가며 찾으므로, 두 패키지에 있는 같은 이름의 파일은 따로 셉니다. JaCoCo는 파일을 패키지로 구분합니다.
- 파일에는 커밋(전체 SHA)과 센 줄·분기의 수를 담은 한 줄만 더해집니다. 소스와 파일 이름은 PC 밖으로 나가지 않습니다.

  ```
  {"format_version":3,"kind":"coverage","commit":"0123456789abcdef0123456789abcdef01234567","lines_total":1200,"lines_covered":1010,"branches_total":300,"branches_covered":214}
  ```

- 형식이 틀린 보고서는 줄을 알리며 거부하고 아무것도 쓰지 않습니다. XML의 문서 형식 선언은 읽지 않고 외부 개체는 가져오지 않습니다.
- 관리 웹에 있는 마일스톤의 실행 탭과 `ledger_tests`의 `view=runs`는 수치가 있는 최신 공개 실행의 수치와, 앞선 마일스톤 중 가장 가까운 것과의 차이를 퍼센트포인트로 보여 줍니다. 비율은 소수 한 자리로 내림합니다.
- 프로젝트는 속성 `coverage_line_min`과 `coverage_branch_min`으로 최소 비율을 정할 수 있습니다(1~100, 처음에는 없음). 그러면 마일스톤에 충족 여부가 보입니다. 수치가 없는 마일스톤은 `NOT_REPORTED`이며 충족으로 보지 않습니다. 알려 주기만 하고 완료를 막지는 않습니다.
- 서버는 소스 줄을 받지 않으므로 신규 코드의 커버리지는 알려 주지 않습니다. 그 수치는 SonarQube처럼 소스를 읽는 도구로 확인합니다.

### 큰 실행 보내기

결과가 많거나 CI 작업이 파일로 쓰는 실행은 파일 그대로 HTTP로 보냅니다. 그래서 파일 내용이 모델의 컨텍스트를 거치지 않습니다.

1. `ledger-cli tests-upload plan target/surefire-reports/*.xml --out=results.ndjson`은 서버와 같은 방식으로 파일을 검사하고 `size`, `sha256`, `format`을 출력합니다.
2. 그 세 값을 `upload`에 넣어(`run_key`, `milestone`, `reason`과 함께) `ledger_test_results`를 호출합니다. 실행은 대상 활성 마일스톤에 대기 상태로 생성됩니다. 답을 `staging.json`으로 비공개로 저장하세요. 그 안의 `upload.ticket`이 전송의 자격입니다.
3. `ledger-cli tests-upload send results.ndjson --staging=staging.json`이 파일을 `POST /tests/ingest-chunk`로 보냅니다. 끊기면 같은 명령으로 이어 보내고, `ledger-cli tests-status --staging=staging.json`으로 진행 상태를 봅니다.
4. `ingest_id`를 주어(같은 `project_id`로) `ledger_test_results`를 호출합니다. 서버는 파일을 읽어 SHA-256과 보고된 모든 케이스가 대상 마일스톤에 연결돼 있는지 확인한 뒤 실행을 한 번 발행합니다.

티켓은 올린 파일과 함께, 기본으로 첫 호출 24시간 뒤에 만료됩니다. 같은 `run_key`와 파일로 다시 호출하면 새 티켓을 받지만 만료 시각은 그대로입니다. 그 시각부터 파일은 조각을 받지 않고 읽히지도 않습니다(`ARTIFACT_EXPIRED`). 정리되기 전이라도 마찬가지입니다. 거부된 파일은 아무것도 발행하지 않습니다. 실행은 `FAILED_IMPORT`가 되고 답은 문제와 줄 번호를 담은 `TEST_FILE_INVALID`이며 파일 내용은 담지 않습니다. 같은 `run_key`로 새 파일을 올리면 다시 시작합니다. 실행이 쓴 결과는 지우지 않습니다. 결과를 쓰는 도중 서버가 멈췄거나 다음 호출이 파일을 다르게 읽어 결과 일부를 쓴 뒤 포기된 실행은 그 결과를 그대로 두고, 그 `run_key`는 다시 쓸 수 없습니다(`TEST_RUN_KEY_REUSED`). 새 `run_key`로 다시 시작합니다. 올린 채 남은 파일은 `ledger.tests.ingest.abandon-after`(기본 `24h`) 뒤에 포기되고, 읽었거나 거부된 파일의 내용은 `ledger.tests.ingest.retention`(기본 `30d`) 뒤에 지워집니다. 파일 기록, SHA-256, 결과는 남습니다. 받는 도중 서버가 멈춰 기록 없이 남은 조각 파일은 `abandon-after`보다 오래되면 지워집니다. 그 밖의 제한은 `ledger.tests.ingest.budget-bytes`(보관 중인 테스트 파일 전체, 기본 `2GB`, 첨부와 별도)와 `shard-rows`(한 트랜잭션에 쓰는 결과 수, 기본 `10000`)입니다. 첨부 디렉터리가 없는 서버는 파일을 받지 않고 `TEST_INGEST_OFF`로 답합니다.

### 큰 카탈로그 동기화하기

큰 매니페스트도 같은 방식으로 `ledger_test_sync`에 보냅니다.

1. `ledger-cli tests-sync plan manifest.ndjson`은 서버와 같은 방식으로 매니페스트를 검사하고 `size`, `sha256`, `suite`와 함께 테스트 수(`tests`), 테스트케이스 번호 수(`cases`), 번호 없는 테스트 수(`unnumbered`)를 출력합니다.
2. `size`와 `sha256`을 `upload`에 넣어(선택 `milestone`이나 `milestones`, 그리고 `reason`과 함께) `ledger_test_sync`를 호출합니다. 답은 올린 파일을 알려 주며 아직 카탈로그를 바꾸지 않습니다. 답을 `staging.json`으로 비공개로 저장하세요.
3. `ledger-cli tests-sync send manifest.ndjson --staging=staging.json`이 매니페스트를 보내고 `ingestId`를 출력합니다. 끊기면 같은 명령으로 이어 보냅니다.
4. `ingest_id`와 `source_ref`를 주어 `ledger_test_sync`를 호출합니다. 서버는 매니페스트를 읽어 SHA-256을 확인하고, 인라인 `tests`와 똑같은 규칙으로 그 묶음의 테스트와 대상 마일스톤 연결을 동기화합니다.

거부된 매니페스트는 아무것도 바꾸지 않습니다. 파일은 `FAILED`가 되고 답은 문제와 줄 번호를 담은 `TEST_FILE_INVALID`입니다. 결과 파일은 매니페스트로 받지 않습니다(`NOT_MANIFEST`). 내용이 보관되는 동안 4단계를 다시 호출하면 저장된 동기화 결과를 돌려줍니다. 매니페스트 파일도 결과 파일과 같은 제한에 들어가고, 티켓도 같은 방식으로 만료됩니다.

### 17 버전의 테스트케이스 옮기기

`tests-migrate`는 시험 소스에 18 버전의 테스트케이스 번호를 넣습니다. `export`와 `renumber`는 장부 데이터베이스를 쓰므로 서버 호스트에서 실행합니다. `plan`과 `apply`는 소스를 다루며 데이터베이스가 필요 없습니다. 단계 사이의 파일에는 비밀이 없으므로 다른 컴퓨터로 복사해 씁니다.

1. 서버를 18.0.0으로 올린 뒤, 17 버전의 시험 이름이 남아 있는 테스트케이스를 파일로 씁니다.

   ```sh
   java -jar ledger-server-tool.jar tests-migrate export --project=shop --out=cases.json
   ```

2. 소스가 있는 곳에서 계획을 만들고 보고를 읽습니다([17 버전에서 옮기기](test-adapters.ko.md#17-버전에서-옮기기) 참고).

   ```sh
   java -jar ledger-cli.jar tests-migrate plan . --root=. --cases=cases.json --kind='**/src/test/**=UNIT' --out=plan.json
   ```

3. `plan`이 `plan-renumber.json`도 썼으면 서버에서 그 테스트케이스들에 맞는 종류의 번호를 줍니다. 그 파일이 없으면 5단계로 갑니다.

   ```sh
   java -jar ledger-server-tool.jar tests-migrate renumber plan-renumber.json --out=cases-2.json
   ```

4. 새 번호로 계획을 다시 만듭니다.

   ```sh
   java -jar ledger-cli.jar tests-migrate plan . --root=. --cases=cases-2.json --kind='**/src/test/**=UNIT' --out=plan-2.json
   ```

5. 마지막 계획을 적용하고, 소스를 검토한 뒤 커밋합니다.

   ```sh
   java -jar ledger-cli.jar tests-migrate apply plan-2.json --root=.
   ```

- `renumber`는 장부를 바꿉니다. 테스트케이스의 내용과 명세, 그리고 진행 중인 마일스톤의 연결과 시험 범위는 새 번호로 이어집니다. 옛 번호는 사용 중지되고 새 번호를 가리킵니다. 결과는 옛 번호에 남고, 진행 중인 마일스톤에서 테스트케이스는 새 번호로도 통과, 실패, 불안정 상태를 그대로 이어받습니다. 테스트케이스가 다시 재시도 끝에 통과하면 옛 결과도 함께 셉니다. 닫힌 마일스톤은 옛 번호를 그대로 갖습니다. 그 테스트케이스를 되돌려 달라는 검토자의 요청과, 일의 범위에서 빠졌다는 기록도 새 번호로 옮깁니다.
- 테스트케이스 하나라도 거부되거나 결과 파일을 만들 수 없으면 아무 번호도 바뀌지 않습니다.
- 결과 파일을 잃었으면 같은 파일과 새 `--out`으로 `renumber`를 다시 실행합니다. 테스트케이스마다 새 번호는 하나뿐입니다.

## 관리 웹

개요는 선택한 프로젝트의 활성 마일스톤, 주의가 필요한 항목(검증 대기와 차단된 작업 포함), 상태별 건수를 보여 줍니다. **프로젝트**(`/projects`) 화면에서 활성 프로젝트 하나를 대표 프로젝트로 지정하면 **개요**(`/`)와 프로젝트 기준 목록 화면이 해당 프로젝트를 기본값으로 열며, 개요에서는 **전체 프로젝트**(`?project=*`)도 언제든 선택할 수 있습니다. 대표 프로젝트는 `default_project` 테이블의 유일한 행에 저장되며, 지정하지 않았을 때는 이 행이 어떤 프로젝트도 가리키지 않고 프로젝트를 비활성화하면 지정이 해제됩니다. 개요에서 주의 항목의 유형을 고르면 그 아래 목록이 해당 유형만 보여 줍니다. 테스트의 화면(**테스트**, **기록 커버리지**, **목적**)은 서로 탭으로 오가고, **프로젝트** 화면의 각 행에는 **규칙**과, 그 프로젝트의 화면을 여는 대화상자인 **바로가기**가 있습니다.
목록은 화면에 보이는 행의 범위를, 대부분의 목록은 조건에 맞는 총건수도 보여 줍니다. 한 쪽에 보일 행 수는 목록 아래에서 고릅니다. 프로젝트명과 설명은 한 화면에서 함께 수정합니다.
프로젝트에는 속성이 있고, 프로젝트 생성·수정 화면에서 보고 설정합니다. 시스템 속성은 `kind`(`PROJECT_KIND` 코드, 여러 값, 주 구분 하나), `test_cases`(원장이 프로젝트의 테스트 결과를 남길지, 기본 `N`), `test_gate`(케이스가 모두 충족된 테스트 범위가 있어야만 이슈·작업을 완료할 수 있게 할지. 케이스가 없는 일에는 사유가 필요하고, 충족되지 않은 케이스가 있으면 소유자만 사유를 적고 완료할 수 있음. 범위가 없거나 비어 있어도 완료를 막음. 기본 `Y`, `test_cases`가 켜졌을 때만 보임), `test_ci_gate`(CI 테스트 실행을 테스트 게이트에 반영할지, 기본 `N`, `test_cases`가 켜졌을 때만 보임), `coverage_gate`(기록이 테스트케이스로 확인되었거나 면제되었을 때만 이슈·명세·작업을 완료하고 마일스톤을 종료할지, 기본 `N`. 작성자는 케이스에 대한 연결이 없는 일만 면제하고, 그 밖은 소유자가 상세 화면에서 이유를 적고 면제, `test_cases`가 켜졌을 때만 보임), `coverage_line_min`과 `coverage_branch_min`(최소 [코드 커버리지](#코드-커버리지) 비율(%), 기본값 없음, `test_cases`가 켜졌을 때만 보임)이고, 소유자는 **프로젝트 속성** 화면(`/project-attributes`, 프로젝트 화면에서 연결)에서 속성을 더할 수 있습니다. 정의는 지우지 않고 더 쓰지 않으면 `INACTIVE`로 두며, 형식과 코드 그룹은 값을 가진 프로젝트가 없을 때만 바꿀 수 있습니다. 코드의 `atrb01`이 `Y`인 구분을 고르면 테스트 케이스를 켜도록 제안합니다. 공통코드 화면에서는 코드마다 속성 열 `atrb01`~`atrb10`을 그룹이 정한 이름과 함께 보고 고칩니다.
이슈·명세·작업·이력에서 연결된 마일스톤을 확인하고 마일스톤으로 검색할 수 있습니다. 이력은 기록한 때에 대상에 연결돼 있던 마일스톤을 그때의 이름으로 표시합니다. 관찰 사례와 같은 관련 기록의 이력에는 상위 항목의 마일스톤이, 연결 이력에는 양쪽 항목의 마일스톤이, 검증 기록의 이력에는 모든 대상의 마일스톤이 붙습니다. 이력 목록은 최신 항목부터 보여 주며, 시작일을 정하지 않으면 최근 7일을 다룹니다.
**마일스톤** 화면에서 마일스톤을 `ACTIVE`, `CLOSED`, `ARCHIVED` 상태로 전환하고 복원할 수 있으며, 종료·보관 시에도 연결된 관계와 변경 이력은 보존됩니다.
세션 권한의 검색 조건은 여러 권한을 선택할 수 있고, 선택한 권한을 하나라도 가진 세션을 표시합니다.

관리 웹(`ledger-admin-web.jar`)은 소유자를 위한 콘솔이며 기본 주소는 `127.0.0.1:8865`입니다. 설치기가 만든 서비스 계정으로 실행하며 root로는 실행하지 않습니다. 권한과 폼 처리는 서버가 맡고, 화면마다의 자료를 JSON으로 넘기면 브라우저가 React로 그리므로 JavaScript가 필요합니다([지원 브라우저](compatibility.ko.md#지원-플랫폼)).

- **로그인, 셋 중 하나**(`ledger.admin.sign-in`). `passkey`(새 설치의 기본값)이면 소유자는 패스키로 로그인합니다. `token`(개인판: 본인 컴퓨터나 서버의 한 사람)이면 애플리케이션의 로그인 페이지에 관리 토큰 `ledger.admin.token`을 입력합니다. `oidc`이면 OpenID Connect로 로그인하며 소유자는
  **이메일 주소 하나**입니다(`ledger.admin.oidc.owner-email`, `ledger.admin.oidc.issuer`의 공급자가 확인한 주소). 다른 주소나 공급자가 확인하지 않은 주소는 거절합니다.
  셋 중 하나만 제공하며, `oidc`나 `passkey`이면 토큰 입력란이 없고 보낸 토큰은 로그인으로 이어지지 않습니다. 진행 중인 OpenID Connect 로그인은 서버가 아니라 브라우저에 있습니다. 로그인을 시작할 때마다 암호화·인증된 쿠키(관리 웹이 시작할 때 무작위로 만든 키, 수명 5분, 콜백 경로에만 전송)를 하나 두고 콜백이 그것을 읽고 지우므로, 로그인을 몇 개든 동시에 시작할 수 있습니다. 재시작하면 진행 중인 로그인만 끝나며 다시 시작하면 됩니다. 쿠키가 `Secure`이면(기본값) 이름이 `__Secure-`로 시작합니다. 관리 토큰 `ledger.admin.token`은 [관리 API](admin-api.ko.md)의 bearer이기도 합니다. `ledger.admin.sign-in=token`이면 읽고 쓸 수 있고, 아니면 읽기만 합니다. 한 번 로그인하면 소유자의 변경 작업은 세션과 CSRF 보호 아래에서 작업별 패스키 재승인 없이 바로 저장됩니다. 에이전트의 토큰은 거절되므로
  MCP 토큰을 가진 에이전트가 스스로 부여를 줄 수 없습니다. 자격 증명 확인(패스키, 일회용 코드, 토큰)은 기간 안에 한도보다 많이 들어오면 늦춰집니다(`ledger.admin.lockout.*`).
  아무것도 잠그지 않습니다. 틀린 자격 증명으로 누구나 걸 수 있는 잠금은 소유자도 잠그기 때문입니다. 클라이언트별 제한도 없습니다. 공개는 같은 호스트의
  운영자 역방향 프록시를 거치고, 그 프록시가 넘기는 주소는 요청의 기록일 뿐 신원이 아닙니다(프록시에 따라 모든 사용자가 한 주소로 들어옵니다). 그래서 주소별 잠금은 공격자와 함께 소유자를 잠그며,
  한 사람뿐인 개인판에는 구분할 상대가 없습니다. `token-generate`가 만든 토큰(`SecureRandom` 256비트)과 일회용 코드(100비트)는 추측할 수 없으므로 지연이면 충분합니다.
- **패스키 하나: 첫 패스키 또는 교체.** 패스키는 하나만 등록할 수 있습니다. 서버에서 서비스 계정으로 `ledger-server-tool passkey-code`를 실행하면 일회용 코드를 출력합니다(한 번만 보여 주고, 15분간 유효하며, 해시로만 저장합니다).
  로그인 화면의 "패스키 등록"(유효한 패스키가 없을 때만 보입니다)에 그 코드를 입력하면 등록 전용 세션(15분, 패스키 등록 외에는 아무것도 할 수 없음)이 열리고, 거기서 "등록"으로 패스키를 만듭니다.
  유효한 패스키가 있는 동안 `passkey-code`는 코드를 발급하지 않고(코드로 등록할 수 있는 것이 없으므로) 그 사실을 알리며, 관리 웹은 화면과 관계없이 등록을 `PASSKEY_ALREADY_REGISTERED`(409)로 거절합니다.
  서버가 자격 증명을 저장하는 자리에서 확인하므로 두 등록이 동시에 들어와도 유효한 패스키는 하나만 남고, 거절은 어떤 행도(감사 행도) 남기지 않습니다. 패스키 화면은 등록 버튼 대신 안내를 보여 줍니다.
  패스키를 바꾸려면(또는 잃었다면) `passkey-code --remove-existing`을 실행하십시오. 유효한 패스키를 먼저 모두 닫고 코드를 발급하며, 플래그가 없으면 패스키를 건드리지 않습니다.
  마지막 남은 패스키는 패스키 화면에서 닫을 수 없습니다. 패스키 화면에서 패스키를 닫으면 패스키로 로그인한 관리 세션이 모두 끝납니다. 패스키를 닫은 세션이
  그중 하나이면 같은 응답에서 그 세션을 끝내고(서버 세션을 무효화하고 두 세션 쿠키를 만료시킴) 로그인 화면으로 돌아가며, 관리 토큰이나 OpenID Connect로 로그인한 세션은 그대로 유지됩니다. 이미 유효한 패스키가 둘 이상인 설치는 그대로 유지됩니다. 자동으로 닫지 않고 모두 계속 로그인할 수 있으며,
  `--remove-existing`으로 모두 닫기 전까지 새 등록만 거절됩니다. 이 규칙은 `ledger.admin.sign-in`이 무엇이든 같습니다. 코드 발급과 초기화는 모두
  소유자 감사 기록에 남습니다. 패스키는 관리 웹의 호스트 이름(`ledger.admin.passkey.rp-id`)에 묶이고, `localhost`를 빼면 HTTPS가 필요하며, 호스트나 origin이 다르면
  `PASSKEY_HOST_MISMATCH`로 거절합니다.
- **구성.** 인증 절차는 Spring Security의 WebAuthn 지원(`spring-security-webauthn`과 WebAuthn4J, 둘 다 Apache-2.0)이 하고, 패스키는 장부 데이터베이스에 저장합니다(V7: base64url 텍스트,
  BLOB 없음, 자격 증명은 바꾸거나 삭제하지 않고 닫는 것도 별도의 행입니다).
- **브라우저 보안.** Spring Security가 CSRF 토큰, 기본으로 `Secure`인 `SameSite=Strict` 세션 쿠키, `Host` 허용 목록, 콘텐츠 보안 정책을 제공합니다.
- **화면.** 휴대폰, 태블릿, 데스크톱은 각각의 배치를 씁니다. 어느 것인지는 브라우저의 요청 헤더로 정하고 iPad는 화면이 터치 지점 수로 가려내며, 소유자는 메뉴에서 다른 것을 고를 수 있습니다(30일 동안 쿠키에 남습니다). 목록의 행 수는 소유자가 고른 값이고, 고른 적이 없으면 자기 화면을 가진 목록에서 마지막에 창에 들어간 만큼입니다(처음 열면 25행, 시험 실행·시험 케이스의 결과 목록은 최대 10행). 이 숫자와 직접 고른 값인지 여부만 담은 쿠키(`LEDGER_ADMIN_ROWS`, 400일)로 서버에 알리며, 주소에 크기가 있으면 그것이 우선합니다. 공통코드(`/codes`)는 메뉴에 없으며 직접 URL 접근과 CLI(`codes`, `code-set`)로 엽니다. 프로젝트는 메뉴 위(휴대폰과 태블릿은 화면 위)의 전환기 하나로 바꿉니다. 그 옆의 검색은 화면과 기록을 이름이나 번호로 찾으며, `Ctrl+K`로는 어디서나, `/`로는 입력 중이 아닐 때 열립니다. 테마는 밝음, 어둠, 시스템 설정 중에서 고릅니다. 삭제하거나 해지하는 일은 먼저 확인을 받으며, 재인증이 필요한 일은 같은 대화상자에서 함께 받습니다. 화면은 한국어와 영어를 지원합니다. 시각은 UTC로 전송하고 브라우저의 시간대로 표시합니다. 폼은 화면이 보여 준 값이 저장된 값과 아직 같을 때만 저장됩니다. 화면을 연 뒤 다른 사람이 값을 바꾸었으면 `VERSION_CONFLICT` 또는 `CHANGED_SINCE_READ`로 저장을 거절하며, 화면을 새로 열어야 지금 값을 볼 수 있습니다.
- **영속 세션 (`/sessions`).** 관리자는 `/sessions` 화면의 대화상자에서 절대 세션 만료 시간(`15`분~`30`일, 기본 `1`일)을 설정할 수 있습니다. 훔친 쿠키는 이 시간이 지나면 쓸 수 없으므로 최대를 `30`일로 둡니다. 만료 시각은 로그인 시점에 고정되어 토큰 회전 시 연장되지 않으며, 상한을 올려도 기존 세션은 늘어나지 않지만 만료 시간을 낮추면 기존 세션에도 즉시, 되돌릴 수 없게 반영됩니다. 앞당겨진 종료 시각은 각 세션에 저장되므로 나중에 만료 시간을 다시 올려도 끝난 세션은 되살아나지 않습니다. 영속 로그인은 단기 서버 세션(`LEDGER_ADMIN_SESSION`) 및 클라이언트 바인딩과 함께 일회용 회전 토큰(`LEDGER_ADMIN_AUTH`)의 해시만 저장하며, 토큰 재사용이나 클라이언트 불일치가 감지되면 해당 세션 패밀리 전체를 즉시 폐기합니다. 영속 세션은 로그인한 방식에도 묶입니다. `ledger.admin.sign-in`이 같고, 관리 토큰·OpenID Connect 로그인이면 관리 토큰 또는 발급자와 소유자 주소가 로그인할 때와 같을 때만 복원됩니다. 그렇지 않으면 세션이 끝나고 소유자는 다시 로그인합니다. 관리 웹은 시작할 때 설정된 로그인이 더 이상 받지 않는 살아 있는 세션을 모두 바로 끝내므로, 그런 세션은 설정을 바꾼 직후 `/sessions`에서 사라집니다. 이 일은 소유자 감사 기록 한 건(작업 `SIGN_IN_CHANGED`, 행위자 `system`, 끝낸 세션 수)으로 남고, 끝낸 세션이 없는 시작은 아무것도 기록하지 않습니다. 그런 세션을 복원하려 할 때도 같은 방식으로 끝내고 기록합니다. 세션 기록에는 그 자격 증명의 일방향 다이제스트만 저장하며 자격 증명 자체는 저장하지 않습니다. 관리 토큰의 다이제스트는 설치마다 다른 무작위 솔트를 쓰는 느린 키 유도(PBKDF2-HMAC-SHA-256, 600,000회)이므로 데이터베이스 사본으로 토큰을 빠르게 확인할 수 없습니다. 그래도 관리 토큰은 `token-generate`로 만드십시오. 복원한 로그인은 항상 새 서버 세션 ID를 받습니다. 이 결합이 생기기 전에 만든 관리 토큰·OpenID Connect 영속 세션은 업그레이드 때 끝나므로 소유자는 한 번 다시 로그인합니다. 패스키 세션은 그대로 이어집니다. 소유자는 개별 세션을 해지(`POST /sessions/revoke`)하거나 모든 기기에서 즉시 로그아웃(`POST /sessions/revoke-all`)할 수 있으며, 현재 세션을 해지한 경우 응답에서 즉시 서버 세션을 무효화하고 두 쿠키를 만료시킵니다. 만료 시간을 낮춰 설정한 세션 자신이 끝나는 경우에도 같은 응답에서 그 세션을 끝내고 로그인 화면으로 돌아갑니다. 만료되거나 폐기된 세션 기록은 보존 유예 기간(`ledger.admin.sessions.retention`, 기본 `30d`; `ledger.admin.sessions.prune-interval`, 기본 `6h`)이 지난 뒤 주기적으로 정리되며, 활성 세션과 최근 재사용 탐지 이력은 그대로 보존됩니다. 한 번의 정리는 최대 500개씩 나눈 묶음을 하나씩 커밋하므로 묶음마다 행을 잠깐만 붙잡고, 한 묶음이 실패해도 앞선 묶음의 정리는 유지됩니다. 한 번의 정리는 20개 묶음에서 멈추고 남은 기록은 다음 정리가 이어서 처리합니다.
- **세션 권한 (`/grants`).** 목록은 세션마다 프로젝트 수와 가장 이른 만료를 보여 줍니다. 고른 세션은 데스크톱에서는 목록 옆에 놓이고, 태블릿에서는 패널로 열리며, 휴대폰에서는 화면 전체를 씁니다. 고른 세션은 주소의 `session` 매개변수이므로 링크나 새로 고침에도 같은 세션이 보입니다. 검색은 별칭이나 세션 ID의 글자를 찾고, 필터에서 호스트, 프로젝트, 권한, 상태(권한 있음, 권한 없음, 30일 안에 만료)로 좁히며 별칭, 최근 사용, 가장 이른 만료 순으로 정렬하고 한 쪽에 10·15·25·50·100행을 보입니다(모든 목록이 같으며, 고른 값이 없으면 창에 들어가는 만큼 보입니다). 세션은 복사 버튼이 있는 세션 ID, 별칭, 최근 사용, 가장 이른 만료와 프로젝트별·묶음별(조회, 이슈, 명세, 작업, 산출물, 마일스톤, 결정 기록, 검증 기록, 테스트, 작업 규칙, 검증) 권한을 보여 주며, 프로젝트마다 프리셋 이름 또는 **사용자 지정**과 권한 수를 함께 표시합니다. **편집**은 프로젝트 하나의 권한, 만료, 메모를 엽니다. 제공 프리셋(**조회**, **작성**, **검수**)이나 저장한 프리셋에서 시작해 권한을 하나씩 바꾸며(각 권한이 허용하는 일과 프리셋의 구성은 [권한 표](mcp.ko.md#프로젝트-권한) 참고), 만료나 메모만 바꿔도 저장됩니다. 편집 창을 연 뒤 그 프로젝트에 대한 세션 권한이 바뀌었으면 저장을 거절하며, **최신 내용 불러오기**로 지금 상태를 다시 엽니다. **프로젝트 추가**는 프로젝트 권한을 부여합니다(별칭이 있는 세션은 별칭을 비워 두면 그대로 두고, 새 세션에는 별칭이 필요합니다. 세션에 이미 권한이 있는 프로젝트는 거절하므로 **편집**에서 바꿉니다). **프리셋 관리**에서는 재사용 가능한 세션 권한 프리셋(`grant_preset`, 기본 만료 일수 선택, 낙관적 버전 잠금)을 생성·수정·삭제할 수 있으며, 프리셋은 복사 적용 방식으로 동작하므로 수정·삭제해도 기존 세션 권한은 바뀌지 않고 `/oauth/authorize/consent` 화면 및 **현재 선택을 프리셋으로 저장**에서도 바로 사용할 수 있습니다. **모든 권한 해제**와 **세션 삭제**는 접힌 **위험 작업** 안에 있고 대화상자에서 한 번 더 묻습니다. 삭제는 세션 이름을 정확히 입력해야만 실행됩니다(서버도 확인합니다). 변경할 때마다 같은 필터·쪽·세션으로 돌아옵니다. 새 세션에 부여할 때 호스트(`codex`, `claude`, `gemini` 또는 직접 입력)와 세션 ID는 따로 입력합니다(`<vendor>:<session-id>`를 붙여넣으면 나뉩니다). PC의 호스트 키는 `host-key-register`로 등록하며 세션별 토큰은 발급하지 않습니다. 이전 버전의 링크와 쪽 주소도 목록을 엽니다. 그 안의 쪽 위치는 첫 쪽부터 다시 시작합니다.
- **OAuth 클라이언트 (`/oauth`).** 이 화면은 메뉴에 늘 있으며 클라이언트, 연결, 서명 키, 설정, CI 자격 증명, 감사, 상태의 7개 탭으로 OAuth와 CI 자격 증명을 관리합니다. 관리 웹의 OAuth 화면이 켜져 있는지(`ledger.admin.oauth.enabled`)와 보호 대상 MCP 리소스(`ledger.admin.oauth.mcp-resource-url`)를 보여 줍니다. MCP 서버의 OAuth가 켜져 있는지는 관리 웹에서 확인할 수 없습니다. MCP 서버는 별도 프로세스이고 이 화면은 그곳에 요청을 보내지 않기 때문입니다. 대신 확인 명령(MCP 서버의 `/.well-known/oauth-authorization-server`를 `curl`로 조회)을 보여 줍니다. OAuth가 꺼져 있으면 켜는 절차를 보여 주며 클라이언트는 미리 등록할 수 있고, OAuth를 켜면 연결됩니다. 인가·동의 화면(`/oauth/authorize`와 그 뒤 화면)은 꺼져 있는 동안 `404`로 답합니다. **클라이언트 등록**은 대화상자를 엽니다. 이름, 한 줄에 하나씩 적는 리다이렉트 URI(거부된 줄은 줄 번호로 알려 줍니다), 토큰 엔드포인트 인증 방식을 입력합니다. 등록하면 클라이언트 ID와 (기밀 클라이언트의) 비밀값을 한 번만 보여 주며, **비밀값을 안전한 곳에 저장했습니다**를 체크해야 그 패널을 닫을 수 있습니다. 클라이언트와 연결(토큰 계열)은 검색·필터, 미사용 동적 클라이언트 정리, 단건·일괄 해지를 지원하는 쪽 나눔 목록이며, 모든 활성 연결 일괄 해지에는 사유와 현재 로그인 방식의 재인증이 필요합니다. 클라이언트의 **해지…**는 함께 끊기는 활성 연결 수를 알려 주고 클라이언트 이름을 정확히 입력해야 실행되며, 연결의 **해지…**는 한 번 묻습니다. 설정 탭은 토큰 수명 정책과 함께 `oauth_setting`(`ON`, `PAUSED`, `OFF`, DCR 상한, 보존 기간)을 설정 상한 범위 안에서 좁혀 관리합니다. 서명 키 탭은 JWKS 미리보기, 이름 확인을 거친 비서명 키 사용 중지, 그리고 `oauth_key_request` 회전 요청 등록을 제공합니다(관리 웹은 개인 키를 생성하거나 읽지 않으며 MCP 서버가 다음 시작 시 키를 교체합니다). CI 자격 증명 탭은 모든 프로젝트의 업로드 토큰 폐기와 OIDC 신뢰 정책 정지·재개를 다루며, `/projects/{id}/ci`에서 프로젝트별 업로드 토큰 발급과 재인증을 거친 벤더 중립 OIDC 신뢰 정책 설정을 수행합니다. CI 작업이 OIDC 신원으로 받는 토큰의 수명은 15분이며, 작업이 1분에서 1시간 사이로 요청하면 그 시간입니다. 업로드 토큰의 수명은 30일이며 1일에서 90일 사이로 정할 수 있습니다. 작업에서 새어 나간 토큰은 끝날 때까지 쓰이므로 둘 다 최대를 둡니다. 신뢰 정책이 받아들이는 조건이나 허용 범위를 바꾸면 그 정책이 발급한 자격 증명을 폐기하며, 이름만 바꾸면 그대로 둡니다. 폐기한 정책은 다시 활성화할 수 없으므로 새로 만듭니다. 재인증 한 번(5분간 유효)은 이 화면이든 작업 규칙 화면이든 관리 웹의 민감 작업 하나에만 쓰입니다. 그 작업이 뒤의 검사에서 거부되어도 재인증은 소모되지만, 입력이나 기록의 버전 때문에 거부된 요청은 소모하지 않습니다. 다음 민감 작업에는 다시 인증해야 합니다(아니면 `REAUTH_REQUIRED`, 403).
- **마일스톤 (`/milestones`, `/milestones/workspace`).** 목록은 프로젝트의 마일스톤을 상태별로, 프로젝트 순서상 최신부터 보여 줍니다(다른 화면의 마일스톤 선택 상자는 이름순). 행마다 종료할 수 있는지, 비어 있는지와 진행을 표시합니다. 막대는 연결된 이슈·작업·명세만 그리며 세 가지로 나눕니다. **검증 완료**는 검수자가 승인한 것, **검수 대기**는 작성자가 완료로 보고하고(이슈 `RESOLVED`, 명세·작업 `COMPLETED`) 검수를 기다리는 것, **미완료**는 아직 끝나지 않은 것입니다. 이슈 아님·병합·취소로 닫은 것은 막대에 넣지 않고 따로 적습니다. 프로젝트의 테스트 게이트가 켜져 있으면 그 아래에 테스트를 두 가지로 적습니다. **항목의 테스트**는 마일스톤의 이슈와 작업이 완료 조건으로 건 케이스이고, **전체 테스트**는 마일스톤에 연결된 모든 케이스입니다. 행의 메뉴에서 그 마일스톤을 편집·종료·보관·활성화합니다. 행을 체크하면(이어 **선택** 메뉴로 종료할 수 있는 것이나 빈 것을 모두 고를 수 있습니다) 한 번에 바꾸며, 모두 바뀌거나 아무것도 바뀌지 않습니다. 마일스톤은 연결된 항목이 모두 끝나고 테스트 케이스가 모두 충족되며 커버리지 막기가 켜져 있으면 기록이 모두 확인되었거나, 연결된 항목이 없을 때만 종료·보관할 수 있습니다. 테스트 게이트가 켜져 있으면 연결된 항목이 없어도 충족되지 않은 테스트 케이스가 있으면 거절합니다. 마일스톤에서 충족되지 않은 테스트 케이스라도, 프로젝트 순서상 뒤에 있고 종료하거나 보관한 마일스톤에서 충족되었으면 그 뒤의 릴리스가 통과한 것이므로 종료를 막지 않습니다. 아직 진행 중인 뒤 마일스톤의 통과는 세지 않으며, 이슈·작업의 완료 조건과 기록 커버리지는 이 규칙을 쓰지 않습니다. **테스트** 탭은 그 마일스톤 자체에서의 케이스 상태를 계속 보여 줍니다. 남은 일이 있으면 거절하고 이를 건너뛰는 방법은 없습니다. 목록, 마일스톤 화면, 일괄 창, `ledger_projects`와 `ledger_stats`는 같은 판정과 확인되지 않은 기록 수를 보여 주고, 거절 답은 그런 기록마다 이유를 알리며 커버리지 화면으로 링크합니다. 연결된 항목이 없는 마일스톤을 종료·보관하기 전에는 확인을 받습니다. 검증 없이 닫힌 연결 항목(이슈 아님이나 병합으로 닫은 이슈, 취소한 명세·작업)이 있을 때도 확인을 받습니다. 마일스톤 화면은 같은 진행 표시와 종류별 표, 종류별 탭을 보여 줍니다. 탭은 검증 전인 것부터 보여 주고 검색할 수 있으며, 새 기록을 만들거나 기존 기록을 번호나 제목으로 찾아 연결합니다. 테스트 케이스를 관리하는 프로젝트에서는 **테스트** 탭에서 케이스와 이 마일스톤에서의 상태를 보고, 활성 케이스를 모두 연결하거나 다른 마일스톤의 케이스를 가져옵니다. 이 마일스톤이나 그 안의 일에서 충족되기 전에 빠진 케이스는 **충족 전에 빠짐**에 누가 언제 왜 뺐는지와 함께 나오고, 이슈와 작업 화면에는 그 일에서 빠진 케이스가 나옵니다. 다시 들어온 케이스는 목록에서 사라집니다. **실행** 탭은 이 마일스톤의 테스트 실행을 보여 줍니다. 저장한 뒤에는 보던 탭과 행으로 돌아옵니다. 화면을 연 뒤에 다른 사람이 마일스톤을 바꾸었으면 수정이나 상태 변경을 거절하며, 여러 개를 골랐으면 모두 거절합니다. 화면이 그 사실을 알리고 수정 중이던 입력은 남겨 두므로, 현재 상태를 보고 다시 결정합니다. 개요 화면은 활성 마일스톤을 최대 6개(차단된 것부터) 보여 주고 목록으로 연결합니다. 에이전트는 `ledger_batch`의 `op=milestone`으로 마일스톤과 연결을 관리하고, `op=save`(및 `ledger_issue_save`, `ledger_spec_save`, `ledger_task_save`) 생성 시 `ACTIVE` 마일스톤을 이름(`milestone`)이나 `milestone_id`로 지정할 수 있습니다. 프로젝트 안의 마일스톤 순서는 에이전트가 `op=milestone`(`move_before_id`, `move_after_id`, `move_to`)으로 바꾸며 관리 웹에서는 바꾸지 않습니다. `ledger_get`에 `include_details=true`를 지정하면 이슈·명세·작업은 `milestones`(각각 `milestone_id`와 `name`)를 반환합니다.
- **상세 화면.** 이슈, 명세, 작업, 결정 기록, 테스트 케이스, 검증 기록의 화면은 내용을 먼저 보여 주고, 산출물·연결·변경처럼 딸린 것은 탭에, 검증·테스트·마일스톤·정보는 버튼을 눌러 여는 팝업에 둡니다. 열어 둔 탭은 주소에 남으므로 링크로 전달할 수 있습니다. 이슈·작업의 테스트 팝업에 있는 **다른 마일스톤으로 옮기기**는 테스트 범위 전체를 그 기록의 다른 활성 마일스톤으로 옮기며, 거기에 없는 케이스는 빠진 케이스로 남습니다. 상태나 마일스톤처럼 기록을 바꾸는 일은 대화상자에서 합니다. 화면 이동, 필터, 양식 저장은 문서를 새로 불러오지 않으며, 서버를 기다리는 동안 상단에 로딩바가 보입니다. 목록에 없는 프로젝트를 지정해(`?project=`) 화면을 열면 어느 화면이든 같은 찾을 수 없음 페이지로 답합니다. 다만 세션 권한 목록의 `project`는 목록을 좁히는 조건이라 프로젝트 이름의 일부도 되며, 맞는 것이 없으면 빈 목록을 보입니다.
- **상태 변경(이슈·명세·작업 상세 화면).** 로그인한 소유자는 항목이 옮겨 갈 수 있는 상태 중 하나를 고르고 사유(필수, 10~1000자)를 입력합니다. `ledger_review`와 같은 상태 규칙과 같은 트랜잭션을 거치므로 규칙이 거부하는 변경(오래된 버전, 산출물 없음, 상태 그래프가 잇지 않는 검증)은 이유와 함께 표시되고 아무것도 바꾸지 않습니다. 관리 화면은 독립 세션 규칙의 유일한 예외입니다. 소유자는 작업에 참여한 세션이 아니고, 권한 부여가 필요 없으며, 첨부도 필요 없고(관리 화면에는 업로드가 없습니다) `VERIFIED`를 기록할 수 있습니다. MCP의 에이전트 세션은 규칙을 그대로 지키며 관리 웹의 다른 경로에는 이 예외가 없습니다. 검수 판정을 받은 항목에는 "재개방" 선택이 이슈는 `OPEN`, 명세·작업은 `ACTIVE`로 나오며, 재개방하면 작업자가 다시 쓰고 보고할 수 있습니다. 이력 행은 작성자 `user:owner`의 검수 결정(`login` `ledger_reviewer`)이며 사유와, 근거 주소로 `admin-console:` 뒤에 로그인한 신원을 붙인 값(예: `admin-console:passkey:owner`)이 남습니다. `MERGED`는 제공하지 않습니다(병합에는 대상 이슈가 필요하므로 `ledger_review`를 사용하세요). 요청에는 다른 양식처럼 로그인한 소유자와 CSRF 토큰이 필요합니다.
- **결정 기록 (`/adrs`, `/adrs/{id}`).** **기록** 아래의 **결정 기록(ADR)** 메뉴는 프로젝트의 아키텍처 결정 기록을 번호 내림차순으로 보여 줍니다. 기본으로 유효한 기록과 제안된 기록(`PROPOSED`와 `ACCEPTED`)을 보여 주며, 상태 필터로 전체 또는 상태 하나를 고르고, 검색은 번호나 제목과 일치합니다. 대체된 기록은 흐리게 표시되고 대체한 기록으로 연결됩니다. 상세 화면은 배경·결정·대안·결과를 일반 텍스트로 보여 주고, 대체된 기록이면 링크가 있는 경고를, 대체 체인(앞뒤 두 건씩, 나머지는 요청 시 펼침), 연결된 이슈·명세·작업·마일스톤, 최근 이력을 보여 줍니다. 화면은 읽기 전용이며, 기록 작성과 대체는 에이전트가 `ledger_adr_save`로 합니다. 소유자가 쓰는 것은 결정 하나뿐입니다. 다른 기록의 상태 변경과 같은 대화상자에서 사유와 함께 제안된 기록을 승인·반려하거나 승인된 기록을 폐기합니다.
- **독립 검수 (`/reviews`, `/reviews/guidelines`).** **검증** 다음 메뉴입니다. 검수를 기다리는 항목(완료를 보고했고 아직 판정하지
  않은 것)과 검수자가 반려한 항목을 각각 개수와 함께 보여 주며, 프로젝트로 거릅니다. 반려된 항목은 누가 왜 반려했는지 보여 주고, 다시
  보고하거나 승인되면 목록에서 빠집니다. **검수 지침**에는 한 프로젝트에서 `read`와 `verify` 권한을 가진 세션이 읽으라고 안내받는 지침을 둡니다([검수 지침](mcp.ko.md#검수-지침)
  참조). 직접 쓰거나 UTF-8 파일의 글을 칸에 가져와 저장합니다(UTF-8이 아니거나 200,000자를 넘는 파일은 아무것도 바꾸지 않고 그 사실을
  알립니다). 저장할 때마다 새 판이 되어 소유자 감사 기록에 남고, 빈 칸을 저장하면 지침을 거둡니다.
- **첨부 (`/attachments`).** 현재 설정(새 업로드의 저장 위치와 복사 버튼, 파일 목록 크기 한도)와 두 영역을 보여 줍니다. **저장 위치**에서는 준비된 다른 위치(`ledger.attachments.allowed-directories`의 디렉터리나 이 화면에서 만든 위치)로 바꾸거나 첨부 디렉터리 아래에 새 위치를 만듭니다([첨부 저장 경로 선택](installation.ko.md#첨부-저장-경로-선택) 참조). 이미 저장된 첨부는 원래 위치에 남습니다. **업로드 한도**에서는 파일 목록 크기 한도를 16–10240 KiB 범위로 정합니다. 거부된 값은 입력란에 남고 잘못된 값으로 이유와 함께 표시됩니다. 이 화면은 저장된 파일을 점검·이동·삭제하지 않습니다. 그 작업은 서버에서 `ledger-server-tool attachments-check`(`--purge-orphans`)로 합니다. `ledger.attachments.directory`가 설정되지 않았으면 경고 하나만 보여 줍니다.
- **산출물 (`/deliverables`, `/deliverables/{id}`).** 모든 프로젝트(또는 한 프로젝트와 그 마일스톤)의 산출물을 최신순으로 보여 주는 읽기 전용 목록입니다. 대상 종류, 산출물 종류, 점검 결과(점검 없음 포함), 증빙 첨부 여부, 정확한 대상 ID, 기간으로 거릅니다. 행의 프로젝트는 그 이슈·명세·작업이 지금 속한 프로젝트입니다. 첨부가 있는 행의 메뉴에서 내려받거나 상세를 열며, 목록 자체는 첨부 파일을 읽지 않습니다. 기록의 화면은 산출물을 보여 주고 파일마다 **바로보기**와 **다운로드**가 있습니다. **바로보기**는 Markdown을 렌더링하고, 읽을 수 있는 텍스트는 적힌 그대로, 이미지는 그림으로 보여 주는 화면을 엽니다. 산출물 하나의 화면은 대상, 산출물, 첨부 파일을 보여 주고, 뒤로 가는 링크는 열었던 필터 목록으로 돌아갑니다.
- **검증 (`/verifications`, `/verifications/{id}`).** **테스트**(`/tests`) 옆의 별도 메뉴입니다. 모든 프로젝트(또는 한 프로젝트)의 검증 기록을 최신 순으로 보여 주고, 생략 사유를 적고 점검 없이 완료한 항목도 같은 표에 넣습니다. 그런 행을 고르면 생략 사유가 보입니다. 기간을 전체로 바꾸지 않으면 최근 30일만 보여 줍니다. "대상별 최신만"을 켜면 대상마다 완료 판정에 쓰이는 기록, 곧 철회된 통과를 뺀 최신 기록만 남깁니다. 결과(통과, 실패, 생략, 철회), 대상 종류, 정확한 대상 ID, 기록자로 거를 수 있고, 결과는 건수가 붙은 탭으로 나뉩니다. 기록 하나의 화면은 대상과 현재 상태, 방법 요약, 번호 매긴 점검 항목(실패 항목 표시), 수행 환경, 증빙 파일, 같은 대상의 검증 이력을 보여 줍니다. 기록은 수정되지 않습니다. 소유자는 잘못 쓴 기록을 철회할 수 있습니다(확인 뒤 사유 필수). 철회된 기록은 계속 볼 수 있지만 완료 판단에 쓰이지 않습니다. 이슈·명세·작업 상세 화면은 최신 기록, 그 앞의 기록 최대 3건, 생략 사유가 있는 완료를 보여 줍니다. 프로젝트가 검증 기록을 요구할 때(**프로젝트** 화면의 토글, 기본값 켬) 통과한 최신 기록이 없는 항목에서 소유자가 `RESOLVED`나 `COMPLETED`를 고르면, 상태 변경 대화상자가 저장 전에 알리고 별도의 생략 사유 입력란을 보여 줍니다. 이때 버튼은 "검증 생략으로 완료"로 바뀝니다. 서버가 거부하면 그 대화상자에 표시됩니다. 규칙은 에이전트와 같습니다.
- **기록 커버리지(`/coverage`)와 목적(`/purposes`).** 테스트 화면에서 **테스트** 옆의 탭입니다(**테스트**는 메뉴의 **품질** 아래에 있습니다). 커버리지 화면은 프로젝트와 마일스톤을 고르면 이슈, 명세, 작업이 테스트케이스로 얼마나 확인되었는지를, 마일스톤을 고르지 않으면 결정 기록, 작업 규칙, 목적, 발생 사례를 보여 줍니다. 모든 수는 그 수를 이루는 목록으로 가는 링크이며 목록의 건수가 수와 같습니다. 종류별 상태 수, 뺀 기록, 검수자가 그 뒤에 작업을 반려해 뺀 결과, 그리고 행마다 세는 케이스와 세지 않는 케이스, 케이스가 없는 항목, 바뀐 항목을 가리키는 연결, 본문에서 빠진 항목입니다. 회귀 케이스가 없는 이슈는 따로 링크가 있습니다. 마일스톤 화면은 같은 수를 릴리스 점검 항목에 보여 줍니다. 테스트케이스 화면은 그 케이스가 확인하는 기록 전부를 보여 주고, 다른 기록을 거쳐서만 확인하는 기록은 따로 보여 줍니다. 테스트케이스 목록은 어느 기록에도 연결되지 않은 케이스와 시험이 없는 케이스로 거를 수 있습니다. 명세·작업 화면의 테스트 부분은 본문의 항목과 각 항목에 연결된 케이스, 항목이 바뀐 연결(다시 확인), 본문에서 빠진 항목을 보여 줍니다. 산출물 화면은 그 커밋에서 낸 시험 실행을, 검증 기록 화면은 기록할 때 대상이 가졌던 결과를 보여 줍니다. 목적 화면은 제품의 목적을 상태별로 보여 주며, 소유자는 제안을 사유와 함께 확인·거절·은퇴시키고, 결정마다 소유자 감사와 이력에 남습니다. 케이스 화면과 커버리지 화면의 케이스 목록은 케이스마다 가장 최근에 게시된 결과를 커밋·시각과 함께 보여 주고, 그 부분의 항목 표는 항목마다 상태를 보여 주며, 충족·미충족 배지는 그 케이스 목록으로 갑니다.
- **테스트 케이스 태그.** 테스트 케이스 목록(`/tests`)의 **태그 관리**는 프로젝트의 태그를 코드 순서로 보여 주는 대화상자를 엽니다. 목록은 태그로도 거를 수 있습니다. 소유자는 코드와 이름을 주어 태그를 추가하고, 이름을 바꾸고, 사용을 중지하고, 다시 사용합니다. 코드는 바뀌지 않으며 태그는 삭제하지 않습니다. 테스트 케이스 화면은 사용 중인 태그를 체크 상자로 보여 주고 이름이나 코드로 찾게 합니다. 사용을 중지한 태그는 이미 붙어 있는 테스트 케이스에서만 보입니다. 에이전트는 `ledger_batch`의 `op=test_tag`로 같은 일을 합니다.
- **업데이트 (`/updates`).** 소유자가 검증된 릴리스의 설치를 요청하면 호스트가 서비스 재시작과 DB 마이그레이션을 처리합니다. [PostgreSQL 스키마 자동 업데이트](installation.ko.md#postgresql-스키마-자동-업데이트)를 참고하세요.
- **작업 규칙 (`/projects/{id}/rules`, `/rule-sets`, `/rule-sets/{code}`).** **규칙**, **게시**, **개정**, **제안** 탭(프로젝트 화면은 **확인 현황**, **위반** 탭도)에서 프로젝트·공유·전체 프로젝트(`all-projects`) 작업 규칙 세트를 관리합니다. 규칙을 쓰거나 고치거나 폐기할 때 **저장하고 적용**(폐기는 **바로 폐기**)을 누르면 바로 적용되고, 제안은 **승인하고 적용**을 누르면 바로 적용됩니다. 둘 다 다른 초안은 건드리지 않습니다. 제안에는 적용될 프로젝트, 지금 규칙, 바뀔 내용이 함께 보이며, 승인 사유는 고치지 않으면 제안의 사유가 그대로 쓰입니다. 여러 규칙을 함께 적용하려면 **초안에 모으기**로 모아 게시합니다. 전체 프로젝트 세트는 처음부터 있습니다(`COMMON`, 그 코드를 이미 쓰는 서버에서는 `ALL_PROJECTS`). `draft_rev` 낙관적 잠금으로 게시 전 diff를 미리 보고, 확인을 거쳐 미게시 초안을 되돌리며, 위임 게시 기록과 소유자 전용 재정의 배지를 확인합니다. 화면을 연 뒤 초안이 바뀌었거나 게시되었으면 초안의 저장·버리기·되돌리기·게시와 제안 수락을 `VERSION_CONFLICT`로 거절하고, 규칙에 게시 대기 초안이 있는 동안에는 그 규칙의 제안 수락을 `DRAFT_EXISTS`로 거절합니다. 거절된 요청은 아무것도 바꾸지 않습니다. 전체 프로젝트 세트에 규칙을 적용하거나 초안을 게시할 때, 게시된 규칙이 있는 세트의 `all-projects`를 바꿀 때는 현재 로그인 방식(`passkey`, `token`, `oidc`)에 맞는 1회용 5분 재인증이 필요합니다(미인증 시 `REAUTH_REQUIRED`). **프로젝트** 화면의 `rules_enforce`(`NONE`, `ACK`, `CHECK`)는 저장 전 안내를 표시하며 `verification_required`가 켜져 있지 않으면 `CHECK`를 비활성화합니다. `CHECK` 모드에서 필수 점검이 빠진 일은 소유자가 사유를 적어야 완료되고, 사유는 완료와 함께 남으며 `RULE_GATE_OVERRIDE`로 감사에 기록됩니다. 마일스톤 작업 공간은 `BEFORE_RELEASE` 규칙을 비차단 체크리스트로 보여 줍니다. **세션 권한**과 OAuth 동의 화면에서 `rule_publish`·`rule_propose`를 선택하면 민감 권한 경고를 표시하며, 제품의 어느 프리셋에도 두 권한은 들어 있지 않습니다. `rule_publish`는 전담 검토 세션에 단독으로 부여하고 세션 단위 `SAME_SESSION` 자기 승인 한계(같은 사람의 서로 다른 두 세션은 차단하지 않으며, 소유자 작성·수정 초안은 위임 세션이 게시 가능하고, 회수 후에도 기게시 개정은 유지됨)를 고려해 운영합니다.
