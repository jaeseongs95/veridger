# Test client adapters

[한국어](test-adapters.ko.md) · [Guide index](guide.md)

The test client adapters connect the automated tests of a project with its test cases in Veridger. A test case and its number, such as `SHOP-TC-UNIT-0001`, live on the server. The source of a test states only the kind of the test and the numbers of the test cases it checks.

There are adapters for Java (JUnit 5, Maven, Gradle), JavaScript/TypeScript (Jest, Vitest, `node:test`), and Python (pytest, `unittest`), and a scanner that reads the sources of all three without compiling or running them (`ledger-cli tests-scan`). Each of them writes files to the local disk and makes no network call. All adapter sources are licensed under `AGPL-3.0-or-later`.

## Get the packages

Every release from 18.2.0 on provides the adapter of each language as a package with the version of the release:

| Language | Package | Registry | File of the release |
|---|---|---|---|
| Java | `org.veridger:ledger-test-adapter` | GitHub Packages (Maven) | `ledger-test-adapter.jar` |
| JavaScript/TypeScript | `@jaeseongs95/veridger-test-adapter` | GitHub Packages (npm) | `jaeseongs95-veridger-test-adapter-<version>.tgz` |
| Python | `veridger-pytest` | none: GitHub Packages has no registry for Python | `veridger_pytest-<version>-py3-none-any.whl` |

The files of a [release](https://github.com/jaeseongs95/veridger/releases) need no login, and `SHA256SUMS` signs them (see [Verifying a release](installation.md#verifying-a-release)). The three files are part of a release from 18.2.0 on.

```sh
npm install --save-dev ./jaeseongs95-veridger-test-adapter-18.4.1.tgz
pip install ./veridger_pytest-18.4.1-py3-none-any.whl
```

GitHub Packages asks for a login also for a public package: the name of your account and a token with the scope `read:packages`, or `GITHUB_TOKEN` in a workflow. For Gradle:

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

For npm, in the `.npmrc` of the project, with the token in an environment variable:

```ini
@jaeseongs95:registry=https://npm.pkg.github.com
//npm.pkg.github.com/:_authToken=${GITHUB_TOKEN}
```

The scripts for Gradle and Maven (`adapters/gradle/`, `adapters/maven/`) are files of the repository. Copy the ones that you use from the tag of the release.

## From a test to a result

### 1. Get a number for each test case

Create the test cases on the server; each answer holds the number. Use `ledger_test_case_save` for one test case, or `ledger_batch` with `op=test_case_save` for many at once. The title, the purpose, the steps and every other field are kept there and are never written in the source.

A number holds the kind of its test case for good, so create the test case with the kind of the class that will check it: `UNIT` for a unit test class, `INT` for an integration test class.

To see which tests have no number yet, with their kinds and paths:

```sh
java -jar ledger-cli.jar tests-scan src/test --root=. --unnumbered
```

### 2. State the kind and the numbers in the source

The kind stands once, on the class or at the top of the file. The numbers stand on the test.

| | Kind (required) | Numbers |
|---|---|---|
| Java | `@VeridgerKind("UNIT")` on the top-level test class | `@VeridgerCase("SHOP-TC-UNIT-0001")` on the test method |
| JavaScript/TypeScript | `veridgerKind('UNIT');` once at the top of the file | `test('adds', veridgerCase('SHOP-TC-UNIT-0001', () => { }))` |
| Python | `@veridger_kind("UNIT")` on the class, or `pytestmark = veridger_kind("UNIT")` in the module | `@veridger_case("SHOP-TC-UNIT-0001")` on the test function |

The rules for all languages are in [Kinds and numbers](#kinds-and-numbers), and the ones of each language in [Java](#java), [JavaScript and TypeScript](#javascript-and-typescript), and [Python](#python).

### 3. Run the tests with the adapter

The result is two files: the manifest, which lists the tests, and the results of the test cases. For a Gradle project, run the tests with the adapter and then join what they left into the two files:

```sh
./gradlew --init-script adapters/gradle/veridger-init.gradle test \
  -Pveridger.adapter.jar=path/to/ledger-test-adapter.jar
java -jar ledger-cli.jar tests-join --parts=build/veridger/parts \
  --manifest-out=build/veridger/manifest.ndjson \
  --results-out=build/veridger/results.ndjson
```

A build of several projects has a parts folder in each project: give `tests-join` a `--parts` for each.

Check both files as the server will before you send them:

```sh
java -jar ledger-cli.jar tests-sync plan build/veridger/manifest.ndjson
java -jar ledger-cli.jar tests-upload plan build/veridger/results.ndjson
```

### 4. Sync the manifest

The sync tells the server which test checks which test case. Send the manifest with `ledger_test_sync` and `ledger-cli tests-sync`, as described in [Syncing a large catalog](administration.md#syncing-a-large-catalog). A sync replaces the list of the tests of one suite and leaves the other suites of the project alone. It creates no test case and changes none.

### 5. Upload the results

Send the results with `ledger_test_results` and `ledger-cli tests-upload`, as described in [Sending a large run](administration.md#sending-a-large-run). A CI job can do steps 4 and 5 with `tests-scan --ci` and `tests-upload --ci`.

To record how much of the code the tests ran, put the coverage reports into the file first with `tests-coverage` ([Code coverage](administration.md#code-coverage)).

Only a test with a number has a result. The adapters say how many tests had none.

## Kinds and numbers

These rules are the same in every language. The adapters and `tests-scan` name every problem of a run at once and then write no file.

Kinds:

- Every test class (in JavaScript every file) needs a kind, also when none of its tests has a number. Only a run that writes results and no manifest does without it.
- A kind is the code of a `TEST_CASE_KIND` that is active on the server: `A`-`Z`, then up to 31 of `A`-`Z`, `0`-`9`, and `_`. The adapters check the form, the server checks that the code is in use.
- A class has one kind. A method, a nested class, or a `describe` block cannot change it. Put tests of two kinds in two classes or files.
- No kind is ever guessed from a name or a path.

Numbers:

- A number is written exactly as the server issued it, `<PROJECT_CODE>-TC-<KIND>-<NNNN>`, and its kind must be the kind of the class.
- A test may check any number of test cases, and names each once.
- A test case belongs to one test. Two tests with the same number are refused with both names.
- A test is counted where it is declared. The rows of a parameterized test, its repetitions, and the subclasses that inherit it are parts of the result of that one test.
- A number belongs on a test, never on a class or a `describe`.
- A test without a number is allowed and listed. A project can require numbers with its setting `test_case_id_required`.
- Kinds and numbers are read from the source without running it, so write them as text, not as a value that is computed.

## The files

Both files are the Veridger test manifest v3: UTF-8, one JSON object on each line, the first line a header. [Test result files](administration.md#test-result-files) describes the format; version 2 is not accepted any more.

```
{"format_version":3,"kind":"header","tool":"veridger-junit5-adapter","tool_version":"18.4.1","suite":"backend","variant":"ubuntu"}
{"format_version":3,"kind":"test","name":"org.shop.CartTest.adds(int)","case_kind":"UNIT","case_ids":["SHOP-TC-UNIT-0001"],"framework":"junit5","path":"src/test/java/org/shop/CartTest.java"}
{"format_version":3,"kind":"result","case_id":"SHOP-TC-UNIT-0001","outcome":"FAIL","part_count":2,"parts":[{"name":"[2] qty=2","outcome":"FAIL","message":"expected 2 but was 1"},{"name":"[1] qty=1","outcome":"PASS"}]}
```

- **Suite.** The name that keeps the manifests of one project apart. Without a setting it is the name of the framework. Give each manifest a suite of its own when a project has several, such as one of the back end and one of the browser tests; otherwise each sync replaces the tests of the other.
- **Variant.** The name of the environment, when the same tests run in several, such as `ubuntu` and `windows`. It is optional and matters for results.
- Names of suites and variants have at most 64 ASCII letters, digits, `.`, `_`, and `-`, and start with a letter or a digit.
- **Name.** The name of a test is shown to people and tells two tests with one number apart. No test case is found by it, so a test may be renamed freely.
- **Disabled.** A test that the source turns off has `"disabled":true` in the manifest and no line in the results, because the server refuses a file with a result for a test case that is switched off. A test that decides to skip while it runs stays active and has the outcome `SKIP`.
- **Outcome.** The result of a test case is the worst of its parts: `ERROR`, then `FAIL`, then `PASS`; it is `SKIP` when every part was skipped. The parts are listed, failed ones first, as long as the line stays within the 1 MiB that the server reads, and `part_count` is the number of all.
- **Retries.** A test that failed and passed when it was tried again is `PASS` with `"flaky":true` and its `attempts`. A pass that a failing attempt follows is a failure. A failed row of a parameterized test is no retry and stays a failure.
- **Failures outside a test.** A failure of a hook, a class, a file, or the `conftest.py` of a folder is an `ERROR` of every test with a number that it surrounds, as the part `(outside the test)`. When there is none, the adapter warns. When JUnit runs again in the same JVM, only a test that ran and passed there loses such an error; one that did not run keeps it.
- **Text.** Only the first line with text of a message is kept, at most 2,000 characters (500 in a part). Stack traces and the output of tests are never written, and a ledger ID in a message becomes `[id]`.
- **No project.** The files never name the project. You name it when you sync or upload.
- **Writing.** A file is written beside its target first and then replaces it, so there is never half a file. The Java adapter locks a `<file>.lock` beside each file from before it clears the file of an earlier run until it has written the new one: a run that finds the lock taken, also one that a test starts itself, records nothing, leaves the files as they are, and names the path, so give runs that run at the same time paths of their own. The lock file stays and does no harm. A run whose lock file cannot be made or opened (a folder or a link in its place, a file or folder that the run may not write, a read-only file system) is refused in the same way and names the reason; only on a file system without locks does the run go on without one. A JUnit run that is refused still runs its tests, so the file of an earlier run may still be at that path: do not upload it. Links, UNC paths, and Windows device names are refused as targets, and so is a path that starts or ends with white space or a control character, holds a character that changes the direction of text, or has a colon that names no drive. A path that is refused for its text (any of these but a link) does not fail the tests of a JUnit run: the adapter logs the error and leaves neither file, so make sure that the files are there, and correct the path. A dry run, which writes no results, still writes its manifest when only the results path is refused. `tests-join` and the Maven wrapper scripts stop with an error and change nothing, so the files of an earlier run stay: do not upload them.

The rules that all producers share are written once, as data, in `adapters/contract/manifest-vectors.json`. Every producer and the server are tested against it.

## Java

The adapter is `org.veridger:ledger-test-adapter` ([where to get it](#get-the-packages)). It is built for Java 25 and has no dependencies of its own. It must be on the class path when the tests are compiled, because the annotations are in it, and when they run. JUnit loads it by itself, and it does nothing until an output file is set.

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

- `@VeridgerKind` belongs on the top-level class. A `@Nested` class has the kind of the class around it and cannot state another one.
- A subclass inherits the kind of its superclass unless it states its own.
- The tests of an abstract class or an interface have the kind of the class that runs them, so an abstract class needs no kind. When classes of different kinds run the same method, it is refused: a test has one kind.
- `@VeridgerCase` belongs on methods only. A number on an inherited method counts once, whichever subclasses run it.
- Write numbers and kinds as string literals or as `static final String` constants of the same file. The compiler takes other constants too, but `tests-scan` cannot read them.
- A test is named by the class that declares it, the method, and its parameter types: `org.shop.CartTest$WhenEmpty.adds(int)`. Dynamic tests belong to their `@TestFactory` method, and the tests of a `@ParameterizedClass` are one test each, whatever the number of its rows.
- The tests of a `@ParameterizedClass` whose rows cannot be made are an `ERROR`, and those of one that a condition skips are a `SKIP`, as the part `(outside the test)`.
- A test is `disabled` when `@Disabled` or `@Ignore` turns it off in every class that runs it.

### Settings

| System property | Environment variable | Purpose |
|---|---|---|
| `veridger.manifest.out` | `VERIDGER_MANIFEST_OUT` | Output file for the manifest |
| `veridger.results.out` | `VERIDGER_RESULTS_OUT` | Output file for the results |
| `veridger.project.root` | `VERIDGER_PROJECT_ROOT` | Project root that the paths of the sources are relative to (default: the working directory) |
| `veridger.suite` | `VERIDGER_SUITE` | Suite of the files (default: the framework) |
| `veridger.variant` | `VERIDGER_VARIANT` | Environment of the run (default: none) |
| `veridger.framework` | `VERIDGER_FRAMEWORK` | Framework on the test lines (default `junit5`) |
| `veridger.run.id` | none | Name of the build, before the names of the files in the parts folder; the Gradle scripts set it |
| `veridger.source.roots` | `VERIDGER_SOURCE_ROOTS` | Comma-separated test source folders in which the paths are found, relative to the project root |
| `veridger.tool.name` | `VERIDGER_TOOL_NAME` | `tool` of the header (default `veridger-junit5-adapter`) |
| `veridger.tool.version` | `VERIDGER_TOOL_VERSION` | `tool_version` of the header (default `18.4.1`) |

The adapter reads a property as a configuration parameter of JUnit, so it may also stand in `junit-platform.properties`. A property wins over its environment variable.

When a kind is missing or a number is wrong, the adapter logs every problem and writes neither file. The Java adapter logs through `System.Logger` of the JDK under `org.veridger.adapter.junit5`: without a setting of yours that is the standard error stream. The tests keep their results. With Gradle `tests-join` then refuses the file (run the test task with `--info` to read the problems), and the Maven wrapper scripts fail.

### Gradle

Two Groovy scripts in `adapters/gradle/` connect the adapter:

- `adapters/gradle/veridger-init.gradle` is given with `--init-script` and leaves the build scripts as they are.
- `adapters/gradle/veridger-tests.gradle` is applied in a build script (`apply from:`) and set with the extension `veridgerTests`.

Neither script adds a task. Both work on the test tasks of the build, also the ones that are registered late, and with the configuration cache and isolated projects. They put the adapter on the runtime class path of every source set but `main`, so a test task has it when it takes its class path from a source set; a task that does not is warned about. The annotations must also be there when the tests are compiled, so add the adapter to the test dependencies of the build: `testImplementation("org.veridger:ledger-test-adapter:18.4.1")`, or `testImplementation(files("path/to/ledger-test-adapter.jar"))` with the file of a release.

A test task with the adapter always runs: it is never up to date and never taken from the build cache, so the results come from a run of now. Each JVM of the task writes its own files to `<build folder>/veridger/parts/<task>`, and the task empties that folder before it runs. A build locks `<build folder>/veridger/parts.lock` from before a task empties its parts folder until the last task that uses it ends, so another build of the same project fails with an error instead of mixing the results; run `tests-join` after the build has ended. The build also fails when `parts` or the folder of a task is a link, or when the lock file cannot be opened.

[Step 3](#3-run-the-tests-with-the-adapter) shows a run. To write the manifest without running the tests (JUnit Platform 1.10 or later), run the test tasks with `-Pveridger.discover=true` and join the manifest alone:

```sh
./gradlew --init-script adapters/gradle/veridger-init.gradle test \
  -Pveridger.adapter.jar=path/to/ledger-test-adapter.jar -Pveridger.discover=true
java -jar ledger-cli.jar tests-join --parts=build/veridger/parts \
  --manifest-out=build/veridger/manifest.ndjson
```

The list has the tests of the tasks that ran, with their own tag filters.

| Init script | `veridgerTests` | Purpose |
|---|---|---|
| `-Pveridger.adapter.jar` | `adapterJar` | The adapter; required, and the build fails when it is no file |
| none | `adapterFiles` | Instead of `adapterJar`: the adapter as a file collection that the build makes or resolves itself |
| `-Pveridger.suite` | `suite` | Suite of the files |
| `-Pveridger.variant` | `variant` | Environment of the run |
| `-Pveridger.framework` | `framework` | Framework on the test lines (default `junit5`) |
| none | `projectRoot` | Folder that the paths of the files are relative to (default: the root folder of the build). An included build names the folder of its repository |
| `-Pveridger.source.roots` | `sourceRoots` | Test source folders, relative to the project root (default: those of every source set) |
| `-Pveridger.discover=true` | `discover` | List the tests without running them |
| none | `enabled` | `false` leaves the test tasks as they are |

- `tests-join` joins the files of the newest run alone. The files of an earlier run, such as those of a test task that did not run again, are left out and named in a warning.
- A task with several test JVMs (`maxParallelForks`, `forkEvery`) is joined as one JVM is. A test that several classes inherit has each class as a part. When a JVM did not finish writing, `tests-join` writes no file.
- The folder of a task is its name. A character other than an ASCII letter, a digit, or `.` is written as `~` and four hexadecimal digits (`a_b` is `a~005Fb`). Of two names that differ only in the case of letters, the second ends in `~2`.

### Maven

`adapters/maven/veridger-profile.xml` holds the profiles to copy into the project: `veridger-tests` for the run, `veridger-discover` for the discovery, and two that Maven activates by itself for the tags of the command line. Copy all of them. Maven takes the adapter from a [registry](#get-the-packages) that your settings name. Without one, install the file of a release in the local repository first:

```sh
mvn install:install-file -Dfile=path/to/ledger-test-adapter.jar \
  -DgroupId=org.veridger -DartifactId=ledger-test-adapter \
  -Dversion=18.4.1 -Dpackaging=jar

mvn test -Pveridger-tests
mvn test-compile exec:java@veridger-discover -Pveridger-discover
```

- The profile adds the adapter as a test dependency. When the sources use the annotations, a build without the profile needs that dependency too.
- Set the suite and the variant with `-Dveridger.suite=<name>` and `-Dveridger.variant=<name>`.
- Filter by tag with `-Dgroups=<tags>` and `-DexcludedGroups=<tags>`. Each replaces the `groups` or `excludedGroups` of your own Surefire configuration, also in the execution `default-test`; one that you do not give leaves yours as it is. The profiles for the tags are active whenever the property is given, also in a build without `veridger-tests`.
- The discovery reads the tags of `default-test`, so it lists what that execution runs. An execution with another id keeps its own tags. Run the discovery once more for it, with the same tags and a file of its own (`-Dveridger.manifest.out=<file>`); otherwise it replaces the first manifest.
- The discovery uses the JUnit Platform launcher that matches the JUnit declared in the build. Maven fetches it unless the build declares it, so neither the JUnit BOM nor a version is needed.
- The profile runs the tests in one reused JVM, so that the retries of `rerunFailingTestsCount` count as attempts of one test.

The wrapper scripts `adapters/maven/veridger-maven.sh` and `adapters/maven/veridger-maven.ps1` run Maven with the settings. They delete the named files first, let Maven write files beside them under names of this run, and move those to the named paths, also when tests failed. They fail when Maven ends without writing them or leaves a link in the place of one, so a file of an earlier run, of another run, or from elsewhere never passes for this one. A path that the adapters refuse (see [The files](#the-files)) and a path that goes through a link, a junction, or a file are refused, and nothing is deleted. They do not add the adapter; name the profile after `--`:

```sh
sh adapters/maven/veridger-maven.sh \
  --manifest-out=target/veridger/manifest.ndjson \
  --results-out=target/veridger/results.ndjson \
  --suite=backend \
  -- -Pveridger-tests
```

### Discovery without a build tool

`VeridgerJUnitDiscovery` finds the tests of compiled classes without running them:

```sh
java -cp "build/classes/java/test:path/to/test-runtime/*:path/to/ledger-test-adapter.jar" \
  org.veridger.adapter.junit5.VeridgerJUnitDiscovery \
  --out=build/veridger/manifest.ndjson \
  --root=. \
  --suite=backend \
  --classpath-root=build/classes/java/test \
  --exclude-tag=slow
```

`--include-tag` and `--exclude-tag` take one JUnit tag expression each and may be repeated. `--include-tags` and `--exclude-tags` take a comma-separated list. `--select-package` and `--select-class` choose tests by name.

### Joining several files

`VeridgerNdjsonMerger` joins the files of several JVMs or tasks into one:

```sh
java -cp path/to/ledger-test-adapter.jar \
  org.veridger.adapter.junit5.VeridgerNdjsonMerger \
  --mode=results \
  --out=build/veridger/results.ndjson \
  build/veridger/fork-1-results.ndjson \
  build/veridger/fork-2-results.ndjson
```

- `--mode=manifest` joins manifests. A test in several files is one test and is disabled only when every file says so. Files that contradict each other are refused.
- `--mode=results` treats each file as a run of its own. A test case that failed in one file and passed in another has failed; it is not flaky.
- Files of different suites need `--suite` for the output.
- Files of different variants may be joined: each part then names its variant, and the header names none.
- The values are carried over as they are; only ledger IDs in messages, paths, and framework names become `[id]`. A joined result that is longer than the server reads is refused.
- An input follows the path rules of an output (see [The files](#the-files)): one below a link, a UNC path, and the name of a device are refused.

## JavaScript and TypeScript

The reporters are tested in real runs of Jest 29 and 30, Vitest 4 and 5, and `node:test` of Node.js 24.

The package is `@jaeseongs95/veridger-test-adapter` ([where to get it](#get-the-packages)). It has no dependencies, and its files are CommonJS, which also load in a project whose own `package.json` has `"type": "module"`. Name the file `veridger-sdk.js` when you take the functions: the discovery knows the SDK by that name, so the package has no main file.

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

The reporters, the discovery, and `tests-scan` read these calls in the source of the test file:

- `veridgerKind` is a statement of its own at the top level of the file, before the first test, and stands there once.
- `veridgerCase` takes two arguments: a number or an array of numbers, written as text, and the callback. It must be the whole callback argument of a test; parentheses around it are fine. Only the argument after the title, or after the options, is the callback.
- Import both by these names. A renamed import is refused; the name of the module may stand before them, as in `sdk.veridgerCase`.
- Take the module with an `import` or a declaration such as `const sdk = require('@jaeseongs95/veridger-test-adapter/veridger-sdk.js')`, and use it by the names of its functions. A computed key (`sdk[name]`) and any other use of the module as a whole, such as giving it to a function or to another variable, are refused outside the body of a test, because a number could get lost there. So is a number in a call among the arguments of a test that is not `veridgerCase`, and one in any other call that takes a function.
- A test with a number needs a title written as text. Two tests with the same title in the same `describe` cannot have a number, because a run could not tell them apart.
- The title of a numbered `.each` test needs some text besides its placeholders, such as `adds %d items`. When a title of the run fits several tests, the run is refused.
- A test and its subtests (`t.test`) cannot both have numbers. The subtests of a numbered test are parts of its result.
- A test is named by the path of its file, the titles of the `describe` blocks around it, and its own title: `src/cart.test.js > Cart > adds an item`.
- `skip`, `todo`, `xit`, `xtest`, and `xdescribe` turn a test off. In the options of `node:test`, any value written for `skip` or `todo` other than `false`, `undefined`, and an empty text does so too. When an option is written twice, the last one counts. A value with a name or a call is decided by the run; any other expression that is not a literal, a literal with a sign or a sum of literals is refused.
- Any other use of the two names outside the body of a test is refused with its file and line. Write the options as names with values: a spread (`...`), a method, `skip` or `todo` without a value, and a computed key that is not one plain text such as `['skip']` are refused. After the options or the call only a plain type assertion such as `as Fn` may stand. A file whose brackets, texts or comments never end is refused.
- When a run was interrupted, ended early because of `bail`, or failed by itself although no test failed, the reporters record `ERROR` for its tests that did not fail; a pass that a failing attempt follows is a failure.
- A test that the run left without a result is an `ERROR` and not a `SKIP`. When the process of one `node:test` file ends before its tests do, the tests of that file are `ERROR`, and the other files keep their results. The same holds when that process ends with an exit code other than 0 and 1, or when an error comes after the end of the test that made it. A run whose own process is killed writes no files.

### Settings

| Reporter option | Environment variable | Purpose |
|---|---|---|
| `manifestOut` | `VERIDGER_MANIFEST_OUT` | Output file for the manifest |
| `resultsOut` | `VERIDGER_RESULTS_OUT` | Output file for the results |
| `projectRoot` | `VERIDGER_PROJECT_ROOT` | Project root that the paths are relative to |
| `suite` | `VERIDGER_SUITE` | Suite of the files (default: the framework) |
| `variant` | `VERIDGER_VARIANT` | Environment of the run (default: none) |
| `framework` | `VERIDGER_FRAMEWORK` | Framework on the test lines (default: the one of the reporter) |

An option goes before its variable. When the files cannot be written, the reporter says why and the process ends with a failure; the results of the tests stay as they are.

### Jest

Add the reporter in `jest.config.js`:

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

Jest reports a failed `beforeAll`, `beforeEach` or `afterEach` as a failure of each test itself, so such a test is `FAIL` and not `ERROR`. With `bail` it ends without a word on the files that it never started, so their tests have no line in the results.

### Vitest

The adapter supports Vitest 4 and 5: with an older Vitest a reporter that is asked for a manifest or a results file stops the run with a message that names these versions. Name the reporter by its path in `vitest.config.js` or `vitest.config.ts`. Do not import it.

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

Vitest reports a failed `beforeEach` or `afterEach` as a failure of the test itself, so the test is `FAIL` and not `ERROR`.

### `node:test`

```sh
VERIDGER_MANIFEST_OUT=veridger/node-manifest.ndjson \
VERIDGER_RESULTS_OUT=veridger/node-results.ndjson \
node --test --test-reporter=@jaeseongs95/veridger-test-adapter/veridger-node-reporter.js
```

### Discovery without a run

`veridger-jest-discover.js` and `veridger-vitest-discover.js` read the test files below the named folders and run none of them:

```sh
node node_modules/@jaeseongs95/veridger-test-adapter/veridger-jest-discover.js \
  --out=veridger/jest-manifest.ndjson \
  --root=. \
  --suite=frontend \
  src
```

## Python

The package is `veridger-pytest` ([where to get it](#get-the-packages)). It uses the standard library and pytest only. It needs Python 3.10 or later and pytest 8.0 or later.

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

- `veridger_kind` belongs in the `pytestmark` of a module, for all its functions and classes, or on each class of a module without test functions. A class cannot state another kind than its module: put tests of another kind in another module. It does not belong on a function or in the `pytestmark` of a class.
- To keep other marks, write a list: `pytestmark = [veridger_kind("UNIT"), pytest.mark.slow]`.
- A class inside another one has the kind of the outer class. A subclass inherits the kind of its base class.
- `veridger_case` belongs on functions and methods. It takes the numbers as text, one after the other, and no named arguments, and stands once on a function.
- Import both by these names, or use them as `veridger_sdk.veridger_case`.
- A test is named by its module, the class that declares it, and the function: `pkg.test_cart.TestStore.test_saves`.

The plugin sees the classes as Python does. `tests-scan` reads one file at a time and never runs it, which leaves four limits:

- It does not see a base class in another module. State the kind again on a class that has it from there.
- It reads `pytestmark` only where it is set directly in a module or a class, with `=`, `+=`, or `del`, to marks that are written there. Lists and tuples may be joined with `+` and unpacked with `*`. An assignment under a condition or a value from a call is refused with the file and the line.
- It refuses, with the file and the line, a mark that is read from a name such as `pytest` or `mark` to which the source gave a value of its own: a written value (a constant, a list, a dictionary, a `lambda`, a comprehension), `SimpleNamespace(...)`, a function or a class.
- It decides `skipif`, `skipIf` and `skipUnless` only by a condition that is a literal, also under `not`. A test with any other condition stays active in its manifest, while the plugin reports it as disabled when the condition holds.

Sources must be UTF-8.

### Settings

| Option | Environment variable | Purpose |
|---|---|---|
| `--veridger-manifest=<file>` | `VERIDGER_MANIFEST_OUT` | Output file for the manifest |
| `--veridger-results=<file>` | `VERIDGER_RESULTS_OUT` | Output file for the results |
| `--veridger-project-root=<dir>` | `VERIDGER_PROJECT_ROOT` | Project root that the paths are relative to (default: the root path of pytest) |
| `--veridger-suite=<name>` | `VERIDGER_SUITE` | Suite of the files (default: the framework given, else `pytest`) |
| `--veridger-variant=<name>` | `VERIDGER_VARIANT` | Environment of the run (default: none) |
| `--veridger-framework=<name>` | `VERIDGER_FRAMEWORK` | Framework on the test lines (default: `unittest` for a `unittest.TestCase`, else `pytest`) |

### Running

When the package is installed, pytest loads the plugin by itself; `-p no:veridger_pytest` turns it off.

```sh
pytest \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  --veridger-results=veridger/pytest-results.ndjson \
  pkg/test_cart.py
```

From a clone of the Veridger repository it runs without being installed. Name the folder and the plugin:

```sh
PYTHONPATH=adapters/pytest pytest -p veridger_pytest \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  --veridger-results=veridger/pytest-results.ndjson \
  pkg/test_cart.py
```

With pytest-xdist the manifest and the results are the same as without it, apart from the times and the order of the parts of a test. The tests of the adapter compare them for `-n0`, `-n <number>` and `-n auto`, and for `--dist` with `load` (the default), `loadfile`, `loadscope`, `loadgroup` and `worksteal`. With `--dist=each` the manifest is the same too, and the run of a test on each worker counts as an attempt. A test that ended its worker is recorded as `ERROR`, even when another worker then passes it. If a run with workers stops before every test ran (`-x`, or too many crashed workers), its manifest holds only the tests that a worker reported; write the manifest with `--collect-only` instead.

A test that pytest-rerunfailures runs again (`--reruns`) is a flaky `PASS` when its last attempt passes. The tests of the adapter run both plugins: pytest-xdist 3.9.0 and pytest-rerunfailures 16.7.

When a file or a folder cannot be collected, the plugin reads its tests from the source. It reads only files below both the root folder of pytest and the project root; for any other file it writes nothing and says why.

When a folder skips itself and one of its files cannot be read, a run that writes only results names the file in a warning. A run that writes a manifest is refused.

Add `--collect-only` to write the manifest without running the tests.

## Scanning the sources (`ledger-cli tests-scan`)

`tests-scan` reads the tests of Java, JavaScript/TypeScript, and Python sources without compiling or running them. Use it when there is no build at hand, or for one manifest of tests in several languages:

```sh
java -jar ledger-cli.jar tests-scan src/test adapters/pytest \
  --root=. \
  --suite=shop \
  --out=veridger/manifest.ndjson
```

- It finds the same tests, names, kinds, and numbers as the adapters.
- Name the files of the superclasses too when tests are inherited; a class whose superclass is not among the files cannot get its tests or its kind from it.
- `--suite` is required when the tests belong to several frameworks. `--framework` gives all tests one framework.
- `--unnumbered` writes no file and lists the tests without a number. Without `--out` and `--unnumbered` the command prints the counts and the first tests.
- JUnit 5, JUnit 4, and TestNG are told apart by the imports of a Java file.
- JavaScript and Python files are read by their own languages: the scanner runs its copies of `veridger-js-discover.js` with `node` (22 or later) and of `veridger_discover.py` with `python3` or `python` (3.10 or later), whichever comes first on the `PATH`, so an active virtual environment is used. When a runtime is missing, the command says what it tried; leave that language out with `--lang`.
- It skips folders of tools and builds, such as `.git`, `node_modules`, `build`, `target`, and `.venv`, and follows no links. It reads every other source however large the file is and however deep it lies.
- `--ci --project=<id> --operation-key=<key>` syncs the manifest with CI credentials. Choose one key for each run, such as the id of the CI job. The same command with the same key, run again after a failure, does not sync twice.

[Administration](administration.md) lists all options.

## Moving from version 17

Version 17 found a test case by the name of its test (`testRef`), and its markers held a kind, a title, and other fields. Version 18 refuses those markers and files of format 2. `ledger-cli tests-migrate` changes the sources for you. It exists in 18.x only.

1. Get the file with the test cases of the project from the owner of the server, who writes it with `tests-migrate export` ([Moving test cases from version 17](administration.md#moving-test-cases-from-version-17)). It holds each number with the test name that version 17 stored.
2. Make a plan. This changes no source:

   ```sh
   java -jar ledger-cli.jar tests-migrate plan . --root=. \
     --cases=cases.json \
     --kind='**/src/test/**=UNIT' \
     --kind='**/src/integrationTest/**=INT' \
     --out=plan.json
   ```

3. Read `report` in `plan.json`. It lists every test class without a certain kind, every test without a test case, every test case without a test, and every pair that is not certain. None of these is changed.
4. Apply the plan, review the changed sources, and commit them:

   ```sh
   java -jar ledger-cli.jar tests-migrate apply plan.json --root=.
   ```

5. Sync the manifest. Get numbers for the tests that have none, as in [step 1](#1-get-a-number-for-each-test-case).

What decides:

- **Kind.** The kind that the old markers of the tests declare, else the first rule that matches the path: those of `veridger-test-kinds.txt` in the project root when it exists, then those of `--kind`. In a rule, `**` matches any number of folders, `*` any characters in one folder, and `?` one character.
- **Number.** A test gets a number when the stored name is its own, no other test claims that test case, and the number has the kind of the class.
- **Other kind.** When a number has another kind than its class, `plan` also writes `plan-renumber.json`, the test cases that need a new number from the server. Make a new plan once they have one. The other changes need not wait for it.

Good to know:

- Without `--cases` only the kinds are planned, and the old markers stay until a later plan has the test cases.
- JavaScript files that do not import the SDK yet need `--js-sdk=<file>`, the path of `veridger-sdk.js` below the root.
- `apply` changes nothing when a file was edited after the plan was made. After an interruption, run it again and it goes on where it stopped.
- Line breaks, encoding, and all other text stay as they are. The title, the purpose, and the other fields of the old markers are removed from the source, and the server keeps the ones it has. Constants that only the old markers used are left; remove them yourself.
- `veridger-test-kinds.txt` is not read by anything else and can be deleted afterwards.
