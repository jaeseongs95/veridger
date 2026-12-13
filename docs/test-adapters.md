# Test client adapters

[한국어](test-adapters.ko.md) · [Guide index](guide.md)

Veridger provides file-only test client adapters for JUnit 5, Maven, Gradle, Jest, Vitest, and pytest.
Every adapter writes Veridger test manifest v1 NDJSON files (`kind: "case"` for a manifest and `kind: "result"` for an execution run) to local disk without making any network call.
All adapter sources are licensed under `AGPL-3.0-or-later`.

To sync a manifest or upload results to a Veridger server, pass the generated files to `ledger-cli tests-sync` and `ledger-cli tests-upload` as described in [Test result files](administration.md#test-result-files).

## Format and hygiene rules

Every adapter emits the same Veridger test manifest v1 NDJSON schema that `ledger-cli tests-convert` produces:

- Every line is one compact UTF-8 JSON object with `"format_version":1` and `"kind"` (`header`, `case`, or `result`).
- No adapter emits a `project`, `project_id`, `projectId`, or `projectID` field; the target project is selected when calling `ledger_test_sync` or `ledger_test_results`.
- Keys are trimmed, normalized to Unicode NFC, bounded to 512 UTF-8 bytes, and refused if they contain control/format characters or a ledger record ID.
- Free-text fields (`name`, `path`, `message`, `tool`, `tool_version`) mask any ledger record ID as `[id]`. Only the first non-blank line of a failure or skip message is kept (at most 2,000 code points); stack traces and test standard output are never written.
- Tests turned off in source (`@Disabled`, `@Ignore`, `skip`, `xit`, `xtest`, `todo`, `@pytest.mark.skip`, `@pytest.mark.skipif(True, ...)`) carry `"disabled":true` on their `case` line. Runtime aborts and dynamic skips stay active in the manifest and record `"outcome":"SKIP"` in results.
- Tests that fail and pass on a later attempt fold into one `result` line with `"outcome":"PASS"`, `"flaky":true`, and `"attempts"` between `2` and `100`.
- All output files are written atomically via a temporary sibling file, refusing UNC paths, Windows device names, and symbolic links or junctions.

## JUnit 5 adapter

The JUnit 5 adapter lives in the `ledger-test-adapter` module (`ledger-test-adapter.jar`, compiled to Java 17 bytecode with Java 11-compatible sources and zero runtime dependencies).
It registers `org.veridger.adapter.junit5.VeridgerTestExecutionListener` through `META-INF/services/org.junit.platform.launcher.TestExecutionListener` and stays dormant unless an output path is set.

### Configuration properties and environment variables

| System property | Environment variable | Purpose |
|---|---|---|
| `veridger.manifest.out` | `VERIDGER_MANIFEST_OUT` | Output path for manifest v1 (`case`) NDJSON |
| `veridger.results.out` | `VERIDGER_RESULTS_OUT` | Output path for results v1 (`result`) NDJSON |
| `veridger.project.root` | `VERIDGER_PROJECT_ROOT` | Project root used to relativize source paths |
| `veridger.framework` | `VERIDGER_FRAMEWORK` | Framework label on `case` lines (default `junit5`) |
| `veridger.tool.name` | `VERIDGER_TOOL_NAME` | Header `tool` value (default `veridger-junit5-adapter`) |
| `veridger.tool.version` | `VERIDGER_TOOL_VERSION` | Header `tool_version` value (default `15.3.0`) |
| `veridger.source.roots` | `VERIDGER_SOURCE_ROOTS` | Comma-separated test source roots for path lookup |

### Discovery without executing tests

Run `org.veridger.adapter.junit5.VeridgerJUnitDiscovery` against the compiled test classpath to collect active and `@Disabled` test cases without invoking any test body:

```sh
java -cp "build/classes/java/test:path/to/test-runtime/*:path/to/ledger-test-adapter.jar" \
  org.veridger.adapter.junit5.VeridgerJUnitDiscovery \
  --out=build/veridger/manifest.ndjson \
  --root=. \
  --classpath-root=build/classes/java/test
```

### Merging multi-fork outputs

When a build runs tests across multiple forked JVMs, merge per-fork files with `org.veridger.adapter.junit5.VeridgerNdjsonMerger`:

```sh
java -cp path/to/ledger-test-adapter.jar \
  org.veridger.adapter.junit5.VeridgerNdjsonMerger \
  --mode=results \
  --out=build/veridger/results.ndjson \
  build/veridger/fork-1-results.ndjson \
  build/veridger/fork-2-results.ndjson
```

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
  -Pveridger.manifest.out=build/veridger/manifest.ndjson
```

## Maven wrapper

Maven integration files live in `adapters/maven/`:

- `adapters/maven/veridger-profile.xml`: drop-in `veridger-tests` profile configuring `maven-surefire-plugin` (with single-JVM fork reuse so `rerunFailingTestsCount` folds into `flaky` results) and `exec-maven-plugin` (`veridger-discover`).
- `adapters/maven/veridger-maven.sh` and `adapters/maven/veridger-maven.ps1`: file-only CLI wrappers passing Veridger properties safely to `mvn test`.

Install `ledger-test-adapter.jar` locally, then run tests or discovery:

```sh
mvn install:install-file -Dfile=path/to/ledger-test-adapter.jar \
  -DgroupId=org.veridger -DartifactId=ledger-test-adapter \
  -Dversion=15.3.0 -Dpackaging=jar

mvn test -Pveridger-tests
mvn test-compile exec:java@veridger-discover -Pveridger-tests
```

Or invoke the shell wrapper directly:

```sh
sh adapters/maven/veridger-maven.sh \
  --manifest-out=target/veridger/manifest.ndjson \
  --results-out=target/veridger/results.ndjson
```

## Jest and Vitest adapters

CommonJS `.js` reporters and static discovery utilities live in `adapters/js/` with zero external package dependencies:

- `adapters/js/veridger-manifest.js`: shared NDJSON serializer, key normalization, retry folding, and atomic file writer.
- `adapters/js/veridger-jest-reporter.js`: Jest custom reporter (`VeridgerJestReporter`).
- `adapters/js/veridger-vitest-reporter.js`: Vitest reporter (`VeridgerVitestReporter`, supporting both `onFinished` and `onTestRunEnd`).
- `adapters/js/veridger-jest-discover.js` and `adapters/js/veridger-vitest-discover.js`: static source discovery scripts that collect test cases (including `skip`, `xit`, `xtest`, `todo`, `describe.skip`, and `xdescribe`) without executing user code.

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

Collect a Vitest manifest without running tests:

```sh
./adapters/js/veridger-vitest-discover.js \
  --out=veridger/vitest-manifest.ndjson \
  --root=. \
  src
```

## pytest plugin

The pytest plugin lives in `adapters/pytest/` (`veridger_pytest.py` and `pyproject.toml`) and uses only the Python standard library plus pytest hooks.

### Options and environment variables

| Option | Environment variable | Purpose |
|---|---|---|
| `--veridger-manifest=<file>` | `VERIDGER_MANIFEST_OUT` | Output path for manifest v1 (`case`) NDJSON |
| `--veridger-results=<file>` | `VERIDGER_RESULTS_OUT` | Output path for results v1 (`result`) NDJSON |
| `--veridger-project-root=<dir>` | `VERIDGER_PROJECT_ROOT` | Project root used to relativize paths |
| `--veridger-framework=<name>` | `VERIDGER_FRAMEWORK` | Framework label on `case` lines (default `pytest`) |

### Usage

Run directly with `PYTHONPATH` or after editable installation (`pip install -e adapters/pytest`):

```sh
PYTHONPATH=adapters/pytest pytest -p veridger_pytest \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  --veridger-results=veridger/pytest-results.ndjson \
  pkg/test_cart.py
```

Collect a manifest without executing tests by adding `--collect-only`:

```sh
PYTHONPATH=adapters/pytest pytest -p veridger_pytest --collect-only \
  --veridger-manifest=veridger/pytest-manifest.ndjson \
  pkg
```

## Verification

Validate any adapter output locally with `ledger-cli` before syncing or uploading to a Veridger server:

```sh
java -jar ledger-cli.jar tests-sync plan veridger/manifest.ndjson
java -jar ledger-cli.jar tests-upload plan veridger/results.ndjson
```

Both commands parse the NDJSON file using the same reader and limits as the server and print `size`, `sha256`, and case/result counts on success.
