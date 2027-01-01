# Veridger 작업 지침

## 장부에 작업 등록

- 대상 마일스톤이 정해진 명세·이슈·작업은 등록할 때 마일스톤을 연결한다. `ledger_projects`의 `include_milestones=true`로 활성 마일스톤명을 확인하고 `ledger_*_save` 또는 `ledger_batch`의 `save`에 `milestone`을 지정한다.
- 마일스톤 등록과 기존 항목 연결에는 `ledger_batch`의 `op=milestone`을 사용한다. 릴리스 후보를 확정하기 전에는 장부의 예정 마일스톤과 공개 릴리스 태그를 구분한다.
- 고위험 운영 배포·스키마 마이그레이션·복구·서명 키 교체 작업은 실제 호스트 변경에 착수하기 **전에** 장부에 작업을 등록하고 대상 마일스톤에 연결한 뒤 진행 중(`ACTIVE`)으로 전환한다. 작업 등록·착수·산출물·검증 기록은 실제 실행 시계열과 일치해야 하며, 사전 등록 없이 운영 변경을 선행한 뒤 사후에 장부 작업을 소급 등록하지 않는다.

## 브랜치와 개발

- Gitflow를 사용한다. `main`과 `develop`을 상시 운영한다. `main`은 공개 릴리스 이력, `develop`은 검증한 변경의 통합 브랜치다.
- 작업은 아래 순서로 한다. 별도 통합 브랜치나 후보 브랜치 같은 중간 단계를 만들지 않는다.
  1. 작업마다 `fix/*`, `feature/*` 등 목적에 맞는 브랜치를 `develop`의 기준 커밋에서 만들고, `git worktree`로 작업 트리를 따로 둔다.
  2. 끝난 작업 브랜치를 로컬 `develop`에 서명 병합 커밋(`git merge --no-ff -S`)으로 합친다.
  3. 로컬 `develop`의 병합 커밋과 트리가 같은 커밋을 CI에서 아래 개발 검증(테스트, 커버리지, SonarQube)으로 한 번에 확인한다.
  4. 실패한 항목은 해당 작업 브랜치에서 고치고 1부터 다시 한다. 로컬 `develop`은 기준 커밋에서 고친 브랜치들로 다시 쌓는다.
- 원격 `develop`에는 CI 검증을 통과한 트리의 커밋을 한 번 푸시한다. 푸시 전 로컬 이력은 다시 쌓을 수 있고, 원격에 올린 이력은 강제 푸시하거나 재작성하지 않는다. `develop`은 PR 없이 서명 커밋을 요구한다.
- git 도구를 활용한다. `git merge-tree --write-tree`로 브랜치 간 충돌을 미리 보고, `rerere`로 같은 충돌 해결을 재사용하며, 실패한 병합은 `git bisect run`으로 찾는다. 트리가 같으면(`HEAD^{tree}`) 검증을 반복하지 않는다.
- 통합을 마친 작업 브랜치와 작업 트리는 병합을 확인한 뒤 로컬과 원격에서 정리한다.
- PR은 `main`으로 가는 릴리스·핫픽스 병합에 쓴다. PR을 검토 준비 상태로 전환하면 `repository-checks.yml`이 최신 커밋의 Ubuntu·Windows 테스트와 `release/*`·`hotfix/*` 대상 이중 OS SonarQube(`veridger-release`) 검증을 함께 실행한다. 검증을 시작한 뒤 추가 커밋을 올렸다면 PR을 초안으로 전환한 후 다시 검토 준비 상태로 전환하고, 현재 커밋의 양 OS 테스트와 SonarQube 검증을 확인한 뒤 병합한다.
- 테스트의 첫째 원칙은 멱등성이다. 같은 코드에서는 몇 번을, 어떤 순서로, 몇 개를 동시에, 하나만 골라 돌려도 결과가 같아야 한다. 각 테스트는 필요한 상태를 스스로 만들고, 다른 테스트가 남긴 것을 읽지 않으며, 함께 쓰는 것을 바꿨으면 되돌린다. 실행 순서를 정하는 `@Order`·`@TestMethodOrder`를 쓰지 않는다. 차례가 뜻인 흐름은 테스트 하나로 쓴다. 다시 돌려 통과한 것은 통과로 치지 않고 원인을 고친다.
- 새 동작을 추가하거나 기존 동작을 변경하기 전에 필요한 테스트를 정한다. 정상 흐름과 영향받는 경계·실패 조건의 테스트를 구현과 함께 추가한다. 결함 수정에는 기존 코드에서 실패하고 수정 후 통과하는 회귀 테스트를 넣는다.
- 릴리스를 막는 시험 조건은 목적 시험이다. 정한 목적마다 설치한 제품을 띄워 끝까지 도는 시험이 있고 모두 통과해야 한다. 이 시험은 `ledger-system-test`의 `org.veridger.system.purpose`에 있고 `check`가 실행하며, 시험이 없는 목적이 있으면 실패한다. 커버리지는 SonarQube 서버의 Quality Gate가 정한 80%를 최저선으로 두며, 이 값을 넘긴 것을 릴리스해도 된다는 근거로 삼지 않는다. 릴리스 보고에는 목적별로 확인한 결과, 확인하지 못한 목적, 남은 위험을 적는다.
- 개발 SonarQube 분석은 로컬 `develop`의 병합 커밋과 트리가 같은 커밋에서 기존 `veridger` 프로젝트로 실행한다. 품질 기준은 필수 요건이다. 전체 코드와 신규 코드 중복 줄은 각각 1% 미만이어야 하고, 미해결 보안·신뢰성·유지관리성 이슈와 검토 대기 보안 핫스팟은 각각 0건이어야 한다. 이 기준은 `.github/scripts/sonar_quality_criteria.py`가 판정하는 기준과 같다. 분석 커밋과 두 범위의 커버리지·중복률을 함께 기록한다.
- 개발 검증은 CI가 한다. 작업 브랜치를 푸시하고 `gh workflow run repository-checks.yml --ref <브랜치>`로 실행하면 Ubuntu·Windows 테스트, 장부 시험 목록 동기화와 결과 게시, 두 OS 커버리지를 합산한 `veridger` 분석과 품질 기준 판정을 한 번에 한다. 브랜치 푸시로는 자동 실행되지 않는다. 여러 작업 브랜치를 합칠 때는 마지막 작업 브랜치에 로컬 `develop`을 먼저 병합해 그 트리를 검증한다. 검증한 트리와 같은 병합 커밋이나 `develop`에서는 다시 실행하지 않는다. 로컬 전체 실행과 수동 결과 업로드는 하지 않는다.
- CI의 장부 게시는 양 OS 묶음의 결과를 실행 하나로 합쳐 올린다. 시험 묶음이나 라이선스 검사가 실패해도 다른 것은 끝까지 돌아 한 번의 실행이 모든 실패를 보여 주며, 게시는 모든 묶음이 끝난 뒤 성공·실패와 관계없이 하고 취소한 실행에서는 하지 않는다. 마일스톤은 저장소 변수 `VERIDGER_MILESTONE`, 없으면 `gradle.properties`의 `version`이며, 이미 공개한 판이면 게시가 실패한다. CI 업로드 토큰은 시험 목록을 동기화할 수 없다. 수동 실행(`workflow_dispatch`)은 게시에 앞서 그 실행의 OIDC 토큰(프로젝트의 OIDC 신뢰 정책)으로 시험 목록을 동기화하고, PR 실행은 게시만 한다. 마일스톤에 연결되지 않은 케이스가 있어 게시가 거부되면, 케이스를 연결하거나 수동 실행으로 동기화한 뒤 하루 안에 실패한 작업만 다시 실행한다.
- 로컬 실행은 필요한 때(CI를 쓸 수 없거나 실패 원인을 좁힐 때)만 한다. 로컬 분석은 분석할 커밋을 체크아웃하고 로컬 PostgreSQL 테스트 설정과 `SONAR_HOST_URL` 환경 변수를 준비한 뒤 실행한다. 로컬 SonarQube 인증은 `SONAR_TOKEN` 환경 변수 또는 저장소 밖 토큰 파일을 지정하는 Gradle 속성 `sonar.token-file`을 사용한다.
- 공개 저장소 커밋 메시지와 브랜치 이름에는 내부 장부·감사·시험 카탈로그 추적 ID나 로컬 경로를 넣지 않는다. 로컬 커밋 시 `.github/scripts/commit_hygiene.py`를 자동 실행하려면 `git config core.hooksPath .githooks`를 설정한다.
- `.python-version`에 지정한 버전으로 Python 가상 환경을 만들고 `python -m pip install --require-hashes -r .github/scripts/coverage-requirements.txt`를 한 번 실행한다. 분석 전에 Java와 Python 테스트 보고서를 함께 만든다.

  ```powershell
  .\gradlew.bat --no-daemon --continue clean check jacocoAggregateReport
  if ($LASTEXITCODE -ne 0) { throw '테스트 또는 JaCoCo 보고서 생성 실패' }
  python -B -W error::DeprecationWarning -W error::PendingDeprecationWarning -m coverage run --data-file=build/.coverage-badges --branch --include=.github/scripts/sonar_badges.py,.github/scripts/release_notes_links.py,.github/scripts/commit_hygiene.py,.github/scripts/sonar_quality_criteria.py -m unittest discover -s .github/scripts
  if ($LASTEXITCODE -ne 0) { throw '배지 테스트 실패' }
  python -B -m coverage xml --data-file=build/.coverage-badges -o build/reports/coverage/sonar-badges.xml
  if ($LASTEXITCODE -ne 0) { throw 'Python 커버리지 보고서 생성 실패' }
  .\gradlew.bat --no-daemon sonar '-Dsonar.qualitygate.wait=true'
  python -B .github/scripts/sonar_quality_criteria.py --project veridger --report-task build/sonar/report-task.txt --revision (git rev-parse HEAD)
  if ($LASTEXITCODE -ne 0) { throw '품질 기준 미달 또는 분석 확인 실패' }
  ```

## 불필요한 검증

- 불필요한 검증은 시간 낭비다. 결과가 어느 쪽이어도 다음에 할 일이 바뀌지 않는 확인은 하지 않는다.
  - 원인과 고칠 내용을 이미 확인했으면 재현하려고 다시 돌리거나 사본을 만들어 먼저 돌려 보지 않는다. 바로 고치고, 고친 자리에서 한 번 확인한다.
  - 조금 고칠 때마다, 또는 영역마다 시험을 돌리지 않는다. 고칠 코드를 모두 고친 뒤 한 번 돌리고, 실패는 모아서 함께 고친다.
  - 이미 통과한 것과 같은 트리를 다시 검증하지 않는다.
  - 프레임워크, 라이브러리, 플랫폼이 하는 일을 확인하지 않는다.
- 결함 수정의 회귀 테스트, 푸시 전 개발 검증, 릴리스와 운영 배포의 관문은 필요한 검증이다. 시간을 줄이려고 빼지 않는다. 하지 않은 확인은 했다고 적지 않는다.

## 호환성

- 호환성 정책은 `docs/compatibility.md`(`docs/compatibility.ko.md`)가 기준이다. 계약을 바꾸는 작업은 그 정책을 따른다.
- 호환성을 깨는 변경은 주 버전에서만 한다. 부 버전은 추가와 지원 중단 예정 표시, 수 버전은 수정만 담는다.
- 없앨 계약은 부 버전에서 `ledger-domain`의 `Deprecations.PRODUCT`에 대체물과 함께 추가하고, 그 릴리스 노트의 `Deprecated`/`지원 중단 예정` 섹션에 적는다. 다음 주 버전에서 항목과 함께 제거한다. 도구 설명·CLI 경고·설정 로그는 이 목록에서 나온다.
- 새 주 버전을 시작할 때 `UpgradePath.CURRENT`를 직전 주 버전 마지막 릴리스와 그 스키마 버전으로 바꾸고 호환성 문서의 업그레이드 경로 표를 함께 고친다.
- 보안 수정과 버그 수정은 최신 부 버전의 수 버전 릴리스로만 낸다. 그때 `SECURITY.md`(`SECURITY.ko.md`)의 지원 버전 표를 맞춘다.

## 릴리스

핫픽스(`main`에서 `hotfix/*`로 분기하는 수 버전 릴리스)는 예외로, 작업과 릴리스 노트의 독립 검수를 기다리지 않고 릴리스·배포한다. 나머지 요건은 그대로다. 작성자가 변경 전체를 읽고, 양 OS 테스트·목적 시험·SonarQube 기준을 통과하며, 마일스톤의 열린 차단 이슈가 0건이어야 한다. 장부는 제때 기록하되 작성자 확인으로 적고, 독립 검수를 했다고 적지 않는다.

1. 이번 릴리스에 포함할 변경을 `develop`에 모은다. 태그(`vX.Y.Z`)를 생성하거나 `release-publish.yml`을 실행하기 전에 반드시 사전 독립 검수 게이트를 통과해야 한다. 반려된 작업이나 명세가 있으면 반려 근거 이슈를 대상 마일스톤에 연결해 모두 수정 산출물과 함께 해결하고 완료 재보고 뒤 독립 검수 승인(`VERIFIED`) 또는 독립 검수가 승인한 처분을 마쳐야 하며, 작성자 자체 보고 상태(`RESOLVED`/`COMPLETED`)만으로는 릴리스를 진행할 수 없다. 직전 릴리스 라인에서 이월된 잔여 차단 이슈를 포함해 장부의 마일스톤 준비도에서 열린 차단 이슈가 0건이고 미검수 반려 항목이 0건임을 확인한다. `develop`에서 `release/vX.Y.Z`를 분기해 버전 번호, 배포·설치 설정, 릴리스 노트를 확정한다. 릴리스 노트(`docs/release-notes/<version>.md`) 또한 태그·발행 전에 공개 보안 위생과 사실 정합성에 대한 독립 검수를 통과해야 한다. MCP 도구 설명의 판본 표기는 빌드 판본을 따르므로 도구별로 판본을 고치지 않는다. 설명 검토는 SHA-256 지문 시험이 실패한 도구만 한다(`docs/mcp.ko.md`의 설명 검토 게이트).
2. 검증할 릴리스 후보를 확정하고 `release/vX.Y.Z` 브랜치를 푸시한 뒤 `main`으로 가는 검토 준비 PR을 연다. `repository-checks.yml`이 한 번의 실행으로 그 커밋의 Ubuntu·Windows 테스트(목적 시험 포함)와 SonarQube Quality Gate를 함께 검증한다. `release-candidate-verification.yml`은 PR 전 수동 검증용 `workflow_dispatch` 전용이며 브랜치 푸시로 자동 실행되지 않으므로, 푸시와 PR 생성이 겹쳐도 같은 커밋의 검증이 중복 실행되지 않는다. 릴리스 분석은 `veridger-release` 프로젝트와 GitHub Actions 시크릿 `SONAR_RELEASE_TOKEN`, `SONAR_HOST_URL`을 사용한다. 릴리스 분석에도 개발 분석과 같은 품질 기준(전체·신규 중복 줄 각 1% 미만, 이슈와 검토 대기 보안 핫스팟 각 0건)을 필수로 적용하며, 워크플로가 `sonar_quality_criteria.py`로 판정한다.
3. 릴리스 후보의 내용이 바뀌면 바뀐 커밋을 다시 검증한다. 릴리스 후보 검증은 저장소를 읽기만 하며 릴리스 브랜치에 커밋하지 않으므로, 검증한 커밋이 PR의 머리로 남는다.
4. 사전 독립 검수 게이트(`VERIFIED`, 열린 차단 이슈 0건. 핫픽스는 위 예외)와 릴리스 후보 CI 검증을 모두 통과한 후보만 PR로 `main`에 병합한다. 병합 결과가 검증한 후보와 동일한지 확인하고 그 소스에서 빌드한 산출물을 태그와 함께 공개한다. 다른 변경이 섞이면 해당 소스를 다시 검증한 뒤 공개한다. 공개 직후 GitHub `publishedAt` 기준 UTC 날짜 검증(`release_notes_links.py --published-at`)과 공개된 릴리스 본문 재조회(인코딩·절단 손상 여부 확인)를 마치고, 장부 마일스톤 설명에 실제 공개 기록을 동기화하며 `main`의 변경을 `develop`에 통합한다.

## 운영 배포 게이트

- 운영 호스트 배포(릴리스 바이너리 적용, 설치기·업데이터 반영, 스키마 마이그레이션)는 사전 독립 감사 승인(`VERIFIED`)을 완료하고 대상 마일스톤 및 이월 차단 결함이 0건이며 필수 CI·품질 게이트를 통과한 산출물에 한해 진행한다. 작성자 자체 보고 상태(`RESOLVED`/`COMPLETED`)만으로는 운영 배포를 실행할 수 없다. 핫픽스는 「릴리스」의 예외를 따른다.
- 고위험 운영 배포·마이그레이션·롤백에 착수하기 전에 장부 작업을 먼저 생성·연결하고 `ACTIVE`로 전환해 시계열 정합성을 유지한다. 배포 후에는 서비스 기동, `/healthz` 응답, 적용된 스키마 버전, 검증 결과를 산출물로 기록하고 독립 검수를 거쳐 종료한다(핫픽스의 배포 작업은 작성자 확인으로 종료한다).

## README 품질 배지

- 병합된 릴리스 후보 커밋의 현재 분석 ID로 Quality Gate 통과를 확인한다. 지표와 SVG를 받기 전후에 최신 SonarQube 분석 ID와 커밋 SHA가 일치하고 대기 중이거나 처리 중인 분석이 없어야 한다. SVG의 표시 값도 조회한 지표와 일치해야 한다. 분석이 완료되지 않았거나 출처를 확인할 수 없으면 기존 배지를 보존한다.

- 배지는 릴리스가 `main`에 병합된 뒤 `main-checks.yml`의 `badges` 작업이 갱신한다. 병합 커밋의 두 번째 부모(병합된 릴리스 후보)가 현재의 유휴 `veridger-release` 분석일 때만, 품질 기준을 다시 통과한 그 분석의 공식 SVG를 `develop`에 커밋한다. 최초 갱신 시 두 README의 상대 경로 참조와 SVG를 한 커밋에 넣는다. `main`에는 다음 릴리스의 PR로 배지가 들어간다.
- 서버 접속 정보나 토큰을 저장소나 로그에 남기지 않는다. 릴리스 분석에는 프로젝트 분석 토큰을 사용하고, 배지 단계에서만 `veridger-release`의 Browse 권한이 있는 User Token을 GitHub Actions 시크릿 `SONAR_RELEASE_BADGE_READ_TOKEN`으로 사용한다.
- GitHub 브랜치 룰셋을 유지한다. 배지 커밋은 GitHub Actions 토큰으로 서명되고, 비교에 쓴 `develop` 커밋이 원격 `develop`의 최신 커밋일 때만 반영한다. 릴리스 브랜치와 `main`에는 배지를 커밋하지 않는다.
