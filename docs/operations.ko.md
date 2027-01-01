# 운영 및 장애 대응

[English](operations.md) · [문서 목차](guide.ko.md)

## 설치와 상태 확인

호스트 요구사항, 서비스 계정, 포트, 설정은 [설치와 설정](installation.ko.md)을 참조합니다. 소유자 로그인과 권한 부여는 [관리자 가이드](administration.ko.md)에 있습니다.

Docker Compose 기반 컨테이너 배포의 볼륨 백업 분리, 상태 확인, 업그레이드, 롤백은 [Docker 및 Compose로 Veridger 실행](docker.ko.md)을 참조합니다.

아래 Linux 명령은 장부를 바꾸지 않고 상태만 확인합니다. 실제 설치에서 사용 중인 인스턴스 이름과 포트에 맞춰 실행합니다.

```sh
systemctl is-active veridger.service veridger-admin.service
systemctl is-active veridger-updater.path
curl -fsS --max-time 5 http://127.0.0.1:8765/healthz
curl -fsS --max-time 5 http://127.0.0.1:8865/healthz
sudo -u veridger java -Duser.home=/var/lib/veridger -jar /opt/veridger/ledger-cli.jar \
  --ledger.secrets.instance=veridger mcp-check --url=http://127.0.0.1:8765/mcp
```

마지막 명령은 MCP 도구에 접근할 수 있는지 확인합니다. 홈 폴더가 없는 서비스 계정으로 실행하며, 파일은 다른 계정이 들어갈 수 없는 설치의 데이터 폴더에 둡니다.

Windows에서는 `Get-Service veridger,veridger-admin`으로 WinSW 서비스 두 개를 확인하고 동일한 상태 확인 주소를 조회합니다. 인스턴스 설정으로 `ledger-cli mcp-check`를 실행해 도구 목록에 접근할 수 있는지 확인합니다. 관리자 화면에 로그인해 프로젝트가 열리는지도 확인합니다.

## 업데이트와 마이그레이션

### 배포 전 게이트와 장부 시계열

- **사전 독립 감사 승인:** 대상 마일스톤 범위가 작성자 자체 보고(`RESOLVED`·`COMPLETED`)만이 아니라 독립 검수 승인(`VERIFIED`)을 완료하고, 대상 릴리스와 이월 차단 결함이 0건이며 필수 CI와 품질 검사를 모두 통과한 릴리스만 운영 호스트에 배포합니다. 핫픽스는 릴리스 절차의 예외를 따릅니다.
- **시계열 장부 작업 등록:** 고위험 운영 배포, 스키마 마이그레이션, 롤백 작업에 착수하기 전에 프로젝트 장부에 배포 작업을 먼저 등록하고 `ACTIVE` 상태로 전환한 뒤 호스트 변경을 시작합니다. 실행 증빙, 설치 버전, 스키마 상태, `/healthz` 점검 결과는 사후 소급 기록 대신 실제 실행 시계열에 맞춰 기록합니다.

### 18.2.0에서 키 폴더가 옮겨집니다

18.1.1까지 설치기는 첨부 키를 `<settings folder>/attachment-keys`에 두었습니다. 18.2.0부터 폴더는 Linux `/var/lib/<name>.attachment-keys`, Windows `<home>/attachment-keys`입니다. 모든 파일, 소유자, 권한을 그대로 둔 채 한 번 옮깁니다.

- 18.2.0 이후의 설치기를 실행하면 서비스가 멈춘 상태에서 설정을 쓰기 전에 옮깁니다. 실행이 실패해 이전 설정을 되돌리면 폴더도 되돌립니다.
- 18.2.0 이후의 호스트 업데이터는 다음 업데이트 때 옮기고 `application.yaml`의 그 한 줄을 바꿉니다. **업데이트** 화면에서 18.1 릴리스로부터 올리는 업데이트는 이전 업데이터가 실행하므로 옮기지 않습니다. 설치는 다음 업데이트나 설치기 실행 전까지 이전 폴더로 계속 동작합니다.
- `local.yaml`이 지정한 키 폴더(`ledger.attachments.key-directory`)는 운영자의 것이므로 그대로 둡니다.
- 두 폴더가 모두 있으면 아무것도 옮기지 않고 업데이트가 두 경로를 알리며 멈춥니다. 파일을 비교해 모든 키를 가진 폴더 하나를 설정이 가리키는 위치에 남기고, 다른 하나를 제거한 뒤 다시 업데이트합니다.

옮긴 뒤에는 키 백업 대상을 새 폴더로 바꿉니다.

### 업데이트와 마이그레이션 절차

- 같은 메이저 버전의 업데이트는 **업데이트** 화면에서 검증된 릴리스를 준비합니다. 호스트 설정과 마이그레이션 자격 증명은 [PostgreSQL 스키마 자동 업데이트](installation.ko.md#postgresql-스키마-자동-업데이트)에 따라 구성합니다.
- 대상 릴리스에서 스키마가 바뀌면 얇은 호스트 업데이터가 `ledger-server-tool.jar host-update apply`를 실행해 두 서비스를 중지하고 PostgreSQL 덤프를 만든 뒤 미적용 스키마와 앱 계정 권한을 적용합니다. 처리 결과, 설치 버전, 두 서비스의 상태를 확인합니다.
- 메이저 버전을 올릴 때는 대상 릴리스 노트의 절차를 따릅니다. 새 주 버전은 직전 주 버전의 마지막 릴리스에서만 업그레이드합니다(18.x는 17.0.2, 스키마 버전 `V56`에서: 업그레이드마다 먼저 백업). [업그레이드 경로](compatibility.ko.md#업그레이드-경로)를 참조합니다. 1.x 설치는 업그레이드할 수 없습니다.
- 행을 새 구조로 옮기는 스키마 버전을 적용하기 전에 `migrate`는 읽기 전용 데이터 점검을 실행합니다. 그 버전이 버리거나 다른 프로젝트를 가리키게 남길 행을 점검이 찾으면 `migrate`는 그 버전을 시작하기 전에 `SCHEMA_DATA_CONFLICT`로 멈추고 아무것도 바꾸지 않습니다. 이 점검이 있는 스키마 버전은 여섯입니다. 예전 릴리스 버전을 마일스톤으로 합치는 버전(`V32`, 12.x 데이터베이스에서 올릴 때), 마일스톤 연결·출시 기준을 같은 프로젝트의 마일스톤에만 묶는 버전(`V33`), 마일스톤에 순서를 주고 출시 기준에는 마일스톤 ID만 남기는 버전(`V36`), 마일스톤의 시험 계획을 마일스톤에 연결되는 프로젝트의 시험 케이스로 다시 만드는 버전(`V56`, 17.x의 `migrate`가 적용), 시험 케이스의 별칭을 그 프로젝트로 묶고 종류·제목·목적이 공백만이 아니도록 요구하는 버전(`V59`), 시험 케이스의 태그를 이름이 200자까지인 프로젝트의 기록으로 만드는 버전(`V64`)입니다. 이 릴리스로의 업그레이드는 `V56`에서 시작하므로 이 가운데 그 데이터에 실행되는 것은 `V59`와 `V64`뿐이며, 나머지는 [업그레이드 경로](compatibility.ko.md#업그레이드-경로)의 릴리스에서 실행됩니다. 이 릴리스의 첫 버전인 `V57`을 적용하기 전에 `migrate`는 17.x의 `migrate`가 끝났는지도 확인합니다. 아직 번호가 없는 시험 케이스가 있으면 `UPGRADE_UNFINISHED`로 멈추고 아무것도 바꾸지 않습니다.
  점검부터 그 버전이 끝날 때까지 `migrate`는 점검이 읽는 테이블에 쓰기를 막는 잠금을 걸므로, 아직 돌고 있는 서비스가 그 사이에 행을 넣을 수 없고 그 버전이 끝나기를 기다립니다.
- 12.x 데이터베이스는 `V32`를 적용하는 14.2.2의 `migrate`를 거쳐 이 릴리스에 옵니다([업그레이드 경로](compatibility.ko.md#업그레이드-경로) 참조). 다음 항목은 그 단계를 설명합니다.
- 다른 프로젝트나 다른 이름이 함께 쓰는 12.x 버전 ID는 충돌이 아닙니다. `migrate`는 `V32` 직전에 같은 단계 안에서 그런 버전마다 고유 ID(프로젝트·이전 ID·이름에서 만들므로 같은 데이터는 언제나 같은 ID)를 주고 연결도 함께 옮겨, 모든 프로젝트의 모든 버전 이름이 연결과 함께 마일스톤이 되게 합니다. 이전 ID는 `V32`가 남기는 버전(첫 프로젝트, 그 안의 첫 이름)이 그대로 씁니다. 새 ID마다 프로젝트·이름·이전 ID를 `migrate` 로그에 남깁니다.
- 자기 마일스톤이 아닌 다른 버전에 걸린 미해결 12.x 출시 기준 연결이 남아 있는 데이터베이스는 `V56`(`17.0.2`)보다 낮으므로, 이 릴리스가 아무것도 바꾸기 전에 `UPGRADE_PATH_REFUSED`로 거부합니다. [업그레이드 경로](compatibility.ko.md#업그레이드-경로)에서 14.2.2를 거치는 동안 그 연결을 정리합니다. 연결을 기록한 이력 행은 장부에 남습니다.
- 스키마 파일을 적용한 뒤 `migrate`는 이름으로 찾을 수 없는 형태(앞뒤 공백, 공백만, 100자 초과)로 넘어온 마일스톤 이름을 이름으로 찾을 수 있는 고유한 이름으로 바꿉니다. 이름의 앞뒤 공백을 없애고 길이를 줄이며, 같은 프로젝트의 다른 마일스톤이 이미 그 이름을 쓰면 ` (2)`, ` (3)`처럼 번호를 붙입니다. `migrate`는 바꾼 이름을 하나씩 출력하고, 마일스톤 ID와 이전 이름을 담아 소유자 감사 기록에 `MILESTONE_RENAMED`로 남깁니다. `migrate`를 다시 실행하면 아무 이름도 바꾸지 않습니다.
- 이어서 `migrate`는 아직 순서가 없는 마일스톤에 순서를 매깁니다(14.x에서 올리면 모든 마일스톤이 임시 순서를 받습니다). 프로젝트마다 장부에 남은 기록으로 알 수 있는 만큼 마일스톤을 만든 순서대로 1부터 n까지 매깁니다. 마일스톤을 만든 배치 쓰기의 저장된 응답은 정확한 기록이고, 그것이 없으면 현재 이름으로 항목을 연결한 가장 이른 기록을 씁니다. 그런 기록이 없는 마일스톤(관리 웹에서 만들고 연결하지 않은 것, 예전 릴리스에서 넘어온 것, 마지막 기록 뒤에 이름을 바꾼 것)은 맨 앞에 두며, 숫자는 값으로 비교하는 이름순으로 둡니다. `migrate`는 프로젝트마다 매긴 수를 출력합니다. 읽을 수 없는 이력 행이나 저장된 배치 응답이 있으면 `migrate`는 그 프로젝트에 순서를 매기기 전에 `INTEGRITY_VIOLATION`으로 멈추며, 어떤 기록도 건너뛰지 않습니다. 프로젝트마다 한 트랜잭션으로 매기므로 `migrate`가 중간에 멈추면 다음 실행이 나머지를 매기고, 남은 것이 없으면 아무것도 바꾸지 않습니다. 순서가 틀리면 에이전트가 `ledger_batch`(`op=milestone`, `move_before_id`, `move_after_id`, `move_to`)로 마일스톤을 옮길 수 있습니다.
- `V72`는 출시 기준의 표와 권한 `criterion_create`·`criterion_update`를 없앱니다. 출시 기준의 이력 행은 장부에 남아 `ledger_history`와 **이력** 화면에서 읽을 수 있습니다.
- 스키마 버전이 추가한 테이블은 `migrate`가 앱 계정에 권한을 다시 줄 때까지 권한이 없습니다. `migrate`를 `--app-account`와 함께 실행합니다. 권한을 주기 전에 시작한 서버는 시작 검사에서 `SCHEMA_TABLE_NOT_GRANTED`로 멈춥니다. 시작 검사는 앱 계정 권한에 들어 있는 모든 테이블을 읽어 봅니다.
- 12.x 데이터베이스를 13.0.0~14.0.0으로 올렸다면 그 릴리스는 데이터 점검 없이 `V32`를 실행했습니다. 그 업그레이드에서 행이 빠졌는지 확인하려면 업그레이드 전 백업을 격리된 데이터베이스에 복구하고 14.2.2의 `ledger-cli migrate`를 그 데이터베이스에 실행합니다(이 릴리스는 12.x 데이터베이스를 `UPGRADE_PATH_REFUSED`로 거부합니다). `V32`에서 `SCHEMA_DATA_CONFLICT`로 멈추면 점검이 가리킨 행은 장부로 옮겨지지 않은 것입니다. 필요한 내용은 그 백업에서 직접 복구합니다.

## 백업과 복구

인스턴스 백업은 서로 떨어뜨려 보관하는 두 부분으로 이루어집니다. 첨부 파일은 `ledger.attachments.key-directory`의 키로 암호화되므로, 파일과 그 키를 함께 담은 사본은 손에 넣은 누구나 읽을 수 있습니다. 키를 별도 백업에 두면 백업 하나를 잃거나 도난당해도 첨부가 드러나지 않습니다.

- **데이터 백업.** 데이터베이스, 첨부 폴더(`ledger.attachments.directory`), 인스턴스 기동에 필요한 설정과 비밀 값을 일관되게 백업하되, 첨부 키 폴더와 OAuth 서명 키 폴더(`ledger.mcp.oauth.key-directory`)는 넣지 않습니다. 서명 키는 백업할 필요가 없습니다. 폴더에 키가 없으면 서버가 시작할 때 새 키를 만들고, 데이터베이스의 공개 키가 이미 발급한 토큰을 계속 검증하므로 연결이 이어집니다. 데이터베이스를 담은 어떤 백업에도 서명 키 폴더를 넣지 않습니다. 설치기는 키 폴더를 설정 폴더와 데이터 폴더 밖(Linux `/var/lib/<name>.attachment-keys`, Windows `<home>/attachment-keys`)에 두므로 두 폴더 중 어느 것을 복사해도 키가 들어가지 않습니다. 그 위의 전체(`/var/lib`, Windows 홈)를 복사하면 들어갑니다. 설정 폴더에서는 정확히 `application.yaml`, `mcp.yaml`, `admin.yaml`, `local.yaml`과 `secrets`, `drivers`, `driver-state` 폴더만 백업합니다. `update` 폴더에는 준비 중인 업데이트만 있으며 시작에 필요하지 않습니다. 쓰기를 멈춘 상태에서 백업하거나 같은 시점의 일관된 사본을 확보할 수 있는 방식을 사용합니다. 설치 버전, 스키마 버전, `ledger.attachments.active-key-id` 값(설정 폴더의 `local.yaml`에 있음)을 백업과 함께 기록합니다. 이 값은 키가 아니라 키 id입니다.
- **키 백업.** 첨부 키 폴더(키마다 키 id를 이름으로 하는 32바이트 파일 하나)를 별도의 접근 통제를 갖춘 별도 매체에 복사합니다. 저장 위치와 자격 증명이 다르고, 키를 복원하는 사람만 읽을 수 있어야 합니다. 키 폴더를 데이터베이스나 첨부 파일과 같은 백업 세트, 압축 파일, 매체에 넣지 않습니다.
- **암호화.** 두 백업을 모두 저장 시 암호화하고, 키 백업을 복호화하는 비밀 값은 데이터 백업과 떨어뜨려 둡니다. 호스트의 디스크도 암호화합니다. 호스트 디스크의 사본에는 키 폴더도 데이터와 함께 들어 있으며, 이를 보호하는 것은 디스크 암호화뿐입니다.
- **키 변경.** `ledger-server-tool attachments-key-create` 뒤에는 `active-key-id`를 새 키로 바꾸기 전에 새 키 파일을 키 백업에 복사합니다. 그러지 않으면 백업된 어떤 키로도 읽을 수 없는 파일이 데이터 백업에 담길 수 있습니다. 보관 중인 데이터 백업 중 어느 하나라도 어떤 키로 쓴 파일을 담고 있으면, `attachments-rekey`로 현재 파일을 다른 키로 다시 쓴 뒤에도 그 키 파일을 키 백업에 남깁니다.

스키마 업데이트가 만드는 덤프는 데이터베이스만 담습니다. 첨부 폴더는 데이터 백업에, 키 폴더는 키 백업에 포함합니다.

복구에는 두 부분이 모두 필요합니다.

1. 호환되는 실행 파일과 설정(`ledger.attachments.active-key-id`가 든 `local.yaml` 포함)을 갖춘 격리 인스턴스에 데이터 백업을 복구합니다.
2. 별도 매체의 키 백업을 `ledger.attachments.key-directory`에 복구하고, 설치기가 그 폴더에 주는 것과 같은 권한을 둡니다([설치](installation.ko.md) 참고). 활성 키와 복구한 첨부가 쓰는 모든 키가 있어야 합니다.
   Windows에서는 복원한 파일에 서비스의 권한이 따라오지 않습니다. 관리자 권한 창에서 설치 때의 옵션과 `application.yaml`의 계정에 맞는
   `--service-account=<account>`(`VIRTUAL_SERVICE`면 `virtual`)에 `--regrant`를 더해 `prepare-host`를 실행하면 설치의 모든 파일 권한을 서비스
   계정에 다시 줍니다. 두 서비스가 등록되어 있어야 합니다.
   복원한 파일에 jar 폴더가 들어 있으면 시작하기 전에 설치기나 `prepare-host`를 실행합니다(Windows에서는 위의 명령이 그 일을 합니다).
   서비스의 인자 파일이 복원한 jar를 가리키게 됩니다([설치](installation.ko.md#서버가-시작하는-방식) 참고).
3. 두 서비스를 시작합니다. 키 파일이 없으면 시작이 `ARTIFACT_KEY_MISSING`으로 멈추고 키 id를 알립니다(키는 알리지 않습니다). 그 파일을 키 백업에서 복구하고 다시 시작합니다.
4. `ledger-server-tool attachments-check`를 실행합니다.

확인: 두 서비스가 기동하고 복구한 기록을 읽을 수 있는지, `attachments-check`가 누락·손상 0건을 알리는지 확인합니다. [첨부 저장소와 점검](mcp.ko.md#첨부)

## 장애 진단

| 증상 | 확인할 내용 |
|---|---|
| 공개 주소가 `502` 또는 `503`을 반환 | 서버에서 직접 조회한 상태 확인 결과와 공개 경로를 비교합니다. 서버가 정상이면 역방향 프록시나 터널을 확인합니다. 서버에서도 실패하면 서비스 로그, PostgreSQL 상태, 디스크 여유를 확인합니다. |
| 업데이트가 `RECOVERY_REQUIRED`로 표시 | `.schema-update-in-progress`에서 백업 위치와 대상 버전을 확인합니다. 백업 폴더의 `backup.log`와 `migration.log`를 확인한 뒤 마이그레이션을 완료하거나 서로 맞는 데이터베이스와 JAR로 복구합니다. 서비스와 스키마 버전이 일치할 때 표식을 정리합니다. |
| Windows의 `18.1.0`부터 `18.3.0`까지에서 서비스를 `LocalService`(기본값)나 `NetworkService`로 실행할 때 MCP 서버가 시작하지 않고 설치기가 상태 확인에서 실패 | 서비스 계정이 설치 폴더의 목록을 읽지 못합니다. `18.3.1` 이상의 설치기를 같은 옵션으로 다시 실행합니다. 자동 업데이트만으로는 고쳐지지 않습니다. [18.3.1의 노트](release-notes/18.3.1.md)를 참고합니다. |
| 설치기가 실패하며 데이터베이스 스키마가 올라갔을 수 있다고 알림 | 릴리스에 새 스키마 파일이 있고 `setup`이나 그 뒤의 단계가 실패해 이전 프로그램으로 되돌리지 않은 상태입니다. 새 프로그램이 설치되어 있고 두 서비스는 멈춰 있습니다. 실패한 단계의 메시지를 읽고 원인을 고친 뒤, 같은 옵션으로 설치기를 다시 실행합니다. 이전 버전으로 돌아가려면 업그레이드 전에 만든 데이터베이스 백업을 복구하고 이전 릴리스를 설치합니다. |
| `migrate`가 `SCHEMA_DATA_CONFLICT`로 멈춤 | 메시지에 스키마 버전, 행을 찾은 점검, 행 수가 나옵니다. 아무것도 바뀌지 않았습니다. 데이터베이스를 백업합니다. `V32`(14.2.2의 `migrate`가 적용)이면 12.x 테이블에서 점검이 가리킨 행을 고칩니다. 프로젝트·ID·이름이 없는 버전은 채우거나 지우며, 버전 이름마다 설명을 하나만 남기고, V32가 옮길 수 없는 대상을 가리키는 연결과 보관 표시는 지우거나 고칩니다. 자기 마일스톤이 아닌 버전에 연결된 출시 기준은 14.2.2를 거칠 때 해당 버전의 릴리스 노트를 따릅니다([업데이트와 마이그레이션](#업데이트와-마이그레이션)). `V33`이면 다른 프로젝트의 마일스톤을 가리키는 연결과 출시 기준마다 지울지, 같은 프로젝트의 마일스톤으로 바꿀지 정합니다. `V36`이면 마일스톤이 없는 출시 기준에 같은 프로젝트의 마일스톤을 주거나 지우고, 각 기준에 같은 마일스톤의 다른 기준이 쓰지 않는 코드를 줍니다. `V56`(17.0.2의 `migrate`가 적용)이면 17.0 이전 시험 테이블에서 점검이 가리킨 행을 고칩니다. 키가 공백인 시험 케이스에는 키를 주거나 지우고, 없는 프로젝트의 시험 케이스는 지웁니다. 다른 프로젝트의 마일스톤을 가리키는 계획 머리·실행·면제와, 다른 프로젝트의 시험 케이스를 가리키는 계획 구성원·범위 구성원·케이스 상태·면제는 지우거나 같은 프로젝트의 마일스톤이나 시험 케이스를 가리키게 고칩니다. 게시하지 않은 계획 판(`HELD`, `STAGING`)은 충돌이 아니며 `V56`이 버립니다. 17.0.2의 `migrate`는 `HELD` 판의 수만 로그에 남기므로, `STAGING` 판의 수를 알아야 하면 그 단계 전에 `test_plan_rev`에서 직접 셉니다. `V59`이면 다른 프로젝트의 시험 케이스를 가리키는 별칭을 지우거나 같은 프로젝트의 시험 케이스를 가리키게 고치고, 종류·제목·목적이 공백뿐인 시험 케이스에 실제 값을 줍니다. `V64`이면 200자가 넘는 태그를 줄이되, 시험 케이스의 글(`test_case.case_tags`)과 그 태그를 가리키는 `TAG` 선택자(`test_selector.pattern`)를 똑같이 고칩니다. 그런 다음 `migrate`를 다시 실행합니다. |
| `migrate`가 `ATTRIBUTE_NAMES_TAKEN`(로그에서는 `SCHEMA_ATTRIBUTE_NAME_TAKEN`)으로 멈춤 | 장부에 직접 만든 프로젝트 속성 중 `coverage_line_min`, `coverage_branch_min`, `coverage_gate`라는 이름이 있는데 이 릴리스가 같은 이름의 속성을 추가합니다. 메시지에 그 이름이 나옵니다. 아무것도 바뀌지 않았습니다. 두 서비스를 멈추고 데이터베이스를 백업한 뒤, 이름이 나온 속성마다 DDL 계정으로 장부 스키마에서 한 데이터베이스 트랜잭션 안에 다음을 실행합니다. `<old>`는 메시지의 속성 이름, `<new>`는 비어 있는 이름(영문 소문자로 시작하고 뒤에 소문자·숫자·`_`를 29자까지)입니다: `INSERT INTO project_attr_def (attr_name, name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag, system_flag, max_count, default_val, show_when, sort_order, state, version, created_by, created_at) SELECT '<new>', name_ko, name_en, val_type, code_group, multi_use, main_use, required_flag, system_flag, max_count, default_val, show_when, sort_order, state, version, created_by, created_at FROM project_attr_def WHERE attr_name = '<old>'; UPDATE project_attr SET attr_name = '<new>' WHERE attr_name = '<old>'; UPDATE project_attr_def SET show_when = '<new>' WHERE show_when = '<old>'; DELETE FROM project_attr_def WHERE attr_name = '<old>';`. 추가 전용 `history`에는 옛 이름이 그대로 남습니다. 그런 다음 `migrate`를 다시 실행합니다. |
| 17.0.2나 그 이전 릴리스의 `migrate`가 `V52`에서 `SCHEMA_MIGRATION_FAILED`로 멈춤 | `common_code`에 사용자 정의 `RELATION_KIND` 코드 `issue_rule`이 있는지 확인합니다. `V52`는 검사 `ck_cc_no_issue_rule`로 그 이름을 예약하며 데이터 점검이 없으므로, 그런 코드가 있으면 `SCHEMA_DATA_CONFLICT`로 멈추는 대신 그 버전이 실패하고 되돌려집니다. 한 데이터베이스 트랜잭션 안에서 코드 이름을 바꿉니다: 기존 `issue_rule` 행의 모든 열을 새 코드로 복사해 `common_code`에 넣고, 일치하는 `project_attr` 행이 있으면 한 문장에서 `val_code`와 `val_key`를 함께 새 코드로 바꾼 뒤, `issue_relation`의 `relation_kind`를 새 코드로 갱신하고, `common_code`에서 옛 `issue_rule` 행을 삭제한 다음 커밋합니다(추가 전용 `history`에는 옛 코드 값이 그대로 남습니다). 그런 다음 `migrate`를 다시 실행합니다. |
| `migrate`가 `UPGRADE_PATH_REFUSED`로 멈춤 | 장부 데이터가 있는 데이터베이스가 직전 주 버전의 마지막 릴리스(`17.0.2`, `V56`) 스키마 버전보다 낮습니다. 메시지에 그 스키마 버전과 릴리스가 나옵니다. 아무것도 바뀌지 않았습니다. 데이터베이스를 백업하고 그 릴리스를 설치해 그 `migrate`를 한 번 실행한 뒤, 이 릴리스를 설치하고 `migrate`를 다시 실행합니다. [업그레이드 경로](compatibility.ko.md#업그레이드-경로)를 참고합니다. |
| `migrate`가 `UPGRADE_UNFINISHED`(로그에서는 `SCHEMA_UPGRADE_UNFINISHED`)로 멈춤 | 데이터베이스가 `V56`이고 아직 번호를 받지 못한 시험 케이스가 있습니다. `17.0.2`의 `migrate`가 중간에 멈춘 것입니다. 메시지에 그 수와 릴리스가 나옵니다. 아무것도 바뀌지 않았습니다. 데이터베이스를 백업하고 `17.0.2`를 설치해 그 `ledger-cli migrate`를 끝까지 실행한 뒤, 이 릴리스를 설치하고 `migrate`를 다시 실행합니다. [업그레이드 경로](compatibility.ko.md#업그레이드-경로)를 참고합니다. |
| 서비스나 `ledger-server-tool` 명령이 `DATABASE_VERSION_TOO_OLD`로 멈춤 | PostgreSQL 서버가 18보다 낮은 버전입니다. 메시지에 서버의 버전이 나오며, 데이터베이스는 바뀌지 않았습니다. 설치기는 실패한 `driver-register`나 `setup` 단계 아래에 이 메시지를 보여 줍니다. 데이터베이스를 백업하고 `pg_upgrade`나 덤프와 복원으로 서버를 PostgreSQL 18 이상으로 올린 뒤, 명령을 다시 실행하거나 서비스를 다시 시작합니다. |
| 서비스가 시작할 때 `SCHEMA_TABLE_NOT_GRANTED`로 멈춤 | 메시지가 가리키는 테이블은 스키마 버전이 추가했거나 다시 만든 테이블이며 앱 계정이 아직 읽을 수 없습니다. `ledger-server-tool migrate --app-account=<account>`를 실행한 뒤 서비스를 다시 시작합니다. |
| 서비스나 소유자 명령이 `SCHEMA_NOT_USABLE`로 멈춤 | 메시지에 계정과 스키마가 나옵니다. 스키마와 그 이력은 있지만 그 계정이 스키마를 쓸 수 없습니다(예: 권한을 복구하지 않은 복원, 권한 회수). `ledger-server-tool migrate --app-account=<account>`를 실행해 스키마 사용 권한과 표 권한을 주고, 첫 설정이 끝나지 않았다면 `ledger-server-tool setup`을 다시 실행한 뒤 서비스를 다시 시작합니다. |
| 서비스가 `SCHEMA_PENDING`을 보고 | 설치한 실행 파일 버전과 마이그레이션 이력을 확인합니다. 해당 릴리스의 문서에 따라 스키마 소유자 계정으로 마이그레이션하고 앱 계정 권한을 적용합니다. 적용된 스크립트와 체크섬은 보존합니다. |
| 읽기·쓰기나 `ledger_whoami`가 `HOST_ATTESTATION_REQUIRED`로 거절됨 | [에이전트 연결 확인](client-hooks.ko.md#연결-확인) 단계에 따라 훅 동작과 세션 식별을 확인합니다. |
| 읽기·쓰기나 `ledger_whoami`가 `ATTESTATION_SIGNATURE_INVALID` 또는 `ATTESTATION_UNSIGNED`로 거절됨 | 클라이언트 PC의 호스트 키가 이 서버에 등록되지 않았거나, 폐기되었거나, 다른 서버 이름으로 만든 키이거나, 옛 훅이 평문 작성자를 보낸 경우입니다. `host-key-list`를 훅 명령 `host-key <server>`의 출력과 비교하고 [에이전트 연결 확인](client-hooks.ko.md#연결-확인) 단계를 따릅니다. |
| 읽기·쓰기나 `ledger_whoami`가 `CLIENT_VERSION_UNSUPPORTED`로 거절됨 | 그 PC의 클라이언트 훅과 서버의 주 버전이 다릅니다. 메시지에 두 버전이 나옵니다. 그 PC에 서버와 같은 주 버전 릴리스의 클라이언트 훅을 설치하고 새 세션을 시작합니다. [호환성](compatibility.ko.md#클라이언트와-서버)을 참고합니다. |
| `ledger-cli attachments-upload`, `attachments-download`, `mcp-check`가 `CLIENT_VERSION_UNSUPPORTED`로 멈춤 | 그 `ledger-cli`와 서버의 주 버전이 다릅니다. 메시지에 두 버전이 나옵니다(서버가 버전을 알리지 않으면 `-`). 서버와 같은 주 버전 릴리스의 `ledger-cli`를 설치하거나(훅 설치 프로그램이 설치합니다) 서버를 먼저 업그레이드합니다. [호환성](compatibility.ko.md#클라이언트와-서버)을 참고합니다. |
| MCP 서버가 `OAUTH_SIGNING_KEY_UNUSABLE`, `OAUTH_KEY_STORAGE_UNSAFE`, `OAUTH_KEY_STORAGE_IO_ERROR`로 멈춤 | OAuth 서명 키 폴더나 키 파일을 쓸 수 없습니다. [OAuth 문제 해결 표](remote-mcp-clients.ko.md#문제-해결)를 따르고, 쓸 수 없는 키 파일은 폴더 밖으로 옮깁니다. 남은 키가 없으면 다음 시작에서 새 키를 만듭니다. |
| 원격 OAuth 클라이언트가 연결하지 못하거나 호출이 `401` 또는 `403`으로 응답 | [OAuth 문제 해결 표](remote-mcp-clients.ko.md#문제-해결)를 따릅니다. |
| 읽기나 쓰기가 `SESSION_NOT_GRANTED`로 거절됨 | **세션 권한**에서 실제 호스트·세션 ID, 대상 프로젝트, 필요한 권한(`read` 또는 쓰기·검수 권한)과 만료를 확인합니다. |

Linux에서는 `journalctl -u veridger.service -u veridger-admin.service -u veridger-updater.service -n 100`과 `df -h /run /opt/veridger`로 로그와 여유 공간을 확인합니다. Windows에서는 인스턴스 `logs` 폴더의 WinSW 로그를 확인합니다. 공유하는 장애 기록에서는 비밀 값과 세션 ID를 제외합니다.
