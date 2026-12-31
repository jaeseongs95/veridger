// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.URISyntaxException;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.testing.DirectoryLinks;
import org.veridger.testing.HostShells;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Maven wrappers (adapters/maven) run with a stand-in for Maven that writes the named files or not, and ends as told: a
 * file of an earlier run never passes for the files of this run, a failing Maven passes its exit value on, and a folder in
 * the place of an output is refused before Maven runs. The POSIX wrapper runs under sh and the PowerShell wrapper under
 * PowerShell ({@link MavenWrapper}). {@link MavenProfileProcessTest} runs them with a real Maven.
 */
@VeridgerKind("CLI")
@Execution(ExecutionMode.CONCURRENT)
class MavenWrapperProcessTest {

    private static final String FRESH = "fresh";
    private static final String STALE = "STALE-OLD";
    /** What the stand-in for Maven leaves in the place of an output: a link to a file. */
    private static final String LINK = "link";
    /** The stand-in for Maven writes the manifest and no results. */
    private static final String MANIFEST_ONLY = "manifest-only";
    /** The stand-in for Maven writes nothing of its own, while the files of another run appear at the named paths. */
    private static final String OTHER_RUN = "other-run";
    private static final String OTHERS = "of another run";

    @TempDir
    Path tmp;

    /** The stand-in for Maven: records its arguments, writes the named outputs when told to, and ends with the exit given. */
    @NoArgsConstructor(access = AccessLevel.PRIVATE)
    static final class FakeMaven {
        static void main(String[] args) throws IOException {
            Files.writeString(Path.of(System.getenv("VERIDGER_FAKE_LOG")), String.join("\n", args), StandardCharsets.UTF_8);
            String write = System.getenv("VERIDGER_FAKE_WRITE");
            for (String arg : args) {
                if (arg.startsWith("-Dveridger.manifest.out=") || arg.startsWith("-Dveridger.results.out=")) {
                    Path output = Path.of(arg.substring(arg.indexOf('=') + 1));
                    if ("1".equals(write) || MANIFEST_ONLY.equals(write) && arg.startsWith("-Dveridger.manifest.out=")) {
                        Files.writeString(output, FRESH, StandardCharsets.UTF_8);
                        // the lock file that the adapter leaves beside an output
                        Files.writeString(Path.of(output + ".lock"), "", StandardCharsets.UTF_8);
                    } else if (OTHER_RUN.equals(write)) {
                        String name = output.toString();
                        int own = name.lastIndexOf(".run-");
                        Files.writeString(Path.of(own < 0 ? name : name.substring(0, own)), OTHERS, StandardCharsets.UTF_8);
                    } else if (LINK.equals(write)) {
                        Path elsewhere = Files.writeString(Path.of(output + ".elsewhere"), FRESH, StandardCharsets.UTF_8);
                        try {
                            Files.createSymbolicLink(output, elsewhere);
                        } catch (FileSystemException refused) {
                            // an account of Windows that may not link a file still links a folder (a junction), which is a link
                            // all the same
                            DirectoryLinks.createDirectoryLink(output, Files.createDirectories(Path.of(output + ".folder")));
                        }
                    }
                }
            }
            System.exit(Integer.parseInt(System.getenv("VERIDGER_FAKE_RC")));
        }
    }

    private record Run(int exit, String output, boolean mavenRan) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1605")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("a Maven run that leaves a named file unwritten fails the wrapper, which names it, and leaves no file of an earlier run")
    void anEarlierRunNeverPassesForThisOne(MavenWrapper wrapper) throws Exception {
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        Path results = Files.writeString(tmp.resolve("results.ndjson"), STALE, StandardCharsets.UTF_8);

        Run run = run(wrapper, manifest, results, false, 0);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isNotZero();
        assertThat(run.output()).contains("expected manifest output was not created");
        assertThat(manifest).doesNotExist();
        assertThat(results).doesNotExist();

        Run half = run(wrapper, tmp, wrapper.text(manifest), wrapper.text(results), MANIFEST_ONLY, 0);

        assertThat(half.exit()).as("exit of the wrapper:%n%s", half.output()).isNotZero();
        assertThat(half.output()).contains("expected results output was not created");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1606")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("a Maven run that writes both files passes, with the files of this run in place of the earlier ones")
    void aRunThatWritesBothFilesPasses(MavenWrapper wrapper) throws Exception {
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        Path results = tmp.resolve("results.ndjson");

        Run run = run(wrapper, manifest, results, true, 0);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isZero();
        assertThat(manifest).hasContent(FRESH);
        assertThat(results).hasContent(FRESH);
        assertThat(Files.readString(tmp.resolve("maven-args.txt"), StandardCharsets.UTF_8).lines())
                .contains("test", "-Pveridger-tests", "-Dveridger.tool.name=veridger-maven-adapter");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1747")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("a file that another run puts at a named path during the Maven run does not pass for the one of this run")
    void theFileOfAnotherRunNeverPasses(MavenWrapper wrapper) throws Exception {
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");

        Run run = run(wrapper, tmp, wrapper.text(manifest), wrapper.text(results), OTHER_RUN, 0);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isNotZero();
        assertThat(run.output()).contains("expected manifest output was not created", "expected results output was not created");
        assertThat(manifest).hasContent(OTHERS);
        assertThat(results).hasContent(OTHERS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1748")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("a failing Maven run leaves the files that it wrote at the named paths, and no file of a name of the run")
    void aFailingMavenKeepsItsFiles(MavenWrapper wrapper) throws Exception {
        Path manifest = tmp.resolve("manifest.ndjson");
        Path results = tmp.resolve("results.ndjson");

        Run run = run(wrapper, manifest, results, true, 3);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isEqualTo(3);
        assertThat(manifest).hasContent(FRESH);
        assertThat(results).hasContent(FRESH);
        try (Stream<Path> files = Files.list(tmp)) {
            assertThat(files.map(file -> String.valueOf(file.getFileName()))).noneMatch(name -> name.contains(".run-"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1704")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("a link that stands at an output after the Maven run fails the wrapper: a link to a file, or to a folder where the account may not link a file")
    void aLinkInPlaceOfAWrittenOutputFails(MavenWrapper wrapper) throws Exception {
        Run run = run(wrapper, tmp, wrapper.text(tmp.resolve("manifest.ndjson")), wrapper.text(tmp.resolve("results.ndjson")),
                LINK, 0);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isNotZero();
        assertThat(run.output()).contains("expected manifest output is a link");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1607")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("a failing Maven run ends the wrapper with the exit value of Maven")
    void aFailingMavenPassesItsExitOn(MavenWrapper wrapper) throws Exception {
        Run run = run(wrapper, tmp.resolve("manifest.ndjson"), tmp.resolve("results.ndjson"), true, 3);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isEqualTo(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1608")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("a folder in the place of an output is refused before Maven runs")
    void aFolderInPlaceOfAnOutputIsRefused(MavenWrapper wrapper) throws Exception {
        Path folder = Files.createDirectory(tmp.resolve("manifest.ndjson"));

        Run run = run(wrapper, folder, tmp.resolve("results.ndjson"), true, 0);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isNotZero();
        assertThat(run.output()).contains("the output path is a directory");
        assertThat(run.mavenRan()).isFalse();
        assertThat(folder).isDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1609")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("an output that is a link to a folder with files, or whose target is gone, is replaced itself; the folder keeps its files")
    void aLinkInPlaceOfAnOutputIsRemovedItself(MavenWrapper wrapper) throws Exception {
        Path folder = Files.createDirectory(tmp.resolve("kept"));
        Path kept = Files.writeString(Files.createDirectory(folder.resolve("sub")).resolve("kept.txt"), "kept",
                StandardCharsets.UTF_8);
        Path manifest = tmp.resolve("manifest.ndjson");
        DirectoryLinks.createDirectoryLink(manifest, folder);
        Path gone = Files.createDirectory(tmp.resolve("gone"));
        Path results = tmp.resolve("results.ndjson");
        DirectoryLinks.createDirectoryLink(results, gone);
        Files.delete(gone);

        Run run = run(wrapper, manifest, results, true, 0);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isZero();
        assertThat(kept).hasContent("kept");
        assertThat(gone).doesNotExist();
        assertThat(Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)).as("manifest is a file, no link").isTrue();
        assertThat(manifest).hasContent(FRESH);
        assertThat(Files.isRegularFile(results, LinkOption.NOFOLLOW_LINKS)).as("results is a file, no link").isTrue();
        assertThat(results).hasContent(FRESH);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1610")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("an output below a link to a folder is refused before Maven runs, and the file behind the link stays")
    void anOutputBelowALinkIsRefused(MavenWrapper wrapper) throws Exception {
        Path folder = Files.createDirectory(tmp.resolve("kept"));
        Path sub = Files.createDirectory(folder.resolve("sub"));
        List<Path> kept = List.of(folder.resolve("manifest.ndjson"), sub.resolve("manifest.ndjson"),
                tmp.resolve("manifest.ndjson"));
        for (Path file : kept) {
            Files.writeString(file, STALE, StandardCharsets.UTF_8);
        }

        for (Path link : links(folder)) {
            for (Path manifest : List.of(link.resolve("manifest.ndjson"), link.resolve("sub/manifest.ndjson"),
                    link.resolve("../manifest.ndjson"))) {
                Run run = run(wrapper, manifest, tmp.resolve("results.ndjson"), true, 0);

                assertThat(run.exit()).as("exit of the wrapper for %s:%n%s", manifest, run.output()).isNotZero();
                assertThat(run.output()).contains("goes through a link");
                assertThat(run.mavenRan()).isFalse();
                assertThat(kept).allSatisfy(file -> assertThat(file).hasContent(STALE));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1611")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("a relative output of a run inside a link to a folder is refused before Maven runs, and the file behind the link stays")
    void aRelativeOutputInsideALinkIsRefused(MavenWrapper wrapper) throws Exception {
        assumeTrue(wrapper.seesTheLinkOfItsFolder(), "the system names the folder behind the link: no path holds a link");
        Path folder = Files.createDirectory(tmp.resolve("kept"));
        Files.createDirectory(folder.resolve("sub"));
        Path manifest = Files.writeString(folder.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);

        for (Path link : links(folder)) {
            Map<Path, String> outputs = Map.of(link, "manifest.ndjson", link.resolve("sub"), "../manifest.ndjson");
            for (Map.Entry<Path, String> output : outputs.entrySet()) {
                Run run = run(wrapper, output.getKey(), output.getValue(), wrapper.text(tmp.resolve("results.ndjson")), true, 0);

                assertThat(run.exit()).as("exit of the wrapper in %s:%n%s", output, run.output()).isNotZero();
                assertThat(run.output()).contains("goes through a link");
                assertThat(run.mavenRan()).isFalse();
                assertThat(manifest).hasContent(STALE);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1685")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("an output that names no drive is the file on the drive of the run: the one of an earlier run goes, and one behind a link stays")
    void anOutputWithoutADriveIsOnTheDriveOfTheRun(MavenWrapper wrapper) throws Exception {
        Path folder = Files.createDirectory(tmp.resolve("kept"));
        Path kept = Files.writeString(folder.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        Path stale = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        String results = wrapper.text(tmp.resolve("results.ndjson"));

        for (Path link : links(folder)) {
            Run refused = run(wrapper, tmp, withoutDrive(link.resolve("manifest.ndjson")), results, true, 0);

            assertThat(refused.exit()).as("exit of the wrapper for %s:%n%s", link, refused.output()).isNotZero();
            assertThat(refused.output()).contains("goes through a link");
            assertThat(refused.mavenRan()).isFalse();
            assertThat(kept).hasContent(STALE);
        }
        assertThat(run(wrapper, tmp, withoutDrive(stale), results, false, 0).exit()).isNotZero();
        assertThat(stale).doesNotExist();
    }

    /** PowerShell keeps a location of its own, beside the folder that its process was started in. */
    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1686")
    @Test
    @DisplayName("an output that names no drive is on the drive of the location of PowerShell, also when its process was started on another")
    void theLocationOfPowerShellNamesTheDrive() throws Exception {
        List<Path> others = Stream.of(File.listRoots()).map(File::toPath)
                .filter(root -> !Objects.equals(root, tmp.toAbsolutePath().getRoot()) && Files.isReadable(root)).toList();
        assumeTrue(!others.isEmpty(), "this host has one drive");
        Path stale = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        Path script = Files.writeString(tmp.resolve("elsewhere.ps1"), """
                param([string]$Wrapper, [string]$Location, [string]$Manifest)
                function Skip-Maven { $global:LASTEXITCODE = 0 }
                Set-Location -LiteralPath $Location
                & $Wrapper -ManifestOut $Manifest -Maven Skip-Maven
                exit $LASTEXITCODE
                """, StandardCharsets.UTF_8);
        MavenWrapper wrapper = MavenWrapper.POWERSHELL;

        MavenWrapper.Run run = wrapper.start(others.getFirst(), tmp.resolve("elsewhere.out"), Stream.concat(wrapper.shell().stream(),
                Stream.of(script.toString(), wrapper.script().toString(), tmp.toString(), withoutDrive(stale))).toList(), Map.of());

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isNotZero();
        assertThat(run.output()).contains("expected manifest output was not created");
        assertThat(stale).doesNotExist();
    }

    /** The absolute path from the separator of its root on. */
    private static String withoutDrive(Path path) {
        return path.toString().substring(path.getRoot().toString().length() - 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1612")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("a relative output of a run in a plain folder is written there")
    void aRelativeOutputInAPlainFolderIsWritten(MavenWrapper wrapper) throws Exception {
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);

        Run run = run(wrapper, tmp, "manifest.ndjson", "results.ndjson", true, 0);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isZero();
        assertThat(manifest).hasContent(FRESH);
        assertThat(tmp.resolve("results.ndjson")).hasContent(FRESH);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1613")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("a UNC or device path and a path with white space at an edge are refused as they are given, and the other output stays")
    void anOutputWithAWrongTextIsRefused(MavenWrapper wrapper) throws Exception {
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        String good = wrapper.text(tmp.resolve("results.ndjson"));
        Map<String, List<String>> wrong = Map.of(
                "is a UNC or device path", List.of("\\\\host.invalid\\share\\r.ndjson", "//host.invalid/share/r.ndjson",
                        "\\/host.invalid/share/r.ndjson", "/\\host.invalid/share/r.ndjson", "//?/C:/r.ndjson", "/??/C:/r.ndjson"),
                "white space or a control character", List.of(" " + good, good + " ", "\t" + good));

        for (Map.Entry<String, List<String>> refusal : wrong.entrySet()) {
            for (String results : refusal.getValue()) {
                Run run = run(wrapper, tmp, wrapper.text(manifest), results, true, 0);

                assertThat(run.exit()).as("exit of the wrapper for '%s':%n%s", results, run.output()).isNotZero();
                assertThat(run.output()).contains(refusal.getKey());
                assertThat(run.mavenRan()).isFalse();
                assertThat(manifest).hasContent(STALE);
            }
        }
    }

    /**
     * One shell runs the wrapper on every path, each time with a function in the place of Maven, for a start of a shell takes most
     * of the time. A path stands in the script as the numbers of its characters or bytes: no console and no command line changes it.
     */
    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1658")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("the wrapper refuses every path of the shared vectors that the adapter refuses before it deletes a file, and takes the "
            + "others")
    void thePathsOfTheVectorsAreJudgedAsTheAdapterDoes(MavenWrapper wrapper) throws Exception {
        JsonNode vectors = JsonMapper.builder().build().readTree(Files.readString(
                Path.of(System.getProperty("veridger.repo.root"), "adapters/contract/manifest-vectors.json"), StandardCharsets.UTF_8))
                .required("givenPaths");
        List<String> refused = paths(vectors.required("refused"));
        List<String> paths = Stream.concat(refused.stream(), paths(vectors.required("accepted")).stream()).toList();
        Path script = tmp.resolve("every-path" + (wrapper == MavenWrapper.POSIX ? ".sh" : ".ps1"));
        Files.writeString(script, wrapper == MavenWrapper.POSIX ? posixCalls(paths) : powerShellCalls(paths), StandardCharsets.UTF_8);
        Path folder = Files.createDirectory(tmp.resolve("run"));
        Path other = tmp.resolve("other.ndjson");

        MavenWrapper.Run run = wrapper.start(folder, tmp.resolve("every-path.out"), Stream.concat(wrapper.shell().stream(),
                Stream.of(wrapper.text(script), wrapper.text(wrapper.script()), wrapper.text(other))).toList(), Map.of());

        List<String> expected = paths.stream().map(path -> refused.contains(path) ? "refused, kept" : "ran, gone").toList();
        List<String> seen = run.output().lines().filter(line -> line.startsWith("SEEN ")).map(line -> line.substring(5)).toList();
        assertThat(seen).as("whether Maven ran and the file of the other output, for %s:%n%s", paths, run.output()).isEqualTo(expected);
    }

    /** The paths that a command line can hold: none has the character NUL. */
    private static List<String> paths(JsonNode texts) {
        List<String> paths = texts.valueStream().map(JsonNode::asString).filter(path -> path.indexOf('\0') < 0).toList();
        assertThat(paths).isNotEmpty();
        return paths;
    }

    private static String posixCalls(List<String> paths) {
        // the x keeps a line break at the end, which a command substitution takes away
        return paths.stream().map(path -> {
            StringBuilder octal = new StringBuilder();
            for (byte unit : path.getBytes(StandardCharsets.UTF_8)) {
                octal.append("\\%03o".formatted(unit & 0xFF));
            }
            return "check '" + octal + "x'\n";
        }).collect(Collectors.joining("", """
                wrapper="$1"
                other="$2"
                stand_in() { echo "MAVEN RAN"; }
                check() {
                  path="$(printf "$1")"
                  path="${path%x}"
                  echo stale > "$other"
                  said="$( (set -- "--manifest-out=$path" "--results-out=$other" --mvn=stand_in; . "$wrapper") 2>&1)"
                  case "$said" in *"MAVEN RAN"*) maven=ran ;; *) maven=refused ;; esac
                  if [ -f "$other" ]; then echo "SEEN $maven, kept"; else echo "SEEN $maven, gone"; fi
                  echo "$said"
                }
                """, ""));
    }

    private static String powerShellCalls(List<String> paths) {
        return paths.stream().map(path -> "Check (-join [char[]](%s))\n".formatted(
                path.chars().mapToObj(Integer::toString).collect(Collectors.joining(",")))).collect(Collectors.joining("", """
                param([string]$Wrapper, [string]$Other)
                function Skip-Maven { $global:maven = 'ran'; $global:LASTEXITCODE = 0 }
                function Check([string]$Path) {
                    Set-Content -LiteralPath $Other -Value stale
                    $global:maven = 'refused'
                    $said = ''
                    try { & $Wrapper -ManifestOut $Path -ResultsOut $Other -Maven Skip-Maven } catch { $said = $_.Exception.Message }
                    $file = if (Test-Path -LiteralPath $Other) { 'kept' } else { 'gone' }
                    "SEEN $global:maven, $file"
                    $said
                }
                """, ""));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1659")
    @ParameterizedTest
    @EnumSource(MavenWrapper.class)
    @DisplayName("an output whose path steps out of a file, or goes on after a link with a separator, is refused before Maven runs")
    void anOutputThroughAFileIsRefused(MavenWrapper wrapper) throws Exception {
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        Path folder = Files.createDirectory(tmp.resolve("kept"));
        Path link = tmp.resolve("link");
        DirectoryLinks.createDirectoryLink(link, folder);
        Files.writeString(tmp.resolve("file"), "kept", StandardCharsets.UTF_8);

        for (Map.Entry<String, String> refused : Map.of("file/../manifest.ndjson", "goes through a file",
                "link/", "goes through a link").entrySet()) {
            Run run = run(wrapper, tmp, refused.getKey(), wrapper.text(tmp.resolve("results.ndjson")), true, 0);

            assertThat(run.exit()).as("exit of the wrapper for %s:%n%s", refused.getKey(), run.output()).isNotZero();
            assertThat(run.output()).contains(refused.getValue());
            assertThat(run.mavenRan()).isFalse();
            assertThat(manifest).hasContent(STALE);
            assertThat(link).isDirectory();
        }
    }

    /** A socket is a reparse point of Windows that is no symbolic link and no junction: PowerShell names no link type for it. */
    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1705")
    @Test
    @DisplayName("an output below a reparse point that PowerShell names no link type for is refused as below a link")
    void anOutputBelowAReparsePointWithoutALinkTypeIsRefused() throws Exception {
        assumeTrue(HostShells.hasCmdExe(), "only Windows has reparse points");
        Path socket = tmp.resolve("s");
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));

            Run run = run(MavenWrapper.POWERSHELL, socket.resolve("manifest.ndjson"), tmp.resolve("results.ndjson"), true, 0);

            assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isNotZero();
            assertThat(run.output()).contains("goes through a link");
            assertThat(run.mavenRan()).isFalse();
        }
    }

    /** The links to a folder that this host has: a junction beside the usual one where cmd.exe makes it. */
    private List<Path> links(Path folder) throws IOException, InterruptedException {
        List<Path> links = new ArrayList<>(List.of(tmp.resolve("link")));
        DirectoryLinks.createDirectoryLink(links.getFirst(), folder);
        Optional<Path> cmdExe = HostShells.findCmdExe();
        if (cmdExe.isPresent()) {
            Path junction = tmp.resolve("junction");
            Process process = new ProcessBuilder(cmdExe.get().toString(), "/d", "/c", "mklink", "/J", junction.toString(),
                    folder.toString()).redirectErrorStream(true).start();
            String printed;
            try (var reader = process.inputReader()) {
                printed = reader.lines().collect(Collectors.joining("\n"));
            }
            assertThat(process.waitFor()).as("exit of mklink /J: %s", printed).isZero();
            links.add(junction);
        }
        return links;
    }

    private Run run(MavenWrapper wrapper, Path manifest, Path results, boolean write, int exit)
            throws IOException, InterruptedException, URISyntaxException {
        return run(wrapper, tmp, wrapper.text(manifest), wrapper.text(results), write, exit);
    }

    /** Runs the wrapper in {@code directory}, which PWD names as a shell that changed to it does. */
    private Run run(MavenWrapper wrapper, Path directory, String manifest, String results, boolean write, int exit)
            throws IOException, InterruptedException, URISyntaxException {
        return run(wrapper, directory, manifest, results, write ? "1" : "0", exit);
    }

    private Run run(MavenWrapper wrapper, Path directory, String manifest, String results, String write, int exit)
            throws IOException, InterruptedException, URISyntaxException {
        Path log = tmp.resolve("maven-args.txt");
        Map<String, String> settings = Map.of("VERIDGER_FAKE_LOG", log.toString(), "VERIDGER_FAKE_WRITE", write,
                "VERIDGER_FAKE_RC", Integer.toString(exit), "PWD", directory.toString());
        MavenWrapper.Run run = wrapper.run(directory, tmp.resolve("wrapper.out"), launcher(wrapper), manifest, results, settings,
                "-Pveridger-tests");
        return new Run(run.exit(), run.output(), Files.exists(log));
    }

    /**
     * A command that starts the stand-in for Maven with the arguments it is given: a batch file where cmd.exe runs the
     * PowerShell wrapper's Maven, else a POSIX script.
     */
    private Path launcher(MavenWrapper wrapper) throws IOException, URISyntaxException {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        // the stand-in needs the classes of the test and, for the link it may leave, those of the test platform
        Path classes = codeOf(FakeMaven.class);
        Path platform = codeOf(DirectoryLinks.class);
        if (wrapper.startsBatchFiles()) {
            return Files.writeString(tmp.resolve("fake-mvn.cmd"), "@\"%s\" -cp \"%s%s%s\" %s %%*\r\n"
                    .formatted(java, classes, File.pathSeparator, platform, FakeMaven.class.getName()), StandardCharsets.UTF_8);
        }
        Path script = Files.writeString(tmp.resolve("fake-mvn"), "#!/bin/sh\nexec \"%s\" -cp \"%s%s%s\" '%s' \"$@\"\n"
                .formatted(MavenWrapper.slashes(java), MavenWrapper.slashes(classes), File.pathSeparator,
                        MavenWrapper.slashes(platform), FakeMaven.class.getName()),
                StandardCharsets.UTF_8);
        PosixFileAttributeView posix = posixView(script);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString("rwx------"));
        }
        return script;
    }

    /** The folder or jar that holds a class. */
    private static Path codeOf(Class<?> type) throws URISyntaxException {
        return Path.of(Objects.requireNonNull(type.getProtectionDomain().getCodeSource()).getLocation().toURI());
    }

    @NullUnmarked
    private static @Nullable PosixFileAttributeView posixView(Path path) {
        return Files.getFileAttributeView(path, PosixFileAttributeView.class);
    }
}
