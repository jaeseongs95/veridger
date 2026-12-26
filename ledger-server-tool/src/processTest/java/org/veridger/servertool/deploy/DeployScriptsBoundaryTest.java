// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import org.veridger.release.ReleaseOptionVectors;
import org.veridger.release.TestSshSignatures;
import org.veridger.servertool.deploy.DeployScriptSandbox.Check;
import org.veridger.servertool.deploy.DeployScriptSandbox.Result;
import org.veridger.servertool.deploy.DeployScriptSandbox.Shell;
import org.veridger.testing.BroadAccess;
import org.veridger.testing.DirectoryLinks;

/**
 * What the scripts in {@code deploy/} hand to Java and what they refuse, checked by running them in {@link DeployScriptSandbox}.
 * Every test has a sandbox of its own and mostly waits for the script, so the tests run at the same time.
 *
 * <p>Each script has its own copy of the shared functions, and {@code DeployScriptGuardTest} checks that the copies are the same.
 * So a rule for many values is asked of the function itself, all values in one run ({@link DeployScriptSandbox#accepted}), what a
 * shared function does is checked on one script, and each script shows with a value or two that it asks the function.
 */
@Execution(ExecutionMode.CONCURRENT)
@VeridgerKind("CLI")
class DeployScriptsBoundaryTest {

    private static final String TAG = "v1.2.3";

    /** The two installers: the JARs they stage, the one they start, and an option that keeps a run without questions. */
    @RequiredArgsConstructor
    enum Installer {
        SERVER("install", "ledger-server-tool.jar",
                List.of("ledger-cli.jar", "ledger-mcp-server.jar", "ledger-admin-web.jar", "ledger-server-tool.jar"),
                "--non-interactive", "--name"),
        HOOK("install-hook", "ledger-hook-resident.jar",
                List.of("ledger-client-hook.jar", "ledger-hook-resident.jar", "ledger-cli.jar"), "--no-autostart", "--data-dir");

        private final String script;
        private final String startedJar;
        private final List<String> jars;
        private final String flag;
        private final String textOption;
    }

    /**
     * One thing that is wrong with a release: a change of SHA256SUMS before it is signed, or of the folder afterward. The shared
     * reader of the sums finds the first kind; the second meets what each installer does for itself with the files.
     */
    @RequiredArgsConstructor
    enum Fault {
        CHANGED_JAR(text -> text) {
            @Override
            void after(Path folder, Installer installer) throws IOException {
                Files.writeString(folder.resolve(installer.startedJar), "x", StandardOpenOption.APPEND);
            }
        },
        CHANGED_SUMS(text -> text) {
            @Override
            void after(Path folder, Installer installer) throws IOException {
                Files.writeString(folder.resolve("SHA256SUMS"), "\n", StandardOpenOption.APPEND);
            }
        },
        OTHER_KEY(text -> text) {
            @Override
            void after(Path folder, Installer installer) throws IOException {
                KeyPair other = TestSshSignatures.newKey();
                Files.write(folder.resolve("SHA256SUMS.sig"),
                        TestSshSignatures.sign(other, Files.readAllBytes(folder.resolve("SHA256SUMS"))));
            }
        },
        NO_SIGNATURE(text -> text) {
            @Override
            void after(Path folder, Installer installer) throws IOException {
                Files.delete(folder.resolve("SHA256SUMS.sig"));
            }
        },
        NO_SUMS(text -> text) {
            @Override
            void after(Path folder, Installer installer) throws IOException {
                Files.delete(folder.resolve("SHA256SUMS"));
            }
        },
        EMPTY_SUMS(_ -> ""),
        EMPTY_FIRST_LINE(text -> "\n" + text),
        NO_HEADER(text -> text.replace("# veridger-release " + TAG, "# x")),
        INVALID_TAG(text -> text.replace(TAG, "v1.02.3")),
        NO_ENTRIES(text -> text.lines().findFirst().orElseThrow() + "\n"),
        DOUBLE_ENTRIES(text -> text + text.lines().skip(1).map(line -> line + "\n").reduce("", String::concat)),
        ENTRIES_WITH_A_PATH(text -> text.replace("  ledger-", "  ../ledger-")),
        ENTRY_BEHIND_A_CARRIAGE_RETURN_IN_A_COMMENT(text -> text + "# x\r" + "0".repeat(64) + "  other.jar\n");

        private final UnaryOperator<String> sums;

        void after(Path folder, Installer installer) throws IOException {
            assertThat(folder).isDirectory();
        }
    }

    /** The faults that each installer meets in what it does for itself with the files. */
    private static final Set<Fault> FAULTS_OF_THE_FILES = EnumSet.range(Fault.CHANGED_JAR, Fault.NO_SUMS);

    /** The Windows scripts, each with the arguments of a run that starts Java. */
    @RequiredArgsConstructor
    enum WindowsScript {
        SERVER("install", "--home"),
        HOOK("install-hook", "--data-dir"),
        UPDATER("veridger-updater", "--etc");

        private final String script;
        private final String pathOption;

        List<String> arguments(DeployScriptsBoundaryTest test) throws IOException {
            return switch (this) {
                case SERVER -> baseArguments(Installer.SERVER, test.unsignedJars(Installer.SERVER));
                case HOOK -> baseArguments(Installer.HOOK, test.unsignedJars(Installer.HOOK));
                case UPDATER -> test.updaterArguments();
            };
        }
    }

    @TempDir
    Path directory;

    private DeployScriptSandbox sandbox;

    @BeforeEach
    void makeSandbox() throws IOException {
        sandbox = new DeployScriptSandbox(directory);
    }

    static Stream<Arguments> installers() {
        return Arrays.stream(Installer.values())
                .flatMap(installer -> Arrays.stream(Shell.values()).map(shell -> Arguments.of(installer, shell)));
    }

    static Stream<Arguments> faults() {
        return installers().flatMap(pair -> Arrays.stream(Fault.values())
                .filter(fault -> pair.get()[0] == Installer.SERVER || FAULTS_OF_THE_FILES.contains(fault))
                .map(fault -> Arguments.of(pair.get()[0], pair.get()[1], fault)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1485")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("a signed release is handed to Java with its version, only as the version that was asked for, and the exit code is that of Java")
    void signedRelease(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        List<String> base = baseArguments(installer, signedRelease(installer, text -> text));

        Result any = sandbox.run(shell, script, base, Map.of(DeployScriptSandbox.EXIT_CODE, "7"));
        assertThat(any.exitCode()).as(any.output()).isEqualTo(7);
        assertThat(any.arguments()).startsWith(installer.script).contains(installer.flag)
                .anyMatch(argument -> argument.endsWith("=" + TAG));
        if (installer == Installer.SERVER) {
            assertThat(any.timeZone()).isEqualTo("UTC");
        }

        for (String version : List.of(TAG, "latest")) {
            Result asked = sandbox.run(shell, script, with(base, "--version=" + version));
            assertThat(asked.exitCode()).as(asked.output()).isZero();
            assertThat(asked.arguments()).anyMatch(argument -> argument.endsWith("=" + TAG));
        }

        Result other = sandbox.run(shell, script, with(base, "--version=v1.2.4"));
        assertRefused(other);
        assertThat(other.output()).contains("belongs to " + TAG);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1486")
    @ParameterizedTest
    @MethodSource("faults")
    @DisplayName("a release with one fault is refused before Java starts")
    void faultyRelease(Installer installer, Shell shell, Fault fault) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        Path release = signedRelease(installer, fault.sums);
        fault.after(release, installer);

        assertRefused(sandbox.run(shell, script, baseArguments(installer, release)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1643")
    @ParameterizedTest
    @EnumSource(Shell.class)
    @DisplayName("the installer starts ledger-server-tool.jar, and ledger-cli.jar for a release that has no such jar, local or downloaded; a jar that the signed list names and the folder lacks is refused")
    void releaseWithoutTheServerTool(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, Installer.SERVER.script);
        String toolLine = sha256(sandbox.fakeJar()) + "  ledger-server-tool.jar\n";
        Path release = signedRelease(Installer.SERVER, text -> text);
        Files.delete(release.resolve("ledger-server-tool.jar"));
        Result missing = sandbox.run(shell, script, baseArguments(Installer.SERVER, release));
        assertRefused(missing);
        assertThat(missing.output()).contains("ledger-server-tool.jar is missing");

        Path older = signedRelease(Installer.SERVER, text -> {
            assertThat(text).contains(toolLine);
            return text.replace(toolLine, "");
        });
        Result unlisted = sandbox.run(shell, script, baseArguments(Installer.SERVER, older));
        assertRefused(unlisted);
        assertThat(unlisted.output()).contains("SHA256SUMS has no entry for ledger-server-tool.jar");

        Files.delete(older.resolve("ledger-server-tool.jar"));
        serve(older);
        for (List<String> arguments : List.of(baseArguments(Installer.SERVER, older), downloadArguments(Installer.SERVER, TAG))) {
            Result started = sandbox.run(shell, script, arguments);
            assertThat(started.exitCode()).as(started.output()).isZero();
            assertThat(started.arguments()).startsWith("install");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1644")
    @ParameterizedTest
    @EnumSource(Shell.class)
    @DisplayName("the updater runs ledger-server-tool.jar, and ledger-cli.jar in an installation that has no such jar")
    void updaterOfAnInstallationWithoutTheServerTool(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, "veridger-updater");
        List<String> base = updaterArguments();
        Path lib = sandbox.root().resolve("lib");
        Files.writeString(lib.resolve("ledger-cli.jar"), "no jar that Java could start");
        Result tool = sandbox.run(shell, script, base);
        assertThat(tool.exitCode()).as(tool.output()).isZero();
        assertThat(tool.arguments()).startsWith("host-update", "apply");

        Files.move(lib.resolve("ledger-server-tool.jar"), lib.resolve("ledger-cli.jar"), StandardCopyOption.REPLACE_EXISTING);
        Result older = sandbox.run(shell, script, base);
        assertThat(older.exitCode()).as(older.output()).isZero();
        assertThat(older.arguments()).startsWith("host-update", "apply");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1487")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("an installer reads the lines of signed sums by the rule of the Java commands, with both line ends")
    void sumsLines(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        String valid = String.join("\n", ReleaseOptionVectors.VALID_SUMS_LINES) + "\n";
        String sums = "# veridger-release " + TAG + "\n" + "0a".repeat(32) + "  ledger-cli.jar\n";
        List<String> accepted = List.of(sums + valid, (sums + valid).replace("\n", "\r\n"));
        List<String> refused = ReleaseOptionVectors.INVALID_SUMS_LINES.stream().map(line -> sums + line + "\n").toList();

        assertThat(sandbox.accepted(shell, script, Check.SUMS, both(accepted, refused))).isEqualTo(accepted);

        Result windowsLines = sandbox.run(shell, script,
                baseArguments(installer, signedRelease(installer, text -> (text + valid).replace("\n", "\r\n"))));
        assertThat(windowsLines.exitCode()).as(windowsLines.output()).isZero();
        assertThat(windowsLines.arguments()).contains(installer.script);
        Result otherCase = sandbox.run(shell, script,
                baseArguments(installer, signedRelease(installer, text -> text.replace("  ledger-", "  Ledger-"))));
        assertRefused(otherCase);
        assertThat(otherCase.output()).contains("SHA256SUMS has no entry for");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1488")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("a release is downloaded over HTTPS only, with a limit of the time and of the size that fits each file, from the address of its version or of the latest one, and checked like a local one")
    void downloadedRelease(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        serve(signedRelease(installer, text -> text));
        List<String> addresses = new ArrayList<>();
        for (String version : List.of("latest", TAG)) {
            Result result = sandbox.run(shell, script, downloadArguments(installer, version));
            assertThat(result.exitCode()).as(result.output()).isZero();
            assertThat(result.arguments()).contains(installer.script, installer.flag)
                    .anyMatch(argument -> argument.endsWith("=" + TAG));
            String folder = "https://127.0.0.1:1/jaeseongs95/veridger/releases/"
                    + ("latest".equals(version) ? "latest/download/" : "download/" + TAG + "/");
            Stream.concat(Stream.of("SHA256SUMS", "SHA256SUMS.sig"), installer.jars.stream()).map(folder::concat)
                    .forEach(addresses::add);
        }
        assertThat(sandbox.requestedUrls()).isEqualTo(addresses);
        assertThat(sandbox.requests())
                .allMatch(line -> line.contains("--proto =https --proto-redir =https --tlsv1.2 --max-redirs 5 --connect-timeout 15 "));
        assertThat(sandbox.requests()).allMatch(line -> line.contains(limits(installer, line)));

        Result other = sandbox.run(shell, script, downloadArguments(installer, "v1.2.4"));
        assertRefused(other);
        assertThat(other.output()).contains("belongs to " + TAG);

        Path jar = sandbox.served().resolve(installer.startedJar);
        Files.writeString(jar, "x", StandardOpenOption.APPEND);
        assertRefused(sandbox.run(shell, script, downloadArguments(installer, TAG)));
        Files.delete(jar);
        Result absent = sandbox.run(shell, script, downloadArguments(installer, TAG));
        assertRefused(absent);
        assertThat(absent.output()).contains("failed to download " + installer.startedJar);
    }

    /** The most bytes, as the Java commands have them, and the most seconds for the file that the command line names. */
    private static String limits(Installer installer, String line) {
        if (!line.contains(".jar")) {
            return "--max-filesize " + (line.contains("SHA256SUMS.sig") ? 16_384 : 1_048_576) + " --max-time 60 ";
        }
        return "--max-filesize " + (installer == Installer.SERVER ? HostUpdateApplyOptions.MAX_JAR_BYTES : 134_217_728L)
                + " --max-time 1200 ";
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1489")
    @ParameterizedTest
    @EnumSource(Shell.class)
    @DisplayName("the server installer downloads the updater that the sums name, and refuses sums that name it twice")
    void downloadedUpdater(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, Installer.SERVER.script);
        String updater = shell == Shell.CMD ? "veridger-updater.cmd" : "veridger-updater.sh";
        Path file = Files.writeString(sandbox.served().resolve(updater), "updater");
        String entry = sha256(file) + "  " + updater + "\n";

        serve(signedRelease(Installer.SERVER, text -> text + entry));
        Result result = sandbox.run(shell, script, downloadArguments(Installer.SERVER, "latest"));
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.arguments()).anyMatch(argument -> argument.startsWith("--updater=") && argument.endsWith(updater));
        assertThat(sandbox.requests()).last().asString().contains(updater, limits(Installer.SERVER, updater));

        serve(signedRelease(Installer.SERVER, text -> text + entry + entry));
        assertRefused(sandbox.run(shell, script, downloadArguments(Installer.SERVER, "latest")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1490")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("a folder of JARs behind a link, also with a step back from it, is refused")
    void linkedFolder(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        Path link = sandbox.root().resolve("link");
        DirectoryLinks.createDirectoryLink(link, unsignedJars(installer));
        Path jars = Path.of("..", String.valueOf(unsignedJars(installer).getFileName()));

        Result stepBack = sandbox.run(shell, script, baseArguments(installer, link.resolve(jars)));
        assertRefused(stepBack);
        assertThat(stepBack.output()).contains("link");
        if (installer == Installer.SERVER) {
            Result result = sandbox.run(shell, script, baseArguments(installer, link));
            assertRefused(result);
            assertThat(result.output()).contains("link");
            assertThat(sandbox.run(shell, script, baseArguments(installer, sandbox.served().resolve(jars))).exitCode())
                    .as("a step back from a plain folder").isZero();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1491")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("the repository, the version and the paths follow the same rules as in every other entry point")
    void releaseOptions(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        assertThat(sandbox.accepted(shell, script, Check.REPOSITORY,
                both(ReleaseOptionVectors.VALID_REPOSITORIES, ReleaseOptionVectors.INVALID_REPOSITORIES)))
                .isEqualTo(ReleaseOptionVectors.VALID_REPOSITORIES);
        assertThat(sandbox.accepted(shell, script, Check.TAG,
                both(ReleaseOptionVectors.VALID_TAGS, ReleaseOptionVectors.INVALID_TAGS)))
                .isEqualTo(ReleaseOptionVectors.VALID_TAGS);

        List<String> base = baseArguments(installer, unsignedJars(installer));
        Result result = sandbox.run(shell, script, with(base, "--repo=o/.github", "--version=v10.20.30"));
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.arguments()).contains("--repo=o/.github", "--version=v10.20.30");

        List<String> refused = new ArrayList<>(List.of("--repo=owner", "--version=v1.2"));
        if (installer == Installer.HOOK) {
            refused.add("--release-tag=v1.2");
        }
        for (String path : installer == Installer.SERVER ? ReleaseOptionVectors.INVALID_PATHS : List.of("//server/share")) {
            refused.add("--jars=" + path);
            refused.add("--java=" + path);
        }
        for (String option : refused) {
            assertRefused(sandbox.run(shell, script, with(base, option)));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1492")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("an option takes its value after an equals sign or a space; an unknown option and a missing value are refused")
    void optionForms(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        List<String> base = baseArguments(installer, unsignedJars(installer));

        Result spaced = sandbox.run(shell, script, with(base, "--repo", "a/b"));
        assertThat(spaced.exitCode()).as(spaced.output()).isZero();
        assertThat(spaced.arguments()).contains("--repo=a/b");

        for (List<String> wrong : List.of(List.of("--unknown=1"), List.of("--repo"), List.of("--repo="),
                List.of("--repo", "--version=" + TAG))) {
            Result result = sandbox.run(shell, script, with(base, wrong.toArray(String[]::new)));
            assertRefused(result);
            assertThat(result.output()).containsAnyOf("unknown option", "missing value");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1493")
    @ParameterizedTest
    @EnumSource(Installer.class)
    @DisplayName("a Windows installer passes on a text with spaces, parentheses or a backslash at its end as it is")
    void windowsTextArguments(Installer installer) throws Exception {
        Path script = sandbox.copy(Shell.CMD, installer.script);
        String[] texts = Stream.of("two words", "C:\\Program Files (x86)\\x", "C:\\folder\\", "a;b,c=d")
                .map(text -> installer.textOption + "=" + text).toArray(String[]::new);

        Result result = sandbox.run(Shell.CMD, script, with(baseArguments(installer, unsignedJars(installer)), texts));
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.arguments()).contains(texts).contains(installer.flag);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1494")
    @ParameterizedTest
    @EnumSource(WindowsScript.class)
    @DisplayName("a Windows script refuses an argument that the command interpreter would not keep as text")
    void windowsSpecialCharacters(WindowsScript windows) throws Exception {
        Path script = sandbox.copy(Shell.CMD, windows.script);
        List<String> base = windows.arguments(this);
        String command = DeployScriptSandbox.MARKER_COMMAND;
        // the marker command has a > of its own, so the & is refused for itself only in the value without it
        List<String> texts = List.of("x&" + command, "\"x\"&" + command, "x&y", "x|y", "x<y", "x>y", "x^y", "%PATH%", "x!y",
                "x%by", "x%~fb", "x%bPATH%b", "x%cy", "x%~fc", "%b%c", "%c%b", "x\"y z\"w", "x".repeat(2600), "x".repeat(7000));
        for (String text : windows == WindowsScript.SERVER ? texts : List.of("x&" + command, "%PATH%", "x\"y z\"w")) {
            Result result = sandbox.run(Shell.CMD, script, with(base, windows.pathOption + "=" + text));
            assertRefused(result);
            assertThat(result.output()).contains("refused argument");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1496")
    @ParameterizedTest
    @EnumSource(WindowsScript.class)
    @DisplayName("a Windows script leaves the target alone when the local data of the user is behind a junction")
    void linkedLocalData(WindowsScript windows) throws Exception {
        Path script = sandbox.copy(Shell.CMD, windows.script);
        List<String> base = windows.arguments(this);
        Path target = Files.createDirectory(sandbox.root().resolve("target"));
        Path link = sandbox.root().resolve("linked data");
        DirectoryLinks.createDirectoryLink(link, target);
        FileTime untouched = FileTime.from(Instant.parse("2020-01-01T00:00:00Z"));
        Files.setLastModifiedTime(target, untouched);

        Map<String, String> linked = Map.of("LOCALAPPDATA", link.toString());
        Result result = sandbox.run(Shell.CMD, sandbox.withoutAdministratorRights(script), base, linked);
        assertRefused(result);
        assertThat(result.output()).contains("\"LOCALAPPDATA\" crosses a link or junction");
        if (DeployScriptSandbox.stagesInWindowsFolder(Shell.CMD)) {
            assertDoesNotNeedLocalData(sandbox.run(Shell.CMD, script, base, linked));
        }
        assertThat(Files.getLastModifiedTime(target)).isEqualTo(untouched);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1497")
    @ParameterizedTest
    @EnumSource(WindowsScript.class)
    @DisplayName("a Windows script refuses local data of the user on a server, on a device, or with a special character")
    void refusedLocalData(WindowsScript windows) throws Exception {
        Path script = sandbox.copy(Shell.CMD, windows.script);
        List<String> base = windows.arguments(this);
        List<String> refused = new ArrayList<>(ReleaseOptionVectors.INVALID_PATHS);
        // a device name is a relative path here, which no staging directory can be made in
        refused.remove("NUL");
        refused.addAll(List.of(sandbox.root() + "&" + DeployScriptSandbox.MARKER_COMMAND,
                sandbox.root() + "\"&" + DeployScriptSandbox.MARKER_COMMAND + "&\""));
        Path ofUser = sandbox.withoutAdministratorRights(script);
        for (String folder : refused) {
            Map<String, String> localData = Map.of("LOCALAPPDATA", folder);
            Result result = sandbox.run(Shell.CMD, ofUser, base, localData);
            assertRefused(result);
            assertThat(result.output()).as(folder).containsAnyOf("\"LOCALAPPDATA\" uses a refused",
                    "\"LOCALAPPDATA\" must be an absolute drive path", "LOCALAPPDATA has a quote");
            if (DeployScriptSandbox.stagesInWindowsFolder(Shell.CMD)) {
                assertDoesNotNeedLocalData(sandbox.run(Shell.CMD, script, base, localData));
            }
        }
    }

    /** With administrator rights the private folder is in the Windows folder, so the local data of the user is not looked at. */
    private static void assertDoesNotNeedLocalData(Result result) {
        assertThat(result.exitCode()).as(result.output()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1498")
    @ParameterizedTest
    @EnumSource(WindowsScript.class)
    @DisplayName("a Windows script runs for a user whose name has a comma")
    void userNameWithComma(WindowsScript windows) throws Exception {
        Path script = sandbox.copy(Shell.CMD, windows.script);
        sandbox.nameUserWithComma(script);

        assertPrivate(Shell.CMD, sandbox.withoutAdministratorRights(script), windows.arguments(this), false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1499")
    @ParameterizedTest
    @EnumSource(WindowsScript.class)
    @DisplayName("a variable of the caller whose name starts like one of a Windows script changes nothing")
    void variablesOfTheCaller(WindowsScript windows) throws Exception {
        Path script = sandbox.copy(Shell.CMD, windows.script);
        Map<String, String> variables = new HashMap<>();
        for (String prefix : List.of("VI_", "VH_", "VU_")) {
            variables.put(prefix + "CHK_MORE", "a..b&c");
            variables.put(prefix + "REPO_MORE", "a..b&c");
            variables.put(prefix + "SUM_ledger-cli.jar", "x");
        }
        List<String> arguments = with(windows.arguments(this), "--repo=a/b");
        for (Installer installer : Installer.values()) {
            if (installer.script.equals(windows.script)) {
                signedRelease(installer, text -> text);
            }
        }
        Result result = sandbox.run(Shell.CMD, script, arguments, variables);
        assertThat(result.exitCode()).as(result.output()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1500")
    @ParameterizedTest
    @EnumSource(WindowsScript.class)
    @DisplayName("a Windows script starts no Java that is given behind a junction")
    void linkedJava(WindowsScript windows) throws Exception {
        Path script = sandbox.copy(Shell.CMD, windows.script);
        List<String> base = windows.arguments(this);
        Path runtime = Files.createDirectory(sandbox.root().resolve("runtime"));
        Files.writeString(runtime.resolve("java.exe"), "no program");
        Path link = sandbox.root().resolve("java");
        DirectoryLinks.createDirectoryLink(link, runtime);

        Result result = sandbox.run(Shell.CMD, script, with(base, "--java=" + link.resolve("java.exe")));
        assertRefused(result);
        assertThat(result.output()).contains("\"--java\" crosses a link or junction");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1502")
    @ParameterizedTest
    @EnumSource(Shell.class)
    @DisplayName("the server installer hands on a JDBC driver under its own name with its digest, and refuses what is no JAR")
    void driver(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, Installer.SERVER.script);
        List<String> base = baseArguments(Installer.SERVER, unsignedJars(Installer.SERVER));
        Path driver = Files.writeString(sandbox.root().resolve("driver-1.0.jar"), "driver");

        Result result = sandbox.run(shell, script, with(base, "--driver-jar=" + driver));
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.arguments()).filteredOn(argument -> argument.startsWith("--driver-jar=")).singleElement().asString()
                .endsWith("driver-1.0.jar").isNotEqualTo("--driver-jar=" + driver);
        assertThat(result.output()).containsIgnoringCase(sha256(driver));

        Path text = Files.writeString(sandbox.root().resolve("driver.txt"), "driver");
        assertRefused(sandbox.run(shell, script, with(base, "--driver-jar=" + text)));
        assertRefused(sandbox.run(shell, script, with(base, "--driver-jar=" + sandbox.root().resolve("absent.jar"))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1503")
    @ParameterizedTest
    @EnumSource(value = Shell.class, names = "CMD")
    @DisplayName("the Windows installer refuses a service wrapper that is not the pinned one")
    void otherServiceWrapper(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, Installer.SERVER.script);
        Path wrapper = Files.writeString(sandbox.root().resolve("winsw.exe"), "x");

        Result result = sandbox.run(shell, script,
                with(baseArguments(Installer.SERVER, unsignedJars(Installer.SERVER)), "--winsw=" + wrapper));
        assertRefused(result);
        assertThat(result.output()).contains("does not match WinSW");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1504")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("Java runs from a folder that other accounts cannot reach, also below a folder that is open to them")
    void privateFolder(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        assertPrivate(shell, script, baseArguments(installer, unsignedJars(installer)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1505")
    @ParameterizedTest
    @EnumSource(value = Shell.class, names = "CMD")
    @DisplayName("the Windows updater runs its copy of the JAR from a folder that other accounts cannot reach")
    void privateFolderOfTheUpdater(Shell shell) throws Exception {
        assertPrivate(shell, sandbox.copy(shell, "veridger-updater"), updaterArguments());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1648")
    @ParameterizedTest
    @EnumSource(value = Shell.class, names = "SH")
    @DisplayName("what the Java program of the Linux updater creates for everybody can be read by everybody, as the status of the update for the admin web")
    void maskOfTheUpdater(Shell shell) throws Exception {
        Path created = sandbox.root().resolve("access");

        Result result = sandbox.run(shell, sandbox.copy(shell, "veridger-updater"), updaterArguments(),
                Map.of(DeployScriptSandbox.ACCESS, created.toString()));

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(created))).isEqualTo("rw-r--r--");
    }

    private void assertPrivate(Shell shell, Path script, List<String> arguments) throws Exception {
        assertPrivate(shell, script, arguments, DeployScriptSandbox.stagesInWindowsFolder(shell));
    }

    /** {@code windowsFolder}: the script makes its folder in the Windows folder, which the user of this process gets no entry for. */
    private void assertPrivate(Shell shell, Path script, List<String> arguments, boolean windowsFolder) throws Exception {
        if (!windowsFolder) {
            BroadAccess.open(sandbox.stagingParent(shell));
        }
        Path access = sandbox.root().resolve("access");

        Result result = sandbox.run(shell, script, arguments, Map.of(DeployScriptSandbox.ACCESS, access.toString()));
        assertThat(result.exitCode()).as(result.output()).isZero();
        switch (shell) {
            case CMD -> {
                FileSystem files = access.getFileSystem();
                WellKnownAccounts host = WellKnownAccounts.host();
                List<String> accounts = new ArrayList<>(List.of(
                        ServicePrincipalAcl.principal(files, WellKnownAccount.SYSTEM, host).getName(),
                        ServicePrincipalAcl.principal(files, WellKnownAccount.ADMINISTRATORS, host).getName()));
                if (!windowsFolder) {
                    accounts.add(ProcessAccount.principal(files).getName());
                }
                assertThat(Files.readAllLines(access)).containsExactlyInAnyOrderElementsOf(accounts);
            }
            case SH -> assertThat(Files.readAllLines(access)).containsExactly("rwx------");
        }
    }

    /** The values that the updater refuses, by the option, and what it may say about them: which option is wrong, and why. */
    enum RefusedUpdaterOption {
        NAME(Stream.of("X", "x-", "x-admin", "a".repeat(24), "").map("--name="::concat),
                "invalid instance name", "missing value for --name"),
        FORM(Stream.of("--lib=", "--unknown=1"), "missing value for --lib", "unknown option"),
        REPOSITORY(Stream.of("--repo=owner"), "invalid repo"),
        MCP_PORT(Stream.of("--mcp-port=65536"), "invalid mcp-port"),
        ADMIN_PORT(Stream.of("--admin-port=65536"), "invalid admin-port"),
        LIB(ReleaseOptionVectors.INVALID_PATHS.stream().map("--lib="::concat), "\"--lib\" must be an absolute drive path",
                "\"--lib\" uses a refused character", "expected an absolute path"),
        ETC(Stream.of("--etc=NUL"), "\"--etc\" must be an absolute drive path", "expected an absolute path"),
        JAVA(Stream.of("--java=NUL"), "\"--java\" must be an absolute drive path", "Java executable is not executable"),
        HEALTH_CEILING(Stream.of("--health-ceiling=0"), "invalid health-ceiling");

        private final List<String> options;
        private final String[] reasons;

        RefusedUpdaterOption(Stream<String> options, String... reasons) {
            this.options = options.toList();
            this.reasons = reasons;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1506")
    @ParameterizedTest
    @EnumSource(Shell.class)
    @DisplayName("the updater hands its options to Java and refuses a value outside its rule")
    void updaterOptions(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, "veridger-updater");
        List<String> base = updaterArguments();

        Result result = sandbox.run(shell, script, base, Map.of(DeployScriptSandbox.EXIT_CODE, "7"));
        assertThat(result.exitCode()).as(result.output()).isEqualTo(7);
        assertThat(result.arguments()).startsWith("host-update", "apply").containsAll(base);
        assertThat(result.timeZone()).isEqualTo("UTC");

        for (RefusedUpdaterOption refused : RefusedUpdaterOption.values()) {
            for (String option : refused.options) {
                Result wrong = sandbox.run(shell, script, with(base, option));
                assertRefused(wrong);
                assertThat(wrong.output()).as(option).containsAnyOf(refused.reasons);
            }
        }

        assertThat(sandbox.accepted(shell, script, Check.UPDATER_REPOSITORY,
                both(ReleaseOptionVectors.VALID_REPOSITORIES, ReleaseOptionVectors.INVALID_REPOSITORIES)))
                .isEqualTo(ReleaseOptionVectors.VALID_REPOSITORIES);
        List<String> ports = List.of("1", "8765", "65535");
        assertThat(sandbox.accepted(shell, script, Check.UPDATER_PORT, both(ports, ReleaseOptionVectors.INVALID_PORTS)))
                .isEqualTo(ports);
        List<String> seconds = List.of("1", "600", "999999999");
        assertThat(sandbox.accepted(shell, script, Check.UPDATER_NUMBER,
                both(seconds, ReleaseOptionVectors.INVALID_HEALTH_CEILINGS))).isEqualTo(seconds);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1507")
    @ParameterizedTest
    @EnumSource(Shell.class)
    @DisplayName("the updater waits ten minutes by default, names a missing installation, and leaves the check of the request to Java")
    void updaterWithoutFiles(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, "veridger-updater");
        List<String> base = updaterArguments().stream().filter(argument -> !argument.startsWith("--health-ceiling")).toList();

        Result noRequest = sandbox.run(shell, script, base);
        assertThat(noRequest.exitCode()).as("no update folder yet: %s", noRequest.output()).isZero();
        assertThat(noRequest.arguments()).contains("--health-ceiling=600");
        Result absent = sandbox.run(shell, script, with(base, "--lib=" + sandbox.root().resolve("absent")));
        assertRefused(absent);
        assertThat(absent.output()).contains("ledger-server-tool.jar");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1508")
    @ParameterizedTest
    @EnumSource(value = Shell.class, names = "CMD")
    @DisplayName("the update can replace the installed JAR and the running Windows updater")
    void updateReplacesRunningFiles(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, "veridger-updater");
        List<String> base = updaterArguments();
        Path jar = sandbox.root().resolve("lib").resolve("ledger-server-tool.jar");
        Files.writeString(jar.resolveSibling("ledger-server-tool.jar.new"), "new");

        Result replacedJar = sandbox.run(shell, script, base, Map.of(DeployScriptSandbox.REPLACE, jar.toString()));
        assertThat(replacedJar.exitCode()).as(replacedJar.output()).isZero();
        assertThat(jar).hasContent("new");

        Files.copy(sandbox.fakeJar(), jar, StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(script.resolveSibling(script.getFileName() + ".new"), "@echo off\r\necho OTHER\r\n".repeat(500));
        Result replacedScript = sandbox.run(shell, script, base,
                Map.of(DeployScriptSandbox.REPLACE, script.toString(), DeployScriptSandbox.EXIT_CODE, "5"));
        assertThat(replacedScript.exitCode()).as(replacedScript.output()).isEqualTo(5);
        assertThat(replacedScript.output()).contains("REPLACED").doesNotContain("OTHER");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1509")
    @ParameterizedTest
    @MethodSource("scripts")
    @DisplayName("a script answers --help with its usage and starts nothing")
    void help(String name, Shell shell) throws Exception {
        Result result = sandbox.run(shell, sandbox.copy(shell, name), List.of("--help"));
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("Usage: ", name, "--repo=");
        assertThat(result.arguments()).isEmpty();
    }

    static Stream<Arguments> scripts() {
        return Stream.of("install", "install-hook", "veridger-updater")
                .flatMap(name -> Arrays.stream(Shell.values()).map(shell -> Arguments.of(name, shell)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1513")
    @ParameterizedTest
    @EnumSource(Shell.class)
    @DisplayName("the updater without arguments is a wrong call: its usage and exit code 2")
    void updaterWithoutArguments(Shell shell) throws Exception {
        Result result = sandbox.run(shell, sandbox.copy(shell, "veridger-updater"), List.of());
        assertThat(result.exitCode()).as(result.output()).isEqualTo(2);
        assertThat(result.output()).contains("Usage: ");
    }

    private static void assertRefused(Result result) {
        assertThat(result.exitCode()).as(result.output()).isEqualTo(1);
        assertThat(result.arguments()).as("Java did not start: %s", result.output()).isEmpty();
    }

    private static List<String> baseArguments(Installer installer, Path jars) {
        return List.of("--jars=" + jars, "--java=" + DeployScriptSandbox.java(), installer.flag);
    }

    private static List<String> downloadArguments(Installer installer, String version) {
        return List.of("--version=" + version, "--java=" + DeployScriptSandbox.java(), installer.flag);
    }

    /** Lets the downloads find the files of the release. */
    private void serve(Path release) throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(release)) {
            for (Path file : files) {
                Files.copy(file, sandbox.served().resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private List<String> updaterArguments() throws IOException {
        Path lib = Files.createDirectories(sandbox.root().resolve("lib"));
        Files.copy(sandbox.fakeJar(), lib.resolve("ledger-server-tool.jar"), StandardCopyOption.REPLACE_EXISTING);
        Path etc = Files.createDirectories(sandbox.root().resolve("etc"));
        return List.of("--name=x", "--lib=" + lib, "--etc=" + etc, "--mcp-port=8765", "--admin-port=65535", "--repo=a/b",
                "--health-ceiling=600", "--java=" + DeployScriptSandbox.java());
    }

    private static List<String> both(List<String> accepted, List<String> refused) {
        return Stream.concat(accepted.stream(), refused.stream()).toList();
    }

    private static List<String> with(List<String> base, String... more) {
        return Stream.concat(base.stream(), Arrays.stream(more)).toList();
    }

    private Path unsignedJars(Installer installer) throws IOException {
        Path folder = Files.createDirectories(sandbox.root().resolve("release files"));
        for (String jar : installer.jars) {
            Files.copy(sandbox.fakeJar(), folder.resolve(jar), StandardCopyOption.REPLACE_EXISTING);
        }
        return folder;
    }

    private Path signedRelease(Installer installer, UnaryOperator<String> change) throws Exception {
        Path folder = unsignedJars(installer);
        StringBuilder sums = new StringBuilder("# veridger-release " + TAG + "\n");
        for (String jar : installer.jars) {
            sums.append(sha256(folder.resolve(jar))).append("  ").append(jar).append('\n');
        }
        byte[] text = change.apply(sums.toString()).getBytes(StandardCharsets.UTF_8);
        Files.write(folder.resolve("SHA256SUMS"), text);
        Files.write(folder.resolve("SHA256SUMS.sig"), TestSshSignatures.sign(sandbox.releaseKey(), text));
        return folder;
    }

    private static String sha256(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
