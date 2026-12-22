# Test client adapters

[한국어](test-adapters.ko.md) · [Guide index](guide.md)

Veridger provides file-only test client adapters and lightweight test-case SDKs for Java (JUnit 5, Maven, Gradle), JavaScript/TypeScript (Jest, Vitest, `node:test`), and Python (pytest, `unittest`), plus a zero-compile static source scanner (`ledger-cli tests-scan`).
Every adapter and SDK writes only Veridger test manifest v2 NDJSON files (`kind: "case"` for a manifest and `kind: "result"` for an execution run) to local disk without making any network call.
All adapter sources are licensed under `AGPL-3.0-or-later`.

To sync a manifest or upload results to a Veridger server, pass the generated files to `ledger-cli tests-sync` and `ledger-cli tests-upload` as described in [Test result files](administration.md#test-result-files).

## Format and hygiene rules

Every adapter and `ledger-cli tests-scan` emit the same Veridger test manifest v2 NDJSON schema:

- Every line is one compact UTF-8 JSON object with `"format_version":2` and `"kind"` (`header`, `case`, or `result`).
- No adapter emits a `project`, `project_id`, `projectId`, or `projectID` field; the target project is selected when calling `ledger_test_sync` or `ledger_test_results`.
- `case` lines require `case_kind` (an active uppercase `TEST_CASE_KIND` code, see [Test case kind](#test-case-kind)), `test_ref`, `title` (1..300 chars), and `purpose` (1..2000 chars), with optional `preconditions`, `steps`, `expected_result`, `priority` (`P1`/`P2`/`P3`), `framework`, `path`, `tags`, and `disabled`. On re-sync, omitting optional fields preserves existing stored values. An empty `tags` array (`"tags":[]`) clears the stored tags; to clear another optional field, use `ledger_test_case_save` with `""`.
- `test_ref` values are trimmed, normalized to Unicode NFC, bounded to 512 UTF-8 bytes, and refused if they contain control/format characters or a ledger record ID. `result` lines identify each case by `test_ref` (or `case_id` for manual/direct cases).
- The JS and Python adapters refuse a declared `test_ref` that breaks these rules, but adjust one that they derive from the name of a test, so one name never costs the whole output: line breaks and tabs become spaces, other control/format characters are dropped, a ledger record ID becomes `[id]` with a warning, and a name longer than 512 bytes keeps its start and ends in `~` and the first 16 hexadecimal digits of its SHA-256.
- Free-text fields (`path`, `message`, `tool`, `tool_version`) mask any ledger record ID as `[id]`. Only the first non-blank line of a failure or skip message is kept (at most 2,000 code points); stack traces and test standard output are never written.
- Tests turned off in source (`@Disabled`, `@Ignore`, `skip`, `xit`, `xtest`, `todo`, `@pytest.mark.skip`, `@unittest.skip`, and `@pytest.mark.skipif`, `@unittest.skipIf`, or `@unittest.skipUnless` with a literal condition that skips) carry `"disabled":true` on their `case` line. Runtime aborts and dynamic skips stay active in the manifest and record `"outcome":"SKIP"` in results.
- In the options of a `node:test` test, every literal value of `skip` or `todo` other than `false`, `undefined`, and an empty string turns the test off, as `node:test` itself does (`skip: 0` too).
- A `test_ref` names a test, not one run of it: the parametrized, repeated, and dynamic invocations of a test fold into one case and one `result` line, whose title is the display name. A failing invocation makes the result `FAIL` or `ERROR`; it never becomes a flaky `PASS`. A test whose source is a class or a file is named by the class or by the file path.
- Tests that fail and pass on a later attempt fold into one `result` line with `"outcome":"PASS"`, `"flaky":true`, and `"attempts"` between `2` and `100`.
- All output files are written atomically via a temporary sibling file, refusing UNC paths, Windows device names, and symbolic links or junctions.
- The JS and Python adapters also refuse a path that starts or ends with white space, holds a text direction control character, or steps back with `..` over a link or a file, and a project root that is a link.

## Test case kind

Every producer gives a case the kind its test declares (`@VeridgerCase(kind)`, `veridgerCase({ kind })`, `@veridger_case(kind=)`, also inherited from an enclosing class). A case without a declared kind takes the kind that `veridger-test-kinds.txt` at the project root gives the source path of the case. The file is required: a producer that writes a manifest or results refuses to run when the file is missing, is not a regular file, is larger than 64 KiB, is not UTF-8, or has a line it cannot read.

The file holds one `<glob> = <KIND>` rule per line; blank lines and lines starting with `#` are ignored:

```text
**/src/integrationTest/** = INT
**/src/processTest/** = CLI
**/src/test/** = UNIT
```

- A glob matches the path relative to the project root, with `/` between folders: `**` matches any number of folders, `*` any characters inside one folder, and `?` one character. Matching is case-sensitive.
- The first rule that matches wins. A path that no rule matches is `UNIT`.
- A kind is an uppercase code (`A`-`Z`, then up to 31 of `A`-`Z`, `0`-`9`, `_`) and must be an active `TEST_CASE_KIND` code on the server.
- The project root is `veridger.project.root` (JUnit 5, Gradle, Maven), the reporter `projectRoot` or `VERIDGER_PROJECT_ROOT` (JS), `--veridger-project-root` (pytest), or `--root` (`tests-scan`).

No producer guesses a kind from the name of a test or of its file. The kind is part of the permanent ID of a case (`<PROJECT_CODE>-TC-<KIND>-<NNNN>`) and cannot be edited later, so a guess that differs between producers, or that reads `Uuid` as `UI` or `Client` as `CLI`, would fix the wrong ID for good. A declared kind and a rule of `veridger-test-kinds.txt` give the same kind for the same test in every producer: `tests-scan`, the JUnit 5 adapter, the JS reporters and discoverers, and the pytest plugin.

The rules that every producer shares are written once, as data, in `adapters/contract/manifest-vectors.json`: how each language names a test (`test_ref`), which kind a case gets, how the text fields and tags of a case are cleaned, and the limits of a line. Each producer and the server are tested against that file, so a change of one rule shows in every producer at once.

## JUnit 5 adapter

The JUnit 5 adapter lives in the `ledger-test-adapter` module (`ledger-test-adapter.jar`, built for Java 25, with zero runtime dependencies).
It registers `org.veridger.adapter.junit5.VeridgerTestExecutionListener` through `META-INF/services/org.junit.platform.launcher.TestExecutionListener` and stays dormant unless an output path is set.

These rules decide how JUnit tests become cases and results:

- A dynamic test folds into the `test_ref` of its `@TestFactory` method, also when it names a source of its own with a URI.
- A failure outside a test body is an `ERROR` of the tests it concerns, even when they passed: an `@AfterAll` method that fails, or a source of dynamic tests that fails after some of them ran.
- When several tests declare one `test_ref` and one of them is turned off in source, the case is `disabled`, whatever their order.

### Configuration properties and environment variables

| System property | Environment variable | Purpose |
|---|---|---|
| `veridger.manifest.out` | `VERIDGER_MANIFEST_OUT` | Output path for manifest v2 (`case`) NDJSON |
| `veridger.results.out` | `VERIDGER_RESULTS_OUT` | Output path for results v2 (`result`) NDJSON |
| `veridger.project.root` | `VERIDGER_PROJECT_ROOT` | Project root used to relativize source paths; holds `veridger-test-kinds.txt` |
| `veridger.framework` | `VERIDGER_FRAMEWORK` | Framework label on `case` lines (default `junit5`) |
| `veridger.tool.name` | `VERIDGER_TOOL_NAME` | Header `tool` value (default `veridger-junit5-adapter`) |
| `veridger.tool.version` | `VERIDGER_TOOL_VERSION` | Header `tool_version` value (default `18.0.0`) |
| `veridger.source.roots` | `VERIDGER_SOURCE_ROOTS` | Comma-separated test source roots for path lookup, relative to the project root |

### Discovery without executing tests

Run `org.veridger.adapter.junit5.VeridgerJUnitDiscovery` against the compiled test classpath to collect active and `@Disabled` test cases without invoking any test body:

```sh
java -cp "build/classes/java/test:path/to/test-runtime/*:path/to/ledger-test-adapter.jar" \
  org.veridger.adapter.junit5.VeridgerJUnitDiscovery \
  --out=build/veridger/manifest.ndjson \
  --root=. \
  --classpath-root=build/classes/java/test \
  --include-tag=smoke \
  --exclude-tag=slow
```

Pass repeatable `--include-tag=<tag>` and `--exclude-tag=<tag>` options to filter discovered cases with JUnit Platform tag expressions before writing the manifest. `--include-tags=<list>` and `--exclude-tags=<list>` take a comma-separated list instead, and an empty value filters nothing.

### Merging multi-fork outputs

When a build runs tests across multiple forked JVMs, merge per-fork files with `org.veridger.adapter.junit5.VeridgerNdjsonMerger`. It takes a file exactly when the server would: each line by the limits and text rules of the server reader, and one `test_ref` at most once per file.

```sh
java -cp path/to/ledger-test-adapter.jar \
  org.veridger.adapter.junit5.VeridgerNdjsonMerger \
  --mode=results \
  --out=build/veridger/results.ndjson \
  build/veridger/fork-1-results.ndjson \
  build/veridger/fork-2-results.ndjson
```

In `--mode=results`, each file is a run of its own. A `test_ref` that failed in one file and passed in another stays `FAIL` (or `ERROR`), with the attempts of both files; it never becomes a flaky `PASS`. A file's own flaky `PASS` stays flaky.

### Java annotation SDK (`@VeridgerCase`)

Annotate test classes or methods with `org.veridger.adapter.junit5.VeridgerCase` (included in `ledger-test-adapter.jar`, zero runtime dependencies) to declare stable `testRef`, `kind`, `title`, `purpose`, `priority`, or `tags` without embedding ledger record IDs:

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

Both the JUnit 5 runtime adapter (`VeridgerTestExecutionListener`, `VeridgerJUnitDiscovery`) and `ledger-cli tests-scan` read `@VeridgerCase` identically. A `testRef` containing a ledger record ID is refused.

## Gradle wrapper

Two Groovy Gradle scripts in `adapters/gradle/` wire the JUnit 5 adapter into Gradle builds:

- `adapters/gradle/veridger-init.gradle`: pass with `--init-script` without modifying the target project build script.
- `adapters/gradle/veridger-tests.gradle`: apply directly in a project build script (`apply from:`) and configure the `veridgerTests` extension.

Run tests and emit both files with the init script:

```sh
./gradlew --init-script adapters/gradle/veridger-init.gradle test \
  -Pveridger.adapter.jar=path/to/ledger-test-adapter.jar \
  -Pveridger.manifest.out=build/veridger/manifest.ndjson \
  -Pveridger.results.out=build/veridger/results.ndjson
```

Collect a manifest without running tests:

```sh
./gradlew --init-script adapters/gradle/veridger-init.gradle veridgerDiscoverTests \
  -Pveridger.adapter.jar=path/to/ledger-test-adapter.jar \
  -Pveridger.manifest.out=build/veridger/manifest.ndjson \
  -Pveridger.include.tags=smoke \
  -Pveridger.exclude.tags=slow
```

Both scripts use the root project folder as the project root and pass the source folders of every source set of the project as the source roots, so the path of a case in `src/integrationTest/java` is found and gets its kind from `veridger-test-kinds.txt`. Set `-Pveridger.source.roots` (or `veridgerTests.sourceRoots`) to name the roots yourself, relative to the root project.

The adapter jar is required: `-Pveridger.adapter.jar` (or `veridgerTests.adapterJar`) must name a file, or the build fails instead of running the tests without the adapter.

`veridgerDiscoverTests` covers every test task of the project, not only `test`: for each one, `veridgerDiscover<Task>Cases` discovers the classes of that task (`testClassesDirs`) on its class path with the `includeTags` and `excludeTags` of its `useJUnitPlatform`, plus any comma-separated tags given via `-Pveridger.include.tags` / `-Pveridger.exclude.tags` (or `veridgerTests.includeTags` / `veridgerTests.excludeTags` in `veridger-tests.gradle`); a comma inside parentheses does not separate tags. `veridgerDiscoverTests` merges the parts into one manifest. A change of `veridger-test-kinds.txt` runs the discovery again, also with the configuration cache.

The scripts read the test tasks once every project is evaluated. A test task created after that fails the build instead of running without the adapter or being left out of the discovery.

Both scripts put the adapter on the class path of every test task. Each task that runs writes files of its own: `test` writes the named files, and every other task writes next to them under a name of its own (`<project>-<task>-<name>` with the init script, `<task>-<name>` with `veridger-tests.gradle`). In a multi-project build the init script names the files of `test` the same way, and `veridgerDiscoverTests` writes `<project>-<name>`. `<project>` is `root` for the root project and the path of a subproject with `:` written as `_` (`:app:core` is `_app_core`). With both scripts, every character of a project or task name other than ASCII letters, digits, and `.` is written as `~` and its four hexadecimal digits (`a_b` is `a~005Fb`), and of two names that differ only in the case of letters the second one ends in `~2`, so two projects or tasks never share a file.

## Maven wrapper

Maven integration files live in `adapters/maven/`:

- `adapters/maven/veridger-profile.xml`: two drop-in profiles. `veridger-tests` configures `maven-surefire-plugin` (with single-JVM fork reuse so `rerunFailingTestsCount` folds into `flaky` results), and `veridger-discover` configures `exec-maven-plugin` for the discovery.
- `adapters/maven/veridger-maven.sh` and `adapters/maven/veridger-maven.ps1`: file-only CLI wrappers passing Veridger properties safely to `mvn test`. They do not put the adapter on the class path: pass `-Pveridger-tests` to Maven. They delete the named files before Maven runs and fail when Maven ends without writing them, so a file of an earlier run never passes for this one.

Copy both profiles into your project. `veridger-tests` needs no launcher of its own: Surefire brings the one of your JUnit version. `veridger-discover` adds `junit-platform-launcher` without a version, so your `dependencyManagement` must give one: import the JUnit BOM (`org.junit:junit-bom`) or manage that artifact. Install `ledger-test-adapter.jar` locally, then run tests or discovery (the discovery needs both profiles):

```sh
mvn install:install-file -Dfile=path/to/ledger-test-adapter.jar \
  -DgroupId=org.veridger -DartifactId=ledger-test-adapter \
  -Dversion=18.0.0 -Dpackaging=jar

mvn test -Pveridger-tests
mvn test-compile exec:java@veridger-discover -Pveridger-tests,veridger-discover
```

Filter both by tag with the Maven properties `groups` and `excludedGroups` (for example `-Dgroups=smoke -DexcludedGroups=slow`): the profiles give them to Surefire and to the discovery alike, so the discovered cases are the ones the run executes. With `veridger-tests` active, these properties replace a `groups` or `excludedGroups` element of your own Surefire configuration, also in the execution `default-test`. An `<execution>` with another id that sets its own values keeps them: run the discovery once for each such execution, with the same values.

Or invoke the shell wrapper directly:

```sh
sh adapters/maven/veridger-maven.sh \
  --manifest-out=target/veridger/manifest.ndjson \
  --results-out=target/veridger/results.ndjson \
  -- -Pveridger-tests
```

## Jest and Vitest adapters

CommonJS `.js` reporters and static discovery utilities live in `adapters/js/` with zero external package dependencies:

- `adapters/js/veridger-manifest.js`: shared NDJSON serializer, key normalization, retry folding, and atomic file writer.
- `adapters/js/veridger-sdk.js` and `adapters/js/veridger-sdk.d.ts`: lightweight `veridgerCase({ kind, testRef, title, purpose, priority, tags }, fn)` wrapper (zero network calls). `veridger-js-discover.js`, the three JS runtime reporters (`veridger-jest-reporter.js`, `veridger-vitest-reporter.js`, and `veridger-node-reporter.js`), and `ledger-cli tests-scan` read the metadata from the test source, so write it as an object literal in the call, with string literal values (`tags` may be one string or an array of strings). Metadata held in a variable, spread (`...`), computed keys, or values computed at run time are rejected with an error rather than lost. The old fields `key` and `name` (now `testRef` and `title`) and unknown fields are rejected with an error that names the field, also in a Vitest `meta.veridger` object.
- `adapters/js/veridger-jest-reporter.js`: Jest custom reporter (`VeridgerJestReporter`).
- `adapters/js/veridger-vitest-reporter.js`: Vitest reporter (`VeridgerVitestReporter`, supporting both `onFinished` and `onTestRunEnd`). A failure outside the tests is an `ERROR` result named by its file or suite, and an error of the run that belongs to no file is an `ERROR` result with the `test_ref` `vitest-run-error`.
- `adapters/js/veridger-node-reporter.js`: built-in `node:test` reporter writing manifest and results NDJSON via `VERIDGER_MANIFEST_OUT` / `VERIDGER_RESULTS_OUT`; aligns nested `t.test()` subtest keys with `veridger-js-discover.js` and `ledger-cli tests-scan`, and reports hook (`before`/`after`) and unexplained suite or file failures as `ERROR`/`FAIL` results.
- `adapters/js/veridger-jest-discover.js` and `adapters/js/veridger-vitest-discover.js`: static source discovery scripts that collect test cases (including `skip`, `xit`, `xtest`, `todo`, `describe.skip`, `xdescribe`, `node:test` `{ skip: true }` / `{ todo: true }`, and `veridgerCase`) without executing user code.

### Jest configuration

Add the reporter to `jest.config.js`:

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

Collect a Jest manifest without running tests:

```sh
./adapters/js/veridger-jest-discover.js \
  --out=veridger/jest-manifest.ndjson \
  --root=. \
  src
```

### Vitest configuration

Register the reporter in `vitest.config.ts` (or `vitest.config.js`):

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

In an ES module configuration (`vitest.config.mjs`), give the reporter by its path instead of importing it: Vitest 3 bundles what the configuration imports by path, and the bundled reporter does not load.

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

Collect a Vitest manifest without running tests:

```sh
./adapters/js/veridger-vitest-discover.js \
  --out=veridger/vitest-manifest.ndjson \
  --root=. \
  src
```

### JS/TS SDK (`veridgerCase`) and `node:test` reporter

Wrap a test callback with `veridgerCase` to bind a stable `testRef`, `kind`, `title`, `purpose`, and `tags`, or run the built-in `node:test` reporter directly:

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

`veridgerCase(...)` must be a whole argument of the test call (parentheses around it are fine). Inside another call or a conditional expression it is rejected with an error.

```sh
VERIDGER_MANIFEST_OUT=veridger/node-manifest.ndjson \
VERIDGER_RESULTS_OUT=veridger/node-results.ndjson \
node --test --test-reporter=./adapters/js/veridger-node-reporter.js
```

## pytest plugin

The pytest plugin lives in `adapters/pytest/` (`veridger_pytest.py`, the `veridger_sdk.py` it imports, and `pyproject.toml`) and uses only the Python standard library plus pytest hooks.

### Options and environment variables

| Option | Environment variable | Purpose |
|---|---|---|
| `--veridger-manifest=<file>` | `VERIDGER_MANIFEST_OUT` | Output path for manifest v2 (`case`) NDJSON |
| `--veridger-results=<file>` | `VERIDGER_RESULTS_OUT` | Output path for results v2 (`result`) NDJSON |
| `--veridger-project-root=<dir>` | `VERIDGER_PROJECT_ROOT` | Project root used to relativize paths; holds `veridger-test-kinds.txt` (defaults to the pytest root path) |
| `--veridger-framework=<name>` | `VERIDGER_FRAMEWORK` | Framework label on `case` lines (default `pytest`) |

### Usage

When installed via `pip install -e adapters/pytest` (or from a wheel), pytest loads the plugin automatically through its `veridger_pytest` entry point. The entry point has the name of the module, so `-p veridger_pytest` names the same plugin and may stay in a command line that also runs from the checkout; `-p no:veridger_pytest` turns the plugin off:

```sh
pytest \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  --veridger-results=veridger/pytest-results.ndjson \
  pkg/test_cart.py
```

When running directly from the repository checkout without installing the package, add `adapters/pytest` to `PYTHONPATH` and name the plugin with `-p veridger_pytest`:

```sh
PYTHONPATH=adapters/pytest pytest -p veridger_pytest \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  --veridger-results=veridger/pytest-results.ndjson \
  pkg/test_cart.py
```

Collect a manifest without executing tests by adding `--collect-only`:

```sh
pytest --collect-only \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  pkg
```

### Python decorator SDK (`@veridger_case`)

Decorate test functions or classes with `veridger_sdk.veridger_case` (packaged in `adapters/pytest/veridger_sdk.py`, standard library only) so both `veridger_pytest` and `ledger-cli tests-scan` use the same `kind`, `test_ref`, `title`, `purpose`, `priority`, and `tags`:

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

## Static source scanner (`ledger-cli tests-scan`)

When a repository has no build environment available or mixes Java, JS/TS, and Python test suites, `ledger-cli tests-scan` extracts test cases statically from source files without compiling or executing any user code:

```sh
java -jar ledger-cli.jar tests-scan src/test adapters/pytest/tests \
  --root=. \
  --lang=java,js,python \
  --out=veridger/scanned-manifest.ndjson
```

Java sources are read by the scanner itself. JS/TS and Python sources are read by the parsers of their own languages: the scanner carries `adapters/js/veridger-js-discover.js` and `adapters/pytest/veridger_discover.py` (which parses with the Python `ast` module and imports nothing it reads) and runs them with `node` (18 or later) and `python3` or `python` (3.9 or later), without a shell and without the `NODE_*` and `PYTHON*` variables. The cases they write are the ones the runtime adapters write. A language with files to scan and no runtime is refused with the commands tried; leave its files out with `--lang`. A source that its language cannot parse is refused with the file and the line.

The kind of each case follows [Test case kind](#test-case-kind) with `veridger-test-kinds.txt` at `--root` (the current folder when `--root` is not given). Omit `--out` to preview file counts, language breakdowns, and the first extracted keys without writing any file. Pass `--ci --project=<id> --operation-key=<key> [--milestone=<name>|--milestone-id=<id>]` to stage and sync the scanned manifest directly through CI credentials (`VERIDGER_CI_TOKEN` or `--oidc`). The operation key is yours to choose, one per run (for example the id of the CI job, at most 128 characters); the CLI never makes one up, so running the same command again with the same key after a failure replays what the server did instead of syncing twice. The scanner skips `.git`, `node_modules`, `build`, `target`, `dist`, `out`, `coverage`, `.venv`, `venv`, `__pycache__`, `.tox`, `.pytest_cache`, `.gradle`, `.idea`, `.next`, `.nuxt`, `.mypy_cache`, and source files larger than `2 MiB`. It enforces a maximum directory walk depth of `64` and the merged tag limit when combining duplicate keys. It refuses symbolic links and junctions on input, output, `--root`, `--oidc-token-file`, and all ancestor directories as well as UNC paths, drive-relative paths, and Windows reserved device names. It emits keys aligned with the language adapters above.

The scanner reads `pytestmark` where it is set directly in a module or class body, with `=`, `+=`, or `del`. Its value may be a mark, a list of marks, `pytestmark` itself, or a name that the module gives a mark once at its top level; lists and tuples may be joined with `+` and unpacked with `*`. Any other use, such as an assignment under a condition or a value from a call, is refused with the file and the line instead of being guessed. So is a value that pytest itself refuses, such as a tuple as the final value.

## Verification

Validate any adapter output locally with `ledger-cli` before syncing or uploading to a Veridger server:

```sh
java -jar ledger-cli.jar tests-sync plan veridger/manifest.ndjson
java -jar ledger-cli.jar tests-upload plan veridger/results.ndjson
```

Both commands parse the NDJSON file using the same reader and limits as the server and print `size`, `sha256`, and case/result counts on success.
