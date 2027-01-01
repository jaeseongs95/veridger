# 테스트 클라이언트 어댑터

[English](test-adapters.md) · [가이드 목차](guide.ko.md)

테스트 클라이언트 어댑터는 프로젝트의 자동화된 시험을 Veridger의 테스트케이스와 잇습니다. 테스트케이스와 그 번호(예: `SHOP-TC-UNIT-0001`)는 서버에 있습니다. 시험 소스에는 시험의 종류와, 그 시험이 확인하는 테스트케이스의 번호만 적습니다.

Java(JUnit 5, Maven, Gradle), JavaScript/TypeScript(Jest, Vitest, `node:test`), Python(pytest, `unittest`)용 어댑터가 있고, 세 언어의 소스를 컴파일하거나 실행하지 않고 읽는 스캐너(`ledger-cli tests-scan`)가 있습니다. 모두 로컬 디스크에 파일만 쓰고 네트워크를 호출하지 않습니다. 모든 어댑터 소스는 `AGPL-3.0-or-later` 라이선스를 따릅니다.

## 패키지 받기

18.2.0부터 모든 릴리스는 언어별 어댑터를 릴리스와 같은 버전의 패키지로 제공합니다.

| 언어 | 패키지 | 저장소 | 릴리스의 파일 |
|---|---|---|---|
| Java | `org.veridger:ledger-test-adapter` | GitHub Packages(Maven) | `ledger-test-adapter.jar` |
| JavaScript/TypeScript | `@jaeseongs95/veridger-test-adapter` | GitHub Packages(npm) | `jaeseongs95-veridger-test-adapter-<version>.tgz` |
| Python | `veridger-pytest` | 없음: GitHub Packages에는 Python용 저장소가 없음 | `veridger_pytest-<version>-py3-none-any.whl` |

[릴리스](https://github.com/jaeseongs95/veridger/releases)의 파일은 로그인 없이 받을 수 있고 `SHA256SUMS`로 서명되어 있습니다([릴리스 검증](installation.ko.md#릴리스-검증) 참고). 세 파일은 18.2.0 릴리스부터 들어 있습니다.

```sh
npm install --save-dev ./jaeseongs95-veridger-test-adapter-18.4.0.tgz
pip install ./veridger_pytest-18.4.0-py3-none-any.whl
```

GitHub Packages는 공개 패키지에도 로그인을 요구합니다. 계정 이름과 `read:packages` 권한이 있는 토큰을 쓰고, 워크플로에서는 `GITHUB_TOKEN`을 씁니다. Gradle에서는 다음과 같이 합니다.

```kotlin
repositories {
    maven {
        url = uri("https://maven.pkg.github.com/jaeseongs95/veridger")
        credentials {
            username = providers.gradleProperty("githubUser").get()
            password = providers.gradleProperty("githubToken").get()
        }
        content { includeGroup("org.veridger") }
    }
}
```

npm에서는 프로젝트의 `.npmrc`에 적고, 토큰은 환경 변수에 둡니다.

```ini
@jaeseongs95:registry=https://npm.pkg.github.com
//npm.pkg.github.com/:_authToken=${GITHUB_TOKEN}
```

Gradle과 Maven용 스크립트(`adapters/gradle/`, `adapters/maven/`)는 저장소의 파일입니다. 쓰는 것을 릴리스의 태그에서 복사합니다.

## 시험에서 결과까지

### 1. 테스트케이스마다 번호 받기

서버에 테스트케이스를 만들면 응답에 번호가 들어 있습니다. 한 건은 `ledger_test_case_save`로, 한 번에 여러 건은 `ledger_batch`의 `op=test_case_save`로 만듭니다. 제목, 목적, 절차 등 나머지 필드는 모두 서버에 보관하며 소스에는 적지 않습니다.

번호에는 테스트케이스의 종류가 들어가고 나중에 바뀌지 않습니다. 그래서 그 케이스를 확인할 클래스의 종류로 만듭니다. 단위 시험 클래스면 `UNIT`, 통합 시험 클래스면 `INT`입니다.

아직 번호가 없는 시험을 종류, 경로와 함께 보려면 다음을 실행합니다.

```sh
java -jar ledger-cli.jar tests-scan src/test --root=. --unnumbered
```

### 2. 소스에 종류와 번호 적기

종류는 클래스나 파일 맨 위에 한 번 적습니다. 번호는 시험에 적습니다.

| | 종류(필수) | 번호 |
|---|---|---|
| Java | 최상위 시험 클래스에 `@VeridgerKind("UNIT")` | 시험 메서드에 `@VeridgerCase("SHOP-TC-UNIT-0001")` |
| JavaScript/TypeScript | 파일 맨 위에 `veridgerKind('UNIT');` 한 번 | `test('adds', veridgerCase('SHOP-TC-UNIT-0001', () => { }))` |
| Python | 클래스에 `@veridger_kind("UNIT")`, 또는 모듈에 `pytestmark = veridger_kind("UNIT")` | 시험 함수에 `@veridger_case("SHOP-TC-UNIT-0001")` |

모든 언어에 공통인 규칙은 [종류와 번호](#종류와-번호)에, 언어별 규칙은 [Java](#java), [JavaScript와 TypeScript](#javascript와-typescript), [Python](#python)에 있습니다.

### 3. 어댑터로 시험 실행하기

결과는 파일 두 개입니다. 시험 목록인 매니페스트와, 테스트케이스의 결과입니다. Gradle 프로젝트는 어댑터를 넣어 시험을 실행한 다음, 시험이 남긴 것을 두 파일로 합칩니다.

```sh
./gradlew --init-script adapters/gradle/veridger-init.gradle test \
  -Pveridger.adapter.jar=path/to/ledger-test-adapter.jar
java -jar ledger-cli.jar tests-join --parts=build/veridger/parts \
  --manifest-out=build/veridger/manifest.ndjson \
  --results-out=build/veridger/results.ndjson
```

프로젝트가 여럿인 빌드는 프로젝트마다 조각 폴더가 있으므로 `tests-join`에 폴더마다 `--parts`를 지정합니다.

보내기 전에 두 파일을 서버와 같은 방식으로 검사합니다.

```sh
java -jar ledger-cli.jar tests-sync plan build/veridger/manifest.ndjson
java -jar ledger-cli.jar tests-upload plan build/veridger/results.ndjson
```

### 4. 매니페스트 동기화하기

동기화는 어느 시험이 어느 테스트케이스를 확인하는지 서버에 알립니다. [큰 카탈로그 동기화하기](administration.ko.md#큰-카탈로그-동기화하기)에 설명된 대로 `ledger_test_sync`와 `ledger-cli tests-sync`로 매니페스트를 보냅니다. 동기화는 suite 하나의 시험 목록을 새로 바꾸고 프로젝트의 다른 suite는 건드리지 않습니다. 테스트케이스를 만들거나 고치지도 않습니다.

### 5. 결과 올리기

[큰 실행 보내기](administration.ko.md#큰-실행-보내기)에 설명된 대로 `ledger_test_results`와 `ledger-cli tests-upload`로 결과를 보냅니다. CI 작업에서는 `tests-scan --ci`와 `tests-upload --ci`로 4번과 5번을 할 수 있습니다.

시험이 코드를 얼마나 실행했는지도 남기려면 먼저 `tests-coverage`로 커버리지 보고서를 파일에 넣습니다([코드 커버리지](administration.ko.md#코드-커버리지)).

번호가 있는 시험만 결과를 갖습니다. 번호가 없는 시험이 몇 개였는지는 어댑터가 알려 줍니다.

## 종류와 번호

다음 규칙은 모든 언어에서 같습니다. 어댑터와 `tests-scan`은 문제를 한 번에 모두 알리고, 그때는 파일을 쓰지 않습니다.

종류:

- 시험 클래스(JavaScript는 파일)마다 종류가 필요합니다. 번호가 있는 시험이 하나도 없어도 필요합니다. 매니페스트 없이 결과만 쓰는 실행에서만 없어도 됩니다.
- 종류는 서버에서 사용 중인 `TEST_CASE_KIND` 코드입니다. `A`-`Z`로 시작하고 뒤에 `A`-`Z`, `0`-`9`, `_`가 31자까지 옵니다. 어댑터는 형식을, 서버는 사용 중인 코드인지를 확인합니다.
- 한 클래스의 종류는 하나입니다. 메서드, 안쪽 클래스, `describe` 블록에서 바꿀 수 없습니다. 종류가 다른 시험은 클래스나 파일을 나눕니다.
- 이름이나 경로로 종류를 짐작하지 않습니다.

번호:

- 번호는 서버가 발급한 그대로 `<PROJECT_CODE>-TC-<KIND>-<NNNN>` 형식으로 적습니다. 번호 속 종류는 클래스의 종류와 같아야 합니다.
- 시험 하나가 테스트케이스를 몇 개든 확인할 수 있으며 같은 번호는 한 번만 적습니다.
- 테스트케이스 하나는 시험 하나에 속합니다. 두 시험이 같은 번호를 쓰면 두 이름을 알리며 거부합니다.
- 시험은 선언된 곳을 기준으로 셉니다. 매개변수화한 시험의 각 값, 반복, 시험을 물려받은 하위 클래스의 실행은 모두 그 시험 하나의 결과를 이루는 부분입니다.
- 번호는 시험에만 적고 클래스나 `describe`에는 적지 않습니다.
- 번호 없는 시험은 허용되며 목록에 나옵니다. 프로젝트 설정 `test_case_id_required`로 번호를 필수로 만들 수 있습니다.
- 종류와 번호는 소스를 실행하지 않고 읽습니다. 계산한 값이 아니라 글자 그대로 적습니다.

## 파일

두 파일 모두 Veridger 테스트 매니페스트 v3입니다. UTF-8이고, 줄마다 JSON 객체 하나이며, 첫 줄은 헤더입니다. 형식은 [테스트 결과 파일](administration.ko.md#테스트-결과-파일)에 있습니다. 버전 2는 더 이상 받지 않습니다.

```
{"format_version":3,"kind":"header","tool":"veridger-junit5-adapter","tool_version":"18.4.0","suite":"backend","variant":"ubuntu"}
{"format_version":3,"kind":"test","name":"org.shop.CartTest.adds(int)","case_kind":"UNIT","case_ids":["SHOP-TC-UNIT-0001"],"framework":"junit5","path":"src/test/java/org/shop/CartTest.java"}
{"format_version":3,"kind":"result","case_id":"SHOP-TC-UNIT-0001","outcome":"FAIL","part_count":2,"parts":[{"name":"[2] qty=2","outcome":"FAIL","message":"expected 2 but was 1"},{"name":"[1] qty=1","outcome":"PASS"}]}
```

- **suite.** 한 프로젝트의 매니페스트를 서로 구분하는 이름입니다. 정하지 않으면 프레임워크 이름입니다. 백엔드 시험과 브라우저 시험처럼 매니페스트가 여럿이면 각각 다른 suite를 줍니다. 그러지 않으면 동기화할 때마다 서로의 시험 목록을 바꿔 버립니다.
- **variant.** `ubuntu`와 `windows`처럼 같은 시험을 여러 환경에서 돌릴 때의 환경 이름입니다. 선택 사항이며 결과에 쓰입니다.
- suite와 variant의 이름은 ASCII 영문자, 숫자, `.`, `_`, `-`로 64자까지이며 영문자나 숫자로 시작합니다.
- **이름.** 시험의 이름은 사람에게 보여 주고, 번호가 같은 두 시험을 구분하는 데 씁니다. 이름으로 테스트케이스를 찾지 않으므로 시험 이름은 자유롭게 바꿔도 됩니다.
- **disabled.** 소스에서 끈 시험은 매니페스트에 `"disabled":true`로 적고 결과 파일에는 적지 않습니다. 꺼진 테스트케이스의 결과가 있으면 서버가 그 파일을 거부하기 때문입니다. 실행 중에 건너뛰기로 한 시험은 활성으로 남고 결과가 `SKIP`입니다.
- **결과.** 테스트케이스의 결과는 부분 가운데 가장 나쁜 것입니다. `ERROR`, `FAIL`, `PASS` 순이고, 모든 부분을 건너뛰었으면 `SKIP`입니다. 부분은 실패한 것부터 서버가 읽는 한 줄의 크기 1MiB 안에서 모두 적고, 전체 수는 `part_count`에 적습니다.
- **재시도.** 실패한 뒤 다시 시도해 통과한 시험은 `"flaky":true`와 시도 횟수 `attempts`가 붙은 `PASS`입니다. 통과한 뒤의 시도가 실패하면 실패입니다. 매개변수화한 시험에서 실패한 값은 재시도가 아니므로 실패로 남습니다.
- **시험 밖의 실패.** 훅, 클래스, 파일, 폴더의 `conftest.py`에서 난 실패는 그것이 감싸는 번호 있는 시험 모두의 `ERROR`이며, `(outside the test)`라는 부분으로 적습니다. 그런 시험이 없으면 어댑터가 경고합니다. JUnit을 같은 JVM에서 다시 실행하면 거기서 실제로 실행되어 통과한 시험만 이 오류에서 벗어나고, 실행되지 않은 시험은 그대로 오류입니다.
- **글.** 메시지는 내용이 있는 첫 줄만 2,000자(부분은 500자)까지 남깁니다. 스택 트레이스와 시험의 출력은 쓰지 않으며, 메시지 속 장부 ID는 `[id]`로 바꿉니다.
- **프로젝트.** 파일에는 프로젝트를 적지 않습니다. 동기화하거나 올릴 때 지정합니다.
- **쓰기.** 파일은 대상 옆에 먼저 쓴 뒤 바꿔 넣으므로 쓰다 만 파일이 남지 않습니다. Java 어댑터는 이전 실행의 파일을 지우기 전부터 새 파일을 다 쓸 때까지 각 파일 옆의 `<file>.lock`을 잠급니다. 잠금이 잡혀 있는 것을 본 실행(테스트 안에서 다시 시작한 실행 포함)은 아무것도 기록하지 않고 파일을 그대로 두며 그 경로를 알리므로, 동시에 도는 실행에는 각각 다른 경로를 주십시오. 잠금 파일은 남아 있어도 해가 없습니다. 잠금 파일을 만들거나 열 수 없는 실행(그 자리에 폴더나 링크가 있음, 쓸 권한이 없는 파일이나 폴더, 읽기 전용 파일 시스템)도 같은 방식으로 거절하며 이유를 알립니다. 잠금을 지원하지 않는 파일 시스템에서만 잠금 없이 진행합니다. 거절된 JUnit 실행도 시험은 돌기 때문에 그 경로에 지난 실행의 파일이 남아 있을 수 있습니다. 그 파일을 올리지 마십시오. 링크, UNC 경로, Windows 장치 이름은 출력 대상으로 받지 않습니다. 공백이나 제어 문자로 시작하거나 끝나는 경로, 글의 방향을 바꾸는 문자가 든 경로, 드라이브 이름이 아닌 콜론이 든 경로도 거부합니다. 글자 때문에 거부되는 경로(위에서 링크를 뺀 경우)를 주어도 JUnit 실행의 시험은 실패하지 않습니다. 어댑터가 오류를 남기고 두 파일 모두 남기지 않으므로, 파일이 생겼는지 확인하고 경로를 고치십시오. 결과를 쓰지 않는 dry run은 결과 경로만 거부되면 manifest를 씁니다. `tests-join`과 Maven wrapper 스크립트는 오류로 끝나며 아무것도 바꾸지 않으므로 지난 실행의 파일이 남습니다. 그 파일을 올리지 마십시오.

모든 생산자가 함께 따르는 규칙은 `adapters/contract/manifest-vectors.json`에 데이터로 한 번만 적혀 있으며, 모든 생산자와 서버를 이 파일로 시험합니다.

## Java

어댑터는 `org.veridger:ledger-test-adapter`입니다([받는 곳](#패키지-받기)). Java 25용으로 빌드했고 자체 의존성이 없습니다. 어노테이션이 어댑터 안에 있으므로 시험을 실행할 때뿐 아니라 컴파일할 때도 클래스패스에 있어야 합니다. JUnit이 자동으로 불러오며, 출력 파일을 정하지 않으면 아무 일도 하지 않습니다.

```java
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class CartTest {
    @Test
    @VeridgerCase("SHOP-TC-UNIT-0001")
    void addsItem() { }

    @Test
    @VeridgerCase({"SHOP-TC-UNIT-0002", "SHOP-TC-UNIT-0007"})
    void refusesAGuest() { }
}
```

- `@VeridgerKind`는 최상위 클래스에 붙입니다. `@Nested` 클래스는 바깥 클래스의 종류를 쓰며 다른 종류를 적을 수 없습니다.
- 하위 클래스는 자기 종류를 적지 않으면 상위 클래스의 종류를 물려받습니다.
- 추상 클래스나 인터페이스의 시험은 실행하는 클래스의 종류를 씁니다. 그래서 추상 클래스에는 종류가 없어도 됩니다. 종류가 다른 클래스들이 같은 메서드를 실행하면 거부합니다. 시험 하나의 종류는 하나이기 때문입니다.
- `@VeridgerCase`는 메서드에만 붙입니다. 물려받은 메서드의 번호는 어느 하위 클래스가 실행하든 한 번만 셉니다.
- 번호와 종류는 문자열 리터럴이나 같은 파일의 `static final String` 상수로 적습니다. 다른 상수도 컴파일은 되지만 `tests-scan`이 읽지 못합니다.
- 시험의 이름은 선언한 클래스, 메서드, 매개변수 타입입니다. 예: `org.shop.CartTest$WhenEmpty.adds(int)`. 동적 시험은 `@TestFactory` 메서드에 속하고, `@ParameterizedClass`의 시험은 행의 수와 상관없이 각각 시험 하나입니다.
- `@ParameterizedClass`의 행을 만들지 못하면 그 시험들은 `ERROR`, 조건으로 건너뛰면 `SKIP`이며, `(outside the test)`라는 부분으로 적습니다.
- 시험을 실행하는 모든 클래스에서 `@Disabled`나 `@Ignore`로 꺼져 있을 때 그 시험은 `disabled`입니다.

### 설정

| 시스템 속성 | 환경 변수 | 용도 |
|---|---|---|
| `veridger.manifest.out` | `VERIDGER_MANIFEST_OUT` | 매니페스트 출력 파일 |
| `veridger.results.out` | `VERIDGER_RESULTS_OUT` | 결과 출력 파일 |
| `veridger.project.root` | `VERIDGER_PROJECT_ROOT` | 소스 경로의 기준이 되는 프로젝트 루트(기본값: 작업 폴더) |
| `veridger.suite` | `VERIDGER_SUITE` | 파일의 suite(기본값: 프레임워크) |
| `veridger.variant` | `VERIDGER_VARIANT` | 실행 환경(기본값: 없음) |
| `veridger.framework` | `VERIDGER_FRAMEWORK` | 시험 줄의 프레임워크(기본값 `junit5`) |
| `veridger.run.id` | 없음 | 빌드의 이름. 조각 폴더에 쓰는 파일 이름 앞에 붙으며 Gradle 스크립트가 설정함 |
| `veridger.source.roots` | `VERIDGER_SOURCE_ROOTS` | 경로를 찾을 시험 소스 폴더. 쉼표로 구분하며 프로젝트 루트 기준 상대 경로 |
| `veridger.tool.name` | `VERIDGER_TOOL_NAME` | 헤더의 `tool`(기본값 `veridger-junit5-adapter`) |
| `veridger.tool.version` | `VERIDGER_TOOL_VERSION` | 헤더의 `tool_version`(기본값 `18.4.0`) |

어댑터는 속성을 JUnit의 설정 파라미터로 읽으므로 `junit-platform.properties`에 적어도 됩니다. 속성이 환경 변수보다 우선합니다.

종류가 없거나 번호가 잘못되면 어댑터는 모든 문제를 로그로 남기고 두 파일 모두 쓰지 않습니다. Java 어댑터는 JDK의 `System.Logger`로 `org.veridger.adapter.junit5` 아래에 남기며, 따로 설정하지 않으면 표준 오류로 나갑니다. 시험의 결과는 그대로입니다. Gradle에서는 이때 `tests-join`이 파일 만들기를 거부하고(문제를 읽으려면 시험 태스크를 `--info`로 실행), Maven 래퍼 스크립트는 실패합니다.

### Gradle

`adapters/gradle/`의 Groovy 스크립트 두 개가 어댑터를 연결합니다.

- `adapters/gradle/veridger-init.gradle`은 `--init-script`로 넘기며 빌드 스크립트를 고치지 않습니다.
- `adapters/gradle/veridger-tests.gradle`은 빌드 스크립트에 적용(`apply from:`)하고 확장 `veridgerTests`로 설정합니다.

두 스크립트는 태스크를 추가하지 않습니다. 늦게 등록한 것까지 빌드의 시험 태스크에 적용되며, 설정 캐시와 격리된 프로젝트(isolated projects)에서도 동작합니다. `main`을 제외한 모든 소스 세트의 런타임 클래스패스에 어댑터를 넣으므로, 소스 세트에서 클래스패스를 가져오는 시험 태스크에는 어댑터가 들어갑니다. 그렇지 않은 태스크에는 경고합니다. 어노테이션은 시험을 컴파일할 때도 있어야 하므로, 빌드의 시험 의존성에 어댑터를 추가합니다. `testImplementation("org.veridger:ledger-test-adapter:18.4.0")`를 쓰거나, 릴리스에서 받은 파일로 `testImplementation(files("path/to/ledger-test-adapter.jar"))`를 씁니다.

어댑터가 들어간 시험 태스크는 항상 실행합니다. 최신 상태(up-to-date)로 건너뛰거나 빌드 캐시에서 가져오지 않으므로 결과는 지금 실행한 것입니다. 태스크의 JVM마다 `<build folder>/veridger/parts/<task>`에 자기 파일을 쓰고, 태스크는 실행 전에 그 폴더를 비웁니다. 조각 폴더를 비우기 전부터 그것을 쓰는 마지막 태스크가 끝날 때까지 빌드가 `<build folder>/veridger/parts.lock`을 잠그므로, 같은 프로젝트의 다른 빌드는 결과를 섞지 않고 오류로 실패합니다. `tests-join`은 빌드가 끝난 뒤에 실행하십시오. `parts`나 태스크의 폴더가 링크이거나 잠금 파일을 열 수 없을 때도 빌드가 실패합니다.

실행 예는 [3번](#3-어댑터로-시험-실행하기)에 있습니다. 시험을 실행하지 않고 매니페스트만 쓰려면(JUnit Platform 1.10 이상) `-Pveridger.discover=true`로 시험 태스크를 실행하고 매니페스트만 합칩니다.

```sh
./gradlew --init-script adapters/gradle/veridger-init.gradle test \
  -Pveridger.adapter.jar=path/to/ledger-test-adapter.jar -Pveridger.discover=true
java -jar ledger-cli.jar tests-join --parts=build/veridger/parts \
  --manifest-out=build/veridger/manifest.ndjson
```

목록에는 실행한 태스크의 시험이 그 태스크의 태그 조건대로 들어갑니다.

| init 스크립트 | `veridgerTests` | 용도 |
|---|---|---|
| `-Pveridger.adapter.jar` | `adapterJar` | 어댑터. 필수이며 파일이 아니면 빌드가 실패함 |
| 없음 | `adapterFiles` | `adapterJar` 대신 씀. 빌드가 직접 만들거나 가져오는 어댑터의 파일 모음 |
| `-Pveridger.suite` | `suite` | 파일의 suite |
| `-Pveridger.variant` | `variant` | 실행 환경 |
| `-Pveridger.framework` | `framework` | 시험 줄의 프레임워크(기본값 `junit5`) |
| 없음 | `projectRoot` | 파일에 적는 경로의 기준 폴더(기본값: 빌드의 루트 폴더). 포함된 빌드(included build)는 자기 저장소의 폴더를 지정함 |
| `-Pveridger.source.roots` | `sourceRoots` | 시험 소스 폴더. 프로젝트 루트 기준 상대 경로(기본값: 모든 소스 세트의 폴더) |
| `-Pveridger.discover=true` | `discover` | 시험을 실행하지 않고 목록만 만듦 |
| 없음 | `enabled` | `false`이면 시험 태스크를 그대로 둠 |

- `tests-join`은 가장 최근 실행의 파일만 합칩니다. 다시 실행하지 않은 시험 태스크의 파일처럼 이전 실행의 파일은 제외하고 경고에 적습니다.
- 시험 JVM이 여럿인 태스크(`maxParallelForks`, `forkEvery`)도 JVM 하나일 때처럼 합칩니다. 여러 클래스가 물려받은 시험은 클래스마다 부분 하나가 됩니다. 끝까지 쓰지 못한 JVM이 있으면 `tests-join`은 파일을 만들지 않습니다.
- 태스크의 폴더 이름은 태스크 이름입니다. ASCII 영문자, 숫자, `.`이 아닌 문자는 `~`와 네 자리 16진수로 적습니다(`a_b`는 `a~005Fb`). 대소문자만 다른 두 이름 가운데 뒤의 것은 `~2`로 끝납니다.

### Maven

`adapters/maven/veridger-profile.xml`에는 프로젝트에 복사할 프로파일이 있습니다. `veridger-tests`는 실행용, `veridger-discover`는 목록 수집용이고, 나머지 두 개는 명령줄의 태그를 위해 Maven이 알아서 켭니다. 모두 복사합니다. Maven은 설정에 적힌 [저장소](#패키지-받기)에서 어댑터를 받습니다. 저장소를 쓰지 않으면 릴리스에서 받은 파일을 먼저 로컬 저장소에 설치합니다.

```sh
mvn install:install-file -Dfile=path/to/ledger-test-adapter.jar \
  -DgroupId=org.veridger -DartifactId=ledger-test-adapter \
  -Dversion=18.4.0 -Dpackaging=jar

mvn test -Pveridger-tests
mvn test-compile exec:java@veridger-discover -Pveridger-discover
```

- 프로파일이 어댑터를 시험 의존성으로 추가합니다. 소스에서 어노테이션을 쓰면 프로파일 없는 빌드에도 그 의존성이 필요합니다.
- suite와 variant는 `-Dveridger.suite=<name>`과 `-Dveridger.variant=<name>`으로 정합니다.
- 태그는 `-Dgroups=<tags>`와 `-DexcludedGroups=<tags>`로 거릅니다. 각각 직접 쓴 Surefire 설정의 `groups`나 `excludedGroups`를 실행 `default-test`의 것까지 바꾸며, 주지 않은 것은 직접 쓴 값이 그대로 남습니다. 태그용 프로파일은 속성을 주면 `veridger-tests` 없는 빌드에서도 켜집니다.
- 목록 수집은 `default-test`의 태그를 읽으므로 그 실행이 돌리는 시험을 적습니다. id가 다른 실행은 자기 태그를 유지합니다. 그 실행을 위해 같은 태그와 별도의 파일(`-Dveridger.manifest.out=<file>`)로 목록 수집을 한 번 더 합니다. 파일을 따로 지정하지 않으면 첫 매니페스트를 덮어씁니다.
- 목록 수집은 빌드에 선언된 JUnit에 맞는 JUnit Platform launcher를 씁니다. 빌드에 launcher가 선언되지 않았으면 Maven이 가져오므로 JUnit BOM도 버전 지정도 필요 없습니다.
- 프로파일은 JVM 하나를 재사용해 시험을 실행합니다. 그래야 `rerunFailingTestsCount`의 재시도를 한 시험의 시도로 셉니다.

래퍼 스크립트 `adapters/maven/veridger-maven.sh`와 `adapters/maven/veridger-maven.ps1`은 설정을 넣어 Maven을 실행합니다. 지정한 파일을 먼저 지우고, Maven에는 같은 폴더의 이번 실행만의 이름에 쓰게 한 뒤 지정한 경로로 옮깁니다(테스트가 실패해도 옮깁니다). Maven이 파일을 쓰지 않고 끝나거나 그 자리에 링크를 남기면 실패합니다. 그래서 이전 실행이나 다른 실행의 파일, 다른 곳의 파일이 이번 실행의 파일로 통과하지 않습니다. 어댑터가 거부하는 경로([파일](#파일) 참고)와 링크, 정션, 파일을 거쳐 가는 경로는 거부하고 아무것도 지우지 않습니다. 어댑터는 추가하지 않으므로 `--` 뒤에 프로파일을 지정합니다.

```sh
sh adapters/maven/veridger-maven.sh \
  --manifest-out=target/veridger/manifest.ndjson \
  --results-out=target/veridger/results.ndjson \
  --suite=backend \
  -- -Pveridger-tests
```

### 빌드 도구 없이 목록 수집

`VeridgerJUnitDiscovery`는 컴파일된 클래스에서 시험을 실행하지 않고 찾습니다.

```sh
java -cp "build/classes/java/test:path/to/test-runtime/*:path/to/ledger-test-adapter.jar" \
  org.veridger.adapter.junit5.VeridgerJUnitDiscovery \
  --out=build/veridger/manifest.ndjson \
  --root=. \
  --suite=backend \
  --classpath-root=build/classes/java/test \
  --exclude-tag=slow
```

`--include-tag`와 `--exclude-tag`는 JUnit 태그 식을 하나씩 받으며 반복할 수 있습니다. `--include-tags`와 `--exclude-tags`는 쉼표로 구분한 목록을 받습니다. `--select-package`와 `--select-class`는 이름으로 시험을 고릅니다.

### 여러 파일 합치기

`VeridgerNdjsonMerger`는 여러 JVM이나 태스크의 파일을 하나로 합칩니다.

```sh
java -cp path/to/ledger-test-adapter.jar \
  org.veridger.adapter.junit5.VeridgerNdjsonMerger \
  --mode=results \
  --out=build/veridger/results.ndjson \
  build/veridger/fork-1-results.ndjson \
  build/veridger/fork-2-results.ndjson
```

- `--mode=manifest`는 매니페스트를 합칩니다. 여러 파일에 있는 시험은 시험 하나이고, 모든 파일에서 꺼져 있을 때만 disabled입니다. 서로 어긋나는 파일은 거부합니다.
- `--mode=results`는 파일마다 별도의 실행으로 봅니다. 한 파일에서 실패하고 다른 파일에서 통과한 테스트케이스는 실패이며 flaky가 아닙니다.
- suite가 다른 파일을 합치려면 출력의 `--suite`를 지정해야 합니다.
- variant가 다른 파일은 합칠 수 있습니다. 이때 부분마다 자기 variant를 적고 헤더에는 적지 않습니다.
- 값은 그대로 옮기고, 메시지, 경로, 프레임워크 이름 속 장부 ID만 `[id]`로 바꿉니다. 합친 결과가 서버가 읽는 길이보다 길면 거부합니다.
- 입력 파일의 경로에도 출력과 같은 규칙을 적용합니다([파일](#파일) 참고). 링크 아래의 파일, UNC 경로, 장치 이름은 거부합니다.

## JavaScript와 TypeScript

리포터는 Jest 29와 30, Vitest 4와 5, Node.js 24의 `node:test`를 실제로 실행해 시험합니다.

패키지는 `@jaeseongs95/veridger-test-adapter`입니다([받는 곳](#패키지-받기)). 의존성이 없습니다. 파일이 CommonJS이므로 프로젝트의 `package.json`에 `"type": "module"`이 있어도 불러올 수 있습니다. 함수를 가져올 때는 파일 이름 `veridger-sdk.js`까지 적습니다. 목록 수집이 그 이름으로 SDK를 알아보므로 패키지에 main 파일을 두지 않았습니다.

```js
const { veridgerCase, veridgerKind } = require('@jaeseongs95/veridger-test-adapter/veridger-sdk.js');

veridgerKind('UNIT');

test('adds an item', veridgerCase('SHOP-TC-UNIT-0001', () => {
  // test body
}));

test('refuses a guest', veridgerCase(['SHOP-TC-UNIT-0002', 'SHOP-TC-UNIT-0007'], async () => {
  // test body
}));
```

리포터, 목록 수집, `tests-scan`은 시험 파일의 소스에서 이 호출을 읽습니다.

- `veridgerKind`는 파일의 최상위에, 첫 시험보다 앞에, 독립된 문장으로 한 번만 적습니다.
- `veridgerCase`는 인자 두 개를 받습니다. 글자 그대로 적은 번호 하나나 번호의 배열, 그리고 콜백입니다. 시험의 콜백 인자 전체여야 하며, 괄호로 감싸는 것은 괜찮습니다. 제목 다음, 또는 옵션 다음의 인자만 콜백입니다.
- 둘 다 이 이름 그대로 가져옵니다. 이름을 바꿔 가져오면 거부합니다. `sdk.veridgerCase`처럼 앞에 모듈 이름을 붙이는 것은 됩니다.
- 모듈은 `import`나 `const sdk = require('@jaeseongs95/veridger-test-adapter/veridger-sdk.js')` 같은 선언으로 가져와 함수 이름으로 씁니다. 시험 본문 밖에서 계산된 키(`sdk[name]`)를 쓰거나, 함수나 다른 변수에 넘기는 것처럼 모듈을 통째로 쓰면 거부합니다. 번호를 놓칠 수 있기 때문입니다. 시험의 인자 안에서 `veridgerCase`가 아닌 호출에 적은 번호도, 함수를 받는 다른 호출에 적은 번호도 거부합니다.
- 번호가 있는 시험의 제목은 글자 그대로 적어야 합니다. 같은 `describe` 안에서 제목이 같은 두 시험에는 번호를 붙일 수 없습니다. 실행할 때 구분할 수 없기 때문입니다.
- 번호가 있는 `.each` 시험의 제목에는 `adds %d items`처럼 자리 표시 말고도 글자가 있어야 합니다. 실행 중에 나온 제목이 여러 시험에 들어맞으면 거부합니다.
- 시험과 그 하위 시험(`t.test`) 양쪽에 번호를 붙일 수 없습니다. 번호가 있는 시험의 하위 시험은 그 결과의 부분입니다.
- 시험의 이름은 파일 경로, 감싸는 `describe` 블록의 제목, 자기 제목입니다. 예: `src/cart.test.js > Cart > adds an item`.
- `skip`, `todo`, `xit`, `xtest`, `xdescribe`는 시험을 끕니다. `node:test`의 옵션에서는 `skip`이나 `todo`에 적은 값이 `false`, `undefined`, 빈 글이 아니면 마찬가지로 끕니다. 같은 옵션을 두 번 적으면 마지막 것을 따릅니다. 이름이나 호출이 든 값은 실행이 정합니다. 그 밖에 리터럴, 부호 붙은 리터럴, 리터럴의 합이 아닌 식은 거부합니다.
- 시험 본문 밖에서 두 이름을 다른 방식으로 쓰면 파일과 줄을 알리며 거부합니다. 옵션은 이름과 값으로 적습니다. 펼침(`...`), 메서드, 값 없는 `skip`·`todo`, `['skip']`처럼 문자열 하나가 아닌 계산된 키는 거부합니다. 옵션이나 호출 뒤에는 `as Fn` 같은 단순한 타입 단언만 올 수 있습니다. 괄호, 문자열, 주석이 끝나지 않는 파일은 거부합니다.
- 실행이 중단되었거나, `bail` 때문에 일찍 끝났거나, 실패한 시험이 없는데도 실행 자체가 실패하면 리포터가 실패하지 않은 시험들을 `ERROR`로 기록합니다. 통과한 뒤의 시도가 실패하면 실패입니다.
- 실행이 결과 없이 남긴 시험은 `SKIP`이 아니라 `ERROR`입니다. `node:test`에서 한 파일의 프로세스가 시험보다 먼저 끝나면 그 파일의 시험들이 `ERROR`이고, 다른 파일의 결과는 그대로입니다. 그 프로세스가 0과 1이 아닌 종료 코드로 끝나거나, 시험이 끝난 뒤에 그 시험이 만든 오류가 나도 같습니다. 실행 프로세스 자체가 강제로 끝나면 파일을 쓰지 않습니다.

### 설정

| 리포터 옵션 | 환경 변수 | 용도 |
|---|---|---|
| `manifestOut` | `VERIDGER_MANIFEST_OUT` | 매니페스트 출력 파일 |
| `resultsOut` | `VERIDGER_RESULTS_OUT` | 결과 출력 파일 |
| `projectRoot` | `VERIDGER_PROJECT_ROOT` | 경로의 기준이 되는 프로젝트 루트 |
| `suite` | `VERIDGER_SUITE` | 파일의 suite(기본값: 프레임워크) |
| `variant` | `VERIDGER_VARIANT` | 실행 환경(기본값: 없음) |
| `framework` | `VERIDGER_FRAMEWORK` | 시험 줄의 프레임워크(기본값: 리포터의 프레임워크) |

옵션이 환경 변수보다 우선합니다. 파일을 쓸 수 없으면 리포터가 이유를 알리고 프로세스는 실패로 끝납니다. 시험의 결과는 그대로입니다.

### Jest

`jest.config.js`에 리포터를 추가합니다.

```js
module.exports = {
  reporters: [
    'default',
    [
      '@jaeseongs95/veridger-test-adapter/veridger-jest-reporter.js',
      {
        manifestOut: 'veridger/jest-manifest.ndjson',
        resultsOut: 'veridger/jest-results.ndjson',
        suite: 'frontend'
      }
    ]
  ]
};
```

Jest는 `beforeAll`, `beforeEach`, `afterEach`의 실패를 각 시험의 실패로 알립니다. 그래서 그런 시험은 `ERROR`가 아니라 `FAIL`입니다. `bail`로 끝날 때는 시작하지 않은 파일을 알려 주지 않으므로, 그 파일의 시험은 결과에 줄이 없습니다.

### Vitest

어댑터는 Vitest 4와 5를 지원합니다. 더 낮은 Vitest에서 매니페스트나 결과 파일을 요청받은 리포터는 지원 버전을 알리는 메시지와 함께 실행을 중단합니다. `vitest.config.js`나 `vitest.config.ts`에 리포터를 경로로 지정합니다. import하지 않습니다.

```js
export default {
  test: {
    reporters: [
      'default',
      [
        '@jaeseongs95/veridger-test-adapter/veridger-vitest-reporter.js',
        {
          manifestOut: 'veridger/vitest-manifest.ndjson',
          resultsOut: 'veridger/vitest-results.ndjson',
          suite: 'frontend'
        }
      ]
    ]
  }
};
```

Vitest는 `beforeEach`와 `afterEach`의 실패를 시험의 실패로 알립니다. 그래서 그런 시험은 `ERROR`가 아니라 `FAIL`입니다.

### `node:test`

```sh
VERIDGER_MANIFEST_OUT=veridger/node-manifest.ndjson \
VERIDGER_RESULTS_OUT=veridger/node-results.ndjson \
node --test --test-reporter=@jaeseongs95/veridger-test-adapter/veridger-node-reporter.js
```

### 실행 없이 목록 수집

`veridger-jest-discover.js`와 `veridger-vitest-discover.js`는 지정한 폴더 아래의 시험 파일을 실행하지 않고 읽습니다.

```sh
node node_modules/@jaeseongs95/veridger-test-adapter/veridger-jest-discover.js \
  --out=veridger/jest-manifest.ndjson \
  --root=. \
  --suite=frontend \
  src
```

## Python

패키지는 `veridger-pytest`입니다([받는 곳](#패키지-받기)). 표준 라이브러리와 pytest만 씁니다. Python 3.10 이상과 pytest 8.0 이상이 필요합니다.

```python
import pytest
from veridger_sdk import veridger_case, veridger_kind

pytestmark = veridger_kind("UNIT")


@veridger_case("SHOP-TC-UNIT-0001")
def test_adds_item():
    assert True


@veridger_case("SHOP-TC-UNIT-0002", "SHOP-TC-UNIT-0007")
@pytest.mark.parametrize("guest", ["a", "b"])
def test_refuses_a_guest(guest):
    assert guest


class TestStore:
    @veridger_case("SHOP-TC-UNIT-0003")
    def test_saves(self):
        assert True
```

- `veridger_kind`는 모듈의 `pytestmark`에 적어 그 모듈의 모든 함수와 클래스에 적용하거나, 시험 함수가 없는 모듈의 각 클래스에 붙입니다. 클래스에 모듈과 다른 종류를 적을 수 없으므로, 종류가 다른 시험은 다른 모듈에 둡니다. 함수나 클래스의 `pytestmark`에는 쓸 수 없습니다.
- 다른 마크도 쓰려면 리스트로 적습니다. 예: `pytestmark = [veridger_kind("UNIT"), pytest.mark.slow]`.
- 클래스 안의 클래스는 바깥 클래스의 종류를 씁니다. 하위 클래스는 기반 클래스의 종류를 물려받습니다.
- `veridger_case`는 함수와 메서드에 붙입니다. 번호를 글자 그대로 차례로 적고, 이름 있는 인자는 받지 않으며, 함수 하나에 한 번만 붙입니다.
- 둘 다 이 이름 그대로 가져오거나 `veridger_sdk.veridger_case`처럼 씁니다.
- 시험의 이름은 모듈, 선언한 클래스, 함수입니다. 예: `pkg.test_cart.TestStore.test_saves`.

플러그인은 클래스를 Python과 똑같이 봅니다. `tests-scan`은 파일을 하나씩 읽고 실행하지 않으므로 네 가지 제한이 있습니다.

- 다른 모듈에 있는 기반 클래스를 보지 못합니다. 거기에서 종류를 물려받는 클래스에는 종류를 다시 적습니다.
- `pytestmark`는 모듈이나 클래스에서 `=`, `+=`, `del`로 직접 정하고 값이 그 자리에 적힌 마크일 때만 읽습니다. 리스트와 튜플은 `+`로 잇거나 `*`로 펼칠 수 있습니다. 조건 안의 대입이나 호출로 얻은 값은 파일과 줄을 알리며 거부합니다.
- `pytest`나 `mark` 같은 이름에 소스가 자기 값(상수, 리스트, 딕셔너리, `lambda`, 컴프리헨션 같은 적어 놓은 값, `SimpleNamespace(...)`, 함수, 클래스)을 준 뒤 그 이름에서 읽은 마크는 파일과 줄을 알리며 거부합니다.
- `skipif`, `skipIf`, `skipUnless`는 조건이 리터럴이거나 리터럴에 `not`을 붙인 것일 때만 판단합니다. 조건이 그 밖의 식인 시험은 매니페스트에 켜진 채로 남고, 플러그인은 조건이 참이면 꺼진 시험으로 알립니다.

소스는 UTF-8이어야 합니다.

### 설정

| 옵션 | 환경 변수 | 용도 |
|---|---|---|
| `--veridger-manifest=<file>` | `VERIDGER_MANIFEST_OUT` | 매니페스트 출력 파일 |
| `--veridger-results=<file>` | `VERIDGER_RESULTS_OUT` | 결과 출력 파일 |
| `--veridger-project-root=<dir>` | `VERIDGER_PROJECT_ROOT` | 경로의 기준이 되는 프로젝트 루트(기본값: pytest의 루트 경로) |
| `--veridger-suite=<name>` | `VERIDGER_SUITE` | 파일의 suite(기본값: 지정한 프레임워크, 없으면 `pytest`) |
| `--veridger-variant=<name>` | `VERIDGER_VARIANT` | 실행 환경(기본값: 없음) |
| `--veridger-framework=<name>` | `VERIDGER_FRAMEWORK` | 시험 줄의 프레임워크(기본값: `unittest.TestCase`이면 `unittest`, 아니면 `pytest`) |

### 실행

패키지를 설치하면 pytest가 플러그인을 자동으로 불러옵니다. `-p no:veridger_pytest`는 플러그인을 끕니다.

```sh
pytest \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  --veridger-results=veridger/pytest-results.ndjson \
  pkg/test_cart.py
```

Veridger 저장소를 복제한 곳에서는 설치하지 않고 쓸 수 있습니다. 폴더와 플러그인을 지정합니다.

```sh
PYTHONPATH=adapters/pytest pytest -p veridger_pytest \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  --veridger-results=veridger/pytest-results.ndjson \
  pkg/test_cart.py
```

pytest-xdist를 써도 매니페스트와 결과는 시각과 소요 시간, 한 시험의 부분들이 놓이는 순서를 빼고 쓰지 않을 때와 같습니다. 어댑터의 시험이 `-n0`, `-n <number>`, `-n auto`와 `--dist`의 `load`(기본값), `loadfile`, `loadscope`, `loadgroup`, `worksteal`을 비교합니다. `--dist=each`에서도 매니페스트는 같고, 작업 프로세스마다 실행한 것을 각각 한 번의 시도로 셉니다. 작업 프로세스를 멎게 한 시험은 다른 작업 프로세스에서 다시 통과해도 `ERROR`로 기록합니다. 작업 프로세스를 쓰는 실행이 모든 시험을 돌리기 전에 멈추면(`-x`를 썼거나 작업 프로세스가 너무 많이 멎은 때) 매니페스트에는 작업 프로세스가 보고한 시험만 들어갑니다. 이때는 매니페스트를 `--collect-only`로 씁니다.

pytest-rerunfailures가 다시 실행한 시험(`--reruns`)은 마지막 시도가 통과하면 flaky `PASS`입니다. 어댑터의 시험은 두 플러그인을 실제로 실행합니다(pytest-xdist 3.9.0, pytest-rerunfailures 16.7).

파일이나 폴더를 수집하지 못하면 플러그인은 소스에서 시험을 읽습니다. pytest의 루트 폴더와 프로젝트 루트 양쪽 안에 있는 파일만 읽고, 다른 파일이면 아무것도 쓰지 않고 까닭을 말합니다.

스스로 건너뛰는 폴더의 파일을 읽을 수 없으면, 결과만 쓰는 실행은 그 파일을 경고로 알립니다. 매니페스트를 쓰는 실행은 거부됩니다.

`--collect-only`를 추가하면 시험을 실행하지 않고 매니페스트만 씁니다.

## 소스 스캔(`ledger-cli tests-scan`)

`tests-scan`은 Java, JavaScript/TypeScript, Python 소스의 시험을 컴파일하거나 실행하지 않고 읽습니다. 빌드할 수 없는 곳이나, 여러 언어의 시험을 매니페스트 하나로 만들 때 씁니다.

```sh
java -jar ledger-cli.jar tests-scan src/test adapters/pytest \
  --root=. \
  --suite=shop \
  --out=veridger/manifest.ndjson
```

- 어댑터와 같은 시험, 이름, 종류, 번호를 찾습니다.
- 시험을 물려받는다면 상위 클래스의 파일도 함께 지정합니다. 지정한 파일에 상위 클래스가 없으면 그 클래스의 시험과 종류를 물려받을 수 없습니다.
- 시험의 프레임워크가 여럿이면 `--suite`가 필수입니다. `--framework`는 모든 시험에 프레임워크 하나를 줍니다.
- `--unnumbered`는 파일을 쓰지 않고 번호 없는 시험을 나열합니다. `--out`과 `--unnumbered`가 모두 없으면 개수와 앞쪽 시험을 출력합니다.
- JUnit 5, JUnit 4, TestNG는 Java 파일의 import로 구분합니다.
- JavaScript와 Python 파일은 그 언어로 읽습니다. 스캐너가 자신이 담고 있는 `veridger-js-discover.js`를 `node`(22 이상)로, `veridger_discover.py`를 `python3`이나 `python`(3.10 이상) 가운데 `PATH`에서 먼저 나오는 것으로 실행하므로, 켜 둔 가상 환경을 씁니다. 런타임이 없으면 무엇을 시도했는지 알립니다. 그 언어는 `--lang`으로 뺄 수 있습니다.
- `.git`, `node_modules`, `build`, `target`, `.venv` 같은 도구와 빌드의 폴더는 건너뛰고 링크는 따라가지 않습니다. 그 밖의 소스는 파일이 아무리 크거나 깊이 있어도 읽습니다.
- `--ci --project=<id> --operation-key=<key>`는 CI 자격 증명으로 매니페스트를 동기화합니다. 키는 CI 작업 ID처럼 실행마다 하나를 정합니다. 실패 뒤 같은 키로 같은 명령을 다시 실행해도 두 번 동기화하지 않습니다.

모든 옵션은 [운영 문서](administration.ko.md)에 있습니다.

## 17 버전에서 옮기기

17 버전은 시험의 이름(`testRef`)으로 테스트케이스를 찾았고, 표시 안에 종류와 제목 등을 적었습니다. 18 버전은 그 표시와 형식 2의 파일을 거부합니다. `ledger-cli tests-migrate`가 소스를 대신 바꿔 줍니다. 이 명령은 18.x에만 있습니다.

1. 서버 소유자에게서 프로젝트의 테스트케이스 파일을 받습니다. 소유자는 `tests-migrate export`로 파일을 만듭니다([17 버전의 테스트케이스 옮기기](administration.ko.md#17-버전의-테스트케이스-옮기기)). 번호마다 17 버전이 저장한 시험 이름이 들어 있습니다.
2. 계획을 만듭니다. 소스는 바뀌지 않습니다.

   ```sh
   java -jar ledger-cli.jar tests-migrate plan . --root=. \
     --cases=cases.json \
     --kind='**/src/test/**=UNIT' \
     --kind='**/src/integrationTest/**=INT' \
     --out=plan.json
   ```

3. `plan.json`의 `report`를 읽습니다. 종류가 확실하지 않은 시험 클래스, 테스트케이스가 없는 시험, 시험이 없는 테스트케이스, 확실하지 않은 짝이 모두 나옵니다. 이것들은 바꾸지 않습니다.
4. 계획을 적용하고, 바뀐 소스를 검토한 뒤 커밋합니다.

   ```sh
   java -jar ledger-cli.jar tests-migrate apply plan.json --root=.
   ```

5. 매니페스트를 동기화합니다. 번호가 없는 시험은 [1번](#1-테스트케이스마다-번호-받기)처럼 번호를 받습니다.

정하는 기준:

- **종류.** 시험의 옛 표시에 적힌 종류이고, 없으면 경로에 맞는 첫 규칙입니다. 프로젝트 루트에 `veridger-test-kinds.txt`가 있으면 그 규칙을 먼저, 그다음 `--kind`의 규칙을 봅니다. 규칙에서 `**`는 폴더 여러 개, `*`는 한 폴더 안의 글자들, `?`는 글자 하나와 맞습니다.
- **번호.** 저장된 이름이 그 시험의 이름이고, 같은 테스트케이스를 가리키는 다른 시험이 없고, 번호의 종류가 클래스의 종류와 같을 때 번호를 붙입니다.
- **다른 종류.** 번호의 종류가 클래스와 다르면 `plan`이 `plan-renumber.json`도 씁니다. 서버에서 새 번호를 받아야 하는 테스트케이스의 목록입니다. 새 번호를 받은 뒤 계획을 다시 만듭니다. 나머지 변경은 기다리지 않고 적용해도 됩니다.

알아 둘 점:

- `--cases`가 없으면 종류만 계획합니다. 옛 표시는 나중에 테스트케이스 파일로 다시 계획할 때까지 남습니다.
- SDK를 아직 가져오지 않는 JavaScript 파일에는 `--js-sdk=<file>`이 필요합니다. 루트 아래에 있는 `veridger-sdk.js`의 경로입니다.
- 계획을 만든 뒤에 고친 파일이 있으면 `apply`는 아무것도 바꾸지 않습니다. 중간에 멈췄으면 다시 실행해 이어서 합니다.
- 줄바꿈, 인코딩, 나머지 글은 그대로입니다. 옛 표시의 제목, 목적 등은 소스에서 지워지며, 서버에 있는 값은 그대로 남습니다. 옛 표시에서만 쓰던 상수는 남으므로 직접 지웁니다.
- `veridger-test-kinds.txt`는 이제 다른 곳에서 읽지 않으므로 옮긴 뒤 지워도 됩니다.
