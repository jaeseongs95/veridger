// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.RequiresPosixPermissions;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;

/** INS-020 (and INS-032 for the files of Windows): {@code render-deploy} writes the files below a root, with no root and no Linux. */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
class RenderDeployCommandTest {

    private static final String[] LINUX = { "--java=/usr/lib/jvm/java-25/bin/java",
            "--jdbc-url=jdbc:postgresql://db.example.org:5432/ledger", "--app-account=ledger_app",
            "--mcp-host=mcp.example.org", "--admin-host=admin.example.org" };
    private static final String[] WINDOWS = { "--platform=windows", "--home=C:/ProgramData/veridger",
            "--java=C:/Program Files/Java/jdk-25/bin/java.exe", "--jdbc-url=jdbc:postgresql://localhost:5432/ledger",
            "--app-account=ledger_app" };

    @TempDir
    Path tmp;

    private Outcome run(Cli cli, RecordingOutput output, Path root, String[] options, String... more) {
        return cli.run(tmp.resolve("secrets"), null, output, line(root, options, more));
    }

    /** One more line of the program: what these tests look at is what the command writes. */
    private static Outcome run(OpenCli program, RecordingOutput output, Path root, String[] options, String... more) {
        return program.run(output, line(root, options, more));
    }

    private static String[] line(Path root, String[] options, String... more) {
        List<String> args = new ArrayList<>(List.of("render-deploy"));
        args.addAll(List.of(options));
        args.addAll(List.of(more));
        args.add("--root=" + root);
        return args.toArray(String[]::new);
    }

    private static List<Path> files(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile).sorted().toList();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9190")
    @Test
    @DisplayName("INS-020 a Linux server: the files are written below the root with the content the renderer gives, and the output lists them")
    void ins020_writesTheLinuxFiles(Cli cli) throws IOException {
        RecordingOutput output = new RecordingOutput();
        Path root = tmp.resolve("root");

        Outcome result = run(cli, output, root, LINUX);

        assertThat(result.exitCode()).isZero();
        assertThat(result.failure()).isNull();
        List<RenderedFile> expected = DeployTestBeans.render((java.util.Map.of(
                DeployOptions.JAVA, "/usr/lib/jvm/java-25/bin/java", DeployOptions.JDBC_URL,
                "jdbc:postgresql://db.example.org:5432/ledger", DeployOptions.APP_ACCOUNT, "ledger_app",
                DeployOptions.MCP_HOST, "mcp.example.org", DeployOptions.ADMIN_HOST, "admin.example.org")));
        assertThat(files(root)).hasSize(expected.size());
        for (RenderedFile file : expected) {
            assertThat(Files.readString(root.resolve(file.path().substring(1)), StandardCharsets.UTF_8))
                    .as(file.path()).isEqualTo(file.content());
            assertThat(output.info()).contains(root.resolve(file.path().substring(1)).toString());
        }
        assertThat(files(root).stream().map(p -> root.relativize(p).getFileName().toString()))
                .noneMatch(name -> name.startsWith(".."));
        assertThat(Files.exists(tmp.resolve("secrets"))).as("no secret directory is made").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9191")
    @Test
    @RequiresPosixPermissions
    @DisplayName("INS-020 the files are readable by all (0644): the service user has to read them, and they hold no secret")
    void ins020_theFilesAreReadable(OpenCli program) throws IOException {
        Path root = tmp.resolve("root");

        run(program, new RecordingOutput(), root, LINUX);

        for (Path file : files(root)) {
            assertThat(Files.getPosixFilePermissions(file)).as(file.toString()).isEqualTo(PosixFilePermissions.fromString("rw-r--r--"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9192")
    @Test
    @DisplayName("INS-020 a second run replaces the files with the same bytes and leaves no temporary file")
    void ins020_aRerunIsIdentical(OpenCli program) throws IOException {
        Path first = tmp.resolve("first");
        Path second = tmp.resolve("second");
        run(program, new RecordingOutput(), first, LINUX);
        run(program, new RecordingOutput(), first, LINUX);
        run(program, new RecordingOutput(), second, LINUX);

        List<Path> files = files(first);
        assertThat(files).hasSameSizeAs(files(second));
        for (Path file : files) {
            assertThat(Files.readAllBytes(file)).isEqualTo(Files.readAllBytes(second.resolve(first.relativize(file))));
            assertThat(file.getFileName().toString()).doesNotStartWith("..");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9193")
    @Test
    @DisplayName("INS-032 a personal PC or a Windows server: the WinSW configurations and the settings are written below the root, a drive letter becomes a directory")
    void ins032_writesTheWindowsFiles(OpenCli program) throws IOException {
        Path root = tmp.resolve("root");

        Outcome result = run(program, new RecordingOutput(), root, WINDOWS);

        assertThat(result.exitCode()).isZero();
        Path home = root.resolve("C").resolve("ProgramData").resolve("veridger");
        assertThat(files(root).stream().map(p -> home.relativize(p).toString().replace('\\', '/'))).containsExactly(
                "etc/admin.yaml", "etc/application.yaml", "etc/mcp.yaml", "lib/run/admin.args", "lib/run/mcp.args",
                "lib/run/server-tool.args", "lib/veridger-admin.xml", "lib/veridger.xml");
        assertThat(Files.readString(home.resolve("lib").resolve("veridger.xml"))).contains("<id>veridger</id>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9194")
    @Test
    @DisplayName("INS-040 --name writes the files of that instance: the units and the settings carry the name and no file or path names the default instance")
    void ins040_aNamedInstanceIsWrittenUnderItsName(OpenCli program) throws IOException {
        Path root = tmp.resolve("root");

        Outcome result = run(program, new RecordingOutput(), root, new String[] { "--platform=windows",
                "--java=C:/Program Files/Java/jdk-25/bin/java.exe", "--jdbc-url=jdbc:postgresql://localhost:5432/ledger",
                "--app-account=ledger_app", "--name=acme-test", "--home=C:/ProgramData/acme-test" });

        assertThat(result.code()).isEmpty();
        assertThat(files(root).stream().map(p -> root.relativize(p).toString().replace('\\', '/'))).containsExactly(
                "C/ProgramData/acme-test/etc/admin.yaml", "C/ProgramData/acme-test/etc/application.yaml",
                "C/ProgramData/acme-test/etc/mcp.yaml", "C/ProgramData/acme-test/lib/acme-test-admin.xml",
                "C/ProgramData/acme-test/lib/acme-test.xml",
                "C/ProgramData/acme-test/lib/run/admin.args", "C/ProgramData/acme-test/lib/run/mcp.args",
                "C/ProgramData/acme-test/lib/run/server-tool.args");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9195")
    @Test
    @DisplayName("INS-040 --check validates every option and writes nothing: exit 0 for good values, the same refusal as a run for a bad one, and no value for a flag")
    void ins040_checkWritesNothing(OpenCli program) {
        Path root = tmp.resolve("root");

        Outcome good = run(program, new RecordingOutput(), root, LINUX, "--check");
        Outcome badName = run(program, new RecordingOutput(), root, LINUX, "--check", "--name=Bad_Name");
        Outcome withValue = run(program, new RecordingOutput(), root, LINUX, "--check=yes");

        assertThat(good.exitCode()).isZero();
        assertThat(good.failure()).isNull();
        assertThat(badName.code()).contains(ServerErrorCode.INVALID_DEPLOY_VALUE);
        assertThat(badName.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(withValue.code()).contains(ErrorCode.INVALID_OPTION_VALUE);
        assertThat(Files.exists(root)).as("--check writes nothing").isFalse();
    }

    static Stream<Arguments> installedForAnotherAccount() {
        return Stream.of(
                Arguments.of(LINUX, "etc/systemd/system/veridger.service", "User=veridger", "User=ledger-svc", "ledger-svc"),
                Arguments.of(WINDOWS, "C/ProgramData/veridger/etc/application.yaml", "ledger:",
                        "ledger:\n  service:\n    account: NETWORK_SERVICE", "NT AUTHORITY\\NetworkService"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10087")
    @ParameterizedTest(name = "{4}")
    @MethodSource("installedForAnotherAccount")
    @DisplayName("--check refuses another service account than the one that the installation was made for and names that one, so "
            + "the installer stops while the services still run")
    void anInstallationKeepsItsServiceAccount(String[] options, String file, String rendered, String installed, String account,
            OpenCli program) throws IOException {
        Path root = tmp.resolve("root");
        assertThat(run(program, new RecordingOutput(), root, options).failure()).isNull();
        assertThat(run(program, new RecordingOutput(), root, options, "--check").failure()).as("the same account").isNull();
        Path settings = root.resolve(file);
        Files.writeString(settings, Files.readString(settings).replaceFirst(rendered, Matcher.quoteReplacement(installed)));

        Outcome result = run(program, new RecordingOutput(), root, options, "--check");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.refusal()).hasValueSatisfying(refused -> {
            assertThat(refused.code().messageKey()).isEqualTo("error.SERVICE_ACCOUNT_CHANGED");
            assertThat(refused.arguments()).containsExactly(account);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWRC04")
    @Test
    @DisplayName("a run by hand refuses the change to an account for each service and changes nothing; the run of the installer "
            + "makes it")
    void onlyTheInstallerChangesToVirtualAccounts(Cli program) throws IOException {
        Path root = tmp.resolve("root");
        assertThat(run(program, new RecordingOutput(), root, WINDOWS, "--service-account=NT AUTHORITY\\LocalService").failure()).isNull();
        Map<Path, String> before = new LinkedHashMap<>();
        for (Path file : files(root)) {
            before.put(file, Files.readString(file));
        }

        for (String[] more : List.of(new String[] { "--service-account=virtual" },
                new String[] { "--service-account=virtual", "--check" })) {
            Outcome refused = run(program, new RecordingOutput(), root, WINDOWS, more);

            assertThat(refused.refusal()).hasValueSatisfying(refusal -> assertThat(refusal.code().messageKey())
                    .isEqualTo("error.SERVICE_ACCOUNT_CHANGED"));
        }
        for (Path file : files(root)) {
            assertThat(Files.readString(file)).isEqualTo(before.get(file));
        }
        assertThat(run(program, new RecordingOutput(), root, WINDOWS, "--service-account=virtual",
                "--ledger.install.change-service-account=true").failure()).isNull();
    }

    private static final String FOREIGN_UNIT = "[Unit]\nDescription=veridger (hand-written)\n[Service]\nEnvironmentFile=/etc/pg-ledger-mcp/env\n";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9196")
    @Test
    @DisplayName("INS-042 a file of that name that this command did not render (a hand-written unit) is kept as <file>.backup before it is replaced, once, and the output says so")
    void ins042_aForeignFileIsKept(OpenCli program) throws IOException {
        Path root = tmp.resolve("root");
        Path unit = root.resolve("etc/systemd/system/veridger.service");
        Files.createDirectories(unit.getParent());
        Files.writeString(unit, FOREIGN_UNIT, StandardCharsets.UTF_8);
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(program, output, root, LINUX);

        Path backup = unit.resolveSibling("veridger.service.backup");
        assertThat(result.code()).isEmpty();
        assertThat(Files.readString(backup, StandardCharsets.UTF_8)).as("the old unit is kept as it was").isEqualTo(FOREIGN_UNIT);
        assertThat(Files.readString(unit, StandardCharsets.UTF_8)).as("the rendered unit is in its place")
                .contains("Rendered by `ledger-server-tool render-deploy`").doesNotContain("hand-written");
        assertThat(output.info()).contains(backup.toString());
        assertThat(files(root).stream().filter(p -> p.getFileName().toString().endsWith(".backup"))).as("only the one that existed")
                .hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9197")
    @Test
    @DisplayName("INS-042 a file that this command rendered is replaced without a backup, also on every later run, and the backup of the first run stays as it was")
    void ins042_ourOwnFileIsNotKept(OpenCli program) throws IOException {
        Path root = tmp.resolve("root");
        Path unit = root.resolve("etc/systemd/system/veridger.service");
        Files.createDirectories(unit.getParent());
        Files.writeString(unit, FOREIGN_UNIT, StandardCharsets.UTF_8);
        run(program, new RecordingOutput(), root, LINUX);
        // the words of a release before 18.2.0
        Files.writeString(unit, Files.readString(unit, StandardCharsets.UTF_8).replace("ledger-server-tool render-deploy",
                "ledger-cli render-deploy"), StandardCharsets.UTF_8);

        Outcome again = run(program, new RecordingOutput(), root, LINUX);

        assertThat(again.code()).isEmpty();
        assertThat(Files.readString(unit.resolveSibling("veridger.service.backup"), StandardCharsets.UTF_8))
                .isEqualTo(FOREIGN_UNIT);
        assertThat(files(root).stream().filter(p -> p.getFileName().toString().endsWith(".backup"))).hasSize(1);

        // every kind of file the command renders carries the marker: the WinSW configurations and the settings of Windows as well
        Path windows = tmp.resolve("windows");
        run(program, new RecordingOutput(), windows, WINDOWS);
        run(program, new RecordingOutput(), windows, WINDOWS);
        assertThat(files(windows).stream().filter(p -> p.getFileName().toString().endsWith(".backup"))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9199")
    @Test
    @DisplayName("a foreign file and a backup of the same bytes (a rollback copied the backup back): the run goes on, the backup is as it was, the file is the rendered one and the output names the backup")
    void reh2Ins03_aBackupOfTheSameBytesIsKept(OpenCli program) throws IOException {
        Path root = tmp.resolve("root");
        Path unit = root.resolve("etc/systemd/system/veridger.service");
        Files.createDirectories(unit.getParent());
        Files.writeString(unit, FOREIGN_UNIT, StandardCharsets.UTF_8);
        Path backup = unit.resolveSibling("veridger.service.backup");
        Files.writeString(backup, FOREIGN_UNIT, StandardCharsets.UTF_8);
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(program, output, root, LINUX);

        assertThat(result.failure()).isNull();
        assertThat(result.code()).isEmpty();
        assertThat(Files.readString(backup, StandardCharsets.UTF_8)).isEqualTo(FOREIGN_UNIT);
        assertThat(Files.readString(unit, StandardCharsets.UTF_8)).contains("Rendered by `ledger-server-tool render-deploy`")
                .doesNotContain("hand-written");
        assertThat(output.info()).contains(backup.toString());
        // told as left alone, not as made now
        assertThat(output.info()).contains("already holds the same bytes").doesNotContain("Kept the previous file");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9200")
    @Test
    @DisplayName("a foreign file and a backup of other bytes: DEPLOY_WRITE_FAILED (exit 1, the code is unchanged) naming both files; nothing of either is changed")
    void reh2Ins04_aBackupOfOtherBytesNamesBothFiles(OpenCli program) throws IOException {
        Path root = tmp.resolve("root");
        Path unit = root.resolve("etc/systemd/system/veridger.service");
        Files.createDirectories(unit.getParent());
        Files.writeString(unit, FOREIGN_UNIT + "# second\n", StandardCharsets.UTF_8);
        Path backup = unit.resolveSibling("veridger.service.backup");
        Files.writeString(backup, FOREIGN_UNIT, StandardCharsets.UTF_8);

        Outcome result = run(program, new RecordingOutput(), root, LINUX);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ServerErrorCode.DEPLOY_WRITE_FAILED);
        assertThat(Files.readString(unit, StandardCharsets.UTF_8)).isEqualTo(FOREIGN_UNIT + "# second\n");
        assertThat(Files.readString(backup, StandardCharsets.UTF_8)).isEqualTo(FOREIGN_UNIT);
        List<String> arguments = result.refusal().orElseThrow().arguments();
        assertThat(arguments.getFirst()).contains(unit.toString()).contains(backup.toString());
        assertThat(String.join(" ", arguments)).doesNotContain("FileAlreadyExistsException");
    }

    private static final String JAVA = "--java=/usr/bin/java";
    private static final String URL = "--jdbc-url=jdbc:postgresql://h/db";
    private static final String ACCOUNT = "--app-account=ledger_app";

    static Stream<Arguments> refusals() {
        return Stream.of(
                // a URL with a password is refused by the runner (before render-deploy checks its values), whatever the option
                Arguments.of(new String[] { JAVA, "--jdbc-url=jdbc:postgresql://h/db?password=x", ACCOUNT }, ErrorCode.SECRET_ON_COMMAND_LINE, ExitStatus.USAGE),
                Arguments.of(new String[] { JAVA, URL, "--app-account=a;b" }, ServerErrorCode.INVALID_DEPLOY_VALUE, ExitStatus.USAGE),
                Arguments.of(new String[] { JAVA, URL, ACCOUNT, "--platform=macos" }, ServerErrorCode.INVALID_DEPLOY_VALUE, ExitStatus.USAGE),
                Arguments.of(new String[] { JAVA, URL, ACCOUNT, "--platform=Linux" }, ServerErrorCode.INVALID_DEPLOY_VALUE, ExitStatus.USAGE),
                Arguments.of(new String[] { JAVA, URL, ACCOUNT, "--mcp-port=80" }, ServerErrorCode.INVALID_DEPLOY_VALUE, ExitStatus.USAGE),
                Arguments.of(new String[] { JAVA, URL, ACCOUNT, "--mcp-port=+8765" }, ServerErrorCode.INVALID_DEPLOY_VALUE, ExitStatus.USAGE),
                Arguments.of(new String[] { JAVA, URL, ACCOUNT, "--admin-port=08865" }, ServerErrorCode.INVALID_DEPLOY_VALUE, ExitStatus.USAGE),
                Arguments.of(new String[] { JAVA, URL, ACCOUNT, "--schema" }, ErrorCode.MISSING_OPTION_VALUE, ExitStatus.USAGE),
                // PCS-002: the options of the site and of the certificate no longer exist
                Arguments.of(new String[] { JAVA, URL, ACCOUNT, "--tls-key=/etc/ssl/k.pem" }, ErrorCode.UNKNOWN_OPTION, ExitStatus.USAGE),
                Arguments.of(new String[] { JAVA, URL, ACCOUNT, "--nginx-conf=/etc/nginx/x.conf" }, ErrorCode.UNKNOWN_OPTION, ExitStatus.USAGE),
                Arguments.of(new String[] { JAVA, URL, ACCOUNT, "--tls-acme" }, ErrorCode.UNKNOWN_OPTION, ExitStatus.USAGE),
                // PCS-020: a comma list is no host name
                Arguments.of(new String[] { JAVA, URL, ACCOUNT, "--mcp-host=a.example.org,b.example.org" }, ServerErrorCode.INVALID_DEPLOY_VALUE, ExitStatus.USAGE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9201")
    @ParameterizedTest
    @MethodSource("refusals")
    @DisplayName("INS-020 a refused command line writes nothing and prints no value")
    void ins020_aRefusalWritesNothing(String[] options, ErrorKey code, ExitStatus status, OpenCli program, CapturedOutput captured) {
        Path root = tmp.resolve("root");

        Outcome result = run(program, new RecordingOutput(), root, options);

        assertThat(result.exitCode()).isEqualTo(status.code());
        assertThat(result.code()).contains(code);
        assertThat(Files.exists(root)).isFalse();
        assertThat(captured.getAll() + program.report(result)).doesNotContain("password=x");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9202")
    @Test
    @DisplayName("INS-020 a missing required option or a surplus operand is a usage error and writes nothing")
    void ins020_usageErrors(OpenCli program) {
        Path root = tmp.resolve("root");

        Outcome missing = program.run(new RecordingOutput(), "render-deploy", "--java=/usr/bin/java", "--root=" + root);
        Outcome surplus = program.run(new RecordingOutput(), "render-deploy", "extra");

        assertThat(missing.code()).contains(ErrorCode.MISSING_ARGUMENT);
        assertThat(surplus.code()).contains(ErrorCode.TOO_MANY_ARGUMENTS);
        assertThat(Files.exists(root)).isFalse();
    }
}
