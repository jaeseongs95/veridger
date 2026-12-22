// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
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
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.testing.DirectoryLinks;

/**
 * The Maven wrappers (adapters/maven) run with a stand-in for Maven that writes the named files or not, and ends as told: a
 * file of an earlier run never passes for the files of this run, a failing Maven passes its exit value on, and a folder in
 * the place of an output is refused before Maven runs. The POSIX wrapper runs under sh and the PowerShell wrapper under
 * PowerShell; a host without the shell fails the test, for the wrapper would go unchecked.
 */
class MavenWrapperProcessTest {

    private static final Path REPOSITORY = Path.of(System.getProperty("veridger.repo.root"));
    private static final long RUN_MINUTES = 2;
    private static final String FRESH = "fresh";
    private static final String STALE = "STALE-OLD";

    @TempDir
    Path tmp;

    /** The stand-in for Maven: records its arguments, writes the named outputs when told to, and ends with the exit given. */
    static final class FakeMaven {
        private FakeMaven() {
        }

        static void main(String[] args) throws IOException {
            Files.writeString(Path.of(System.getenv("VERIDGER_FAKE_LOG")), String.join("\n", args), StandardCharsets.UTF_8);
            if ("1".equals(System.getenv("VERIDGER_FAKE_WRITE"))) {
                for (String arg : args) {
                    if (arg.startsWith("-Dveridger.manifest.out=") || arg.startsWith("-Dveridger.results.out=")) {
                        Files.writeString(Path.of(arg.substring(arg.indexOf('=') + 1)), FRESH, StandardCharsets.UTF_8);
                    }
                }
            }
            System.exit(Integer.parseInt(System.getenv("VERIDGER_FAKE_RC")));
        }
    }

    /** A wrapper and how it is started with the outputs and the stand-in for Maven. */
    enum Wrapper {
        POSIX {
            @Override
            List<String> command(Path launcher, Path manifest, Path results) {
                return List.of(posixShell().toString(), slashes(REPOSITORY.resolve("adapters/maven/veridger-maven.sh")),
                        "--manifest-out=" + slashes(manifest), "--results-out=" + slashes(results),
                        "--mvn=" + slashes(launcher), "--", "-Pveridger-tests");
            }
        },
        POWERSHELL {
            @Override
            List<String> command(Path launcher, Path manifest, Path results) {
                return List.of(powerShell().toString(), "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                        "-File", REPOSITORY.resolve("adapters/maven/veridger-maven.ps1").toString(),
                        "-ManifestOut", manifest.toString(), "-ResultsOut", results.toString(),
                        "-Maven", launcher.toString(), "-Pveridger-tests");
            }
        };

        abstract List<String> command(Path launcher, Path manifest, Path results);
    }

    private record Run(int exit, String output, boolean mavenRan) {
    }

    @ParameterizedTest
    @EnumSource(Wrapper.class)
    @DisplayName("a Maven run that writes no file fails the wrapper and leaves no file of an earlier run")
    void anEarlierRunNeverPassesForThisOne(Wrapper wrapper) throws Exception {
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        Path results = Files.writeString(tmp.resolve("results.ndjson"), STALE, StandardCharsets.UTF_8);

        Run run = run(wrapper, manifest, results, false, 0);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isNotZero();
        assertThat(run.output()).contains("expected manifest output was not created");
        assertThat(manifest).doesNotExist();
        assertThat(results).doesNotExist();
    }

    @ParameterizedTest
    @EnumSource(Wrapper.class)
    @DisplayName("a Maven run that writes both files passes, with the files of this run in place of the earlier ones")
    void aRunThatWritesBothFilesPasses(Wrapper wrapper) throws Exception {
        Path manifest = Files.writeString(tmp.resolve("manifest.ndjson"), STALE, StandardCharsets.UTF_8);
        Path results = tmp.resolve("results.ndjson");

        Run run = run(wrapper, manifest, results, true, 0);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isZero();
        assertThat(manifest).hasContent(FRESH);
        assertThat(results).hasContent(FRESH);
        assertThat(Files.readString(tmp.resolve("maven-args.txt"), StandardCharsets.UTF_8).lines())
                .contains("test", "-Pveridger-tests", "-Dveridger.tool.name=veridger-maven-adapter");
    }

    @ParameterizedTest
    @EnumSource(Wrapper.class)
    @DisplayName("a failing Maven run ends the wrapper with the exit value of Maven")
    void aFailingMavenPassesItsExitOn(Wrapper wrapper) throws Exception {
        Run run = run(wrapper, tmp.resolve("manifest.ndjson"), tmp.resolve("results.ndjson"), true, 3);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isEqualTo(3);
    }

    @ParameterizedTest
    @EnumSource(Wrapper.class)
    @DisplayName("a folder in the place of an output is refused before Maven runs")
    void aFolderInPlaceOfAnOutputIsRefused(Wrapper wrapper) throws Exception {
        Path folder = Files.createDirectory(tmp.resolve("manifest.ndjson"));

        Run run = run(wrapper, folder, tmp.resolve("results.ndjson"), true, 0);

        assertThat(run.exit()).as("exit of the wrapper:%n%s", run.output()).isNotZero();
        assertThat(run.output()).contains("the output path is a directory");
        assertThat(run.mavenRan()).isFalse();
        assertThat(folder).isDirectory();
    }

    @ParameterizedTest
    @EnumSource(Wrapper.class)
    @DisplayName("an output that is a link to a folder with files, or whose target is gone, is replaced itself; the folder keeps its files")
    void aLinkInPlaceOfAnOutputIsRemovedItself(Wrapper wrapper) throws Exception {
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

    private Run run(Wrapper wrapper, Path manifest, Path results, boolean write, int exit)
            throws IOException, InterruptedException, URISyntaxException {
        Path log = tmp.resolve("maven-args.txt");
        ProcessBuilder builder = new ProcessBuilder(wrapper.command(launcher(wrapper), manifest, results))
                .directory(tmp.toFile()).redirectErrorStream(true).redirectOutput(tmp.resolve("wrapper.out").toFile());
        Map<String, String> environment = builder.environment();
        if (wrapper == Wrapper.POSIX) {
            Path shellDir = posixShell().toAbsolutePath().getParent();
            if (shellDir != null) {
                String pathKey = environment.keySet().stream().filter(k -> k.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
                String current = environment.getOrDefault(pathKey, "");
                environment.put(pathKey, current.isEmpty() ? shellDir.toString() : shellDir + File.pathSeparator + current);
            }
        }
        environment.put("VERIDGER_FAKE_LOG", log.toString());
        environment.put("VERIDGER_FAKE_WRITE", write ? "1" : "0");
        environment.put("VERIDGER_FAKE_RC", Integer.toString(exit));
        Process process = builder.start();
        if (!process.waitFor(RUN_MINUTES, TimeUnit.MINUTES)) {
            process.destroyForcibly().waitFor();
            throw new AssertionError("the wrapper did not end in " + RUN_MINUTES + " minutes");
        }
        Charset outputCharset = wrapper == Wrapper.POWERSHELL
                ? Charset.forName(System.getProperty("native.encoding", StandardCharsets.UTF_8.name()))
                : StandardCharsets.UTF_8;
        return new Run(process.exitValue(), Files.readString(tmp.resolve("wrapper.out"), outputCharset),
                Files.exists(log));
    }

    /**
     * A command that starts the stand-in for Maven with the arguments it is given: a batch file where cmd.exe runs the
     * PowerShell wrapper's Maven, else a POSIX script.
     */
    private Path launcher(Wrapper wrapper) throws IOException, URISyntaxException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classes = Path.of(Objects.requireNonNull(FakeMaven.class.getProtectionDomain().getCodeSource()).getLocation()
                .toURI()).toString();
        if (wrapper == Wrapper.POWERSHELL && onPath("cmd.exe").isPresent()) {
            return Files.writeString(tmp.resolve("fake-mvn.cmd"), "@\"%s\" -cp \"%s\" %s %%*\r\n"
                    .formatted(java, classes, FakeMaven.class.getName()), StandardCharsets.UTF_8);
        }
        Path script = Files.writeString(tmp.resolve("fake-mvn"), "#!/bin/sh\nexec \"%s\" -cp \"%s\" '%s' \"$@\"\n"
                .formatted(slashesOf(java), slashesOf(classes), FakeMaven.class.getName()), StandardCharsets.UTF_8);
        PosixFileAttributeView posix = posixView(script);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString("rwx------"));
        }
        return script;
    }

    @NullUnmarked
    private static @Nullable PosixFileAttributeView posixView(Path path) {
        return Files.getFileAttributeView(path, PosixFileAttributeView.class);
    }

    /** sh: /bin/sh, else the one on PATH, else the one of the Git installation that runs this build's repository. */
    private static Path posixShell() {
        Path binSh = Path.of("/bin/sh");
        if (Files.isExecutable(binSh)) {
            return binSh;
        }
        return onPath("sh").or(MavenWrapperProcessTest::gitShell)
                .orElseThrow(() -> new AssertionError("no POSIX sh on this host: the POSIX wrapper cannot be checked"));
    }

    /** PowerShell 7 (pwsh), else Windows PowerShell. */
    private static Path powerShell() {
        return onPath("pwsh").or(() -> onPath("powershell"))
                .orElseThrow(() -> new AssertionError("no PowerShell on this host: the PowerShell wrapper cannot be checked"));
    }

    /** The sh.exe of a Git for Windows installation, found from git's exec path (…/mingw64/libexec/git-core). */
    private static Optional<Path> gitShell() {
        Optional<Path> git = onPath("git");
        if (git.isEmpty()) {
            return Optional.empty();
        }
        try {
            Process process = new ProcessBuilder(git.get().toString(), "--exec-path").redirectErrorStream(true).start();
            String execPath = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            if (!process.waitFor(RUN_MINUTES, TimeUnit.MINUTES) || process.exitValue() != 0 || execPath.isEmpty()) {
                return Optional.empty();
            }
            for (Path dir = Path.of(execPath); dir != null; dir = dir.getParent()) {
                for (String candidate : List.of("usr/bin/sh.exe", "bin/sh.exe")) {
                    if (Files.isExecutable(dir.resolve(candidate))) {
                        return Optional.of(dir.resolve(candidate));
                    }
                }
            }
            return Optional.empty();
        } catch (IOException e) {
            throw new AssertionError("git --exec-path could not run", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while reading git --exec-path", e);
        }
    }

    private static Optional<Path> onPath(String name) {
        String path = System.getenv("PATH");
        if (path == null) {
            return Optional.empty();
        }
        List<Path> candidates = new ArrayList<>();
        for (String dir : path.split(Pattern.quote(File.pathSeparator))) {
            if (!dir.isBlank()) {
                candidates.add(Path.of(dir.strip(), name));
                candidates.add(Path.of(dir.strip(), name + ".exe"));
            }
        }
        return candidates.stream().filter(file -> Files.isRegularFile(file) && Files.isExecutable(file)).findFirst();
    }

    private static String slashes(Path path) {
        return slashesOf(path.toAbsolutePath().toString());
    }

    private static String slashesOf(String path) {
        return path.replace('\\', '/');
    }
}
