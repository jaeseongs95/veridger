// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.release.ReleaseOptionVectors;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.deploy.DeployLayout;
import org.veridger.testing.DirectoryLinks;

@VeridgerKind("UNIT")
class InstallOptionsTest {

    private static final InstallOptions.DefaultsSource DEFAULTS = new InstallOptions.DefaultsSource() {
        @Override
        public String instanceName() {
            return "veridger";
        }

        @Override
        public int mcpPort() {
            return 8765;
        }

        @Override
        public int adminPort() {
            return 8865;
        }
    };

    @TempDir
    Path tempDir;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7429")
    @Test
    @DisplayName("parses Linux non-interactive options with seed defaults and exact render arguments")
    void parsesLinuxDefaultsAndRenderArguments() {
        Path jars = tempDir.resolve("jars");
        Path driver = tempDir.resolve("postgresql-42.7.5.jar");
        InstallPrompts noPrompts = nonInteractivePrompts();

        InstallPlan plan = InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux",
                        "--jars=" + jars,
                        "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + driver,
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner",
                        "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger",
                        "--non-interactive"),
                DEFAULTS, noPrompts, tempDir);

        assertThat(plan.platformKind()).isEqualTo(InstallPlatform.Kind.LINUX);
        assertThat(plan.instanceName()).isEqualTo("veridger");
        assertThat(plan.mcpPort()).isEqualTo(8765);
        assertThat(plan.adminPort()).isEqualTo(8865);
        assertThat(plan.serviceAccount()).isEqualTo("veridger");
        assertThat(plan.repo()).isEqualTo(InstallOptions.DEFAULT_REPO);
        assertThat(plan.winsw()).isNull();
        assertThat(plan.driverFileName()).isEqualTo("postgresql-42.7.5.jar");
        assertThat(plan.renderArguments()).containsExactly(
                "--platform=linux",
                "--name=veridger",
                "--java=/opt/jdk-25/bin/java",
                "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger",
                "--app-account=ledger_app",
                "--mcp-port=8765",
                "--admin-port=8865");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7430")
    @Test
    @DisplayName("parses Windows options with spaces and parentheses in java path and custom home")
    void parsesWindowsOptionsWithSpacesInJavaPath() {
        Path jars = tempDir.resolve("jars");
        Path winsw = tempDir.resolve("winsw.exe");
        Path driver = tempDir.resolve("postgresql.jar");

        InstallPlan plan = InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=windows",
                        "--name=acme",
                        "--home=C:/ProgramData/acme-home",
                        "--jars=" + jars,
                        "--winsw=" + winsw,
                        "--java=C:\\Program Files (x86)\\jdk-25\\bin\\java.exe",
                        "--driver-jar=" + driver,
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner",
                        "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/acme",
                        "--mcp-port=9765",
                        "--admin-port=9865",
                        "--mcp-host=mcp.example.test",
                        "--admin-host=admin.example.test",
                        "--schema=custom_schema",
                        "--root=" + tempDir,
                        "--version=v17.0.2",
                        "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir);

        assertThat(plan.platformKind()).isEqualTo(InstallPlatform.Kind.WINDOWS);
        assertThat(plan.serviceAccount()).isEqualTo(DeployLayout.WINDOWS_SERVICE_ACCOUNT);
        assertThat(plan.java()).isEqualTo("C:/Program Files (x86)/jdk-25/bin/java.exe");
        assertThat(plan.mcpPort()).isEqualTo(9765);
        assertThat(plan.adminPort()).isEqualTo(9865);
        assertThat(plan.renderArguments()).contains(
                "--platform=windows",
                "--name=acme",
                "--home=C:/ProgramData/acme-home",
                "--schema=custom_schema",
                "--mcp-host=mcp.example.test",
                "--admin-host=admin.example.test",
                "--root=" + tempDir);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7431")
    @Test
    @DisplayName("prompts apply default driver class, owner account, and app account when terminal is interactive")
    void interactivePromptsApplyDefaults() {
        String scripted = "jdbc:postgresql://127.0.0.1:5432/veridger\n"
                + tempDir.resolve("postgresql.jar") + "\n"
                + "\n"
                + "\n"
                + "\n";
        ByteArrayInputStream input = new ByteArrayInputStream(scripted.getBytes(StandardCharsets.UTF_8));
        RecordingOutput output = new RecordingOutput();
        InstallPrompts prompts = new InstallPrompts(
                output,
                () -> input,
                () -> true);

        InstallPlan plan = InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux",
                        "--jars=" + tempDir.resolve("jars"),
                        "--java=/opt/jdk-25/bin/java"),
                DEFAULTS, prompts, tempDir);

        assertThat(plan.options().driverClass()).isEqualTo(InstallOptions.DEFAULT_DRIVER_CLASS);
        assertThat(plan.options().ownerAccount()).isEqualTo(InstallOptions.DEFAULT_OWNER_ACCOUNT);
        assertThat(plan.options().appAccount()).isEqualTo(InstallOptions.DEFAULT_APP_ACCOUNT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7432")
    @Test
    @DisplayName("refuses missing required options in non-interactive mode")
    void refusesMissingRequiredOptions() {
        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux",
                        "--jars=" + tempDir.resolve("jars"),
                        "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner",
                        "--app-account=ledger_app",
                        "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.MISSING_ARGUMENT);

        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=windows",
                        "--jars=" + tempDir.resolve("jars"),
                        "--java=C:/Java/bin/java.exe",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner",
                        "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger",
                        "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.MISSING_ARGUMENT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7433")
    @ParameterizedTest
    @ValueSource(strings = {
            "jdbc:postgresql://127.0.0.1:5432/veridger?password=super-secret-value",
            "jdbc:postgresql://user:super-secret-value@127.0.0.1:5432/veridger"
    })
    @DisplayName("refuses JDBC URL carrying a password without echoing the secret")
    void refusesPasswordInJdbcUrl(String jdbcUrl) {
        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux",
                        "--jars=" + tempDir.resolve("jars"),
                        "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner",
                        "--app-account=ledger_app",
                        "--jdbc-url=" + jdbcUrl,
                        "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .satisfies(ex -> {
                    UsageException usage = (UsageException) ex;
                    assertThat(usage.code()).isEqualTo(ErrorCode.SECRET_ON_COMMAND_LINE);
                    assertThat(usage.arguments()).containsExactly(InstallOptions.JDBC_URL);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7434")
    @ParameterizedTest
    @ValueSource(strings = {
            "\\\\server\\share\\jars",
            "\\/server/share/jars",
            "/\\server/share/jars",
            "C:relative\\jars",
            "CON",
            "NUL.txt"
    })
    @DisplayName("refuses UNC, mixed-slash UNC, drive-relative, and reserved device paths")
    void refusesUnsafePaths(String unsafePath) {
        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux",
                        "--jars=" + unsafePath,
                        "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner",
                        "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger",
                        "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.INVALID_OPTION_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7435")
    @Test
    @DisplayName("refuses invalid ports, duplicate ports, invalid instance name, and Linux --home/--winsw")
    void refusesInvalidPortsNameAndPlatformMismatches() {
        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--mcp-port=80",
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ServerErrorCode.INVALID_DEPLOY_VALUE);

        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--mcp-port=8765", "--admin-port=8765",
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ServerErrorCode.INVALID_DEPLOY_VALUE);

        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--name=veridger-admin",
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ServerErrorCode.INVALID_DEPLOY_VALUE);

        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--home=/opt/custom",
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ServerErrorCode.INVALID_DEPLOY_VALUE);

        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--winsw=" + tempDir.resolve("winsw.exe"),
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.INVALID_OPTION_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7436")
    @Test
    @DisplayName("refuses invalid pg-dump combinations, repo, version, service account, and java metacharacters")
    void refusesInvalidPgDumpRepoVersionServiceAccountAndJava() {
        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--pg-dump=/usr/bin/pg_dump",
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("other.jar"),
                        "--driver-class=com.example.OtherDriver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.INVALID_OPTION_VALUE);

        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--pg-dump=/usr/bin/pg_dump",
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_app", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ServerErrorCode.INVALID_DEPLOY_VALUE);

        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--repo=bad repo/name",
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.INVALID_OPTION_VALUE);

        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--version=17.0.2-rc1",
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ErrorCode.INVALID_OPTION_VALUE);

        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--service-account=-bad",
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ServerErrorCode.INVALID_DEPLOY_VALUE);

        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java;id",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ServerErrorCode.INVALID_DEPLOY_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7437")
    @Test
    @DisplayName("refuses duplicate mcp-host and admin-host values")
    void refusesDuplicateProxyHostNames() {
        assertThatThrownBy(() -> InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux",
                        "--mcp-host=same.example.test",
                        "--admin-host=same.example.test",
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir))
                .isInstanceOf(UsageException.class)
                .extracting(ex -> ((UsageException) ex).code())
                .isEqualTo(ServerErrorCode.INVALID_DEPLOY_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7438")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_REPOSITORIES")
    @DisplayName("refuses a --repo that names no repository of GitHub")
    void refusesInvalidRepositories(String repo) {
        assertRefused("--repo=" + repo, ErrorCode.INVALID_OPTION_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7439")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_TAGS")
    @DisplayName("refuses a --version that is neither latest nor a release tag")
    void refusesInvalidVersions(String version) {
        assertRefused("--version=" + version, ErrorCode.INVALID_OPTION_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7440")
    @ParameterizedTest
    @ValueSource(strings = {"Latest", "LATEST", " latest", "latest ", "%latest%", "18.0.0"})
    @DisplayName("takes the word latest only as it is written, and no version without its v")
    void refusesOtherFormsOfLatest(String version) {
        assertRefused("--version=" + version, ErrorCode.INVALID_OPTION_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7441")
    @Test
    @DisplayName("accepts latest, every release tag and every repository form of the shared vectors")
    void acceptsValidReleaseOptions() {
        for (String version : Stream.concat(Stream.of("latest"), ReleaseOptionVectors.VALID_TAGS.stream()).toList()) {
            assertThat(parse("--version=" + version).options().version()).isEqualTo(version);
        }
        for (String repo : ReleaseOptionVectors.VALID_REPOSITORIES) {
            assertThat(parse("--repo=" + repo).repo()).isEqualTo(repo);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7442")
    @ParameterizedTest
    @ValueSource(strings = {"--mcp-port=%PORT%", "--mcp-port=latest", "--mcp-port=0", "--mcp-port=-1",
            "--mcp-port=1023", "--mcp-port=65536", "--mcp-port=99999999999", "--mcp-port=8865", "--admin-port=8765",
            "--admin-port=80.5"})
    @DisplayName("refuses a port that is no whole number, out of range or the port of the other service")
    void refusesInvalidPorts(String option) {
        assertRefused(option, ServerErrorCode.INVALID_DEPLOY_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7443")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_PORTS")
    @DisplayName("refuses a port that the updater scripts refuse: a sign, a blank, a leading zero")
    void refusesPortsOfAnotherForm(String port) {
        assertRefused("--mcp-port=" + port, ServerErrorCode.INVALID_DEPLOY_VALUE);
        assertRefused("--admin-port=" + port, ServerErrorCode.INVALID_DEPLOY_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7444")
    @ParameterizedTest
    @FieldSource("org.veridger.release.ReleaseOptionVectors#INVALID_PATHS")
    @DisplayName("refuses a path that every entry point refuses")
    void refusesInvalidPaths(String path) {
        assertRefused("--updater=" + path, ErrorCode.INVALID_OPTION_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7445")
    @ParameterizedTest
    @ValueSource(strings = {"--mcp-port= ", "--admin-port=", "--version= ", "--version=", "--repo= ", "--name="})
    @DisplayName("refuses an option that is given without a value instead of taking the default")
    void refusesBlankValues(String option) {
        assertRefused(option, ErrorCode.MISSING_OPTION_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7491")
    @Test
    @DisplayName("refuses an updater script beside the JARs that is a link instead of installing without an updater")
    void refusesALinkedUpdaterBesideTheJars() throws IOException {
        Path target = Files.createDirectory(tempDir.resolve("elsewhere"));
        DirectoryLinks.createDirectoryLink(tempDir.resolve(InstallPlatform.Kind.LINUX.updaterFileName()), target);

        assertThatThrownBy(() -> parse("--schema=ledger")).isInstanceOfSatisfying(FailureException.class, refused -> {
            assertThat(refused.code()).isEqualTo(ServerErrorCode.HOST_UPDATE_FAILED);
            assertThat(refused.arguments().getFirst()).contains("is a link or cannot be looked at");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7862")
    @ParameterizedTest
    @ValueSource(strings = {"CORP\\ledger", ".\\ledger", "NT SERVICE\\veridger", "CORP\\ledger$"})
    @DisplayName("a Windows service account that is not built in is refused while the options are read, and the refusal names "
            + "the accounts that can be given")
    void aWindowsAccountThatIsNotBuiltInIsRefused(String account) {
        assertThatThrownBy(() -> parseWindows("--service-account=" + account))
                .isInstanceOfSatisfying(UsageException.class, refused -> {
                    assertThat(refused.code().messageKey()).isEqualTo("error.SERVICE_ACCOUNT_UNSUPPORTED");
                    assertThat(String.join(" ", refused.arguments()))
                            .contains("NT AUTHORITY\\LocalService", "NT AUTHORITY\\NetworkService", "LocalSystem");
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7863")
    @Test
    @DisplayName("the given service account is the account of the plan and of the rendered files, a Windows one by the name that "
            + "the service control manager takes")
    void theGivenServiceAccountReachesTheRenderedFiles() {
        InstallPlan linux = parse("--service-account=ledger-svc");
        InstallPlan windows = parseWindows("--service-account=nt authority\\networkservice");

        assertThat(linux.serviceAccount()).isEqualTo("ledger-svc");
        assertThat(linux.renderArguments()).contains("--service-account=ledger-svc");
        assertThat(windows.serviceAccount()).isEqualTo("NT AUTHORITY\\NetworkService");
        assertThat(windows.renderArguments()).contains("--service-account=NT AUTHORITY\\NetworkService");
    }

    private void assertRefused(String option, ErrorKey code) {
        assertThatThrownBy(() -> parse(option)).isInstanceOfSatisfying(UsageException.class,
                refused -> assertThat(refused.code()).isEqualTo(code));
    }

    /** The plan of a Linux installation with every required option and {@code option}. */
    private InstallPlan parse(String option) {
        return InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=linux", option,
                        "--jars=" + tempDir, "--java=/opt/jdk-25/bin/java",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger", "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir);
    }

    /** The plan of a Windows installation with every required option and {@code option}. */
    private InstallPlan parseWindows(String option) {
        return InstallOptions.parseAndResolve(
                new DefaultApplicationArguments(
                        "--platform=windows", "--home=C:/ProgramData/veridger", option,
                        "--jars=" + tempDir, "--winsw=" + tempDir.resolve("winsw.exe"),
                        "--java=C:/Program Files/Java/jdk-25/bin/java.exe",
                        "--driver-jar=" + tempDir.resolve("pg.jar"),
                        "--driver-class=org.postgresql.Driver",
                        "--owner-account=ledger_owner", "--app-account=ledger_app",
                        "--jdbc-url=jdbc:postgresql://127.0.0.1:5432/veridger",
                        "--root=" + tempDir, "--non-interactive"),
                DEFAULTS, nonInteractivePrompts(), tempDir);
    }

    private static InstallPrompts nonInteractivePrompts() {
        return new InstallPrompts(new RecordingOutput(), () -> new ByteArrayInputStream(new byte[0]), () -> false);
    }
}
