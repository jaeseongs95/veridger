// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.GeneralCodingRules.ACCESS_STANDARD_STREAMS;

import com.tngtech.archunit.core.domain.JavaClasses;
import java.io.FileDescriptor;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.commandline.CliPaths;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.StandardInput;
import org.veridger.commandline.StreamCliOutput;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.files.PathGuards;
import org.veridger.testing.ArchitectureRules;

@VeridgerKind("UNIT")
class ArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger").that(resideInAnyPackage(
            "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool.."));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7877")
    @Test
    @DisplayName("the commands of the client side, and what both sides share, use no code of the server side and no database")
    void theClientSideUsesNoCodeOfTheServer() {
        assertThat(MAIN.contain("org.veridger.client.ClientApplication")).as("the rule is not vacuous").isTrue();
        noClasses().that().resideInAnyPackage("org.veridger.client..", "org.veridger.commandline..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.veridger.servertool..", "org.veridger.application..", "org.veridger.database..", "org.veridger.web..",
                        "org.veridger.mcp..", "org.veridger.admin..",
                        "java.sql..", "javax.sql..", "org.springframework.jdbc..")
                .check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6042")
    @Test
    @DisplayName("SEC-001 permissions are given at creation: no code widens a file and narrows it later")
    void sec001_noPermissionChangeAfterCreation() {
        noClasses().should().callMethod(Files.class, "setPosixFilePermissions", Path.class, Set.class)
                .orShould().callMethod(Files.class, "setAttribute", Path.class, String.class, Object.class, LinkOption[].class)
                .orShould().callMethod(java.io.File.class, "setReadable", boolean.class, boolean.class)
                .orShould().callMethod(java.io.File.class, "setWritable", boolean.class, boolean.class)
                .orShould().callMethod(java.io.File.class, "setExecutable", boolean.class, boolean.class)
                .check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6043")
    @Test
    @DisplayName("SEC-002 replacement is temp file plus move: no copy-over and no whole-file write helpers")
    void sec002_noInPlaceReplacement() {
        noClasses().should().callMethod(Files.class, "copy", Path.class, Path.class, java.nio.file.CopyOption[].class)
                .orShould().callMethod(Files.class, "write", Path.class, byte[].class, java.nio.file.OpenOption[].class)
                .orShould().callMethod(Files.class, "writeString", Path.class, CharSequence.class, java.nio.file.OpenOption[].class)
                .orShould().callMethod(Files.class, "writeString", Path.class, CharSequence.class, java.nio.charset.Charset.class,
                        java.nio.file.OpenOption[].class)
                .check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6044")
    @Test
    @DisplayName("INS-028 / SEC-003 only the host command boundary (SystemHostCommands), the privileged host updater (a backup or migration process) and the language discovery of tests-scan (node or python on the discoverers this program carries) may launch a process, and no code reads the environment")
    void sec003_noEnvironmentOrProcess() {
        noClasses().should().callMethod(System.class, "getenv")
                .orShould().callMethod(System.class, "getenv", String.class)
                .orShould().callMethod(Runtime.class, "exec", String.class)
                .check(MAIN);
        noClasses().that().doNotHaveFullyQualifiedName("org.veridger.servertool.deploy.HostUpdateProcess")
                .and().doNotHaveFullyQualifiedName("org.veridger.servertool.deploy.SystemHostCommands")
                .and().doNotHaveFullyQualifiedName("org.veridger.client.tests.LanguageDiscovery")
                .should().dependOnClassesThat().areAssignableTo(ProcessBuilder.class).check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6045")
    @Test
    @DisplayName("INS-028 / SEC-003 (changed by install, SEC-023) standard input is touched by one class only, StandardInput: the command line option --stdin is the one opt-in way to give a secret without a terminal")
    void sec003_onlyStandardInputTouchesStandardInput() {
        noClasses().that().doNotHaveFullyQualifiedName(StandardInput.class.getName()).should()
                .accessField(System.class, "in").orShould().accessField(FileDescriptor.class, "in")
                .orShould().callMethod(System.class, "setIn", java.io.InputStream.class)
                .check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7912")
    @Test
    @DisplayName("a command of the client side takes the folder, the input and the language of its program from the call and not from its own process")
    void theClientCommandsTakeTheirProgramFromTheCall() {
        noClasses().that().resideInAnyPackage("org.veridger.client.attachment..", "org.veridger.client.tests..")
                .should().callMethod(Path.class, "toAbsolutePath")
                .orShould().callMethod(PathGuards.class, "userPath", String.class)
                .orShould().callMethod(CliPaths.class, "given", String.class, ErrorKey.class).check(MAIN);
        noClasses().that().resideInAPackage("org.veridger.client..")
                .should().dependOnClassesThat().belongToAnyOf(StandardInput.class, StreamCliOutput.class, LocaleContextHolder.class)
                .check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6047")
    @Test
    @DisplayName("Console output goes through one place only: no System.out/err or printStackTrace elsewhere")
    void consoleOutputHasOneSink() {
        noClasses().that().areNotAssignableTo(StreamCliOutput.class).should(ACCESS_STANDARD_STREAMS).check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6049")
    @Test
    @DisplayName("the entry point of the command line tool pins the JVM zone to UTC before it does anything else")
    void theEntryPointPinsTheZone() {
        ArchitectureRules.mainPinsTheJvmZone().check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6053")
    @Test
    @DisplayName("INS-028: the code of the module does not touch JDBC or a DataSource: the database is reached only through the application services and the configuration of the database module")
    void noJdbcDependency() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.sql..", "javax.sql..", "org.springframework.jdbc..")
                .check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6054")
    @Test
    @DisplayName("TXD-005 (principle 4.4) the CLI opens no transaction: no TransactionTemplate, no @Transactional; a transaction is a method of an application service")
    void txd005_noTransactionBoundaryInTheCli() {
        ArchitectureRules.noTransactionTemplate().check(MAIN);
        // TXF-001: no TransactionAspectSupport and no savepoint of its own either
        ArchitectureRules.noHandMadeTransactionControl().check(MAIN);
        ArchitectureRules.transactionalOnlyOnServiceClasses().check(MAIN);
        ArchitectureRules.transactionalOnlyOnServiceMethods().check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6056")
    @Test
    @DisplayName("TXF-003 (principle 4.4) setup seeds its codes with one call of CommonCodeService.seed (one use case, one transaction), not with one call of addIfAbsent per code")
    void txf003_setupSeedsInOneServiceCall() {
        noClasses().that().haveFullyQualifiedName("org.veridger.servertool.setup.SetupCommand").should()
                .callMethod(CommonCodeService.class, "addIfAbsent", CommonCodeService.CodeCommand.class,
                        OwnerIdentity.class)
                .check(MAIN);
        classes().that().haveFullyQualifiedName("org.veridger.servertool.setup.SetupCommand").should()
                .callMethod(CommonCodeService.class, "seed", List.class, OwnerIdentity.class).check(MAIN);
    }
}
