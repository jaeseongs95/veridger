// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ArchitectureRules;
import org.veridger.testing.CodingScan;
import org.veridger.testing.NoOneXRules;
import org.veridger.testing.PrincipleRules;
import org.veridger.testing.SourceRules;
import org.veridger.testing.TestSources;

/**
 * The light client that a host starts for every tool call uses {@code java.base}, the file protection of {@code ledger-files}
 * and, in its Windows process boundary only, JNA. It uses nothing else: no Spring, no Jackson, no logging library, no module of
 * the JDK beyond {@code java.base} (the loaded classes of a real call are checked by the process test of the hook module).
 */
@VeridgerKind("UNIT")
class ArchitectureTest {

    private static final JavaClasses classes = ArchitectureRules.productionClasses("org.veridger.hookclient");

    /** Principle rule allow list for this module (key to reason): nothing. */
    private static final Map<String, Map<String, String>> PRINCIPLE_ALLOWED = Map.of();

    static Stream<PrincipleRules.Rule> principleRules() {
        return PrincipleRules.all(classes, Path.of("src", "main", "java"), PRINCIPLE_ALLOWED).stream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2947")
    @ParameterizedTest
    @MethodSource("principleRules")
    void thePrincipleRuleHolds(PrincipleRules.Rule rule) {
        assertThat(rule.problems()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2371")
    @Test
    @DisplayName("the client depends only on java.base (no java.lang.foreign, java.net.http, java.logging, java.sql, java.xml, javax, jdk, sun; JNA only in WindowsIsolatedProcess) and on ledger-files (and the nullness annotations of JSpecify); no Spring, Jackson, SLF4J, Logback, Lombok or other product module")
    void onlyJavaBase() {
        String jnaBoundary = "org\\.veridger\\.hookclient\\.WindowsIsolatedProcess(\\$.*)?";
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
                        "java.lang.foreign..", "java.net.http..", "java.util.logging..", "java.sql..", "java.xml..",
                        "java.desktop..", "java.management..", "java.naming..", "javax..", "jdk..", "sun..",
                        "org.springframework..", "tools.jackson..", "com.fasterxml..", "org.slf4j..", "ch.qos..",
                        "org.apache..", "lombok..", "org.veridger.domain..", "org.veridger.database..",
                        "org.veridger.application..", "org.veridger.attestation..", "org.veridger.hook..",
                        "org.veridger.cli..", "org.veridger.mcp..")
                .check(classes);
        noClasses().that().haveNameNotMatching(jnaBoundary)
                .should().dependOnClassesThat().resideInAnyPackage("com.sun..").check(classes);
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes().that().haveNameNotMatching(jnaBoundary)
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java.lang..", "java.io..", "java.nio..", "java.net..", "java.util..", "java.time..",
                        "java.security..", "org.veridger.hookclient..", "org.veridger.files..", "org.jspecify.annotations..")
                .check(classes);
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes().that().haveNameMatching(jnaBoundary)
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java.lang..", "java.io..", "java.nio..", "java.net..", "java.util..", "java.time..",
                        "java.security..", "com.sun.jna..", "org.veridger.hookclient..", "org.veridger.files..", "org.jspecify.annotations..")
                .check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2367")
    @Test
    @DisplayName("the process (properties, environment, standard streams, exit) is read only by Main; no class logs or prints")
    void processOnlyInMain() {
        noClasses().that().doNotHaveFullyQualifiedName("org.veridger.hookclient.Main")
                .should().callMethod(System.class, "getenv")
                .orShould().callMethod(System.class, "getenv", String.class)
                .orShould().callMethod(System.class, "getProperty", String.class)
                .orShould().callMethod(System.class, "getProperty", String.class, String.class)
                .orShould().callMethod(System.class, "getProperties")
                .orShould().callMethod(System.class, "exit", int.class)
                .orShould().accessField(System.class, "in")
                .orShould().accessField(System.class, "out")
                .orShould().accessField(System.class, "err")
                .check(classes);
        noClasses().should().callMethod(Throwable.class, "printStackTrace").check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2363")
    @Test
    @DisplayName("the client uses no reflection, Runtime or java.lang.foreign; JNA is confined to package-private WindowsIsolatedProcess reached only by ResidentLauncher; ProcessBuilder stays in ResidentLauncher only")
    void processOnlyInTheLauncher() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("java.lang.reflect..", "java.lang.foreign..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Runtime").check(classes);
        String boundary = "org\\.veridger\\.hookclient\\.WindowsIsolatedProcess(\\$.*)?";
        noClasses().that().haveNameNotMatching(boundary)
                .should().dependOnClassesThat().resideInAnyPackage("com.sun.jna..").check(classes);
        noClasses().that().haveNameNotMatching(boundary)
                .and().doNotHaveFullyQualifiedName("org.veridger.hookclient.ResidentLauncher")
                .should().dependOnClassesThat().haveNameMatching(boundary).check(classes);
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes().that()
                .haveFullyQualifiedName("org.veridger.hookclient.WindowsIsolatedProcess")
                .should().notBePublic().check(classes);
        noClasses().that().doNotHaveFullyQualifiedName("org.veridger.hookclient.ResidentLauncher")
                .should().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder").check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2373")
    @Test
    @DisplayName("the socket is used only by ResidentClient (HTTP over the loopback), and only HttpURLConnection, never java.net.http")
    void networkOnlyInTheClient() {
        // Main names URISyntaxException, which reading the location of its own jar may throw and which is no connection
        noClasses().that().doNotHaveFullyQualifiedName("org.veridger.hookclient.ResidentClient")
                .and().doNotHaveFullyQualifiedName("org.veridger.hookclient.Main")
                .should().dependOnClassesThat().resideInAnyPackage("java.net..").check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2365")
    @Test
    @DisplayName("no mutable static state")
    void noMutableStatics() {
        fields().that().areStatic().should().beFinal().check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7248")
    @Test
    @DisplayName("the limits of the standard input, the request and the answer of a hook call are declared in Wire and nowhere else")
    void limitsOnlyInWire() {
        fields().that().haveNameMatching("MAX_(STDIN|REQUEST|ANSWER).*").should().beDeclaredIn(Wire.class).check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2372")
    @Test
    @DisplayName("TXF-001 no TransactionTemplate, no TransactionAspectSupport and no hand-made savepoint")
    void txf001_noHandMadeTransactions() {
        ArchitectureRules.noTransactionTemplate().check(classes);
        ArchitectureRules.noHandMadeTransactionControl().check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2370")
    @Test
    @DisplayName("ARC-033 no operating system detection in main and test code; the kind of the file system and the permissions of a file are asked and made in ledger-files only")
    void noOperatingSystemDetection() {
        ArchitectureRules.noOperatingSystemDetection().check(classes);
        ArchitectureRules.fileSystemCapabilityIsProbedInFilesOnly().check(classes);
        assertThat(SourceRules.operatingSystemDetection(TestSources.mainAndTestJavaRoots()))
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2366")
    @Test
    @DisplayName("ARC-036 catch rules: no empty catch and no broad catch, the native boundary included")
    void catchRules() {
        assertThat(CodingScan.catchProblems(Set.of(), null, TestSources.mainAndTestJavaRoots())).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2362")
    @Test
    @DisplayName("ARC-037 string rules: literal first in equals, no == on strings, no string switch, no intern(), no new String(")
    void stringRules() {
        assertThat(CodingScan.stringProblems(Set.of(), TestSources.mainAndTestJavaRoots()))
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2368")
    @Test
    @DisplayName("ARC-1X-01 no class or package of the module is named after 1.x")
    void arc1x01_noClassNamedAfterOneX() {
        NoOneXRules.noClassNamedAfterOneX().check(classes);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2364")
    @Test
    @DisplayName("ARC-1X-03 no main source or resource of the module names 1.x")
    void arc1x03_noOneXTextInMainSources() {
        assertThat(NoOneXRules.oneXTextInMainSources()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2361")
    @Test
    @DisplayName("OPK-017 no main source or resource of the module uses a name of the retired request key")
    void opk017_noRetiredRequestKeyName() {
        assertThat(NoOneXRules.retiredRequestKeyTextInMainSources()).isEmpty();
    }
}
