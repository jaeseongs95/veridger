// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.HostShells;

/**
 * and on Linux and macOS: {@code deploy/install-hook.sh} run by {@code sh}, with a jar that plays the hook
 * ({@link FakeHookJar}) and the real Java that runs the tests, in a home folder of the test. The registrations with the
 * system must never be made for real: every run puts a {@code systemctl}, a {@code launchctl} and a {@code uname} of the test
 * first on the PATH (the unit file and the agent file are written below the folders of the test), and the tests are skipped
 * on a host that is no POSIX host.
 */
class InstallHookShTest {

    private static final String WHOAMI = "{\"hook_event_name\":\"PreToolUse\",\"session_id\":\"install-smoke\","
            + "\"tool_name\":\"mcp__veridger__ledger_ledger_whoami\",\"tool_input\":{}}";
    private static final String AGY_WHOAMI = "{\"conversationId\":\"install-smoke\",\"toolCall\":"
            + "{\"name\":\"mcp:veridger:ledger_whoami\",\"args\":{}}}";

    private record Run(int exit, String output) {
    }

    private static boolean runs(List<String> command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException | InterruptedException unavailable) {
            if (unavailable instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    private static void requirePosix() {
        Assumptions.assumeTrue(HostShells.hasPosixShell(), "needs a POSIX shell");
        Assumptions.assumeTrue(runs(List.of("sh", "-c", "command -v python3 >/dev/null 2>&1 && command -v base64 >/dev/null 2>&1")),
                "needs a POSIX sh with python3 and base64");
    }

    /** The systemd user service is a Linux thing: the tests of it run where sh says Linux. */
    private static void requireLinux() {
        Assumptions.assumeTrue(runs(List.of("sh", "-c", "[ \"$(uname -s)\" = Linux ]")), "needs Linux");
    }

    private static Path script() {
        return Path.of(Objects.requireNonNull(System.getProperty("ledger.docs.root"), "ledger.docs.root is set by the test task"))
                .resolve("deploy/install-hook.sh");
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        assertThat(file.toFile().setExecutable(true)).isTrue();
    }

    /**
     * The folder with the fake service manager and uname of the test; each logs its arguments to a file of the test.
     * Only the capability matching {@code system} is placed on PATH so capability detection picks the expected manager.
     */
    private static Path fakeBin(Path tmp, String system) throws IOException {
        Path bin = Files.createDirectories(tmp.resolve("fakebin"));
        if ("Darwin".equals(system)) {
            write(bin.resolve("launchctl"), "#!/bin/sh\necho \"$*\" >> \"$FAKE_LAUNCHCTL_LOG\"\nexit \"${FAKE_LAUNCHCTL_EXIT:-0}\"\n");
        } else {
            write(bin.resolve("systemctl"), "#!/bin/sh\necho \"$*\" >> \"$FAKE_SYSTEMCTL_LOG\"\nexit \"${FAKE_SYSTEMCTL_EXIT:-0}\"\n");
        }
        write(bin.resolve("uname"), "#!/bin/sh\nif [ \"$1\" = \"-s\" ]; then echo " + system + "; else exec /usr/bin/uname \"$@\"; fi\n");
        return bin;
    }

    private static Map<String, String> environment(Path tmp, Path base, String system) throws IOException {
        Map<String, String> env = new HashMap<>();
        env.put("HOME", base.resolve("home").toString());
        env.put("XDG_DATA_HOME", base.resolve("data").toString());
        env.put("XDG_CONFIG_HOME", base.resolve("config").toString());
        env.put("PATH", fakeBin(tmp, system) + ":" + System.getenv("PATH"));
        env.put("FAKE_SYSTEMCTL_LOG", tmp.resolve("systemctl.log").toString());
        env.put("FAKE_LAUNCHCTL_LOG", tmp.resolve("launchctl.log").toString());
        env.put("FAKE_HOOK_LOG", tmp.resolve("hook-calls.log").toString());
        return env;
    }

    private static Run install(Path tmp, Map<String, String> env, Path java, String... options) throws Exception {
        Path jars = tmp.resolve("jars");
        if (!Files.exists(jars)) {
            FakeHookJar.build(jars);
        }
        List<String> command = new ArrayList<>(List.of("sh", script().toString(), "--version=v4.1.0", "--jars=" + jars,
                "--java=" + java));
        command.addAll(List.of(options));
        ProcessBuilder builder = new ProcessBuilder(command).directory(tmp.toFile())
                .redirectErrorStream(true);
        ChildEnvironment.remove(builder.environment(), ChildEnvironment.JVM_OPTION_VARIABLES);
        ChildEnvironment.putAll(builder.environment(), env);
        Process process = builder.start();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(output).isTrue();
        return new Run(process.exitValue(), output);
    }

    private static Path javaBin() {
        return Path.of(System.getProperty("java.home"), "bin", "java");
    }

    /** A command text, run by {@code sh -c} the way the hosts run it; returns its output. */
    private static Run inSh(String command, String event) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("sh", "-c", command).redirectErrorStream(true);
        Process process = builder.start();
        process.getOutputStream().write(event.getBytes(StandardCharsets.UTF_8));
        process.getOutputStream().close();
        String output;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            output = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        return new Run(process.exitValue(), output);
    }

    private static JsonNode json(Path file) throws IOException {
        return new ObjectMapper().readTree(Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("the commands stored for Codex, Claude Code and Antigravity run in sh -c from paths with a space, an apostrophe, a dollar sign and parentheses, and the installation is verified through them")
    void storedCommandsRunInSh(@TempDir Path tmp) throws Exception {
        requirePosix();
        Path base = Files.createDirectories(tmp.resolve("o'dd $dir (2)"));
        Map<String, String> env = environment(tmp, base, "Linux");

        Run run = install(tmp, env, javaBin(), "--hosts=codex,claude,antigravity");

        assertThat(run.exit()).as(run.output()).isZero();
        Path home = base.resolve("home");
        String[][] hosts = {
                { ".codex/hooks.json", "/hooks/PreToolUse/0/hooks/0/command", WHOAMI, "Y29kZXg6aW5zdGFsbC1zbW9rZQ" },
                { ".claude/settings.json", "/hooks/PreToolUse/0/hooks/0/command", WHOAMI, "Y2xhdWRlOmluc3RhbGwtc21va2U" },
                { ".gemini/config/hooks.json", "/veridger-host-attestation/PreToolUse/0/hooks/0/command", AGY_WHOAMI,
                        "Z2VtaW5pOmluc3RhbGwtc21va2U" } };
        for (String[] host : hosts) {
            String command = json(home.resolve(host[0])).at(host[1]).stringValue();
            Run shell = inSh(command, host[2]);
            assertThat(shell.exit()).as(shell.output() + " the command: " + command).isZero();
            assertThat(shell.output()).contains("\"_hostAttestation\":\"ala5.MTUuMC4w." + host[3] + ".");
        }
        assertThat(Files.readAllLines(tmp.resolve("hook-calls.log"))).contains("stop", "start", "codex", "claude", "antigravity");
    }

    @Test
    @DisplayName("on Linux the installer writes a systemd user service that starts the resident program at login (the paths quoted for systemd: % and $ doubled) and enables it with systemctl --user, and writes it again on an update; RHS-05 the service ends only the process of its command (KillMode=process once, in the section Service), so a start that fails leaves the resident program that is still starting running, and a stop of the service ends the program through ExecStop")
    void linuxUserService(@TempDir Path tmp) throws Exception {
        requirePosix();
        requireLinux();
        Path base = Files.createDirectories(tmp.resolve("base"));
        Path odd = Files.createDirectories(tmp.resolve("j\"a%va $x"));
        Path java = Files.createSymbolicLink(odd.resolve("java"), javaBin());
        Map<String, String> env = environment(tmp, base, "Linux");

        Run run = install(tmp, env, java, "--hosts=claude");

        assertThat(run.exit()).as(run.output()).isZero();
        Path unit = base.resolve("config/systemd/user/veridger-hook-resident.service");
        List<String> lines = Files.readAllLines(unit);
        String words = "\"" + java.toString().replace("\\", "\\\\").replace("\"", "\\\"").replace("%", "%%").replace("$", "$$")
                + "\" \"-XX:+UseSerialGC\" \"-XX:TieredStopAtLevel=1\" \"-XX:-UsePerfData\" \"-Xlog:disable\" \"-jar\" \""
                + base.resolve("data/veridger-hook/4.1.0/ledger-client-hook.jar") + "\"";
        assertThat(lines).contains("[Unit]", "[Service]", "Type=oneshot", "RemainAfterExit=yes", "ExecStart=" + words + " start",
                "ExecStop=" + words + " stop", "[Install]", "WantedBy=default.target");
        assertThat(lines).containsOnlyOnce("KillMode=process");
        assertThat(lines.indexOf("KillMode=process")).as("in the section Service")
                .isGreaterThan(lines.indexOf("[Service]")).isLessThan(lines.indexOf("[Install]"));
        assertThat(Files.readAllLines(tmp.resolve("systemctl.log"))).containsExactly("--user daemon-reload",
                "--user enable veridger-hook-resident.service");
        assertThat(run.output()).contains("registered the systemd user service veridger-hook-resident", "enable-linger");

        Run update = install(tmp, env, java, "--hosts=claude");
        assertThat(update.exit()).as(update.output()).isZero();
        assertThat(Files.readAllLines(tmp.resolve("systemctl.log"))).hasSize(4);
    }

    @Test
    @DisplayName("a registration that fails is a warning and the installation goes on; --no-autostart registers nothing and removes the unit of an earlier installation")
    void failureAndRemoval(@TempDir Path tmp) throws Exception {
        requirePosix();
        requireLinux();
        Path base = Files.createDirectories(tmp.resolve("base"));
        Map<String, String> env = environment(tmp, base, "Linux");
        env.put("FAKE_SYSTEMCTL_EXIT", "1");

        Run failed = install(tmp, env, javaBin(), "--hosts=claude");
        assertThat(failed.exit()).as(failed.output()).isZero();
        assertThat(failed.output()).contains("warning: systemctl --user failed");
        Path unit = base.resolve("config/systemd/user/veridger-hook-resident.service");
        assertThat(unit).exists();

        Files.delete(tmp.resolve("systemctl.log"));
        env.put("FAKE_SYSTEMCTL_EXIT", "0");
        Run removed = install(tmp, env, javaBin(), "--hosts=claude", "--no-autostart");
        assertThat(removed.exit()).as(removed.output()).isZero();
        assertThat(unit).doesNotExist();
        assertThat(Files.readAllLines(tmp.resolve("systemctl.log"))).containsExactly(
                "--user disable veridger-hook-resident.service", "--user daemon-reload");

        Files.delete(tmp.resolve("systemctl.log"));
        Run none = install(tmp, env, javaBin(), "--hosts=claude", "--no-autostart");
        assertThat(none.exit()).as(none.output()).isZero();
        assertThat(tmp.resolve("systemctl.log")).as("nothing to remove, nothing asked").doesNotExist();
    }

    @Test
    @DisplayName("RHS-04 a start that fails stops install-hook.sh with a message that names what was done (the folder of the jars, the configuration file of each host), what was not (the start at login, the ledger-cli command, the smoke test) and what to run (this installer again with the same options); no step after the start runs")
    void rhs04_aFailedStartSaysWhatWasDoneAndWhatToRun(@TempDir Path tmp) throws Exception {
        requirePosix();
        Path base = Files.createDirectories(tmp.resolve("base"));
        Map<String, String> env = environment(tmp, base, "Linux");
        env.put("FAKE_HOOK_START_EXIT", "2");

        Run run = install(tmp, env, javaBin(), "--hosts=codex,claude,antigravity");

        assertThat(run.exit()).as(run.output()).isNotZero();
        Path home = base.resolve("home");
        assertThat(run.output()).contains(
                "ledger: the hook program is not available: the resident hook program did not get ready in time",
                "install-hook.sh: the resident hook program could not be started (exit code 2; the message of the hook is above).",
                "install-hook.sh: done before the failure: the hook jars were installed in " + base.resolve("data/veridger-hook/4.1.0")
                        + ", and the hook was written into the configuration of these hosts:",
                "  codex: " + home.resolve(".codex/hooks.json"),
                "  claude: " + home.resolve(".claude/settings.json"),
                "  antigravity: " + home.resolve(".gemini/config/hooks.json"),
                "install-hook.sh: not done: the start at login, the ledger-cli command and the smoke test.",
                "its log is resident.log in its state folder under ~/.veridger/resident.",
                "install-hook.sh: run this installer again with the same options: it does the remaining steps.");
        assertThat(home.resolve(".codex/hooks.json")).as("the configuration was written before the start").exists();
        assertThat(tmp.resolve("systemctl.log")).as("nothing was registered with systemd").doesNotExist();
        assertThat(Files.readAllLines(tmp.resolve("hook-calls.log"))).as("the smoke test did not run").contains("start")
                .doesNotContain("codex", "claude", "antigravity");
    }

    @Test
    @DisplayName("a host configuration whose \"hooks\" is no object, or whose \"hooks.PreToolUse\" is no array (null stays no value), is refused with a message that names the field; the file stays as it was and no backup is written")
    void aConfigurationWithHooksOfAnotherShapeIsRefused(@TempDir Path tmp) throws Exception {
        requirePosix();
        Path base = Files.createDirectories(tmp.resolve("base"));
        Map<String, String> env = environment(tmp, base, "Linux");
        Path config = Files.createDirectories(base.resolve("home/.codex")).resolve("hooks.json");
        RefusedHookShapes.assertEachIsRefused(config, () -> {
            Run run = install(tmp, env, javaBin(), "--hosts=codex", "--no-autostart");
            return new RefusedHookShapes.Outcome(run.exit(), run.output());
        });
    }

    @Test
    @DisplayName("on macOS the installer writes a launchd agent (RunAtLoad, AbandonProcessGroup, the arguments of the start) and bootstraps it into the gui domain of the user after removing an older one")
    void macAgent(@TempDir Path tmp) throws Exception {
        requirePosix();
        Path base = Files.createDirectories(tmp.resolve("base"));
        Map<String, String> env = environment(tmp, base, "Darwin");

        Run run = install(tmp, env, javaBin(), "--hosts=claude");

        assertThat(run.exit()).as(run.output()).isZero();
        Path plist = base.resolve("home/Library/LaunchAgents/org.veridger.hook-resident.plist");
        var factory = DocumentBuilderFactory.newDefaultInstance();
        var builder = factory.newDocumentBuilder();
        // the DOCTYPE of the plist names the DTD of Apple: an empty one is read in its place, nothing is fetched
        builder.setEntityResolver((_, _) -> new InputSource(new StringReader("")));
        Document document = builder.parse(new ByteArrayInputStream(Files.readAllBytes(plist)));
        NodeList strings = document.getElementsByTagName("string");
        List<String> values = new ArrayList<>();
        for (int i = 0; i < strings.getLength(); i++) {
            values.add(strings.item(i).getTextContent());
        }
        assertThat(values).containsExactly("org.veridger.hook-resident", javaBin().toString(), "-XX:+UseSerialGC",
                "-XX:TieredStopAtLevel=1", "-XX:-UsePerfData", "-Xlog:disable", "-jar",
                base.resolve("data/veridger-hook/4.1.0/ledger-client-hook.jar").toString(), "start");
        String text = Files.readString(plist);
        assertThat(text).contains("<key>RunAtLoad</key><true/>", "<key>AbandonProcessGroup</key><true/>");
        Process idProcess = new ProcessBuilder("id", "-u").start();
        String uid;
        try (BufferedReader idReader = idProcess.inputReader(StandardCharsets.UTF_8)) {
            uid = idReader.readLine().strip();
        }
        assertThat(idProcess.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(Files.readAllLines(tmp.resolve("launchctl.log"))).containsExactly(
                "bootout gui/" + uid + "/org.veridger.hook-resident", "bootstrap gui/" + uid + " " + plist);
        assertThat(tmp.resolve("systemctl.log")).as("macOS has no systemd").doesNotExist();

        Files.delete(tmp.resolve("launchctl.log"));
        Run removed = install(tmp, env, javaBin(), "--hosts=claude", "--no-autostart");
        assertThat(removed.exit()).as(removed.output()).isZero();
        assertThat(plist).doesNotExist();
        assertThat(Files.readAllLines(tmp.resolve("launchctl.log"))).containsExactly(
                "bootout gui/" + uid + "/org.veridger.hook-resident");
    }
}
