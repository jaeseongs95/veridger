// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.HostShells;

/**
 * A wrapper of adapters/maven and the shell that runs it. A host without the shell fails the test, for the wrapper would go
 * unchecked.
 */
enum MavenWrapper {
    POSIX {
        @Override
        List<String> command(Path maven, String manifest, String results) {
            return Stream.concat(shell().stream(), Stream.of(slashes(script()), "--manifest-out=" + manifest,
                    "--results-out=" + results, "--mvn=" + slashes(maven), "--")).toList();
        }

        @Override
        List<String> shell() {
            return List.of(posixShell().toString());
        }

        @Override
        Path script() {
            return MavenWrapper.script("veridger-maven.sh");
        }

        @Override
        String text(Path output) {
            return slashes(output);
        }

        @Override
        boolean seesTheLinkOfItsFolder() {
            return true;
        }

        /** The tools that the script calls (rm) are next to the shell, which a Windows PATH need not name. */
        @Override
        void prepare(Map<String, String> environment) {
            Path shellDir = posixShell().toAbsolutePath().getParent();
            if (shellDir != null) {
                String pathKey = environment.keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElse("PATH");
                String current = environment.getOrDefault(pathKey, "");
                environment.put(pathKey, current.isEmpty() ? shellDir.toString() : shellDir + File.pathSeparator + current);
            }
        }

        @Override
        Charset outputCharset() {
            return StandardCharsets.UTF_8;
        }

        @Override
        boolean startsBatchFiles() {
            return false;
        }
    },
    POWERSHELL {
        @Override
        List<String> command(Path maven, String manifest, String results) {
            return Stream.concat(shell().stream(), Stream.of(script().toString(), "-ManifestOut", manifest, "-ResultsOut", results,
                    "-Maven", maven.toString())).toList();
        }

        @Override
        List<String> shell() {
            return List.of(powerShell().toString(), "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File");
        }

        @Override
        Path script() {
            return MavenWrapper.script("veridger-maven.ps1");
        }

        @Override
        String text(Path output) {
            return output.toString();
        }

        @Override
        void prepare(Map<String, String> environment) {
            // PowerShell needs nothing: the script calls no other tool than Maven.
        }

        @Override
        Charset outputCharset() {
            return Charset.forName(System.getProperty("native.encoding", StandardCharsets.UTF_8.name()));
        }

        @Override
        boolean startsBatchFiles() {
            return HostShells.hasCmdExe();
        }

        /** Only Windows starts a process in a folder under the name that was given; a POSIX system resolves it. */
        @Override
        boolean seesTheLinkOfItsFolder() {
            return HostShells.hasCmdExe();
        }
    };

    private static final long RUN_MINUTES = 5;

    /** How a wrapper ended, and all it wrote to the console. */
    record Run(int exit, String output) {
    }

    /** The shell with the options that run a script file; the file and its arguments follow. */
    abstract List<String> shell();

    /** The command up to the arguments for Maven. */
    abstract List<String> command(Path maven, String manifest, String results);

    /** The wrapper itself. */
    abstract Path script();

    /** An output as it is named on the command line. */
    abstract String text(Path output);

    /** Whether the wrapper is told a folder that it was started in by the name with the link, as a person entered it. */
    abstract boolean seesTheLinkOfItsFolder();

    abstract void prepare(Map<String, String> environment);

    abstract Charset outputCharset();

    /** Whether the Maven that this wrapper starts is a batch file ({@code mvn.cmd}) on this host, else it is a POSIX script. */
    abstract boolean startsBatchFiles();

    /** Runs the wrapper in {@code directory} with the given Maven; the console output is kept in {@code console}. */
    final Run run(Path directory, Path console, Path maven, Path manifest, Path results, Map<String, String> settings,
            String... mavenArguments) throws IOException, InterruptedException {
        return run(directory, console, maven, text(manifest), text(results), settings, mavenArguments);
    }

    /** The same with the outputs written as they are given, also those that no {@link Path} can hold. */
    final Run run(Path directory, Path console, Path maven, String manifest, String results, Map<String, String> settings,
            String... mavenArguments) throws IOException, InterruptedException {
        return start(directory, console,
                Stream.concat(command(maven, manifest, results).stream(), Stream.of(mavenArguments)).toList(), settings);
    }

    /** Runs a command of the shell in {@code directory}. */
    final Run start(Path directory, Path console, List<String> command, Map<String, String> settings)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(console.toFile());
        prepare(builder.environment());
        ChildEnvironment.putAll(builder.environment(), settings);
        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(builder);
            if (!process.waitFor(RUN_MINUTES, TimeUnit.MINUTES)) {
                throw new AssertionError("the wrapper did not end in " + RUN_MINUTES + " minutes:\n"
                        + Files.readString(console, outputCharset()));
            }
            return new Run(process.exitValue(), Files.readString(console, outputCharset()));
        }
    }

    private static Path script(String name) {
        return Path.of(System.getProperty("veridger.repo.root"), "adapters", "maven", name);
    }

    /** The POSIX shell of the host, looked for once: the last place to look asks a git process. */
    private static final class PosixShell {

        static final List<Path> FOUND = HostShells.findPosixShell().or(() -> HostShells.findOnPath("sh"))
                .or(MavenWrapper::gitShell).stream().toList();
    }

    /** sh: /bin/sh, else the one on PATH, else the one of the Git installation that runs this build's repository. */
    private static Path posixShell() {
        return PosixShell.FOUND.stream().findFirst()
                .orElseThrow(() -> new AssertionError("no POSIX sh on this host: the POSIX wrapper cannot be checked"));
    }

    /** PowerShell 7 (pwsh), else Windows PowerShell. */
    private static Path powerShell() {
        return HostShells.findOnPath("pwsh").or(HostShells::findPowerShellExe)
                .orElseThrow(() -> new AssertionError("no PowerShell on this host: the PowerShell wrapper cannot be checked"));
    }

    /** The sh.exe of a Git for Windows installation, found from git's exec path (…/mingw64/libexec/git-core). */
    private static Optional<Path> gitShell() {
        Optional<Path> git = HostShells.findOnPath("git");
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

    static String slashes(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }
}
