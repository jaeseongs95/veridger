// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.AclAccess;
import org.veridger.files.PrivateFolder;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.testing.DirectoryLinks;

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
        // what a training start reads is judged by who may change it, so the folder of the test takes nothing on trust from the one above
        assertThat(PrivateFolder.ensure(root, WindowsAccess::closedToThisProcess)).isEmpty();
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

    /**
     * The account that owns what this process makes, which is what the training start of the stand-in leaves. It is not the user
     * everywhere: an elevated administrator on Windows makes files of the group of the administrators.
     */
    private String ownerOfNewFiles() throws IOException {
        UserPrincipal owner = Files.getOwner(Files.createTempFile(root, "owner", null));
        assertThat(root.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(owner.getName())).isEqualTo(owner);
        return owner.getName();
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
        List<AotStart.Uncached> incomplete = AotStart.build(jvm(), lib, etc, "java", driver());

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

        List<AotStart.Uncached> incomplete = AotStart.build(jvm(), lib, etc, "java", driver());

        assertThat(incomplete).extracting(AotStart.Uncached::program)
                .containsExactly("mcp", "admin", "server-tool");
        for (AotStart.Program program : AotStart.Program.values()) {
            assertThat(named(program)).isEqualTo(Path.of(slashed(lib.resolve(program.jar()))));
            assertThat(builds(program)).isEmpty();
        }

        cacheMade = true;
        assertThat(AotStart.build(jvm(), lib, etc, "java", driver())).extracting(AotStart.Uncached::program)
                .containsExactly("mcp", "admin", "server-tool");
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8842")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8843")
    @Test
    @DisplayName("without a driver that only an administrator can change, no service is trained, and the server tool is")
    void noServiceIsTrainedWithoutATrustedDriver() throws Exception {
        assertThat(AotStart.build(jvm(), lib, etc, "java", null)).extracting(AotStart.Uncached::program)
                .containsExactly("mcp", "admin");

        assertThat(started).noneMatch(command -> command.contains("-Dspring.context.exit=onRefresh"));
        assertThat(named(AotStart.Program.MCP)).isEqualTo(Path.of(slashed(lib.resolve(DeployLayout.MCP_JAR))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8845")
    @Test
    @DisplayName("where the services have an account, their JVMs start as it with the settings of the service, and no JVM of "
            + "the caller takes their cache")
    void theServicesAreTrainedByTheirOwnAccount() throws Exception {
        List<String> account = List.of("runuser", "-u", ownerOfNewFiles(), "--");

        AotStart.buildAs(jvm(), lib, etc, "java", account);

        assertThat(started).filteredOn(command -> command.contains("-Dspring.context.exit=onRefresh")).hasSize(2)
                .allSatisfy(command -> {
                    assertThat(command).startsWith(account.toArray(String[]::new));
                    assertThat(command).filteredOn(word -> word.startsWith("--spring.config.import=")).singleElement()
                            .asString().contains("/driver-state/jdbc-driver.yaml");
                });
        // what starts as the caller and names a cache is the server tool's alone
        assertThat(started).filteredOn(command -> !"runuser".equals(command.getFirst()))
                .allSatisfy(command -> assertThat(command).noneMatch(word -> word.contains("-XX:AOTCache")
                        && (word.contains("/run/mcp/") || word.contains("/run/admin/"))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8846")
    @Test
    @DisplayName("where the account of the services cannot be used, no service is trained or tried")
    void noServiceIsTrainedWithoutItsAccount() throws Exception {
        assertThat(AotStart.buildAs(jvm(), lib, etc, "java", List.of())).extracting(AotStart.Uncached::program)
                .containsExactly("mcp", "admin");

        assertThat(started).noneMatch(command -> command.stream().anyMatch(word -> word.contains("/run/mcp/")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8856")
    @Test
    @DisplayName("the folder that the account of the services had is taken back with its mode, so a closed folder and the folders "
            + "below it neither lose the cache nor stay behind")
    void theFolderOfTheAccountIsTakenBack() throws Exception {
        HostCommands jvm = jvm();
        HostCommands closing = spec -> {
            HostCommands.CommandResult result = jvm.run(spec);
            if ("runuser".equals(spec.arguments().getFirst())
                    && spec.arguments().contains("-Dspring.context.exit=onRefresh")) {
                String option = "-Djava.io.tmpdir=";
                Path output = Path.of(spec.arguments().stream().filter(word -> word.startsWith(option)).findFirst().orElseThrow()
                        .substring(option.length()));
                Files.writeString(Files.createDirectories(output.resolve("below").resolve("deeper")).resolve("left"), "left");
                if (Files.getFileStore(output).supportsFileAttributeView(PosixFileAttributeView.class)) {
                    Files.setPosixFilePermissions(output, Set.of());
                }
            }
            return result;
        };

        assertThat(AotStart.buildAs(closing, lib, etc, "java",
                List.of("runuser", "-u", ownerOfNewFiles(), "--"))).isEmpty();

        Path build = named(AotStart.Program.MCP).getParent();
        assertThat(build.resolve("app.aot")).hasContent("cache");
        try (Stream<Path> left = Files.list(build)) {
            assertThat(left).noneMatch(path -> String.valueOf(path.getFileName()).startsWith("tmp"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8857")
    @Test
    @DisplayName("a file that a writer keeps growing is copied no further than it was when asked, and counts as failed")
    void aGrowingFileIsNotCopiedWithoutEnd() throws Exception {
        ByteArrayOutputStream copy = new ByteArrayOutputStream();

        assertThat(AotStart.copyAsItStands(new Endless(5), copy, 5)).isFalse();

        assertThat(copy.size()).isEqualTo(5);
        Path file = Files.writeString(root.resolve("made"), "cache");
        try (SeekableByteChannel whole = Files.newByteChannel(file)) {
            copy.reset();
            assertThat(AotStart.copyAsItStands(whole, copy, 5)).isTrue();
        }
        assertThat(copy.toString(StandardCharsets.UTF_8)).isEqualTo("cache");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWA01")
    @Test
    @DisplayName("a file of as many bytes as the limit is copied, and one byte more is refused with nothing written")
    void aFileAboveTheLimitIsNotCopied() throws Exception {
        Path made = Files.writeString(root.resolve("made"), "cache");
        ByteArrayOutputStream copy = new ByteArrayOutputStream();
        try (SeekableByteChannel from = Files.newByteChannel(made)) {
            assertThat(AotStart.copyAsItStands(from, copy, 4)).isFalse();
            assertThat(copy.size()).isZero();
            assertThat(AotStart.copyAsItStands(from, copy, 5)).isTrue();
        }
        assertThat(copy.toString(StandardCharsets.UTF_8)).isEqualTo("cache");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWA02")
    @Test
    @DisplayName("a copy that is refused, cut short or failing leaves no file behind")
    void aCopyThatIsNotWholeIsRemoved() throws Exception {
        Path kept = root.resolve("app.aot");

        assertThat(AotStart.keepWhole(new Endless(6), kept, 5)).isFalse();
        assertThat(kept).doesNotExist();
        assertThat(AotStart.keepWhole(new Endless(5), kept, 5)).isFalse();
        assertThat(kept).doesNotExist();
        assertThatThrownBy(() -> AotStart.keepWhole(new Unreadable(5), kept, 5)).isInstanceOf(IOException.class);
        assertThat(kept).doesNotExist();

        Path made = Files.writeString(root.resolve("made"), "cache");
        try (SeekableByteChannel from = Files.newByteChannel(made)) {
            assertThat(AotStart.keepWhole(from, kept, 5)).isTrue();
        }
        assertThat(kept).hasContent("cache");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8858")
    @Test
    @DisplayName("no service is trained with a driver or a folder of secrets that is reached through a link")
    void noServiceIsTrainedThroughALink() throws Exception {
        Path real = Files.createDirectory(root.resolve("real"));
        Files.writeString(real.resolve("driver.jar"), "driver");
        Path linked = root.resolve("linked");
        DirectoryLinks.createDirectoryLink(linked, real);

        assertThat(AotStart.build(jvm(), lib, etc, "java",
                new TrainingDriver(linked.resolve("driver.jar"), driver().sha256(), driver().className())))
                .extracting(AotStart.Uncached::program).containsExactly("mcp", "admin");

        Files.createDirectory(etc.resolve("secrets"));
        DirectoryLinks.createDirectoryLink(etc.resolve("secrets").resolve("common"), real);
        assertThat(AotStart.build(jvm(), lib, etc, "java", driver())).extracting(AotStart.Uncached::program)
                .containsExactly("mcp", "admin");

        assertThat(started).noneMatch(command -> command.contains("-Dspring.context.exit=onRefresh"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8859")
    @Test
    @DisplayName("services are trained with secrets of the caller, and none with a settings file that another account can change")
    void noServiceIsTrainedWithSettingsThatOthersChange() throws Exception {
        Path common = Files.createDirectories(etc.resolve("secrets").resolve("common"));
        Files.writeString(common.resolve("ledger.jdbc.password"), "test-only");
        Path local = Files.writeString(etc.resolve("local.yaml"), "a: b\n");
        assertThat(AotStart.build(jvm(), lib, etc, "java", driver())).isEmpty();

        letAnotherAccountWrite(local);
        AotStart.reset(lib);
        started.clear();
        // the earlier caches are kept without a training start, so they are taken away
        for (AotStart.Program program : AotStart.Program.values()) {
            for (Path build : builds(program)) {
                Files.delete(build.resolve("app.aot"));
            }
        }

        List<AotStart.Uncached> uncached = AotStart.build(jvm(), lib, etc, "java", driver());

        assertThat(uncached).extracting(AotStart.Uncached::program).containsExactly("mcp", "admin");
        assertThat(uncached).allSatisfy(each -> assertThat(each.refusal()).startsWith(local + ": "));
        // what was refused stays refused, so another run is not what is advised
        assertThat(AotStart.explain(uncached)).contains("mcp, admin", local.toString(), "changes nothing")
                .doesNotContain("to retry", "a: b");
        assertThat(started).noneMatch(command -> command.contains("-Dspring.context.exit=onRefresh"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8887")
    @Test
    @DisplayName("a path that cannot be looked at is not taken for a free one: no service is trained, and the path is named")
    void noServiceIsTrainedPastAPathThatCannotBeLookedAt() throws Exception {
        // longer than a name can be, so the file system refuses to say whether anything is there
        Path unknown = root.resolve("d".repeat(300));

        List<AotStart.Uncached> uncached = AotStart.build(jvm(), lib, etc, "java",
                new TrainingDriver(unknown, driver().sha256(), driver().className()));

        assertThat(uncached).extracting(AotStart.Uncached::program).containsExactly("mcp", "admin");
        assertThat(uncached).allSatisfy(each -> assertThat(each.refusal()).startsWith(unknown + ": "));
        assertThat(started).noneMatch(command -> command.contains("-Dspring.context.exit=onRefresh"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8890")
    @Test
    @DisplayName("a folder that cannot be listed below one that is walked ends no build with an exception: below a folder of "
            + "secrets the services that read it are not trained and the folder is named, below the builds no program changes over")
    void aFolderThatCannotBeListedFailsOnlyWhatWalksIt() throws Exception {
        Path ofTheSecrets = Files.createDirectories(etc.resolve("secrets").resolve("mcp").resolve("closed"));
        Runnable reopen = closeToThisProcess(ofTheSecrets);
        try {
            assumeFalse(canList(ofTheSecrets), "the process can list the folder anyway (a privileged user)");
            List<AotStart.Uncached> uncached = AotStart.build(jvm(), lib, etc, "java", driver());

            assertThat(uncached).singleElement().satisfies(each -> {
                assertThat(each.program()).isEqualTo("mcp");
                assertThat(each.refusal()).startsWith(ofTheSecrets + ": ");
            });
            for (AotStart.Program program : List.of(AotStart.Program.ADMIN, AotStart.Program.SERVER_TOOL)) {
                assertThat(named(program).resolveSibling("app.aot")).hasContent("cache");
            }
        } finally {
            reopen.run();
        }

        reopen = closeToThisProcess(Files.createDirectory(lib.resolve("run").resolve("closed")));
        try {
            assertThat(AotStart.build(jvm(), lib, etc, "java", driver()))
                    .extracting(AotStart.Uncached::program, AotStart.Uncached::refusal)
                    .containsExactly(tuple("mcp", null), tuple("admin", null), tuple("server-tool", null));
        } finally {
            reopen.run();
        }
    }

    private static boolean canList(Path folder) throws IOException {
        try (DirectoryStream<Path> _ = Files.newDirectoryStream(folder)) {
            return true;
        } catch (AccessDeniedException closed) {
            return false;
        }
    }

    /**
     * Takes from the folder what lets this process list it, which a privileged user does not need; what is returned puts it
     * back.
     */
    private static Runnable closeToThisProcess(Path folder) throws IOException {
        if (Files.getFileStore(folder).supportsFileAttributeView(PosixFileAttributeView.class)) {
            Set<PosixFilePermission> mode = Files.getPosixFilePermissions(folder);
            Files.setPosixFilePermissions(folder, Set.of());
            return () -> {
                try {
                    Files.setPosixFilePermissions(folder, mode);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            };
        }
        List<AclEntry> acl = AclAccess.read(folder);
        UserPrincipal other = folder.getFileSystem().getUserPrincipalLookupService()
                .lookupPrincipalByName("NT SERVICE\\EventLog");
        AclAccess.set(folder, List.of(WindowsAccess.allow(other, ServicePrincipalAcl.READ_FOLDER, false)));
        return () -> {
            try {
                AclAccess.set(folder, acl);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        };
    }

    private static void letAnotherAccountWrite(Path file) throws IOException {
        if (Files.getFileStore(file).supportsFileAttributeView(PosixFileAttributeView.class)) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-rw-rw-"));
            return;
        }
        List<AclEntry> acl = new ArrayList<>(AclAccess.read(file));
        acl.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW)
                .setPrincipal(ServicePrincipalAcl.principal(file.getFileSystem()))
                .setPermissions(AclEntryPermission.WRITE_DATA).build());
        AclAccess.set(file, acl);
    }

    /** A file of {@code size} bytes that a writer keeps adding to: every read finds more. */
    private record Endless(long size) implements SeekableByteChannel {

        @Override
        public int read(ByteBuffer target) {
            int count = target.remaining();
            target.position(target.limit());
            return count;
        }

        @Override
        public int write(ByteBuffer source) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long position() {
            return 0;
        }

        @Override
        public SeekableByteChannel position(long newPosition) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SeekableByteChannel truncate(long newSize) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public void close() {
            // nothing to close
        }
    }

    /** A file of {@code size} bytes that cannot be read. */
    private record Unreadable(long size) implements SeekableByteChannel {

        @Override
        public int read(ByteBuffer target) throws IOException {
            throw new IOException("unreadable");
        }

        @Override
        public int write(ByteBuffer source) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long position() {
            return 0;
        }

        @Override
        public SeekableByteChannel position(long newPosition) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SeekableByteChannel truncate(long newSize) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public void close() {
            // nothing to close
        }
    }
}
