# Codex용 veridger 플러그인

[English](README.md)

이 디렉터리는 Codex 플러그인입니다. Codex 세션이 호출하는 장부 MCP 도구에 호스트 세션 작성자를 PC의 호스트 키로 서명합니다. 세 클라이언트(Claude Code, Codex, Antigravity)는 같은 실행 jar인 `ledger-client-hook.jar`를 사용하며, 첫 번째 인자로 클라이언트를 구분합니다. 이 플러그인에는 MCP 연결 설정과 인증 정보가 들어 있지 않습니다.

## 동작

`plugin.json`의 `extensions.com.openai.hooks`가 `hooks/hooks.json`을 가리킵니다. 이 파일의 `PreToolUse` 훅은 서명이 필요한 장부 도구를 호출하기 전에 `java -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar "${PLUGIN_ROOT}/lib/ledger-client-hook.jar" codex`를 실행합니다(Windows에서는 `cmd.exe /d /c java -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar "%PLUGIN_ROOT%/lib/ledger-client-hook.jar" codex`). 훅은 쓰기 및 세션 도구 23종(`issue_save`, `spec_save`, `task_save`, `criterion_save`, `transition`, `record_deliverable`, `record_case`, `record_verification`, `link`, `correct`, `batch`, `review`, `review_correct`, `whoami`, `adr_save`, `test_case_save`, `test_sync`, `test_results`, `rule_propose`, `rules_ack`, `rule_drafts`, `rule_decide`, `rules_publish`), 읽기 도구 21종(`get`, `issue`, `spec`, `task`, `criterion`, `history`, `search`, `issues`, `specs`, `tasks`, `criteria`, `attention`, `stats`, `projects`, `codes`, `adr`, `adrs`, `verifications`, `verification`, `tests`, `rules`), 첨부 도구 5종(`artifact_begin`, `artifact_chunk`, `artifact_finish`, `artifact_status`, `artifact_read`), 상주 프로그램의 파일 도구 2종(`artifact_upload`, `artifact_download`)을 처리하며, 도구 이름이 다음 형식 중 하나일 때 서명합니다. `<tool>`은 `ledger_<op>` 또는 `artifact_<op>`입니다.

- `mcp__<server>__<tool>`
- `mcp__<server>__<prefix>_<tool>`: 게이트웨이가 상위 서버 이름을 도구 앞에 붙이는 형식이며 `<prefix>`는 `<server>`, `ledger`, `veridger` 중 하나여야 합니다
- `mcp__codex_apps__app_<app>_<tool>`: Codex Apps의 네임스페이스입니다

단기 다운로드 티켓으로 인가되는 `artifact_download_chunk`, 알 수 없는 작업, 그 밖의 형태의 이름은 변경 없이 통과합니다.

서명 대상 호출에는 예약 인자 `_hostAttestation`을 추가하는데, 이 값은 이 PC의 호스트 키가 작성자 `codex:<session_id>`, 도구, `operationKey`, 호출의 인자에 대해 서명한 토큰입니다. 다른 인자는 그대로 둡니다. Codex Apps 네임스페이스의 호출은 서버 식별 `codex_apps.<app>`의 키로 서명합니다. 훅은 `allow`와 `updatedInput`으로 응답하고, 거부할 때는 `deny`로 응답합니다. 모델이 `_hostAttestation`을 직접 넣거나 호스트의 `session_id`가 올바르지 않으면 호출을 거부합니다. 잘못된 JSON도 종료 코드 0과 함께 명시적으로 거부하는데, 실패한 훅 프로세스는 믿을 만한 차단 수단이 아니기 때문입니다. 훅은 그 밖의 권한 결정을 내리지 않습니다.

Codex는 하위 에이전트의 훅에 부모 세션의 `session_id`를 제공합니다. 훅은 다른 식별자를 찾지 않으며, 하위 에이전트를 위한 별도의 계층도 두지 않습니다.

## 요구 사항

훅 명령은 `PATH`에서 `java`를 찾으므로, Codex를 실행하는 호스트의 `PATH`에 JDK 25 이상이 있어야 합니다. `java`가 없으면 명령이 실패하고, 더 낮은 JDK에서는 JVM이 `UnsupportedClassVersionError`로 jar를 거부합니다. 두 경우 모두 `_hostAttestation`이 추가되지 않으며 서버는 호출을 `HOST_ATTESTATION_REQUIRED`로 거절합니다. 따라서 훅이 실패해도 서명되지 않은 읽기나 쓰기가 통과하는 일은 없습니다.

## 설치

jar는 저장소에 커밋하지 않습니다. `./gradlew :ledger-client-resident:assemble`을 실행하면 `ledger-client-resident/build/client-plugins/codex/`에 플러그인 디렉터리가 만들어지며, 가벼운 클라이언트는 `lib/ledger-client-hook.jar`에, 상주 프로그램은 `lib/ledger-hook-resident.jar`에 들어 있으며 두 jar는 나란히 있어야 합니다. 이 디렉터리를 Codex의 플러그인 위치에 복사합니다. Codex가 플러그인을 불러온 뒤에는 `/hooks`에서 훅의 정확한 정의를 검토하고 신뢰합니다.

프로젝트 훅으로 쓰려면 같은 항목을 `<repo>/.codex/hooks.json`에 병합하고 jar의 경로를 절대 경로로 바꿉니다. 기존 훅을 덮어쓰거나 훅을 두 번 설치하지 않습니다.

## 호스트 키와 세션 접근

1. Codex의 MCP 클라이언트가 서버의 `ledger.mcp.token` Bearer 토큰으로 인증하도록 설정합니다. [상주 프로그램을 거쳐](../../docs/client-hooks.ko.md#상주-프로그램을-거쳐-연결) 연결하면 설정에 그 토큰을 두지 않습니다.
2. 이 PC에서 `java -jar lib/ledger-client-hook.jar host-key ledger`를 실행합니다. 마지막 낱말은 Codex가 MCP 서버를 부르는 이름입니다(`mcp__ledger__...`의 `ledger`, Codex Apps 네임스페이스는 `codex_apps.<app>`). 훅이 이 PC 계정과 그 서버 이름에 대한 Ed25519 호스트 키를 하나 만들고 `server:`, `public-key:`, `fingerprint:` 줄을 출력합니다. 개인키는 소유자 전용으로 `~/.veridger/host-keys`에 남으며(`LEDGER_HOOK_KEY_DIR`로 다른 절대 경로를 지정), 이름이 다른 서버는 자기 키를 따로 가집니다.
3. 소유자가 서버에 키를 등록합니다: `ledger-server-tool host-key-register work-pc "<the three lines>" <fingerprint>`. 그 전에는 이 PC의 모든 서명 대상 호출과 `ledger_whoami`가 `ATTESTATION_SIGNATURE_INVALID`를 반환하며, 평문 작성자를 보내는 옛 버전 훅은 `ATTESTATION_UNSIGNED`를 받습니다.
4. 관리 콘솔(`/grants`) 또는 `ledger-server-tool grant`로 `codex:<session_id>`에 프로젝트 권한을 부여합니다. 키는 세션이 아니라 PC의 것입니다. 이 PC의 모든 세션이 그 키로 서명하고, 세션별 키 등록이나 세션별 Bearer 토큰 발급은 필요하지 않으며, 각 세션이 무엇을 할 수 있는지는 `grant`가 정합니다.

## 상주 프로그램

가벼운 클라이언트는 호스트의 입력을 루프백으로 같은 폴더의 상주 프로그램 `ledger-hook-resident.jar`에 보내고, 그 답을 그대로 출력합니다. 호스트와의 계약은 이전 훅과 같습니다. 표준 입력은 호스트 JSON, 표준 출력에는 답만(JVM 줄도 로그 줄도 없음), 종료 코드, 실패의 의미가 같습니다.

- `deploy/`의 설치기가 프로그램을 띄우며(`java -jar lib/ledger-client-hook.jar start`: 프로그램이 준비되면 돌아옵니다) 프로그램은 서버처럼 계속 실행됩니다. 호출이 없다는 이유로는 끝나지 않고, `java -jar lib/ledger-client-hook.jar stop`을 실행할 때, 판이 다른 클라이언트가 교체할 때, 프로세스가 끝날 때(PC 재시작)에만 끝납니다. 실행 중인 프로그램이 없는 상태에서 온 호출(PC를 다시 시작한 뒤)은 프로그램을 띄우고 답하며 약 1초 이상 걸립니다. 떠 있는 프로그램에 대한 호출은 약 0.1초 걸립니다. 직접 복사한 플러그인에는 설치기가 없으므로 복사하거나 갱신한 뒤 `start`를 한 번 실행합니다.
- `127.0.0.1`에서만 연결을 받습니다. 모든 요청은 시작할 때마다 새로 만드는 비밀 값을 가져야 하며, 이 값은 상태 폴더 `~/.veridger/resident/<id>/`의 주소 파일에만 있습니다. 폴더와 그 안의 파일은 소유자 전용입니다. 프로그램의 출력은 그 폴더의 `resident.log`에 남습니다.
- 프로그램은 `~/.veridger/resident-runtime/<build>/`의 복사본에서 실행되므로, 실행 중인 프로그램 때문에 플러그인의 갱신이나 삭제가 막히지 않습니다. 판이 다른 클라이언트(갱신된 플러그인)는 실행 중인 프로그램을 교체합니다.
- 프로그램에 닿지 못하거나 띄우지 못하면 호출은 종료 코드 2와 표준 오류의 `ledger: the hook program is not available` 줄(뒤에 이유)로 실패하고, 서버는 호출을 `HOST_ATTESTATION_REQUIRED`로 거절합니다. `resident.log`를 읽고, 두 jar가 `lib`에 있는지, `java`가 JDK 25 이상인지 확인합니다.

## 한계

훅은 로컬에서 모델이 `_hostAttestation`을 위조하지 못하도록 막고, 네트워크 경계는 `ledger.mcp.token`이 보호하며, 호스트 키는 PC를 증명합니다. 같은 PC 계정의 다른 프로세스는 키 파일을 읽을 수 있으므로 `ledger.mcp.token`과 키 폴더는 신뢰하는 소유자 호스트와 계정에만 두십시오. 훅은 허용과 거부 모두 종료 코드 0으로 응답합니다. 훅 프로세스가 실패하거나 호출 경로가 훅을 우회하면 훅이 호출을 막을 수 없으며, 그 경우의 방어선은 서버의 `HOST_ATTESTATION_REQUIRED` 거절입니다.

## 참고

- [훅 검색 경로, 신뢰, 입력과 출력](https://learn.chatgpt.com/docs/hooks)
- [플러그인 매니페스트와 훅 경로](https://developers.openai.com/plugins/build/plugins)
- [메인 README의 클라이언트 훅](../../README.ko.md)
