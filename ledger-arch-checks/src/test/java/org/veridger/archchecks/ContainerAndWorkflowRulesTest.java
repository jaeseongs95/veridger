// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Rules of the container files and of the workflows that need the module list or the sources of the whole repository: every image is
 * pinned by digest, the repository checks run every module on both systems, a published build takes its packages from the mirror,
 * and a published image moves no tag backwards.
 */
@VeridgerKind("UNIT")
class ContainerAndWorkflowRulesTest {

    private static final Path ROOT = BuildScriptRulesTest.repoRoot();
    private static final String REPOSITORY_CHECKS = ".github/workflows/repository-checks.yml";
    private static final String DOCKER_PUBLISH = ".github/workflows/docker-publish.yml";
    private static final String COMPOSE = "deploy/docker/compose.yaml";

    private static final Pattern PINNED = Pattern.compile("[^\\s@]+@sha256:[0-9a-f]{64}");
    /** The places of a Dockerfile that name an image: the frontend, the default of an image argument and a stage. */
    private static final Pattern DOCKERFILE_IMAGE = Pattern.compile(
            "(?m)^(?:# syntax=|ARG \\w*IMAGE=|FROM (?:--\\S+ )*)(?<image>\\S+)");
    private static final Pattern STAGE = Pattern.compile("(?mi)^FROM .+ AS (\\S+)$");
    /** A variable of a Compose file that has a default, or that must be set. */
    private static final Pattern VARIABLE_WITH_DEFAULT = Pattern.compile("\\$\\{\\w+:-(?<image>[^}]+)}");
    private static final Pattern REQUIRED_VARIABLE = Pattern.compile("\\$\\{\\w+:\\?[^}]+}");

    private static String read(String relative) {
        try {
            return Files.readString(ROOT.resolve(relative));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<?, ?> yaml(String text) {
        Object root = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
        assertThat(root).isInstanceOf(Map.class);
        return (Map<?, ?>) root;
    }

    private static Map<?, ?> map(Map<?, ?> parent, String key) {
        assertThat(parent.get(key)).as(key).isInstanceOf(Map.class);
        return (Map<?, ?>) parent.get(key);
    }

    private static List<Map<?, ?>> maps(Map<?, ?> parent, String key) {
        assertThat(parent.get(key)).as(key).isInstanceOf(List.class);
        List<Map<?, ?>> found = new ArrayList<>();
        for (Object entry : (List<?>) parent.get(key)) {
            assertThat(entry).isInstanceOf(Map.class);
            found.add((Map<?, ?>) entry);
        }
        return found;
    }

    private static String text(Map<?, ?> parent, String key) {
        return parent.get(key) instanceof String value ? value : "";
    }

    private static Map<?, ?> job(String workflow, String name) {
        return map(map(yaml(read(workflow)), "jobs"), name);
    }

    // ---- images --------------------------------------------------------------------------------------------------------

    /** The images that a Dockerfile names without a digest; a stage of its own and an image argument are no such name. */
    static List<String> unpinnedDockerfileImages(String dockerfile) {
        Set<String> stages = new TreeSet<>();
        STAGE.matcher(dockerfile).results().forEach(stage -> stages.add(stage.group(1)));
        List<String> unpinned = new ArrayList<>();
        Matcher named = DOCKERFILE_IMAGE.matcher(dockerfile);
        while (named.find()) {
            String image = named.group("image");
            if (!image.startsWith("${") && !stages.contains(image) && !PINNED.matcher(image).matches()) {
                unpinned.add(image);
            }
        }
        return unpinned;
    }

    /** Whether the image of a Compose service or of a workflow service is fixed: a digest, a default with one, or no default. */
    static boolean isFixedImage(String image) {
        Matcher variable = VARIABLE_WITH_DEFAULT.matcher(image);
        return REQUIRED_VARIABLE.matcher(image).matches()
                || PINNED.matcher(variable.matches() ? variable.group("image") : image).matches();
    }

    /** The value of every key {@code image} of a YAML document, at any depth. */
    private static List<String> images(Object node) {
        List<String> found = new ArrayList<>();
        if (node instanceof Map<?, ?> mapping) {
            mapping.forEach((key, value) -> {
                if ("image".equals(key) && value instanceof String image) {
                    found.add(image);
                } else {
                    found.addAll(images(value));
                }
            });
        } else if (node instanceof List<?> list) {
            list.forEach(entry -> found.addAll(images(entry)));
        }
        return found;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7001")
    @Test
    @DisplayName("The Dockerfile frontend, the base images, the images of the Compose files and the service images of the workflows are pinned by digest; the image of the product itself has no default")
    void everyImageIsPinned() throws IOException {
        assertThat(DOCKERFILE_IMAGE.matcher(read("Dockerfile")).results().count()).as("the frontend, three arguments, three stages")
                .isEqualTo(7);
        assertThat(unpinnedDockerfileImages(read("Dockerfile"))).isEmpty();

        List<String> files = new ArrayList<>(List.of(COMPOSE, "dev/test-db/compose.yaml"));
        try (Stream<Path> workflows = Files.list(ROOT.resolve(".github/workflows"))) {
            workflows.map(file -> ".github/workflows/" + file.getFileName()).sorted().forEach(files::add);
        }
        int found = 0;
        for (String file : files) {
            List<String> images = images(yaml(read(file)));
            found += images.size();
            assertThat(images).as(file).allMatch(ContainerAndWorkflowRulesTest::isFixedImage);
        }
        assertThat(found).as("the images were found").isGreaterThanOrEqualTo(4);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7002")
    @Test
    @DisplayName("The image rule finds a tag without a digest in every place and accepts a digest, a stage, an argument and a required variable")
    void theImageRuleFindsMovingTags() {
        String digest = "@sha256:" + "a".repeat(64);
        assertThat(unpinnedDockerfileImages("# syntax=docker/dockerfile:1\nARG JRE_IMAGE=a:1\nFROM ${JRE_IMAGE} AS builder\n"
                + "FROM --platform=linux/amd64 b:2 AS other\nFROM builder\nFROM c:3" + digest + "\n"))
                .containsExactly("docker/dockerfile:1", "a:1", "b:2");
        assertThat(List.of("a:latest", "${A:-a:1}", "${A}", "a:1@sha256:short")).noneMatch(ContainerAndWorkflowRulesTest::isFixedImage);
        assertThat(List.of("a:1" + digest, "${A:-a:1" + digest + "}", "${A:?set A}")).allMatch(ContainerAndWorkflowRulesTest::isFixedImage);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7003")
    @Test
    @DisplayName("The one health check of the servers is the script of the image, and it needs no program that asks a proxy of the environment")
    void theHealthCheckUsesNoProxy() {
        assertThat(DOWNLOADS.matcher(read("deploy/docker/healthcheck.sh")).find()).isFalse();
        assertThat(read("Dockerfile")).contains("CMD [\"/opt/veridger/bin/healthcheck.sh\"]");
        assertThat(map(yaml(read(COMPOSE)), "services").entrySet().stream()
                .filter(service -> service.getValue() instanceof Map<?, ?> values && values.containsKey("healthcheck"))
                .map(service -> service.getKey().toString())).containsExactly("postgres");
    }

    // ---- the repository checks ----------------------------------------------------------------------------------------

    private static Set<String> modulesOfTheBuild() {
        Set<String> modules = new TreeSet<>();
        String settings = read("settings.gradle.kts");
        Matcher include = Pattern.compile("(?s)\\binclude\\(([^)]*)\\)").matcher(settings);
        while (include.find()) {
            Pattern.compile("\"([^\"]+)\"").matcher(include.group(1)).results().forEach(module -> modules.add(module.group(1)));
        }
        return modules;
    }

    /** A file of the root directory that the build logic makes an input of a task or applies. */
    private static final Pattern ROOT_FILE = Pattern.compile("\\broot\\.resolve\\(\"([^\"]+)\"\\)");

    /** A file of the root directory that the build script of the root reads. */
    private static final Pattern ROOT_SCRIPT_FILE = Pattern.compile("\\blayout\\.projectDirectory\\.(?:file|dir)\\(\"([^\"]+)\"\\)");

    /** What the stage that builds copies from the build context, by the first part of the path. */
    static Set<String> copiedToTheBuild(String dockerfile) {
        Set<String> copied = new TreeSet<>();
        String builder = dockerfile.substring(dockerfile.indexOf(" AS builder"), dockerfile.indexOf(" AS runtime"));
        Pattern.compile("(?m)^COPY (?!--from)(.+) \\S+$").matcher(builder).results()
                .forEach(copy -> copied.addAll(List.of(copy.group(1).split(" +"))));
        return copied;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7994")
    @Test
    @DisplayName("The image is built from every module and from every file of the root directory that the build logic reads, and the build context leaves none of them out")
    void theImageBuildHasEveryInputOfTheBuild() throws IOException {
        Set<String> needed = new TreeSet<>(modulesOfTheBuild());
        needed.addAll(List.of("gradlew", "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradle", "build-logic"));
        Set<String> declared = new TreeSet<>();
        try (Stream<Path> sources = Files.walk(ROOT.resolve("build-logic/src/main/java"))) {
            for (Path source : sources.filter(file -> file.toString().endsWith(".java")).toList()) {
                ROOT_FILE.matcher(Files.readString(source)).results()
                        .forEach(file -> declared.add(file.group(1).replaceAll("/.*", "")));
            }
        }
        assertThat(declared).as("the inputs were found").contains("lombok.config");
        needed.addAll(declared);

        Set<String> ofTheRootScript = ROOT_SCRIPT_FILE.matcher(read("build.gradle.kts")).results()
                .map(file -> file.group(1).replaceAll("/.*", "")).collect(Collectors.toCollection(TreeSet::new));
        // the licence report and the analysis read these two, and the image is built without either
        assertThat(ofTheRootScript).contains("docs", ".python-version");
        ofTheRootScript.removeAll(Set.of("docs", ".python-version"));
        needed.addAll(ofTheRootScript);

        assertThat(needed).allMatch(name -> Files.exists(ROOT.resolve(name)));
        assertThat(copiedToTheBuild(read("Dockerfile"))).containsAll(needed);
        assertThat(read(".dockerignore").lines().map(String::strip)).doesNotContainAnyElementsOf(needed);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7004")
    @ParameterizedTest
    @ValueSource(strings = {"ubuntu-group", "windows-group"})
    @DisplayName("The groups of the repository checks run the check of every module of settings.gradle.kts, and a task that one group leaves out runs in another")
    void theGroupsCoverEveryModule(String name) {
        List<Map<?, ?>> groups = maps(map(map(job(REPOSITORY_CHECKS, name), "strategy"), "matrix"), "include");
        Set<String> checked = new TreeSet<>();
        Set<String> leftOut = new TreeSet<>();
        Set<String> asked = new TreeSet<>();
        for (Map<?, ?> group : groups) {
            List<String> tasks = Arrays.stream(text(group, "tasks").split(" ")).filter(task -> !task.isEmpty()).toList();
            if (tasks.isEmpty()) {
                checked.addAll(List.of(text(group, "modules").split(" ")));
            }
            for (int i = 0; i < tasks.size(); i++) {
                if ("-x".equals(tasks.get(i))) {
                    i++;
                    leftOut.add(tasks.get(i));
                } else {
                    asked.add(tasks.get(i));
                }
            }
        }
        asked.stream().filter(task -> task.endsWith(":check")).map(task -> task.substring(1, task.lastIndexOf(':'))).forEach(checked::add);

        assertThat(modulesOfTheBuild()).as("the modules were found").hasSizeGreaterThan(10);
        assertThat(checked).isEqualTo(modulesOfTheBuild());
        assertThat(asked).containsAll(leftOut);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7005")
    @ParameterizedTest
    @ValueSource(strings = {"ubuntu-group", "windows-group"})
    @DisplayName("The core and system groups install pytest from hashed requirements before the checks, whose tests of the pytest adapter "
            + "fail without it")
    void theChecksRequirePytest(String name) {
        List<Map<?, ?>> steps = maps(job(REPOSITORY_CHECKS, name), "steps");
        List<String> runs = steps.stream().map(step -> text(step, "run")).toList();
        String install = "python -m pip --disable-pip-version-check install --require-hashes -r .github/scripts/pytest-requirements.txt";
        int installed = runs.indexOf(install);
        assertThat(installed).isNotNegative();
        assertThat(text(steps.get(installed), "if")).isEqualTo("matrix.group == 'core' || matrix.group == 'system'");
        int checks = steps.stream().map(step -> text(step, "name")).toList().indexOf("Run the checks of the group");
        assertThat(checks).isGreaterThan(installed);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7006")
    @Test
    @DisplayName("Every VERIDGER variable that a workflow sets is read by a test")
    void everyVariableOfAWorkflowIsRead() throws IOException {
        Set<String> set = new TreeSet<>();
        try (Stream<Path> workflows = Files.list(ROOT.resolve(".github/workflows"))) {
            for (Path workflow : workflows.toList()) {
                Pattern.compile("(?m)^ +(VERIDGER_\\w+):").matcher(Files.readString(workflow)).results()
                        .forEach(variable -> set.add(variable.group(1)));
            }
        }
        String readers = TestCodeRulesTest.testCode(ROOT).stream().map(file -> {
            try {
                return Files.readString(file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }).filter(source -> source.contains("System.getenv(")).reduce("", String::concat);
        assertThat(set).isNotEmpty().allMatch(variable -> readers.contains("\"" + variable + "\""));
    }

    // ---- the package mirror of the published builds ---------------------------------------------------------------------

    private static final List<String> MIRROR_LOGIN = List.of("NEXUS_MIRROR_URL", "NEXUS_MIRROR_USER", "NEXUS_MIRROR_PASSWORD");
    /** The commands of a workflow or an image that download packages. */
    private static final Pattern DOWNLOADS = Pattern.compile(
            "\\bgradlew? |\\bdocker (?:buildx )?build |\\bapt(?:-get)? |\\bpip3? |\\bnpm |\\bcurl |\\bwget ");

    /**
     * The workflows that publish: one of their jobs uses the Environment of the releases or may write packages, or a release starts
     * them. A workflow that publishes without the Environment is one of them all the same.
     */
    private static List<String> publishingWorkflows() throws IOException {
        try (Stream<Path> files = Files.list(ROOT.resolve(".github/workflows"))) {
            return files.map(file -> ".github/workflows/" + file.getFileName()).sorted().filter(file -> {
                Map<?, ?> workflow = yaml(read(file));
                // YAML 1.1 reads the key "on" as true
                boolean byARelease = workflow.get(Boolean.TRUE) instanceof Map<?, ?> events && events.containsKey("release");
                return byARelease || map(workflow, "jobs").values().stream().anyMatch(job -> job instanceof Map<?, ?> named
                        && ("release".equals(named.get("environment"))
                        || named.get("permissions") instanceof Map<?, ?> rights && "write".equals(rights.get("packages"))));
            }).toList();
        }
    }

    private static Map<?, ?> env(Map<?, ?> holder) {
        return holder.get("env") instanceof Map<?, ?> env ? env : Map.of();
    }

    private static String secret(String name) {
        return "${{ secrets." + name + " }}";
    }

    /** Checks the steps of a job in order and gives back how many of them download packages. */
    private static int downloadsFromTheMirror(Map<?, ?> job) {
        assertThat(env(job).values()).as("a secret goes to a step and not to a job")
                .noneMatch(value -> value.toString().contains("secrets."));
        int downloads = 0;
        StringBuilder before = new StringBuilder();
        for (Map<?, ?> step : maps(job, "steps")) {
            String run = text(step, "run");
            assertThat(run).doesNotContain("secrets.");
            Matcher download = DOWNLOADS.matcher(run);
            if (download.find()) {
                downloads++;
                before.append(run, 0, download.start());
                assertThat(MIRROR_LOGIN).allSatisfy(login -> assertThat(env(step).get(login)).isEqualTo(secret(login)));
                if (download.group().startsWith("docker")) {
                    // the runner reads no commands in the output of an image build, so the step hides the address itself
                    assertThat(before).as("before %s", run).contains("bash .github/scripts/hide-nexus-mirror.sh\n");
                    assertThat(run).contains(" --build-arg NEXUS_MIRROR_REQUIRED=true ");
                    assertThat(MIRROR_LOGIN).allMatch(id -> run.contains(" --secret id=" + id + ",env=" + id + " "));
                } else {
                    assertThat(before).as("before %s", run).contains("bash .github/scripts/configure-nexus-gradle-mirror.sh\n");
                    assertThat(env(job).get("NEXUS_MIRROR_REQUIRED")).isEqualTo("true");
                }
            }
            before.append(run).append('\n');
        }
        return downloads;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8012")
    @Test
    @DisplayName("Every step of a publishing workflow that downloads packages has the login of the mirror and must use it; the login goes to the steps that need it alone and is no text of a command")
    void aPublishedBuildTakesItsPackagesFromTheMirror() throws IOException {
        Set<String> downloading = new TreeSet<>();
        for (String workflow : publishingWorkflows()) {
            for (Object name : map(yaml(read(workflow)), "jobs").keySet()) {
                if (downloadsFromTheMirror(job(workflow, name.toString())) > 0) {
                    downloading.add(workflow + ":" + name);
                }
            }
        }
        assertThat(downloading).containsExactly(DOCKER_PUBLISH + ":build", ".github/workflows/release-publish.yml:build");
    }

    /** The steps of a Dockerfile that download packages, but for a build of Gradle that the script pointed to the mirror before. */
    static List<String> stepsPastTheMirror(String dockerfile) {
        List<String> past = new ArrayList<>();
        for (String instruction : dockerfile.replace("\\\n", " ").split("\n")) {
            if (!instruction.startsWith("RUN ") || !DOWNLOADS.matcher(instruction).find()) {
                continue;
            }
            Matcher script = Pattern.compile("source=\\.github/scripts/configure-nexus-gradle-mirror\\.sh,target=(\\S+)")
                    .matcher(instruction);
            Matcher first = Pattern.compile("^RUN(?:\\s+--\\S+)*\\s+bash (\\S+)").matcher(instruction);
            boolean otherTool = DOWNLOADS.matcher(instruction).results().anyMatch(tool -> !tool.group().startsWith("gradle"));
            if (otherTool || !script.find() || !first.find() || !first.group(1).equals(script.group(1))
                    || !MIRROR_LOGIN.stream().allMatch(id -> instruction.contains("--mount=type=secret,id=" + id + ",env=" + id + " "))) {
                past.add(instruction);
            }
        }
        return past;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8013")
    @Test
    @DisplayName("The one step of the Dockerfile that downloads packages is the Gradle build, which is pointed to the mirror first; the address and the login are build secrets and no argument or variable of the image, and the layer of the Gradle build keeps nothing but the JARs")
    void theImageBuildTakesItsPackagesFromTheMirror() {
        String dockerfile = read("Dockerfile");
        assertThat(stepsPastTheMirror(dockerfile)).isEmpty();
        assertThat(dockerfile.lines().filter(line -> line.startsWith("ARG ") || line.startsWith("ENV "))
                .filter(line -> line.contains("NEXUS")).distinct()).containsExactly("ARG NEXUS_MIRROR_REQUIRED=false");
        assertThat(dockerfile).contains("\nENV GRADLE_USER_HOME=/root/.gradle\n")
                .contains("          /out/ \\\n    && cd / \\\n    && rm -rf /src \"$GRADLE_USER_HOME\" \"$NPM_CONFIG_USERCONFIG\" /root/.npm\n");
        assertThat(dockerfile.indexOf("&& sh /mnt/configure-npm.sh")).as("npm is pointed to the mirror before Gradle starts it")
                .isBetween(0, dockerfile.indexOf("&& ./gradlew "));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8014")
    @Test
    @DisplayName("The rule finds a step of a Dockerfile that has no secret, one that has not all of them, one that does not run the script first and one that downloads with another tool")
    void theMirrorRuleFindsAStepThatGoesAround() {
        String secrets = MIRROR_LOGIN.stream().map(id -> "--mount=type=secret,id=" + id + ",env=" + id + " ").reduce("", String::concat);
        String script = "--mount=type=bind,source=.github/scripts/configure-nexus-gradle-mirror.sh,target=/m.sh ";
        assertThat(stepsPastTheMirror("RUN " + secrets + script + "\\\n    bash /m.sh && ./gradlew assemble\nRUN echo a\n")).isEmpty();
        assertThat(stepsPastTheMirror("RUN ./gradlew assemble\n"
                + "RUN " + script + "bash /m.sh && ./gradlew assemble\n"
                + "RUN " + secrets + script + "./gradlew assemble && bash /m.sh\n"
                + "RUN " + secrets + script + "bash /m.sh && apt-get update\n")).hasSize(4);
    }

    // ---- the publication of the image ---------------------------------------------------------------------------------

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7007")
    @Test
    @DisplayName("Publishing an image moves the major.minor tag and latest only when the release is the newest of its line and of all, one publication runs at a time, and the pushed digest gets a signed provenance")
    void anOlderReleaseMovesNoTag() {
        String meta = maps(job(DOCKER_PUBLISH, "build"), "steps").stream().filter(step -> "meta".equals(step.get("id")))
                .map(step -> text(step, "run")).findFirst().orElseThrow();
        assertThat(meta).contains("git tag --list 'v*' --merged origin/main", "sort -V",
                "if [[ \"$version\" == \"$newest\" ]]; then moves_latest=true; fi",
                "if [[ \"$version\" == \"$newest_of_line\" ]]; then moves_minor=true; fi");
        assertThat(text(map(yaml(read(DOCKER_PUBLISH)), "concurrency"), "group")).isEqualTo("docker-publish");

        Map<?, ?> publish = job(DOCKER_PUBLISH, "publish");
        assertThat(map(publish, "permissions")).isEqualTo(Map.of("packages", "write", "id-token", "write", "attestations", "write"));
        List<Map<?, ?>> steps = maps(publish, "steps");
        List<String> ids = steps.stream().map(step -> text(step, "id")).toList();
        int pushed = ids.indexOf("push");
        assertThat(pushed).isNotNegative();
        assertThat(text(steps.get(pushed), "run")).contains("tags=(\"$VERSION\")\n",
                "if [[ \"$MOVES_MINOR\" == \"true\" ]]; then tags+=(\"$MAJOR_MINOR\"); fi",
                "if [[ \"$MOVES_LATEST\" == \"true\" ]]; then tags+=(\"latest\"); fi")
                .doesNotContain("$image:latest", "$image:$MAJOR_MINOR");
        assertThat(steps.stream().map(step -> text(step, "run")).filter(run -> run.contains("docker push"))).hasSize(1);

        Map<?, ?> attest = steps.get(pushed + 1);
        assertThat(text(attest, "uses")).startsWith("actions/attest-build-provenance@");
        assertThat(map(attest, "with").get("subject-digest")).isEqualTo("${{ steps.push.outputs.digest }}");
        assertThat(map(attest, "with").get("push-to-registry")).isEqualTo(true);
    }
}
