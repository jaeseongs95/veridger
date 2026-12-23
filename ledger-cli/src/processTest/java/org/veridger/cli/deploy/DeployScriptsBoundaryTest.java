// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.deploy.DeployScriptSandbox.Result;
import org.veridger.cli.deploy.DeployScriptSandbox.Shell;
import org.veridger.files.ProcessAccount;
import org.veridger.files.ServicePrincipalAcl;
import org.veridger.files.WellKnownAccount;
import org.veridger.files.WellKnownAccounts;
import org.veridger.release.ReleaseOptionVectors;
import org.veridger.release.TestSshSignatures;
import org.veridger.testing.BroadAccess;
import org.veridger.testing.DirectoryLinks;

/**
 * What the scripts in {@code deploy/} hand to Java and what they refuse, checked by running them in {@link DeployScriptSandbox}.
 */
@VeridgerKind("CLI")
class DeployScriptsBoundaryTest {

    private static final String TAG = "v1.2.3";

    /** The two installers: the JARs they stage, the one they start, and an option that keeps a run without questions. */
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

        Installer(String script, String startedJar, List<String> jars, String flag, String textOption) {
            this.script = script;
            this.startedJar = startedJar;
            this.jars = jars;
            this.flag = flag;
            this.textOption = textOption;
        }
    }

    /** One thing that is wrong with a release: a change of SHA256SUMS before it is signed, or of the folder afterward. */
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
        NO_HEADER(text -> text.replace("# veridger-release " + TAG, "# x")),
        INVALID_TAG(text -> text.replace(TAG, "v1.02.3")),
        NO_ENTRIES(text -> text.lines().findFirst().orElseThrow() + "\n"),
        DOUBLE_ENTRIES(text -> text + text.lines().skip(1).map(line -> line + "\n").reduce("", String::concat)),
        ENTRIES_WITH_A_PATH(text -> text.replace("  ledger-", "  ../ledger-"));

        private final UnaryOperator<String> sums;

        Fault(UnaryOperator<String> sums) {
            this.sums = sums;
        }

        void after(Path folder, Installer installer) throws IOException {
            assertThat(folder).isDirectory();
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

        Result asked = sandbox.run(shell, script, with(base, "--version=" + TAG));
        assertThat(asked.exitCode()).as(asked.output()).isZero();

        Result other = sandbox.run(shell, script, with(base, "--version=v1.2.4"));
        assertRefused(other);
        assertThat(other.output()).contains("belongs to " + TAG);
    }

    @ParameterizedTest
    @MethodSource("faults")
    @DisplayName("a release with one fault is refused before Java starts")
    void faultyRelease(Installer installer, Shell shell, Fault fault) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        Path release = signedRelease(installer, fault.sums);
        fault.after(release, installer);

        assertRefused(sandbox.run(shell, script, baseArguments(installer, release)));
    }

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
        assertRefused(sandbox.run(shell, script, baseArguments(installer, Path.of("C:rel"))));
    }

    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("the repository and the version follow the same rules as in every other entry point")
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
    }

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

    @ParameterizedTest
    @EnumSource(Installer.class)
    @DisplayName("a Windows installer refuses an argument that the command interpreter would not keep as text")
    void windowsSpecialCharacters(Installer installer) throws Exception {
        Path script = sandbox.copy(Shell.CMD, installer.script);
        List<String> base = baseArguments(installer, unsignedJars(installer));
        String command = DeployScriptSandbox.MARKER_COMMAND;
        for (String text : List.of("x&" + command, "\"x\"&" + command, "x|y", "x<y", "x>y", "x^y", "%PATH%", "x!y",
                "x\"y z\"w", "x".repeat(2600), "x".repeat(7000))) {
            Result result = sandbox.run(Shell.CMD, script, with(base, installer.textOption + "=" + text));
            assertRefused(result);
            assertThat(result.output()).contains("refused argument");
        }
    }

    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("the exit code of the Java command is the exit code of the installer")
    void exitCode(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);

        assertThat(sandbox.run(shell, script, baseArguments(installer, unsignedJars(installer)),
                Map.of(DeployScriptSandbox.EXIT_CODE, "7")).exitCode()).isEqualTo(7);
    }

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

    @ParameterizedTest
    @MethodSource("installers")
    @DisplayName("Java runs from a folder that other accounts cannot reach, also below a folder that is open to them")
    void privateFolder(Installer installer, Shell shell) throws Exception {
        Path script = sandbox.copy(shell, installer.script);
        assertPrivate(shell, script, baseArguments(installer, unsignedJars(installer)));
    }

    @ParameterizedTest
    @EnumSource(value = Shell.class, names = "CMD")
    @DisplayName("the Windows updater runs its copy of the JAR from a folder that other accounts cannot reach")
    void privateFolderOfTheUpdater(Shell shell) throws Exception {
        assertPrivate(shell, sandbox.copy(shell, "veridger-updater"), updaterArguments());
    }

    private void assertPrivate(Shell shell, Path script, List<String> arguments) throws Exception {
        BroadAccess.open(sandbox.stagingParent(shell));
        Path access = sandbox.root().resolve("access");

        Result result = sandbox.run(shell, script, arguments, Map.of(DeployScriptSandbox.ACCESS, access.toString()));
        assertThat(result.exitCode()).as(result.output()).isZero();
        switch (shell) {
            case CMD -> {
                FileSystem files = access.getFileSystem();
                WellKnownAccounts host = WellKnownAccounts.host();
                assertThat(Files.readAllLines(access)).containsExactlyInAnyOrder(
                        ProcessAccount.principal(files).getName(),
                        ServicePrincipalAcl.principal(files, WellKnownAccount.SYSTEM, host).getName(),
                        ServicePrincipalAcl.principal(files, WellKnownAccount.ADMINISTRATORS, host).getName());
            }
            case SH -> assertThat(Files.readAllLines(access)).containsExactly("rwx------");
        }
    }

    @ParameterizedTest
    @EnumSource(Shell.class)
    @DisplayName("the updater hands its options to Java and refuses a value outside its rule")
    void updaterOptions(Shell shell) throws Exception {
        Path script = sandbox.copy(shell, "veridger-updater");
        List<String> base = updaterArguments();

        Result result = sandbox.run(shell, script, base, Map.of(DeployScriptSandbox.EXIT_CODE, "7"));
        assertThat(result.exitCode()).as(result.output()).isEqualTo(7);
        assertThat(result.arguments()).startsWith("host-update", "apply").containsAll(base);

        List<String> refused = new ArrayList<>(List.of("--name=X", "--name=x-", "--name=x-admin", "--name=" + "a".repeat(24),
                "--name=", "--lib=", "--java=", "--lib=C:rel", "--java=C:rel", "--unknown=1", "--mcp-port=65536", "--admin-port=65536"));
        ReleaseOptionVectors.INVALID_REPOSITORIES.forEach(value -> refused.add("--repo=" + value));
        for (String value : ReleaseOptionVectors.INVALID_HEALTH_CEILINGS) {
            refused.addAll(List.of("--health-ceiling=" + value, "--mcp-port=" + value, "--admin-port=" + value));
        }
        for (String option : refused) {
            assertRefused(sandbox.run(shell, script, with(base, option)));
        }
    }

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
