# 개발과 시험

[English](development.md) · [가이드 목차](guide.ko.md)

## 빌드와 시험

모든 시험은 멱등합니다. 같은 코드에서는 몇 번을, 어떤 순서로, 무엇과 동시에, 하나만 골라 돌려도 결과가 같습니다. 시험은 자기가
시작할 상태를 자기 이름의 자료로 스스로 만들고, 자기가 만든 것만 보며, 다른 시험과 함께 쓰는 것을 바꾸면 되돌립니다. 다른 시험의
결과, 지금 시각, 우연, 고정 대기, 앞 실행이 남긴 것에 기대지 않습니다. 어떤 순서에서만 실패하는 시험은 잘못된 시험이며, 다시
돌리지 않고 고칩니다. 저장소 규칙 시험은 시험의 실행 순서를 정하는 것과 바뀌는 시험의 정적 필드를 거부합니다.

빌드에는 JDK 25, Node.js 24(LTS) 이상과 npm, 그리고 Gradle 래퍼가 필요하며, 래퍼가 Gradle을 직접 내려받습니다. Node.js와 npm은
`PATH`에 있는 것을 쓰고 [관리 웹 화면](#관리-웹-화면)을 번들로 만듭니다. npm은 컴퓨터에 설정된 레지스트리에서 패키지를 내려받습니다.

```sh
./gradlew build
```

빌드는 경고를 오류로 보고 컴파일하며, 모든 모듈의 시험을 실행 중인 PostgreSQL(기본값은 `dev/test-db`의 Docker 컨테이너)에서 실행하고(아래 시험 데이터베이스 참조, 내장 데이터베이스는 없으며 빌드가 데이터베이스를
띄우지도 않습니다), JDBC 드라이버, JPA, 마이그레이션 도구, Lombok이
런타임 클래스패스에 없는지 확인합니다. Lombok은 컴파일할 때만 쓰며, 필드에 대입만 하는 생성자, 필드와 이름이 같은 접근자, SLF4J 로거,
유틸리티 클래스의 비공개 생성자를 루트의 `lombok.config` 설정대로 만듭니다. 값 타입에는 레코드를 쓰므로 `@Data`와 `@Value`는 쓰지 않습니다. `ledger-cli`의 문서 시험은 영문·국문 README, 가이드,
릴리스 노트를 코드와 대조합니다.

pytest 어댑터 시험에는 `.github/scripts/pytest-requirements.txt`의 도구를 설치한 Python이 `PATH`에 있어야 합니다. 가상 환경에 `python -m pip install --require-hashes -r .github/scripts/pytest-requirements.txt`로 설치합니다.

`ledger-system-test`의 시스템 시험에도 같은 PostgreSQL과 빌드된 jar가 필요합니다. 이 시험은 설치 명령, `ledger-cli.jar`,
`ledger-mcp-server.jar`, 훅(가벼운 클라이언트와 상주 프로그램)을 각각 별도의 Java 프로세스로 시험 데이터베이스에 대해 실행하므로, 빌드가 시험 전에 jar를 먼저 만듭니다.
`./gradlew build`에 포함되며, `./gradlew :ledger-system-test:systemTest`로 단독 실행할 수 있습니다.

### 시험 묶음

모듈의 시험은 크기별 시험 묶음(suite)으로 나뉩니다. 묶음마다 자기 소스 세트(`src/<suite>/java`)와 같은 이름의 시험 태스크가 있습니다.
`./gradlew check`와 `./gradlew build`는 모든 묶음을 실행하고, `./gradlew test`는 데이터베이스도 다른 프로세스도 쓰지 않는 모든 모듈의 소형 시험만 실행합니다.

| 묶음 | 시험이 쓸 수 있는 것 | 실행 방식 |
|---|---|---|
| `test` | 시험의 JVM과 임시 디렉터리 아래의 파일 | 한 JVM에서 시험 클래스를 동시에 실행합니다. JVM 전체 상태(시스템 속성, 기본 로캘, 루트 로거)를 바꾸는 시험은 `@Isolated`로 표시해 혼자 실행합니다 |
| `integrationTest` | 시험 데이터베이스, Spring 컨텍스트, 루프백 HTTP | 시험 JVM 여러 개가 동시에 돌며, 시험 클래스나 Spring 컨텍스트마다 자기 데이터베이스를 씁니다. `ledger-mcp-server`와 `ledger-client-resident`은 그 대신 한 JVM에서 시험 클래스를 동시에 실행합니다 |
| `processTest` | 자식 프로세스: Java 프로그램, 셸, 헤드리스 브라우저 | 시험이 자기가 띄운 프로세스를 기다리므로, 대부분의 모듈은 한 JVM에서 시험 클래스를 동시에 실행합니다. 제품의 실제 시간 제한을 그대로 지키게 하는 시험에는 `timed` 태그가 있습니다. 클라이언트 훅의 모듈에서 이 시험은 별도 태스크 `timedProcessTest`이며, 이번 실행의 다른 시험 태스크가 모두 끝난 뒤에 혼자 돕니다 |
| `repositoryScanTest` | 텍스트로 읽는 저장소 파일(소스, 빌드 파일, 문서) | 읽는 파일이 바뀔 때만 다시 실행합니다 |
| `systemTest` | 시험 데이터베이스 위에 설치해 프로세스로 띄운 제품의 패키지 jar(`ledger-system-test`), Spring 컨텍스트로 띄운 서버와 프로세스로 띄운 빌드된 클라이언트 훅(`ledger-mcp-server`) | `ledger-system-test`는 한 JVM에서 시험 클래스를 동시에 실행합니다. 시험 클래스는 설치본 하나를 같이 쓰고, `PackagedProductSystemTest`만 자기 설치본을 설치하고 다시 띄우고 멈춥니다. 띄우는 프로그램이 모두 합쳐 메모리를 몇 GB 쓰므로 이번 실행의 다른 시험 태스크가 끝난 뒤에 돕니다. `ledger-mcp-server`는 시험 JVM 하나를 씁니다 |

목적 시험은 `ledger-system-test`의 `org.veridger.system.purpose` 패키지에 있는 시스템 시험입니다. 클래스마다 `Purpose.java`에 적은
제품의 목적 하나를 확인합니다. 세션은 자기가 한 일을 스스로 승인할 수 없고, 증거 없이 다 했다고 보고할 수 없으며, 소유자가 허락한
프로젝트에서 허락한 일만 할 수 있습니다. 실제로 돌려서 통과한 시험만 통과로 인정되고, 규칙을 확인하기 전에는 일을 시작할 수 없으며,
바꾼 것을 이력에서 숨길 수 없습니다. 시험은 제품을 설치하고 MCP 도구, 관리 웹, CLI만 써서 되어야 하는 흐름과 피해 가려는 시도를 함께
확인합니다. 시험이 없는 목적이 있으면 빌드가 실패합니다. 릴리스해도 되는지는 이 시험으로 판단합니다. 코드 커버리지에는 SonarQube 서버의
Quality Gate가 지키는 80%의 최저선만 있으며, 이 값을 넘긴 것은 릴리스해도 된다는 근거가 아닙니다.

서버는 기록된 것만 압니다. 어느 기록에도 남기지 않은 일과 같은 에이전트가 새로 연 세션은 서버에 독립된 일로 보이며, 이를 막는다고
말하는 시험은 없습니다.

실행할 때마다 시험의 순서가 달라서, 순서에 기대는 시험은 CI에서 드러납니다. Gradle은 시험 클래스와 각 클래스의 메서드를 무작위
순서로 실행하고, 시험 태스크마다 씨앗을 시작할 때와 실패한 뒤에 출력합니다. `-Pveridger.test.seed=N`으로 그 순서를 다시 돌립니다.
Vitest는 파일과 시험을 섞고 씨앗을 출력하며, pytest 어댑터 시험과 워크플로 스크립트 시험은 pytest에서 섞입니다. 둘 다
`VERIDGER_TEST_SEED=N`으로 그 순서를 다시 돌립니다. JavaScript 어댑터 시험은 `node --test --test-randomize`로 실행하며, 출력한
씨앗을 `--test-random-seed=N`에 줍니다.

`ledger-arch-checks`의 시험은 모든 모듈의 시험 코드가 다음 규칙을 지키는지 검사합니다.

- 어떤 시험도 시험이나 시험 클래스의 실행 순서를 정하지 않고(JUnit의 `@Order`, `@TestMethodOrder`), 시험의 정적 필드는 바뀌지
  않습니다. JUnit이 채우는 필드(`@TempDir`, `@RegisterExtension`)만 예외입니다.
- 시험은 정해진 시간 대신 조건을 기다립니다. `Thread.sleep` 대신 `ledger-test-platform`의 `Waits`(`until`, `untilOrFail`,
  `holdsFor`, 시험이 흉내 내는 프로그램용 `hang`)를 씁니다.
- JVM 전체 상태(시스템 속성, 기본 시간대나 로캘, 표준 스트림, 보안 제공자, 로거)를 바꾸는 소형 시험은 `@Isolated`나
  `@ResourceLock`으로 표시합니다.
- ArchUnit 규칙에 쓸 클래스는 `ledger-test-platform`의 `ArchitectureRules`(`productionClasses`, `classesWithTests`,
  `classesOf`)에서 가져옵니다. 패키지 트리는 시험 JVM마다 한 번만 읽습니다.

`./gradlew check testTimeSummary`는 시험을 실행한 뒤 모듈·묶음별 시간과 가장 느린 시험 클래스를 출력합니다
(`build/reports/test-times/summary.txt`에도 씁니다). 시험을 실행한 뒤에는 `./gradlew testTimeSummary`만 실행해도 그 실행이 남긴 결과를 요약합니다.

### 장부에 올릴 시험 파일

이 저장소의 시험은 제품이 배포하는 어댑터를 붙여 실행합니다. 그래서 평소처럼 시험을 돌리면 장부가 받는 파일, 곧 어느 시험이 어느
테스트케이스를 확인하는지와 케이스마다의 결과가 남습니다. 시험 실행은 어디로도 보내지 않습니다.

```sh
./gradlew check veridgerTestList veridgerTestResults
```

| `build/veridger`의 파일 | 쓰는 태스크 |
|---|---|
| `java-manifest.ndjson` | `veridgerTestList`. 어떤 시험을 실행했든 모든 모듈과 `build-logic`의 컴파일된 시험에서 만듭니다 |
| `java-results.ndjson` | `veridgerTestResults`. 모듈마다 시험을 실행한 마지막 빌드의 결과를 모읍니다(그 실행의 결과만이며, 다른 시험 태스크의 이전 실행 결과는 넣지 않습니다). 어떤 커밋의 결과로 쓰려면 그 커밋에서 `check`를 먼저 실행합니다 |
| `admin-web-manifest.ndjson`, `admin-web-results.ndjson` | 관리 웹 화면의 시험을 실행하는 `:ledger-admin-web:frontendTest` |
| `js-manifest.ndjson`, `js-results.ndjson` | JavaScript 어댑터의 시험을 실행하는 `:ledger-test-adapter:repositoryScanTest` |
| `python-manifest.ndjson`, `python-results.ndjson` | pytest 어댑터의 시험을 실행하는 같은 태스크 |
| `scripts-manifest.ndjson`, `scripts-results.ndjson` | `.github/scripts`에 있는 Python 스크립트의 시험을 실행하는 같은 태스크 |

JavaScript 리포터를 실제 Jest와 Vitest에서 돌리는 시험은 그 패키지가 필요해서 Gradle 태스크가 실행하지 않습니다. CI가 실행하며, 아래
명령은 `frameworks-*.ndjson` 파일 두 개를 남깁니다. 고정한 판본의 패키지를 `ledger-test-adapter/build` 아래에 설치합니다.

```sh
VERIDGER_MANIFEST_OUT=build/veridger/frameworks-manifest.ndjson \
VERIDGER_RESULTS_OUT=build/veridger/frameworks-results.ndjson VERIDGER_SUITE=frameworks \
node --test --test-reporter=spec --test-reporter-destination=stdout \
  --test-reporter=./adapters/js/veridger-node-reporter.js --test-reporter-destination=stdout \
  adapters/frameworks/test_frameworks.js
```

테스트케이스 번호가 없는 시험이 있으면 `check`가 실패합니다. 그런 시험의 결과는 장부에 남지 않기 때문입니다.

전송 과정에서 장부 쓰기 권한이 필요 없는 부분은 명령 하나, `veridgerSend`가 맡습니다. 이 명령은 설치된 `ledger-cli.jar`를 부릅니다.

```sh
./gradlew veridgerSend -Pveridger.cli=<ledger-cli.jar>
./gradlew veridgerSend -Pveridger.cli=<ledger-cli.jar> -Pveridger.staging=staging.json
```

1. `veridger.staging` 없이 실행하면 위의 파일을 모두 `tests-sync plan`이나 `tests-upload plan`으로 검사하고 크기와 SHA-256을 출력합니다. 아직 어떤 실행도 쓰지 않은 파일은 경고로 알립니다.
2. 파일 하나를 `ledger_test_sync`나 `ledger_test_results`로 등록하고 그 응답을 저장소 밖에 `staging.json`으로 저장합니다. 응답에는 전송 티켓이 들어 있습니다.
3. `veridger.staging`을 지정하면 응답에 적힌 SHA-256과 같은 파일을 찾아 보냅니다. 그 뒤의 실행이 다시 쓴 파일은 보내지 않습니다.
4. 같은 도구를 `ingest_id`로 불러 마치고 다음 파일로 넘어갑니다.

2단계와 4단계의 도구 호출은 남습니다. 장부에 쓸 권한이 있는 세션만 할 수 있기 때문입니다.

파일의 형식은 [테스트 클라이언트 어댑터](test-adapters.ko.md)에 있습니다.

### 시험 데이터베이스

모듈 시험에는 실행 중인 PostgreSQL 18 이상이 필요합니다. `dev/test-db/compose.yaml`은 Ubuntu CI 작업과 같은 서버 이미지, 계정,
데이터베이스로 Docker에서 하나를 띄웁니다. 시험 전에 저장소 최상위에서 띄웁니다.

```sh
docker compose -f dev/test-db/compose.yaml up -d --wait
```

IntelliJ IDEA에서는 Services 도구 창에서 같은 파일을 띄울 수 있습니다. 그러면 Gradle로 돌리든 IDE에서 돌리든(IDE도 Gradle로
실행합니다) 시험에 설정이 필요 없습니다. 기본값으로 `127.0.0.1:55432`의 `ledger_test` 데이터베이스에 소유자 `ledger_test`로 접속하며,
계정 권한을 다루는 시험은 최소 권한 응용 계정 `ledger_test_app`으로도 로그인합니다. IDE의 Database 도구 창에서 시험의 데이터베이스를
보려면 그 주소에 `ledger_test`와 `dev/test-db/owner.pw`의 비밀번호로 연결하고 모든 데이터베이스를 표시합니다. `dev/test-db/*.pw`의
비밀번호는 CI 워크플로의 것처럼 공개한 시험용 값입니다. 컨테이너는 루프백 주소에서만 연결을 받으며, 실제 데이터를 담지 않습니다.

컨테이너는 빠른 DDL을 위해 데이터를 메모리에 두고 내구성 설정(`fsync`, `synchronous_commit`, `full_page_writes`)을 끕니다.
Docker와 함께 빈 상태로 다시 시작하며, init 스크립트가 계정과 데이터베이스를 다시 만들고 시험이 템플릿을 다시 만듭니다.
`docker compose -f dev/test-db/compose.yaml down`은 컨테이너를 멈추고 지웁니다.

각 시험은 자기만의 데이터베이스나 스키마를 만들어 쓰고 끝나면 삭제하므로 그 데이터베이스 서버 밖에는 아무것도 남지 않으며,
시험 JVM 하나는 연결을 최대 10개까지만 유지합니다. 데이터베이스에 접속할 수 없는 시험은 접속 오류로 실패하며, 건너뛰지도 않고 다른 데이터베이스로 대체하지도 않습니다.

데이터베이스 시험은 스키마 파일을 digest로 이름 지은 템플릿 데이터베이스(`<database>_tpl_<digest>`)에 한 번만 적용하고,
시험·시험 클래스·Spring 컨텍스트마다 그 템플릿에서 복제한 자기만의 데이터베이스(`<database>_c<time>_<random>`)를 줍니다. 스키마 파일을 다시 적용하는 것보다 몇 배 빠릅니다.
업그레이드 시험은 그 대신 이전 스키마 버전의 템플릿(`<database>_tpv<version>_<digest>`, 그 버전을 처음 요청할 때 만듦)에서 복제한 데이터베이스를 받습니다.
템플릿은 다음 실행에도 남고 스키마 파일이 바뀌면 새로 만들어집니다. 복제본은 시험이 끝나면 삭제하고, 중단된 실행이 남긴 것은 다음 실행이 삭제합니다.
표를 직접 만드는 시험(마이그레이션, `setup`, 시스템 시험)은 그 대신 자기만의 빈 스키마에서 동작합니다.
그래서 소유자 계정에는 데이터베이스 생성 권한(`CREATEDB`)이 필요합니다. 모듈의 통합 시험은 시험 JVM 여러 개에서 동시에 돌며, JVM마다 자기 복제본을 씁니다.
연결 수가 적은 인스턴스에서는 `-Pledger.test.forks=1`로 JVM 하나에서 돌립니다.

다른 PostgreSQL은 명령줄 또는 `~/.gradle/gradle.properties`의 Gradle 속성으로 지정합니다. 아래 값은 기본값인 `dev/test-db`의
컨테이너입니다. 절대 경로가 아닌 비밀번호 파일 경로는 저장소 최상위를 기준으로 합니다.

```sh
./gradlew test \
  -Pledger.test.jdbc-url=jdbc:postgresql://127.0.0.1:55432/ledger_test \
  -Pledger.test.jdbc-user=ledger_test \
  -Pledger.test.app-user=ledger_test_app \
  -Pledger.test.jdbc-password-file=dev/test-db/owner.pw \
  -Pledger.test.app-password-file=dev/test-db/app.pw
```

비밀번호는 속성 값으로 주지 않습니다. 두 비밀번호 파일 속성은 첫 줄이 비밀번호인 파일의 경로이며 시험 JVM만 그 파일을 읽습니다.
시험 컨테이너가 아닌 데이터베이스의 비밀번호는 코드, 설정, 로그, 커밋 메시지에 적지 않습니다.

### 자원이 작은 기계에서 시험 JVM을 제한하는 선택 속성

시험 JVM은 기본적으로 제한하지 않습니다. 자원이 작은 기계에서는 다음 Gradle 선택 속성으로 동시에 실행하는 시험 JVM의 수(`-Pledger.test.forks`), 동시에 실행하는 데이터베이스 시험 태스크의 수(`-Pledger.test.dbParallel`, 기본값 `2`), JVM별 최대 힙 크기(`-Pledger.test.maxHeapSize`),
JVM이 인식하는 프로세서 수(`-Pledger.test.activeProcessorCount`)를 제한할 수 있습니다. 속성은 명령줄로만 넘기며 저장소에는 설정하지 않으므로, 이 저장소를 쓰는 다른 사용자에게 영향이 없습니다.
숫자가 아니거나 1보다 작은 값을 주면 빌드가 설정 단계에서 실패합니다.

```sh
./gradlew test -Pledger.test.forks=1 -Pledger.test.dbParallel=1 -Pledger.test.maxHeapSize=1g -Pledger.test.activeProcessorCount=1
```

### 빌드 속도

`gradle.properties`는 Gradle 구성 캐시, 빌드 캐시, 병렬 실행을 켭니다(`org.gradle.configuration-cache`, `org.gradle.caching`,
`org.gradle.parallel`). IDE 동기화의 모델 생성도 병렬로 합니다(`org.gradle.tooling.parallel`). Gradle 데몬과 파일 감시는 기본값 그대로 두며, 데몬 없이 실행하려면 명령에 `--no-daemon`을 붙입니다. 아무것도 바꾸지 않고 `./gradlew build`를 두 번째로 실행하면
구성을 다시 쓰고, 입력이 바뀐 태스크만 실행합니다. 시험 데이터베이스를 쓰는 모듈(`ledger-database`, `ledger-application`, `ledger-mcp-server`,
`ledger-admin-web`, `ledger-server-tool`, `ledger-cli`, `ledger-system-test`, `ledger-test-platform`)의 시험은 예외입니다. 데이터베이스의 상태는 Gradle이 볼 수 없는 입력이므로 이 시험은
매번 실행하며, 빌드 캐시에서 가져오지도 않고 캐시에 저장하지도 않습니다. 각 시험 클래스와 Spring 컨텍스트는 자기만의 데이터베이스나 스키마로 격리되고 JVM당 연결을 10개 이내로 유지하므로, 기본값으로 최대 2개의 데이터베이스 시험 태스크가 동시에 실행되며(역할 연결 수 제한이 좁은 환경에서는 `-Pledger.test.dbParallel=1`로 제한), 테스트 연결은 세션 수준 `synchronous_commit = off`로 빠른 DDL·쓰기 검증을 수행합니다. 데이터베이스를 쓰지 않는 태스크(모든 모듈의 소형 시험, `repositoryScanTest`, 데이터베이스 시험이 없는 모듈)는 함께 병렬 실행되며 빌드 캐시에서 가져올 수 있습니다. 소형 시험과 `repositoryScanTest`는 시험 JVM 하나가 프로세서를 모두 쓰므로 이 태스크는 한 번에 하나만 돕니다. 여럿이 함께 돌면 시험이 연 브라우저의 프로세스처럼 우선순위가 낮은 프로세스가 끝나지 못해 메모리를 계속 차지합니다. `processTest`도 데이터베이스를 쓰지 않으며 함께 돕니다. `ledger-system-test`의 `systemTest`와 그다음의 `timedProcessTest`만 이번 실행의 다른 시험 태스크가 모두 끝나기를 기다립니다. 기계의 제한(워커 수,
시험 JVM, 힙, 프로세서)은 저장소 설정이 아니므로, 위 속성과 함께 예를 들어 `--max-workers=1`처럼 명령 인자로 줍니다.

### 의존성 검증

`gradle/verification-metadata.xml`은 Gradle 의존성 검증을 켭니다. 빌드가 해석하는 모든 jar, POM, 모듈 파일은 기록된 SHA-256 체크섬과
일치해야 하고, 저장소가 서명한 파일은 그 항목이 적은 키의 유효한 PGP 서명도 있어야 하며, 아니면 빌드가 실패합니다. 공개 키는
`gradle/verification-keyring.keys`에 있고 빌드는 키 서버에 접속하지 않습니다. 어떤 키도 그룹 전체로 신뢰하거나 무시하지 않습니다.
서명이 없는 파일은 체크섬으로만 검증하며 항목에 그렇게 적혀 있습니다. 두 종류의 파일만 이름으로 신뢰합니다. 소스 jar(`*-sources.jar`)와 Gradle 배포판의 소스 압축 파일
(`gradle-<version>-src.zip`)입니다. IntelliJ IDEA 같은 IDE는 라이브러리와 Gradle 코드를 열람할 수 있도록 Gradle 동기화 때 이 파일을 받으며,
이 파일은 컴파일·런타임 클래스패스와 릴리스 산출물에 들어가지 않습니다. Javadoc jar와
그 밖의 모든 산출물은 계속 검증합니다. Gradle은 신뢰 규칙을 파일 이름만으로 판단하므로, `./gradlew check`는 `verifyTrustedArtifactsOffClasspath`를
실행합니다. 이 태스크는 신뢰 규칙에 해당하는 파일이 모듈의 어떤 구성이나 빌드 스크립트 클래스패스에서 해석되면 실패하며, 빌드는 파일 이름 기준
신뢰 규칙만 받아들입니다.

의존성을 추가하거나 버전을 올리면 새 산출물의 체크섬과 키를 기록합니다.

```shell
./gradlew -Ppitest=true --warning-mode=summary --write-verification-metadata pgp,sha256 --export-keys help checkLicense :build-logic:testClasses
```

`help`만으로 루트 빌드의 모든 모듈에 있는 해석 가능한 구성(모든 시험 소스 집합 포함)이 기록됩니다. `checkLicense`는 라이선스 검사가
읽는 POM 파일을, `:build-logic:testClasses`는 build-logic의 시험 의존성을, `-Ppitest=true`는 변이 시험 도구를 더합니다. `--warning-mode=summary`는 그 도구의 Gradle 사용 중단 경고 때문에
명령이 실패하지 않게 합니다. Gradle은 기록하는 동안에는 `<key-servers enabled="false"/>`와 상관없이 키 서버에서 키를 받습니다. Gradle은 새 키를 그룹 전체로 신뢰하는 키(`<trusted-keys>`)로, 받지 못한 키를 무시할 키(`<ignored-keys>`)로
적습니다. 커밋하기 전에 그런 항목을 그 키가 서명한 산출물마다의 `<pgp value="..."/>` 줄(주 키 지문)로 바꾸고 `<sha256>` 줄은 남깁니다.
저장소 검사는 두 목록을 거절합니다. 제작자가 지문을 공개한 새 키는 그 지문과 대조합니다.

커밋하기 전에 `gradle/verification-metadata.xml`과 keyring의 변경을 검토합니다. 바꾼 의존성의 산출물과 키만 추가되어야 하며, 더 이상
쓰지 않는 버전의 항목은 지울 수 있습니다.

IDE 동기화는 이 명령보다 많은 파일을 해석합니다. 예를 들어 Kotlin 스크립트 모델과 Gradle API 모델이 읽는 POM과 모듈 파일입니다. 이 명령은
그 파일을 기록하지 않으므로, 빌드는 통과해도 IDE 동기화가 `Dependency verification failed`로 실패할 수 있습니다. 의존성이나 Gradle을 올린 뒤에는
IDE에서 프로젝트를 한 번 동기화합니다. 동기화가 체크섬 없는 파일을 알리면, 그 파일을 저장소가 공개한 체크섬과 비교한 뒤 SHA-256을
`gradle/verification-metadata.xml`에 기록합니다. 그 파일에 신뢰 규칙을 더하지 않습니다. 신뢰 규칙은 위의 소스 파일에만 씁니다.

### 관리 웹 화면

관리 웹의 화면은 서버가 Inertia로 자료를 넘기는 React 컴포넌트입니다. 서버 쪽은 `ledger-admin-web/src/main/java`에 있습니다. 핸들러가 권한과 폼 처리를
맡고, `org.veridger.admin.page` 패키지가 그 모델을 JSON으로 씁니다. 브라우저 쪽은 `ledger-admin-web/frontend/src`에 있습니다.

| 폴더 | 담는 것 |
|---|---|
| `pages` | 핸들러가 이름으로 가리키는 화면마다 파일 하나. `shared`에 두고, 기기마다 배치가 다른 화면은 `phone`, `tablet`, `desktop`에 둡니다. `parts`는 화면의 조각입니다 |
| `devices` | 기기 종류별 틀, 메뉴, 목록, 필터 |
| `records` | 목록과 기록이 함께 쓰는 것 |
| `ui` | 장부를 모르는 버튼, 대화상자, 입력란 등 |
| `lib` | 문구, 주소, 형식, 요청 |

문구는 서버의 메시지 파일에서 가져오므로 문구의 자리는 하나입니다. 번들이 지원하는 브라우저는 `vite.config.ts`의 `build.target`입니다.

Gradle이 `npm ci`와 번들을 스스로 실행하고, `./gradlew check`는 화면 시험(Vitest, `ledger-admin-web/frontend/test`)을 `frontendTest`
태스크로 실행합니다. `npm ci` 뒤에 화면 시험만 실행하려면 다음과 같이 합니다.

```sh
cd ledger-admin-web/frontend
npx vitest
```

`npm run typecheck`는 타입만 검사합니다. 화면에는 서버의 자료가 필요하므로 별도의 개발 서버는 없습니다. 바꾼 화면을 보려면
`./gradlew :ledger-admin-web:bootJar`로 jar를 빌드해 관리 웹을 띄웁니다.

## 구성

- `ledger-domain`, `ledger-attestation`, `ledger-files`, `ledger-release`, `ledger-web`, `ledger-test-format`, `ledger-database`, `ledger-application`, `ledger-mcp-server`, `ledger-admin-web`,
  `ledger-command-line`, `ledger-client-commands`, `ledger-server-tool`, `ledger-cli`, `ledger-seed`, `ledger-hook-client`, `ledger-client-resident`, `ledger-test-adapter`: 위의 모듈이며 각각 `src/main`과 `src/test`를 가집니다. `ledger-system-test`와 `ledger-arch-checks`는 `src/test`만 가집니다. `ledger-test-platform`은 시험 코드 전용으로, 모든 모듈의 시험이 함께 쓰는 지원 코드를 담습니다. 기본 부분은 제품 모듈에 의존하지 않으며 공유 아키텍처·소스 규칙과, 다시 쓴 시험을 장부 시험 사례에 계속 연결하는 `ledger-test-adapter`의 `@VeridgerCase` 표지를 제공합니다. 기능 `database`는 템플릿 시험 데이터베이스와 그 복제본을 담으며 통합 시험만 사용합니다. 어떤 main 코드도 이 모듈에 의존하지 않습니다.
- `adapters/`: Gradle(`adapters/gradle`), Maven(`adapters/maven`), Jest·Vitest(`adapters/js`), pytest(`adapters/pytest`)용 파일 전용 테스트 클라이언트 어댑터 래퍼와 플러그인입니다.
- `clients/claude`, `clients/codex`, `clients/antigravity`: 클라이언트별 플러그인의 매니페스트와 README이며, 빌드가 훅의 두 jar와 함께
  `ledger-client-resident/build/client-plugins`에 모읍니다.
- `docs/`: 가이드, 릴리스 노트 형식, 릴리스 노트.
- `dev/test-db/`: 모듈 시험의 Docker 시험 데이터베이스(`compose.yaml`, init 스크립트, 공개한 시험용 비밀번호).
- `gradle/`, `build.gradle.kts`, `settings.gradle.kts`: 빌드. `build-logic/`: id로 적용하는 convention plugin. `veridger.java-module`은 모든 모듈이, `veridger.database-tests`와 `veridger.mutation-tests`는 필요한 모듈이, `veridger.timed-process-tests`는 프로세스 시험이 프로그램을 실제 시간 제한으로 시험하는 모듈(`ledger-client-resident`, `ledger-hook-client`)이, `veridger.root-checks`와 `veridger.send`(시험의 목록과 결과를 장부로 보내는 태스크 `veridgerSend`)는 루트 프로젝트가 적용합니다. `veridger.java-module`은 모든 모듈에 `test`(소형 시험) 외에 `integrationTest`(시험 DB, Spring 컨텍스트), `processTest`(자식 프로세스), `repositoryScanTest`(저장소 파일을 텍스트로 읽는 시험), `systemTest`(패키지된 제품) 시험 묶음을 주며, 각각 `src/<suite>/java`에 두고 `check`가 실행합니다. 그 폴더가 없는 묶음에는 시험이 없고, 시스템 시험은 `ledger-system-test`에만 있습니다([시험 묶음](#시험-묶음) 참고).
- `deploy/`: 설치기(`install.sh`, `install.cmd`, `install-hook.sh`, `install-hook.cmd`)와 호스트 업데이터(`veridger-updater.sh`, `veridger-updater.cmd`)입니다.
- 1.x 구현(DBHub, Node, PostgreSQL 함수)은 2.x 이상의 일부가 아니며 더 이상 저장소에 없습니다. 소스는 태그 `v1.1.0`에서 볼 수 있습니다.

## 릴리스 발행

릴리스 자산은 개발 머신이 아니라 워크플로 `.github/workflows/release-publish.yml`이 빌드하고 서명합니다. 그래서 비공개 서명 키는
GitHub Environment `release`(배포 브랜치는 `main`)의 비밀 `RELEASE_SIGNING_SSH_KEY`로만 존재합니다. 설치기, 호스트 업데이터, 관리 웹의 업데이트 확인은 각자 내장한 공개키로
`SHA256SUMS`의 서명을 검증합니다(설치 안내의 릴리스 검증 참조).

두 발행 워크플로(`release-publish.yml`, `docker-publish.yml`)는 Gradle 라이브러리·플러그인을 Maven Central과 Gradle Plugin Portal에서,
관리 웹 화면의 npm 패키지를 npm 레지스트리에서, 시험 SDK의 wheel을 만드는 pip 패키지를 PyPI에서 받습니다. 캐시는 복원하지 않습니다.
Gradle은 받은 파일을 [의존성 검증](#의존성-검증)대로, npm은 잠금 파일의 해시로, pip는 requirements 파일의 해시로 확인합니다. 이미지 빌드는
Node.js와 npm을 `Dockerfile`의 `NODE_IMAGE` 베이스 이미지에서 가져옵니다.

`release/**` 또는 `hotfix/**`에서 `main`으로 가는 릴리스·핫픽스 풀 리퀘스트는 `.github/workflows/repository-checks.yml` 한 번의 실행으로 검증합니다
(`.github/workflows/release-candidate-verification.yml`은 PR 전에 필요할 때 수동 `workflow_dispatch`로만 실행하며 `push` 중복 실행을 하지 않습니다). 이 워크플로는
저장소의 Ubuntu·Windows 검사를 실행하고, 커밋을 SonarQube로 분석해 Quality Gate를 기다린 다음, 처리가 끝난 분석을
`.github/scripts/sonar_quality_criteria.py`로 저장소의 품질 기준과 대조합니다. 기준은
전체·신규 중복 줄 각 1.0% 미만, 그리고 전체 코드와 신규 코드 모두에서 미해결 보안·신뢰성·유지관리성 이슈 0건, 검토 대기(`TO_REVIEW`) 보안 핫스팟 0건, 분석 경고 `0`건입니다. 이 지표는 서버가
숨기지 않은 것만 세므로, 서버에서 숨긴 것이 있어도 실패합니다. 손으로 수용(accepted)이나 오탐(false positive)으로 처리한 이슈,
검토 완료로 표시한 보안 핫스팟, 프로젝트에 저장되었거나 상속된 분석 범위·이슈 제외 설정(`sonar.exclusions`,
`sonar.inclusions`, 시험·전역·커버리지·중복 제외, `sonar.issue.ignore.*`, `sonar.issue.enforce.multicriteria`)이 그것입니다.
그런 설정은 이름만 알리고 값은 출력하지 않습니다. 검사는 그
실행의 분석(그 작업과 그 커밋이며, 대기 중이거나 처리 중인 다른 분석이 없는 것)만 판정하고, 지표가 없거나 분석을 확인할 수
없으면 실패합니다. 예외는 측정할 것이 없는 신규 코드 하나입니다. 분석이 신규 줄(`new_lines`)을 정확히 0으로 보고하면 신규 코드 중복을
해당 없음으로 통과시킵니다. 전체·신규 코드 커버리지는 여기서 출력만 하고 판정하지 않습니다. 최저선 80%는 분석이 기다리는 서버
Quality Gate의 조건입니다. 릴리스해도 되는지는 [목적 시험](#시험-묶음)으로 판단합니다. 이 워크플로는 저장소를 읽기만 하며 릴리스 브랜치에 커밋하지
않으므로, `main`으로 가는 풀 리퀘스트의 머리는 검증한 커밋 그대로입니다. 로컬 기계의 개발 분석 뒤에도 같은 검사를
실행합니다(`--project veridger --report-task build/sonar/report-task.txt`). 토큰은 `SONAR_TOKEN`에서 읽거나, Gradle 속성
`sonar.token-file`이 가리키는 파일을 `--token-file`로 주면 그 파일에서 읽으며, 출력하지 않습니다. Gradle 속성과
마찬가지로 파일의 첫 줄에서 토큰을 읽습니다.

저장소 검사는 시험보다 먼저 `build` 작업에서 모듈과 시험 코드를 한 번 컴파일합니다. 이 작업의 빌드 캐시는 빈 상태에서 시작해
`compiled-modules` 아티팩트로 Ubuntu·Windows 시험 묶음에 전달되므로, 각 묶음은 컴파일된 클래스를 받아 시험만 자기 운영체제에서
돌립니다. Windows 묶음의 PostgreSQL은 Windows가 스스로 예약하는 포트보다 아래인 15432(`PGPORT`)에서 듣습니다. 같은 작업이 모든 검사를 위해 Gradle과 npm이 내려받는 것을 `.gradle/libraries`에 모으고, 시험 묶음·라이선스 검사·SonarQube 작업은 이를
복원해 씁니다. Gradle은 읽기 전용 의존성 캐시(`GRADLE_RO_DEP_CACHE`)로, npm은 레지스트리에 다시 묻지 않는 캐시
(`npm_config_prefer_offline`)로 읽습니다. 캐시 항목은 의존성을 선언하는 파일(버전 카탈로그, 검증 메타데이터, Gradle 래퍼, 빌드 파일,
npm 잠금 파일)로 이름을 정하므로, 캐시에 있는 의존성과 같은 실행은 아무것도 내려받지 않습니다. 의존성이 다른 브랜치의 실행은 읽을 수 있는 가장
최근 항목에서 시작해 없는 것만 내려받습니다. `main`의 실행은 의존성이 똑같은 항목만 받거나 아무것도 받지 않으므로, 모든 새 브랜치가
시작하는 `main`의 항목에는 `main`이 쓰는 것만 담기며, 의존성을 바꾼 뒤 첫 실행은 모두 내려받습니다. pip는 내려받은 것을
`setup-python`의 캐시에 둡니다. Windows 시험 묶음은 PostgreSQL 압축 파일을, system 묶음은 WinSW도 보관하며 각각 고정한 SHA-256으로
확인합니다. 실행은 자기 브랜치, 풀 리퀘스트의 대상 브랜치, `main`의 캐시를
읽으므로, 의존성을 바꾼 뒤 풀 리퀘스트의 첫 실행은 바뀐 패키지를 한 번 내려받습니다. 빌드가 실패하면 시험 묶음은 시작하지 않고 필수
검사는 실패합니다.

워크플로의 Gradle 의존성 캐시는 모든 브랜치와 풀 리퀘스트의 실행이 복원하는 `main`의 실행(푸시 또는 수동 실행)에서만 저장합니다.
이 캐시에는 내려받은 라이브러리가 없으며, 라이브러리는 `.gradle/libraries`의 항목에 있습니다.
풀 리퀘스트를 포함한 그 밖의 실행은 읽기만 합니다. 설정 캐시는 이 캐시에 담지 않으며 다음 실행을 위해 따로 저장하지도 않습니다.
설정 캐시 항목은 그것을 쓴 실행의 Gradle 홈에만 있는 파일을 가리키므로 다음 실행이 버리고, 각 작업이 빌드를 직접 설정합니다.
릴리스를 병합하면 `.github/workflows/main-checks.yml`이 `main`에서 저장소 검사를 실행하므로, 모든 실행이
복원하는 캐시는 최신 릴리스의 것입니다.

`main`이 아닌 저장소 검사 실행은 시험 결과를 프로젝트 장부에도 게시합니다. `ledger` 작업이 두 운영체제 묶음의 결과를 실행 하나로 합쳐, 저장소 변수 `VERIDGER_MILESTONE`이 가리키는 마일스톤(없으면 `gradle.properties`의 `version`)에 올립니다
(비밀 `VERIDGER_CI_TOKEN`, `VERIDGER_SERVER_URL`). 수동 실행(`gh workflow run repository-checks.yml --ref <branch>`)은 먼저 그 실행의
OIDC 토큰으로 시험 목록을 동기화합니다. 이 토큰은 프로젝트의 OIDC 신뢰 정책이 받아야 하며(audience `veridger-ci`, 검사를 호출하는
워크플로는 `id-token: write`를 줍니다), 이어서 비밀 `SONAR_DEVELOP_TOKEN`으로 그 브랜치를 SonarQube 프로젝트 `veridger`에 분석하고
분석은 한 번에 하나만 돕니다. 풀 리퀘스트 실행은 게시만 하고 동기화하지 않습니다. 포크나 Dependabot의 실행에는 비밀이 없으며,
게시하지 않았다고 알립니다.

시험 묶음이나 라이선스 검사가 실패해도 다른 것은 멈추지 않으므로 한 번의 실행이 모든 실패를 보여 줍니다. 두 matrix의 모든 묶음이 끝까지
돌고, 묶음 안에서는 데이터베이스가 서면 앞 단계의 결과와 관계없이 Gradle 시험(`--continue`)이 돌며 Gradle 밖의 검사가 그 뒤를 잇습니다. 장부
명령줄과 Java 시험 목록은 묶음과 나란한 별도 작업 `ledger-tools`에서 만듭니다. 그 작업이 실패해도 묶음은 시험을 돌리고, 필수 Linux 검사는
실패합니다. `ledger` 작업은 모든 묶음이 끝난 뒤 성공·실패와 관계없이 결과를 올리며, 취소한 실행에서는 올리지 않습니다. 올릴 마일스톤이 이미 공개된 판이면(그 태그가
다른 커밋에 있으면) 실패하며, 대상 마일스톤은 실행 요약에 나옵니다.

README 배지는 릴리스 브랜치가 아니라 병합 뒤 같은 워크플로가 갱신합니다. 이 워크플로의 `badges` 작업은 병합된 릴리스 커밋(`main`의
병합 커밋의 두 번째 부모)을 읽고, 그 커밋에 현재의 유휴 상태인 `veridger-release` 분석이 있을 때만 배지를 갱신합니다. 그 분석을
품질 기준과 다시 대조하며, 검사가 실패하면 배지를 쓰기 전에 작업이 멈춥니다. 그다음 바뀐 배지를, 파일을 비교한 `develop` 커밋 위에
그 작업의 GitHub Actions 토큰(검사 워크플로에서 쓰기 권한이 있는 유일한 작업)으로 `develop`에 커밋합니다. 그사이 `develop`이
움직였으면 기존 배지를 그대로 둡니다. 따라서 배지는 `develop`에서 만드는 다음 릴리스와 함께 `main`에 들어가며, 그때까지 `main`의
README는 직전 릴리스의 분석을 보여 줍니다.

핫픽스(`main`에서 `hotfix/*`로 분기하는 수 버전 릴리스)는 예외로, 작업과 릴리스 노트의 독립 검수를 기다리지 않고 릴리스·배포합니다. 나머지 요건은 그대로입니다.
작성자가 변경 전체를 읽고, 양 OS 테스트·목적 시험·SonarQube 기준을 통과하며, 마일스톤의 열린 차단 이슈가 0건이어야 합니다. 장부는 제때 기록하되 작성자 확인으로 적고,
독립 검수를 했다고 적지 않습니다.

1. 릴리스를 분기하거나 태그를 달기 전에 프로젝트 장부에서 사전 독립 검수 게이트를 확인합니다. 대상 마일스톤의 모든 범위 항목(이전 릴리스 라인에서 이월된 차단 이슈 포함)은 작성자 자체 보고(`RESOLVED`·`COMPLETED`)만이 아니라 독립 검수 승인(`VERIFIED`)을 받아야 하며, 마일스톤 준비도에서 열린 차단 이슈와 미검수 반려 항목이 모두 0건이어야 합니다. 릴리스 브랜치에서 `gradle.properties`의 `version`을 올리고, 설치기 네 개의 기본 버전(`install.sh`와 `install-hook.sh`의 `VERSION=`,
   `install.cmd`의 `VI_VER`, `install-hook.cmd`의 `VH_VER`)을 같은 릴리스로 맞추며, `docs/release-notes/<version>.md`를 추가합니다.
   스크립트와 빌드의 버전이 다르면 릴리스 검증 시험이 실패합니다. 노트 제목의 날짜는 공개하기 전까지 초안입니다. 예정일을 적고, 공개한 날과 다르면 5단계에서 고칩니다. 릴리스 노트 역시 태그·발행 전에 공개 보안 위생과 사실 정합성에 대한 독립 검수를 거쳐야 합니다. MCP 도구 설명은 따로 할 일이 없습니다. 판본 표기는 `version`을 따라가고,
   SHA-256 지문 시험이 실패한 도구만 검토합니다([설명 검토 게이트](mcp.ko.md#설명-검토-게이트) 참조).
2. 사전 독립 검수 게이트와 릴리스 후보 CI 검증을 모두 통과한 후보만 `main`에 병합하고 병합 커밋에 태그 `vX.Y.Z`를 푸시합니다. 핫픽스는 위 예외를 따릅니다. 검증 뒤에는 릴리스 브랜치에 커밋이 더해지지
   않으므로 풀 리퀘스트의 필수 검사가 다시 실행되지 않습니다.
3. `main`에서 태그만 입력으로 워크플로를 실행합니다. `gh workflow run release-publish.yml --ref main -f tag=vX.Y.Z`.
   `main`에 없는 태그, 빌드와 설치기 네 개의 버전과 다른 태그, 릴리스 노트가 없는 태그는 거부합니다. 잡 두 개가 돕니다. `build`는
   서명 키를 비롯한 어떤 비밀도 없으며, `./gradlew assemble`을 실행하고 `.github/scripts/pack-test-sdks.sh`로 시험 SDK를 묶은 뒤 `SHA256SUMS`(첫 줄은 `# veridger-release vX.Y.Z`, 둘째 줄은 태그의 가장 높은 스키마 파일 `V<n>__*.sql`을 적은
   `# veridger-required-schema V<n>`, 이어서 jar 여섯 개, 스크립트 여섯 개, 시험 SDK 패키지 세 개)를
   만들어 아티팩트로 넘깁니다. `sign`은 Environment `release`를 쓰며 저장소 코드를 실행하지 않습니다. 파일에서 `SHA256SUMS`를 다시
   계산해 같은 바이트인지 확인하고, `ssh-keygen -Y sign -n veridger-release`로 서명하고, 스크립트가 내장한 키로 서명을 확인한 뒤 모든
   자산과 `SHA256SUMS.sig`를 담은 초안 릴리스를 만듭니다.
4. 초안 릴리스를 확인한 다음 공개합니다. 공개하면 `.github/workflows/sdk-publish.yml`이 시작됩니다. 릴리스에서 시험 SDK 패키지 세 개를
   받아 서명된 `SHA256SUMS`와 대조하고, Maven과 npm 패키지를 GitHub Packages에 잡 하나씩으로 올립니다. GitHub Packages에는 Python
   저장소가 없으므로 pytest 패키지의 wheel은 릴리스 자산으로만 나갑니다. 저장소는 이미 있는 버전을 거절하므로, 올리다 실패하면 실패한
   잡만 다시 시작합니다. 올리는 잡은 첫 잡이 확인한 태그의 커밋을 체크아웃하고 Environment `sdk-publish`에서 실행합니다. 이 Environment는
   `v*` 태그와 `main` 브랜치를 받고 서명 키를 갖지 않습니다(Environment `release`는 `main`만 받는데, 공개된 릴리스는 그 태그에서
   실행됩니다). 릴리스 노트 제목의 날짜는 릴리스를 공개한 날의 UTC 날짜입니다
   ([릴리스 노트 형식](RELEASE_NOTES_FORMAT.md)).
5. 공개한 직후 노트의 날짜를 GitHub가 릴리스를 공개한 시각과 대조합니다.

   ```sh
   published="$(gh release view vX.Y.Z --json publishedAt -q .publishedAt)"
   python3 .github/scripts/release_notes_links.py docs/release-notes/X.Y.Z.md vX.Y.Z --published-at "$published" -o RELEASE_NOTES.md
   ```

   노트 제목의 날짜가 `publishedAt`의 UTC 날짜와 다르면 명령이 오류로 멈춥니다. 그러면 저장소에서 노트의 날짜를 고치고 명령을 다시
   실행한 뒤 `gh release edit vX.Y.Z --notes-file RELEASE_NOTES.md`로 릴리스 본문을 바꿉니다. 공개 직후
   `gh release view vX.Y.Z --json body -q .body`로 공개된 릴리스 본문을 재조회해 UTC 날짜와 인코딩·절단 손상 여부를 확인합니다.
6. 공개한 뒤 프로젝트 장부에서 그 릴리스 마일스톤의 설명을 갱신해, 예정 상태가 아니라 공개한 내용을 기록합니다. 공개 시각, 태그와
   그 태그가 가리키는 커밋, `main`을 `develop`에 다시 합친 커밋, 릴리스의 데이터베이스 스키마, 릴리스 후보 검증과
   `release-publish.yml` 실행, 릴리스 분석의 품질 수치(전체·신규 코드 커버리지와 중복 줄, 이슈, 검토 대기 보안 핫스팟)를 적습니다.
   마일스톤을 다시 조회해 새 설명을 확인합니다. 그때 릴리스가 끝납니다.

공개키는 스크립트 여섯 개와 `ReleaseSignatureVerifier`에 상수로 있으며, 서명 키를 바꾸면 모두 바꾸고 새 릴리스를 내야 합니다.
