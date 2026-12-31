// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The argument files through which the server programs start: what they name before, during and after a build of the caches. */
@VeridgerKind("UNIT")
class AotStartTest {

    @TempDir
    Path root;

    private Path lib;
    private Path etc;
    /** What the training start of the stand-in does: it succeeds, fails with a cache, or fails without one. */
    private int trainingExit;
    private boolean cacheMade = true;
    /** Whether the JVM of the stand-in takes a cache that is there. */
    private boolean cacheAccepted = true;
    private final List<List<String>> started = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void install() throws IOException {
        lib = Files.createDirectories(root.resolve("lib"));
        etc = Files.createDirectories(root.resolve("etc"));
        Files.createDirectories(lib.resolve("run"));
        for (AotStart.Program program : AotStart.Program.values()) {
            Files.writeString(lib.resolve(program.jar()), "first " + program.id());
        }
        for (RenderedFile file : AotStart.rendered(new DeployLayout(DeployLayout.Platform.LINUX, "veridger", slashed(lib),
                slashed(etc), "", null))) {
            Files.writeString(Path.of(file.path()), file.content());
        }
    }

    /** The extraction copies the JAR into the named folder; the training start writes the cache that its option names. */
    private HostCommands jvm() {
        return spec -> {
            List<String> arguments = spec.arguments();
            started.add(arguments);
            Path jar = Path.of(arguments.get(arguments.indexOf("-jar") + 1));
            if (arguments.contains("extract")) {
                Path destination = Files.createDirectories(Path.of(arguments.getLast()));
                Files.copy(jar, destination.resolve(jar.getFileName().toString()));
                return new HostCommands.CommandResult(0, "", "", false);
            }
            if (arguments.contains("-XX:AOTMode=on")) {
                return new HostCommands.CommandResult(cacheAccepted ? 0 : 1, "", "", false);
            }
            String output = "-XX:AOTCacheOutput=";
            Path cache = Path.of(arguments.stream().filter(word -> word.startsWith(output)).findFirst().orElseThrow()
                    .substring(output.length()));
            if (cacheMade) {
                Files.writeString(cache, "cache");
            }
            return new HostCommands.CommandResult(trainingExit, "", "", false);
        };
    }

    private TrainingDriver driver() {
        return new TrainingDriver(root.resolve("driver.jar"), "ab".repeat(32), "org.example.Driver");
    }

    private static String slashed(Path path) {
        return path.toString().replace('\\', '/');
    }

    /** The file that the argument file of a program starts. */
    private Path named(AotStart.Program program) throws IOException {
        List<String> lines = Files.readAllLines(Path.of(program.argumentsFile(slashed(lib))));
        return Path.of(lines.get(lines.indexOf("-jar") + 1).replace("\"", ""));
    }

    private List<String> argumentLines(AotStart.Program program) throws IOException {
        return Files.readAllLines(Path.of(program.argumentsFile(slashed(lib))));
    }

    private List<Path> builds(AotStart.Program program) throws IOException {
        try (Stream<Path> folders = Files.list(lib.resolve("run").resolve(program.id()))) {
            return folders.toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8750")
    @Test
    @DisplayName("a build switches each argument file to the extracted copy of the installed JAR and its cache, trained with the "
            + "settings of the installation")
    void aBuildStartsTheExtractedProgramWithItsCache() throws Exception {
        List<String> incomplete = AotStart.build(jvm(), lib, etc, "java", driver());

        assertThat(incomplete).isEmpty();
        for (AotStart.Program program : AotStart.Program.values()) {
            Path jar = named(program);
            assertThat(jar).hasSameTextualContentAs(lib.resolve(program.jar())).isNotEqualTo(lib.resolve(program.jar()));
            assertThat(argumentLines(program)).contains("\"-XX:AOTCache=" + slashed(jar.resolveSibling("app.aot")) + "\"",
                    "-Xlog:disable", "-Xlog:all=warning:stderr");
            assertThat(jar.resolveSibling("app.aot")).exists();
            assertThat(jar.resolveSibling("tmp")).doesNotExist();
        }
        assertThat(started).filteredOn(command -> command.contains("-Dspring.context.exit=onRefresh"))
                .allSatisfy(command -> assertThat(command).filteredOn(word -> word.startsWith("--spring.config.import="))
                        .singleElement().asString()
                        .startsWith("--spring.config.import=file:" + slashed(etc) + "/application.yaml,")
                        .contains("optional:configtree:" + slashed(etc) + "/secrets/common/"))
                .hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8751")
    @Test
    @DisplayName("a program whose training start fails, whether or not it leaves a cache, or leaves none keeps starting from the "
            + "installed JAR and is named")
    void aFailedTrainingLeavesAStartableProgram() throws Exception {
        trainingExit = 1;
        cacheMade = false;

        List<String> incomplete = AotStart.build(jvm(), lib, etc, "java", driver());

        assertThat(incomplete).containsExactly("mcp", "admin", "server-tool");
        for (AotStart.Program program : AotStart.Program.values()) {
            assertThat(named(program)).isEqualTo(Path.of(slashed(lib.resolve(program.jar()))));
            assertThat(builds(program)).isEmpty();
        }

        cacheMade = true;
        assertThat(AotStart.build(jvm(), lib, etc, "java", driver())).containsExactly("mcp", "admin", "server-tool");
        assertThat(named(AotStart.Program.MCP)).isEqualTo(Path.of(slashed(lib.resolve(DeployLayout.MCP_JAR))));
        assertThat(builds(AotStart.Program.MCP)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8752")
    @Test
    @DisplayName("at every step of a replacement the argument files name a JAR that is there: the installed one while the JARs are "
            + "replaced, the earlier build again when they are put back, and only unused builds are removed")
    void everyStepOfAReplacementCanStart() throws Exception {
        AotStart.build(jvm(), lib, etc, "java", driver());
        Path first = named(AotStart.Program.MCP);

        Map<Path, byte[]> previous = AotStart.reset(lib);
        assertThat(named(AotStart.Program.MCP)).isEqualTo(Path.of(slashed(lib.resolve(DeployLayout.MCP_JAR))));
        assertThat(argumentLines(AotStart.Program.MCP)).noneMatch(line -> line.contains("AOTCache"));

        Files.writeString(lib.resolve(DeployLayout.MCP_JAR), "second");
        AotStart.build(jvm(), lib, etc, "java", driver());
        Path second = named(AotStart.Program.MCP);
        assertThat(second).hasContent("second");
        assertThat(first).as("the earlier build is untouched").hasContent("first mcp");

        Files.writeString(lib.resolve(DeployLayout.MCP_JAR), "first mcp");
        AotStart.restore(previous);
        assertThat(named(AotStart.Program.MCP)).isEqualTo(first);
        Path foreign = Files.createDirectories(first.getParent().resolveSibling("kept-by-the-operator"));

        AotStart.removeUnused(lib);

        assertThat(builds(AotStart.Program.MCP)).containsExactlyInAnyOrder(first.getParent(), foreign);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8832")
    @Test
    @DisplayName("a build over the same JAR keeps the cache that the JVM takes, and trains nothing")
    void theCacheOfTheSameJarIsKept() throws Exception {
        AotStart.build(jvm(), lib, etc, "java", driver());
        Path first = named(AotStart.Program.MCP);
        AotStart.reset(lib);
        started.clear();

        assertThat(AotStart.build(jvm(), lib, etc, "java", driver())).isEmpty();

        assertThat(named(AotStart.Program.MCP)).isEqualTo(first);
        assertThat(builds(AotStart.Program.MCP)).containsExactly(first.getParent());
        assertThat(started).noneMatch(command -> command.stream().anyMatch(word -> word.startsWith("-XX:AOTCacheOutput=")));
        assertThat(started).filteredOn(command -> command.contains("-XX:AOTMode=on")).hasSize(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8833")
    @Test
    @DisplayName("a kept cache stands beside a fresh extraction, and one that the JVM refuses is made anew")
    void onlyTheCacheOfAnEarlierBuildIsKept() throws Exception {
        AotStart.build(jvm(), lib, etc, "java", driver());
        Path first = named(AotStart.Program.MCP);
        Files.writeString(first, "changed");
        Path added = Files.writeString(first.resolveSibling("added.jar"), "added");

        AotStart.build(jvm(), lib, etc, "java", driver());

        assertThat(named(AotStart.Program.MCP)).isEqualTo(first).hasContent("first mcp");
        assertThat(added).doesNotExist();

        cacheAccepted = false;
        Files.writeString(first.resolveSibling("app.aot"), "refused");
        started.clear();
        assertThat(AotStart.build(jvm(), lib, etc, "java", driver())).isEmpty();

        assertThat(named(AotStart.Program.MCP).resolveSibling("app.aot")).hasContent("cache");
        assertThat(builds(AotStart.Program.MCP)).hasSize(1);
        assertThat(started).filteredOn(command -> command.stream().anyMatch(word -> word.startsWith("-XX:AOTCacheOutput=")))
                .hasSize(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8834")
    @Test
    @DisplayName("the programs are built side by side on a host with two processors and 8 GiB or more, else one after another")
    void fewProcessorsOrLittleMemoryBuildInTurn() {
        long gibibyte = 1024L * 1024 * 1024;

        assertThat(AotStart.buildsAtOnce(2, 8 * gibibyte)).isEqualTo(3);
        assertThat(AotStart.buildsAtOnce(1, 64 * gibibyte)).isEqualTo(1);
        assertThat(AotStart.buildsAtOnce(16, 8 * gibibyte - 1)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWS207")
    @Test
    @DisplayName("a training start reads nothing from a folder that a service may write, and takes the driver of the caller")
    void aTrainingStartReadsNothingThatAServiceWrites() throws Exception {
        AotStart.build(jvm(), lib, etc, "java", driver());

        DeployLayout layout = DeployLayout.windows("veridger", "C:/ProgramData/veridger");
        DeployLayout here = new DeployLayout(DeployLayout.Platform.LINUX, "veridger", slashed(lib), slashed(etc), "", null);
        List<String> written = ServiceGrants.folders(Path::of, layout).stream()
                .filter(grant -> grant.access().containsValue(ServiceGrants.Access.MODIFY))
                .map(grant -> slashed(grant.folder()).replace(layout.etc(), here.etc()))
                .toList();
        assertThat(written).contains(here.driverStateDirectory());
        List<List<String>> trainings = started.stream()
                .filter(command -> command.contains("-Dspring.context.exit=onRefresh"))
                .toList();
        assertThat(trainings).hasSize(2).allSatisfy(command -> {
            assertThat(command).contains("--ledger.jdbc.driver.jar=" + slashed(driver().jar()),
                    "--ledger.jdbc.driver.sha256=" + driver().sha256(),
                    "--ledger.jdbc.driver.class-name=org.example.Driver");
            assertThat(written).allSatisfy(folder -> assertThat(command).noneMatch(word -> word.contains(folder + "/")));
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWS208")
    @Test
    @DisplayName("without a driver that only an administrator can change, no service is trained, and the server tool is")
    void noServiceIsTrainedWithoutATrustedDriver() throws Exception {
        assertThat(AotStart.build(jvm(), lib, etc, "java", null)).containsExactly("mcp", "admin");

        assertThat(started).noneMatch(command -> command.contains("-Dspring.context.exit=onRefresh"));
        assertThat(named(AotStart.Program.MCP)).isEqualTo(Path.of(slashed(lib.resolve(DeployLayout.MCP_JAR))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWS213")
    @Test
    @DisplayName("where the services have an account, their JVMs start as it with the settings of the service, and no JVM of "
            + "the caller takes their cache")
    void theServicesAreTrainedByTheirOwnAccount() throws Exception {
        List<String> account = List.of("runuser", "-u", System.getProperty("user.name"), "--");

        AotStart.buildAs(jvm(), lib, etc, "java", account);

        assertThat(started).filteredOn(command -> command.contains("-Dspring.context.exit=onRefresh")).hasSize(2)
                .allSatisfy(command -> {
                    assertThat(command).startsWith(account.toArray(String[]::new));
                    assertThat(command).filteredOn(word -> word.startsWith("--spring.config.import=")).singleElement()
                            .asString().contains("/driver-state/jdbc-driver.yaml");
                });
        // what starts as the caller and names a cache is the server tool's alone
        assertThat(started).filteredOn(command -> !command.getFirst().equals("runuser"))
                .allSatisfy(command -> assertThat(command).noneMatch(word -> word.contains("-XX:AOTCache")
                        && (word.contains("/run/mcp/") || word.contains("/run/admin/"))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWS214")
    @Test
    @DisplayName("where the account of the services cannot be used, no service is trained or tried")
    void noServiceIsTrainedWithoutItsAccount() throws Exception {
        assertThat(AotStart.buildAs(jvm(), lib, etc, "java", List.of())).containsExactly("mcp", "admin");

        assertThat(started).noneMatch(command -> command.stream().anyMatch(word -> word.contains("/run/mcp/")));
    }
}
