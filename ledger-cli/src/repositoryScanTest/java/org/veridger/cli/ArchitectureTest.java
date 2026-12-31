// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.GeneralCodingRules.ACCESS_STANDARD_STREAMS;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaMethodReference;
import java.io.File;
import java.io.FileDescriptor;
import java.net.URL;
import java.net.URLConnection;
import java.net.http.HttpClient;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ApplicationArguments;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.shell.core.command.CommandContext;
import org.springframework.stereotype.Component;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.commandline.CliPaths;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.StandardInput;
import org.veridger.commandline.StreamCliOutput;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.files.PathGuards;
import org.veridger.servertool.database.CliLedger;
import org.veridger.testing.ArchitectureRules;

@VeridgerKind("UNIT")
class ArchitectureTest {

    private static final JavaClasses MAIN = ArchitectureRules.productionClasses("org.veridger").that(resideInAnyPackage(
            "org.veridger.cli..", "org.veridger.commandline..", "org.veridger.client..", "org.veridger.servertool.."));

    /** The class of the file transfers and the one of the sign-in: the two that send a request of a client command. */
    private static final String TRANSFERS = "org.veridger.client.attachment.TransferHttp";
    private static final String SIGN_IN = "org.veridger.client.mcp.OAuthAccessTokenProvider";
    private static final DescribedPredicate<JavaMethodCall> SENDS_A_REQUEST = callOf(HttpClient.class, "send", "sendAsync");

    private static final DescribedPredicate<JavaMethodCall> OPENS_A_FILE = callOf(Files.class, "newInputStream", "newByteChannel",
            "newBufferedReader", "readAllBytes", "readString", "readAllLines", "lines").or(callOf(FileChannel.class, "open"));
    private static final DescribedPredicate<JavaClass> READS_THE_COMMAND_LINE = DescribedPredicate.describe(
            "read the words of a command line", type -> type.getDirectDependenciesFromSelf().stream()
                    .anyMatch(dependency -> dependency.getTargetClass().isEquivalentTo(ApplicationArguments.class)
                            || dependency.getTargetClass().isEquivalentTo(CommandContext.class)));

    /** A call of one of the methods of the type, whatever its parameters are. */
    private static DescribedPredicate<JavaMethodCall> callOf(Class<?> type, String... methods) {
        return DescribedPredicate.describe(type.getSimpleName() + "." + String.join("|", methods),
                call -> call.getTargetOwner().isAssignableTo(type) && Set.of(methods).contains(call.getName()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7877")
    @Test
    @DisplayName("the commands of the client side, and what both sides share, use no code of the server side and no database")
    void theClientSideUsesNoCodeOfTheServer() {
        assertThat(MAIN.contain("org.veridger.client.ClientCommands")).as("the rule is not vacuous").isTrue();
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
    @DisplayName("TXD-005 (principle 4.4) the CLI opens no transaction by hand: no TransactionTemplate and no savepoint; a transaction is a method of an application service")
    void txd005_noTransactionBoundaryInTheCli() {
        ArchitectureRules.noTransactionTemplate().check(MAIN);
        // TXF-001: no TransactionAspectSupport and no savepoint of its own either
        ArchitectureRules.noHandMadeTransactionControl().check(MAIN);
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWSH01")
    @Test
    @DisplayName("a command writes to the output of its call, not to the writer of the Spring Shell context, which leads nowhere")
    void aCommandWritesToTheOutputOfItsCall() {
        noClasses().should().callMethod(CommandContext.class, "outputWriter").check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8000")
    @Test
    @DisplayName("a command of the server side works on the ledger only behind the one door that checks the schema and turns a "
            + "refusal of the ledger into one of the command line")
    void theLedgerIsReachedThroughItsDoor() {
        List<JavaCodeUnitAccess<?>> uses = MAIN.that(resideInAnyPackage("org.veridger.servertool..")).stream()
                // the schema commands make the schema ready that the door asks for, and a driver is registered before there is one
                .filter(type -> !type.getPackageName().matches("org\\.veridger\\.servertool\\.(schema|driver)(\\..*)?"))
                .flatMap(type -> type.getCodeUnitAccessesFromSelf().stream())
                .filter(use -> isServiceOfTheLedger(use.getTargetOwner())).toList();

        assertThat(uses).as("the rule is not vacuous").isNotEmpty();
        assertThat(uses).allSatisfy(use -> assertThat(isBehindTheDoor(use)).as(use.getDescription()).isTrue());
    }

    private static boolean isServiceOfTheLedger(JavaClass type) {
        return type.getPackageName().startsWith("org.veridger.application")
                && (type.isAnnotatedWith(Component.class) || type.isMetaAnnotatedWith(Component.class));
    }

    /** The work is a lambda or a method reference of a method that hands work to the door. */
    private static boolean isBehindTheDoor(JavaCodeUnitAccess<?> use) {
        return (use.isDeclaredInLambda() || use instanceof JavaMethodReference) && use.getOrigin().getMethodCallsFromSelf().stream()
                .anyMatch(call -> call.getTargetOwner().isEquivalentTo(CliLedger.class) && "call".equals(call.getName()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8001")
    @Test
    @DisplayName("a request of a client command is sent by the class of the transfers or by the one of the sign-in, which hold the "
            + "time limits, the redirects and the words of a failure")
    void aClientCommandSendsNoRequestOfItsOwn() {
        classes().that().haveFullyQualifiedName(TRANSFERS).or().haveFullyQualifiedName(SIGN_IN)
                .should().callMethodWhere(SENDS_A_REQUEST).check(MAIN);
        noClasses().that().resideInAPackage("org.veridger.client..")
                .and().doNotHaveFullyQualifiedName(TRANSFERS).and().doNotHaveFullyQualifiedName(SIGN_IN)
                .should().callMethodWhere(SENDS_A_REQUEST)
                .orShould().callMethod(URL.class, "openStream")
                .orShould().dependOnClassesThat().areAssignableTo(URLConnection.class).check(MAIN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8002")
    @Test
    @DisplayName("a command makes a path of a word of its command line only through the checks of the call, and a client command "
            + "opens the file of such a path only through the reader that follows no link")
    void aPathOfTheCommandLineIsChecked() {
        noClasses().that(READS_THE_COMMAND_LINE)
                // the folder of the call itself, the folder that the installation starts in, and a file that was checked before
                .and().doNotHaveFullyQualifiedName("org.veridger.client.ClientCommands")
                .and().doNotHaveFullyQualifiedName("org.veridger.servertool.install.InstallCommand")
                .and().doNotHaveFullyQualifiedName("org.veridger.client.tests.TestsUploadCommand")
                .should().callMethod(Path.class, "of", String.class, String[].class)
                .orShould().callMethod(java.nio.file.Paths.class, "get", String.class, String[].class)
                .orShould().callConstructor(File.class, String.class).check(MAIN);
        noClasses().that().resideInAnyPackage("org.veridger.client.attachment..", "org.veridger.client.tests..")
                // the private files of a scan that it wrote itself, and the first line of a ticket, whose file may be named by a link
                .and().doNotHaveFullyQualifiedName("org.veridger.client.tests.LanguageDiscovery")
                .and().doNotHaveFullyQualifiedName("org.veridger.client.attachment.TicketSource")
                .should().callMethodWhere(OPENS_A_FILE).check(MAIN);
    }
}
