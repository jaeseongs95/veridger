# 테스트 클라이언트 어댑터

[English](test-adapters.md) · [가이드 목차](guide.ko.md)

Veridger는 Java(JUnit 5, Maven, Gradle), JavaScript/TypeScript(Jest, Vitest, `node:test`), Python(pytest, `unittest`)용 파일 전용 테스트 클라이언트 어댑터·경량 SDK와 컴파일·실행이 필요 없는 정적 소스 스캐너(`ledger-cli tests-scan`)를 제공합니다.
모든 어댑터와 SDK는 네트워크 호출 없이 로컬 디스크에 Veridger 테스트 매니페스트 v2 NDJSON 파일(매니페스트용 `kind: "case"`, 실행 결과용 `kind: "result"`)만 작성합니다.
모든 어댑터 소스 파일은 `AGPL-3.0-or-later` 라이선스를 따릅니다.

생성한 매니페스트를 동기화하거나 결과를 Veridger 서버로 올릴 때는 [테스트 결과 파일](administration.ko.md#테스트-결과-파일)에 설명된 대로 `ledger-cli tests-sync`와 `ledger-cli tests-upload`에 파일을 전달합니다.

## 형식과 위생 규칙

모든 어댑터와 `ledger-cli tests-scan`은 동일한 Veridger 테스트 매니페스트 v2 NDJSON 스키마를 출력합니다.

- 모든 줄은 `"format_version":2`와 `"kind"`(`header`, `case`, `result`)를 담은 UTF-8 JSON 객체 하나입니다.
- 어느 어댑터도 `project`, `project_id`, `projectId`, `projectID` 필드를 쓰지 않습니다. 대상 프로젝트는 `ledger_test_sync`나 `ledger_test_results`를 호출할 때 지정합니다.
- `case` 줄은 `case_kind`(활성 대문자 `TEST_CASE_KIND` 코드, [테스트 케이스 종류](#테스트-케이스-종류) 참고), `test_ref`, `title`(1..300자), `purpose`(1..2000자)가 필수이며, 선택 필드로 `preconditions`, `steps`, `expected_result`, `priority`(`P1`/`P2`/`P3`), `framework`, `path`, `tags`, `disabled`를 가집니다. 재동기화 시 선택 필드를 생략하면 기존 저장 값이 유지됩니다. 빈 `tags` 배열(`"tags":[]`)은 저장된 태그를 비웁니다. 다른 선택 필드를 비우려면 `ledger_test_case_save`에 `""`를 전달합니다.
- `test_ref`는 앞뒤 공백을 제거하고 Unicode NFC로 정규화하며 UTF-8 512바이트를 넘길 수 없고, 제어·서식 문자나 장부 기록 ID를 포함하면 거부합니다. `result` 줄은 `test_ref`(수동·직접 케이스는 `case_id`)로 대상을 식별합니다.
- JS·Python 어댑터는 이 규칙을 어긴 선언 `test_ref`는 거부하지만, 테스트 이름에서 만든 `test_ref`는 고쳐 씁니다. 그래서 이름 하나 때문에 출력 전체를 잃지 않습니다. 줄바꿈과 탭은 공백으로 바꾸고, 다른 제어·서식 문자는 빼고, 장부 기록 ID는 경고와 함께 `[id]`로 가리며, 512바이트보다 긴 이름은 앞부분만 남기고 `~`와 SHA-256의 앞 16자리 16진수로 끝냅니다.
- 자유 텍스트 필드(`path`, `message`, `tool`, `tool_version`)의 장부 기록 ID는 `[id]`로 가립니다. 실패·건너뜀 메시지는 비어 있지 않은 첫 줄만 최대 2,000 코드 포인트까지 남기며 스택 트레이스와 테스트 표준 출력은 기록하지 않습니다.
- 소스에서 끈 테스트(`@Disabled`, `@Ignore`, `skip`, `xit`, `xtest`, `todo`, `@pytest.mark.skip`, `@unittest.skip`, 그리고 건너뛰게 하는 리터럴 조건을 준 `@pytest.mark.skipif`·`@unittest.skipIf`·`@unittest.skipUnless`)는 `case` 줄에 `"disabled":true`를 표기합니다. 실행 중 중단이나 동적 건너뜀은 매니페스트에서 활성 상태를 유지하고 결과에 `"outcome":"SKIP"`으로 기록합니다.
- `node:test` 테스트의 옵션에서는 `skip`이나 `todo`의 리터럴 값이 `false`, `undefined`, 빈 문자열이 아니면 `node:test`와 똑같이 테스트를 끕니다(`skip: 0`도 해당).
- `test_ref`는 테스트 한 번의 실행이 아니라 테스트를 가리킵니다. 테스트의 매개변수화·반복·동적 회차는 케이스 하나와 `result` 줄 하나로 합치며, 제목은 표시 이름입니다. 실패한 회차가 있으면 결과는 `FAIL`이나 `ERROR`이고, flaky `PASS`가 되지 않습니다. 소스가 클래스나 파일인 테스트는 클래스 이름이나 파일 경로로 부릅니다.
- 실패 뒤 재시도에서 통과한 테스트는 `"outcome":"PASS"`, `"flaky":true`, `"attempts"`(`2`~`100`)를 담은 `result` 줄 하나로 합칩니다.
- 모든 출력 파일은 같은 폴더의 임시 파일에 쓴 뒤 원자적으로 교체하며, UNC 경로, Windows 예약 장치명, 심볼릭 링크·정션을 거부합니다.
- JS·Python 어댑터는 공백으로 시작하거나 끝나는 경로, 글자 방향 제어 문자가 있는 경로, 링크나 파일을 `..`로 되짚는 경로, 링크인 프로젝트 루트도 거부합니다.

## 테스트 케이스 종류

모든 생산자는 테스트가 선언한 종류(`@VeridgerCase(kind)`, `veridgerCase({ kind })`, `@veridger_case(kind=)`, 감싸는 클래스에서 상속한 값 포함)를 케이스에 붙입니다. 선언된 종류가 없는 케이스는 프로젝트 루트의 `veridger-test-kinds.txt`가 그 케이스의 소스 경로에 정한 종류를 받습니다. 이 파일은 필수입니다. 매니페스트나 결과를 쓰는 생산자는 파일이 없거나, 일반 파일이 아니거나, 64 KiB보다 크거나, UTF-8이 아니거나, 읽을 수 없는 줄이 있으면 실행을 거부합니다.

이 파일에는 한 줄에 `<glob> = <KIND>` 규칙(글롭 = 종류) 하나를 씁니다. 빈 줄과 `#`으로 시작하는 줄은 무시합니다.

```text
**/src/integrationTest/** = INT
**/src/processTest/** = CLI
**/src/test/** = UNIT
```

- 글롭은 프로젝트 루트 기준 상대 경로(폴더 구분자 `/`)와 맞춥니다. `**`는 폴더 여러 개, `*`는 한 폴더 안의 문자들, `?`는 문자 하나와 맞습니다. 대소문자를 구분합니다.
- 처음 맞는 규칙이 이깁니다. 어떤 규칙과도 맞지 않는 경로는 `UNIT`입니다.
- 종류는 대문자 코드(`A`-`Z`로 시작하고 뒤에 `A`-`Z`, `0`-`9`, `_` 최대 31자)이며 서버의 활성 `TEST_CASE_KIND` 코드여야 합니다.
- 프로젝트 루트는 `veridger.project.root`(JUnit 5, Gradle, Maven), 리포터의 `projectRoot` 또는 `VERIDGER_PROJECT_ROOT`(JS), `--veridger-project-root`(pytest), `--root`(`tests-scan`)입니다.

어떤 생산자도 테스트나 파일의 이름으로 종류를 짐작하지 않습니다. 종류는 케이스의 영구 ID(`<PROJECT_CODE>-TC-<KIND>-<NNNN>`)의 일부이고 나중에 고칠 수 없습니다. 그래서 생산자마다 다르게 짐작하거나 `Uuid`를 `UI`로, `Client`를 `CLI`로 읽는 짐작은 잘못된 ID를 영구히 고정합니다. 선언된 종류와 `veridger-test-kinds.txt`의 규칙은 `tests-scan`, JUnit 5 어댑터, JS 리포터와 탐색기, pytest 플러그인 어디서나 같은 테스트에 같은 종류를 줍니다.

모든 생산자가 함께 따르는 규칙은 `adapters/contract/manifest-vectors.json`에 데이터로 한 번만 적습니다. 각 언어가 테스트를 부르는 이름(`test_ref`), 케이스가 받는 종류, 케이스의 글 필드와 태그를 다듬는 방법, 한 줄의 상한이 여기에 있습니다. 모든 생산자와 서버가 이 파일로 시험하므로 규칙 하나를 바꾸면 모든 생산자에서 한꺼번에 드러납니다.

## JUnit 5 어댑터

JUnit 5 어댑터는 `ledger-test-adapter` 모듈(`ledger-test-adapter.jar`, Java 25용 빌드, 런타임 의존성 없음)에 있습니다.
`META-INF/services/org.junit.platform.launcher.TestExecutionListener`로 `org.veridger.adapter.junit5.VeridgerTestExecutionListener`를 자동 등록하며, 출력 경로를 지정하지 않으면 아무 동작도 하지 않습니다.

JUnit 테스트는 다음 규칙에 따라 케이스와 결과가 됩니다.

- 동적 테스트는 URI로 자기 소스를 따로 밝혀도 `@TestFactory` 메서드의 `test_ref`로 합칩니다.
- 테스트 본문 밖의 실패는 관련 테스트가 통과했더라도 그 테스트의 `ERROR`입니다. `@AfterAll` 메서드가 실패하거나, 동적 테스트의 공급원이 일부를 실행한 뒤 실패하는 경우입니다.
- 여러 테스트가 같은 `test_ref`를 선언하고 그중 하나가 소스에서 꺼져 있으면, 순서와 관계없이 그 케이스는 `disabled`입니다.

### 설정 속성과 환경 변수

| 시스템 속성 | 환경 변수 | 용도 |
|---|---|---|
| `veridger.manifest.out` | `VERIDGER_MANIFEST_OUT` | 매니페스트 v2(`case`) NDJSON 출력 경로 |
| `veridger.results.out` | `VERIDGER_RESULTS_OUT` | 결과 v2(`result`) NDJSON 출력 경로 |
| `veridger.project.root` | `VERIDGER_PROJECT_ROOT` | 소스 경로를 상대 경로로 바꿀 기준 프로젝트 루트. `veridger-test-kinds.txt`가 있는 곳 |
| `veridger.framework` | `VERIDGER_FRAMEWORK` | `case` 줄의 프레임워크 표시(기본값 `junit5`) |
| `veridger.tool.name` | `VERIDGER_TOOL_NAME` | 헤더의 `tool` 값(기본값 `veridger-junit5-adapter`) |
| `veridger.tool.version` | `VERIDGER_TOOL_VERSION` | 헤더의 `tool_version` 값(기본값 `18.0.0`) |
| `veridger.source.roots` | `VERIDGER_SOURCE_ROOTS` | 경로 탐색에 쓸 쉼표 구분 테스트 소스 루트(프로젝트 루트 기준 상대 경로) |

### 테스트 실행 없이 목록 수집

컴파일된 테스트 클래스패스에서 `org.veridger.adapter.junit5.VeridgerJUnitDiscovery`를 실행하면 테스트 본문을 실행하지 않고 활성 및 `@Disabled` 테스트 목록을 수집합니다.

```sh
java -cp "build/classes/java/test:path/to/test-runtime/*:path/to/ledger-test-adapter.jar" \
  org.veridger.adapter.junit5.VeridgerJUnitDiscovery \
  --out=build/veridger/manifest.ndjson \
  --root=. \
  --classpath-root=build/classes/java/test \
  --include-tag=smoke \
  --exclude-tag=slow
```

반복 지정 가능한 `--include-tag=<tag>` 및 `--exclude-tag=<tag>` 옵션을 전달하면 매니페스트를 쓰기 전에 JUnit Platform 태그 필터로 수집 대상을 걸러냅니다. `--include-tags=<list>`와 `--exclude-tags=<list>`는 쉼표로 구분한 목록을 받으며, 빈 값은 아무것도 거르지 않습니다.

### 다중 포크 출력 병합

빌드가 여러 포크 JVM에서 테스트를 실행할 때는 `org.veridger.adapter.junit5.VeridgerNdjsonMerger`로 포크별 파일을 하나로 합칩니다. 병합기는 서버가 받는 파일만 받습니다. 각 줄을 서버 판독기의 한도와 텍스트 규칙으로 검사하고, 한 파일에서 같은 `test_ref`는 한 번만 허용합니다.

```sh
java -cp path/to/ledger-test-adapter.jar \
  org.veridger.adapter.junit5.VeridgerNdjsonMerger \
  --mode=results \
  --out=build/veridger/results.ndjson \
  build/veridger/fork-1-results.ndjson \
  build/veridger/fork-2-results.ndjson
```

`--mode=results`에서는 파일마다 별도의 실행으로 봅니다. 한 파일에서 실패하고 다른 파일에서 통과한 `test_ref`는 두 파일의 시도 횟수를 합친 `FAIL`(또는 `ERROR`)로 남으며, flaky `PASS`가 되지 않습니다. 한 파일 안에서 나온 flaky `PASS`는 flaky로 남습니다.

### Java 어노테이션 SDK (`@VeridgerCase`)

테스트 클래스나 메서드에 `org.veridger.adapter.junit5.VeridgerCase`(`ledger-test-adapter.jar` 포함, 런타임 의존성 없음)를 붙이면 장부 기록 ID를 포함하지 않고 안정적인 `testRef`·`kind`·`title`·`purpose`·`priority`·`tags`를 선언할 수 있습니다.

```java
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;

@VeridgerCase(kind = "UNIT", tags = {"billing"})
class CartTest {
    @Test
    @VeridgerCase(
            testRef = "cart::adds-item",
            title = "Adds item to cart",
            purpose = "Verify cart increments item count",
            priority = "P1",
            tags = {"smoke"})
    void addsItem() { }
}
```

JUnit 5 런타임 어댑터(`VeridgerTestExecutionListener`, `VeridgerJUnitDiscovery`)와 `ledger-cli tests-scan` 모두 `@VeridgerCase`를 동일하게 읽습니다. 장부 기록 ID가 포함된 `testRef`는 거부합니다.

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
  -Pveridger.manifest.out=build/veridger/manifest.ndjson \
  -Pveridger.include.tags=smoke \
  -Pveridger.exclude.tags=slow
```

두 스크립트 모두 루트 프로젝트 폴더를 프로젝트 루트로 쓰고, 프로젝트의 모든 소스 세트의 소스 폴더를 소스 루트로 넘깁니다. 그래서 `src/integrationTest/java`에 있는 케이스의 경로도 찾아지고 `veridger-test-kinds.txt`로 종류를 받습니다. 소스 루트를 직접 지정하려면 루트 프로젝트 기준 상대 경로로 `-Pveridger.source.roots`(또는 `veridgerTests.sourceRoots`)를 설정합니다.

어댑터 jar는 필수입니다. `-Pveridger.adapter.jar`(또는 `veridgerTests.adapterJar`)가 파일을 가리키지 않으면 어댑터 없이 테스트를 실행하는 대신 빌드가 실패합니다.

`veridgerDiscoverTests`는 `test`만이 아니라 프로젝트의 모든 시험 태스크를 다룹니다. 태스크마다 `veridgerDiscover<Task>Cases`가 그 태스크의 클래스(`testClassesDirs`)를 그 태스크의 클래스패스에서, 그 태스크 `useJUnitPlatform`의 `includeTags`·`excludeTags`와 `-Pveridger.include.tags` / `-Pveridger.exclude.tags`(또는 `veridger-tests.gradle`의 `veridgerTests.includeTags` / `veridgerTests.excludeTags`)로 지정한 쉼표 구분 태그로 발견합니다. 괄호 안의 쉼표는 태그를 나누지 않습니다. `veridgerDiscoverTests`는 그 결과를 매니페스트 하나로 합칩니다. `veridger-test-kinds.txt`가 바뀌면 구성 캐시를 쓸 때도 목록 수집을 다시 실행합니다.

두 스크립트는 모든 프로젝트의 평가가 끝난 뒤 시험 태스크를 읽습니다. 그 뒤에 만든 시험 태스크는 어댑터 없이 실행되거나 목록 수집에서 빠지는 대신 빌드를 실패시킵니다.

두 스크립트 모두 모든 시험 태스크의 클래스패스에 어댑터를 넣습니다. 실행한 태스크는 각자의 파일에 씁니다. `test`는 지정한 파일에 쓰고, 다른 태스크는 그 옆에 자기 이름이 붙은 파일에 씁니다(init 스크립트는 `<project>-<task>-<name>`, `veridger-tests.gradle`은 `<task>-<name>`). 다중 프로젝트 빌드에서는 init 스크립트가 `test`의 파일도 같은 방식으로 이름 짓고, `veridgerDiscoverTests`는 `<project>-<name>`에 씁니다. `<project>`는 루트 프로젝트이면 `root`, 하위 프로젝트이면 그 경로의 `:`를 `_`로 적은 이름입니다(`:app:core`는 `_app_core`). 두 스크립트 모두 프로젝트나 태스크 이름에서 ASCII 영문자·숫자·`.` 이외의 문자를 `~`와 네 자리 16진수로 적고(`a_b`는 `a~005Fb`), 대소문자만 다른 두 이름 가운데 뒤의 것은 `~2`로 끝냅니다. 그래서 두 프로젝트나 태스크가 같은 파일을 쓰는 일이 없습니다.

## Maven 래퍼

Maven 연동 파일은 `adapters/maven/`에 있습니다.

- `adapters/maven/veridger-profile.xml`: 그대로 넣는 프로파일 두 개입니다. `veridger-tests`는 `maven-surefire-plugin`을 구성하고(`rerunFailingTestsCount` 재시도가 `flaky` 결과로 합쳐지도록 단일 JVM 포크 재사용 설정 포함), `veridger-discover`는 목록 수집용 `exec-maven-plugin`을 구성합니다.
- `adapters/maven/veridger-maven.sh`와 `adapters/maven/veridger-maven.ps1`: Veridger 속성을 안전하게 `mvn test`에 전달하는 파일 전용 CLI 래퍼입니다. 래퍼는 어댑터를 클래스패스에 넣지 않으므로 Maven에 `-Pveridger-tests`를 넘깁니다. 래퍼는 Maven 실행 전에 지정한 파일을 지우고, Maven이 그 파일을 쓰지 않고 끝나면 실패하므로 이전 실행의 파일이 이번 실행의 파일로 통과하는 일이 없습니다.

두 프로파일을 모두 프로젝트에 복사합니다. `veridger-tests`에는 launcher를 따로 지정할 필요가 없습니다. Surefire가 프로젝트의 JUnit 버전에 맞는 launcher를 가져옵니다. `veridger-discover`는 `junit-platform-launcher`를 버전 없이 추가하므로 `dependencyManagement`가 버전을 정해야 합니다. JUnit BOM(`org.junit:junit-bom`)을 가져오거나 그 아티팩트를 직접 관리합니다. `ledger-test-adapter.jar`를 로컬에 설치한 뒤 테스트나 목록 수집을 실행합니다(목록 수집에는 두 프로파일이 모두 필요합니다).

```sh
mvn install:install-file -Dfile=path/to/ledger-test-adapter.jar \
  -DgroupId=org.veridger -DartifactId=ledger-test-adapter \
  -Dversion=18.0.0 -Dpackaging=jar

mvn test -Pveridger-tests
mvn test-compile exec:java@veridger-discover -Pveridger-tests,veridger-discover
```

태그 필터는 Maven 속성 `groups`와 `excludedGroups`로 지정합니다(예: `-Dgroups=smoke -DexcludedGroups=slow`). 프로파일이 두 속성을 Surefire와 목록 수집에 똑같이 넘기므로, 수집한 케이스가 실행하는 케이스와 같습니다. `veridger-tests`를 켜면 이 속성이 직접 설정한 Surefire의 `groups`·`excludedGroups` 요소를 대신하며, `default-test` 실행의 설정도 마찬가지입니다. 자기 값을 정한 다른 id의 `<execution>`은 그 값을 유지하므로, 그런 실행마다 같은 값으로 목록 수집을 한 번씩 실행합니다.

또는 셸 래퍼를 직접 실행합니다.

```sh
sh adapters/maven/veridger-maven.sh \
  --manifest-out=target/veridger/manifest.ndjson \
  --results-out=target/veridger/results.ndjson \
  -- -Pveridger-tests
```

## Jest 및 Vitest 어댑터

외부 패키지 의존성이 없는 CommonJS `.js` 리포터와 정적 목록 수집 도구가 `adapters/js/`에 있습니다.

- `adapters/js/veridger-manifest.js`: 공통 NDJSON 직렬화기, 키 정규화, 재시도 병합, 원자적 파일 쓰기 모듈입니다.
- `adapters/js/veridger-sdk.js` 및 `adapters/js/veridger-sdk.d.ts`: 네트워크 호출 없는 경량 `veridgerCase({ kind, testRef, title, purpose, priority, tags }, fn)` 래퍼입니다. `veridger-js-discover.js`, 세 JS 런타임 리포터(`veridger-jest-reporter.js`, `veridger-vitest-reporter.js`, `veridger-node-reporter.js`), `ledger-cli tests-scan`은 메타데이터를 테스트 소스에서 읽으므로, 호출 안에 객체 리터럴로 쓰고 값은 문자열 리터럴로 씁니다(`tags`는 문자열 하나 또는 문자열 배열). 변수에 담은 메타데이터, 펼침(`...`), 계산된 키, 실행할 때 정해지는 값은 조용히 버리지 않고 오류로 거부합니다. 예전 필드 `key`·`name`(지금은 `testRef`·`title`)과 알 수 없는 필드는 Vitest `meta.veridger` 객체에서도 그 필드를 밝힌 오류로 거부합니다.
- `adapters/js/veridger-jest-reporter.js`: Jest 사용자 지정 리포터(`VeridgerJestReporter`)입니다.
- `adapters/js/veridger-vitest-reporter.js`: Vitest 리포터(`VeridgerVitestReporter`, `onFinished`와 `onTestRunEnd` 모두 지원)입니다. 테스트 밖의 실패는 그 파일이나 스위트 이름의 `ERROR` 결과로, 어느 파일에도 속하지 않는 실행 오류는 `test_ref`가 `vitest-run-error`인 `ERROR` 결과로 기록합니다.
- `adapters/js/veridger-node-reporter.js`: `VERIDGER_MANIFEST_OUT` / `VERIDGER_RESULTS_OUT`으로 매니페스트와 결과 NDJSON을 기록하는 내장 `node:test` 리포터입니다. 중첩 `t.test()` 하위 테스트 키를 `veridger-js-discover.js` 및 `ledger-cli tests-scan`과 일치시키고, 훅(`before`/`after`) 실패와 원인 미상 스위트·파일 실패를 `ERROR`/`FAIL` 결과로 기록합니다.
- `adapters/js/veridger-jest-discover.js`와 `adapters/js/veridger-vitest-discover.js`: 사용자 코드를 실행하지 않고 정적으로 테스트 목록(`skip`, `xit`, `xtest`, `todo`, `describe.skip`, `xdescribe`, `node:test` `{ skip: true }` / `{ todo: true }`, `veridgerCase` 포함)을 수집하는 스크립트입니다.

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

ES 모듈 설정(`vitest.config.mjs`)에서는 리포터를 import하지 말고 경로로 지정합니다. Vitest 3은 설정이 경로로 import한 파일을 함께 묶으며, 그렇게 묶인 리포터는 로드되지 않습니다.

```js
export default {
  test: {
    reporters: [
      'default',
      [
        './adapters/js/veridger-vitest-reporter.js',
        {
          manifestOut: 'veridger/vitest-manifest.ndjson',
          resultsOut: 'veridger/vitest-results.ndjson'
        }
      ]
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

### JS/TS SDK (`veridgerCase`) 및 `node:test` 리포터

테스트 콜백을 `veridgerCase`로 감싸 안정적인 `testRef`·`kind`·`title`·`purpose`·`tags`를 선언하거나, 내장 `node:test` 리포터를 직접 실행할 수 있습니다.

```js
const { veridgerCase } = require('./adapters/js/veridger-sdk.js');

test('adds item', veridgerCase({
  kind: 'UNIT',
  testRef: 'cart::adds-item',
  title: 'Adds item to cart',
  purpose: 'Verify cart increments item count cleanly',
  tags: ['smoke']
}, () => {
  // test body
}));
```

`veridgerCase(...)`는 테스트 호출의 인자 하나 전체여야 합니다(괄호로 감싸는 것은 괜찮습니다). 다른 호출이나 조건식 안에 있으면 오류로 거부합니다.

```sh
VERIDGER_MANIFEST_OUT=veridger/node-manifest.ndjson \
VERIDGER_RESULTS_OUT=veridger/node-results.ndjson \
node --test --test-reporter=./adapters/js/veridger-node-reporter.js
```

## pytest 플러그인

pytest 플러그인은 `adapters/pytest/`(`veridger_pytest.py`, 이 파일이 가져다 쓰는 `veridger_sdk.py`, `pyproject.toml`)에 있으며 Python 표준 라이브러리와 pytest 훅만 사용합니다.

### 옵션과 환경 변수

| 옵션 | 환경 변수 | 용도 |
|---|---|---|
| `--veridger-manifest=<file>` | `VERIDGER_MANIFEST_OUT` | 매니페스트 v2(`case`) NDJSON 출력 경로 |
| `--veridger-results=<file>` | `VERIDGER_RESULTS_OUT` | 결과 v2(`result`) NDJSON 출력 경로 |
| `--veridger-project-root=<dir>` | `VERIDGER_PROJECT_ROOT` | 상대 경로 계산에 쓸 프로젝트 루트. `veridger-test-kinds.txt`가 있는 곳(기본값은 pytest 루트 경로) |
| `--veridger-framework=<name>` | `VERIDGER_FRAMEWORK` | `case` 줄의 프레임워크 표시(기본값 `pytest`) |

### 사용법

`pip install -e adapters/pytest`(또는 wheel)로 패키지를 설치하면 pytest가 `veridger_pytest` 진입점으로 플러그인을 자동 로드합니다. 진입점 이름이 모듈 이름과 같으므로 `-p veridger_pytest`는 같은 플러그인을 가리키며, 체크아웃에서도 쓰는 명령줄에 그대로 남겨도 됩니다. `-p no:veridger_pytest`는 플러그인을 끕니다.

```sh
pytest \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  --veridger-results=veridger/pytest-results.ndjson \
  pkg/test_cart.py
```

패키지를 설치하지 않고 저장소 체크아웃에서 직접 실행할 때는 `adapters/pytest`를 `PYTHONPATH`에 넣고 `-p veridger_pytest`로 플러그인을 지정합니다.

```sh
PYTHONPATH=adapters/pytest pytest -p veridger_pytest \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  --veridger-results=veridger/pytest-results.ndjson \
  pkg/test_cart.py
```

`--collect-only`를 추가하면 테스트를 실행하지 않고 매니페스트만 수집합니다.

```sh
pytest --collect-only \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  pkg
```

### Python 데코레이터 SDK (`@veridger_case`)

테스트 함수나 클래스에 `veridger_sdk.veridger_case`(`adapters/pytest/veridger_sdk.py` 제공, 표준 라이브러리만 사용)를 붙이면 `veridger_pytest`와 `ledger-cli tests-scan` 모두 동일한 `kind`·`test_ref`·`title`·`purpose`·`priority`·`tags`를 사용합니다.

```python
from veridger_sdk import veridger_case

@veridger_case(
    kind="UNIT",
    test_ref="cart::adds-item",
    title="Adds item to cart",
    purpose="Verify cart increments item count",
    priority="P1",
    tags=["smoke"],
)
def test_adds_item():
    assert True
```

## 정적 소스 스캐너 (`ledger-cli tests-scan`)

빌드 환경이 없거나 Java, JS/TS, Python 테스트가 함께 있는 저장소에서는 `ledger-cli tests-scan`으로 사용자 코드를 컴파일·실행하지 않고 소스코드에서 바로 테스트케이스를 추출할 수 있습니다.

```sh
java -jar ledger-cli.jar tests-scan src/test adapters/pytest/tests \
  --root=. \
  --lang=java,js,python \
  --out=veridger/scanned-manifest.ndjson
```

Java 소스는 스캐너가 직접 읽습니다. JS/TS와 Python 소스는 각 언어의 파서가 읽습니다. 스캐너는 `adapters/js/veridger-js-discover.js`와 `adapters/pytest/veridger_discover.py`(Python `ast` 모듈로 파싱하며 읽는 소스를 import하지 않음)를 담고 있으며, 셸 없이 `NODE_*`·`PYTHON*` 변수를 뺀 채 `node`(18 이상)와 `python3` 또는 `python`(3.9 이상)으로 실행합니다. 이들이 쓰는 케이스는 런타임 어댑터가 쓰는 케이스와 같습니다. 스캔할 파일이 있는데 런타임이 없는 언어는 시도한 명령을 밝히며 거부합니다. 그 언어의 파일은 `--lang`으로 뺄 수 있습니다. 그 언어가 파싱하지 못하는 소스는 파일과 줄을 밝히며 거부합니다.

각 케이스의 종류는 `--root`(지정하지 않으면 현재 폴더)의 `veridger-test-kinds.txt`로 [테스트 케이스 종류](#테스트-케이스-종류)에 따라 정합니다. `--out`을 생략하면 파일을 쓰지 않고 파일 수, 언어별 건수, 앞쪽 추출 키를 미리 출력합니다. `--ci --project=<id> --operation-key=<key> [--milestone=<name>|--milestone-id=<id>]`를 추가하면 CI 자격 증명(`VERIDGER_CI_TOKEN` 또는 `--oidc`)으로 추출된 매니페스트를 서버에 바로 동기화합니다. 작업 키는 실행마다 하나씩 직접 정합니다(예: CI 작업 ID, 최대 128자). CLI는 키를 만들어 내지 않으므로, 실패 뒤 같은 키로 같은 명령을 다시 실행하면 두 번 동기화하지 않고 서버가 처음 한 일을 재생합니다. 스캐너는 `.git`, `node_modules`, `build`, `target`, `dist`, `out`, `coverage`, `.venv`, `venv`, `__pycache__`, `.tox`, `.pytest_cache`, `.gradle`, `.idea`, `.next`, `.nuxt`, `.mypy_cache` 및 `2 MiB`를 초과하는 소스 파일을 건너뛰고, 최대 디렉터리 탐색 깊이 `64`와 중복 키 병합 시 태그 수 상한을 강제하며, 입력·출력·`--root`·`--oidc-token-file` 및 모든 상위 디렉터리의 심볼릭 링크·정션과 UNC 경로·드라이브 상대 경로·Windows 예약 장치명을 거부하고, 위 언어별 어댑터와 일치하는 키를 생성합니다.

스캐너는 모듈이나 클래스 본문 바로 아래에서 `=`, `+=`, `del`로 정한 `pytestmark`를 읽습니다. 값은 마크, 마크의 리스트, `pytestmark` 자신, 모듈 최상위에서 마크에 한 번만 붙인 이름일 수 있고, 리스트와 튜플은 `+`로 잇거나 `*`로 펼칠 수 있습니다. 조건 안의 대입이나 호출로 얻은 값 같은 그 밖의 사용은 짐작하지 않고 파일과 줄을 밝히며 거부합니다. 최종 값이 튜플인 경우처럼 pytest가 거부하는 값도 마찬가지입니다.

## 검증

어댑터가 만든 파일을 Veridger 서버에 동기화하거나 올리기 전에 `ledger-cli`로 로컬에서 검증합니다.

```sh
java -jar ledger-cli.jar tests-sync plan veridger/manifest.ndjson
java -jar ledger-cli.jar tests-upload plan veridger/results.ndjson
```

두 명령 모두 서버와 같은 파서와 제한으로 NDJSON 파일을 검사하고, 통과하면 `size`, `sha256`, 케이스·결과 건수를 출력합니다.
