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
import java.security.KeyPair;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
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
import org.veridger.servertool.deploy.DeployScriptSandbox.Result;
import org.veridger.servertool.deploy.DeployScriptSandbox.Shell;
import org.veridger.testing.BroadAccess;
import org.veridger.testing.DirectoryLinks;

/**
 * What the scripts in {@code deploy/} hand to Java and what they refuse, checked by running them in {@link DeployScriptSandbox}.
 * Every test has a sandbox of its own and mostly waits for the script, so the tests run at the same time.
 */
@Execution(ExecutionMode.CONCURRENT)
@VeridgerKind("CLI")
class DeployScriptsBoundaryTest {

    private static final String TAG = "v1.2.3";

    /** The two installers: the JARs they stage, the one they start, and an option that keeps a run without questions. */
    @RequiredArgsConstructor
    enum Installer {
        SERVER("install", "ledger-cli.jar", List.of("ledger-cli.jar", "ledger-mcp-server.jar", "ledger-admin-web.jar"),
                "--non-interactive", "--name"),
        HOOK("install-hook", "ledger-hook-resident.jar",
                List.of("ledger-client-hook.jar", "ledger-hook-resident.jar", "ledger-cli.jar"), "--no-autostart", "--data-dir");

        private final String script;
        private final String startedJar;
        private final List<String> jars;
        private final String flag;
        private final String textOption;
    }

    /** One thing that is wrong with a release: a change of SHA256SUMS before it is signed, or of the folder afterward. */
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
        ENTRIES_WITH_A_PATH(text -> text.replace("  ledger-", "  ../ledger-"));

        private final UnaryOperator<String> sums;

        void after(Path folder, Installer installer) throws IOException {
            assertThat(folder).isDirectory();
        }
    }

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
                .map(fault -> Arguments.of(pair.get()[0], pair.get()[1], fault)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1485")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("a signed release is handed to Java with its version, and only as the version that was asked for")
    void signedRelease(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        List<String> base = baseArguments(installer, signedRelease(installer, text -> text));

        Result any = sandbox.run(shell, script, base);
        assertThat(any.exitCode()).as(any.output()).isZero();
        assertThat(any.arguments()).contains(installer.script, installer.flag)
                .anyMatch(argument -> argument.endsWith("=" + TAG));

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

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1487")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("an installer reads the lines of signed sums by the rule of the Java commands, with both line ends")
    void sumsLines(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        String valid = String.join("\n", ReleaseOptionVectors.VALID_SUMS_LINES);
        for (String lineEnd : List.of("\n", "\r\n")) {
            Path release = signedRelease(installer, text -> (text + valid + "\n").replace("\n", lineEnd));
            Result result = sandbox.run(shell, script, baseArguments(installer, release));
            assertThat(result.exitCode()).as(result.output()).isZero();
            assertThat(result.arguments()).contains(installer.script);
        }
        for (String line : ReleaseOptionVectors.INVALID_SUMS_LINES) {
            Result result = sandbox.run(shell, script,
                    baseArguments(installer, signedRelease(installer, text -> text + line + "\n")));
            assertRefused(result);
            assertThat(result.output()).as(line)
                    .containsAnyOf("SHA256SUMS has a malformed line", "SHA256SUMS has more than one entry");
        }
        Result otherCase = sandbox.run(shell, script,
                baseArguments(installer, signedRelease(installer, text -> text.replace("  ledger-", "  Ledger-"))));
        assertRefused(otherCase);
        assertThat(otherCase.output()).contains("SHA256SUMS has no entry for");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1488")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("a release is downloaded over HTTPS only, from the address of its version or of the latest one, and checked like a local one")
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
                .allMatch(line -> line.contains("--proto =https --proto-redir =https --tlsv1.2 --max-redirs 5"));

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

        serve(signedRelease(Installer.SERVER, text -> text + entry + entry));
        assertRefused(sandbox.run(shell, script, downloadArguments(Installer.SERVER, "latest")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1490")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("a folder of JARs behind a link, or relative to the current directory of a drive, is refused")
    void linkedFolder(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        Path link = sandbox.root().resolve("link");
        DirectoryLinks.createDirectoryLink(link, unsignedJars(installer));

        Result result = sandbox.run(shell, script, baseArguments(installer, link));
        assertRefused(result);
        assertThat(result.output()).contains("link");
        Path jars = Path.of("..", String.valueOf(unsignedJars(installer).getFileName()));
        Result stepBack = sandbox.run(shell, script, baseArguments(installer, link.resolve(jars)));
        assertRefused(stepBack);
        assertThat(stepBack.output()).contains("link");
        assertThat(sandbox.run(shell, script, baseArguments(installer, sandbox.served().resolve(jars))).exitCode())
                .as("a step back from a plain folder").isZero();
        assertRefused(sandbox.run(shell, script, baseArguments(installer, Path.of("C:rel"))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1491")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("the repository, the version and the paths follow the same rules as in every other entry point")
    void releaseOptions(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        List<String> base = baseArguments(installer, unsignedJars(installer));
        for (String repository : ReleaseOptionVectors.VALID_REPOSITORIES) {
            Result result = sandbox.run(shell, script, with(base, "--repo=" + repository));
            assertThat(result.exitCode()).as(result.output()).isZero();
            assertThat(result.arguments()).contains("--repo=" + repository);
        }
        for (String tag : ReleaseOptionVectors.VALID_TAGS) {
            Result result = sandbox.run(shell, script, with(base, "--version=" + tag));
            assertThat(result.exitCode()).as(result.output()).isZero();
            assertThat(result.arguments()).contains("--version=" + tag);
        }
        for (String repository : ReleaseOptionVectors.INVALID_REPOSITORIES) {
            assertRefused(sandbox.run(shell, script, with(base, "--repo=" + repository)));
        }
        for (String tag : ReleaseOptionVectors.INVALID_TAGS) {
            assertRefused(sandbox.run(shell, script, with(base, "--version=" + tag)));
        }
        for (String path : ReleaseOptionVectors.INVALID_PATHS) {
            assertRefused(sandbox.run(shell, script, with(base, "--jars=" + path)));
            assertRefused(sandbox.run(shell, script, with(base, "--java=" + path)));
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

        for (List<String> wrong : List.of(List.of("--unknown"), List.of("--unknown=1"), List.of("--repo"), List.of("--repo="),
                List.of("--jars="), List.of("--java="), List.of("--version="), List.of("--repo", "--version=" + TAG))) {
            assertRefused(sandbox.run(shell, script, with(base, wrong.toArray(String[]::new))));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1493")
    @ParameterizedTest
    @EnumSource(Installer.class)
    @DisplayName("a Windows installer passes on a text with spaces, parentheses or a backslash at its end as it is")
    void windowsTextArguments(Installer installer) throws Exception {
        Path script = sandbox.copy(Shell.CMD, installer.script);
        List<String> base = baseArguments(installer, unsignedJars(installer));
        for (String text : List.of("two words", "C:\\Program Files (x86)\\x", "C:\\folder\\", "a;b,c=d")) {
            Result result = sandbox.run(Shell.CMD, script, with(base, installer.textOption + "=" + text));
            assertThat(result.exitCode()).as(result.output()).isZero();
            assertThat(result.arguments()).contains(installer.textOption + "=" + text, installer.flag);
        }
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
        for (String text : List.of("x&" + command, "\"x\"&" + command, "x&y", "x|y", "x<y", "x>y", "x^y", "%PATH%", "x!y",
                "x%by", "x%~fb", "x%bPATH%b", "x%cy", "x%~fc", "%b%c", "%c%b", "x\"y z\"w", "x".repeat(2600), "x".repeat(7000))) {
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

        Result result = sandbox.run(Shell.CMD, script, base, Map.of("LOCALAPPDATA", link.toString()));
        if (DeployScriptSandbox.stagesInWindowsFolder(Shell.CMD)) {
            assertThat(result.exitCode()).as(result.output()).isZero();
        } else {
            assertRefused(result);
            assertThat(result.output()).contains("\"LOCALAPPDATA\" crosses a link or junction");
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
        for (String folder : refused) {
            Result result = sandbox.run(Shell.CMD, script, base, Map.of("LOCALAPPDATA", folder));
            if (DeployScriptSandbox.stagesInWindowsFolder(Shell.CMD)) {
                assertThat(result.exitCode()).as(result.output()).isZero();
            } else {
                assertRefused(result);
                assertThat(result.output()).as(folder).containsAnyOf("\"LOCALAPPDATA\" uses a refused",
                        "\"LOCALAPPDATA\" must be an absolute drive path", "LOCALAPPDATA has a quote");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1498")
    @ParameterizedTest
    @EnumSource(WindowsScript.class)
    @DisplayName("a Windows script runs for a user whose name has a comma")
    void userNameWithComma(WindowsScript windows) throws Exception {
        Path script = sandbox.copy(Shell.CMD, windows.script);
        sandbox.nameUserWithComma(script);

        assertPrivate(Shell.CMD, script, windows.arguments(this));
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
        Result unsigned = sandbox.run(Shell.CMD, script, arguments, variables);
        assertThat(unsigned.exitCode()).as(unsigned.output()).isZero();
        for (Installer installer : Installer.values()) {
            if (installer.script.equals(windows.script)) {
                signedRelease(installer, text -> text);
                Result signed = sandbox.run(Shell.CMD, script, arguments, variables);
                assertThat(signed.exitCode()).as(signed.output()).isZero();
            }
        }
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

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1501")
    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("the exit code of the Java command is the exit code of the installer")
    void exitCode(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);

        assertThat(sandbox.run(shell, script, baseArguments(installer, unsignedJars(installer)),
                Map.of(DeployScriptSandbox.EXIT_CODE, "7")).exitCode()).isEqualTo(7);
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

    private void assertPrivate(Shell shell, Path script, List<String> arguments) throws Exception {
        boolean windowsFolder = DeployScriptSandbox.stagesInWindowsFolder(shell);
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
        FORM(Stream.of("--lib=", "--java=", "--unknown=1"),
                "missing value for --lib", "missing value for --java", "unknown option"),
        // the Windows script refuses a percent sign before it reads the option
        REPOSITORY(ReleaseOptionVectors.INVALID_REPOSITORIES.stream().map("--repo="::concat), "invalid repo", "refused argument"),
        MCP_PORT(ReleaseOptionVectors.INVALID_PORTS.stream().map("--mcp-port="::concat), "invalid mcp-port"),
        ADMIN_PORT(ReleaseOptionVectors.INVALID_PORTS.stream().map("--admin-port="::concat), "invalid admin-port"),
        LIB(ReleaseOptionVectors.INVALID_PATHS.stream().map("--lib="::concat), "\"--lib\" must be an absolute drive path",
                "\"--lib\" uses a refused character", "expected an absolute path"),
        ETC(ReleaseOptionVectors.INVALID_PATHS.stream().map("--etc="::concat), "\"--etc\" must be an absolute drive path",
                "\"--etc\" uses a refused character", "expected an absolute path"),
        JAVA(ReleaseOptionVectors.INVALID_PATHS.stream().map("--java="::concat), "\"--java\" must be an absolute drive path",
                "\"--java\" uses a refused character", "Java executable is not executable"),
        HEALTH_CEILING(ReleaseOptionVectors.INVALID_HEALTH_CEILINGS.stream().map("--health-ceiling="::concat),
                "invalid health-ceiling");

        private final List<String> options;
        private final String[] reasons;

        RefusedUpdaterOption(Stream<String> options, String... reasons) {
            this.options = options.toList();
            this.reasons = reasons;
        }
    }

    static Stream<Arguments> refusedUpdaterOptions() {
        return Arrays.stream(Shell.values())
                .flatMap(shell -> Arrays.stream(RefusedUpdaterOption.values()).map(refused -> Arguments.of(shell, refused)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1506")
    @ParameterizedTest
    @MethodSource("refusedUpdaterOptions")
    @DisplayName("the updater hands its options to Java and refuses a value outside its rule")
    void updaterOptions(Shell shell, RefusedUpdaterOption refused) throws Exception {
        Path script = sandbox.copy(shell, "veridger-updater");
        List<String> base = updaterArguments();

        Result result = sandbox.run(shell, script, base, Map.of(DeployScriptSandbox.EXIT_CODE, "7"));
        assertThat(result.exitCode()).as(result.output()).isEqualTo(7);
        assertThat(result.arguments()).startsWith("host-update", "apply").containsAll(base);

        for (String option : refused.options) {
            Result wrong = sandbox.run(shell, script, with(base, option));
            assertRefused(wrong);
            assertThat(wrong.output()).as(option).containsAnyOf(refused.reasons);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1507")
    @ParameterizedTest
    @EnumSource(Shell.class)
    @DisplayName("the updater names a missing installation, and leaves the check of the request to Java")
    void updaterWithoutFiles(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, "veridger-updater");
        List<String> base = updaterArguments();

        assertThat(sandbox.run(shell, script, base).exitCode()).as("no update folder yet").isZero();
        Result absent = sandbox.run(shell, script, with(base, "--lib=" + sandbox.root().resolve("absent")));
        assertRefused(absent);
        assertThat(absent.output()).contains("ledger-cli.jar");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1508")
    @ParameterizedTest
    @EnumSource(value = Shell.class, names = "CMD")
    @DisplayName("the update can replace the installed JAR and the running Windows updater")
    void updateReplacesRunningFiles(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, "veridger-updater");
        List<String> base = updaterArguments();
        Path jar = sandbox.root().resolve("lib").resolve("ledger-cli.jar");
        Files.writeString(jar.resolveSibling("ledger-cli.jar.new"), "new");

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
        Files.copy(sandbox.fakeJar(), lib.resolve("ledger-cli.jar"), StandardCopyOption.REPLACE_EXISTING);
        Path etc = Files.createDirectories(sandbox.root().resolve("etc"));
        return List.of("--name=x", "--lib=" + lib, "--etc=" + etc, "--mcp-port=8765", "--admin-port=65535", "--repo=a/b",
                "--health-ceiling=600", "--java=" + DeployScriptSandbox.java());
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
