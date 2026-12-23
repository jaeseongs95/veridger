# Antigravity용 veridger 플러그인

[English](README.md)

이 디렉터리는 Antigravity 플러그인입니다. Antigravity 대화가 호출하는 장부 MCP 도구에 호스트 세션 작성자를 PC의 호스트 키로 서명합니다. 세 클라이언트(Claude Code, Codex, Antigravity)는 같은 실행 jar인 `ledger-client-hook.jar`를 사용하며, 첫 번째 인자로 클라이언트를 구분합니다. 이 플러그인에는 MCP 연결 설정과 인증 정보가 들어 있지 않습니다.

## 동작

`plugin.json`과 `hooks.json`은 플러그인 루트에 있습니다. 플러그인 훅의 명령은 플러그인 루트에서 실행되므로, `hooks.json`은 도구를 호출하기 전에 `java -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar "./lib/ledger-client-hook.jar" antigravity`를 실행합니다. matcher는 `call_mcp_tool`과 서명 대상 도구의 직접 MCP 이름(`mcp:...ledger_<op>`)을 고르고, 훅은 도구 이름을 다시 검사합니다. 훅은 쓰기 및 세션 도구 23종(`issue_save`, `spec_save`, `task_save`, `criterion_save`, `transition`, `record_deliverable`, `record_case`, `record_verification`, `link`, `correct`, `batch`, `review`, `review_correct`, `whoami`, `adr_save`, `test_case_save`, `test_sync`, `test_results`, `rule_propose`, `rules_ack`, `rule_drafts`, `rule_decide`, `rules_publish`), 읽기 도구 21종(`get`, `issue`, `spec`, `task`, `criterion`, `history`, `search`, `issues`, `specs`, `tasks`, `criteria`, `attention`, `stats`, `projects`, `codes`, `adr`, `adrs`, `verifications`, `verification`, `tests`, `rules`), 첨부 도구 5종(`artifact_begin`, `artifact_chunk`, `artifact_finish`, `artifact_status`, `artifact_read`)을 처리하며, 서버 이름이 드러나는 이름에만 서명합니다.

- 직접 호출: `mcp:<server><:|/|_>[<prefix>_]ledger_<op>` 또는 `mcp:<server><:|/|_>[<prefix>_]artifact_<op>` (접두어 `<prefix>`가 있으면 `<server>`, `ledger`, `veridger` 중 하나)
- `call_mcp_tool` 호출: `ServerName`이 서버 이름(`A-Za-z0-9._-` 1~100자)이고 `ToolName`이 `ledger_<op>`, `artifact_<op>`, `<prefix>_ledger_<op>` 또는 `<prefix>_artifact_<op>`인 경우 (`<prefix>`는 `ServerName`, `ledger`, `veridger` 중 하나)

`mcp:ledger_issue_save`처럼 서버 이름이 없는 이름에는 서명하지 않습니다. 단기 다운로드 티켓으로 인가되는 `artifact_download_chunk`와 Veridger가 아닌 도구는 변경 없이 통과합니다.

서명 대상 호출에는 예약 인자 `_hostAttestation`을 추가하는데, 이 값은 이 PC의 호스트 키가 작성자 `gemini:<conversationId>`, 도구, `operationKey`, 호출의 인자에 대해 서명한 토큰입니다. 하위 에이전트의 읽기는 작성자가 다릅니다([하위 에이전트](#하위-에이전트) 참조). 직접 호출에는 `overwrite`로 응답하며 Antigravity가 이를 도구의 인자에 병합합니다. `call_mcp_tool` 호출에는 교정한 `Arguments`만 돌려줍니다. `Arguments`는 객체이거나 JSON 객체를 담은 문자열이며 원래의 타입을 유지합니다. 다른 인자는 그대로 둡니다.

훅은 `allow`로만 응답하고 `auto_approve`나 `permissionOverrides`는 설정하지 않으므로 Antigravity의 권한 정책이 그대로 적용됩니다. 모델이 `_hostAttestation`을 직접 넣거나 `conversationId`가 올바르지 않으면 호출을 거부합니다. 잘못된 JSON도 종료 코드 0과 함께 명시적으로 거부합니다.

## 하위 에이전트

Antigravity의 하위 에이전트는 자기 `conversationId`를 따로 가집니다. Antigravity는 사용자가 시작한 대화도 훅 입력의 `rootConversationId` 필드로 알려 줍니다. 훅은 이 값을 다음과 같이 씁니다.

- 읽기 도구 21종과 `artifact_read`는 `gemini:<rootConversationId>`로 서명합니다. 따라서 하위 에이전트는 깊이와 관계없이 루트 대화에 `read`가 있는 프로젝트만 읽습니다. 하위 에이전트 자신에게 부여한 `read`는 이 호출에 쓰이지 않습니다.
- 그 밖의 도구는 모두 하위 에이전트의 `conversationId`로 서명합니다. 쓰기, 검수, 규칙 도구, `ledger_whoami`, 첨부 도구 `artifact_begin`, `artifact_chunk`, `artifact_finish`, `artifact_status`가 여기에 속합니다. 이 도구를 쓰려면 하위 에이전트에 따로 권한을 부여해야 합니다. 그래서 누가 쓰고 누가 검수했는지가 장부에 그대로 남고, 하위 에이전트가 루트로 행세할 수 없습니다.
- `artifact_read`는 기록에 연결된 첨부를 돌려줍니다. 하위 에이전트가 직접 올린 파일은 첨부가 연결된 뒤에만 그 하위 에이전트가 읽을 수 있습니다.

훅은 두 식별자를 훅 입력의 최상위에서만 읽고, 모델이 쓰는 도구 인자에서는 읽지 않습니다. `rootConversationId`가 없거나 올바르지 않으면 `conversationId`로 서명하며, 권한이 없는 하위 에이전트의 읽기는 서버가 `SESSION_NOT_GRANTED`로 거절합니다.

Antigravity 2.42.0에는 이 필드가 있지만 Antigravity의 훅 문서에는 설명이 없으므로, 다른 버전은 보내지 않을 수 있습니다. Antigravity를 갱신한 뒤에는 하위 에이전트에서 `ledger_projects`를 호출해 읽기가 계속 되는지 확인합니다.

## 요구 사항

훅 명령은 `PATH`에서 `java`를 찾으므로, Antigravity를 실행하는 호스트의 `PATH`에 JDK 25 이상이 있어야 합니다. `java`가 없으면 명령이 실패하고, 더 낮은 JDK에서는 JVM이 `UnsupportedClassVersionError`로 jar를 거부합니다. 두 경우 모두 `_hostAttestation`이 추가되지 않으며 서버는 호출을 `HOST_ATTESTATION_REQUIRED`로 거절합니다. 따라서 훅이 실패해도 서명되지 않은 읽기나 쓰기가 통과하는 일은 없습니다. Antigravity는 오류로 종료한 훅 프로세스를 무시하므로, 서버의 이 거절이 유일한 방어선입니다.

## 설치

jar는 저장소에 커밋하지 않습니다. `./gradlew :ledger-client-hook:assemble`을 실행하면 `ledger-client-hook/build/client-plugins/antigravity/`에 플러그인 디렉터리가 만들어지며, 가벼운 클라이언트는 `lib/ledger-client-hook.jar`에, 상주 프로그램은 `lib/ledger-hook-resident.jar`에 들어 있으며 두 jar는 나란히 있어야 합니다. 이 디렉터리를 Antigravity의 플러그인 위치에 복사합니다.

프로젝트 훅으로 쓰려면 `<workspace>/.agents/hooks.json`의 이름 붙은 훅 그룹에 병합하고 jar의 경로를 절대 경로로 바꿉니다. 전역 파일은 `~/.gemini/config/hooks.json`입니다. 기존 설정을 덮어쓰거나 훅을 두 번 설치하지 않습니다.

## 호스트 키와 세션 접근

1. Antigravity의 MCP 클라이언트가 서버의 `ledger.mcp.token` Bearer 토큰으로 인증하도록 설정합니다.
2. 이 PC에서 `java -jar lib/ledger-client-hook.jar host-key ledger`를 실행합니다. 마지막 낱말은 Antigravity가 MCP 서버를 부르는 이름입니다(`mcp:<server>...`의 `<server>` 또는 `call_mcp_tool`의 `ServerName`). 훅이 이 PC 계정과 그 서버 이름에 대한 Ed25519 호스트 키를 하나 만들고 `server:`, `public-key:`, `fingerprint:` 줄을 출력합니다. 개인키는 소유자 전용으로 `~/.veridger/host-keys`에 남으며(`LEDGER_HOOK_KEY_DIR`로 다른 절대 경로를 지정), 이름이 다른 서버는 자기 키를 따로 가집니다.
3. 소유자가 서버에 키를 등록합니다: `ledger-cli host-key-register work-pc "<the three lines>" <fingerprint>`. 그 전에는 이 PC의 모든 서명 대상 호출과 `ledger_whoami`가 `ATTESTATION_SIGNATURE_INVALID`를 반환하며, 평문 작성자를 보내는 옛 버전 훅은 `ATTESTATION_UNSIGNED`를 받습니다.
4. 관리 콘솔(`/grants`) 또는 `ledger-cli grant`로 `gemini:<conversationId>`에 프로젝트 권한을 부여합니다. 키는 세션이 아니라 PC의 것입니다. 이 PC의 모든 대화가 그 키로 서명하고, 세션별 키 등록이나 세션별 Bearer 토큰 발급은 필요하지 않으며, 각 세션이 무엇을 할 수 있는지는 `grant`가 정합니다.

## 상주 프로그램

가벼운 클라이언트는 호스트의 입력을 루프백으로 같은 폴더의 상주 프로그램 `ledger-hook-resident.jar`에 보내고, 그 답을 그대로 출력합니다. 호스트와의 계약은 이전 훅과 같습니다. 표준 입력은 호스트 JSON, 표준 출력에는 답만(JVM 줄도 로그 줄도 없음), 종료 코드, 실패의 의미가 같습니다.

- `deploy/`의 설치기가 프로그램을 띄우며(`java -jar lib/ledger-client-hook.jar start`: 프로그램이 준비되면 돌아옵니다) 프로그램은 서버처럼 계속 실행됩니다. 호출이 없다는 이유로는 끝나지 않고, `java -jar lib/ledger-client-hook.jar stop`을 실행할 때, 판이 다른 클라이언트가 교체할 때, 프로세스가 끝날 때(PC 재시작)에만 끝납니다. 실행 중인 프로그램이 없는 상태에서 온 호출(PC를 다시 시작한 뒤)은 프로그램을 띄우고 답하며 약 1초 이상 걸립니다. 떠 있는 프로그램에 대한 호출은 약 0.1초 걸립니다. 직접 복사한 플러그인에는 설치기가 없으므로 복사하거나 갱신한 뒤 `start`를 한 번 실행합니다.
- `127.0.0.1`에서만 연결을 받습니다. 모든 요청은 시작할 때마다 새로 만드는 비밀 값을 가져야 하며, 이 값은 상태 폴더 `~/.veridger/resident/<id>/`의 주소 파일에만 있습니다. 폴더와 그 안의 파일은 소유자 전용입니다. 프로그램의 출력은 그 폴더의 `resident.log`에 남습니다.
- 프로그램은 `~/.veridger/resident-runtime/<build>/`의 복사본에서 실행되므로, 실행 중인 프로그램 때문에 플러그인의 갱신이나 삭제가 막히지 않습니다. 판이 다른 클라이언트(갱신된 플러그인)는 실행 중인 프로그램을 교체합니다.
- 프로그램에 닿지 못하거나 띄우지 못하면 호출은 종료 코드 2와 표준 오류의 `ledger: the hook program is not available` 줄(뒤에 이유)로 실패하고, 서버는 호출을 `HOST_ATTESTATION_REQUIRED`로 거절합니다. `resident.log`를 읽고, 두 jar가 `lib`에 있는지, `java`가 JDK 25 이상인지 확인합니다.

## 한계

훅은 로컬에서 모델이 `_hostAttestation`을 위조하지 못하도록 막고, 네트워크 경계는 `ledger.mcp.token`이 보호하며, 호스트 키는 PC를 증명합니다. 같은 PC 계정의 다른 프로세스는 키 파일을 읽을 수 있으므로 `ledger.mcp.token`과 키 폴더는 신뢰하는 소유자 호스트와 계정에만 두십시오. `Arguments`의 실제 형태와 교정한 인자를 서버가 받는지는 네이티브 클라이언트에서 따로 확인해야 합니다.

## 참고

- [PreToolUse 입력·출력과 설정 경로](https://antigravity.google/docs/hooks/#pretooluse)
- [플러그인 배치, 명령 디렉터리, 실패 처리](https://antigravity.google/docs/build-plugins/#lifecycle-hooks)
- [메인 README의 클라이언트 훅](../../README.ko.md)
