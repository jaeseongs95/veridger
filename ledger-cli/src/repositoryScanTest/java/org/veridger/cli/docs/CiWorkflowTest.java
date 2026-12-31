// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * the repository checks run for review-ready pull requests and are reused by release verification.
 */
@VeridgerKind("UNIT")
class CiWorkflowTest {

    private static final String REPOSITORY_CHECKS = ".github/workflows/repository-checks.yml";
    private static final String REVIEW_READY = "    if: github.event_name != 'pull_request' || !github.event.pull_request.draft";

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6063")
    @Test
    @DisplayName("Pull requests from hotfix branches run the full ubuntu, windows, and main-targeted sonar jobs without skipping")
    void hotfixPullRequestsRunFullRepositoryAndSonarChecks() {
        String workflow = Repository.read(REPOSITORY_CHECKS);
        assertThat(workflow)
                .doesNotContain("!startsWith(github.head_ref, 'hotfix/')")
                .contains("  ubuntu-group:\n" + REVIEW_READY + "\n", "  windows-group:\n" + REVIEW_READY + "\n");
        String expectedMainPrBranchFilter = "(startsWith(github.head_ref, 'release/') || startsWith(github.head_ref, 'hotfix/'))";
        assertThat(workflow.split(Pattern.quote(expectedMainPrBranchFilter), -1)).hasSize(4);
    }
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5864")
    @Test
    @DisplayName("the checks that the protected branches require keep their names: the job of each runner needs every group of that runner (the Linux one also the license check and the tools of the ledger, which only main skips), runs also when one failed, and passes only when all of them passed")
    void theRequiredChecksPassOnlyWhenEveryGroupPassed() {
        for (String runner : List.of("ubuntu", "windows")) {
            Map<?, ?> summary = job(REPOSITORY_CHECKS, runner);
            assertThat(summary.get("name")).isEqualTo("check (" + runner + "-latest, JDK 25, PostgreSQL 18)");
            assertThat(summary.get("needs")).isEqualTo("ubuntu".equals(runner) ? List.of("ubuntu-group", "licenses", "ledger-tools")
                    : List.of(runner + "-group"));
            assertThat(String.valueOf(summary.get("if"))).startsWith("always() && ");
            List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, runner);
            assertThat(steps).hasSize(1);
            assertThat(((Map<?, ?>) steps.getFirst().get("env")).get("RESULT"))
                    .isEqualTo("${{ needs." + runner + "-group.result }}");
            assertThat(text(steps.getFirst(), "run")).contains("ubuntu".equals(runner)
                    ? "[[ \"$RESULT\" == \"success\" && \"$LICENSES\" == \"success\" ]]" : "[[ \"$RESULT\" == \"success\" ]]");
            if ("ubuntu".equals(runner)) {
                assertThat(((Map<?, ?>) steps.getFirst().get("env")).get("TOOLS")).isEqualTo("${{ needs.ledger-tools.result }}");
                assertThat(text(steps.getFirst(), "run")).contains("[[ \"$TOOLS\" == \"success\""
                        + " || ( \"$TOOLS\" == \"skipped\" && \"$GITHUB_REF\" == \"refs/heads/main\" ) ]]");
            }
            Map<?, ?> group = job(REPOSITORY_CHECKS, runner + "-group");
            assertThat(String.valueOf(((Map<?, ?>) group.get("strategy")).get("fail-fast"))).isEqualTo("false");
        }
        assertThat(((Map<?, ?>) steps(REPOSITORY_CHECKS, "ubuntu").getFirst().get("env")).get("LICENSES"))
                .isEqualTo("${{ needs.licenses.result }}");
        assertThat(job(REPOSITORY_CHECKS, "sonar").get("needs")).isEqualTo(List.of("build", "ubuntu", "windows"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7872")
    @Test
    @DisplayName("the groups of both systems start only after the modules compiled, and take from that job only what it compiled in this run and the libraries: its build cache starts empty and it runs no test")
    void theGroupsTestWhatTheBuildJobCompiled() {
        String cache = "/caches/build-cache-1";
        // the home that the set-up of Gradle names, which on Windows is not the one of the account
        String emptying = "rm -rf \"$GRADLE_USER_HOME" + cache + "\"";
        List<Map<?, ?>> build = steps(REPOSITORY_CHECKS, "build");
        int compile = only(build, "run", emptying);
        String script = text(build.get(compile), "run");
        String gradle = script.substring(script.indexOf("./gradlew"));
        assertThat(script.substring(0, script.indexOf(gradle))).contains(emptying);
        int collect = only(build, "run", "--dry-run");
        assertThat(IntStream.range(0, build.size()).filter(i -> text(build.get(i), "run").contains("./gradlew")).boxed())
                .as("the other start of Gradle is a dry run: what may fail beside the compilation is another job's")
                .containsExactly(compile, collect);
        assertThat(text(build.get(collect), "run").split("\\./gradlew", -1)).as("the starts of Gradle in it").hasSize(2);
        assertThat(gradle.replace("\\\n", " ").strip().split("\\s+")).filteredOn(word -> !word.startsWith("-"))
                .as("the tasks of the build job").hasSizeGreaterThan(1).startsWith("./gradlew")
                .filteredOn(word -> !"./gradlew".equals(word))
                .allSatisfy(task -> assertThat(task).matches("(?::build-logic:)?(?:classes|\\w+Classes)"))
                .as("what the lifecycle tasks above do not compile, and every group would compile again")
                .contains("startClasses", "aotClasses", "aotTestClasses", ":build-logic:testClasses");
        Map<?, ?> uploaded = handedOver(build, "actions/upload-artifact@", "compiled-modules", compile);
        assertThat(uploaded.get("path")).isEqualTo("${{ env.GRADLE_USER_HOME }}" + cache);
        Map<?, ?> libraries = handedOver(build, "actions/cache/save@", BUILD_KEY, collect);
        Map<?, ?> earlier = (Map<?, ?>) build.get(positionOfTheRestoring(build)).get("with");
        assertThat(((Map<?, ?>) job(REPOSITORY_CHECKS, "build").get("outputs")).get("libraries-key"))
                .as("the key that the other jobs take").isEqualTo(BUILD_KEY);
        assertThat(earlier.get("path")).as("where the libraries of the run before go").isEqualTo(libraries.get("path"));
        assertThat(libraries.get("path")).as("what the job collects").isEqualTo(LIBRARIES);
        assertThat(text(build.get(collect), "run")).contains("cp -r \"$GRADLE_USER_HOME/caches/modules-2\" " + LIBRARIES + "/");
        assertThat(positionOfTheRestoring(build)).isLessThan(compile);

        for (String name : List.of("ubuntu-group", "windows-group")) {
            Map<?, ?> group = job(REPOSITORY_CHECKS, name);
            assertThat(group.get("needs")).as(name).isEqualTo("build");
            assertThat(String.valueOf(group.get("if"))).as("%s does not start after a failed build", name)
                    .doesNotContain("always()", "failure()", "cancelled()");
            List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, name);
            // the set-up restores the Gradle home, so what is downloaded before it would be lost
            int setUp = only(steps, "uses", "gradle/actions/setup-gradle@");
            int checks = only(steps, "run", "--no-daemon");
            assertThat(text(steps.get(checks), "run")).as("%s runs its later suites when an earlier one fails", name)
                    .contains(" --continue ");
            List<Map<?, ?>> before = steps.subList(0, checks);
            // what the set-up restores holds the test results of an earlier run, which would stand for the tests of this one
            int emptied = only(steps, "run", emptying);
            assertThat(emptied).as(name).isGreaterThan(setUp);
            assertThat(steps.get(emptied).get("if")).as(name).isNull();
            assertThat(handedOver(before, "actions/download-artifact@", "compiled-modules", emptied).get("path"))
                    .as(name).isEqualTo("${{ env.GRADLE_USER_HOME }}" + cache);
            Map<?, ?> taken = handedOver(before, "actions/cache/restore@", NEEDED_KEY, setUp);
            assertThat(taken.get("path")).as(name).isEqualTo(libraries.get("path"));
            assertThat(taken.get("enableCrossOsArchive")).as(name).isEqualTo(libraries.get("enableCrossOsArchive")).isEqualTo(true);
            assertThat(taken.get("fail-on-cache-miss")).as(name).isEqualTo(true);
            assertThat(((Map<?, ?>) steps.get(checks).get("env")).get("GRADLE_RO_DEP_CACHE")).as(name)
                    .isEqualTo("${{ github.workspace }}/.gradle/libraries");
        }
    }

    /** The key of the libraries as the build job reads it, and as the other jobs of the workflow read it. */
    private static final String BUILD_KEY = "${{ steps.libraries.outputs.cache-primary-key }}";
    private static final String NEEDED_KEY = "${{ needs.build.outputs.libraries-key }}";
    /** The folder in which Gradle keeps the configured build. */
    private static final String CONFIGURATION_CACHE = ".gradle/configuration-cache";
    /** What an entry of the configured build holds: the build and the classes of the version catalog that it refers to. */
    private static final String CONFIGURED_BUILD = CONFIGURATION_CACHE + "\n${{ env.GRADLE_USER_HOME }}/caches/*/dependencies-accessors\n";

    /** The folder of the downloaded libraries, which the cache holds from job to job and from run to run. */
    private static final String LIBRARIES = ".gradle/libraries";

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8707")
    @Test
    @DisplayName("the key of the downloaded libraries is what declares the dependencies and not the run, and a run whose key the cache holds neither collects nor saves them again")
    void theLibrariesAreKeptUnderTheDependencies() {
        List<Map<?, ?>> build = steps(REPOSITORY_CHECKS, "build");
        Map<?, ?> restore = (Map<?, ?>) build.get(positionOfTheRestoring(build)).get("with");

        assertThat(String.valueOf(restore.get("key"))).startsWith("deps-${{ hashFiles(")
                .contains("'gradle/libs.versions.toml'", "'gradle/verification-metadata.xml'",
                        "'gradle/wrapper/gradle-wrapper.properties'", "'**/*.gradle.kts'", "'build-logic/src/main/java/**'",
                        "'**/package-lock.json'")
                .doesNotContain("run_id", "github.sha", "'gradle.properties'");
        assertThat(build).filteredOn(step -> text(step, "run").contains("--dry-run")
                        || text(step, "uses").startsWith("actions/cache/save@")
                        && LIBRARIES.equals(((Map<?, ?>) step.get("with")).get("path")))
                .hasSize(2).allSatisfy(step -> assertThat(step.get("if")).isEqualTo("steps.libraries.outputs.cache-hit != 'true'"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8708")
    @Test
    @DisplayName("a run of a branch without an entry of its dependencies starts from the newest entry of others that it may read, and main takes its very key or nothing, so its entry holds only what it needs")
    void aChangeOfTheDependenciesDownloadsTheChangeAlone() {
        List<Map<?, ?>> build = steps(REPOSITORY_CHECKS, "build");
        Map<?, ?> restore = build.get(positionOfTheRestoring(build));

        assertThat(restore.get("if")).as("every run takes libraries").isNull();
        assertThat(((Map<?, ?>) restore.get("with")).get("restore-keys"))
                .isEqualTo("${{ github.ref != 'refs/heads/main' && 'deps-' || '' }}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8797")
    @Test
    @DisplayName("every upload of files replaces what an earlier attempt of the run left under its name, so the jobs that failed or were cancelled can be run again")
    void aRunAgainReplacesItsUploads() {
        List<String> uploads = new ArrayList<>();
        for (String name : workflowNames()) {
            String path = ".github/workflows/" + name;
            stepsOfEveryJob(path).forEach((job, steps) -> steps.stream()
                    .filter(step -> text(step, "uses").startsWith("actions/upload-artifact@")).forEach(step -> {
                        uploads.add(path + ":" + job);
                        assertThat(((Map<?, ?>) step.get("with")).get("overwrite")).as("%s %s", path, job).isEqualTo(Boolean.TRUE);
                    }));
        }
        assertThat(uploads).hasSizeGreaterThan(5);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8709")
    @Test
    @DisplayName("every job that installs npm packages keeps what npm downloads in the entry of the libraries, reads it without asking again, and takes that entry before it installs; when a lock file changes, the build job asks for the lists of versions again and keeps the packages")
    void theNpmPackagesGoWithTheLibraries() {
        List<String> jobs = new ArrayList<>();
        for (String name : List.of("repository-checks.yml", "release-candidate-verification.yml")) {
            String path = ".github/workflows/" + name;
            stepsOfEveryJob(path).forEach((job, steps) -> {
                if (!(job(path, job).get("env") instanceof Map<?, ?> env && env.containsKey("npm_config_cache"))) {
                    return;
                }
                jobs.add(name + ":" + job);
                assertThat(env.get("npm_config_cache")).as(job).isEqualTo("${{ github.workspace }}/" + LIBRARIES + "/npm");
                assertThat(env.get("npm_config_prefer_offline")).as(job).isEqualTo("true");
                int taken = only(steps, "name", "Take the libraries of ");
                assertThat(((Map<?, ?>) steps.get(taken).get("with")).get("path")).as(job).isEqualTo(LIBRARIES);
                assertThat(IntStream.range(0, steps.size()).filter(i -> text(steps.get(i), "run").contains("test_frameworks.js")
                        || text(steps.get(i), "run").contains("npm ci") || text(steps.get(i), "run").contains("./gradlew")
                        || text(steps.get(i), "run").contains("gradlew.bat")))
                        .as("the steps of %s that may install packages", job).allMatch(i -> i > taken);
            });
        }
        assertThat(jobs).containsExactlyInAnyOrder("repository-checks.yml:build", "repository-checks.yml:ledger-tools",
                "repository-checks.yml:ubuntu-group",
                "repository-checks.yml:windows-group", "repository-checks.yml:sonar",
                "release-candidate-verification.yml:sonar");

        List<Map<?, ?>> build = steps(REPOSITORY_CHECKS, "build");
        Map<?, ?> fill = build.get(only(build, "run", "npm ci"));
        assertThat(text(fill, "run")).contains("adapters/frameworks/*/package-lock.json", "npm ci --os=win32 --cpu=x64",
                "cd ledger-admin-web/frontend && npm ci --os=win32").doesNotContain("rm -rf");
        assertThat((Map<?, ?>) fill.get("env")).extracting("npm_config_prefer_offline", "npm_config_prefer_online")
                .containsExactly("false", "true");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8710")
    @Test
    @DisplayName("the license check starts after the build job and takes the libraries that it packed, on main too")
    void theLicenseCheckTakesTheLibrariesOfTheBuildJob() {
        assertThat(job(REPOSITORY_CHECKS, "licenses").get("needs")).isEqualTo("build");
        List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, "licenses");
        Map<?, ?> taken = handedOver(steps, "actions/cache/restore@", NEEDED_KEY, 0);
        assertThat(taken.get("fail-on-cache-miss")).isEqualTo(true);
        assertThat(steps.get(positionOfTheRestoring(steps)).get("if")).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8711")
    @Test
    @DisplayName("the build job and each group keep the configured build under a key of their own with the key of the dependencies, only when the secret encrypts it, and give that secret to the steps that run Gradle")
    void theConfiguredBuildIsKeptByJob() {
        for (String job : List.of("build", "ubuntu-group", "windows-group")) {
            assertThat(((Map<?, ?>) job(REPOSITORY_CHECKS, job).get("env")).get("CONFIGURATION_CACHE_KEPT")).as(job)
                    .isEqualTo("${{ secrets.GRADLE_ENCRYPTION_KEY != '' }}");
            List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, job);
            int restored = only(steps, "name", "Take the configuration cache of this job");
            int saved = only(steps, "name", "Keep the configuration cache of this job");
            Map<?, ?> with = (Map<?, ?>) steps.get(restored).get("with");
            assertThat(with.get("path")).as(job).isEqualTo(CONFIGURED_BUILD);
            assertThat(String.valueOf(with.get("key"))).as(job)
                    .startsWith("cc2-${{ runner.os }}-${{ github.job }}-${{ matrix.group }}-")
                    .contains("build".equals(job) ? BUILD_KEY : NEEDED_KEY);
            assertThat(steps.get(restored).get("if")).as(job).isEqualTo("env.CONFIGURATION_CACHE_KEPT == 'true'");
            assertThat(steps.get(saved).get("if")).as(job)
                    .isEqualTo("env.CONFIGURATION_CACHE_KEPT == 'true' && steps.configuration.outputs.cache-hit != 'true'");
            assertThat(((Map<?, ?>) steps.get(saved).get("with")).get("key")).as(job)
                    .isEqualTo("${{ steps.configuration.outputs.cache-primary-key }}");
            assertThat(IntStream.range(0, steps.size()).filter(i -> text(steps.get(i), "run").contains("./gradlew")
                    || text(steps.get(i), "run").contains("gradlew.bat")).boxed().toList()).as(job).isNotEmpty()
                    .allSatisfy(i -> {
                        assertThat(i).isGreaterThan(restored).isLessThan(saved);
                        assertThat(((Map<?, ?>) steps.get(i).get("env")).get("GRADLE_ENCRYPTION_KEY"))
                                .isEqualTo("${{ secrets.GRADLE_ENCRYPTION_KEY }}");
                    });
        }
    }

    /** The tests of the installed services are shared between two runners of Windows, and a third one runs the other system tests. */
    private static void everyTestOfTheInstalledServicesRuns() {
        Map<?, ?> matrix = (Map<?, ?>) ((Map<?, ?>) job(REPOSITORY_CHECKS, "windows-group").get("strategy")).get("matrix");
        assertThat(((List<?>) matrix.get("include")).stream().map(group -> ((Map<?, ?>) group).get("service-accounts"))
                .filter(Objects::nonNull).map(String::valueOf)).containsExactlyInAnyOrder("none", "1/2", "2/2");
        String tests = Repository.read("ledger-system-test/src/systemTest/java/org/veridger/system/ServiceAccountSystemTest.java");
        List<String> methods = Pattern.compile("@Test\\b[\\s\\S]*?\\bvoid (\\w+)\\(").matcher(tests).results()
                .map(found -> found.group(1)).toList();
        String build = Repository.read("ledger-system-test/build.gradle.kts");
        assertThat(methods).isNotEmpty().allSatisfy(method -> assertThat(build).containsOnlyOnce("\"" + method + "\""));
    }

    /** The position of the first step that takes files out of the cache. */
    private static int positionOfTheRestoring(List<Map<?, ?>> steps) {
        return IntStream.range(0, steps.size()).filter(i -> text(steps.get(i), "uses").startsWith("actions/cache/restore@")).findFirst().orElseThrow();
    }

    /** The inputs of the only step after the position {@code after} that hands over the files of this name or key with this action. */
    private static Map<?, ?> handedOver(List<Map<?, ?>> steps, String action, String name, int after) {
        List<Map<?, ?>> found = new ArrayList<>();
        for (Map<?, ?> step : steps.subList(after + 1, steps.size())) {
            if (text(step, "uses").startsWith(action) && step.get("with") instanceof Map<?, ?> with
                    && (name.equals(with.get("name")) || name.equals(with.get("key")))) {
                found.add(with);
            }
        }
        assertThat(found).as("the steps of %s with %s", action, name).hasSize(1);
        return found.getFirst();
    }

    /** The position of the only step whose text under this key holds the part. */
    private static int only(List<Map<?, ?>> steps, String key, String part) {
        List<Integer> found = IntStream.range(0, steps.size()).filter(i -> text(steps.get(i), key).contains(part)).boxed()
                .toList();
        assertThat(found).as("the steps with %s", part).hasSize(1);
        return found.getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6064")
    @Test
    @DisplayName("Repository checks run for review-ready pull requests and reuse in release verification")
    void repositoryChecksRunForReviewReadyPullRequests() {
        List<String> lines = Repository.read(REPOSITORY_CHECKS).lines().toList();
        int triggers = lines.indexOf("on:");
        assertThat(triggers).isNotNegative();
        List<String> events = lines.subList(triggers + 1, lines.size()).stream().takeWhile(line -> !line.isBlank()).toList();

        assertThat(events).containsSubsequence("  pull_request:",
                "    types: [opened, synchronize, reopened, ready_for_review]",
                "  workflow_dispatch:", "  workflow_call:").doesNotContain("  push:");
        assertThat(Repository.read(".github/workflows/release-candidate-verification.yml"))
                .contains("uses: ./.github/workflows/repository-checks.yml", "coverage-artifacts: true");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6065")
    @Test
    @DisplayName("repository checks keep older runs on main and release branches and group runs by ref")
    void runsOfMainAndReleaseBranchesAreNotCancelled() {
        List<String> lines = Repository.read(REPOSITORY_CHECKS).lines().toList();
        int concurrency = lines.indexOf("concurrency:");
        assertThat(concurrency).as("the workflow has a concurrency group").isNotNegative();
        List<String> block = lines.subList(concurrency + 1, lines.size()).stream().takeWhile(line -> !line.isBlank()).toList();

        assertThat(block).anySatisfy(line -> assertThat(line.strip()).startsWith("group:").contains("github.ref"));
        String cancel = block.stream().map(String::strip).filter(line -> line.startsWith("cancel-in-progress:")).findFirst()
                .orElseThrow();
        assertThat(cancel).as("a constant true cancels the runs of every ref").isNotEqualTo("cancel-in-progress: true");
        assertThat(cancel).contains("${{").contains("github.ref != 'refs/heads/main'")
                .contains("!startsWith(github.ref, 'refs/heads/release/')");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6066")
    @Test
    @DisplayName("Workflow checkouts disable credential persistence and PostgreSQL service image is digest-pinned")
    void checkoutsDisableCredentialsAndPostgresIsDigestPinned() {
        for (String name : workflowNames()) {
            String workflow = Repository.read(".github/workflows/" + name);
            long checkouts = workflow.lines().filter(line -> line.contains("uses: actions/checkout@")).count();
            long disabled = workflow.lines().filter(line -> "persist-credentials: false".equals(line.strip())).count();
            assertThat(disabled).as("persist-credentials: false in %s", name).isEqualTo(checkouts);
        }
        assertThat(Repository.read(REPOSITORY_CHECKS))
                .containsPattern("image: postgres:18@sha256:[0-9a-f]{64}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6067")
    @Test
    @DisplayName("the Windows job checks the pinned SHA-256 of the PostgreSQL archive in every run, outside any condition, and runs only executables extracted from the checked archive after the check")
    void windowsPostgresInstallerIsSha256Verified() {
        String workflow = Repository.read(REPOSITORY_CHECKS);
        assertThat(workflow)
                .doesNotContain("choco install")
                .contains("postgresql-18.7-2-windows-x64-binaries.zip")
                .contains("74f3740a2e7844118857f297c2067d226f8f2b0652de96022ce54bb27cd60a79");

        List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, "windows-group");
        List<Integer> running = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            if (POSTGRES_EXECUTABLE.matcher(text(steps.get(i), "run")).find()) {
                running.add(i);
            }
        }
        assertThat(running).as("the steps that run PostgreSQL executables").hasSize(1);
        List<String> script = text(steps.get(running.getFirst()), "run").lines().toList();
        List<List<String>> blocks = openBlocks(script);

        int hash = lineOf(script, "$actualSha256 = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant()");
        int compare = lineOf(script, "if ($actualSha256 -ne $expectedSha256) {");
        int remove = lineOf(script, "if (Test-Path -LiteralPath $pgRoot) { Remove-Item -LiteralPath $pgRoot -Recurse -Force }");
        int extract = lineOf(script, "[System.IO.Compression.ZipFile]::ExtractToDirectory($archive, $pgRoot)");
        int firstRun = IntStream.range(0, script.size()).filter(i -> POSTGRES_EXECUTABLE.matcher(script.get(i)).find())
                .findFirst().orElseThrow();
        assertThat(script.get(compare + 1).strip()).startsWith("throw ");
        assertThat(List.of(lineOf(script, "$expectedSha256 = '74f3740a2e7844118857f297c2067d226f8f2b0652de96022ce54bb27cd60a79'"),
                hash, compare, remove, extract, firstRun)).as("pin, hash, comparison, removal, extraction, first run").isSorted()
                .doesNotHaveDuplicates();
        for (int line = hash; line <= extract; line++) {
            assertThat(blocks.get(line)).as("blocks around line %s of the step: one try body holds the hash, the comparison, "
                    + "the removal and the extraction, and only try blocks run unconditionally", script.get(line).strip())
                    .isNotEmpty().endsWith("try {");
        }
        for (int line : List.of(hash, compare, remove, extract)) {
            assertThat(blocks.get(line)).as("blocks around line %s of the step: only try blocks run unconditionally",
                    script.get(line).strip()).allSatisfy(opener -> assertThat(opener).isEqualTo("try {"));
        }
        assertMismatchStopsTheStep(script);
        assertThat(lineOf(script, "$pgBin = Join-Path $pgRoot 'pgsql\\bin'")).isLessThan(firstRun);
        assertThat(script.stream().filter(line -> line.strip().startsWith("$pgRoot =") || line.strip().startsWith("$pgBin =")))
                .as("the folders are set once").hasSize(2);
        for (int i = firstRun; i < script.size(); i++) {
            var call = POSTGRES_EXECUTABLE.matcher(script.get(i));
            while (call.find()) {
                assertThat(script.get(i)).as("PostgreSQL is run from the extracted folder").contains("$pgBin\\" + call.group());
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8712")
    @Test
    @DisplayName("the PostgreSQL of the Windows groups listens below the ports that Windows hands out by itself, and the server, its tools and the tests take that one port")
    void theWindowsPostgresHasAPortThatWindowsDoesNotReserve() {
        Map<?, ?> group = job(REPOSITORY_CHECKS, "windows-group");
        String port = String.valueOf(((Map<?, ?>) group.get("env")).get("PGPORT"));
        assertThat(Integer.parseInt(port)).isLessThan(49152);
        String runs = steps(REPOSITORY_CHECKS, "windows-group").stream().map(step -> text(step, "run"))
                .reduce("", String::concat);
        assertThat(runs).contains("\"port = $env:PGPORT\"",
                "\"-Pledger.test.jdbc-url=jdbc:postgresql://127.0.0.1:$env:PGPORT/ledger_test\"")
                .doesNotContain("55432", " -p ", port);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6068")
    @Test
    @DisplayName("the structural check of the Windows PostgreSQL step fails on a conditional hash check or a step that checks after it runs initdb")
    void theStructuralCheckFindsAConditionalOrLateHashCheck() {
        List<String> conditional = List.of(
                "$archive = 'a.zip'",
                "if (-not (Test-Path (Join-Path $pgBin 'initdb.exe'))) {",
                "  try {",
                "    $actualSha256 = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant()",
                "    if ($actualSha256 -ne $expectedSha256) {",
                "      throw \"mismatch {}\"",
                "    }",
                "  } finally {",
                "    Remove-Item -LiteralPath $archive -Force -ErrorAction SilentlyContinue # '{'",
                "  }",
                "}",
                "& \"$pgBin\\initdb.exe\" -D $pgData");
        List<List<String>> blocks = openBlocks(conditional);

        assertThat(blocks.get(3)).containsExactly("try {", "if (-not (Test-Path (Join-Path $pgBin 'initdb.exe'))) {");
        assertThat(blocks.get(4)).isEqualTo(blocks.get(3));
        assertThat(blocks.get(8)).containsExactly("} finally {", "if (-not (Test-Path (Join-Path $pgBin 'initdb.exe'))) {");
        assertThat(blocks.get(11)).isEmpty();
        assertThat(openBlocks(List.of("try {", "  $x = 1", "}", "$y = 2"))).containsExactly(List.of(), List.of("try {"),
                List.of("try {"), List.of());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6069")
    @Test
    @DisplayName("the structural checks of the Windows PostgreSQL step find a step that handles the throw of a mismatch (catch, trap, a preference other than Stop) or that extracts outside the try body of the comparison")
    void theStructuralCheckFindsAHandledMismatch() {
        List<String> caught = List.of(
                "$ErrorActionPreference = 'Stop'",
                "try {",
                "  $actualSha256 = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant()",
                "  if ($actualSha256 -ne $expectedSha256) { throw \"mismatch\" }",
                "} catch {",
                "  Write-Warning \"archive check: $($_.Exception.Message)\"",
                "}",
                "[System.IO.Compression.ZipFile]::ExtractToDirectory($archive, $pgRoot)");
        assertThat(mismatchHandlers(caught)).containsExactly("} catch {");
        assertThat(openBlocks(caught).get(7)).as("the extraction is in no block").isEmpty();
        assertThat(mismatchHandlers(List.of("$ErrorActionPreference = 'Stop'", "trap { continue }", "  Catch [Exception] {}")))
                .containsExactly("trap { continue }", "Catch [Exception] {}");
        assertThat(mismatchHandlers(List.of("$ErrorActionPreference = 'SilentlyContinue'"))).hasSize(1);
        assertThat(mismatchHandlers(List.of("$x = 1", "$ErrorActionPreference = 'Stop'", "$ErrorActionPreference='Continue'")))
                .containsExactly("$ErrorActionPreference = 'Stop'", "$ErrorActionPreference='Continue'");
        assertThat(mismatchHandlers(List.of("$ErrorActionPreference = 'Stop'",
                "Write-Host \"no catch or trap in a string\" # nor a catch in a comment", "$catchAll = 1", "-trap")))
                .as("words in strings, comments and names").isEmpty();
    }

    private static final Pattern NATIVE_CALL = Pattern.compile("^(?:& \"\\$pgBin\\\\([\\w-]+)\\.exe\"|([\\w-]+)\\.exe) ");
    private static final Pattern EXIT_CHECK = Pattern.compile("^if \\(\\$LASTEXITCODE -ne 0\\) \\{ throw \"([^\"]+)\" }$");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6070")
    @Test
    @DisplayName("in the Windows PostgreSQL step every executable that is called is followed at once by a check of its exit code that throws and names the command, and pg_ctl, which is started as a process, is checked by its exit code")
    void everyExecutableOfThePostgresStepIsCheckedAtOnce() {
        List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, "windows-group");
        List<String> script = steps.stream().map(step -> text(step, "run"))
                .filter(run -> POSTGRES_EXECUTABLE.matcher(run).find()).findFirst().orElseThrow().lines().map(String::strip)
                .toList();
        List<String> called = new ArrayList<>();
        for (int i = 0; i < script.size(); i++) {
            String line = script.get(i);
            var call = NATIVE_CALL.matcher(line);
            if (POSTGRES_EXECUTABLE.matcher(line).find() && !call.find()) {
                assertThat(line).as("a PostgreSQL executable that is not called with &").startsWith(
                        "$pgCtlProc = Start-Process -FilePath \"$pgBin\\pg_ctl.exe\"");
                continue;
            }
            if (!call.reset().find()) {
                continue;
            }
            String executable = call.group(1) != null ? call.group(1) : call.group(2);
            called.add(executable);
            assertThat(i + 1).as("a line after the call of %s", executable).isLessThan(script.size());
            var check = EXIT_CHECK.matcher(script.get(i + 1));
            assertThat(check.find()).as("the line after the call %s checks its exit code and throws", line).isTrue();
            assertThat(check.group(1)).as("the failure of %s names it and its exit code", line).contains(executable)
                    .contains("$LASTEXITCODE");
        }
        assertThat(called).as("the executables called in the step, in order").containsExactly("curl", "initdb",
                "pg_isready", "psql", "psql", "psql", "psql", "psql", "psql", "psql");
        assertThat(script).as("pg_ctl fails the step by its exit code").contains(
                "if ($pgCtlProc.ExitCode -ne 0) {", "throw \"pg_ctl start failed with exit code $($pgCtlProc.ExitCode)\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8788")
    @Test
    @DisplayName("the system group of Windows takes WinSW from an earlier run or from its release, checks it against the digests of the installer, names it to the tests and calls the runner disposable, and the archive of PostgreSQL is downloaded only when no earlier run left it")
    void theToolsOfTheWindowsGroupsAreKeptBetweenRuns() {
        List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, "windows-group");
        int kept = only(steps, "name", "Keep WinSW of an earlier run");
        int got = only(steps, "run", "bash .github/scripts/fetch-winsw.sh \"$RUNNER_TEMP/winsw.exe\" deploy/install.cmd");
        int checks = only(steps, "run", "--no-daemon");

        assertThat(kept).isLessThan(got);
        assertThat(got).isLessThan(checks);
        assertThat((Map<?, ?>) steps.get(kept).get("with")).extracting("path", "key")
                .containsExactly("${{ runner.temp }}\\winsw.exe", "winsw-${{ hashFiles('deploy/install.cmd') }}");
        assertThat(List.of(steps.get(kept).get("if"), steps.get(got).get("if"))).containsOnly("startsWith(matrix.group, 'system')");
        everyTestOfTheInstalledServicesRuns();
        assertThat(((Map<?, ?>) steps.get(checks).get("env")).get("VERIDGER_WINSW")).isEqualTo("${{ runner.temp }}\\winsw.exe");
        // without it the tests of the installed services are skipped, and the group still passes
        assertThat(((Map<?, ?>) steps.get(checks).get("env")).get("VERIDGER_DISPOSABLE_HOST")).isEqualTo("true");

        int archive = only(steps, "name", "Keep the PostgreSQL archive of an earlier run");
        assertThat(archive).isLessThan(only(steps, "run", "initdb.exe"));
        assertThat(String.valueOf(((Map<?, ?>) steps.get(archive).get("with")).get("path")))
                .isEqualTo("${{ runner.temp }}\\postgresql-18.7-2-windows-x64-binaries.zip");
        assertThat(text(steps.get(only(steps, "run", "initdb.exe")), "run").lines().map(String::strip))
                .containsSubsequence("if (-not (Test-Path -LiteralPath $archive)) {",
                        "curl.exe -fsSL --proto '=https' --tlsv1.2 -o $archive 'https://get.enterprisedb.com/postgresql/postgresql-18.7-2-windows-x64-binaries.zip'");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8330")
    @Test
    @DisplayName("the core group on Windows tests the build logic and checks its test cases, which no check of a module reaches")
    void theWindowsChecksTestTheBuildLogic() {
        String script = steps(REPOSITORY_CHECKS, "windows-group").stream().map(step -> text(step, "run"))
                .filter(run -> run.contains("--no-daemon")).findFirst().orElseThrow();

        assertThat(script.lines().map(String::strip))
                .contains("if ($env:GROUP -eq 'core') "
                        + "{ $tasks += 'spotlessCheck', ':build-logic:check', 'verifyBuildLogicTestCases' }");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6072")
    @Test
    @DisplayName("release verification checks the processed analysis against the quality criteria right after the SonarQube step, with no condition, through env inputs")
    void releaseVerificationChecksTheQualityCriteriaAfterTheAnalysis() {
        String rc = ".github/workflows/release-candidate-verification.yml";
        List<Map<?, ?>> steps = steps(rc, "sonar");
        int analysis = IntStream.range(0, steps.size()).filter(i -> "analysis".equals(steps.get(i).get("id"))).findFirst()
                .orElseThrow();
        assertThat(text(steps.get(analysis), "run")).contains("-Dsonar.qualitygate.wait=true",
                "echo \"task_id=$task_id\" >> \"$GITHUB_OUTPUT\"");
        assertThat(steps).as("the analysis is followed by the check").hasSizeGreaterThan(analysis + 1);
        Map<?, ?> check = steps.get(analysis + 1);

        assertThat(check.keySet().stream().map(String::valueOf).toList()).as("no condition and no tolerance of failure")
                .containsExactlyInAnyOrder("name", "env", "run");
        assertThat(text(check, "run")).contains("python3 -B .github/scripts/sonar_quality_criteria.py",
                "--project \"$SONAR_PROJECT_KEY\"", "--task-id \"$SONAR_CE_TASK_ID\"", "--revision \"$GITHUB_SHA\"")
                .doesNotContain("${{", "||", "continue-on-error");
        Map<String, String> env = new TreeMap<>();
        if (check.get("env") instanceof Map<?, ?> map) {
            map.forEach((key, value) -> env.put(String.valueOf(key), String.valueOf(value)));
        }
        assertThat(env).containsExactlyInAnyOrderEntriesOf(Map.of(
                "SONAR_CE_TASK_ID", "${{ steps.analysis.outputs.task_id }}",
                "SONAR_HOST_URL", "${{ secrets.SONAR_HOST_URL }}",
                "SONAR_TOKEN", "${{ secrets.SONAR_RELEASE_TOKEN }}",
                "SONAR_READ_TOKEN", "${{ secrets.SONAR_RELEASE_BADGE_READ_TOKEN }}"));
        assertThat(job(rc, "sonar").containsKey("continue-on-error")).isFalse();
        assertThat(Repository.read(rc)).contains(",.github/scripts/sonar_quality_criteria.py \\");
        assertThat(Repository.read("AGENTS.md")).contains(
                """
                          .\\gradlew.bat --no-daemon sonar '-Dsonar.qualitygate.wait=true'
                          python -B .github/scripts/sonar_quality_criteria.py --project veridger \
                        --report-task build/sonar/report-task.txt --revision (git rev-parse HEAD)
                        """);
    }

    private static final Pattern PIP = Pattern.compile("(?m)(?:^|[\\s\"&|;(])pip3?(?:\\.exe)?\\s+\\S");
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7998")
    @Test
    @DisplayName("every job that installs with pip installs a file of requirements with digests and keeps what pip downloads for the next run under that file, and no file of requirements goes around the index")
    void everyJobWithPipKeepsWhatItDownloads() {
        Pattern install = Pattern.compile("pip --disable-pip-version-check install --require-hashes -r (\\S+)");
        List<String> withPip = new ArrayList<>();
        for (String name : workflowNames()) {
            String path = ".github/workflows/" + name;
            stepsOfEveryJob(path).forEach((job, steps) -> {
                String place = name + ":" + job;
                List<Integer> users = IntStream.range(0, steps.size()).filter(i -> PIP.matcher(text(steps.get(i), "run")).find()).boxed()
                        .toList();
                if (users.isEmpty() || "release-publish.yml:build".equals(place)) {
                    return;
                }
                withPip.add(place);
                int python = only(steps, "uses", "actions/setup-python@");
                assertThat(python).as(place).isLessThan(users.getFirst());
                Matcher requirements = install.matcher(text(steps.get(users.getFirst()), "run"));
                assertThat(requirements.find()).as(place).isTrue();
                assertThat((Map<?, ?>) steps.get(python).get("with")).as(place).extracting("cache", "cache-dependency-path")
                        .containsExactly("pip", requirements.group(1));
            });
        }
        assertThat(withPip).containsExactlyInAnyOrder("release-candidate-verification.yml:sonar", "repository-checks.yml:sonar",
                "repository-checks.yml:ubuntu-group", "repository-checks.yml:windows-group");
        assertThat(Repository.files(".github/scripts", "-requirements.txt")).hasSize(2).allSatisfy(file -> assertThat(
                Repository.read(".github/scripts/" + file.getFileName())).contains("--hash=sha256:").doesNotContain("://", "index-url"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8299")
    @Test
    @DisplayName("the checks of both runners run the JavaScript reporters in real runs of Jest and Vitest, whose packages are at the locked versions")
    void theReportersRunInRealFrameworks() {
        for (String runner : List.of("ubuntu-group", "windows-group")) {
            List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, runner);
            int run = only(steps, "run", "adapters/frameworks/test_frameworks.js");
            assertThat(text(steps.get(run), "run")).contains("node --test ",
                    "--test-reporter=./adapters/js/veridger-node-reporter.js");
            assertThat(only(steps, "name", "Take the libraries of ")).as("%s: the packages of the build job are there", runner)
                    .isLessThan(run);
            assertThat(steps.get(run).get("if")).isEqualTo("${{ !cancelled() && matrix.group == 'core' }}");
            assertThat(run).as("%s: after the tests of Gradle", runner).isGreaterThan(only(steps, "run", "--no-daemon"));
        }
        List<String> locks = Repository.read("adapters/frameworks/test_frameworks.js").lines()
                .filter(line -> line.contains("'ci', '--ignore-scripts'")).toList();
        assertThat(locks).as("npm ci installs what the lock file names, and runs no script of a package").hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7999")
    @Test
    @DisplayName("a call of pip is found as a module, as a program and in a virtual environment, and the word in another name is none")
    void theCallsOfPipAreFound() {
        assertThat(List.of("python -m pip install x", "\"$python\" -m pip --version", "a && pip3 install x", "pip.exe download x"))
                .allMatch(run -> PIP.matcher(run).find());
        assertThat(List.of("bash configure-pip-x.sh", "pipx-like run", "echo recipe", "./gradlew pipeline x")).noneMatch(run -> PIP.matcher(run).find());
    }

    /**
     * What a workflow that calls the checks grants them: the ledger job needs the OIDC token of the run, the jobs that stop a
     * failed run cancel it, and no job writes to the repository.
     */
    private static final Map<String, String> CALLED_CHECKS = Map.of("contents", "read", "id-token", "write");

    /** Whether a run saves the Gradle dependency cache: read-only except on main. */
    static final String CACHE_READ_ONLY = "${{ github.ref != 'refs/heads/main' }}";

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6073")
    @Test
    @DisplayName("FUP-04 every Gradle set-up of every workflow saves the dependency cache only on main; pull requests and other branch runs only read it, and no workflow runs on pull_request_target")
    void fup04_onlyTrustedPushesSaveTheGradleCache() {
        List<String> gradleSetUps = new ArrayList<>();
        for (String name : workflowNames()) {
            String path = ".github/workflows/" + name;
            assertThat(triggers(path)).as("triggers of %s", name).doesNotContainKey("pull_request_target");
            for (Map.Entry<String, List<Map<?, ?>>> job : stepsOfEveryJob(path).entrySet()) {
                for (Map<?, ?> step : job.getValue()) {
                    if (text(step, "uses").startsWith("gradle/actions/setup-gradle@")) {
                        gradleSetUps.add(name + ":" + job.getKey());
                        Map<?, ?> with = step.get("with") instanceof Map<?, ?> map ? map : Map.of();
                        assertThat(with.get("cache-read-only")).as("cache-read-only of %s in %s", job.getKey(), name)
                                .isEqualTo(CACHE_READ_ONLY);
                        assertThat(with.get("gradle-home-cache-excludes"))
                                .as("the libraries have an entry of their own and stay out of the one of %s in %s", job.getKey(), name)
                                .isEqualTo("caches/modules-2");
                        assertThat(with.keySet().stream().map(String::valueOf).toList())
                                .as("cache inputs of %s in %s", job.getKey(), name)
                                .doesNotContain("cache-write-only", "cache-disabled", "cache-overwrite-existing",
                                        "cache-encryption-key");
                    }
                }
            }
        }
        assertThat(gradleSetUps).containsExactlyInAnyOrder("release-candidate-verification.yml:sonar",
                "repository-checks.yml:build", "repository-checks.yml:ledger-tools", "repository-checks.yml:licenses",
                "repository-checks.yml:sonar",
                "repository-checks.yml:ubuntu-group", "repository-checks.yml:windows-group");
        assertThat(triggers(".github/workflows/release-candidate-verification.yml")).containsOnlyKeys("workflow_dispatch");
        assertThat(job(REPOSITORY_CHECKS, "sonar").get("if")).isEqualTo(
                "(github.event_name == 'workflow_dispatch' && !inputs.coverage-artifacts && github.ref != 'refs/heads/main')"
                        + " || (github.event_name == 'pull_request' && !github.event.pull_request.draft"
                        + " && github.event.pull_request.head.repo.full_name == github.repository"
                        + " && github.base_ref == 'main' && (startsWith(github.head_ref, 'release/') || startsWith(github.head_ref, 'hotfix/')))");
        assertThat(((Map<?, ?>) job(REPOSITORY_CHECKS, "sonar").get("env")).get("SONAR_PROJECT_KEY"))
                .isEqualTo("${{ github.event_name == 'pull_request' && 'veridger-release' || 'veridger' }}");
        assertThat(job(REPOSITORY_CHECKS, "sonar").get("permissions")).isNull();
        List<Map<?, ?>> prSonarSteps = steps(REPOSITORY_CHECKS, "sonar");
        int prAnalysis = IntStream.range(0, prSonarSteps.size())
                .filter(i -> "analysis".equals(prSonarSteps.get(i).get("id"))).findFirst().orElseThrow();
        Map<?, ?> prCriteria = prSonarSteps.get(prAnalysis + 1);
        assertThat(text(prCriteria, "run")).contains("python3 -B .github/scripts/sonar_quality_criteria.py",
                "--project \"$SONAR_PROJECT_KEY\"", "--task-id \"$SONAR_CE_TASK_ID\"", "--revision \"$RELEASE_SHA\"")
                .doesNotContain("${{", "||", "continue-on-error");
        assertThat(((Map<?, ?>) prCriteria.get("env")).get("RELEASE_SHA"))
                .isEqualTo("${{ github.event.pull_request.head.sha || github.sha }}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6074")
    @Test
    @DisplayName("FUP-05 a push to main, and nothing else, runs the repository checks on main with no write access to the repository, so the dependency cache of the default branch, which every branch and pull request restores, follows each merged release")
    void fup05_aPushToMainRefreshesTheCacheOfTheDefaultBranch() {
        String main = ".github/workflows/main-checks.yml";
        Map<String, Object> triggers = triggers(main);
        assertThat(triggers).containsOnlyKeys("push");
        assertThat(triggers.get("push")).isEqualTo(Map.of("branches", List.of("main")));
        Map<?, ?> root = workflow(main);
        assertThat(root.get("permissions")).isEqualTo(Map.of("contents", "read"));
        Map<?, ?> checks = job(main, "checks");
        assertThat(checks.get("uses")).isEqualTo("./.github/workflows/repository-checks.yml");
        assertThat(checks.get("if")).isEqualTo("github.ref == 'refs/heads/main'");
        assertThat(checks.get("secrets")).isEqualTo("inherit");
        assertThat(checks.keySet().stream().map(String::valueOf).toList())
                .containsExactlyInAnyOrder("name", "if", "permissions", "uses", "secrets");
        assertThat(checks.get("permissions")).as("no more than the jobs of the checks ask for").isEqualTo(CALLED_CHECKS);
        assertThat(((Map<?, ?>) root.get("jobs")).keySet().stream().map(String::valueOf).toList()).as("the checks, and the badges of RNC-05").containsExactlyInAnyOrder("checks", "badges");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6075")
    @Test
    @DisplayName("RNC-04 release verification only reads the repository: no job may write to it and no step publishes badges, so the head of a release branch and of its pull request stays the commit that was verified")
    void rnc04_releaseVerificationNeverChangesTheVerifiedHead() {
        String rc = ".github/workflows/release-candidate-verification.yml";
        assertThat(workflow(rc).get("permissions")).isEqualTo(Map.of("contents", "read"));
        Map<?, ?> jobs = (Map<?, ?>) workflow(rc).get("jobs");
        assertThat(jobs.keySet().stream().map(String::valueOf).toList()).containsExactlyInAnyOrder("checks", "sonar");
        assertThat(((Map<?, ?>) jobs.get("checks")).get("permissions")).isEqualTo(CALLED_CHECKS);
        assertThat(((Map<?, ?>) jobs.get("sonar")).get("permissions")).isNull();
        assertThat(Repository.read(rc)).doesNotContain("sonar_badges.py publish", "contents: write", "GH_TOKEN", "github.token");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6076")
    @Test
    @DisplayName("RNC-05 after a release is merged to main, only the badges job of main-checks may write: it checks the release analysis of the merged commit against the quality criteria, then commits the badges to develop on the develop commit it read, never to main or a release branch")
    void rnc05_mainRefreshesTheBadgesOnDevelopAfterTheMerge() {
        String main = ".github/workflows/main-checks.yml";
        Map<?, ?> badges = job(main, "badges");
        assertThat(badges.get("if")).isEqualTo("github.ref == 'refs/heads/main'");
        assertThat(badges.get("permissions")).isEqualTo(Map.of("contents", "write"));
        assertThat(badges.containsKey("needs")).isFalse();
        assertThat(badges.containsKey("continue-on-error")).isFalse();
        List<Map<?, ?>> steps = steps(main, "badges");
        List<String> checkouts = new ArrayList<>();
        int release = -1;
        int criteria = -1;
        int publish = -1;
        for (int i = 0; i < steps.size(); i++) {
            Map<?, ?> step = steps.get(i);
            String run = text(step, "run");
            assertThat(run).as("run of step %s", i).doesNotContain("${{");
            assertThat(step.containsKey("continue-on-error")).isFalse();
            if (text(step, "uses").startsWith("actions/checkout@")) {
                Map<?, ?> with = (Map<?, ?>) step.get("with");
                checkouts.add(with.get("ref") + "|" + with.get("path") + "|" + with.get("fetch-depth"));
            }
            if ("release".equals(step.get("id"))) {
                release = i;
                assertThat(run).contains("git rev-parse --verify --quiet 'HEAD^2'", "sonar_badges.py release-task \"$merged\"");
            }
            if (run.contains("sonar_quality_criteria.py")) {
                criteria = i;
                assertThat(run).contains("--task-id \"$SONAR_CE_TASK_ID\"", "--revision \"$RELEASE_SHA\"");
            }
            if (run.contains("sonar_badges.py\" publish")) {
                publish = i;
                assertThat(step.get("working-directory")).isEqualTo("develop-tree");
                assertThat(run).contains("BADGE_BASE_SHA=\"$(git rev-parse HEAD)\"", "\"$GITHUB_WORKSPACE/.github/scripts/sonar_badges.py\"");
                assertThat(((Map<?, ?>) step.get("env")).get("GH_TOKEN")).isEqualTo("${{ github.token }}");
            }
        }
        assertThat(checkouts).containsExactly("null|null|2", "develop|develop-tree|null");
        assertThat(release).isNotNegative();
        assertThat(criteria).as("the criteria come before the publication").isGreaterThan(release).isLessThan(publish);
        for (int step : new int[] {criteria, publish}) {
            Map<?, ?> env = (Map<?, ?>) steps.get(step).get("env");
            assertThat(steps.get(step).get("if")).isEqualTo("steps.release.outputs.task-id != ''");
            assertThat(env.get("SONAR_CE_TASK_ID")).isEqualTo("${{ steps.release.outputs.task-id }}");
            assertThat(env.get("RELEASE_SHA")).isEqualTo("${{ steps.release.outputs.revision }}");
        }
        assertThat(Repository.read(".github/scripts/sonar_badges.py")).contains("BADGE_BRANCH = \"develop\"", "MAIN_REF = \"refs/heads/main\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8713")
    @Test
    @DisplayName("only the ledger job may ask for the OIDC token of a run: it syncs the lists of tests in a manual run alone, before the results are published, with a new token for each list")
    void theListsAreSyncedWithATokenOfTheirOwnBeforeThePublication() {
        Map<?, ?> jobs = (Map<?, ?>) workflow(REPOSITORY_CHECKS).get("jobs");
        for (Object name : jobs.keySet()) {
            assertThat(((Map<?, ?>) jobs.get(name)).get("permissions")).as("permissions of %s", name)
                    .isEqualTo("ledger".equals(name) ? Map.of("contents", "read", "id-token", "write") : null);
        }
        List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, "ledger");
        int sync = only(steps, "run", "tests-upload --ci \"$manifest\" --sync");
        int publish = only(steps, "run", "--run-key=");
        assertThat(sync).isLessThan(publish);
        assertThat(steps.get(sync).get("if")).isEqualTo("github.event_name == 'workflow_dispatch'");
        String script = text(steps.get(sync), "run");
        assertThat(script.substring(script.indexOf("for manifest in"), script.indexOf("done")))
                .as("a token is taken only once, so it is asked for inside the loop")
                .contains("ACTIONS_ID_TOKEN_REQUEST_URL", "::add-mask::$token", "VERIDGER_OIDC_TOKEN=\"$token\"", "--oidc");
        assertThat(script).doesNotContain("${{", "VERIDGER_CI_TOKEN").contains("\"$WITHOUT_SECRETS\" == \"true\"", "exit 1");
        int hidden = only(steps, "run", "sh .github/scripts/hide-address.sh");
        assertThat(hidden).as("before the first call to the server").isLessThan(sync);
        assertThat(((Map<?, ?>) steps.get(hidden).get("env")).get("HIDE_ADDRESS"))
                .isEqualTo("${{ secrets.VERIDGER_SERVER_URL }}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8714")
    @Test
    @DisplayName("the results of every group of both systems become one run of the ledger, published also after a failed group and never from main, to the milestone of the repository variable or else of the version; a run without secrets says that it published nothing")
    void oneRunOfTheChecksIsOneRunOfTheLedger() {
        Map<?, ?> ledger = job(REPOSITORY_CHECKS, "ledger");
        assertThat(ledger.get("needs")).isEqualTo(List.of("build", "ledger-tools", "ubuntu-group", "windows-group"));
        assertThat(ledger.get("if")).as("after every group, passed or failed, and never of a cancelled run")
                .isEqualTo("${{ !cancelled() && needs.ledger-tools.result == 'success' }}");
        assertThat(String.valueOf(job(REPOSITORY_CHECKS, "ledger-tools").get("if"))).contains("github.ref != 'refs/heads/main'");
        for (String group : List.of("ubuntu-group", "windows-group")) {
            Map<?, ?> uploaded = steps(REPOSITORY_CHECKS, group).stream()
                    .filter(step -> text(step, "name").startsWith("Upload the test files for the ledger")).findFirst()
                    .orElseThrow();
            assertThat(String.valueOf(((Map<?, ?>) uploaded.get("with")).get("name"))).startsWith("test-files-");
        }
        List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, "ledger");
        Map<?, ?> publish = steps.get(only(steps, "run", "--run-key="));
        int named = only(steps, "run", "bash .github/scripts/ledger-milestone.sh");
        assertThat(((Map<?, ?>) steps.get(named).get("env")).get("MILESTONE_OVERRIDE")).isEqualTo("${{ vars.VERIDGER_MILESTONE }}");
        for (Map<?, ?> sending : List.of(publish, steps.get(only(steps, "run", "--sync")))) {
            assertThat(steps.indexOf(sending)).isGreaterThan(named);
            assertThat(((Map<?, ?>) sending.get("env")).get("MILESTONE")).isEqualTo("${{ steps.milestone.outputs.name }}");
            assertThat(text(sending, "run")).contains("--milestone=\"$MILESTONE\"");
        }
        Map<?, ?> checkout = (Map<?, ?>) steps.get(only(steps, "uses", "actions/checkout@")).get("with");
        assertThat(checkout.get("fetch-depth")).as("the tags tell whether a version is released").isEqualTo(0);
        assertThat(text(publish, "run")).contains("results were NOT published to the ledger");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8715")
    @Test
    @DisplayName("a manual run analyses into the development project with its own token, one analysis of a project at a time, and a release pull request keeps the release token")
    void aManualRunAnalysesWithTheDevelopmentToken() {
        Map<?, ?> sonar = job(REPOSITORY_CHECKS, "sonar");
        assertThat(sonar.get("concurrency")).isEqualTo(Map.of("group",
                "${{ github.event_name == 'pull_request' && 'sonar-veridger-release' || 'sonar-veridger' }}",
                "cancel-in-progress", false));
        assertThat(steps(REPOSITORY_CHECKS, "sonar").stream().filter(step -> step.get("env") instanceof Map<?, ?> env
                && env.containsKey("SONAR_TOKEN")).<Object>map(step -> ((Map<?, ?>) step.get("env")).get("SONAR_TOKEN")))
                .hasSize(2).containsOnly("${{ github.event_name == 'pull_request' && secrets.SONAR_RELEASE_TOKEN"
                        + " || github.event_name != 'pull_request' && secrets.SONAR_DEVELOP_TOKEN || '' }}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8776")
    @Test
    @DisplayName("a failed group or license check stops nothing else: both matrices run every group to its end, and no job may cancel a run")
    void aFailedJobStopsNothingElse() {
        for (String group : List.of("ubuntu-group", "windows-group")) {
            assertThat(((Map<?, ?>) job(REPOSITORY_CHECKS, group).get("strategy")).get("fail-fast")).as(group).isEqualTo(false);
        }
        for (String name : workflowNames()) {
            assertThat(Repository.read(".github/workflows/" + name)).as(name).doesNotContain("gh run cancel", "actions: write");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8800")
    @Test
    @DisplayName("in a group of both systems the tests of Gradle run once the database stands, whatever an earlier step did, and the checks beside Gradle come after them and run too")
    void aFailedStepKeepsNoTestOfItsGroup() {
        for (String name : List.of("ubuntu-group", "windows-group")) {
            List<Map<?, ?>> steps = steps(REPOSITORY_CHECKS, name);
            int checks = only(steps, "run", "--no-daemon");
            int database = only(steps, "id", "database");
            assertThat(database).as(name).isLessThan(checks);
            assertThat(steps.get(checks).get("if")).as(name)
                    .isEqualTo("${{ !cancelled() && steps.database.outcome == 'success' }}");
            List<String> beside = new ArrayList<>(List.of("test_frameworks.js"));
            if ("ubuntu-group".equals(name)) {
                beside.add("commit_hygiene.py");
            }
            for (String check : beside) {
                int at = only(steps, "run", check);
                assertThat(at).as("%s: %s", name, check).isGreaterThan(checks);
                assertThat(String.valueOf(steps.get(at).get("if"))).as("%s: %s", name, check).startsWith("${{ !cancelled() && ");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8777")
    @Test
    @DisplayName("the job that may ask for the OIDC token of a run builds nothing and installs nothing: it takes the command line and the list of the Java tests from the tools job, which may not ask for it")
    void theJobWithTheTokenBuildsNothing() {
        List<Map<?, ?>> ledger = steps(REPOSITORY_CHECKS, "ledger");
        assertThat(ledger).noneSatisfy(step -> assertThat(text(step, "run") + text(step, "uses"))
                .containsPattern("gradlew|setup-gradle|setup-node|\\bnpm\\b|\\bpip\\b"));
        assertThat(ledger).filteredOn(step -> text(step, "uses").startsWith("actions/download-artifact@"))
                .anySatisfy(step -> assertThat(((Map<?, ?>) step.get("with")).get("name")).isEqualTo("ledger-tools"));
        List<Map<?, ?>> tools = steps(REPOSITORY_CHECKS, "ledger-tools");
        int made = only(tools, "run", ":ledger-cli:bootJar :ledger-test-adapter:jar veridgerTestList");
        Map<?, ?> handed = handedOver(tools, "actions/upload-artifact@", "ledger-tools", made);
        assertThat(String.valueOf(handed.get("path")).lines()).containsExactly("ledger-cli/build/libs/ledger-cli.jar",
                "ledger-test-adapter/build/libs/ledger-test-adapter.jar", "build/veridger/java-manifest.ndjson");
        assertThat(job(REPOSITORY_CHECKS, "ledger-tools").get("permissions")).isNull();
    }

    /** The names of the workflow files of the repository. */
    private static List<String> workflowNames() {
        List<String> names = Repository.files(".github/workflows", ".yml").stream().map(p -> p.getFileName().toString())
                .toList();
        assertThat(names).contains("repository-checks.yml", "release-candidate-verification.yml", "release-publish.yml",
                "main-checks.yml", "docker-publish.yml", "sdk-publish.yml");
        return names;
    }

    /** A workflow, read as YAML. */
    private static Map<?, ?> workflow(String workflow) {
        Object root = new Yaml(new SafeConstructor(new LoaderOptions())).load(Repository.read(workflow));
        if (root instanceof Map<?, ?> top) {
            return top;
        }
        throw new AssertionError(workflow + " is not a mapping");
    }

    /** The events of a workflow (YAML 1.1 reads the key {@code on} as true). */
    private static Map<String, Object> triggers(String workflow) {
        Map<?, ?> root = workflow(workflow);
        Object on = root.containsKey("on") ? root.get("on") : root.get(Boolean.TRUE);
        if (on instanceof Map<?, ?> events) {
            Map<String, Object> named = new TreeMap<>();
            events.forEach((event, settings) -> named.put(String.valueOf(event), settings));
            return named;
        }
        throw new AssertionError("no events in " + workflow);
    }

    /** The steps of every job of a workflow that has steps, by job. */
    private static Map<String, List<Map<?, ?>>> stepsOfEveryJob(String workflow) {
        Map<String, List<Map<?, ?>>> result = new TreeMap<>();
        if (workflow(workflow).get("jobs") instanceof Map<?, ?> jobs) {
            jobs.forEach((name, job) -> {
                if (job instanceof Map<?, ?> map && map.get("steps") instanceof List<?>) {
                    result.put(String.valueOf(name), steps(workflow, String.valueOf(name)));
                }
            });
        }
        return result;
    }

    private static final Pattern POSTGRES_EXECUTABLE = Pattern.compile("\\b(?:initdb|pg_ctl|pg_isready|psql)\\.exe\\b");

    /** The job of a workflow, read as YAML. */
    private static Map<?, ?> job(String workflow, String name) {
        Object root = new Yaml(new SafeConstructor(new LoaderOptions())).load(Repository.read(workflow));
        if (root instanceof Map<?, ?> top && top.get("jobs") instanceof Map<?, ?> jobs && jobs.get(name) instanceof Map<?, ?> job) {
            return job;
        }
        throw new AssertionError("no job " + name + " in " + workflow);
    }

    /** The steps of a job of a workflow, in order. */
    private static List<Map<?, ?>> steps(String workflow, String name) {
        List<Map<?, ?>> steps = new ArrayList<>();
        if (job(workflow, name).get("steps") instanceof List<?> list) {
            for (Object step : list) {
                steps.add(step instanceof Map<?, ?> map ? map : Map.of());
            }
        }
        assertThat(steps).as("steps of %s in %s", name, workflow).isNotEmpty();
        return steps;
    }

    private static String text(Map<?, ?> step, String key) {
        return step.get(key) instanceof String value ? value : "";
    }

    private static int lineOf(List<String> script, String line) {
        List<Integer> found = IntStream.range(0, script.size()).filter(i -> script.get(i).strip().equals(line)).boxed().toList();
        assertThat(found).as("the line %s", line).hasSize(1);
        return found.getFirst();
    }

    /**
     * For each line of a PowerShell script, the opening lines (stripped, innermost first) of the blocks that are open when the
     * line starts. Braces inside quoted strings and comments are not counted; every block of the script must close.
     */
    private static List<List<String>> openBlocks(List<String> script) {
        List<List<String>> result = new ArrayList<>();
        Deque<String> open = new ArrayDeque<>();
        for (String line : script) {
            result.add(List.copyOf(open));
            for (char c : code(line).toCharArray()) {
                if (c == '{') {
                    open.push(line.strip());
                } else if (c == '}') {
                    assertThat(open).as("a block closes that is not open: %s", line).isNotEmpty();
                    open.pop();
                }
            }
        }
        assertThat(open).as("blocks that never close").isEmpty();
        return result;
    }

    /** A line of PowerShell without the text of its quoted strings (the quotes stay) and without its comment. */
    private static String code(String line) {
        StringBuilder code = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == '`' && quote == '"') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                    code.append(c);
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                code.append(c);
            } else if (c == '#') {
                break;
            } else {
                code.append(c);
            }
        }
        return code.toString();
    }

    private static final Pattern HANDLER = Pattern.compile("(?i)(?<![\\w$-])(?:catch|trap)\\b");
    private static final Pattern PREFERENCE = Pattern.compile("(?i)\\$ErrorActionPreference\\s*=");

    /**
     * The lines of a step that could let the step go on after a {@code throw}: a {@code catch} or a {@code trap} (which handle
     * it), and every assignment of {@code $ErrorActionPreference} but {@code 'Stop'} on the first line (a preference such as
     * {@code SilentlyContinue} lets a script go on after a {@code throw}).
     */
    private static List<String> mismatchHandlers(List<String> script) {
        List<String> found = new ArrayList<>();
        for (int i = 0; i < script.size(); i++) {
            String code = code(script.get(i));
            boolean stopFirst = i == 0 && "$ErrorActionPreference = 'Stop'".equals(script.get(i).strip());
            if (HANDLER.matcher(code).find() || PREFERENCE.matcher(code).find() && !stopFirst) {
                found.add(script.get(i).strip());
            }
        }
        return found;
    }

    /** A mismatch of the hash stops the step: it starts with {@code $ErrorActionPreference = 'Stop'} and nothing handles a throw. */
    private static void assertMismatchStopsTheStep(List<String> script) {
        assertThat(script.getFirst().strip()).as("the first line of the step").isEqualTo("$ErrorActionPreference = 'Stop'");
        assertThat(mismatchHandlers(script)).as("lines that let the step go on after the throw of a mismatch").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6077")
    @Test
    @DisplayName("Commit message hygiene script is wired into ubuntu repository checks via env inputs and RC Python coverage")
    void commitHygieneCheckIsWiredSafely() {
        String workflow = Repository.read(REPOSITORY_CHECKS);
        long hygieneCount = workflow.lines()
                .filter(line -> line.contains("name: Check Public Commit Message Hygiene")).count();
        assertThat(hygieneCount).isEqualTo(1);
        assertThat(workflow)
                .contains(".github/scripts/commit_hygiene.py --range")
                .contains("python3 -B .github/scripts/commit_hygiene.py --branch=\"$BRANCH_NAME\"")
                .contains("BRANCH_NAME: ${{ github.head_ref || github.ref_name }}")
                .contains("EVENT_NAME: ${{ github.event_name }}")
                .contains("PR_BASE_SHA: ${{ github.event.pull_request.base.sha }}")
                .contains("PR_HEAD_SHA: ${{ github.event.pull_request.head.sha }}");
        String rcWorkflow = Repository.read(".github/workflows/release-candidate-verification.yml");
        assertThat(rcWorkflow).contains(".github/scripts/commit_hygiene.py");
    }
}
