# 에이전트 연동 가이드

[English](client-hooks.md) · [가이드 목차](guide.ko.md)

## MCP 클라이언트 설정

호스트의 MCP 설정에서 인스턴스의 `/mcp` 주소를 Streamable HTTP 서버로 등록합니다. 같은 호스트에서는 기본 주소가 `http://127.0.0.1:8765/mcp`입니다. 인스턴스의 `ledger.mcp.token`을 Bearer 인증 정보로 사용합니다. 원격 인스턴스에는 운영자가 설정한 HTTPS 주소를 사용합니다. 훅을 실행할 수 없는 클라이언트는 OAuth로 연결합니다. [원격 MCP 클라이언트](remote-mcp-clients.ko.md)를 참고하세요.

### 상주 프로그램을 거쳐 연결

훅을 설치한 PC의 에이전트는 훅의 상주 프로그램을 거쳐 서버에 연결할 수도 있습니다. 그러면 에이전트 설정에는 명령만 두고 비밀 값을 넣지 않으며, 서버 토큰은 한곳에만 저장합니다. 먼저 훅을 설치하고(아래 참조) 서버의 MCP 주소로 `connect`를 한 번 실행합니다. 토큰은 표준 입력을 끝까지 읽어 받으므로 파일이나 파이프로 주고, 인자로는 주지 않습니다.

```text
java -jar <plugin>/lib/ledger-client-hook.jar connect https://ledger.example.com/mcp < token.txt
```

PowerShell에는 `<`가 없으므로 `Get-Content token.txt | java -jar <plugin>\lib\ledger-client-hook.jar connect https://ledger.example.com/mcp`를 씁니다. 실행한 뒤 파일을 지웁니다. `connect`는 에이전트가 MCP 서버로 실행할 명령을 출력합니다.

```text
command: java -jar "<home>/.veridger/agent/ledger-client-hook.jar" mcp
```

| 에이전트 | 설정 |
|---|---|
| Claude Code | `claude mcp add ledger -- java -jar "<home>/.veridger/agent/ledger-client-hook.jar" mcp` |
| Codex | `~/.codex/config.toml`의 `[mcp_servers.ledger]`에 `command = "java"`와 `args = ["-jar", "<home>/.veridger/agent/ledger-client-hook.jar", "mcp"]`를 적습니다. TOML의 큰따옴표 문자열에는 Windows 경로를 `/`로 적습니다. |
| Antigravity | 호스트의 MCP 설정 파일에 `"command": "java"`와 같은 `"args"`로 서버를 적습니다. |

그런 다음 에이전트를 새로 시작합니다. 에이전트 설정에 이미 이 서버가 있으면 이름은 그대로 두고 주소 자리에 명령을 넣습니다. PC의 호스트 키가 그 이름에 속하기 때문입니다.

에이전트는 명령을 실행하고 표준 입출력으로 주고받습니다(MCP의 stdio 전송). 명령은 메시지마다 내 계정의 상주 프로그램에 넘기고, 실행 중인 프로그램이 없으면 띄웁니다. 먼저 연결한 다음 주소 파일이 가리키는 프로세스가 아직 실행 중인지 다시 확인하고 나서야 보내므로, 그 포트를 차지한 다른 프로그램은 요청도 비밀 값도 받지 못합니다.

- 서버 주소는 `https`여야 하며, `http`는 같은 PC의 서버에만 쓸 수 있습니다. 사용자 이름, 쿼리, 프래그먼트가 있는 주소는 거부합니다.
- 서버의 토큰이나 주소가 바뀌면 `connect`를 다시 실행합니다. 바로 적용되며 에이전트 설정은 그대로 둡니다.
- 명령은 `~/.veridger/agent/`에 있는 클라이언트와 상주 프로그램의 복사본을 실행하므로, 실행 중인 에이전트가 플러그인 폴더의 jar를 잠그지 않습니다. 설치기와 로그인 때의 시작이 복사본을 설치된 릴리스로 맞춥니다. 에이전트가 실행 중인 복사본은 다음 시작까지 그대로 두며, 더 새 상주 프로그램과도 함께 동작합니다.
- 서버가 다시 시작하는 등으로 에이전트의 세션을 잊으면 명령이 스스로 세션을 다시 시작합니다. 연결은 PC를 다시 시작하거나 갱신해도 유지됩니다.
- 서버의 인증서가 사설 인증서이거나 PC가 프록시를 거쳐 서버에 연결한다면, 이를 정하는 Java의 시스템 속성을 프로그램에 줘야 합니다. 이 연결은 프로그램이 스스로 하기 때문입니다. 계정의 환경 변수 `JAVA_TOOL_OPTIONS`에 넣습니다. 예를 들어 Windows가 신뢰하는 인증서를 쓰려면 `-Djavax.net.ssl.trustStore=NONE -Djavax.net.ssl.trustStoreType=Windows-ROOT`, 파일을 쓰려면 `-Djavax.net.ssl.trustStore=<absolute path>`입니다. 그런 다음 다시 로그인하고 `java -jar ledger-client-hook.jar stop`과 `start`를 실행합니다. 로그인 때 시작하는 프로그램은 이 변수를 Linux에서는 `~/.config/environment.d/`에서, macOS에서는 `launchctl setenv`에서 받습니다. 계정의 모든 Java 프로그램이 이 변수를 쓰고 Java가 그 값을 `resident.log`에 적으므로 비밀번호는 넣지 않습니다.
- 훅에 `LEDGER_HOOK_KEY_DIR`을 설정했다면 `connect`를 실행할 때와 에이전트의 MCP 서버 설정(`env`)에도 같은 값을 설정합니다. 키 폴더마다 프로그램과 연결이 따로 있습니다.
- 프로그램은 연결 하나에만 속하는 머리글, 쿠키, `Authorization` 머리글을 빼고는 요청과 답을 그대로 전달하고, PC의 파일을 다루는 자체 도구 두 개를 더합니다(아래 참조). 요청은 훅 호출처럼 약 32 MiB까지 받고, 더 큰 요청에는 오류로 답합니다. 호출에는 지금처럼 훅이 서명하고, 세션이 무엇을 할 수 있는지도 지금처럼 세션의 권한이 정합니다. 서버의 답이 없으면 에이전트는 다음 낱말로 시작하는 오류를 받습니다.

| 오류 | 의미와 다음 조치 |
|---|---|
| `SERVER_UNREACHABLE` | 아무것도 보내지 않았습니다. 서버가 실행 중이고 PC에서 닿는지 확인한 뒤 호출을 다시 보냅니다. |
| `SERVER_ANSWER_LOST` | 호출을 보냈지만 답이 오지 않았습니다. 같은 `operationKey`로 같은 호출을 다시 보냅니다. 이미 처리된 쓰기는 두 번 처리되지 않습니다. |
| `SERVER_TOKEN_REFUSED` | 서버가 저장된 토큰을 거절합니다. 현재 토큰으로 `connect`를 실행합니다. |
| `NOT_CONNECTED` | 이 PC나 이 키 폴더에 저장된 서버가 없습니다. `connect`를 실행합니다. |
| `RESIDENT_PROGRAM_UNAVAILABLE` | 상주 프로그램을 띄우지 못했거나 호출하는 동안 프로그램이 끝났습니다. 까닭은 메시지에 있습니다. 같은 `operationKey`로 같은 호출을 다시 보냅니다. |

#### 한 번의 호출로 파일 올리기와 받기

상주 프로그램을 거쳐 연결한 에이전트에는 도구가 두 개 더 있습니다. 이 도구는 상주 프로그램이 처리합니다. PC의 파일을 읽고 쓰는 일과 서버와 주고받는 일을 프로그램이 대신하므로, 에이전트는 `ledger-cli`도, `artifact_begin`, `artifact_finish`, `artifact_status`, `artifact_read` 단계도 쓰지 않아도 됩니다.

| 파일 도구 | 인자 | 답 |
|---|---|---|
| `artifact_upload` | `operationKey`, 절대 경로 목록 `files`, 선택 인자 `purpose` = `evidence` | 봉인된 첨부의 `attachmentId`와 파일마다 이름, 크기, SHA-256 |
| `artifact_download` | `attachmentId`, 이미 있는 폴더의 절대 경로 `folder` | 파일마다 경로, 크기, SHA-256 |

- 다른 호출처럼 훅이 이 호출에 서명합니다. 프로그램은 그 서명을 확인하고 서버로 가는 호출에 같은 세션으로 서명합니다. 그래서 세션의 권한이 허용 여부를 정하고, 서버의 거절은 그대로 에이전트에 전달됩니다. 이 호출들의 서명은 에이전트의 호출이 왔을 때 훅의 서명이 지난 시간만큼 지난 것으로 만들어지므로 서버의 시간 창(`ledger.attestation.window`)이 똑같이 적용됩니다. 전송에 걸린 시간은 세지 않습니다.
- 호출이 실패하거나 답이 없으면 같은 호출을 다시 합니다. `operationKey`와 파일이 같은 업로드는 서버가 가진 위치부터 이어지고, 그사이 바뀐 파일은 `ARTIFACT_OPERATION_CONFLICT`로 거절됩니다. 다운로드는 폴더에 이미 받은 파일을 건너뜁니다.
- 업로드가 봉인된 뒤에도 같은 호출에는 같은 첨부가 답으로 옵니다. 다음 업로드에는 새 `operationKey`를 씁니다.
- 파일의 규칙은 `ledger-cli attachments-upload`, `attachments-download`와 같습니다. 보통 파일만 다루고 링크는 거절하며, 이미 있는 것을 덮어쓰지 않습니다. 받을 파일과 이름이 같은 다른 파일이 있으면 호출을 거절하고 아무것도 쓰지 않습니다.
- 홈 폴더의 `.veridger`, 키 폴더, 프로그램의 상태 폴더 안의 파일은 올리지 않고, 그 안에 받지도 않습니다.
- 훅이 두 도구를 고르게 되어 있어야 합니다. 호출이 `HOST_ATTESTATION_REQUIRED`로 거절되면 이 버전의 설치기를 다시 실행하고 새 세션을 시작합니다.

## 훅 설치와 갱신

에이전트가 실행되는 호스트에서 Java 25를 `PATH`에 두고 설치기를 실행합니다. Linux에서는 `sh deploy/install-hook.sh --hosts=codex,claude,antigravity`, Windows에서는 `deploy\install-hook.cmd --hosts=codex,claude,antigravity`를 실행합니다. 목록에서 실제로 쓰는 호스트만 지정합니다. 설치기는 자신이 속한 릴리스를 설치하며, `--version=vX.Y.Z`(또는 `latest`)로 다른 릴리스를 지정할 수 있고 같은 방식으로 검증합니다.

| 호스트 | 훅 설정과 세션 식별자 |
|---|---|
| [Codex](../clients/codex/README.ko.md) | `/hooks`에서 설치된 훅을 검토하고 신뢰합니다. 권한 부여에 `codex:<session_id>`를 사용합니다. |
| [Claude Code](../clients/claude/README.ko.md) | Claude Code의 `PreToolUse` 설정에 훅을 불러옵니다. 권한 부여에 `claude:<session_id>`를 사용합니다. |
| [Antigravity](../clients/antigravity/README.ko.md) | Antigravity 훅을 불러옵니다. 설치기에는 `antigravity`, 권한 부여에는 `gemini:<conversationId>`를 사용합니다. 하위 에이전트는 루트 대화의 권한을 모두 물려받습니다([하위 에이전트](../clients/antigravity/README.ko.md#하위-에이전트) 참조). 이 동작은 `rootConversationId` 필드에 의존하며, Antigravity 2.42.0에는 이 필드가 있지만 Antigravity의 훅 문서에는 설명이 없습니다. |

플러그인과 수동 설치 절차는 호스트별 문서에 있습니다. 수동으로 설치할 때는 `ledger-client-hook.jar`와 `ledger-hook-resident.jar`를 같은 폴더에 둡니다.

두 설치기(`deploy/install-hook.sh`, `deploy/install-hook.cmd`)는 기본 시스템 도구만(`curl`/`curl.exe`, `ssh-keygen`/`ssh-keygen.exe`, `sha256sum`/`shasum`/`certutil.exe`, `umask 077`/`icacls.exe`) 쓰는 얇은 pre-jar 부트스트랩입니다. 비공개 스테이징 디렉터리에서 릴리스 서명, 릴리스 줄, SHA-256 해시를 검증한 뒤 `ledger-hook-resident.jar install-hook`으로 직접 넘기며, Java 명령이 백업과 함께 호스트 설정을 병합하고 네 가지를 더 합니다.

- **로그인 때 시작.** 상주 프로그램은 PC를 다시 시작하면 사라집니다. 설치기는 이를 다시 띄우도록 등록합니다. Windows에서는 현재 사용자의 작업 스케줄러 작업 `Veridger Hook Resident`(로그온 트리거, 실행 수준 `LeastPrivilege`, 숨김, 시간 제한 없음, 인스턴스 하나이며 `javaw.exe -jar ledger-client-hook.jar start`를 실행), Linux에서는 systemd 사용자 서비스 `veridger-hook-resident`(`~/.config/systemd/user/`, `systemctl --user enable`로 활성화. `KillMode=process`이므로 `start`가 실패해도 아직 시작 중인 프로그램은 함께 끝나지 않음. 사용자 서비스는 사용자의 첫 로그인 때 시작하며 `loginctl enable-linger <user>`를 실행하면 부팅 때 시작), macOS에서는 launchd 에이전트 `org.veridger.hook-resident`(`~/Library/LaunchAgents/`, `RunAtLoad`)입니다. 등록에는 이번 설치의 jar가 적히므로 설치나 갱신마다 다시 씁니다. 등록에 실패하면 경고만 하고 설치는 계속하며, PC를 다시 시작한 뒤 호스트의 첫 호출이 이전처럼 프로그램을 띄웁니다. `--no-autostart`는 아무것도 등록하지 않고 이전 설치의 등록을 지웁니다.
- **`ledger-cli` 명령 설치.** 첨부 파일은 `ledger-cli attachments-upload`와 `attachments-download`로 전송하므로, 설치기는 릴리스의 `ledger-cli.jar`도 훅 jar처럼 검증해 `~/.local/share/veridger-cli/<version>`(Windows: `%LOCALAPPDATA%\Programs\veridger-cli\<version>`)에 두고, 설치에 쓴 Java로 그 jar를 실행하는 `ledger-cli` 명령을 씁니다. `~/.local/bin`의 스크립트이거나, 모든 사용자의 `PATH`에 있는 `%LOCALAPPDATA%\Microsoft\WindowsApps`의 `ledger-cli.cmd`입니다(`PATH`는 고치지 않습니다). `--cli-bin=<dir>`은 명령을 다른 폴더에 쓰며, 그 폴더가 `PATH`에 없으면 설치기가 경고합니다. 설치기가 쓰지 않은 같은 이름의 파일은 `ledger-cli.backup`(`ledger-cli.cmd.backup`)으로 보관합니다. 직접 만든 jar 폴더(`--jars`)에 `ledger-cli.jar`가 없으면 명령을 설치하지 않습니다. 전송할 서버 주소는 `artifact_begin`과 `artifact_read` 데이터의 `transferUrl`로 오므로, 소유자가 설정한 서버에서는 명령에 `--url`이 필요 없습니다.
- **저장한 명령을 확인.** 호스트마다 정해진 형식으로 훅 명령을 저장합니다. Claude Code에는 프로그램을 `command`에, 인자를 `args`에 저장하며, Claude Code는 모든 시스템에서 셸 없이 이를 시작합니다. Codex에는 한 줄로 저장합니다. Windows에서는 두 경로를 작은따옴표 리터럴로 쓴 PowerShell용 줄이고, 그 밖에서는 사용자의 셸용 줄입니다. Antigravity에는 Windows에서 `cmd.exe`용, 그 밖에서 `sh`용 한 줄을 저장합니다. `cmd.exe`는 퍼센트 기호, 느낌표, 큰따옴표 가운데 하나가 있는 경로를 글자 그대로 받을 수 없으므로, 설치기는 Windows의 Antigravity에 대해 그런 경로를 아무것도 바꾸기 전에 거부합니다. `--data-dir`이나 `--java`로 다른 폴더를 고릅니다. 설정을 쓴 뒤에는 각 호스트의 명령을 다시 읽어 자신이 쓴 명령과 비교합니다. 그다음 같은 프로그램을 같은 인자로 셸 없이 직접 시작해 답에 호스트 증명이 있는지 확인합니다. 명령이 다르거나 답이 실패하면 사용자의 첫 쓰기가 아니라 설치에서 실패합니다. 이 확인은 호스트 자체를 시작하지 않으므로 첫 호출은 아래 설명대로 확인합니다. `--no-smoke`는 이 확인을 생략합니다.
- **안내.** 소유자에게 줄 키 명령을 이전처럼 출력합니다.

## 연결 확인

1. 에이전트의 새 세션에서 MCP 도구 목록을 확인합니다. 연결되지 않으면 엔드포인트와 Bearer 인증 정보를 점검합니다.
2. PC의 호스트 키를 등록합니다. PC 계정과 MCP 서버마다 한 번 합니다. 호스트에서 `java -jar <plugin>/lib/ledger-client-hook.jar host-key ledger`를 실행합니다. 마지막 낱말은 호스트가 MCP 서버를 부르는 이름입니다(`mcp__ledger__...`의 `ledger`). 이 명령은 처음 실행할 때 키를 만들고 `server:`, `public-key:`, `fingerprint:` 세 줄을 출력합니다. 이 세 줄을 소유자에게 전달하면, 소유자가 서버에서 `java -jar ledger-server-tool.jar host-key-register work-pc "<the three lines>" <fingerprint>`로 등록합니다. `work-pc`는 PC를 나타내는 라벨이고 `<fingerprint>`는 PC가 보여 준 값입니다. 이 등록은 그 PC의 모든 세션에 적용됩니다.
3. 호스트에서 `ledger_whoami`를 호출해 응답의 작성자가 해당 세션인지 확인합니다. `HOST_ATTESTATION_REQUIRED`이면 호출에 호스트 증명이 누락된 상태입니다. 훅 로딩과 신뢰 설정, Java, JAR 두 개를 확인합니다. `ATTESTATION_SIGNATURE_INVALID`이면 이 PC가 서명에 쓴 키와 맞는 유효한 호스트 키가 서버에 없다는 뜻입니다. 키가 등록되지 않았거나, 폐기되었거나, 다른 서버 이름으로 만든 키입니다. 2단계를 다시 합니다. `ATTESTATION_UNSIGNED`이면 옛 훅이 평문 `<vendor>:<session-id>`를 보낸 것이므로 훅을 갱신합니다.
4. **세션 권한**에서 해당 작성자에게 프로젝트에 필요한 권한(프로젝트 조회를 위한 `read` 포함)을 부여합니다. `ledger_whoami`를 다시 호출해 유효 권한을 확인합니다. 읽기나 쓰기가 `SESSION_NOT_GRANTED`로 거절되면 프로젝트, 권한, 만료를 확인합니다. 입력과 권한 계약은 [MCP 레퍼런스](mcp.ko.md)를 참조합니다.

## 클라이언트 훅

훅은 플러그인 폴더에 나란히 있는 두 프로그램입니다. 호스트는 **가벼운 클라이언트** `ledger-client-hook.jar`를 실행하며, 이 jar가
모든 클라이언트를 처리하고 첫 인자로 클라이언트를 고릅니다: `java -jar ledger-client-hook.jar claude`, `codex`, `antigravity`.
클라이언트 코드는 `java.base` 밖의 JDK 모듈과 Spring, Jackson, 로깅 라이브러리를 쓰지 않으며, jar에는 `ledger-files`의 파일 보호와
JNA도 함께 들어 있습니다. 실행 중인 상주 프로그램을 부르는 호출은 JNA 클래스를 불러오지 않습니다. JNA는 Windows에서 클라이언트가
상주 프로그램을 띄울 때만 불러옵니다. 클라이언트는 호출마다 호스트의 입력을 루프백으로 **상주 프로그램**
`ledger-hook-resident.jar`(Spring Boot 애플리케이션)에 보내고 그 답을 출력합니다. 호스트가 보는 것은 바뀌지 않았습니다. 표준 입력은
호스트 JSON이고, 표준 출력에는 답만 나가며(JVM 줄도 로그 줄도 없음), 종료 코드와 실패의 의미도 같습니다. 플러그인 디렉터리는
`clients/claude`, `clients/codex`, `clients/antigravity`에 있습니다(각 README 참조). 안내형 설치나 업그레이드는 `deploy/install-hook.sh`(Linux) 또는 `deploy\install-hook.cmd`(Windows)로 실행할 수 있으며, 자신의 릴리스에 해당하는 훅 JAR를 내려받아 비공개 스테이징 디렉터리에서 `SHA256SUMS`의 서명(설치 안내의 릴리스 검증 참조)과 해시를 검증한 뒤 `ledger-hook-resident.jar install-hook`에 넘겨 백업을 남기며 Codex·Claude·Antigravity 설정을 안전하게 병합하고 상주 프로그램을 띄운 뒤 스모크 테스트까지 수행합니다. 훅에는 클라이언트 호스트의 `PATH`에 Java 25
런타임이 필요하며, 훅이 없거나 실패하면 모든 읽기·쓰기·첨부 호출은 `HOST_ATTESTATION_REQUIRED`로 거절됩니다.

훅은 도구 49개에 서명합니다. 47개는 서버의 서명 대상 도구로, 쓰기·세션 도구 22종(`ledger_whoami`, `ledger_rule_drafts`, `ledger_test_case_save` 포함), 읽기 도구 20종(`ledger_review_guidelines`는 `18.2.0`부터), 첨부 도구 5종(`artifact_begin`, `artifact_chunk`, `artifact_finish`, `artifact_status`, `artifact_read`)입니다. 2개는 상주 프로그램의 파일 도구 `artifact_upload`, `artifact_download`입니다. 도구 이름은 `mcp__<server>__ledger_<op>` 또는 `mcp__<server>__<server>_ledger_<op>`입니다(Codex Apps는 `mcp__codex_apps__app_<app>_ledger_<op>`). `downloadTicket`으로 인가하는 `artifact_download_chunk`와 Veridger 외 도구만 변경 없이 통과합니다.
`_hostAttestation`의 값은 서명한 토큰 `ala5.<clientVersion>.<author>.<tool>.<operationKey>.<argumentsDigest>.<issuedAt>.<keyId>.<signature>`입니다. 클라이언트 버전은 훅의 릴리스(`MAJOR.MINOR.PATCH`)입니다. 작성자는 `<vendor>:<session-id>`(예: `claude:1f2e3d4c` 또는 `codex:9a8b7c6d`)입니다.
서명은 클라이언트 버전, 작성자, 도구, `operationKey`, 인자의 digest(RFC 8785 정규형의 SHA-256), 발급 시각, 호스트 키의 지문인 `keyId`를 대상으로 합니다.
모델이 `_hostAttestation`을 직접 넣으면 훅이 호출을 거부합니다(`RESERVED_FIELD`). 한 호출에 서명한 토큰은 다른 도구, 다른 `operationKey`, 다른 인자에 쓸 수 없습니다.

- 호스트 키는 PC 계정과 MCP 서버 이름마다 하나인 Ed25519 키 쌍입니다. 훅이 처음 쓸 때 만들어 `~/.veridger/host-keys`에 두며(다른 폴더를 쓰려면 `LEDGER_HOOK_KEY_DIR`에 절대 경로를 지정), 파일 이름은 서버 이름의 SHA-256에 `.key`를 붙인 것입니다. 훅은 폴더와 파일을 소유자 전용으로 만듭니다(POSIX `rwx------`와 `rw-------`, 또는 계정 하나만 허용하는 ACL). 이미 있는 폴더나 파일은 그대로 씁니다. 링크를 따라가고, 누구의 것인지 누가 읽을 수 있는지 확인하지 않으므로, 직접 정한 폴더는 스스로 보호하십시오. 세션에는 자기 키가 없습니다. 그 PC의 모든 세션이 같은 호스트 키로 서명하고, 세션이 무엇을 할 수 있는지는 작성자의 `grant`가 정합니다. `java -jar ledger-client-hook.jar host-key <server>`는 소유자에게 줄 서버, 공개키(X.509 DER base64), 지문(SHA-256, 16진수 64자)을 출력하며 개인키는 출력하지 않습니다.
- 키는 소유자만 등록합니다. `ledger-server-tool`의 `host-key-register <label> <public-key-or-block> <fingerprint>`, `host-key-revoke <fingerprint-or-label>`, `host-key-list`를 씁니다([관리자 가이드](administration.ko.md) 참조). MCP 도구나 관리 웹 화면으로는 키를 등록할 수 없습니다. 폐기한 키는 지우지 않고 닫으며, 소유자 감사 기록에 등록과 폐기가 남습니다.
- 서버는 호출을 다음 순서로 검사합니다. 값의 형식, 훅의 주 버전, 파싱, 작성자 형식, 등록된 유효한 호스트 키로 한 서명, 도구·`operationKey`·인자와의 결속, 시간 창(`ledger.attestation.window`, 기본 5분)을 보고, 그다음에야 세션의 유효한 부여(`session_grant`)를 확인합니다. 값이 없으면 `HOST_ATTESTATION_REQUIRED`, 평문 `<vendor>:<session-id>`이면 `ATTESTATION_UNSIGNED`, 훅의 주 버전이 서버와 다르거나 훅이 옛 토큰 형식을 보내면 `CLIENT_VERSION_UNSUPPORTED`([호환성](compatibility.ko.md#클라이언트와-서버) 참조), 그 밖의 잘못된 값이면 `ATTESTATION_MALFORMED`입니다. 등록되지 않았거나 폐기되었거나 서명이 틀린 키는 항상 `ATTESTATION_SIGNATURE_INVALID`이므로 호출자는 어떤 키가 있는지 알 수 없습니다. 결속이 맞지 않으면 `ATTESTATION_BINDING_MISMATCH`(`details.field`가 `tool`, `operationKey`, `arguments` 중 하나), 시간 창 밖이면 `ATTESTATION_TIME_WINDOW`, 서명은 맞는데 필요한 부여가 없으면 `SESSION_NOT_GRANTED`이고, 부여가 하나도 없는 프로젝트의 항목을 지정했으면 `NOT_FOUND`입니다. 같은 호출을 그대로 다시 보내면 저장된 응답이 나오고 이력 행은 늘지 않습니다.
- 업그레이드: 평문 `<vendor>:<session-id>`를 보내는 훅은 `ATTESTATION_UNSIGNED`로 거절됩니다. 서버(스키마 적용 포함)와 훅 JAR를 올린 뒤 PC마다 `host-key <server>`를 실행하고, 소유자가 그 출력을 `host-key-register`로 등록합니다. 그 전까지 그 PC의 읽기·쓰기와 `ledger_whoami`는 `ATTESTATION_SIGNATURE_INVALID`를 반환합니다. 기존 이력과 부여는 바뀌지 않습니다.
- 키 폴더를 쓸 수 없거나(`ledger: the host key of this PC cannot be used ...`) 인자를 정규형으로 만들 수 없으면(예: 숫자 `1e999`) 훅은 호출을 거부하며 아무것도 쓰지 않습니다.

- 상주 프로그램은 서버입니다. 설치기가 띄우며, 호출이 없다는 이유로는 끝나지 않고 계속 실행됩니다. `java -jar ledger-client-hook.jar stop`을
  실행할 때, 판이 다른 클라이언트(갱신된 플러그인)가 교체할 때, 프로세스가 끝날 때(강제 종료, PC 종료)에만 끝납니다. `start`는 `stop`의
  짝입니다. `java -jar ledger-client-hook.jar start`는 프로그램이 준비되면 종료 코드 0과 출력 없이 돌아옵니다. 같은 판의 프로그램이 떠 있으면
  아무것도 하지 않고, 판이 다른 프로그램은 교체하며, 없으면 띄웁니다. 시작은 최대 60초까지 기다립니다. 호스트가 실행하는 명령이 아니므로 훅의
  10초에 묶이지 않으며, 부하가 걸린 PC의 냉간 시작은 호스트 호출이 기다릴 수 있는 시간보다 오래 걸릴 수 있기 때문입니다. `install-hook.sh`와 `install-hook.cmd`가 설치와 갱신의 끝에 이를
  실행하므로(시작에 실패하면 설치기가 멈추고, 이미 한 일과 하지 못한 일, 같은 옵션으로 설치기를 다시 실행하라는 안내를 출력합니다) 호스트의 첫 호출 전에 프로그램이 떠 있습니다. PC를 다시 시작한 뒤에는 설치기의 등록이
  다음 로그인 때 다시 띄웁니다(위 참조). 떠 있는 프로그램에 대한 호출은 약 0.1초 걸립니다. 호스트 호출 하나에는 모두 합쳐 9초가 있으며,
  이는 호스트가 훅에 허용하는 10초보다 짧습니다. 시작을 기다리는 시간(최대 8초), 답을 기다리는 시간, 재시도의 기다림이 이 시간을 나눠 쓰므로,
  호스트가 아무 말 없이 끝내기 전에 클라이언트가 무엇이 실패했는지 알립니다. 9초는 클라이언트 프로세스가 시작된 때부터 세므로 JVM이 뜨는 시간도
  그 안에 듭니다(벽시계로 읽어 최대 5초까지). 호스트가 명령을 실행하는 셸과 답을 낸 뒤 JVM이 끝나는 시간은 들지 않으며, 마지막 1초가 그 몫입니다.
- Linux와 macOS에서는 프로그램을 자신의 세션에서 시작합니다(`setsid`, 그 명령이 없는 호스트에서는 Perl의 `setsid`, 둘 다 없으면 SIGHUP을 무시하도록).
  설치기나 훅이 실행된 터미널을 닫아도 프로그램이 함께 끝나지 않게 하기 위해서입니다. Windows는 창과 콘솔 없이 시작합니다.
- Windows에서는 프로그램이 실행되는 동안 작업 표시줄의 알림 영역에 아이콘이 있고, 아이콘 위에 마우스를 올리면 이름과 버전이 나옵니다.
  프로그램이 끝나면 아이콘도 사라집니다. Windows 11은 새 아이콘을 숨겨진 아이콘(`^`)에 넣으므로, 늘 보려면 그곳에서 작업 표시줄로 끌어다
  놓습니다. 아이콘에는 메뉴가 없습니다. 프로그램이 실행 중임을 보여 주고, 시작할 때 에이전트의 연결을
  잃었으면 메시지로 알립니다. 화면이 없는 Java처럼 아이콘을 띄울 수 없는 곳에서도 프로그램은 똑같이 동작합니다.
  Linux와 macOS에는 아이콘이 없습니다.
- 실행 중인 프로그램이 없는 상태에서 온 호출(`stop` 뒤, 또는 등록이 없는 PC를 다시 시작한 뒤)은 스스로 프로그램을 띄우고 답합니다. 이것은 정상 경로가
  아니라 복구입니다. 주소 파일이 없거나, 이미 사라진 프로세스를 가리키거나(프로세스 번호와 시작 시각이 모두 맞아야 하므로 재사용된 번호는 그
  프로그램으로 보지 않고, 다른 계정의 프로세스도 그 프로그램으로 보지 않습니다) 응답하지 않으면 클라이언트가 프로그램의 복사본으로 `java -jar`를 실행하며, 호출 여러 개가 동시에 와도 하나만
  뜹니다(상태 폴더의 잠금이 하나, 프로그램 자신의 잠금이 또 하나). 이 시작은 약 1초 걸리며 부하가 걸린 PC에서는 더 걸립니다. 직접 복사한
  플러그인에는 설치기가 없으므로 복사하거나 갱신한 뒤 `start`를 한 번 실행합니다.
- 상태 폴더 `~/.veridger/resident/<id>/`에는 주소 파일(포트, 프로세스 번호와 시작 시각, 판,
  시작할 때마다 새로 만드는 비밀 값), 잠금 파일 둘, 프로그램의 출력이 담긴 `resident.log`(비밀 값은 절대 쓰지 않음), 그리고 `connect`를 실행한 뒤에는 `connection` 파일이 있습니다. 프로그램은
  시스템이 고른 포트에서 `127.0.0.1`로만 연결을 받습니다. 모든 요청은 주소 파일의 비밀 값을 가져야 하고, 값은 상수 시간으로 비교하며
  없으면 401로 거절하므로 같은 PC의 다른 계정은 프로그램을 부를 수 없습니다. 예외는 `mcp-check --oauth`의 브라우저가 돌아오는
  주소 하나입니다. 기다리는 로그인이 있을 때만 답하고, 그 로그인의 `state`가 든 요청만 받습니다. 브라우저의 화면이 보낸 요청(`Origin` 머리글이
  있는 요청)은 403으로 거절합니다. 폴더와 파일은 소유자 전용입니다(POSIX 권한, 또는 파일
  시스템이 지원하는 경우 소유자만 허용하는 ACL).
- `~/.veridger`에 이미 있는 것은 클라이언트를 실행하는 계정의 것이고 다른 계정이 바꿀 수 없을 때만 씁니다. 폴더, 주소 파일, `connection`
  파일, 프로그램의 복사본이 모두 그렇습니다. 링크와 정션은 거절합니다. Windows에서는 시스템과 관리자 그룹이 권한을 가져도 됩니다. 거절되면
  호출은 그 경로와 이유를 밝히며 실패합니다. 폴더를 그 계정의 것으로 되돌리고 다른 계정의 권한을 없애거나, 아래에 적은 대로 `resident`와
  `resident-runtime`을 지웁니다. 홈 폴더 자체는 링크여도 되며 확인하지 않습니다.
- `connection` 파일에는 서버의 주소와 토큰이 있습니다. `connect`만 이 파일을 쓰며, 환경 변수나 설정으로는 토큰을 받을 서버를 바꿀 수
  없습니다. 에이전트의 메시지는 훅 호출과 같은 포트의 `/mcp`로 오며, 에이전트의 명령이 읽는 주소 파일의 비밀 값을 가져야 합니다.
  프로그램은 서버의 리다이렉트를 따라가지 않습니다. 파일이 손상되었으면 프로그램은 훅에 계속 답하고, 까닭을 `resident.log`에 적고
  Windows에서는 아이콘의 메시지로도 알립니다. `connect`를 다시 실행합니다.
- 프로그램은 `WARN` 수준부터 `resident.log`에 기록하므로, 잘 동작하는 프로그램은 그곳에 아무것도 쓰지 않습니다. 장애를 찾으며 더 보려면
  프로그램을 띄우는 프로세스의 환경에 `LOGGING_LEVEL_<LOGGER>`를 설정합니다. 예를 들어 훅 자체의 로거는
  `LOGGING_LEVEL_ORG_VERIDGER_HOOK=DEBUG`, 모든 로거는 `LOGGING_LEVEL_ROOT=DEBUG`입니다. 그 환경에서
  `java -jar ledger-client-hook.jar stop`과 `java -jar ledger-client-hook.jar start`를 실행합니다. 값은 `TRACE`, `DEBUG`, `INFO`, `WARN`,
  `ERROR`, `OFF`, `ALL` 중 하나이며 대소문자를 가리지 않습니다. 다른 값이면 시작이 멈춥니다. `start`는 실패하고, `resident.log`에 그 변수와
  값, 허용되는 수준이 적힙니다. 프로그램은 사용자가 둔 로깅 설정 파일을 읽지 않으며, 자체 설정은 jar 안에 있습니다.
- 프로그램은 `~/.veridger/resident-runtime/<build>/`의 복사본에서 실행됩니다. 복사본은 클라이언트의 프로그램 파일과 바이트까지 같아야 합니다. 그래서 실행 중인 프로그램이 플러그인 폴더의 jar를 잠그지 않습니다.
  플러그인은 언제든 갱신하거나 삭제할 수 있습니다. 프로그램 파일의 판이 다른 클라이언트(갱신된 플러그인)는 실행 중인 프로그램에 끝내 달라고
  요청하고, 끝나지 않으면 끝내며, 옛 프로세스가 옛 판의 복사본을 놓은 뒤에 그 복사본을 지우고(Windows는 끝난 프로세스의 파일을 잠시 더
  붙잡습니다) 새 프로그램을 띄웁니다.
- 프로그램에 닿지 못하거나 띄우지 못하면 호출은 답할 수 없는 호출이 늘 그랬듯 실패합니다. 종료 코드 2와 표준 오류의
  `ledger: the hook program is not available`(뒤에 이유)이며, 서버는 그 쓰기를 `HOST_ATTESTATION_REQUIRED`로 거절합니다. 기다림이 끝날 때
  프로그램이 아직 시작 중이었다면, 메시지는 프로그램이 계속 시작 중이니 몇 초 뒤 호출을 다시 시도하라고 하고 그 `resident.log`의 경로를 알려 줍니다. 상태 폴더의
  `resident.log`를 읽고, `ledger-client-hook.jar`와 `ledger-hook-resident.jar`가 같은 폴더에 있는지, `java`가 JDK 25 이상인지 확인합니다.
  `java -jar ledger-client-hook.jar stop`은 이상하게 동작하는 프로그램을 끝내며, 다음 호출이 새 프로그램을 띄웁니다. 프로그램이 실행 중이
  아닐 때는 `resident`와 `resident-runtime` 폴더를 지워도 됩니다. `resident`를 지우면 저장한 연결도 없어지므로 `connect`를 다시 실행합니다.
  `connect`는 `agent` 폴더도 새로 만들며, 이 폴더는 실행 중인 에이전트가 없을 때 지워도 됩니다.
- 한계: 네트워크 수준의 인증은 `ledger.mcp.token`(및 `Host`와 `Origin` 허용 목록)에 의존합니다. 서명을 부여보다 먼저 검사하므로, 이 토큰만 가지고 등록된 호스트 키가 없는 쪽은 작성자로 읽거나 쓸 수 없습니다. 호스트 키는 다른 기계에서의 위조를 막을 뿐, 키 파일을 읽을 수 있는 같은 PC 계정의 다른 프로세스는 막지 못합니다. 저장한 연결도 마찬가지입니다. `ledger.mcp.token`, 호스트 키 폴더, 상태 폴더는 신뢰하는 소유자 호스트와 계정에만 두십시오.

### 이 프로그램이 실행하는 `ledger-cli` 명령

상주 프로그램은 PC에서 일하는 `ledger-cli` 명령도 실행합니다. `attachments-prepare`, `attachments-send`, `attachments-upload`, `attachments-download`, `tests-convert`, `tests-scan`, `tests-coverage`, `tests-join`, `tests-upload`, `tests-status`, `tests-sync`, `tests-migrate plan`과 `apply`, `mcp-check`입니다. `ledger-cli`는 명령줄을 보내고, 명령이 하는 말을 나오는 대로 출력하고, 명령의 종료 코드로 끝납니다. 서버의 설치를 다루는 나머지 명령은 `ledger-cli`가 스스로 실행합니다.

이 명령들의 이름, 옵션, 종료 코드, 메시지, 표준 출력은 `ledger-cli`가 스스로 실행하던 `18.0.0`과 같으며, 다음 차이만 있습니다.

- **메시지.** 명령이 실패하면 표준 오류에는 메시지와 사용법만 나오고, 그 둘레에 나오던 Spring Boot의 로그 줄과 `APPLICATION FAILED TO START` 틀은 나오지 않습니다. `--debug`, `--trace`, `--logging.*`은 효과가 없으며 명령이 그 사실을 알립니다.
- **인코딩.** 출력과 메시지는 터미널의 인코딩을 따르고, 다른 프로그램이 출력을 읽을 때처럼 터미널 없이 실행하면 UTF-8입니다. 한국어 Windows에서는 전에 다른 프로그램으로 보낸 출력이 시스템 코드 페이지였습니다. `mcp-check`가 연결하지 못하면 실패의 종류도 함께 나옵니다.
- **JVM 옵션.** `ledger-cli`에 준 `-Xmx` 같은 옵션은 명령에 적용되지 않습니다. Java가 시스템 속성에서 읽는 신뢰 저장소, 키 저장소, 프록시는 전처럼 적용됩니다. `java.net.useSystemProxies`는 적용되지 않으며 명령이 그 사실을 알립니다.
- **설정.** 읽는 곳은 같습니다. 명령줄, `-D` 옵션, 환경 변수, 명령을 실행한 폴더와 그 안의 `config` 폴더에 있는 `application.properties`나 `application.yaml`, `spring.config.*`로 지정한 파일, 서버의 비밀 저장소입니다. 읽을 수 없는 파일이 있으면 명령을 거절합니다. JDBC 드라이버처럼 서버 명령이 쓰는 설정은 요구하지 않으므로, `spring.config.location`으로 지정한 파일에 그 설정이 없어도 됩니다. `tests-scan`이 띄우는 `node`와 `python`에는 시작에 필요한 환경 변수만 전달되며, 호출에 설정 파일이 있으면 모든 환경 변수가 전달됩니다.
- **홈 폴더와 중단.** 명령에는 쓸 수 있는 홈 폴더가 필요합니다. `ledger-cli`를 중단하면 `ledger-cli`는 바로 끝나고, 상주 프로그램에서 돌던 명령은 다음에 출력할 것이 생길 때 끝납니다.

자세한 내용은 다음과 같습니다.

- **명령이 호출한 쪽에서 받는 것.** 상대 경로는 `ledger-cli`를 실행한 폴더에서 시작하고, 메시지는 그 Java의 언어로 나옵니다. 환경 변수는 명령이 쓰는 것만 받습니다. CI 작업의 토큰, `LEDGER_MCP_TOKEN`, `LEDGER_SECRETS_DIRECTORY`, `LEDGER_SECRETS_HOME`, `LEDGER_SECRETS_INSTANCE`, 그리고 `PATH`처럼 `node`와 `python`을 시작하는 데 필요한 것입니다. `-Dledger.…`로 준 설정도 받습니다. 명령을 실행한 폴더나 그 안의 `config` 폴더에 설정 파일이 있거나 `spring.config.*`(환경 변수로는 `SPRING_CONFIG_…`)로 설정 파일을 지정하면 파일의 자리표시자를 풀 수 있도록 모든 환경 변수와 시스템 속성을 받습니다.
- **사설 인증서와 프록시.** 이를 정하는 Java의 시스템 속성을 `ledger-cli`에 `-D`나 `JAVA_TOOL_OPTIONS`로 주면 그 명령에만 적용됩니다. `javax.net.ssl.trustStore`와 `javax.net.ssl.keyStore`(각각의 `Type`, `Provider`, `Password` 포함), `https.proxyHost`, `https.proxyPort`, `http.proxyHost`, `http.proxyPort`, `http.nonProxyHosts`입니다. 상대 경로는 `ledger-cli`를 실행한 폴더에서 시작합니다. 프로그램은 그런 명령의 연결을 그 명령만을 위해 만들고 끝나면 남기지 않으므로, 명령이 조금 더 걸립니다. `java.net.useSystemProxies`는 명령 하나에는 효과가 없으며 명령이 그 사실을 알립니다. Java가 이 속성을 프로그램이 시작할 때만 읽기 때문입니다. `-Xmx` 같은 다른 JVM 옵션도 효과가 없습니다. 명령이 상주 프로그램의 JVM에서 돌기 때문입니다.
- **실행 중인 프로그램이 없을 때.** `ledger-cli.jar`가 담고 있는 상주 프로그램을 띄웁니다. 훅이 없는 CI 실행기에서도 같습니다. 시작은 최대 60초까지 기다리고, 명령에는 시간 제한이 없습니다. 프로그램에는 쓸 수 있는 홈 폴더가 필요하며, 명령이 끝난 뒤에도 계속 실행됩니다. `java -jar ledger-client-hook.jar stop`이 끝냅니다. 명령은 실행 중인 프로그램을 판과 관계없이 그대로 쓰고, 프로그램을 교체하는 것은 훅뿐입니다. 훅에 `LEDGER_HOOK_KEY_DIR`을 설정했다면 `ledger-cli`에도 설정합니다. 그러지 않으면 PC에 프로그램이 두 개 뜹니다.
- **버전 18.0의 훅과 함께 쓸 때.** 그 버전의 상주 프로그램은 명령을 받지 않습니다. 이때 `ledger-cli`는 자기 프로그램을 그 옆에 따로 띄우며, 상태 폴더는 `~/.veridger/resident/<id>-commands/`입니다. 훅을 갱신한 뒤의 첫 명령은 훅의 프로그램으로 가고 따로 띄운 프로그램을 끝냅니다.
- **연결이 끊길 때.** 명령보다 프로그램이 먼저 끝나면(예: 훅의 갱신이 프로그램을 교체할 때) `ledger-cli`는 그 사실을 알리고 종료 코드 1로 끝납니다. 이때 명령이 어떻게 끝났는지는 알 수 없습니다. 프로그램은 끝날 때 진행 중인 전송을 기다리지 않습니다. 다시 실행하면 업로드는 서버가 받은 자리부터 이어집니다. `ledger-cli`를 중단하면 `ledger-cli`는 바로 끝나고, 프로그램에서 돌던 명령은 다음에 출력할 것이 생길 때 끝납니다.
- **로그.** 명령은 옵션, 출력, 토큰을 `resident.log`에 쓰지 않습니다. `--debug`, `--trace`, `--logging.…`은 이 명령들에 효과가 없으며, 명령이 표준 오류로 그 사실을 알립니다. 대신 상주 프로그램의 수준을 설정합니다(위 참조).
- **로그인.** `mcp-check --oauth`는 로그인 주소를 출력하고, Windows에서는 브라우저로 엽니다. Linux와 macOS에서는 출력된 주소를 직접 엽니다.
- **`mcp-check`의 토큰.** `--oauth`가 없으면 호출한 쪽의 설정 `ledger.mcp.token`을 씁니다. 그 설정이 없으면 `connect`가 저장한 연결의 토큰을 쓰며, 그 연결의 서버에만 씁니다.
