// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.veridger.cli.CliCommand;
import org.veridger.cli.deploy.DeployLayout;
import org.veridger.cli.deploy.DeployLayout.Platform;
import org.veridger.cli.deploy.DeployOptions;
import org.veridger.cli.seed.InstallDefaults;
import org.veridger.cli.seed.PackagedSeed;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.InstallerSandbox;

/**
 * Verifies security, backward-compatibility, checksum-verification, and least-privilege updater invariants across the
 * six deployment/installer scripts in {@code deploy/}: server installers ({@code install.sh}, {@code install.cmd}),
 * client hook installers ({@code install-hook.sh}, {@code install-hook.cmd}), and host updaters
 * ({@code veridger-updater.sh}, {@code veridger-updater.cmd}).
 */
class InstallScriptsTest {

    private static final String SH = "deploy/install.sh";
    private static final String CMD = "deploy/install.cmd";
    private static final String HOOK_SH = "deploy/install-hook.sh";
    private static final String HOOK_CMD = "deploy/install-hook.cmd";
    /** A program of Windows that a batch part starts from the system folder it took from cmd.exe (VI_SYS32, VH_SYS32), quoted. */
    private static final java.util.regex.Pattern SYSTEM_PROGRAM = java.util.regex.Pattern.compile(
            "\"%V[IH]_SYS32%\\\\(?:WindowsPowerShell\\\\v1\\.0\\\\powershell|sc|schtasks)\\.exe\"");
    private static final String UPD_SH = "deploy/veridger-updater.sh";
    private static final String UPD_CMD = "deploy/veridger-updater.cmd";

    /** Returns true when a script line passes a secret-bearing {@code --...=} option (excluding {@code ledger.secrets.home/instance}). */
    private static boolean containsSecretOption(String line) {
        int pos = 0;
        while ((pos = line.indexOf("--", pos)) >= 0) {
            int eq = line.indexOf('=', pos + 2);
            if (eq < 0) {
                break;
            }
            String optionName = line.substring(pos + 2, eq).toLowerCase(Locale.ROOT);
            if (optionName.chars().allMatch(c -> (c >= 'a' && c <= 'z') || c == '.' || c == '-')
                    && !"ledger.secrets.home".equals(optionName)
                    && !"ledger.secrets.instance".equals(optionName)
                    && (optionName.contains("password") || optionName.contains("token") || optionName.contains("secret"))) {
                return true;
            }
            pos += 2;
        }
        return false;
    }
    private static final Pattern FORBIDDEN_TOOLS_SH = Pattern.compile(
            "\\b(git|apt|apt-get|yum|dnf|zypper|pip|npm|psql|pg_dump|createuser|createdb|certbot|cloudflared|scp)\\b"
                    // ssh itself is no tool of an installer; ssh-keygen verifies the release signature
                    + "|(?<![\\w-])ssh(?![\\w-])");

    private static String text(String script) {
        return Repository.read(script);
    }

    private static List<String> lines(String script) {
        return text(script).lines().toList();
    }

    private static boolean isComment(String line) {
        return line.strip().startsWith("#");
    }

    private static List<String> shCodeLines(String script) {
        return lines(script).stream().filter(line -> !line.isBlank() && !isComment(line)).toList();
    }

    private static List<String> cmdCodeLines(String script) {
        return lines(script).stream()
                .filter(line -> !line.isBlank() && !line.strip().toLowerCase(Locale.ROOT).startsWith("rem ")
                        && !"@echo off".equalsIgnoreCase(line.strip()))
                .toList();
    }

    @Test
    @DisplayName("INS-027 deploy/ holds exactly the server installers, client hook installers, and host updaters")
    void ins027_deployDirectoryContainsOnlyApprovedScripts() {
        assertThat(Repository.filesDirectlyIn("deploy")).containsExactly(
                "install-hook.cmd", "install-hook.sh", "install.cmd", "install.sh",
                "veridger-updater.cmd", "veridger-updater.sh");
        assertThat(Repository.subdirectories("deploy")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { SH, CMD })
    @DisplayName("INS-021 both server installers cite Spring Boot deployment docs and explain thin delegation")
    void ins021_theHeaderCitesTheDocumentation(String script) {
        String header = String.join("\n", lines(script).stream().limit(25).toList());
        assertThat(header).contains("https://docs.spring.io/spring-boot/how-to/deployment/installing.html")
                .containsIgnoringCase("thin");
    }

    @Test
    @DisplayName("INS-022 install.sh starts with #!/bin/sh, set -eu, umask 022, carries no secret on command lines, and verifies SHA256SUMS on download")
    void ins022_safeShellAndChecksumVerification() {
        List<String> all = lines(SH);
        List<String> code = shCodeLines(SH);

        assertThat(all.getFirst()).isEqualTo("#!/bin/sh");
        assertThat(all).contains("set -eu", "umask 022");
        for (String line : code) {
            assertThat(containsSecretOption(line)).as(line).isFalse();
            assertThat(FORBIDDEN_TOOLS_SH.matcher(line).find()).as(line).isFalse();
            if (line.contains("secret-set") || line.contains("token-generate")) {
                assertThat(line).matches(
                        ".*(secret-set|token-generate) ledger\\.[a-z.-]+( --print| --if-absent| \\$STDIN| --copy-to=ledger\\.[a-z.-]+)*");
            }
        }
        assertThat(text(SH)).contains("SHA256SUMS", "sha256sum", "verify_sha256_entry")
                .doesNotContain("--ignore-missing");
        assertThat(text(SH).toLowerCase(Locale.ROOT)).doesNotContain("cloudflare", "certbot", "nginx");
    }

    @Test
    @DisplayName("INS-025/026 install.sh preserves re-run safety, Java command contract, and option validation before OS changes")
    void ins025_installShContractAndRerunSafety() throws IOException {
        String script = text(SH);
        List<String> code = shCodeLines(SH);
        DeployLayout layout = DeployLayout.linux("x");

        assertThat(script).contains("\nNAME=\n", "\nSVC=$NAME\n", "\nADMIN=$NAME-admin\n",
                "\nLIB=/opt/$NAME\n", "\nETC=/etc/$NAME\n");
        assertThat(layout.serviceUser()).isEqualTo("x");
        assertThat(layout.adminName()).isEqualTo("x-admin");
        assertThat(script).contains(DeployLayout.CLI_JAR);
        assertThat(firstIndex(code, "render-deploy --check")).isLessThan(firstIndex(code, "useradd"));
        assertThat(firstIndex(code, "useradd")).isLessThan(firstIndex(code, "runuser -u \"$SVC\" -- \"$JAVA\" -version"));
        assertThat(firstIndex(code, "runuser -u \"$SVC\" -- \"$JAVA\" -version")).isLessThan(firstIndex(code, "prepare-host"));
        assertThat(code).anySatisfy(l -> assertThat(l).endsWith("|| [ $? = 9 ]"));
        assertThat(script).contains("secret-set ledger.jdbc.password --if-absent $STDIN",
                "token-generate ledger.admin.token --print",
                "token-generate ledger.mcp.token --print --copy-to=ledger.admin.agent-token",
                "host-update init-attachment-key --etc=\"$ETC\" --service-account=\"$SVC\"",
                "host-update provision --lib=\"$LIB\" --etc=\"$ETC\" --driver-jar=\"$DRIVER_JAR\" --pg-dump=\"$PG_DUMP\""
                        + " --owner-account=\"$OWNER\" --jdbc-url=\"$JDBC_URL\" --app-account=\"$APP_ACCOUNT\" $STDIN",
                "setup --owner-account=\"$OWNER\" --app-account=\"$APP_ACCOUNT\" $STDIN",
                "veridger-updater.sh", "PathExists=$ETC/update/request.properties");
        assertThat(firstIndex(code, "driver-register")).isLessThan(firstIndex(code, "init-attachment-key"));
        assertThat(firstIndex(code, "init-attachment-key")).isLessThan(firstIndex(code, "setup --owner-account="));

        Properties usage = usageTexts();
        Set<String> known = new TreeSet<>(Stream.of(CliCommand.values()).map(CliCommand::cliName).toList());
        Pattern call = Pattern.compile("(?<![\\w-])as_svc\\s+(?:--\\S+\\s+)*([a-z][a-z0-9-]+)(.*)");
        for (String line : code) {
            Matcher matcher = call.matcher(line);
            if (matcher.find() && !line.contains("() {")) {
                assertThat(known).as("command in: %s", line).contains(matcher.group(1));
                assertOptionsAreDeclared(line, matcher.group(1), usage);
            }
        }
    }

    @Test
    @DisplayName("INS-034/036/037 install.cmd preserves --stdin, LocalService ACLs, re-run safety, SHA256SUMS verification, and updater registration")
    void ins034_installCmdContractAndChecksumVerification() {
        String script = text(CMD);
        List<String> code = cmdCodeLines(CMD);

        for (String line : code) {
            assertThat(containsSecretOption(line)).as(line).isFalse();
            if (line.contains("secret-set")) {
                assertThat(line).contains(" --if-absent");
            }
        }
        assertThat(script).contains("set \"STDIN=\"",
                "if /i \"%~1\"==\"--stdin\" (", "set \"STDIN=--stdin\"", "shift",
                "set \"ACCOUNT=" + DeployLayout.WINDOWS_SERVICE_ACCOUNT + "\"",
                "--platform=" + Platform.WINDOWS.name().toLowerCase(Locale.ROOT),
                "SHA256SUMS", "Get-FileHash",
                "prepare-host", "driver-register", "setup ", "\"%VI_SYS32%\\sc.exe\" config %%S obj= \"%ACCOUNT%\"",
                "veridger-updater.cmd", "VeridgerUpdater-%NAME%",
                "mcp-check --url=http://127.0.0.1:%MCPPORT%/mcp");
        assertThat(firstIndex(code, "render-deploy --check")).isLessThan(firstIndex(code, "stop /stopwait"));
        assertThat(firstIndex(code, "driver-register")).isLessThan(firstIndex(code, "setup "));
        assertThat(firstIndex(code, "setup ")).isLessThan(firstIndex(code, "\"%VI_SYS32%\\sc.exe\" config"));
    }

    @Test
    @DisplayName("install.cmd and install-hook.cmd batch sections invoke System32 absolute paths instead of bare powershell, sc.exe, or schtasks")
    void ins054_batchSectionsPinSystem32AbsolutePaths() {
        for (var entry : List.of(
                java.util.Map.entry(CMD, "#__VERIDGER_INSTALL_PS__"),
                java.util.Map.entry(HOOK_CMD, "#__VERIDGER_HOOK_PS__"))) {
            String full = text(entry.getKey());
            int marker = full.indexOf(entry.getValue());
            assertThat(marker).as(entry.getKey()).isPositive();
            List<String> batchCode = full.substring(0, marker).lines()
                    .filter(line -> !line.isBlank()
                            && !line.strip().toLowerCase(Locale.ROOT).startsWith("rem ")
                            && !"@echo off".equalsIgnoreCase(line.strip()))
                    .toList();
            for (String line : batchCode) {
                String withoutSystem32 = SYSTEM_PROGRAM.matcher(line).replaceAll("");
                assertThat(withoutSystem32)
                        .as("no bare System32 binary invocation in %s: %s", entry.getKey(), line)
                        .doesNotContainPattern("(?i)(?<![A-Za-z0-9_.-])(powershell(\\.exe)?|sc\\.exe|schtasks(\\.exe)?)(?![A-Za-z0-9_.-])");
            }
        }
        String hookPs = text(HOOK_CMD).substring(text(HOOK_CMD).indexOf("#__VERIDGER_HOOK_PS__"));
        assertThat(hookPs)
                .contains("$schtasksExe = Join-Path ([Environment]::SystemDirectory) 'schtasks.exe'")
                .contains("& $schtasksExe @schtasksArguments")
                .doesNotContain("& schtasks @schtasksArguments");
    }

    @Test
    @DisplayName("install.cmd and install-hook.cmd ignore decoy powershell.cmd in the current working directory")
    void ins055_windowsBatchScriptsIgnorePlantedCwdBinaries(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(org.veridger.testing.HostShells.hasCmdAndPowerShell(),
                "needs Windows cmd.exe and PowerShell");

        java.nio.file.Path root = java.nio.file.Path.of(java.util.Objects.requireNonNull(
                System.getProperty("ledger.docs.root"), "ledger.docs.root is set by the test task"));
        java.nio.file.Path decoyDir = tmp.resolve("cwd");
        java.nio.file.Files.createDirectories(decoyDir);
        java.nio.file.Files.writeString(decoyDir.resolve("powershell.cmd"),
                "@echo off\r\necho PLANTED_CWD_POWERSHELL\r\nexit /b 99\r\n", StandardCharsets.US_ASCII);
        java.nio.file.Files.writeString(decoyDir.resolve("powershell.bat"),
                "@echo off\r\necho PLANTED_CWD_POWERSHELL\r\nexit /b 99\r\n", StandardCharsets.US_ASCII);

        Process installProc = new ProcessBuilder("cmd.exe", "/d", "/c",
                "\"" + root.resolve(CMD) + "\" --java \"" + tmp.resolve("missing\\java.exe") + "\"")
                .directory(decoyDir.toFile()).redirectErrorStream(true).start();
        String installOut;
        try (BufferedReader installProcReader = installProc.inputReader(StandardCharsets.UTF_8)) {
            installOut = installProcReader.lines()
                    .collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(installProc.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)).as(installOut).isTrue();
        assertThat(installProc.exitValue()).as(installOut).isEqualTo(1);
        assertThat(installOut).doesNotContain("PLANTED_CWD_POWERSHELL");

        Process hookProc = new ProcessBuilder("cmd.exe", "/d", "/c",
                "\"" + root.resolve(HOOK_CMD) + "\" --version=invalid-tag")
                .directory(decoyDir.toFile()).redirectErrorStream(true).start();
        String hookOut;
        try (BufferedReader hookProcReader = hookProc.inputReader(StandardCharsets.UTF_8)) {
            hookOut = hookProcReader.lines()
                    .collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(hookProc.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)).as(hookOut).isTrue();
        assertThat(hookProc.exitValue()).as(hookOut).isEqualTo(1);
        assertThat(hookOut).doesNotContain("PLANTED_CWD_POWERSHELL")
                .contains("Invalid --version tag");
    }

    @ParameterizedTest
    @ValueSource(strings = { SH, CMD })
    @DisplayName("SET-052 server installers query install-default for default instance name and ports instead of hardcoding them")
    void set052_defaultsComeFromJava(String script) {
        InstallDefaults defaults = new InstallDefaults(new PackagedSeed());
        String content = text(script);
        assertThat(content).contains("install-default", "instance-name", "mcp-port");
        assertThat(content).doesNotContain("127.0.0.1:" + defaults.mcpPort());
    }

    @Test
    @DisplayName("INS-050 client hook installers verify SHA256SUMS, merge Codex/Claude/Antigravity safely, and run a smoke test")
    void ins050_hookInstallersVerifyChecksumsAndMergeSafely() {
        String sh = text(HOOK_SH);
        String cmd = text(HOOK_CMD);

        assertThat(lines(HOOK_SH).getFirst()).isEqualTo("#!/bin/sh");
        assertThat(sh).contains("set -eu", "SHA256SUMS", "verify_sha256_entry", "ledger-client-hook.jar",
                "ledger-hook-resident.jar", ".codex", ".claude", ".gemini", "veridger-host-attestation",
                "mcp__veridger__ledger_ledger_whoami", "/hooks", "unknown host", "ala5.", "host-key-register")
                .doesNotContain("--ignore-missing");
        assertThat(cmd).contains("SHA256SUMS", "Get-FileHash", "UTF8Encoding", "ledger-client-hook.jar",
                "ledger-hook-resident.jar", ".codex", ".claude", ".gemini", "veridger-host-attestation",
                "mcp__veridger__ledger_ledger_whoami", "/hooks", "Unknown host", "ala5.", "host-key-register")
                .doesNotContain("-AsHashtable");
        // the resident program is a server; the installation starts it (a failed start stops the installation) after the
        // old one is stopped and before the smoke test of the first host
        String startShell = "-jar \"$DEST/ledger-client-hook.jar\" start";
        assertThat(sh).contains(startShell, "could not be started");
        assertThat(sh.indexOf("ledger-client-hook.jar\" stop")).isLessThan(sh.indexOf(startShell));
        assertThat(sh.indexOf(startShell)).isLessThan(sh.indexOf("smoke_hook codex"));
        String startPowerShell = "-jar $jarPath start";
        assertThat(cmd).contains(startPowerShell, "could not be started");
        assertThat(cmd.indexOf("-jar $jarPath stop")).isLessThan(cmd.indexOf(startPowerShell));
        assertThat(cmd.indexOf(startPowerShell)).isLessThan(cmd.indexOf("Test-HookClient 'codex'"));
    }

    @Test
    @DisplayName("INS-051 host updaters isolate staged JARs in private temp dirs, fetch pinned HTTPS SHA256SUMS, reject symlinks, check /healthz, and roll back automatically")
    void ins051_hostUpdatersEnforceVerificationAndRollback() {
        String sh = text(UPD_SH);
        String cmd = text(UPD_CMD);

        assertThat(lines(UPD_SH).getFirst()).isEqualTo("#!/bin/sh");
        assertThat(sh).contains("set -eu", "! -L", "mktemp -d", "chmod 0700", "--proto '=https'", "sha256sum",
                "SHA256SUMS", "backup-", "rollback", "/healthz", "ROLLED_BACK", "SUCCEEDED");
        assertThat(String.join("\n", shCodeLines(UPD_SH))).doesNotContain("chown", "--ignore-missing");
        assertThat(cmd).contains("ReparsePoint", "Get-FileHash", "SHA256SUMS", "UTF8Encoding", "backup-",
                "https://github.com/", "/healthz", "ROLLED_BACK", "SUCCEEDED",
                "\"%VU_SYS32%\\WindowsPowerShell\\v1.0\\powershell.exe\"",
                "Missing pinned Java configuration (.updater-java)", "IsPathRooted($java)")
                .doesNotContain("'java.exe'");
    }

    @Test
    @DisplayName("INS-052 install-hook.cmd executes under real cmd.exe + PowerShell 5.1 with --flag=value, --hosts=a,b, spaces/&/() in --jars, and merges JSON without UTF-8 BOM")
    void ins052_installHookCmdLiveExecution(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(org.veridger.testing.HostShells.hasCmdAndPowerShell(),
                "needs Windows cmd.exe and PowerShell");

        java.nio.file.Path root = java.nio.file.Path.of(java.util.Objects.requireNonNull(
                System.getProperty("ledger.docs.root"), "ledger.docs.root is set by the test task"));
        java.nio.file.Path script = root.resolve("deploy/install-hook.cmd");
        java.nio.file.Path jarsDir = tmp.resolve("my jars & (1)");
        java.nio.file.Path homeDir = tmp.resolve("home");
        java.nio.file.Path localDir = tmp.resolve("local");
        java.nio.file.Files.createDirectories(jarsDir);
        java.nio.file.Files.createDirectories(homeDir.resolve(".codex"));
        java.nio.file.Files.createDirectories(homeDir.resolve(".claude"));
        java.nio.file.Files.createDirectories(homeDir.resolve(".gemini/config"));
        java.nio.file.Files.createDirectories(localDir);
        java.nio.file.Files.writeString(jarsDir.resolve("ledger-client-hook.jar"), "client-jar",
                StandardCharsets.UTF_8);
        java.nio.file.Files.writeString(jarsDir.resolve("ledger-hook-resident.jar"), "resident-jar",
                StandardCharsets.UTF_8);
        java.nio.file.Files.writeString(homeDir.resolve(".codex/hooks.json"),
                "{\"hooks\":{\"PreToolUse\":[{\"matcher\":\"keep\",\"hooks\":[{\"type\":\"command\",\"command\":\"echo keep\"}]}]}}",
                StandardCharsets.UTF_8);
        java.nio.file.Files.writeString(homeDir.resolve(".claude/settings.json"),
                "{\"theme\":\"dark\",\"hooks\":{\"PreToolUse\":null}}", StandardCharsets.UTF_8);
        java.nio.file.Files.writeString(homeDir.resolve(".gemini/config/hooks.json"),
                "{\"keep-me\":{\"enabled\":true}}", StandardCharsets.UTF_8);
        java.nio.file.Path fakeJava = tmp.resolve("fake-java.cmd");
        java.nio.file.Files.writeString(fakeJava,
                "@echo off\r\nset \"client=\"\r\nfor %%A in (%*) do set \"client=%%~A\"\r\n"
                + "if /I \"%client%\"==\"antigravity\" set \"client=gemini\"\r\n"
                // the hook signs: the token is ala5.<version>.<author as unpadded base64url>.<tool>...; the author of the smoke test is
                // <vendor>:install-smoke, and the three vendors give three third parts
                + "if /I \"%client%\"==\"gemini\" (set \"part=Z2VtaW5pOmluc3RhbGwtc21va2U\") else if /I \"%client%\"==\"codex\" (set \"part=Y29kZXg6aW5zdGFsbC1zbW9rZQ\") else set \"part=Y2xhdWRlOmluc3RhbGwtc21va2U\"\r\n"
                + "echo {\"hookSpecificOutput\":{\"updatedInput\":{\"_hostAttestation\":\"ala5.MTUuMC4w.%part%.bGVkZ2VyX3dob2FtaQ.AAAA\"}}}\r\n",
                StandardCharsets.US_ASCII);

        InstallerSandbox sandbox = InstallerSandbox.in(tmp);
        script = sandbox.hookInstaller(script);

        // Case 1: unquoted --flag=value and comma-separated --hosts=codex,claude,antigravity with spaces/&/() in --jars
        java.nio.file.Path runner1 = tmp.resolve("run1.cmd");
        java.nio.file.Files.writeString(runner1, "@echo off\r\nchcp 65001>nul\r\ncall \"" + script
                + "\" --version=v4.1.0 --hosts=codex,claude,antigravity --jars=\"" + jarsDir
                + "\" --java=\"" + fakeJava + "\"\r\n", StandardCharsets.UTF_8);
        ProcessBuilder pb = new ProcessBuilder("cmd.exe", "/d", "/c", runner1.toString()).redirectErrorStream(true);
        ChildEnvironment.put(pb.environment(), "USERPROFILE", homeDir.toString());
        ChildEnvironment.put(pb.environment(), "LOCALAPPDATA", localDir.toString());
        isolateHookInstaller(pb, sandbox, tmp);
        Process proc = pb.start();
        String out;
        try (BufferedReader procReader = proc.inputReader(StandardCharsets.UTF_8)) {
            out = procReader.lines()
                    .collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(proc.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)).as(out).isTrue();
        assertThat(proc.exitValue()).as(out).isZero();
        assertThat(sandbox.calls()).as("the installer registered its task with the schtasks of the test, not with the real one")
                .hasSize(1).first().asString().startsWith("/Create /TN \"Veridger Hook Resident\" /XML ");

        for (String rel : List.of(".codex/hooks.json", ".claude/settings.json", ".gemini/config/hooks.json")) {
            byte[] raw = java.nio.file.Files.readAllBytes(homeDir.resolve(rel));
            assertThat(raw.length >= 3 && (raw[0] & 0xFF) == 0xEF && (raw[1] & 0xFF) == 0xBB && (raw[2] & 0xFF) == 0xBF)
                    .as("no UTF-8 BOM in %s", rel).isFalse();
        }
        String codex = java.nio.file.Files.readString(homeDir.resolve(".codex/hooks.json"), StandardCharsets.UTF_8);
        assertThat(codex).contains("echo keep");
        // Execute the installed command, including its quoting, rather than bypassing it with & $java.
        var codexDocument = new tools.jackson.databind.ObjectMapper().readTree(codex);
        String installedCommand = codexDocument.at("/hooks/PreToolUse/1/hooks/0/command").stringValue();
        java.nio.file.Path hookInput = tmp.resolve("hook-input.json");
        java.nio.file.Path hookOutput = tmp.resolve("hook-output.txt");
        java.nio.file.Files.writeString(hookInput,
                "{\"hook_event_name\":\"PreToolUse\",\"session_id\":\"install-smoke\","
                + "\"tool_name\":\"mcp__veridger__ledger_ledger_whoami\",\"tool_input\":{}}",
                StandardCharsets.UTF_8);
        Process installedHook = new ProcessBuilder("cmd.exe", "/d", "/s", "/c", installedCommand)
                .redirectInput(hookInput.toFile()).redirectErrorStream(true)
                .redirectOutput(hookOutput.toFile()).start();
        assertThat(installedHook.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        String hookResult = java.nio.file.Files.readString(hookOutput, StandardCharsets.UTF_8);
        assertThat(installedHook.exitValue()).as(hookResult).isZero();
        assertThat(hookResult).contains("\"_hostAttestation\":\"ala5.MTUuMC4w.Y29kZXg6aW5zdGFsbC1zbW9rZQ.");
        Process powershellHook = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                "-EncodedCommand", java.util.Base64.getEncoder().encodeToString(
                        installedCommand.getBytes(StandardCharsets.UTF_16LE)))
                .redirectInput(hookInput.toFile()).redirectErrorStream(true)
                .redirectOutput(hookOutput.toFile()).start();
        assertThat(powershellHook.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        String powershellResult = java.nio.file.Files.readString(hookOutput, StandardCharsets.UTF_8);
        assertThat(powershellHook.exitValue()).as(powershellResult).isZero();
        assertThat(powershellResult).contains("\"_hostAttestation\":\"ala5.MTUuMC4w.Y29kZXg6aW5zdGFsbC1zbW9rZQ.");
        String systemPowerShellPrefix = java.nio.file.Path.of(System.getenv("SystemRoot"),
                "System32", "WindowsPowerShell", "v1.0", "powershell.exe") + " -NoProfile -NonInteractive -EncodedCommand ";
        String claude = java.nio.file.Files.readString(homeDir.resolve(".claude/settings.json"), StandardCharsets.UTF_8);
        // no Git Bash in this run (isolateHookInstaller): Claude Code runs a command in PowerShell then, so it is the explicit
        // System32 PowerShell invocation and not a quoted path in front
        assertThat(claude).contains("\"theme\":");
        assertThat(new tools.jackson.databind.ObjectMapper().readTree(claude).at("/hooks/PreToolUse/0/hooks/0/command")
                .stringValue()).startsWithIgnoringCase(systemPowerShellPrefix);
        String agy = java.nio.file.Files.readString(homeDir.resolve(".gemini/config/hooks.json"), StandardCharsets.UTF_8);
        assertThat(agy).contains("keep-me", "veridger-host-attestation", "ledger-client-hook.jar\\\" antigravity");

        // Case 2: outer-quoted "--flag=value" form also succeeds
        java.nio.file.Path runner2 = tmp.resolve("run2.cmd");
        java.nio.file.Files.writeString(runner2, "@echo off\r\nchcp 65001>nul\r\ncall \"" + script
                + "\" \"--version=v4.1.0\" \"--hosts=codex\" \"--jars=" + jarsDir
                + "\" \"--java=" + fakeJava + "\"\r\n", StandardCharsets.UTF_8);
        ProcessBuilder pb2 = new ProcessBuilder("cmd.exe", "/d", "/c", runner2.toString()).redirectErrorStream(true);
        ChildEnvironment.put(pb2.environment(), "USERPROFILE", homeDir.toString());
        ChildEnvironment.put(pb2.environment(), "LOCALAPPDATA", localDir.toString());
        isolateHookInstaller(pb2, sandbox, tmp);
        Process proc2 = pb2.start();
        String out2;
        try (BufferedReader proc2Reader = proc2.inputReader(StandardCharsets.UTF_8)) {
            out2 = proc2Reader.lines()
                    .collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(proc2.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)).as(out2).isTrue();
        assertThat(proc2.exitValue()).as(out2).isZero();
        var reinstalled = new tools.jackson.databind.ObjectMapper().readTree(
                java.nio.file.Files.readString(homeDir.resolve(".codex/hooks.json"), StandardCharsets.UTF_8));
        assertThat(reinstalled.at("/hooks/PreToolUse").size()).isEqualTo(2);

        // Case 3: the stored Codex command is a real command line. Its paths hold a space, an apostrophe, a dollar
        // sign and parentheses; Codex runs it in cmd.exe or in PowerShell, and the Java call has to survive both.
        java.nio.file.Path oddRoot = tmp.resolve("o'dd $dir (2)");
        java.nio.file.Path oddJava = oddRoot.resolve("ja va'bin").resolve("fake-java.cmd");
        java.nio.file.Path oddHome = oddRoot.resolve("home");
        java.nio.file.Files.createDirectories(oddJava.getParent());
        java.nio.file.Files.createDirectories(oddHome);
        java.nio.file.Files.copy(fakeJava, oddJava);
        java.nio.file.Path runner3 = tmp.resolve("run3.cmd");
        java.nio.file.Files.writeString(runner3, "@echo off\r\nchcp 65001>nul\r\ncall \"" + script
                + "\" --version=v4.1.0 --hosts=codex --jars=\"" + jarsDir + "\" --java=\"" + oddJava + "\"\r\n",
                StandardCharsets.UTF_8);
        ProcessBuilder pb3 = new ProcessBuilder("cmd.exe", "/d", "/c", runner3.toString()).redirectErrorStream(true);
        ChildEnvironment.put(pb3.environment(), "USERPROFILE", oddHome.toString());
        ChildEnvironment.put(pb3.environment(), "LOCALAPPDATA", oddRoot.resolve("l'ocal $dir").toString());
        isolateHookInstaller(pb3, sandbox, tmp);
        Process proc3 = pb3.start();
        String out3;
        try (BufferedReader proc3Reader = proc3.inputReader(StandardCharsets.UTF_8)) {
            out3 = proc3Reader.lines()
                    .collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(proc3.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)).as(out3).isTrue();
        assertThat(proc3.exitValue()).as(out3).isZero();
        String oddCommand = new tools.jackson.databind.ObjectMapper()
                .readTree(java.nio.file.Files.readString(oddHome.resolve(".codex/hooks.json"), StandardCharsets.UTF_8))
                .at("/hooks/PreToolUse/0/hooks/0/command").stringValue();
        assertThat(oddCommand).as("an explicit System32 PowerShell invocation: no quoted path in front for PowerShell to read as a string")
                .startsWithIgnoringCase(systemPowerShellPrefix).doesNotStartWith("\"");
        for (List<String> shell : List.of(List.of("cmd.exe", "/d", "/s", "/c", oddCommand),
                List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", oddCommand),
                List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand",
                        java.util.Base64.getEncoder().encodeToString(oddCommand.getBytes(StandardCharsets.UTF_16LE))))) {
            Process odd = new ProcessBuilder(shell).redirectInput(hookInput.toFile()).redirectErrorStream(true)
                    .redirectOutput(hookOutput.toFile()).start();
            assertThat(odd.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            String oddResult = java.nio.file.Files.readString(hookOutput, StandardCharsets.UTF_8);
            assertThat(odd.exitValue()).as(shell.getFirst() + ": " + oddResult).isZero();
            assertThat(oddResult).as(shell.getFirst()).contains("\"_hostAttestation\":\"ala5.MTUuMC4w.Y29kZXg6aW5zdGFsbC1zbW9rZQ.");
        }

        // Case 4: a host that is no client of the product is refused before anything is installed
        int registrations = sandbox.calls().size();
        java.nio.file.Path runner4 = tmp.resolve("run4.cmd");
        java.nio.file.Files.writeString(runner4, "@echo off\r\nchcp 65001>nul\r\ncall \"" + script
                + "\" --version=v4.1.0 --hosts=claude,opencode --jars=\"" + jarsDir
                + "\" --java=\"" + fakeJava + "\"\r\n", StandardCharsets.UTF_8);
        ProcessBuilder pb4 = new ProcessBuilder("cmd.exe", "/d", "/c", runner4.toString()).redirectErrorStream(true);
        ChildEnvironment.put(pb4.environment(), "USERPROFILE", tmp.resolve("home4").toString());
        ChildEnvironment.put(pb4.environment(), "LOCALAPPDATA", tmp.resolve("local4").toString());
        isolateHookInstaller(pb4, sandbox, tmp);
        Process proc4 = pb4.start();
        String out4;
        try (BufferedReader proc4Reader = proc4.inputReader(StandardCharsets.UTF_8)) {
            out4 = proc4Reader.lines()
                    .collect(java.util.stream.Collectors.joining("\n"));
        }
        assertThat(proc4.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)).as(out4).isTrue();
        assertThat(proc4.exitValue()).as(out4).isNotZero();
        assertThat(out4).contains("Unknown host: opencode");
        assertThat(sandbox.calls()).as("a refused host reaches no schtasks: only the registrations of the runs before")
                .hasSize(registrations);
        assertThat(tmp.resolve("home4/.claude")).as("no hook configuration is written for a refused host").doesNotExist();
        assertThat(tmp.resolve("local4/Programs")).as("no jar is installed for a refused host").doesNotExist();
    }

    /**
     * What the runs of the hook installer need so that they touch nothing of this machine: the environment of the sandbox (a
     * {@code schtasks.cmd} of the test first on the one PATH variable: the installer registers a Scheduled Task, and a run must never
     * reach the real one), and no Git Bash (the fake Java of these runs is a {@code .cmd} file, which Git Bash cannot run; with no
     * Git Bash Claude Code runs its command in PowerShell, and the installer verifies it there). A variable that names no file is
     * ignored by Claude Code and by the installer, so "no Git Bash" is made by taking the Git of this PC out of the places
     * that the installer searches ({@link GitBashIsolation}); the variable stays, as a user that has a stale one.
     */
    private static void isolateHookInstaller(ProcessBuilder builder, InstallerSandbox sandbox, java.nio.file.Path tmp)
            throws IOException {
        sandbox.apply(builder);
        ChildEnvironment.put(builder.environment(), "CLAUDE_CODE_GIT_BASH_PATH", tmp.resolve("no-git-bash/bash.exe").toString());
        GitBashIsolation.apply(builder, tmp);
    }

    @Test
    @DisplayName("INS-053 install-hook.sh accepts codex, claude, antigravity and gemini only: any other host is refused before anything is installed")
    void ins053_installHookShRefusesUnknownHosts(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp) throws Exception {
        java.nio.file.Path root = java.nio.file.Path.of(java.util.Objects.requireNonNull(
                System.getProperty("ledger.docs.root"), "ledger.docs.root is set by the test task"));
        java.nio.file.Path script = root.resolve(HOOK_SH);
        Process probe;
        try {
            probe = new ProcessBuilder("sh", "-c", "exit 0").start();
        } catch (IOException noShell) {
            org.junit.jupiter.api.Assumptions.abort("needs a POSIX sh");
            return;
        }
        assertThat(probe.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        for (String hosts : List.of("codexx", "claude,cursor", "opencode", "claude, opencode")) {
            ProcessBuilder builder = new ProcessBuilder("sh", script.toString(), "--hosts=" + hosts,
                    "--jars=" + tmp, "--java=" + tmp.resolve("no-java")).redirectErrorStream(true);
            ChildEnvironment.put(builder.environment(), "HOME", tmp.resolve("home").toString());
            ChildEnvironment.put(builder.environment(), "XDG_DATA_HOME", tmp.resolve("data").toString());
            Process process = builder.start();
            String out;
            try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
                out = processReader.lines()
                        .collect(java.util.stream.Collectors.joining("\n"));
            }
            assertThat(process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)).as(out).isTrue();
            assertThat(process.exitValue()).as(hosts + ": " + out).isEqualTo(1);
            assertThat(out).as(hosts).contains("unknown host: ");
        }
        assertThat(tmp.resolve("home")).as("nothing is installed for a refused host").doesNotExist();
        assertThat(tmp.resolve("data")).doesNotExist();
    }

    @Test
    @DisplayName("the guides document --java check timing right after creating the service user")
    void readmeDocumentsJavaCheckTiming() {
        String english = Language.EN.guide().lines().stream().filter(line -> line.startsWith("| `--java=<path>`"))
                .findFirst().orElseThrow();
        assertThat(english).contains("right after it creates the service user and before it makes anything else");
        String korean = Language.KO.guide().lines().stream().filter(line -> line.startsWith("| `--java=<path>`"))
                .findFirst().orElseThrow();
        assertThat(korean).contains("서비스 사용자를 만든 직후, 다른 것을 만들기 전에");
    }

    private static int firstIndex(List<String> lines, String fragment) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(fragment)) {
                return i;
            }
        }
        return -1;
    }

    private static Properties usageTexts() throws IOException {
        Properties bundle = new Properties();
        try (InputStream stream = new ClassPathResource("messages.properties").getInputStream()) {
            bundle.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        return bundle;
    }

    private static void assertOptionsAreDeclared(String line, String command, Properties usage) {
        String text = usage.getProperty(CliCommand.parse(command).orElseThrow().usageKey());
        Matcher option = Pattern.compile("--([a-z][a-z-]*)(?![a-z.-])").matcher(line);
        while (option.find()) {
            assertThat(text).as("--%s in the usage of %s", option.group(1), command).contains("--" + option.group(1));
        }
    }

    @Test
    @DisplayName("Deploy scripts contain zero internal ledger or audit tracking identifiers")
    void deployScriptsContainNoInternalTrackingIds() {
        Pattern internalId = Pattern.compile(
                "(?i)\\b(?:[A-Z][A-Z0-9_]{1,31}-)?(?:I|S|T|D)-\\d{4}\\b|\\b(?:SEC|AUD)-\\d{2,}\\b|\\bWave\\s+\\d+\\b");
        assertThat(internalId.matcher("UTF-8 SHA-256 V31").find()).isFalse();
        assertThat(internalId.matcher("note (I-01" + "24)").find()).isTrue();
        for (String name : Repository.filesDirectlyIn("deploy")) {
            String content = text("deploy/" + name);
            Matcher matcher = internalId.matcher(content);
            assertThat(matcher.find()).as("internal tracking id in deploy/%s: %s", name,
                    matcher.hasMatch() ? matcher.group() : "").isFalse();
        }
    }
}
