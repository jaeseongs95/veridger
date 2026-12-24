// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import java.nio.file.Path;
import java.util.Set;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.SourceRules;
import org.veridger.testing.TestSources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.testing.NoOneXRules;
import org.veridger.testing.PrincipleRules;
import java.util.Map;
import java.util.stream.Stream;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * HK-018 (code side): no network, process, reflection, web or data access in any hook class; file system access only in
 * the {@code keys}, {@code resident} and {@code install} packages; ProcessBuilder/Process only in SystemHookAutostart;
 * the process (System) only in Main.
 */
@VeridgerKind("UNIT")
class ArchitectureTest {

    private static final String KEYS_PACKAGE = "org.veridger.hook.keys..";
    private static final String RESIDENT_PACKAGE = "org.veridger.hook.resident..";
    private static final String INSTALL_PACKAGE = "org.veridger.hook.install..";
    private static final String AUTOSTART_BOUNDARY = "org.veridger.hook.install.SystemHookAutostart";

    private static final JavaClasses hook = ArchitectureRules.productionClasses("org.veridger.hook");

    /** Principle rule allow list for this module (key to reason). The hook module allows nothing. */
    private static final Map<String, Map<String, String>> PRINCIPLE_ALLOWED = Map.of();

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(hook, Path.of("src", "main", "java"), PRINCIPLE_ALLOWED).stream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2940")
    @ParameterizedTest
    @MethodSource("principleRules")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1964")
    @Test
    @DisplayName("HK-018 no hook class uses Runtime, reflection, foreign-memory, JDBC, web, data access or Lombok API; ProcessBuilder/Process live only in SystemHookAutostart; network APIs live only in resident")
    void noForbiddenApi() {
        noClasses().that().resideOutsideOfPackage(RESIDENT_PACKAGE).should().dependOnClassesThat()
                .resideInAnyPackage("java.net..", "javax.net..", "com.sun.net.httpserver..").check(hook);
        // the resident package is the one place of a network API, and it is used there: the rule above is not vacuous for it
        assertThat(hook.stream().anyMatch(type -> "org.veridger.hook.resident".equals(type.getPackageName()))).isTrue();
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                        "java.sql..", "javax.sql..",
                        "java.lang.reflect..", "java.lang.foreign..", "lombok..",
                        // Spring Boot and the Spring Framework are the frame of the application; what the hook must not reach
                        // through them is the web, a database and a transaction
                        "org.springframework.web..", "org.springframework.http..", "org.springframework.jdbc..",
                        "org.springframework.data..", "org.springframework.transaction..", "org.springframework.boot.web..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Runtime")
                .check(hook);
        noClasses().that().doNotHaveFullyQualifiedName(AUTOSTART_BOUNDARY)
                .and().haveNameNotMatching("org\\.veridger\\.hook\\.install\\.SystemHookAutostart\\$.*")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Process")
                .check(hook);
        // SystemHookAutostart exists in the imported classes: the rule above is not vacuous for it
        assertThat(hook.stream().anyMatch(type -> AUTOSTART_BOUNDARY.equals(type.getName()))).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1963")
    @Test
    @DisplayName("HK-018 file system APIs (java.nio.file, java.nio.channels, java.io.File*) are used only by the classes of the keys, resident and install packages")
    void fileSystemOnlyInKeysPackage() {
        noClasses().that().resideOutsideOfPackages(KEYS_PACKAGE, RESIDENT_PACKAGE, INSTALL_PACKAGE)
                .should().dependOnClassesThat().resideInAnyPackage("java.nio.file..", "java.nio.channels..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.io.File")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.io.FileInputStream")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.io.FileOutputStream")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.io.FileReader")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.io.FileWriter")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.io.RandomAccessFile")
                .check(hook);
        // the packages exist in the imported classes: the rule above is not vacuous for them
        assertThat(hook.stream().anyMatch(type -> "org.veridger.hook.keys".equals(type.getPackageName()))).isTrue();
        assertThat(hook.stream().anyMatch(type -> "org.veridger.hook.resident".equals(type.getPackageName()))).isTrue();
        assertThat(hook.stream().anyMatch(type -> "org.veridger.hook.install".equals(type.getPackageName()))).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1972")
    @Test
    @DisplayName("HK-037 (changed by SFR-020: a link is followed) the key file is opened once and read from that channel: no read of a path (readAllBytes, readString, readAllLines, newInputStream, newBufferedReader)")
    void keyFileIsNeverReadByPath() {
        noClasses().should().callMethod(java.nio.file.Files.class, "readAllBytes", java.nio.file.Path.class)
                .orShould().callMethod(java.nio.file.Files.class, "readString", java.nio.file.Path.class)
                .orShould().callMethod(java.nio.file.Files.class, "readAllLines", java.nio.file.Path.class)
                .orShould().callMethod(java.nio.file.Files.class, "newInputStream", java.nio.file.Path.class,
                        java.nio.file.OpenOption[].class)
                .orShould().callMethod(java.nio.file.Files.class, "newBufferedReader", java.nio.file.Path.class)
                .check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1970")
    @Test
    @DisplayName("HK-018 only Main touches java.lang.System (the exit code of the resident program; changed by the user decision of 2026-11-22: the standard streams belong to the light client now); the environment and the properties are read through the Spring Environment")
    void systemOnlyInMain() {
        noClasses().that().doNotHaveFullyQualifiedName("org.veridger.hook.Main")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.lang.System")
                .check(hook);
        noClasses().should().callMethod(System.class, "getenv")
                .orShould().callMethod(System.class, "getenv", String.class)
                .orShould().callMethod(System.class, "getProperty", String.class)
                .orShould().callMethod(System.class, "getProperty", String.class, String.class)
                .orShould().callMethod(System.class, "getProperties")
                .check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1977")
    @Test
    @DisplayName("HK-051 the settings come through the record KeyStoreProperties only: no @Value and no lookup in the Spring Environment in any hook class")
    void settingsOnlyThroughConfigurationProperties() {
        noClasses().should().dependOnClassesThat().haveFullyQualifiedName("org.springframework.beans.factory.annotation.Value")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("org.springframework.core.env.Environment")
                .check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1973")
    @Test
    @DisplayName("HK-052 the resident hook logs with SLF4J only: no java.util.logging, no printStackTrace, and no System.out or System.err outside Main (which emits install-hook CLI output)")
    void loggingOnlyWithSlf4j() {
        noClasses().should().dependOnClassesThat().resideInAPackage("java.util.logging..")
                .orShould().callMethod(Throwable.class, "printStackTrace")
                .check(hook);
        noClasses().that().doNotHaveFullyQualifiedName("org.veridger.hook.Main")
                .should().accessField(System.class, "out")
                .orShould().accessField(System.class, "err")
                .check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1975")
    @Test
    @DisplayName("TXF-001 (principle 4.4) no TransactionTemplate, no TransactionAspectSupport and no hand-made savepoint in any module")
    void txf001_noHandMadeTransactions() {
        ArchitectureRules.noTransactionTemplate().check(hook);
        ArchitectureRules.noHandMadeTransactionControl().check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1974")
    @Test
    @DisplayName("ARC-033 no operating system detection in main and test code")
    void noOperatingSystemDetection() {
        ArchitectureRules.noOperatingSystemDetection().check(hook);
        ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly().check(hook);
        assertThat(SourceRules.operatingSystemDetection(TestSources.mainAndTestJavaRoots()))
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1976")
    @Test
    @DisplayName("ARC-036 catch rules: no empty catch, no broad catch")
    void arc036_catchRules() {
        assertThat(CodingScan.catchProblems(Set.of(), null, TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1971")
    @Test
    @DisplayName("ARC-037 string rules: literal first in equals, no == on strings, no string switch, no intern(), no new String( in main")
    void arc037_stringRules() {
        noClasses().should().callMethod(String.class, "intern")
                .orShould().callConstructor(String.class, String.class)
                .orShould().callConstructor(String.class, byte[].class)
                .orShould().callConstructor(String.class, byte[].class, java.nio.charset.Charset.class)
                .check(hook);
        // Run.java turns captured process bytes into text for an assertion: no file or stream API applies to a byte[]
        assertThat(CodingScan.stringProblems(Set.of("Run.java"), TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1967")
    @Test
    @DisplayName("HK-018 no mutable static state")
    void noMutableStatics() {
        fields().that().areStatic().should().beFinal().check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6797")
    @Test
    @DisplayName("the hook declares no limit of its input or output of its own: the limits of the standard input, the request and the answer are those of Wire (ledger-hook-client)")
    void noLimitOfItsOwn() {
        noFields().should().haveNameMatching("MAX_(STDIN|REQUEST|ANSWER).*").check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1968")
    @Test
    @DisplayName("ARC-1X-01 / M1X-005 no class or package of the module is named after 1.x")
    void arc1x01_noClassNamedAfterOneX() {
        NoOneXRules.noClassNamedAfterOneX().check(hook);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1966")
    @Test
    @DisplayName("ARC-1X-03 / M1X-005 no main source or resource of the module names 1.x")
    void arc1x03_noOneXTextInMainSources() {
        assertThat(NoOneXRules.oneXTextInMainSources()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1965")
    @Test
    @DisplayName("OPK-017 no main source or resource of the module uses a name of the retired request key (request_id, batch_request_id, RequestId): the key of a write is the operationKey")
    void opk017_noRetiredRequestKeyName() {
        assertThat(NoOneXRules.retiredRequestKeyTextInMainSources()).isEmpty();
    }
}
