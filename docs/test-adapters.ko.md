# 테스트 클라이언트 어댑터

[English](test-adapters.md) · [가이드 목차](guide.ko.md)

Veridger는 JUnit 5, Maven, Gradle, Jest, Vitest, pytest용 파일 전용 테스트 클라이언트 어댑터를 제공합니다.
모든 어댑터는 네트워크 호출 없이 로컬 디스크에 Veridger 테스트 매니페스트 v1 NDJSON 파일(매니페스트용 `kind: "case"`, 실행 결과용 `kind: "result"`)만 작성합니다.
모든 어댑터 소스 파일은 `AGPL-3.0-or-later` 라이선스를 따릅니다.

생성한 매니페스트를 동기화하거나 결과를 Veridger 서버로 올릴 때는 [테스트 결과 파일](administration.ko.md#테스트-결과-파일)에 설명된 대로 `ledger-cli tests-sync`와 `ledger-cli tests-upload`에 파일을 전달합니다.

## 형식과 위생 규칙

모든 어댑터는 `ledger-cli tests-convert`가 만드는 것과 동일한 Veridger 테스트 매니페스트 v1 NDJSON 스키마를 출력합니다.

- 모든 줄은 `"format_version":1`과 `"kind"`(`header`, `case`, `result`)를 담은 UTF-8 JSON 객체 하나입니다.
- 어느 어댑터도 `project`, `project_id`, `projectId`, `projectID` 필드를 쓰지 않습니다. 대상 프로젝트는 `ledger_test_sync`나 `ledger_test_results`를 호출할 때 지정합니다.
- 키는 앞뒤 공백을 제거하고 Unicode NFC로 정규화하며 UTF-8 512바이트를 넘길 수 없고, 제어·서식 문자나 장부 기록 ID를 포함하면 거부합니다.
- 자유 텍스트 필드(`name`, `path`, `message`, `tool`, `tool_version`)의 장부 기록 ID는 `[id]`로 가립니다. 실패·건너뜀 메시지는 비어 있지 않은 첫 줄만 최대 2,000 코드 포인트까지 남기며 스택 트레이스와 테스트 표준 출력은 기록하지 않습니다.
- 소스에서 끈 테스트(`@Disabled`, `@Ignore`, `skip`, `xit`, `xtest`, `todo`, `@pytest.mark.skip`, `@pytest.mark.skipif(True, ...)`)는 `case` 줄에 `"disabled":true`를 표기합니다. 실행 중 중단이나 동적 건너뜀은 매니페스트에서 활성 상태를 유지하고 결과에 `"outcome":"SKIP"`으로 기록합니다.
- 실패 뒤 재시도에서 통과한 테스트는 `"outcome":"PASS"`, `"flaky":true`, `"attempts"`(`2`~`100`)를 담은 `result` 줄 하나로 합칩니다.
- 모든 출력 파일은 같은 폴더의 임시 파일에 쓴 뒤 원자적으로 교체하며, UNC 경로, Windows 예약 장치명, 심볼릭 링크·정션을 거부합니다.

## JUnit 5 어댑터

JUnit 5 어댑터는 `ledger-test-adapter` 모듈(`ledger-test-adapter.jar`, Java 11 호환 소스를 Java 17 바이트코드로 컴파일, 런타임 의존성 없음)에 있습니다.
`META-INF/services/org.junit.platform.launcher.TestExecutionListener`로 `org.veridger.adapter.junit5.VeridgerTestExecutionListener`를 자동 등록하며, 출력 경로를 지정하지 않으면 아무 동작도 하지 않습니다.

### 설정 속성과 환경 변수

| 시스템 속성 | 환경 변수 | 용도 |
|---|---|---|
| `veridger.manifest.out` | `VERIDGER_MANIFEST_OUT` | 매니페스트 v1(`case`) NDJSON 출력 경로 |
| `veridger.results.out` | `VERIDGER_RESULTS_OUT` | 결과 v1(`result`) NDJSON 출력 경로 |
| `veridger.project.root` | `VERIDGER_PROJECT_ROOT` | 소스 경로를 상대 경로로 바꿀 기준 프로젝트 루트 |
| `veridger.framework` | `VERIDGER_FRAMEWORK` | `case` 줄의 프레임워크 표시(기본값 `junit5`) |
| `veridger.tool.name` | `VERIDGER_TOOL_NAME` | 헤더의 `tool` 값(기본값 `veridger-junit5-adapter`) |
| `veridger.tool.version` | `VERIDGER_TOOL_VERSION` | 헤더의 `tool_version` 값(기본값 `15.3.0`) |
| `veridger.source.roots` | `VERIDGER_SOURCE_ROOTS` | 경로 탐색에 쓸 쉼표 구분 테스트 소스 루트 |

### 테스트 실행 없이 목록 수집

컴파일된 테스트 클래스패스에서 `org.veridger.adapter.junit5.VeridgerJUnitDiscovery`를 실행하면 테스트 본문을 실행하지 않고 활성 및 `@Disabled` 테스트 목록을 수집합니다.

```sh
java -cp "build/classes/java/test:path/to/test-runtime/*:path/to/ledger-test-adapter.jar" \
  org.veridger.adapter.junit5.VeridgerJUnitDiscovery \
  --out=build/veridger/manifest.ndjson \
  --root=. \
  --classpath-root=build/classes/java/test
```

### 다중 포크 출력 병합

빌드가 여러 포크 JVM에서 테스트를 실행할 때는 `org.veridger.adapter.junit5.VeridgerNdjsonMerger`로 포크별 파일을 하나로 합칩니다.

```sh
java -cp path/to/ledger-test-adapter.jar \
  org.veridger.adapter.junit5.VeridgerNdjsonMerger \
  --mode=results \
  --out=build/veridger/results.ndjson \
  build/veridger/fork-1-results.ndjson \
  build/veridger/fork-2-results.ndjson
```

## Gradle 래퍼

`adapters/gradle/`의 Groovy Gradle 스크립트 두 개가 JUnit 5 어댑터를 Gradle 빌드에 연결합니다.

- `adapters/gradle/veridger-init.gradle`: 대상 프로젝트의 빌드 스크립트를 고치지 않고 `--init-script`로 연결합니다.
- `adapters/gradle/veridger-tests.gradle`: 프로젝트 빌드 스크립트에 직접 적용(`apply from:`)하고 `veridgerTests` 확장으로 설정합니다.

init 스크립트로 테스트를 실행해 두 파일을 모두 생성합니다.

```sh
./gradlew --init-script adapters/gradle/veridger-init.gradle test \
  -Pveridger.adapter.jar=path/to/ledger-test-adapter.jar \
  -Pveridger.manifest.out=build/veridger/manifest.ndjson \
  -Pveridger.results.out=build/veridger/results.ndjson
```

테스트를 실행하지 않고 매니페스트만 수집합니다.

```sh
./gradlew --init-script adapters/gradle/veridger-init.gradle veridgerDiscoverTests \
  -Pveridger.adapter.jar=path/to/ledger-test-adapter.jar \
  -Pveridger.manifest.out=build/veridger/manifest.ndjson
```

## Maven 래퍼

Maven 연동 파일은 `adapters/maven/`에 있습니다.

- `adapters/maven/veridger-profile.xml`: `maven-surefire-plugin`(`rerunFailingTestsCount` 재시도가 `flaky` 결과로 합쳐지도록 단일 JVM 포크 재사용 설정 포함)과 `exec-maven-plugin`(`veridger-discover`)을 구성하는 `veridger-tests` 프로파일입니다.
- `adapters/maven/veridger-maven.sh`와 `adapters/maven/veridger-maven.ps1`: Veridger 속성을 안전하게 `mvn test`에 전달하는 파일 전용 CLI 래퍼입니다.

`ledger-test-adapter.jar`를 로컬에 설치한 뒤 테스트나 목록 수집을 실행합니다.

```sh
mvn install:install-file -Dfile=path/to/ledger-test-adapter.jar \
  -DgroupId=org.veridger -DartifactId=ledger-test-adapter \
  -Dversion=15.3.0 -Dpackaging=jar

mvn test -Pveridger-tests
mvn test-compile exec:java@veridger-discover -Pveridger-tests
```

또는 셸 래퍼를 직접 실행합니다.

```sh
sh adapters/maven/veridger-maven.sh \
  --manifest-out=target/veridger/manifest.ndjson \
  --results-out=target/veridger/results.ndjson
```

## Jest 및 Vitest 어댑터

외부 패키지 의존성이 없는 CommonJS `.js` 리포터와 정적 목록 수집 도구가 `adapters/js/`에 있습니다.

- `adapters/js/veridger-manifest.js`: 공통 NDJSON 직렬화기, 키 정규화, 재시도 병합, 원자적 파일 쓰기 모듈입니다.
- `adapters/js/veridger-jest-reporter.js`: Jest 사용자 지정 리포터(`VeridgerJestReporter`)입니다.
- `adapters/js/veridger-vitest-reporter.js`: Vitest 리포터(`VeridgerVitestReporter`, `onFinished`와 `onTestRunEnd` 모두 지원)입니다.
- `adapters/js/veridger-jest-discover.js`와 `adapters/js/veridger-vitest-discover.js`: 사용자 코드를 실행하지 않고 정적으로 테스트 목록(`skip`, `xit`, `xtest`, `todo`, `describe.skip`, `xdescribe` 포함)을 수집하는 스크립트입니다.

### Jest 설정

`jest.config.js`에 리포터를 추가합니다.

```js
module.exports = {
  reporters: [
    'default',
    [
      './adapters/js/veridger-jest-reporter.js',
      {
        manifestOut: 'veridger/jest-manifest.ndjson',
        resultsOut: 'veridger/jest-results.ndjson'
      }
    ]
  ]
};
```

테스트를 실행하지 않고 Jest 매니페스트를 수집합니다.

```sh
./adapters/js/veridger-jest-discover.js \
  --out=veridger/jest-manifest.ndjson \
  --root=. \
  src
```

### Vitest 설정

`vitest.config.ts`(또는 `vitest.config.js`)에 리포터를 등록합니다.

```js
const VeridgerVitestReporter = require('./adapters/js/veridger-vitest-reporter.js');

module.exports = {
  test: {
    reporters: [
      'default',
      new VeridgerVitestReporter({
        manifestOut: 'veridger/vitest-manifest.ndjson',
        resultsOut: 'veridger/vitest-results.ndjson'
      })
    ]
  }
};
```

테스트를 실행하지 않고 Vitest 매니페스트를 수집합니다.

```sh
./adapters/js/veridger-vitest-discover.js \
  --out=veridger/vitest-manifest.ndjson \
  --root=. \
  src
```

## pytest 플러그인

pytest 플러그인은 `adapters/pytest/`(`veridger_pytest.py`와 `pyproject.toml`)에 있으며 Python 표준 라이브러리와 pytest 훅만 사용합니다.

### 옵션과 환경 변수

| 옵션 | 환경 변수 | 용도 |
|---|---|---|
| `--veridger-manifest=<file>` | `VERIDGER_MANIFEST_OUT` | 매니페스트 v1(`case`) NDJSON 출력 경로 |
| `--veridger-results=<file>` | `VERIDGER_RESULTS_OUT` | 결과 v1(`result`) NDJSON 출력 경로 |
| `--veridger-project-root=<dir>` | `VERIDGER_PROJECT_ROOT` | 상대 경로 계산에 쓸 프로젝트 루트 |
| `--veridger-framework=<name>` | `VERIDGER_FRAMEWORK` | `case` 줄의 프레임워크 표시(기본값 `pytest`) |

### 사용법

`PYTHONPATH`로 바로 실행하거나 편집 가능 설치(`pip install -e adapters/pytest`) 뒤 실행합니다.

```sh
PYTHONPATH=adapters/pytest pytest -p veridger_pytest \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  --veridger-results=veridger/pytest-results.ndjson \
  pkg/test_cart.py
```

`--collect-only`를 추가하면 테스트를 실행하지 않고 매니페스트만 수집합니다.

```sh
PYTHONPATH=adapters/pytest pytest -p veridger_pytest --collect-only \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  pkg
```

## 검증

어댑터가 만든 파일을 Veridger 서버에 동기화하거나 올리기 전에 `ledger-cli`로 로컬에서 검증합니다.

```sh
java -jar ledger-cli.jar tests-sync plan veridger/manifest.ndjson
java -jar ledger-cli.jar tests-upload plan veridger/results.ndjson
```

두 명령 모두 서버와 같은 파서와 제한으로 NDJSON 파일을 검사하고, 통과하면 `size`, `sha256`, 케이스·결과 건수를 출력합니다.
