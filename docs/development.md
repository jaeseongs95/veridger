# Development and testing

[한국어](development.ko.md) · [Guide index](guide.md)

## Build and test

Every test is idempotent: on the same code it has the same result however often it runs, in whatever order, with whatever else
runs at the same time, and when it is the only one. A test makes what it starts from itself, under names of its own, looks only
at what it made, and puts back what it changes that others share. It depends on no result of another test, on no time of day,
chance or fixed pause, and on nothing that an earlier run left. A test that fails in one order only is wrong and is fixed, not
run again. The rules of the repository refuse a test that says in which order tests run and a static field of a test that
changes.

The build needs JDK 25, Node.js 24 (LTS) or later with npm, and the Gradle wrapper, which downloads Gradle itself. Node.js and npm are taken from the
`PATH` and bundle [the pages of the admin web](#the-pages-of-the-admin-web); npm downloads the packages from the registry that the machine is set to.

```sh
./gradlew build
```

The build compiles with warnings as errors, runs every module test against a running PostgreSQL, by default the Docker container of
`dev/test-db` (see the test database below; there is no embedded database and the build does not start one) and checks that no JDBC driver, JPA,
migration tool or Lombok is on a runtime classpath. Lombok works at compile time only: it writes the constructors that just assign
fields, the accessors named like their field, the SLF4J loggers and the private constructors of utility classes, with the settings of
`lombok.config` in the root directory. Records are used for value types, so `@Data` and `@Value` are not. The documentation tests of
`ledger-cli` check the README files, guides and release notes against the code.

The tests of the pytest adapter need a Python on the `PATH` with the tools of `.github/scripts/pytest-requirements.txt`; install them into a virtual environment with `python -m pip install --require-hashes -r .github/scripts/pytest-requirements.txt`.

The system test of `ledger-system-test` needs that same PostgreSQL and the built jars: it runs the installation
commands, `ledger-cli.jar`, `ledger-mcp-server.jar` and the hook jar as separate Java processes against the test database, so the build
makes the jars before it runs the test. It is part of `./gradlew build`; `./gradlew :ledger-system-test:systemTest` runs it alone.

### Test suites

The tests of a module are split by size into suites, each a source set of its own (`src/<suite>/java`) with a test task of the same
name. `./gradlew check` and `./gradlew build` run all of them; `./gradlew test` runs only the small tests of every module, which need
no database and no other process.

| Suite | What its tests may use | How it runs |
|---|---|---|
| `test` | The JVM of the test and files under a temporary directory | Test classes run concurrently in one JVM; a test that changes the JVM (a system property, the default locale, the root logger) is marked `@Isolated` and runs alone |
| `integrationTest` | The test database, Spring contexts, loopback HTTP | Several test JVMs at the same time, each test class or Spring context with a database of its own. The tests of `ledger-mcp-server` and `ledger-client-resident` run their classes at the same time in one JVM instead |
| `processTest` | Child processes: Java programs, shells, a headless browser | Most modules run the test classes at the same time in one JVM, because the tests wait for the processes they start. A test that holds a program to a real time limit of the product has the tag `timed`; in the modules of the client hook these tests are a task of their own, `timedProcessTest`, which runs alone after every other test task of the run |
| `repositoryScanTest` | The files of the repository, read as text (sources, build files, documents) | Runs again only when the scanned files change |
| `systemTest` | The packaged jars of the product, installed and started as processes on the test database (`ledger-system-test`); the server in a Spring context together with the built client hook, started as a process (`ledger-mcp-server`) | `ledger-system-test` runs test classes at the same time in one JVM; the test classes share one installation, except `PackagedProductSystemTest`, which installs, restarts and stops its own. The programs that it starts take several gigabytes together, so it runs after the other test tasks of the run. `ledger-mcp-server` uses one test JVM |

The tests of the purposes are the system tests in the package `org.veridger.system.purpose` of `ledger-system-test`. Each class
shows one purpose of the product, listed in `Purpose.java`: that a session never approves its own work, that nothing is reported
as done without evidence, that a session does only what the owner allowed and only in that project, that only a test that ran
and passed counts as passed, that no work starts before its rules are acknowledged, and that no change can be hidden from the
history. A test installs the product, uses only the MCP tools, the admin web and the CLI, and tries both what should work and
the ways around it. A purpose without a test fails the build. A release is held to these tests. The code coverage has only a
floor of 80%, which the Quality Gate of the SonarQube server holds; to be above it is no reason to release.

The server knows only what is recorded. Work that no record names, and a second session that the same agent opens, look like
independent work to it, and no test claims otherwise.

Each run takes the tests in another order, so that the CI finds a test that depends on the order. Gradle runs test classes and
the methods of each class in a random order and prints the seed of each test task at its start and after a failure;
`-Pveridger.test.seed=N` runs that order again. Vitest shuffles files and tests and prints its seed, and the tests of the pytest
adapter and of the workflow scripts are shuffled under pytest; `VERIDGER_TEST_SEED=N` runs that order again for both. The tests of
the JavaScript adapter run with `node --test --test-randomize`, which prints a seed that `--test-random-seed=N` takes.

The tests of `ledger-arch-checks` hold the test code of every module to these rules:

- No test says in which order tests or test classes run (`@Order` and `@TestMethodOrder` of JUnit), and no static field of a
  test changes, but the ones that JUnit fills (`@TempDir`, `@RegisterExtension`).
- A test waits for a condition, never for a fixed time: it uses `Waits` of `ledger-test-platform` (`until`, `untilOrFail`,
  `holdsFor`, and `hang` for a program that the test plays), not `Thread.sleep`.
- A small test that changes the state of the whole JVM (a system property, the default time zone or locale, the standard streams,
  a security provider, a logger) is marked `@Isolated` or `@ResourceLock`.
- Classes for an ArchUnit rule come from `ArchitectureRules` of `ledger-test-platform` (`productionClasses`, `classesWithTests`,
  `classesOf`), which imports a package tree once per test JVM.

`./gradlew check testTimeSummary` runs the tests and then prints the time of each module and suite and the slowest test classes
(also written to `build/reports/test-times/summary.txt`). After a test run, `./gradlew testTimeSummary` alone sums up the results that
run left.

### The files of the tests for the ledger

The tests of this repository run with the adapters that the product ships, so an ordinary run leaves the files that the ledger
takes: which test checks which test case, and the result of each case. A run sends nothing anywhere.

```sh
./gradlew check veridgerTestList veridgerTestResults
```

| File in `build/veridger` | Written by |
|---|---|
| `java-manifest.ndjson` | `veridgerTestList`, from the compiled tests of all modules and of `build-logic`, whichever tests ran |
| `java-results.ndjson` | `veridgerTestResults`, from the last build that ran tests in each module (the results of that run only, not of an earlier one of another test task); run `check` on the commit first when the results stand for it |
| `admin-web-manifest.ndjson`, `admin-web-results.ndjson` | `:ledger-admin-web:frontendTest`, which runs the tests of the pages of the admin web |
| `js-manifest.ndjson`, `js-results.ndjson` | `:ledger-test-adapter:repositoryScanTest`, which runs the tests of the JavaScript adapter |
| `python-manifest.ndjson`, `python-results.ndjson` | the same task, which runs the tests of the pytest adapter |
| `scripts-manifest.ndjson`, `scripts-results.ndjson` | the same task, which runs the tests of the Python scripts in `.github/scripts` |

The tests of the JavaScript reporters in real runs of Jest and Vitest need the packages of those, so no Gradle task runs them. The CI
does, and this command leaves the two files `frameworks-*.ndjson`. It installs the locked packages below `ledger-test-adapter/build`:

```sh
VERIDGER_MANIFEST_OUT=build/veridger/frameworks-manifest.ndjson \
VERIDGER_RESULTS_OUT=build/veridger/frameworks-results.ndjson VERIDGER_SUITE=frameworks \
node --test --test-reporter=spec --test-reporter-destination=stdout \
  --test-reporter=./adapters/js/veridger-node-reporter.js --test-reporter-destination=stdout \
  adapters/frameworks/test_frameworks.js
```

A test without the number of a test case fails `check`, because the ledger would never hear of its result.

One command, `veridgerSend`, does the part of the transfer that needs no right to write to the ledger. It calls the installed `ledger-cli.jar`:

```sh
./gradlew veridgerSend -Pveridger.cli=<ledger-cli.jar>
./gradlew veridgerSend -Pveridger.cli=<ledger-cli.jar> -Pveridger.staging=staging.json
```

1. Without `veridger.staging` it checks every file above with `tests-sync plan` or `tests-upload plan` and prints its size and SHA-256. It warns of each file that no run has written.
2. Register one file with `ledger_test_sync` or `ledger_test_results` and save the answer as `staging.json` outside the repository: it holds the ticket of the transfer.
3. With `veridger.staging` it finds the file whose SHA-256 the answer names and sends it. A file that a later run wrote again is not sent.
4. Finish with the same tool and its `ingest_id`, then go on with the next file.

The tool calls of steps 2 and 4 stay, because only a session that may write to the ledger can make them.

[Test client adapters](test-adapters.md) describes the files.

### The test database

The module tests need a running PostgreSQL 18 or later. `dev/test-db/compose.yaml` runs one in Docker with the server image,
accounts and database of the Ubuntu CI job; start it before the tests, from the repository root:

```sh
docker compose -f dev/test-db/compose.yaml up -d --wait
```

In IntelliJ IDEA, the Services tool window starts the same file. The tests, run by Gradle or from the IDE (which runs them through
Gradle), then need no setting: by default they connect to `127.0.0.1:55432`, database `ledger_test`, as its owner `ledger_test`,
and the tests of the account rights also log in as the least-privilege application account `ledger_test_app`. To look at the
databases of the tests in the Database tool window of the IDE, connect to that address as `ledger_test` with the password of
`dev/test-db/owner.pw` and show all databases. The passwords in `dev/test-db/*.pw` are test values, published like those of the CI
workflow: the container listens on the loopback address only, and never holds real data.

The container keeps its data in memory with the durability settings off (`fsync`, `synchronous_commit` and `full_page_writes`),
for fast DDL. It restarts with Docker, empty; its init script makes the accounts and the database again, and the tests build their
templates again. `docker compose -f dev/test-db/compose.yaml down` stops and removes it.

Each test works in a database or a schema of its own that it creates and drops, so
nothing remains except inside that database server, and one test JVM holds at most 10 connections. A test that cannot reach the database fails with a
connection error; it is not skipped and does not fall back to another database.

The database tests apply the schema files once to a template database named after their digest (`<database>_tpl_<digest>`). They give each test, test class or Spring context a
database of its own copied from it (`<database>_c<time>_<random>`), which is several times faster than applying the schema files again.
A test of an upgrade gets a copy of a template of an earlier schema version instead (`<database>_tpv<version>_<digest>`, built the
first time a version is asked for). The templates stay for the next run and a change of a schema file makes new ones; the copies are
dropped when their test ends, and the leftovers of an interrupted run are dropped by a later one. The tests that build the tables
themselves (the migration, `setup`, the system test) work in an empty schema of their own
instead. The owner account must therefore be allowed to create databases (`CREATEDB`). The integration tests of a module run in several test JVMs at the same time, each with copies of
its own; `-Pledger.test.forks=1` runs them in one, for an instance that allows few connections.

Another PostgreSQL is named with Gradle properties, on the command line or in `~/.gradle/gradle.properties`. The values below are
the defaults, the container of `dev/test-db`; a password file path that is not absolute is resolved against the repository root:

```sh
./gradlew test \
  -Pledger.test.jdbc-url=jdbc:postgresql://127.0.0.1:55432/ledger_test \
  -Pledger.test.jdbc-user=ledger_test \
  -Pledger.test.app-user=ledger_test_app \
  -Pledger.test.jdbc-password-file=dev/test-db/owner.pw \
  -Pledger.test.app-password-file=dev/test-db/app.pw
```

A password is never a property value: the two password file properties name a file whose first line is the password, and only the
test JVM reads it. The password of a database other than the test container is never written to code, configuration, logs or
commit messages.

### Optional properties for machines with few resources

The test JVMs are not limited by default. On a machine with few resources, the following optional Gradle properties limit them:
the number of test JVMs run at the same time (`-Pledger.test.forks`), the number of database test tasks run concurrently (`-Pledger.test.dbParallel`, default `2`), the maximum heap size of each (`-Pledger.test.maxHeapSize`), and the number of processors each reports (`-Pledger.test.activeProcessorCount`). They are
passed on the command line and are not set in the repository, so they do not affect other users of it. A value that is not a
number, or is smaller than 1, fails the build at configuration time.

```sh
./gradlew test -Pledger.test.forks=1 -Pledger.test.dbParallel=1 -Pledger.test.maxHeapSize=1g -Pledger.test.activeProcessorCount=1
```

### Build speed

`gradle.properties` switches on the Gradle configuration cache, the build cache and parallel execution (`org.gradle.configuration-cache`,
`org.gradle.caching`, `org.gradle.parallel`), and parallel model building for IDE sync (`org.gradle.tooling.parallel`). It leaves the Gradle daemon and file watching at their defaults; a run without the daemon gives `--no-daemon` on the command line. A second `./gradlew build` with
nothing changed reuses the configuration and runs only the tasks whose inputs changed. The tests of the modules that use the test
database (`ledger-database`, `ledger-application`, `ledger-mcp-server`, `ledger-admin-web`, `ledger-server-tool`, `ledger-cli`, `ledger-system-test` and `ledger-test-platform`) are the
exception: the state of the database is an input that Gradle cannot see, so they run every time and are never taken from the build
cache or stored in it. Because each test class or Spring context isolates itself in a database or a schema of its own and stays within 10 connections per JVM, up to 2 database test tasks run concurrently by default. Set `-Pledger.test.dbParallel=1` if your test database role has a tight connection limit. Test connections enable session-level `synchronous_commit = off` for fast DDL and write tests. Tasks that do not use the database (the small tests, `repositoryScanTest` of every module, and the modules without database tests) run alongside them and can be taken from the cache. The small tests and `repositoryScanTest` use every processor in one test JVM, so these tasks run one at a time: while several of them run, processes of low priority, such as those of the browsers that the tests open, do not get to end and keep their memory. `processTest` uses no database either and runs alongside them; only the `systemTest` of `ledger-system-test` and, after it, `timedProcessTest` wait until the other test tasks of the run are done. The limits of a machine (the number of workers, the
test JVMs, the heap, the processors) are not repository settings: give them as command arguments, for example `--max-workers=1`
together with the properties above.

### Dependency verification

`gradle/verification-metadata.xml` turns on Gradle dependency verification: every jar, POM and module file that the build resolves
must match a recorded SHA-256 checksum, and a file that its repository signs must also carry a valid PGP signature of the key
that its entry names, or the build fails. The public keys are in `gradle/verification-keyring.keys`, and the build asks no key
server. No key is trusted for a whole group and none is ignored. A file without a signature is held to its checksum alone, and
its entry says so. Two kinds of file are trusted by name instead: source jars
(`*-sources.jar`) and the source archive of the Gradle distribution (`gradle-<version>-src.zip`). An IDE such as IntelliJ IDEA
downloads them during Gradle sync so that you can browse library and Gradle code, and they are never on a compile or runtime
classpath or in a release artifact. Javadoc jars and every other artifact stay verified. Because Gradle matches a trust rule
against the file name alone, `./gradlew check` runs `verifyTrustedArtifactsOffClasspath`, which fails when a file that a trust rule
matches is resolved on any configuration of a module or on the build script classpath. The build accepts only trust rules by
file name.

When you add or upgrade a dependency, record the checksums and the keys of the new artifacts:

```shell
./gradlew -Ppitest=true --warning-mode=summary --write-verification-metadata pgp,sha256 --export-keys help checkLicense :build-logic:testClasses
```

`help` alone records every resolvable configuration of every module of the root build, those of all test source sets included.
`checkLicense` adds the POM files that the license check reads, `:build-logic:testClasses` the dependencies of the tests of
build-logic and `-Ppitest=true` the tools of the mutation tests, and `--warning-mode=summary` keeps their deprecation warnings from failing the command. While Gradle writes, it takes
keys from the key servers in spite of `<key-servers enabled="false"/>`.
Gradle records a new key as a key that is trusted for a whole group
(`<trusted-keys>`) and one that it cannot get as a key to ignore (`<ignored-keys>`). Before you commit, replace each such entry
with a `<pgp value="..."/>` line on each artifact that the key signs, with the fingerprint of the primary key, and keep the
`<sha256>` line. A check of the repository refuses the two lists. Compare the fingerprint of a new key with the one that the
publisher states, where the publisher states one.

Review the diff of `gradle/verification-metadata.xml` and of the keyring before you commit them: only the artifacts and keys of
the dependencies that you changed should be added, and the entries of versions that are no longer used can be removed.

An IDE sync resolves more files than this command does, for example POM and module files that the Kotlin script model and the
Gradle API model read. The command does not record them, so a build can pass while the IDE sync fails with
`Dependency verification failed`. After a dependency or Gradle upgrade, sync the project in the IDE once. If the sync names a file
without a checksum, record its SHA-256 in `gradle/verification-metadata.xml` after you compare the file with the checksum that its
repository publishes. Do not add a trust rule for it: trust rules are only for the source files above.

### The pages of the admin web

The pages of the admin web are React components that the server feeds through Inertia. The server side is in `ledger-admin-web/src/main/java`: the handlers
keep the permissions and the forms, and the package `org.veridger.admin.page` writes their model as JSON. The browser side is in `ledger-admin-web/frontend/src`:

| Folder | What it holds |
|---|---|
| `pages` | One file for each page that a handler names: in `shared`, or in `phone`, `tablet` and `desktop` where a device lays it out in its own way; `parts` holds the pieces of pages |
| `devices` | The frame, the menu, the list and the filters of each kind of device |
| `records` | What lists and records have in common |
| `ui` | Buttons, dialogs, fields and other elements without knowledge of the ledger |
| `lib` | Texts, addresses, formats and requests |

The texts come from the message files of the server, so a text has one place. The browsers that the bundle is built for are `build.target` in `vite.config.ts`.

Gradle runs `npm ci` and the bundle by itself, and `./gradlew check` runs the tests of the pages (Vitest, `ledger-admin-web/frontend/test`) as the task
`frontendTest`. To run them alone after `npm ci`:

```sh
cd ledger-admin-web/frontend
npx vitest
```

`npm run typecheck` checks the types only. There is no development server of its own, because a page needs the data of the server: build the jar with
`./gradlew :ledger-admin-web:bootJar` and start the admin web with it to see a change.

## Layout

- `ledger-domain`, `ledger-attestation`, `ledger-files`, `ledger-release`, `ledger-web`, `ledger-test-format`, `ledger-database`, `ledger-application`, `ledger-mcp-server`, `ledger-admin-web`,
  `ledger-command-line`, `ledger-client-commands`, `ledger-server-tool`, `ledger-cli`, `ledger-seed`, `ledger-hook-client`, `ledger-client-resident`, `ledger-test-adapter`: the modules above, each with `src/main` and `src/test`; `ledger-system-test` and `ledger-arch-checks` have `src/test` only. `ledger-test-platform` contains only test code: the support that the tests of every module share. Its main part needs no module of the product (the shared architecture and source rules, and the `@VeridgerCase` marker of `ledger-test-adapter` that keeps a rewritten test linked to its ledger test case); its feature `database` holds the template and copied test databases and is used by the integration tests only. No main code depends on it.
- `adapters/`: file-only test client adapter wrappers and plugins for Gradle (`adapters/gradle`), Maven (`adapters/maven`), Jest and Vitest (`adapters/js`), and pytest (`adapters/pytest`).
- `clients/claude`, `clients/codex`, `clients/antigravity`: the manifests and README of each client plugin; the build stages them with
  the hook jar into `ledger-client-resident/build/client-plugins`, with both jars of the hook.
- `docs/`: the guides, the release note format and the release notes.
- `dev/test-db/`: the Docker test database of the module tests (`compose.yaml`, its init script and the published test passwords).
- `gradle/`, `build.gradle.kts`, `settings.gradle.kts`: the build. `build-logic/`: the convention plugins, applied by id: `veridger.java-module` by every module, `veridger.database-tests` and `veridger.mutation-tests` by the modules that need them, `veridger.timed-process-tests` by the modules whose process tests hold a program to a real time limit (`ledger-client-resident`, `ledger-hook-client`), and `veridger.root-checks` and `veridger.send` (the task `veridgerSend`, which sends the lists and results of the tests to a ledger) by the root project. Besides `test` (small tests), `veridger.java-module` gives every module the test suites `integrationTest` (test database, Spring contexts), `processTest` (child processes), `repositoryScanTest` (repository files read as text) and `systemTest` (the packaged product), each in `src/<suite>/java` and run by `check`; a suite without that folder has no tests, and only `ledger-system-test` has system tests (see [Test suites](#test-suites)).
- `deploy/`: the installers (`install.sh`, `install.cmd`, `install-hook.sh`, `install-hook.cmd`) and the host updaters (`veridger-updater.sh`, `veridger-updater.cmd`).
- The 1.x implementation (DBHub, Node and PostgreSQL functions) is not part of 2.x or later and is no longer in the tree. Its source is available at the tag `v1.1.0`.

## Publishing a release

The release assets are built and signed by the workflow `.github/workflows/release-publish.yml`, not on a developer machine, so
that the private signing key exists only as the secret `RELEASE_SIGNING_SSH_KEY` of the GitHub Environment `release`, whose deployment branch is `main`. The installers, the host updaters and
the update check of the admin web verify the signature of `SHA256SUMS` with the public key that they pin (see Verifying a release
in the installation guide).

Both publishing workflows, `release-publish.yml` and `docker-publish.yml`, take the libraries and plugins of Gradle from Maven
Central and the Gradle Plugin Portal, the npm packages of the admin web pages from the npm registry and the pip packages that
build the wheel of the test SDK from PyPI. They restore no cache. Gradle checks what it downloads as described under
[Dependency verification](#dependency-verification), npm against the digests of its lock files and pip against the hashes of the
requirements file. The image build takes Node.js and npm from the `NODE_IMAGE` base image of the `Dockerfile`.

A release or hotfix pull request from `release/**` or `hotfix/**` to `main` is verified in a single run of `.github/workflows/repository-checks.yml`
(while `.github/workflows/release-candidate-verification.yml` remains available for manual `workflow_dispatch` runs on `release/**` before opening a pull request, without duplicating runs on `push`). It runs
the Ubuntu and Windows checks of the repository, analyzes the commit with SonarQube and waits for the Quality Gate, and then
checks the processed analysis against the quality criteria of the repository with `.github/scripts/sonar_quality_criteria.py`:
overall and new duplicated lines below 1.0%, no open security, reliability
or maintainability issue, neither in all the code nor in the new code, no security hotspot left to review (`TO_REVIEW`), and no analysis warnings (`0`). Because those measures count only what the server does not hide, the check
also fails when anything is hidden on the server: an issue resolved by hand as accepted or false positive, a security hotspot
marked as reviewed, or an analysis scope or issue exclusion setting that the project stores or inherits (`sonar.exclusions`,
`sonar.inclusions`, the test, global, coverage and duplication exclusions, and `sonar.issue.ignore.*` or
`sonar.issue.enforce.multicriteria`); it names such a setting and never prints its value. The check judges only the analysis of that run (its task,
its commit, and no other analysis queued or running) and fails when a measure is missing or the analysis cannot be confirmed. The
one exception is new code with nothing to measure: the new code duplication passes as not applicable when the analysis reports
exactly 0 new lines (`new_lines`). The coverage of all and of new code is printed and not judged here: its floor of 80% is a
condition of the Quality Gate on the server, which the analysis waits for. The
[tests of the purposes](#test-suites) are what a release is held to. The workflow only reads the repository: it never commits to the release branch, so the head of the pull
request to `main` stays the commit that was verified. The same check follows the development analysis on a local
machine (`--project veridger --report-task build/sonar/report-task.txt`); it reads the token from `SONAR_TOKEN`, or from the
file that the Gradle property `sonar.token-file` names when that file is given with `--token-file`, and never prints it. Like the
Gradle property, it takes the token from the first line of the file.

The repository checks compile the modules and their tests once, in the job `build`, before any test. Its build cache starts
empty and goes to the test groups of Ubuntu and Windows as the artifact `compiled-modules`, so a group restores the compiled
classes and runs its tests on its own system. The PostgreSQL of the Windows groups listens on port 15432 (`PGPORT`), below
the ports that Windows reserves by itself. The same job collects what Gradle and npm download for all checks under `.gradle/libraries`, which the test groups, the license
check and the SonarQube jobs restore: Gradle reads it as a read-only dependency cache (`GRADLE_RO_DEP_CACHE`), npm as its cache
without asking the registry again (`npm_config_prefer_offline`). Its cache entry is named after what declares the dependencies
(the version catalog, the verification metadata, the Gradle wrapper, the build files and the lock files of npm), so a run whose
dependencies the cache holds downloads none of them. A run of a branch whose dependencies differ starts from the newest
entry that it can read and downloads what is missing. A run on `main` takes the very same dependencies or nothing, so its
entry, with which every new branch starts, holds only what `main` needs, and its first run after a change of the dependencies
downloads all of them. pip keeps what it downloads in the cache of `setup-python`. The Windows test groups keep the PostgreSQL
archive, and the system group WinSW too, each checked against its pinned SHA-256. A run reads the caches of its own branch, of
the base branch of its pull request and of `main`, so the first run of a pull request after a dependency change downloads the
changed packages once. When the build fails, no group starts and the required checks fail.

The Gradle dependency cache of the workflows is saved only by runs on `main` (a push or a manual run), whose entries the
runs of every branch and pull request restore. It holds no downloaded library: those are in the entry of `.gradle/libraries`. Every
other run, pull requests included, only reads it. The configuration cache is no part of it, and no run keeps it for a later
one: its entries refer to files of the Gradle home that only the run that wrote them has, so a later run throws them away and
every job configures the build itself. When a release is merged,
`.github/workflows/main-checks.yml` runs the repository checks on `main`, so the caches that every run restores are those of
the latest release.

A run of the repository checks other than on `main` also publishes its test results to the project ledger: the job `ledger`
joins the results of the groups of both systems into one run, for the milestone that the
repository variable `VERIDGER_MILESTONE` names, or else the `version` of `gradle.properties`
(secrets `VERIDGER_CI_TOKEN` and `VERIDGER_SERVER_URL`). A manual run (`gh workflow run repository-checks.yml --ref <branch>`)
first syncs the lists of the tests with its OIDC token, which the OIDC trust policy of the project admits (audience
`veridger-ci`; a workflow that calls the checks grants `id-token: write`), and then analyses the branch into the SonarQube
project `veridger` with the secret `SONAR_DEVELOP_TOKEN`, one analysis at a time. A pull request publishes and does not sync.
A run of a fork or of Dependabot has no secrets and says that it published nothing.

A failed test group or license check stops nothing else, so one run shows every failure: every group of both matrices runs to
its end, and inside a group the tests of Gradle (`--continue`) run once its database stands, whatever an earlier step did, with
the checks beside Gradle after them. The command line of the ledger and the list of the Java tests are built in a job of their
own, `ledger-tools`, beside the groups: a failure there keeps no group from its tests and still fails the required Linux check.
The job `ledger` publishes the results after every group ended, passed or failed, and not in a cancelled run. It fails when
the milestone that it names is released already (its tag stands on another commit); the run summary names the milestone.

The README badges are refreshed by the same workflow after the merge, never on the release branch. Its `badges` job reads
the merged release commit (the second parent of the merge commit on `main`) and refreshes the badges only when that commit
has the current, idle `veridger-release` analysis. It checks that analysis again against the quality criteria; a failed
check stops the job before any badge is written. It then commits the changed badges to `develop`, on the `develop` commit
whose files it compared, with the GitHub Actions token of that job, the only job of the checks that may write. When
`develop` has moved in the meantime, the existing badges are kept. The badges therefore reach `main` with the next
release, which is cut from `develop`; until then the README of `main` shows the analysis of the release before it.

A hotfix (a patch release that branches as `hotfix/*` from `main`) is the exception: it is released and deployed without waiting for the
independent verification of the work or of the release note. Everything else stays: the author reads the whole change, the tests on both
systems, the purpose tests and the SonarQube criteria pass, and no blocking issue of its milestone is open. The ledger is written on time
and records this as the author's check, never as independent verification.

1. Before cutting or tagging a release, confirm the pre-release independent verification gate in the project ledger: every scope item of the target milestone (including carried-over blocking issues from earlier release lines) must hold independent verification (`VERIFIED`, never author self-reported `RESOLVED` or `COMPLETED` alone), with zero open blocking issues and zero unverified returned items in milestone readiness. On the release branch, raise `version` in `gradle.properties`, set the default version of the four installers
   (`VERSION=` in `install.sh` and `install-hook.sh`, `VI_VER` in `install.cmd`, `VH_VER` in `install-hook.cmd`) to the same
   release, and add `docs/release-notes/<version>.md`. The release verification test fails when the scripts and the build disagree.
   The date in its title is a draft until the release is published: write the expected day and correct it in step 5 if it differs.
   Have the release note independently verified for public security hygiene and factual accuracy before tagging or publishing.
   The MCP tool descriptions need no step of their own: their version marker follows `version`, and only a tool whose
   SHA-256 fingerprint test fails is reviewed (see [Description review gate](mcp.md#description-review-gate)).
2. Merge the independently verified and CI-verified release candidate to `main` and push the tag `vX.Y.Z` on the merge commit only after both gates pass. A hotfix follows the exception above. No commit is added to
   the release branch after its verification, so the required checks of the pull request do not run again.
3. Run the workflow from `main` with the tag as its only input: `gh workflow run release-publish.yml --ref main -f tag=vX.Y.Z`.
   It refuses a tag that is not on `main`, does not match the version of the build or of the four installers, or has no release
   note. Two jobs run: `build` has no signing key and no other secret; it runs `./gradlew assemble`, packs the test SDKs with `.github/scripts/pack-test-sdks.sh`, writes `SHA256SUMS` (its first line is
   `# veridger-release vX.Y.Z`, its second line `# veridger-required-schema V<n>` with the highest schema file
   `V<n>__*.sql` of the tag, then the six jars, the six scripts and the three packages of the test SDK) and hands the files over as an artifact. `sign` uses the
   Environment `release` and runs no code of the repository: it computes `SHA256SUMS` again from the files and requires the same
   bytes, signs it with `ssh-keygen -Y sign -n veridger-release`, checks the signature with the key that the scripts pin, and
   creates a draft release with every asset and `SHA256SUMS.sig`.
4. Check the draft release, then publish it. Publishing starts `.github/workflows/sdk-publish.yml`: it takes the three packages
   of the test SDK from the release, checks them against the signed `SHA256SUMS`, and uploads the Maven and npm packages to GitHub
   Packages, each in a job of its own. GitHub Packages has no Python registry, so the wheel of the pytest package is an asset of
   the release only. The jobs that upload check out the commit of the tag that the first job verified and run in the Environment
   `sdk-publish`, which admits the tags `v*` and the branch `main` and holds no signing key (the Environment `release` admits
   only `main`, and a published release runs on its tag). A registry refuses a version that it holds, so when an upload failed,
   start only the failed jobs again. The date in the title of the release note is the UTC date of the day on which
   the release is published ([release notes format](RELEASE_NOTES_FORMAT.md)).
5. Right after publishing, check the date of the note against the time at which GitHub published the release:

   ```sh
   published="$(gh release view vX.Y.Z --json publishedAt -q .publishedAt)"
   python3 .github/scripts/release_notes_links.py docs/release-notes/X.Y.Z.md vX.Y.Z --published-at "$published" -o RELEASE_NOTES.md
   ```

   The command stops with an error when the title of the note has another date than the UTC date of `publishedAt`. Then
   correct the date of the note in the repository, run the command again, and replace the text of the release with
   `gh release edit vX.Y.Z --notes-file RELEASE_NOTES.md`. Read back the published body with
   `gh release view vX.Y.Z --json body -q .body` to confirm the UTC date and verify there is no encoding or truncation damage.
6. After publishing, update the description of the milestone of the release in the ledger of the project, so that it records
   what was published and no longer reads as planned: the time of publication, the tag and the commit it points to, the commit
   that brings `main` back into `develop`, the database schema of the release, the runs of the release candidate verification
   and of `release-publish.yml`, and the quality figures of the release analysis (coverage and duplicated lines of all and of
   new code, issues and security hotspots to review). Read the milestone again to confirm the new description; the release is
   complete only then.

The public key is a literal in the six scripts and in `ReleaseSignatureVerifier`; a new signing key is a change of all of them
and a new release.
