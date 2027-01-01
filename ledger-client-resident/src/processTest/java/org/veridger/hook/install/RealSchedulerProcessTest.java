// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.install.HookAutostart.AutostartEntry;
import org.veridger.hook.install.HookAutostart.SchedulerKind;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.Waits;

/**
 * The start at login with the scheduler of the system itself, as the installer registers it. The registration is one of the account
 * that runs the test, where a user can have the real one, so the test runs only on the account of a CI job, which nobody uses.
 */
@VeridgerKind("CLI")
@EnabledIfEnvironmentVariable(named = "CI", matches = "true", disabledReason = "it registers a program in the account that runs it")
@Timeout(value = 180, unit = TimeUnit.SECONDS)
@ResourceLock(RealSchedulerProcessTest.START_AT_LOGIN)
class RealSchedulerProcessTest {

    /** The one start at login of the account, which the tests that change it take in turn. */
    static final String START_AT_LOGIN = "the start at login of the account";

    private static final ThreadFactory READERS = Thread.ofPlatform().daemon().factory();

    @TempDir
    Path temp;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1645")
    @Test
    @DisplayName("the scheduler of the system takes the entry of the installer, runs the start of the program with it, and knows nothing of it after its removal")
    void theSchedulerRunsWhatTheInstallerRegisters() throws Exception {
        Map<String, String> host = new HashMap<>(System.getenv());
        host.put("java.home", System.getProperty("java.home"));
        HookInstallBootstrap.InstallFolders folders = HookInstallBootstrap.folders(host);
        HookInstallEnvironment environment = HookInstallBootstrap.environment(folders,
                HookInstallBootstrap.autostart(folders, READERS), new JarResidentControl(READERS), READERS);
        HookAutostart autostart = environment.autostart();
        SchedulerKind kind = autostart.kind();
        Path folder = Files.createDirectory(temp.toRealPath().resolve("a folder"));
        Path jar = program(folder.resolve("ledger-client-hook.jar"));
        Path unit = kind == SchedulerKind.SYSTEMD_USER ? HookAutostartFiles.writeSystemdUnit(environment.configDir(),
                environment.javaExecutable(), HookInstallWorkflow.JVM_FLAGS, jar) : null;
        AutostartEntry entry = HookAutostartFiles.buildEntry(kind, environment.javaExecutable(), HookInstallWorkflow.JVM_FLAGS, jar,
                folder, unit);
        Path mark = folder.resolve("start");
        try (ChildProcesses started = new ChildProcesses()) {
            try {
                autostart.register(entry);
                assertThat(autostart.isRegistered(entry.name())).isTrue();
                if (kind == SchedulerKind.SCHTASKS) {
                    // systemd starts the service with its registration; a task waits for the next logon, or for this
                    assertThat(SystemHookAutostart.runCommand(List.of("schtasks.exe", "/Run", "/TN", entry.name()),
                            Duration.ofSeconds(30), null, READERS)).returns(0, SystemHookAutostart.CommandOutput::exitCode);
                }
                Waits.untilOrFail("the scheduler runs the start of the program", Duration.ofSeconds(60), () -> Files.exists(mark));
            } finally {
                if (autostart.isRegistered(entry.name())) {
                    autostart.remove(entry.name());
                }
                if (unit != null) {
                    HookAutostartFiles.deleteIfExists(unit);
                }
                if (Files.exists(mark)) {
                    ofMark(mark).ifPresent(started::track);
                }
                // the program holds its jar, on Windows a moment longer than it runs: the folder of the test goes after that
                started.release(folder);
            }
        }
        assertThat(autostart.isRegistered(entry.name())).isFalse();
    }

    /** The process that wrote the mark, while it is there: another one that has its id by now started at another time. */
    private static Optional<ProcessHandle> ofMark(Path mark) throws IOException {
        List<String> written = Files.readAllLines(mark);
        return ProcessHandle.of(Long.parseLong(written.getFirst()))
                .filter(process -> startOf(process).equals(written.getLast()));
    }

    private static String startOf(ProcessHandle process) {
        return process.info().startInstant().map(Instant::toString).orElse("");
    }

    /**
     * A jar in the place of the client hook, whose program leaves its process id and the time of its start beside the jar, in a file
     * with the name of its argument.
     */
    private static Path program(Path jar) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, Marks.class.getName());
        String type = Marks.class.getName().replace('.', '/') + ".class";
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest);
                InputStream code = Objects.requireNonNull(Marks.class.getClassLoader().getResourceAsStream(type))) {
            out.putNextEntry(new JarEntry(type));
            code.transferTo(out);
        }
        return jar;
    }

    static final class Marks {
        static void main(String[] arguments) throws IOException, URISyntaxException {
            Path jar = Path.of(Marks.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            // whoever sees the file reads all of it; the jar holds this class alone, so nothing of the test is called here
            ProcessHandle own = ProcessHandle.current();
            Path written = Files.write(jar.resolveSibling(arguments[0] + ".part"), List.of(Long.toString(own.pid()),
                    own.info().startInstant().map(Instant::toString).orElse("")));
            Files.move(written, jar.resolveSibling(arguments[0]), StandardCopyOption.ATOMIC_MOVE);
        }
    }
}
